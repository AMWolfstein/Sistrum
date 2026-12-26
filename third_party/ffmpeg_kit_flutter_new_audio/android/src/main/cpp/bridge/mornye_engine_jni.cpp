/* JNI entry points of com.antonkarpenko.ffmpegkit.ffaudio.FFaudioEngine. */
#include "mornye_engine.h"

#include <ffaudio.h>
#include <jni.h>

#include <string>
#include <vector>

#define ENGINE(type, name) \
    extern "C" JNIEXPORT type JNICALL Java_com_antonkarpenko_ffmpegkit_ffaudio_FFaudioEngine_##name

void debugRefuseAbove(int channels);   // mornye_engine.cpp

namespace {
// Java sends paths as UTF-8 bytes: JNI strings are not UTF-8 outside the basic plane.
std::string text(JNIEnv *env, jbyteArray bytes) {
    std::string value(env->GetArrayLength(bytes), '\0');
    env->GetByteArrayRegion(bytes, 0, static_cast<jsize>(value.size()),
                            reinterpret_cast<jbyte *>(value.data()));
    return value;
}
}

ENGINE(jint, nativeInit)(JNIEnv *, jclass, jint channels) { return me_init(channels); }
ENGINE(jint, shutdown)(JNIEnv *, jclass) { return me_shutdown(); }
ENGINE(jint, nativePlay)(JNIEnv *env, jclass, jbyteArray path) { return me_play(text(env, path).c_str()); }
ENGINE(jint, nativeQueue)(JNIEnv *env, jclass, jbyteArray path) { return me_queue(text(env, path).c_str()); }
ENGINE(jint, pause)(JNIEnv *, jclass, jboolean paused) { return me_pause(paused); }
ENGINE(jint, seek)(JNIEnv *, jclass, jdouble seconds) { return me_seek(seconds); }
ENGINE(jint, skip)(JNIEnv *, jclass) { return me_skip(); }
ENGINE(jint, stop)(JNIEnv *, jclass) { return me_stop(); }
ENGINE(jint, setVolume)(JNIEnv *, jclass, jfloat gain) { return me_set_volume(gain); }
ENGINE(void, debugRefuseOutput)(JNIEnv *, jclass, jboolean refuse) { me_debug_refuse_output(refuse); }
ENGINE(jint, debugDisconnect)(JNIEnv *, jclass) { return me_debug_disconnect(); }
ENGINE(void, debugRefuseAbove)(JNIEnv *, jclass, jint channels) { debugRefuseAbove(channels); }
ENGINE(void, debugFollowSource)(JNIEnv *, jclass, jint max) { au_set_source_layout(max); }
ENGINE(jint, debugSourceChannels)(JNIEnv *, jclass) { return au_get_source_layout(); }

ENGINE(jdoubleArray, nativeStatus)(JNIEnv *env, jclass) {
    me_status_t status;
    if (me_get_status(&status) < 0) return nullptr;
    const jdouble values[] = {static_cast<jdouble>(status.handle), status.position, status.duration,
        static_cast<jdouble>(status.paused), static_cast<jdouble>(status.sample_rate),
        static_cast<jdouble>(status.channels)};
    jdoubleArray out = env->NewDoubleArray(6);
    env->SetDoubleArrayRegion(out, 0, 6, values);
    return out;
}

ENGINE(jintArray, nativePollEvent)(JNIEnv *env, jclass) {
    me_event_t event;
    if (me_poll_event(&event) != 1) return nullptr;
    const jint values[] = {event.type, event.handle, event.reason, event.error};
    jintArray out = env->NewIntArray(4);
    env->SetIntArrayRegion(out, 0, 4, values);
    return out;
}

