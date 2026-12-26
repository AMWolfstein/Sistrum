/* Mornye audio engine: FFaudio played through Oboe. Copyright (c) 2026 Mornye. GPL-3.0-or-later. */
#include "mornye_dsp.h"
#include "mornye_engine.h"
#include "mornye_net.h"

#include <cmath>
#include <ffaudio.h>
#include <ffaudio_decoder.h>
#include <oboe/Oboe.h>

extern "C" {
#include <libavcodec/avcodec.h>
#include <libavfilter/avfilter.h>
#include <libavformat/avformat.h>
#include <libavutil/avutil.h>
#include <libavutil/log.h>
#include <libswresample/swresample.h>
}

#include <android/log.h>

#include <algorithm>
#include <atomic>
#include <chrono>
#include <condition_variable>
#include <cstring>
#include <map>
#include <memory>
#include <mutex>
#include <set>
#include <string>
#include <thread>
#include <utility>
#include <vector>

namespace {

constexpr auto kTick = std::chrono::milliseconds(250);
constexpr int kOpenAttempts = 20;
// After that many failed opens in a row the output is retried at this rate for as long as the engine runs.
constexpr auto kSlowRetry = std::chrono::seconds(3);
// How long the output runs on after it has nothing to play.
constexpr auto kRestAfter = std::chrono::seconds(2);
// After an open with more than two channels failed: when the route is asked again, doubling each time.
constexpr auto kFirstRetry = std::chrono::milliseconds(1000);
constexpr auto kLastRetry = std::chrono::milliseconds(60000);
std::atomic<bool> refuseOutput{false};
std::atomic<int> refuseAbove{0};              // test hook: as a route that takes no more channels

mornye_dsp::Processor dsp;

void voiceProcess(int slot, float *samples, int frames, int channels, int rate, float boost, int32_t handle) {
    dsp.process(slot, samples, frames, channels, rate, boost, handle);
}

void voiceMoved() { dsp.moved(); }

// Android has no mask with FFaudio's 5 or 7 channel order: render into the 5.1 or 7.1 layout instead.
// Whether no track is left, or the player is paused: the output has nothing to play.
bool playerIsQuiet();

int streamChannels(int requested) {
    return requested == 5 ? 6 : requested == 7 ? 8 : requested;
}

// Android channel mask whose bit order equals FFaudio's interleave order for the count.
oboe::ChannelMask channelMask(int channels) {
    using M = oboe::ChannelMask;
    const auto mask = [](auto... bits) {
        return static_cast<M>((static_cast<uint32_t>(bits) | ...));
    };
    switch (channels) {
        case 3: return mask(M::FrontLeft, M::FrontRight, M::LowFrequency);
        case 4: return mask(M::FrontLeft, M::FrontRight, M::BackLeft, M::BackRight);
        // CHANNEL_OUT_5POINT1, as the old players: FFaudio's side pair goes to the back pair, in the same order.
        case 6: return mask(M::FrontLeft, M::FrontRight, M::FrontCenter, M::LowFrequency,
                            M::BackLeft, M::BackRight);
        case 8: return mask(M::FrontLeft, M::FrontRight, M::FrontCenter, M::LowFrequency,
                            M::BackLeft, M::BackRight, M::SideLeft, M::SideRight);
        default: return M::Unspecified;
    }
}

// Owns the Oboe stream. Only the control thread opens and closes it.
class Output final : public oboe::AudioStreamDataCallback, public oboe::AudioStreamErrorCallback {
public:
    // Returns once the first stream runs, or false after giving up on it. ME_CHANNELS_DEVICE: stereo, then whatever
    // the current track has (au_set_source_layout()).
    bool start(int channels) {
        {
            std::lock_guard<std::mutex> lock(mutex_);
            follow_ = channels == ME_CHANNELS_DEVICE;
            channels_ = follow_ ? 2 : channels;
            switchTo_ = 0;
            retiring_ = nullptr;
            quit_ = false;
            lost_ = false;
            disconnect_ = false;
            woken_ = false;
            started_ = false;
            info_ = {};
        }
        limit_ = 8;
        retryWait_ = kFirstRetry;
        callbacks_ = 0;
        frames_ = 0;
        soundFrames_ = 0;
        thread_ = std::thread([this] { run(); });
        std::unique_lock<std::mutex> lock(mutex_);
        changed_.wait(lock, [this] { return started_; });
        return info_.open != 0;
    }

    // No callback runs after this returns.
    void stop() {
        {
            std::lock_guard<std::mutex> lock(mutex_);
            quit_ = true;
        }
        changed_.notify_all();
        if (thread_.joinable()) thread_.join();
    }

