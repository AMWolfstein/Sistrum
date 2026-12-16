#include "audio_dsp.h"
#ifdef __ANDROID__
#include <aaudio/AAudio.h>
#endif
#include <jni.h>
#include <unistd.h>

#include <algorithm>
#include <array>
#include <atomic>
#include <chrono>
#include <cmath>
#include <cstdint>
#include <memory>
#include <string>
#include <thread>
#include <vector>

extern "C" {
#include <libavcodec/avcodec.h>
#include <libavformat/avformat.h>
#include <libavutil/avutil.h>
#include <libavutil/channel_layout.h>
#include <libswresample/swresample.h>
#include "descriptor_input.h"
}

namespace {
constexpr int kOutputChannels = 2;
constexpr int kFocusDuckFadeOutMs = 120;
constexpr int kFocusDuckFadeInMs = 240;
std::atomic<uint64_t> next_deck_id{1};

constexpr float next_focus_gain(float current, float target, int output_rate) {
    const int duration_ms = target < current ? kFocusDuckFadeOutMs : kFocusDuckFadeInMs;
    const float step = 1.0f / static_cast<float>(std::max(1, output_rate * duration_ms / 1000));
    return target < current ? std::max(target, current - step) : std::min(target, current + step);
}

static_assert(next_focus_gain(1.0f, 0.2f, 48'000) < 1.0f);
static_assert(next_focus_gain(0.2f, 1.0f, 48'000) > 0.2f);

struct SourceSlot {
    uint64_t id = 0;
    AVFormatContext *format = nullptr;
    AVCodecContext *codec = nullptr;
    AVPacket *packet = nullptr;
    AVFrame *frame = nullptr;
    SwrContext *resampler = nullptr;
    int audio_stream = -1;
    int output_rate = 48'000;

    audio::Ring ring;
    audio::Timeline timeline;
    int64_t duration_ms = 0;
    std::atomic<bool> stopping{false}, exhausted{false}, failed{false};
    std::atomic<int64_t> rendered{0};
    std::atomic<float> gain{1};
    std::thread worker;
    void halt() {
        stopping = true;
        if (worker.joinable())
            worker.join();
    }
    ~SourceSlot();
};

void free_media(SourceSlot &slot) {
    swr_free(&slot.resampler);
    av_frame_free(&slot.frame);
    av_packet_free(&slot.packet);
    avcodec_free_context(&slot.codec);
    airmedy_close_input(&slot.format);
    slot.audio_stream = -1;
}

SourceSlot::~SourceSlot() {
    halt();
    free_media(*this);
}

float linear(float db) { return std::pow(10.f, db / 20.f); }

bool push(SourceSlot &slot, const float *data, int frames) {
    while (frames > 0 && !slot.stopping) {
        const auto written = slot.ring.write(data, std::min<size_t>(frames, audio::chunkFrames));
        if (!written)
            std::this_thread::sleep_for(std::chrono::milliseconds(2));
        data += written * 2;
        frames -= written;
    }
    return !slot.stopping;
}

// Drain both codec delay and resampler delay before publishing the final cursor.
bool decode(SourceSlot &s, int64_t target_us) {
    std::vector<float> pcm;
    auto *stream = s.format->streams[s.audio_stream];
    const auto base = stream->start_time == AV_NOPTS_VALUE ? 0 : stream->start_time;
    auto convert = [&](AVFrame *frame) {
        const int samples = frame ? frame->nb_samples : 0;
        const int size = swr_get_out_samples(s.resampler, samples);
        if (size <= 0)
            return size;
        pcm.resize(size * 2);
        uint8_t *buffers[] = {reinterpret_cast<uint8_t *>(pcm.data())};
        const int count =
            swr_convert(s.resampler, buffers, size,
                        frame ? const_cast<const uint8_t **>(frame->extended_data) : nullptr, samples);
        if (count <= 0)
            return count;
        int skip = 0;
        if (target_us > 0 && frame && frame->best_effort_timestamp != AV_NOPTS_VALUE) {
            const auto start =
                av_rescale_q(frame->best_effort_timestamp - base, stream->time_base, AV_TIME_BASE_Q);
            skip = std::clamp<int64_t>(av_rescale(target_us - start, s.output_rate, AV_TIME_BASE), 0, count);
            if (skip < count)
                target_us = 0;
        }
        return push(s, pcm.data() + skip * 2, count - skip) ? count : -1;
    };
    while (!s.stopping) {
        const int read = av_read_frame(s.format, s.packet);
        if (read < 0 && read != AVERROR_EOF)
            return false;
        if (read >= 0 && s.packet->stream_index != s.audio_stream) {
            av_packet_unref(s.packet);
            continue;
        }
        const int sent = avcodec_send_packet(s.codec, read < 0 ? nullptr : s.packet);
        av_packet_unref(s.packet);
        if (sent < 0)
            return false;
        for (;;) {
            const int status = avcodec_receive_frame(s.codec, s.frame);
            if (status == AVERROR(EAGAIN))
                break;
            if (status == AVERROR_EOF) {
                int count;
                do {
                    count = convert(nullptr);
                } while (count > 0);
                return count == 0;
            }
            if (status < 0 || convert(s.frame) < 0)
                return false;
        }
    }
    return true;
}

void start_worker(SourceSlot &s, int64_t ms) {
    s.ring.discard();
    s.timeline.begin(1, 0, av_rescale(ms, s.output_rate, 1000), s.output_rate);
    s.rendered = 0;
    s.stopping = s.failed = s.exhausted = false;
    s.worker = std::thread([&s, ms] {
        s.failed = !decode(s, ms * 1000) && !s.stopping;
        s.exhausted = true;
    });
    while (!s.exhausted && s.ring.freeFrames() > audio::ringFrames - 4 * audio::chunkFrames)
        std::this_thread::sleep_for(std::chrono::milliseconds(1));
}

bool open_slot(SourceSlot &slot, const std::string &path, int output_rate, float normalization_gain_db,
               std::string &error) {
    slot.id = next_deck_id.fetch_add(1);
    if (airmedy_open_input(&slot.format, path.c_str(), nullptr, nullptr) < 0 ||
        avformat_find_stream_info(slot.format, nullptr) < 0) {
        error = "FFmpeg could not open this audio file";
        free_media(slot);
        return false;
    }
    slot.audio_stream = av_find_best_stream(slot.format, AVMEDIA_TYPE_AUDIO, -1, -1, nullptr, 0);
    if (slot.audio_stream < 0) {
        error = "No audio stream in file";
        free_media(slot);
        return false;
    }
    const AVCodecParameters *parameters = slot.format->streams[slot.audio_stream]->codecpar;
    const AVCodec *decoder = avcodec_find_decoder(parameters->codec_id);
    if (decoder == nullptr) {
        error = "This FFmpeg build has no decoder for the audio stream";
        free_media(slot);
        return false;
    }
    slot.codec = avcodec_alloc_context3(decoder);
    if (slot.codec == nullptr || avcodec_parameters_to_context(slot.codec, parameters) < 0 ||
        avcodec_open2(slot.codec, decoder, nullptr) < 0) {
        error = "FFmpeg could not initialize the decoder";
        free_media(slot);
        return false;
    }
    if (slot.codec->ch_layout.nb_channels < 1 || slot.codec->ch_layout.nb_channels > 8 ||
        slot.codec->sample_rate <= 0) {
        error = "Unsupported input format";
        return false;
    }
    AVChannelLayout stereo = AV_CHANNEL_LAYOUT_STEREO;
    if (swr_alloc_set_opts2(&slot.resampler, &stereo, AV_SAMPLE_FMT_FLT, output_rate, &slot.codec->ch_layout,
                            slot.codec->sample_fmt, slot.codec->sample_rate, 0, nullptr) < 0 ||
        swr_init(slot.resampler) < 0) {
        error = "FFmpeg could not configure PCM output";
        free_media(slot);
        return false;
    }
    slot.packet = av_packet_alloc();
    slot.frame = av_frame_alloc();
    if (slot.packet == nullptr || slot.frame == nullptr) {
        error = "FFmpeg could not allocate decode buffers";
        free_media(slot);
        return false;
    }
    slot.output_rate = output_rate;

    slot.duration_ms = std::max<int64_t>(0, slot.format->duration / 1000);
    slot.gain = linear(normalization_gain_db);
    start_worker(slot, 0);
    if (slot.failed && !slot.ring.writeIndex()) {
        error = "FFmpeg could not decode this audio file";
        return false;
    }
    return true;
}

struct PlaybackEngine {
#ifdef __ANDROID__
    AAudioStream *stream = nullptr;
#else
    bool reject_start = false;
#endif
    int output_rate = 48000;
    std::atomic<bool> output_disconnected{false}, playing{false};
    std::atomic_flag busy = ATOMIC_FLAG_INIT;
    std::unique_ptr<SourceSlot> slots[2];
    std::atomic<int> active{0}, transition{0};
    std::atomic<bool> queued{false}, fading{false}, gapless{true};
    int64_t elapsed = 0;
    uint16_t generation = 0;
    audio::Ramp in, out;
    audio::Dsp dsp;
    std::atomic<float> focus_gain{1};
    float applied_focus_gain = 1;
    SourceSlot *current() { return slots[active].get(); }
    SourceSlot *idle() { return slots[1 - active].get(); }
    // Deck ids are the slot's serial, never its address. A control-side write
    // can arrive after the render thread promoted a gapless deck and freed the
    // old slot; a stale id must not touch that address.
    SourceSlot *find(uint64_t id) {
        for (auto &slot : slots) {
            if (slot && slot->id == id)
                return slot.get();
        }
        return nullptr;
    }
};

// Only the control side waits. Hold across pointer/state changes only,
// never across opening a file, joining workers or calling AAudio.
struct Edit {
    PlaybackEngine &e;
    explicit Edit(PlaybackEngine &engine) : e(engine) {
        while (e.busy.test_and_set())
            std::this_thread::yield();
    }
    ~Edit() { e.busy.clear(); }
};

bool read_frame(SourceSlot &s, float &l, float &r) {
    float pair[2];
    if (!s.ring.read(pair, 1))
        return false;
    const float gain = s.gain.load(std::memory_order_relaxed);
    l = pair[0] * gain;
    r = pair[1] * gain;
    ++s.rendered;
    return true;
}

bool drained(SourceSlot &s) { return s.exhausted && s.ring.readIndex() == s.ring.writeIndex(); }

void render(PlaybackEngine &e, float *output, int frames) {
    std::fill_n(output, frames * 2, 0.f);
    if (e.busy.test_and_set())
        return;
    for (int i = 0; i < frames && e.playing; ++i) {
        auto *s = e.current();
        if (!s)
            break;
        float l = 0, r = 0;
        if (e.fading) {
            float oldL = 0, oldR = 0;
            read_frame(*s, l, r);
            read_frame(*e.idle(), oldL, oldR);
            const auto a = e.in.gain(e.elapsed), b = e.out.gain(e.elapsed);
            l = l * a + oldL * b;
            r = r * a + oldR * b;
            // The outgoing track may end before its ramp reaches zero when the
            // fade starts late. Its remaining samples are already zero above;
            // keep the incoming ramp running so it fades in for the full window
            // instead of jumping to full gain as soon as the outgoing deck drains.
            if (e.in.done(++e.elapsed))
                e.fading = false;
        } else {
            if (drained(*s)) {
                if (!s->failed && e.gapless && e.queued) {
                    e.active = 1 - e.active;
                    e.queued = false;
                    e.transition = 1;
                    s = e.current();
                } else {
                    e.playing = false;
                    break;
                }
            }
            if (!read_frame(*s, l, r))
                continue;
        }
        e.dsp.process(l, r);
        e.applied_focus_gain = next_focus_gain(e.applied_focus_gain, e.focus_gain, e.output_rate);
        output[i * 2] = l * e.applied_focus_gain;
        output[i * 2 + 1] = r * e.applied_focus_gain;
    }
    // A final frame can land exactly on the callback boundary.
    if (e.playing && !e.fading && e.current() && drained(*e.current()) &&
        !(e.queued && e.gapless && !e.current()->failed))
        e.playing = false;
    e.busy.clear();
}

#ifdef __ANDROID__
aaudio_data_callback_result_t audio_callback(AAudioStream *, void *user, void *data, int32_t frames) {
    render(*static_cast<PlaybackEngine *>(user), static_cast<float *>(data), frames);
    return AAUDIO_CALLBACK_RESULT_CONTINUE;
}

void error_callback(AAudioStream *, void *user, aaudio_result_t error) {
    auto &engine = *static_cast<PlaybackEngine *>(user);
    if (error == AAUDIO_ERROR_DISCONNECTED) {
        engine.output_disconnected.store(true, std::memory_order_release);
        engine.playing.store(false, std::memory_order_release);
    }
}

bool open_output(PlaybackEngine &engine, std::string &error) {
    if (engine.stream != nullptr)
        return true;
    AAudioStreamBuilder *builder = nullptr;
    if (AAudio_createStreamBuilder(&builder) != AAUDIO_OK || !builder) {
        error = "Cannot create AAudio builder";
        return false;
    }
    AAudioStreamBuilder_setDirection(builder, AAUDIO_DIRECTION_OUTPUT);
    AAudioStreamBuilder_setFormat(builder, AAUDIO_FORMAT_PCM_FLOAT);
    AAudioStreamBuilder_setChannelCount(builder, kOutputChannels);
    AAudioStreamBuilder_setPerformanceMode(builder, AAUDIO_PERFORMANCE_MODE_POWER_SAVING);
    AAudioStreamBuilder_setDataCallback(builder, audio_callback, &engine);
    AAudioStreamBuilder_setErrorCallback(builder, error_callback, &engine);
    const aaudio_result_t result = AAudioStreamBuilder_openStream(builder, &engine.stream);
    AAudioStreamBuilder_delete(builder);
    if (result != AAUDIO_OK || !engine.stream) {
        error = "AAudio output is unavailable";
        return false;
    }
    engine.output_rate = AAudioStream_getSampleRate(engine.stream);
    if (engine.output_rate <= 0 || AAudioStream_getChannelCount(engine.stream) != 2 ||
        AAudioStream_getFormat(engine.stream) != AAUDIO_FORMAT_PCM_FLOAT) {
        AAudioStream_close(engine.stream);
        engine.stream = nullptr;
        error = "Unsupported AAudio output format";
        return false;
    }
    return true;
}

void close_output(PlaybackEngine &engine) {
    if (engine.stream != nullptr) {
        AAudioStream_requestStop(engine.stream);
        AAudioStream_close(engine.stream);
        engine.stream = nullptr;
    }
}

#else
bool open_output(PlaybackEngine &, std::string &) { return true; }
void close_output(PlaybackEngine &) {}
#endif
void throw_java(JNIEnv *env, const char *message) {
    env->ThrowNew(env->FindClass("java/lang/IllegalStateException"), message);
}

bool play(PlaybackEngine &e) {
    if (!e.current() || e.output_disconnected)
        return false;
#ifdef __ANDROID__
    const auto state = AAudioStream_getState(e.stream);
    if (state != AAUDIO_STREAM_STATE_STARTED && state != AAUDIO_STREAM_STATE_STARTING &&
        AAudioStream_requestStart(e.stream) != AAUDIO_OK)
        return false;
#else
    if (e.reject_start) {
        e.reject_start = false;
        return false;
    }
#endif
    e.playing = true;
    return true;
}

void pause(PlaybackEngine &e) {
    e.playing = false;
    {
        Edit edit(e);
        e.fading = false;
    }
#ifdef __ANDROID__
    if (e.stream)
        AAudioStream_requestPause(e.stream);
#endif
}

void stop(PlaybackEngine &e) {
    pause(e);
    e.transition = 0;
    e.queued = false;
    e.slots[0].reset();
    e.slots[1].reset();
}
} // namespace

#define JNI_PLAYER(name) Java_com_amwolfstein_sistrum_player_FfmpegDecoder_native##name
#define ENTRY(type, name) extern "C" JNIEXPORT type JNICALL JNI_PLAYER(name)

ENTRY(jlong, Create)(JNIEnv *env, jclass) {
    auto e = std::make_unique<PlaybackEngine>();
    std::string error;
    if (!open_output(*e, error)) {
        throw_java(env, error.c_str());
        return 0;
    }
    return reinterpret_cast<jlong>(e.release());
}
ENTRY(void, Destroy)(JNIEnv *, jclass, jlong handle) {
    auto *e = reinterpret_cast<PlaybackEngine *>(handle);
    e->playing = false;
    close_output(*e);
    delete e;
}
ENTRY(jint, Rate)(JNIEnv *, jclass, jlong handle) {
    auto *e = reinterpret_cast<PlaybackEngine *>(handle);
    return e->output_rate;
}
ENTRY(jboolean, SupportsWidth)(JNIEnv *, jclass) { return kOutputChannels == 2; }
ENTRY(jboolean, SupportsRate)(JNIEnv *, jclass, jlong, jfloat rate) {
    // No pitch-preserving stretch stage in the pinned graph.
    return rate == 1.f;
}
ENTRY(jlong, Open)(JNIEnv *env, jclass, jbyteArray bytes, jint rate, jfloat gain) {
    std::string path(env->GetArrayLength(bytes), '\0'), error;
    env->GetByteArrayRegion(bytes, 0, path.size(), reinterpret_cast<jbyte *>(path.data()));
    auto slot = std::make_unique<SourceSlot>();
    if (!open_slot(*slot, path, rate, gain, error)) {
        throw_java(env, error.c_str());
        return 0;
    }
    return reinterpret_cast<jlong>(slot.release());
}
ENTRY(void, Release)(JNIEnv *, jclass, jlong deck) {
    auto *s = reinterpret_cast<SourceSlot *>(deck);
    delete s;
}
ENTRY(jlong, DeckId)(JNIEnv *, jclass, jlong deck) {
    // The detached deck is owned by the caller until Prepare/Preload transfers
    // it, so reading its serial needs no engine edit.
    auto *s = reinterpret_cast<SourceSlot *>(deck);
    return s ? static_cast<jlong>(s->id) : 0;
}
ENTRY(void, Prepare)(JNIEnv *, jclass, jlong handle, jlong deck) {
    auto *e = reinterpret_cast<PlaybackEngine *>(handle);
    auto *s = reinterpret_cast<SourceSlot *>(deck);
    pause(*e);
    e->transition = 0;
    e->queued = false;
    e->active = 0;
    e->slots[0].reset(s);
    e->slots[1].reset();
    e->applied_focus_gain = e->focus_gain.load();
    for (auto &band : e->dsp.bands) {
        std::fill_n(band.z1, 2, 0.);
        std::fill_n(band.z2, 2, 0.);
    }
}
ENTRY(jboolean, Preload)(JNIEnv *, jclass, jlong handle, jlong deck, jfloat gain_db) {
    auto *e = reinterpret_cast<PlaybackEngine *>(handle);
    auto *s = reinterpret_cast<SourceSlot *>(deck);
    std::unique_ptr<SourceSlot> slot(s);
    Edit edit(*e);
    if (!e->current() || e->fading || e->transition || e->output_rate != s->output_rate)
        return false;
    // The gain lands with the install: the render thread can promote this deck
    // on the very next block, and a detached deck has no id to write to.
    s->gain = linear(gain_db);
    e->slots[1 - e->active].swap(slot);
    e->queued = true;
    return true;
}
ENTRY(void, SetGapless)(JNIEnv *, jclass, jlong handle, jboolean enabled) {
    auto *e = reinterpret_cast<PlaybackEngine *>(handle);
    e->gapless = enabled;
}
ENTRY(jboolean, ClearPreloaded)(JNIEnv *, jclass, jlong handle, jlong deck_id) {
    auto *e = reinterpret_cast<PlaybackEngine *>(handle);
    std::unique_ptr<SourceSlot> old;
    Edit edit(*e);
    // Check and clear under the same edit as the render thread's promotion.
    // A promotion that won the race has already made this deck active, so a
    // stale "clear the preload" request must not free it.
    if (e->fading || !e->queued || !e->idle() || e->idle()->id != static_cast<uint64_t>(deck_id))
        return false;
    e->queued = false;
    old.swap(e->slots[1 - e->active]);
    return true;
}
ENTRY(jboolean, HasPreloaded)(JNIEnv *, jclass, jlong handle) {
    auto *e = reinterpret_cast<PlaybackEngine *>(handle);
    return e->queued;
}
ENTRY(jboolean, BeginCrossfade)(JNIEnv *, jclass, jlong handle, jlong ms, jfloat next_gain_db) {
    auto *e = reinterpret_cast<PlaybackEngine *>(handle);
    Edit edit(*e);
    if (!e->playing || !e->queued || e->fading || e->transition || ms <= 0 || e->output_disconnected)
        return false;
    const int64_t duration = std::min<int64_t>({ms, 12000, e->current()->duration_ms / 2});
    if (!duration || e->idle()->failed)
        return false;
    // The incoming deck carries the gain resolved at hand-off. Applying it
    // under the same edit as the slot swap keeps a positional write from
    // landing on the wrong deck if playback promotes concurrently.
    e->idle()->gain = linear(next_gain_db);
    e->queued = false;
    e->active = 1 - e->active;
    const int64_t frames = duration * e->output_rate / 1000;
    e->in = {++e->generation, audio::Ramp::In, frames};
    e->out = {++e->generation, audio::Ramp::Out, frames};
    e->elapsed = 0;
    e->fading = true;
    e->transition = 2;
    return true;
}
ENTRY(jboolean, StartPreloaded)(JNIEnv *, jclass, jlong handle, jfloat next_gain_db) {
    auto *e = reinterpret_cast<PlaybackEngine *>(handle);
    {
        Edit edit(*e);
        if (!e->queued || e->fading || e->transition || e->idle()->failed)
            return false;
        e->idle()->gain = linear(next_gain_db);
        e->active = 1 - e->active;
        e->queued = false;
    }
    return play(*e);
}
ENTRY(void, SnapCrossfade)(JNIEnv *, jclass, jlong handle) {
    auto *e = reinterpret_cast<PlaybackEngine *>(handle);
    Edit edit(*e);
    e->fading = false;
}
ENTRY(jboolean, IsCrossfading)(JNIEnv *, jclass, jlong handle) {
    auto *e = reinterpret_cast<PlaybackEngine *>(handle);
    return e->fading;
}
ENTRY(jboolean, HasTransition)(JNIEnv *, jclass, jlong handle) {
    auto *e = reinterpret_cast<PlaybackEngine *>(handle);
    return e->transition != 0;
}
ENTRY(jint, ConsumeTransition)(JNIEnv *, jclass, jlong handle) {
    auto *e = reinterpret_cast<PlaybackEngine *>(handle);
    return e->transition.exchange(0);
}
ENTRY(void, SetNormalizationGain)(JNIEnv *, jclass, jlong handle, jlong deck_id, jfloat gain_db) {
    // Bind the write to a deck that is still installed. The engine can swap
    // slots and free one between the service resolving a gain and this call
    // (the gapless render thread promotes at the end of a track), so the
    // serial is looked up against the live slots under the same edit.
    auto *e = reinterpret_cast<PlaybackEngine *>(handle);
    Edit edit(*e);
    if (auto *slot = e->find(static_cast<uint64_t>(deck_id)))
        slot->gain = linear(gain_db);
}
ENTRY(void, SetFocusGain)(JNIEnv *, jclass, jlong handle, jfloat gain) {
    auto *e = reinterpret_cast<PlaybackEngine *>(handle);
    e->focus_gain = std::clamp(gain, 0.f, 1.f);
    if (!e->playing) {
        Edit edit(*e);
        e->applied_focus_gain = e->focus_gain.load();
    }
}
ENTRY(void, SetGlobalDspConfig)(JNIEnv *env, jclass, jlong handle, jfloat preamp, jfloat width,
                                jfloatArray eq) {
    auto *e = reinterpret_cast<PlaybackEngine *>(handle);
    float gains[10];
    env->GetFloatArrayRegion(eq, 0, 10, gains);
    if (env->ExceptionCheck())
        return;
    Edit edit(*e);
    e->dsp.configure(e->output_rate, preamp, width, gains);
}
ENTRY(void, Play)(JNIEnv *env, jclass, jlong handle) {
    auto *e = reinterpret_cast<PlaybackEngine *>(handle);
    if (!play(*e))
        throw_java(env, "Audio output unavailable");
}
ENTRY(void, Pause)(JNIEnv *, jclass, jlong handle) {
    auto *e = reinterpret_cast<PlaybackEngine *>(handle);
    pause(*e);
}
ENTRY(void, Stop)(JNIEnv *, jclass, jlong handle) {
    auto *e = reinterpret_cast<PlaybackEngine *>(handle);
    stop(*e);
}
ENTRY(void, SeekTo)(JNIEnv *env, jclass, jlong handle, jlong ms) {
    auto *e = reinterpret_cast<PlaybackEngine *>(handle);
    const bool resume = e->playing.exchange(false);
    {
        Edit edit(*e);
        e->fading = false;
    }
    auto *s = e->current();
    if (!s)
        return;
    s->halt();
    ms = std::max<jlong>(0, ms);
    if (s->duration_ms > 0)
        ms = std::min<jlong>(ms, s->duration_ms - 1);
    auto *stream = s->format->streams[s->audio_stream];
    const auto base = stream->start_time == AV_NOPTS_VALUE ? 0 : stream->start_time;
    const auto target = base + av_rescale_q(ms, AVRational{1, 1000}, stream->time_base);
    swr_close(s->resampler);
    if (av_seek_frame(s->format, s->audio_stream, target, AVSEEK_FLAG_BACKWARD) < 0 ||
        swr_init(s->resampler) < 0) {
        throw_java(env, "FFmpeg seek failed");
        return;
    }
    avcodec_flush_buffers(s->codec);
    start_worker(*s, ms);
    e->playing = resume;
}
ENTRY(jlong, DurationMs)(JNIEnv *, jclass, jlong handle) {
    auto *e = reinterpret_cast<PlaybackEngine *>(handle);
    auto *s = e->current();
    return s ? s->duration_ms : 0;
}
ENTRY(jlong, PositionMs)(JNIEnv *, jclass, jlong handle) {
    auto *e = reinterpret_cast<PlaybackEngine *>(handle);
    auto *s = e->current();
    return s ? std::llround(1000 * s->timeline.position(s->rendered)) : 0;
}
ENTRY(jint, TakeEnd)(JNIEnv *, jclass, jlong handle) {
    auto *e = reinterpret_cast<PlaybackEngine *>(handle);
    auto *s = e->current();
    if (!s || e->playing || e->transition || e->fading || !drained(*s))
        return 0;
    const auto cursor = s->rendered.load();
    if (s->timeline.drained(cursor))
        return 0;
    s->timeline.finish(cursor, s->failed);
    return s->timeline.takeEnded(cursor).empty() ? -1 : 1;
}
ENTRY(jboolean, IsOutputDisconnected)(JNIEnv *, jclass, jlong handle) {
    auto *e = reinterpret_cast<PlaybackEngine *>(handle);
    return e->output_disconnected;
}
