// Replace only the hardware callback driver. Host tests use the same JNI
// entry points, worker threads, FFmpeg decoding and render path as Android.
#include "ffmpeg_player.cpp"

extern "C" JNIEXPORT jfloatArray JNICALL Java_com_amwolfstein_sistrum_parity_audio_AudioHost_render(JNIEnv *env,
                                                                                               jobject,
                                                                                               jlong handle,
                                                                                               jint frames) {
    std::vector<float> samples(frames * 2);
    auto &engine = *reinterpret_cast<PlaybackEngine *>(handle);
    // Offline tests can request two seconds in a single callback. Give the
    // producer time to fill the requested frames before driving that clock.
    const auto deadline = std::chrono::steady_clock::now() + std::chrono::seconds(2);
    for (auto &slot : engine.slots) {
        while (slot && !slot->exhausted && std::chrono::steady_clock::now() < deadline &&
               slot->ring.writeIndex() - slot->ring.readIndex() < static_cast<size_t>(frames))
            std::this_thread::sleep_for(std::chrono::milliseconds(1));
    }
    render(engine, samples.data(), frames);
    auto result = env->NewFloatArray(samples.size());
    env->SetFloatArrayRegion(result, 0, samples.size(), samples.data());
    return result;
}
extern "C" JNIEXPORT void JNICALL Java_com_amwolfstein_sistrum_parity_audio_AudioHost_rejectStart(JNIEnv *,
                                                                                             jobject,
                                                                                             jlong handle) {
    reinterpret_cast<PlaybackEngine *>(handle)->reject_start = true;
}

extern "C" JNIEXPORT void JNICALL Java_com_amwolfstein_sistrum_parity_audio_AudioHost_disconnect(JNIEnv *, jobject, jlong handle) {
    auto &engine = *reinterpret_cast<PlaybackEngine *>(handle);
    engine.output_disconnected = true;
    engine.playing = false;
}