    // Whether the system may spatialize the stream; a change opens a new one.
    void setSpatial(bool spatial) {
        {
            std::lock_guard<std::mutex> lock(mutex_);
            if (spatial_.exchange(spatial) == spatial) return;
            disconnect_ = true;
        }
        changed_.notify_all();
    }

    void disconnectForTest() {
        {
            std::lock_guard<std::mutex> lock(mutex_);
            disconnect_ = true;
        }
        changed_.notify_all();
    }

    // A command of the player: a resting stream runs again for it.
    void wake() {
        {
            std::lock_guard<std::mutex> lock(mutex_);
            woken_ = true;
        }
        changed_.notify_all();
    }

    // Odd while the callback renders and counts, and different after each callback.
    uint32_t renderSequence() const { return sequence_.load(std::memory_order_acquire); }

    me_output_t info() {
        std::lock_guard<std::mutex> lock(mutex_);
        me_output_t out = info_;
        out.callbacks = callbacks_.load(std::memory_order_relaxed);
        out.frames = frames_.load(std::memory_order_relaxed);
        out.sound_frames = soundFrames_.load(std::memory_order_relaxed);
        return out;
    }

    // Real-time thread: no allocation, lock, I/O, logging or JNI here.
    oboe::DataCallbackResult onAudioReady(oboe::AudioStream *stream, void *data, int32_t frames) override {
        const int channels = stream->getChannelCount();
        auto *samples = static_cast<float *>(data);
        sequence_.fetch_add(1, std::memory_order_acq_rel);
        // A stream about to be replaced only plays out what it has: the new one renders.
        if (retiring_.load(std::memory_order_acquire) == stream ||
            au_render(samples, frames, channels, stream->getSampleRate()) < 0) {
            std::memset(samples, 0, sizeof(float) * frames * channels);
        } else if (follow_) {
            const int wanted = au_get_source_layout();
            if (wanted > 0 && wanted != channels) {
                mark_.store(stream->getFramesWritten() + frames, std::memory_order_relaxed);
                retiring_.store(stream, std::memory_order_release);
                switchTo_.store(wanted, std::memory_order_release);
                changed_.notify_all();   // without the lock: a missed wake is taken up at the next tick
            }
        }
        int64_t sound = 0;
        for (int32_t frame = 0; frame < frames; ++frame) {
            for (int channel = 0; channel < channels; ++channel) {
                if (samples[frame * channels + channel] != 0.0f) {
                    ++sound;
                    break;
                }
            }
        }
        callbacks_.fetch_add(1, std::memory_order_relaxed);
        frames_.fetch_add(frames, std::memory_order_relaxed);
        soundFrames_.fetch_add(sound, std::memory_order_relaxed);
        sequence_.fetch_add(1, std::memory_order_release);
        return oboe::DataCallbackResult::Continue;
    }

    // Oboe's error thread, after it closed the stream: only flag it for the control thread.
    void onErrorAfterClose(oboe::AudioStream *stream, oboe::Result) override {
        {
            std::lock_guard<std::mutex> lock(mutex_);
            if (stream != current_) return;
            lost_ = true;
        }
        changed_.notify_all();
    }

private:
    std::shared_ptr<oboe::AudioStream> open(int channels) {
        const int most = refuseAbove.load();
        if (refuseOutput.load() || (most > 0 && channels > most)) return nullptr;
        oboe::AudioStreamBuilder builder;
        builder.setDirection(oboe::Direction::Output)
            ->setFormat(oboe::AudioFormat::Float)
            ->setFormatConversionAllowed(true)
            ->setSharingMode(oboe::SharingMode::Shared)
            // The deep buffer: the low latency mixer costs far more power, and music does not need it.
            ->setPerformanceMode(oboe::PerformanceMode::PowerSaving)
            ->setUsage(oboe::Usage::Media)
            ->setContentType(oboe::ContentType::Music)
            ->setSpatializationBehavior(spatial_.load() ? oboe::SpatializationBehavior::Auto
                                                        : oboe::SpatializationBehavior::Never)
            ->setDataCallback(this)
            ->setErrorCallback(this);
        channels = streamChannels(channels);
        if (channels > 0) builder.setChannelCount(channels);
        if (channels > 2) builder.setChannelMask(channelMask(channels));
        std::shared_ptr<oboe::AudioStream> stream;
        const oboe::Result result = builder.openStream(stream);
        if (result != oboe::Result::OK) {
            __android_log_print(ANDROID_LOG_WARN, "MornyeEngine", "open: %s", oboe::convertToText(result));
            return nullptr;
        }
        if (follow_ && channels > 0 && stream->getChannelCount() != channels) {
            stream->close();
            return nullptr;
        }
        // A tenth of a second at most: a pause or the volume is heard late by what is buffered.
        stream->setBufferSizeInFrames(std::max(stream->getSampleRate() / 10, 2 * stream->getFramesPerBurst()));
        // A multichannel device default has no known order: ask again with the mask of that count.
        if (channels == 0 && stream->getChannelCount() > 2) {
            const int count = std::min(stream->getChannelCount(), 8);
            stream->close();
            return open(count);
        }
        return stream;
    }