ENGINE(jlongArray, nativeOutput)(JNIEnv *env, jclass) {
    me_output_t o;
    if (me_get_output(&o) < 0) return nullptr;
    const jlong values[] = {o.open, o.sample_rate, o.channels, o.channel_mask, o.frames_per_burst,
        o.buffer_size, o.buffer_capacity, o.audio_api, o.sharing_mode, o.performance_mode, o.device_id,
        o.underruns, o.latency_ms, o.reopen_count, o.callbacks, o.frames, o.sound_frames,
        o.shortfall_frames, o.start_frames, o.network_frames, o.spatial};
    constexpr jsize count = sizeof(values) / sizeof(values[0]);
    jlongArray out = env->NewLongArray(count);
    env->SetLongArrayRegion(out, 0, count, values);
    return out;
}

ENGINE(jint, renderOffline)(JNIEnv *env, jclass, jfloatArray out, jint channels, jint sampleRate) {
    if (!out || channels < 1 || channels > 8) return AU_ERR_INVALID_ARGUMENT;
    std::vector<float> samples(env->GetArrayLength(out));
    const int frames = me_render_offline(samples.data(), static_cast<int>(samples.size()) / channels,
                                         channels, sampleRate);
    // A refused render leaves the caller's array as it was
    if (frames >= 0) env->SetFloatArrayRegion(out, 0, static_cast<jsize>(samples.size()), samples.data());
    return frames;
}

ENGINE(jint, setTrackEnd)(JNIEnv *, jclass, jint handle, jdouble seconds) {
    return me_set_track_end(handle, seconds);
}
ENGINE(jint, setCrossfade)(JNIEnv *, jclass, jdouble seconds) { return me_set_crossfade(seconds); }
ENGINE(jint, nativeQueueMix)(JNIEnv *env, jclass, jbyteArray path, jdouble start, jdouble fade, jboolean limitSum) {
    return me_queue_mix(text(env, path).c_str(), start, fade, limitSum);
}
ENGINE(jint, setTrackGain)(JNIEnv *, jclass, jint handle, jfloat gain) { return me_set_track_gain(handle, gain); }
ENGINE(jint, setTrackSpeed)(JNIEnv *, jclass, jint handle, jdouble factor) {
    return me_set_track_speed(handle, factor);
}
ENGINE(jint, nativeSetFilters)(JNIEnv *env, jclass, jbyteArray filters) {
    return me_set_filters(text(env, filters).c_str());
}
ENGINE(jint, nativeSetTrackFilters)(JNIEnv *env, jclass, jint handle, jbyteArray filters) {
    return me_set_track_filters(handle, text(env, filters).c_str());
}
ENGINE(jint, nativeSetEqualizer)(JNIEnv *env, jclass, jdoubleArray values) {
    std::vector<double> copy(env->GetArrayLength(values));
    env->GetDoubleArrayRegion(values, 0, static_cast<jsize>(copy.size()), copy.data());
    return me_set_equalizer(copy.data(), static_cast<int>(copy.size()));
}
ENGINE(jint, setSpeed)(JNIEnv *, jclass, jdouble factor, jboolean keepPitch) {
    return me_set_speed(factor, keepPitch);
}
ENGINE(jint, setPitch)(JNIEnv *, jclass, jdouble factor) { return me_set_pitch(factor); }
ENGINE(jint, setSkipSilence)(JNIEnv *, jclass, jboolean skip) { return me_set_skip_silence(skip); }
ENGINE(jint, setSpatial)(JNIEnv *, jclass, jboolean spatial) { return me_set_spatial(spatial); }
ENGINE(jint, finishFade)(JNIEnv *, jclass) { return me_finish_fade(); }
ENGINE(jint, nativeGainCacheKeeps)(JNIEnv *env, jclass, jbyteArray path) {
    return me_debug_gain_cache_keeps(text(env, path).c_str());
}
ENGINE(jlong, nativeDecode)(JNIEnv *env, jclass, jbyteArray path) { return me_decode(text(env, path).c_str()); }
ENGINE(jint, debugFfmpegLogLevel)(JNIEnv *, jclass) { return me_debug_ffmpeg_log_level(); }
