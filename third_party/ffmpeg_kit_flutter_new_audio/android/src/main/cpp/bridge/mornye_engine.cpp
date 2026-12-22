/* Mornye audio engine: FFaudio played through Oboe. Copyright (c) 2026 Mornye. GPL-3.0-or-later. */
#include "mornye_engine.h"

#include <ffaudio.h>
#include <oboe/Oboe.h>

extern "C" {
#include <libavcodec/avcodec.h>
#include <libavfilter/avfilter.h>
#include <libavformat/avformat.h>
#include <libavutil/avutil.h>
#include <libswresample/swresample.h>
}

#include <android/log.h>

#include <algorithm>
#include <atomic>
#include <chrono>
#include <condition_variable>
#include <cstring>
#include <memory>
#include <mutex>
#include <thread>

namespace {

constexpr auto kTick = std::chrono::milliseconds(250);
constexpr int kOpenAttempts = 20;

// Android has no mask with FFaudio's 5 or 7 channel order: render into the 5.1 or 7.1 layout instead.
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
        case 6: return mask(M::FrontLeft, M::FrontRight, M::FrontCenter, M::LowFrequency,
                            M::SideLeft, M::SideRight);
        case 8: return mask(M::FrontLeft, M::FrontRight, M::FrontCenter, M::LowFrequency,
                            M::BackLeft, M::BackRight, M::SideLeft, M::SideRight);
        default: return M::Unspecified;
    }
}

// Owns the Oboe stream. Only the control thread opens and closes it.
class Output final : public oboe::AudioStreamDataCallback, public oboe::AudioStreamErrorCallback {
public:
    // Returns once the first stream runs, or false after giving up on it.
    bool start(int channels) {
        {
            std::lock_guard<std::mutex> lock(mutex_);
            channels_ = channels;
            quit_ = false;
            lost_ = false;
            disconnect_ = false;
            started_ = false;
            info_ = {};
        }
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

    void disconnectForTest() {
        {
            std::lock_guard<std::mutex> lock(mutex_);
            disconnect_ = true;
        }
        changed_.notify_all();
    }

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
        if (au_render(samples, frames, channels, stream->getSampleRate()) < 0) {
            std::memset(samples, 0, sizeof(float) * frames * channels);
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
        oboe::AudioStreamBuilder builder;
        builder.setDirection(oboe::Direction::Output)
            ->setFormat(oboe::AudioFormat::Float)
            ->setFormatConversionAllowed(true)
            ->setSharingMode(oboe::SharingMode::Shared)
            ->setPerformanceMode(oboe::PerformanceMode::None)
            ->setUsage(oboe::Usage::Media)
            ->setContentType(oboe::ContentType::Music)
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
        info_.underruns = -1;
        info_.latency_ms = 0;
    }

    void run() {
        std::shared_ptr<oboe::AudioStream> stream;
        int failures = 0;
        bool first = true;
        std::unique_lock<std::mutex> lock(mutex_);
        while (!quit_) {
            if (disconnect_ || lost_) {
                disconnect_ = lost_ = false;
                publish(nullptr);
                lock.unlock();
                close(stream);
                lock.lock();
                failures = 0;
                continue;
            }
            if (!stream && failures < kOpenAttempts) {
                const int channels = channels_;
                lock.unlock();
                auto opened = open(channels);
                lock.lock();
                if (opened) {
                    publish(opened.get());   // before the start: an error may come at once
                    lock.unlock();
                    const bool running = opened->requestStart() == oboe::Result::OK;
                    lock.lock();
                    if (running) {
                        stream = std::move(opened);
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
            } else if (stream) {
                lock.unlock();
                const auto latency = stream->calculateLatencyMillis();
                const auto underruns = stream->getXRunCount();
                const int bufferSize = stream->getBufferSizeInFrames();
                if (latency) au_set_render_latency(std::clamp(latency.value() / 1000.0, 0.0, 10.0));
                lock.lock();
                if (latency) info_.latency_ms = static_cast<int32_t>(latency.value());
                if (underruns) info_.underruns = underruns.value();
                info_.buffer_size = bufferSize;
            }
            changed_.wait_for(lock, kTick, [this] { return quit_ || disconnect_ || lost_; });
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
    bool quit_ = false, lost_ = false, disconnect_ = false, started_ = false;
    int channels_ = 0;
    oboe::AudioStream *current_ = nullptr;
    me_output_t info_{};
    std::atomic<int64_t> callbacks_{0}, frames_{0}, soundFrames_{0};
};

std::mutex api;          // every call but the audio callback
bool initialized = false;
bool offline = false;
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

template <typename Call>
int withPlayer(Call call) {
    std::lock_guard<std::mutex> lock(api);
    return initialized ? call() : AU_ERR_NOT_INITIALIZED;
}

}  // namespace

int me_init(int channels) {
    std::lock_guard<std::mutex> lock(api);
    if (initialized) return AU_ERR_ALREADY_INITIALIZED;
    if (channels < ME_OFFLINE || channels > 8) return AU_ERR_INVALID_ARGUMENT;
    if (!librariesMatchHeaders()) return AU_ERR_UNSUPPORTED;
    int result = au_set_hint(AU_HINT_OUTPUT, "application");
    if (result != AU_OK) return result;
    result = au_init("Mornye", nullptr, nullptr);
    if (result != AU_OK) return result;
    offline = channels == ME_OFFLINE;
    if (!offline && !output().start(channels)) {
        output().stop();
        au_shutdown();
        return AU_ERR_DEVICE;
    }
    initialized = true;
    return AU_OK;
}

int me_shutdown(void) {
    std::lock_guard<std::mutex> lock(api);
    if (!initialized) return AU_ERR_NOT_INITIALIZED;
    // The stream and its callback end first: nothing may render during au_shutdown().
    if (!offline) output().stop();
    initialized = false;
    return au_shutdown();
}

int32_t me_play(const char *path) { return withPlayer([&] { return au_play(path, nullptr); }); }
int32_t me_queue(const char *path) { return withPlayer([&] { return au_queue(path, nullptr); }); }
int me_pause(int paused) { return withPlayer([&] { return au_pause(paused != 0); }); }
int me_seek(double seconds) { return withPlayer([&] { return au_seek(seconds); }); }
int me_skip(void) { return withPlayer([] { return au_skip(); }); }
int me_stop(void) { return withPlayer([] { return au_stop(); }); }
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
        *out = {event.type, event.handle, 0, 0};
        if (event.type == AU_EVENT_TRACK_ENDED) {
            out->reason = event.data.ended.reason;
            out->error = event.data.ended.error;
        }
        return 1;
    });
}

int me_get_output(me_output_t *out) {
    return withPlayer([&] {
        *out = offline ? me_output_t{} : output().info();
        return static_cast<int>(AU_OK);
    });
}

int me_render_offline(float *out, int frames, int channels, int sample_rate) {
    return withPlayer([&] {
        return offline ? au_render_offline(out, frames, channels, sample_rate) : AU_ERR_UNSUPPORTED;
    });
}

int me_debug_disconnect(void) {
    return withPlayer([] {
        if (offline) return static_cast<int>(AU_ERR_UNSUPPORTED);
        output().disconnectForTest();
        return static_cast<int>(AU_OK);
    });
}