    static void close(std::shared_ptr<oboe::AudioStream> &stream) {
        if (!stream) return;
        stream->stop();
        stream->close();
        stream.reset();
    }

    // The route did not take more than `channels`: FFaudio mixes down to that. More is tried again later,
    // since the failure may be a passing one. Control thread.
    void cap(int channels) {
        limit_ = std::max(2, channels);
        au_set_source_layout(limit_);
        backOff();
    }

    void backOff() {
        retryAt_ = std::chrono::steady_clock::now() + retryWait_;
        retryWait_ = std::min(retryWait_ * 2, kLastRetry);
    }

    // Opens, without starting, a stream with more channels than the cap; raises the cap if the route takes it.
    void retryMoreChannels() {
        for (const int more : {8, 6}) {
            if (more <= limit_) break;
            auto probe = open(more);
            if (!probe) continue;
            close(probe);
            au_set_source_layout(limit_ = more);   // the callback asks for the track's layout again
            break;
        }
        backOff();
    }

    // The old stream plays what it was given, up to `mark`.
    static void drain(oboe::AudioStream &stream, int64_t mark) {
        const int rate = std::max(1, stream.getSampleRate());
        const auto limit = std::chrono::steady_clock::now() +
            std::chrono::milliseconds(stream.getBufferSizeInFrames() * 1000LL / rate + 200);
        while (stream.getState() == oboe::StreamState::Started && stream.getFramesRead() < mark &&
               std::chrono::steady_clock::now() < limit) {
            std::this_thread::sleep_for(std::chrono::milliseconds(5));
        }
    }

    void publish(oboe::AudioStream *stream) {   // mutex_ held
        current_ = stream;
        info_.open = stream != nullptr;
        if (!stream) return;
        info_.sample_rate = stream->getSampleRate();
        info_.channels = stream->getChannelCount();
        info_.channel_mask = static_cast<int32_t>(stream->getChannelMask());
        info_.frames_per_burst = stream->getFramesPerBurst();
        info_.buffer_size = stream->getBufferSizeInFrames();
        info_.buffer_capacity = stream->getBufferCapacityInFrames();
        info_.audio_api = static_cast<int32_t>(stream->getAudioApi());
        info_.sharing_mode = static_cast<int32_t>(stream->getSharingMode());
        info_.performance_mode = static_cast<int32_t>(stream->getPerformanceMode());
        info_.device_id = stream->getDeviceId();
        info_.spatial = static_cast<int32_t>(stream->getSpatializationBehavior());
        info_.underruns = -1;
        info_.latency_ms = 0;
        latency_ = 0;
        latencies_ = 0;
    }

    void run() {
        std::shared_ptr<oboe::AudioStream> stream;
        int failures = 0;
        bool first = true;
        // A paused stream keeps its device and lets it sleep.
        bool resting = false;
        auto quietSince = std::chrono::steady_clock::now();
        std::unique_lock<std::mutex> lock(mutex_);
        while (!quit_) {
            if (disconnect_ || lost_) {
                disconnect_ = lost_ = false;
                publish(nullptr);
                lock.unlock();
                close(stream);
                switchTo_ = 0;
                retiring_ = nullptr;
                if (follow_) au_set_source_layout(limit_ = 8);   // another route may take more channels
                retryWait_ = kFirstRetry;
                lock.lock();
                failures = 0;
                continue;
            }
            if (!stream) {
                int channels = channels_;
                lock.unlock();
                auto opened = open(channels);
                if (!opened && follow_) {
                    // Fewer channels, if the route takes those. A failure of the whole output caps nothing.
                    for (const int fewer : {6, 2}) {
                        if (fewer < channels && (opened = open(fewer))) {
                            cap(channels = fewer);
                            break;
                        }
                    }
                }
                lock.lock();
                channels_ = channels;
                if (opened) {
                    publish(opened.get());   // before the start: an error may come at once
                    lock.unlock();
                    const bool running = opened->requestStart() == oboe::Result::OK;
                    lock.lock();
                    if (running) {
                        stream = std::move(opened);
                        resting = false;
                        quietSince = std::chrono::steady_clock::now();
                        failures = 0;
                        if (!first) ++info_.reopen_count;
                    } else {
                        publish(nullptr);
                        lock.unlock();
                        close(opened);
                        lock.lock();
                        ++failures;
                    }
                } else {
                    ++failures;
                }
                // The first open reports at once; me_init() fails instead of waiting for retries.
                if (first) {
                    first = false;
                    started_ = true;
                    changed_.notify_all();
                    if (!stream) break;
                }
                if (stream) continue;
            } else if (int to = switchTo_.exchange(0, std::memory_order_acquire); to > 0) {
                // The current track has other channels: a stream of its layout, after this one has played out.
                lock.unlock();
                auto opened = open(to);
                // 7.1 on a route that takes 5.1 at most
                if (!opened && to > 6 && stream->getChannelCount() != 6 && (opened = open(6))) cap(to = 6);
                if (opened) {
                    drain(*stream, mark_.load(std::memory_order_relaxed));
                    lock.lock();
                    publish(nullptr);
                    lock.unlock();
                    close(stream);
                    retiring_ = nullptr;
                    lock.lock();
                    channels_ = to;
                    publish(opened.get());
                    lock.unlock();
                    const bool running = opened->requestStart() == oboe::Result::OK;
                    lock.lock();
                    if (running) {
                        stream = std::move(opened);
                        resting = false;
                        quietSince = std::chrono::steady_clock::now();
                        ++info_.reopen_count;
                    } else {
                        publish(nullptr);
                        lock.unlock();
                        close(opened);
                        lock.lock();
                    }
                } else if (to > 2 && stream->getChannelCount() < to) {
                    cap(stream->getChannelCount());   // the old stream plays it mixed down
                    retiring_ = nullptr;
                    lock.lock();
                } else {
                    close(stream);   // the regular open and its retries
                    retiring_ = nullptr;
                    lock.lock();
                    publish(nullptr);
                    channels_ = to;
                }
                continue;
            } else {
                const bool woken = std::exchange(woken_, false);
                lock.unlock();
                const auto now = std::chrono::steady_clock::now();
                if (woken || !playerIsQuiet()) quietSince = now;
                const bool rest = now - quietSince >= kRestAfter;
                if (rest != resting) {
                    const oboe::Result result = rest ? stream->requestPause() : stream->requestStart();
                    if (result == oboe::Result::OK) {
                        resting = rest;
                    } else if (!rest) {
                        // It does not come back: a new one does.
                        __android_log_print(ANDROID_LOG_WARN, "MornyeEngine", "resume: %s",
                                            oboe::convertToText(result));
                        lock.lock();
                        lost_ = true;
                        continue;
                    }
                }
                if (follow_ && limit_ < 8 && !rest && now >= retryAt_) retryMoreChannels();
                const auto latency = stream->calculateLatencyMillis();
                const auto underruns = stream->getXRunCount();
                const int bufferSize = stream->getBufferSizeInFrames();
                lock.lock();
                if (latency) {
                    // One reading swings by a burst or two with its moment between callbacks,
                    // and the position would swing with it: the mean of the last readings.
                    latencies_ = std::min(latencies_ + 1, 8);
                    latency_ += (std::clamp(latency.value(), 0.0, 10000.0) - latency_) / latencies_;
                    au_set_render_latency(latency_ / 1000.0);
                    info_.latency_ms = static_cast<int32_t>(latency_);
                }
                if (underruns) info_.underruns = underruns.value();
                info_.buffer_size = bufferSize;
            }
            const std::chrono::milliseconds wait = !stream && failures >= kOpenAttempts
                ? std::chrono::milliseconds(kSlowRetry) : kTick;
            changed_.wait_for(lock, wait, [this, &stream] {
                return quit_ || disconnect_ || lost_ || ((woken_ || switchTo_) && stream);
            });
        }
        publish(nullptr);
        started_ = true;
        changed_.notify_all();
        lock.unlock();
        close(stream);
    }

    std::thread thread_;
    std::mutex mutex_;
    std::condition_variable changed_;
    bool quit_ = false, lost_ = false, disconnect_ = false, started_ = false, woken_ = false;
    int channels_ = 0;
    bool follow_ = false;                          // set before the control thread starts
    // What the route is asked for at most, and when more is tried again; only the control thread's.
    int limit_ = 8;
    std::chrono::milliseconds retryWait_ = kFirstRetry;
    std::chrono::steady_clock::time_point retryAt_;
    std::atomic<int> switchTo_{0};                 // channels the callback asks a new stream for
    std::atomic<oboe::AudioStream *> retiring_{nullptr};
    std::atomic<int64_t> mark_{0};                 // the last frame of the retiring stream that has audio
    std::atomic<bool> spatial_{true};
    oboe::AudioStream *current_ = nullptr;
    me_output_t info_{};
    double latency_ = 0;                           // ms, mean of the last latencies_ readings
    int latencies_ = 0;
    std::atomic<int64_t> callbacks_{0}, frames_{0}, soundFrames_{0};
    std::atomic<uint32_t> sequence_{0};
};

std::mutex api;          // every call but the audio callback; not held while a render or decode runs
bool initialized = false;
bool offline = false;
// Offline renders and decodes run outside `api`, so that me_shutdown() can end them; it waits for these counts.
bool closing = false;
int renders = 0, decodes = 0;    // decodes: opened, not yet closed
uint32_t shutdowns = 0;
std::set<AuDecoder *> decoders;
// Opens that can be ended: of me_decode(), and of me_decoder_open() by ticket. Guarded by `api`.
using Cancel = std::shared_ptr<std::atomic<bool>>;
std::set<Cancel> opening;
std::map<int32_t, Cancel> tickets;
int32_t lastTicket = 0;
std::condition_variable idle;
std::mutex rendering;    // FFaudio renders on one thread at a time
// Never destroyed: a late Oboe error callback must find it.
Output &output() {
    static Output *instance = new Output();
    return *instance;
}

bool librariesMatchHeaders() {
    return AV_VERSION_MAJOR(avutil_version()) == LIBAVUTIL_VERSION_MAJOR &&
        AV_VERSION_MAJOR(avcodec_version()) == LIBAVCODEC_VERSION_MAJOR &&
        AV_VERSION_MAJOR(avformat_version()) == LIBAVFORMAT_VERSION_MAJOR &&
        AV_VERSION_MAJOR(avfilter_version()) == LIBAVFILTER_VERSION_MAJOR &&
        AV_VERSION_MAJOR(swresample_version()) == LIBSWRESAMPLE_VERSION_MAJOR;
}

int cancelled(void *flag) { return static_cast<std::atomic<bool> *>(flag)->load(); }

// au_decoder_open() that ends when `cancel` is set.
AuDecoder *openDecoder(const char *path, int sample_rate, const Cancel &cancel, int *error) {
    AuDecodeOptions *options = au_decode_options_create();
    if (!options) {
        *error = AU_ERR_NO_MEMORY;
        return nullptr;
    }
    *error = au_decode_options_set_format(options, 0, sample_rate);
    if (cancel) au_decode_options_set_cancel(options, cancelled, cancel.get());
    AuDecoder *decoder = *error == AU_OK ? au_decoder_open(path, options, error) : nullptr;
    au_decode_options_free(options);
    return decoder;
}

// Guarded by `api`: the paths of the tracks the player holds.
std::map<int32_t, std::string> tracks;

bool playerIsQuiet() {
    // me_shutdown() holds `api` while it waits for the output's thread: never wait for it here.
    std::unique_lock<std::mutex> lock(api, std::try_to_lock);
    if (!lock || !initialized || closing) return false;
    if (tracks.empty()) return true;
    AuStatus status;
    au_get_status(&status);
    return status.paused != 0;
}

template <typename Play>
int32_t add(const char *path, Play play) {
    mornye_net_take_lost(path);   // a mark from an earlier try
    const int32_t handle = play(path, nullptr);
    if (handle > 0) tracks[handle] = path;
    return handle;
}

// Equal power, scaled so both sides of a crossfade together never pass 1; the mixer mirrors it for the fade-out
float limitedEqualPower(float t, void *) {
    const float in = std::sin(t * 1.57079632679f);
    return in / std::fmax(1.0f, in + std::cos(t * 1.57079632679f));
}

// FFaudio says this, after the path, of a file that stops short. It keeps 255 characters of the message.
bool saysTruncated(const char *message, const std::string &path) {
    static const std::string marker = ": the audio ends before its declared length";
    const size_t length = message ? std::strlen(message) : 0;
    if (length >= marker.size() && marker == message + length - marker.size()) return true;
    // Cut off, down to the path itself: the caller rules out a read error, which starts the same way.
    return length == 255 && (path + marker).compare(0, length, message) == 0;
}

template <typename Call>
int withPlayer(Call call) {
    std::lock_guard<std::mutex> lock(api);
    return initialized && !closing ? call() : AU_ERR_NOT_INITIALIZED;
}

// A command that changes what is heard: a resting output runs for it.
template <typename Call>
int command(Call call) {
    const int result = withPlayer(call);
    output().wake();
    return result;
}

}  // namespace

int me_init(int channels) {
    std::lock_guard<std::mutex> lock(api);
    if (initialized) return AU_ERR_ALREADY_INITIALIZED;
    if (channels < ME_OFFLINE || channels > 8) return AU_ERR_INVALID_ARGUMENT;
    if (!librariesMatchHeaders()) return AU_ERR_UNSUPPORTED;
    int result = au_set_hint(AU_HINT_OUTPUT, "application");
    if (result != AU_OK) return result;
    au_set_voice_dsp(voiceProcess, voiceMoved);
    au_set_source_layout(channels == ME_CHANNELS_DEVICE ? 8 : 0);
    result = au_init("Mornye", nullptr, nullptr);
    if (result != AU_OK) return result;
    offline = channels == ME_OFFLINE;
    if (!offline && !output().start(channels)) {
        output().stop();
        au_shutdown();
        return AU_ERR_DEVICE;
    }
    tracks.clear();
    initialized = true;
    return AU_OK;
}

int me_shutdown(void) {
    std::unique_lock<std::mutex> lock(api);
    if (!initialized || closing) return AU_ERR_NOT_INITIALIZED;
    closing = true;
    ++shutdowns;
    // The stream and its callback end first: nothing may render during au_shutdown().
    if (!offline) output().stop();
    // A render waiting for a stalled source ends with au_stop(), a decode with its interrupt
    do {
        au_stop();
        for (const Cancel &cancel : opening) cancel->store(true);
        for (AuDecoder *decoder : decoders) au_decoder_interrupt(decoder);
    } while (!idle.wait_for(lock, std::chrono::milliseconds(50), [] { return renders == 0 && decodes == 0; }));
    const int result = au_shutdown();
    dsp.reset();
    output().setSpatial(true);
    initialized = false;
    closing = false;
    return result;
}

int32_t me_play(const char *path) { return command([&] { return add(path, au_play); }); }
int32_t me_queue(const char *path) { return command([&] { return add(path, au_queue); }); }
int32_t me_queue_mix(const char *path, double start, double fade, int limit_sum) {
    if (!std::isfinite(start) || start < 0 || !std::isfinite(fade) || fade < 0) return AU_ERR_INVALID_ARGUMENT;
    return command([&] {
        AuPlayOptions *options = au_play_options_create();
        if (!options) return static_cast<int32_t>(AU_ERR_NO_MEMORY);
        AuFade curve{};
        curve.seconds = fade;
        curve.curve = limit_sum ? AU_FADE_CUSTOM : AU_FADE_EQUAL_POWER;
        if (limit_sum) curve.custom = limitedEqualPower;
        int32_t handle = au_play_options_set_fade_in(options, &curve);
        if (handle == AU_OK) {
            mornye_net_take_lost(path);
            handle = au_queue(path, options);
        }
        au_play_options_free(options);
        if (handle > 0) {
            tracks[handle] = path;
            if (start > 0) au_seek_track(handle, start);
        }
        return handle;
    });
}

int me_pause(int paused) { return command([&] { return au_pause(paused != 0); }); }
int me_seek(double seconds) { return command([&] { return au_seek(seconds); }); }
int me_skip(void) { return command([] { return au_skip(); }); }
int me_stop(void) { return command([] { return au_stop(); }); }
int me_clear_queue(void) { return command([] { return au_clear_queue(); }); }
int me_set_speed(double speed, int keep_pitch) {
    return command([&] { return au_set_speed(speed, keep_pitch != 0); });
}
int me_set_volume(float gain) { return withPlayer([&] { return au_set_volume(gain); }); }

int me_get_status(me_status_t *out) {
    return withPlayer([&] {
        AuStatus status;
        au_get_status(&status);
        *out = {status.handle, status.position, status.duration, status.paused,
                status.sample_rate, status.channels};
        return static_cast<int>(AU_OK);
    });
}

int me_poll_event(me_event_t *out) {
    return withPlayer([&] {
        AuEvent event;
        if (!au_poll_event(&event)) return 0;
        *out = {event.type, event.handle, 0, 0, -1, 0};
        const auto track = tracks.find(event.handle);
        if (event.type == AU_EVENT_TRACK_ENDED) {
            out->reason = event.data.ended.reason;
            out->error = event.data.ended.error;
            if (track != tracks.end()) {
                const std::string &path = track->second;
                const int failed = mornye_net_take_lost(path.c_str());
                if (au_is_network_url(path.c_str())) {
                    // FFaudio ends a stream it gave up on, or whose HLS segments are gone, as finished;
                    // one that broke before its format was known it calls unsupported.
                    if ((failed & ~MORNYE_NET_PROBE) && out->reason == AU_END_FINISHED) {
                        out->reason = AU_END_ERROR;
                        out->error = AU_ERR_FILE;
                    } else if (failed && out->error == AU_ERR_UNSUPPORTED) {
                        out->error = AU_ERR_FILE;
                    }
                } else if (out->error == AU_ERR_FILE && !(failed & MORNYE_NET_READ)
                        // The message carries the path and goes no further; it alone names the truncation.
                        && saysTruncated(event.data.ended.message, path)) {
                    out->error = ME_ERR_TRUNCATED;
                }
                tracks.erase(track);
            }
        } else if (event.type == AU_EVENT_TRACK_OPENED) {
            out->duration = event.data.opened.duration;
            out->live = event.data.opened.live;
        } else if (event.type == AU_EVENT_DURATION) {
            out->duration = event.data.duration.seconds;
        }
        return 1;
    });
}

int me_get_output(me_output_t *out) {
    return withPlayer([&] {
        // All counters of one instant: read again while a callback ran in between, for 20 ms at most.
        int64_t missing[3] = {};
        for (int attempt = 0;; ++attempt) {
            const uint32_t before = output().renderSequence();
            *out = offline ? me_output_t{} : output().info();
            au_get_shortfall(missing);
            std::atomic_thread_fence(std::memory_order_acquire);
            if ((!(before & 1) && output().renderSequence() == before) || attempt == 200) break;
            std::this_thread::sleep_for(std::chrono::microseconds(100));
        }
        out->shortfall_frames = missing[0];
        out->start_frames = missing[1];
        out->network_frames = missing[2];
        return static_cast<int>(AU_OK);
    });
}

int me_set_track_end(int32_t handle, double seconds) {
    return withPlayer([&] {
        return tracks.count(handle) ? au_set_track_end(handle, seconds) : static_cast<int>(AU_ERR_INVALID_ARGUMENT);
    });
}

int me_set_track_speed(int32_t handle, double factor) {
    return withPlayer([&] {
        return tracks.count(handle) ? au_set_track_speed(handle, factor) : static_cast<int>(AU_ERR_INVALID_ARGUMENT);
    });
}

int me_set_track_gain(int32_t handle, float gain) {
    return withPlayer([&] {
        return tracks.count(handle) ? au_set_track_gain(handle, gain) : static_cast<int>(AU_ERR_INVALID_ARGUMENT);
    });
}

int me_set_track_filters(int32_t handle, const char *filters) {
    return withPlayer([&] {
        return tracks.count(handle) ? au_set_track_filters(handle, filters ? filters : "")
                                    : static_cast<int>(AU_ERR_INVALID_ARGUMENT);
    });
}

int me_finish_fade(void) { return withPlayer([&] { return au_finish_fade(); }); }

int me_set_equalizer(const double *values, int count) {
    return withPlayer([&] {
        return static_cast<int>(dsp.configure(values, count) ? AU_OK : AU_ERR_INVALID_ARGUMENT);
    });
}

int me_set_pitch(double factor) { return withPlayer([&] { return au_set_pitch(factor); }); }

int me_set_skip_silence(int skip) { return withPlayer([&] { return au_set_skip_silence(skip != 0); }); }

int me_set_spatial(int spatial) {
    return withPlayer([&] {
        output().setSpatial(spatial != 0);
        return static_cast<int>(AU_OK);
    });
}

int me_set_filters(const char *filters) { return withPlayer([&] { return au_set_filters(filters); }); }

int me_debug_gain_cache_keeps(const char *path) {
    return withPlayer([&] {
        const AuReplayGain gain{};
        au_gain_cache_set(path, &gain);
        AuReplayGain kept;
        return static_cast<int>(au_gain_cache_get(path, &kept));
    });
}

int me_set_crossfade(double seconds) {
    return withPlayer([&] {
        AuCrossfade config{};
        config.on_track_end.seconds = seconds;
        config.on_track_end.curve = AU_FADE_LINEAR;
        return au_set_crossfade(&config);
    });
}

int me_render_offline(float *out, int frames, int channels, int sample_rate) {
    {
        std::lock_guard<std::mutex> lock(api);
        if (!initialized || closing) return AU_ERR_NOT_INITIALIZED;
        if (!offline) return AU_ERR_UNSUPPORTED;
        ++renders;
    }
    int result = AU_ERR_NOT_INITIALIZED;
    {
        std::lock_guard<std::mutex> one(rendering);
        bool open;
        {
            std::lock_guard<std::mutex> lock(api);
            open = !closing;
        }
        if (open) result = au_render_offline(out, frames, channels, sample_rate);
    }
    std::lock_guard<std::mutex> lock(api);
    --renders;
    idle.notify_all();
    return result;
}

int64_t me_decode(const char *path) {
    const auto cancel = std::make_shared<std::atomic<bool>>(false);
    // me_shutdown() waits for a network open, which ends at once; a descriptor read blocked in the kernel would
    // hold it, so such an open is only asked to end.
    const bool awaited = path && au_is_network_url(path);
    uint32_t generation;
    {
        std::lock_guard<std::mutex> lock(api);
        if (!initialized || closing) return AU_ERR_NOT_INITIALIZED;
        generation = shutdowns;
        opening.insert(cancel);
        if (awaited) ++decodes;
    }
    int error = AU_OK;
    AuDecoder *decoder = openDecoder(path, 0, cancel, &error);
    {
        std::lock_guard<std::mutex> lock(api);
        opening.erase(cancel);
        if (awaited) --decodes;
        idle.notify_all();
        if (!decoder) return error;
        if (generation != shutdowns) au_decoder_interrupt(decoder);
        ++decodes;
        decoders.insert(decoder);
    }
    std::vector<float> block(4096 * static_cast<size_t>(au_decoder_channels(decoder)));
    int64_t total = 0;
    int got;
    while ((got = au_decoder_read(decoder, block.data(), 4096)) > 0) total += got;
    if (got < 0) total = got;
    {
        std::lock_guard<std::mutex> lock(api);
        decoders.erase(decoder);   // before the close: no interrupt may come during it
    }
    au_decoder_close(decoder);
    std::lock_guard<std::mutex> lock(api);
    --decodes;
    idle.notify_all();
    return total;
}

int32_t me_decoder_ticket(void) {
    std::lock_guard<std::mutex> lock(api);
    lastTicket = lastTicket == INT32_MAX ? 1 : lastTicket + 1;
    tickets[lastTicket] = std::make_shared<std::atomic<bool>>(false);
    return lastTicket;
}

void me_decoder_cancel_open(int32_t ticket) {
    std::lock_guard<std::mutex> lock(api);
    const auto found = tickets.find(ticket);
    if (found != tickets.end()) found->second->store(true);
}

me_decoder_t *me_decoder_open(const char *path, int sample_rate, me_pcm_format_t *format, int *error,
                              int32_t ticket) {
    Cancel cancel;
    {
        std::lock_guard<std::mutex> lock(api);
        const auto found = tickets.find(ticket);
        if (found != tickets.end()) cancel = found->second;
    }
    int result = librariesMatchHeaders() ? AU_OK : AU_ERR_UNSUPPORTED;
    if (result == AU_OK && cancel && cancel->load()) result = AU_ERR_CANCELLED;
    AuDecoder *decoder = result == AU_OK ? openDecoder(path, sample_rate, cancel, &result) : nullptr;
    {
        std::lock_guard<std::mutex> lock(api);
        tickets.erase(ticket);
    }
    if (decoder) {
        *format = {au_decoder_channels(decoder), au_decoder_sample_rate(decoder), au_decoder_duration(decoder)};
    }
    if (error) *error = result;
    return reinterpret_cast<me_decoder_t *>(decoder);
}

int me_decoder_read(me_decoder_t *decoder, float *out, int frames) {
    return au_decoder_read(reinterpret_cast<AuDecoder *>(decoder), out, frames);
}

int me_decoder_seek(me_decoder_t *decoder, double seconds) {
    return au_decoder_seek(reinterpret_cast<AuDecoder *>(decoder), seconds);
}

void me_decoder_interrupt(me_decoder_t *decoder) {
    au_decoder_interrupt(reinterpret_cast<AuDecoder *>(decoder));
}

void me_decoder_close(me_decoder_t *decoder) { au_decoder_close(reinterpret_cast<AuDecoder *>(decoder)); }

void me_debug_refuse_output(int refuse) { refuseOutput = refuse != 0; }

void debugRefuseAbove(int channels) { refuseAbove = channels; }

int me_debug_ffmpeg_log_level(void) { return av_log_get_level(); }

int me_debug_disconnect(void) {
    return withPlayer([] {
        if (offline) return static_cast<int>(AU_ERR_UNSUPPORTED);
        output().disconnectForTest();
        return static_cast<int>(AU_OK);
    });
}
