#include "audio_dsp.h"
#include <jni.h>

using namespace audio;
#define CHECK(condition)                                                                                     \
    if (!(condition))                                                                                        \
    return __LINE__

extern "C" JNIEXPORT jint JNICALL Java_com_amwolfstein_sistrum_parity_audio_AudioHost_ring(JNIEnv *, jobject) {
    CHECK(chunkFrames == 4096 && ringFrames == 131072);
    Ring ring(8);
    float data[12], output[12];
    for (int n = 0; n < 5; n++) {
        for (int i = 0; i < 6; i++) {
            data[2 * i] = n * 6 + i + 1;
            data[2 * i + 1] = -data[2 * i];
        }
        CHECK(ring.write(data, 6) == 6);
        CHECK(ring.read(output, 6) == 6);
        CHECK(std::equal(data, data + 12, output));
    }
    Ring small(4);
    CHECK(small.write(data, 6) == 4 && small.freeFrames() == 0);
    CHECK(small.write(data, 1) == 0);
    small.discard();
    CHECK(small.freeFrames() == 4 && small.readIndex() == 4 && !small.read(output, 4));
    return 0;
}

extern "C" JNIEXPORT jint JNICALL Java_com_amwolfstein_sistrum_parity_audio_AudioHost_timeline(JNIEnv *, jobject) {
    Timeline t;
    t.begin(1, 0, 0, 10);
    t.finish(30);
    t.begin(2, 30, 0, 10);
    CHECK(t.position(15) == 1.5 && t.takeEnded(29).empty());
    CHECK(t.position(35) == .5 && t.takeEnded(35) == std::vector<int>{1});
    CHECK(t.takeEnded(40).empty() && !t.drained(40));
    t.finish(50);
    CHECK(t.takeEnded(50) == std::vector<int>{2} && t.drained(50) && t.position(60) == 2);
    t = {};
    t.begin(1, 100, 40, 10);
    CHECK(t.position(110) == 5);
    t.finish(120, true);
    CHECK(t.takeEnded(120).empty() && t.drained(120));
    return 0;
}

extern "C" JNIEXPORT jint JNICALL Java_com_amwolfstein_sistrum_parity_audio_AudioHost_ramp(JNIEnv *, jobject) {
    Ramp in(7, Ramp::In, 1000), out(8, Ramp::Out, 1000);
    CHECK(in.packed == (uint64_t(7) << 48 | uint64_t(1) << 40 | 1000));
    CHECK(in.gain(0) == 0 && out.gain(0) == 1 && in.gain(1000) == 1 && out.gain(5000) == 0);
    for (int i = 0; i <= 1000; i += 125)
        CHECK(std::abs(in.gain(i) * in.gain(i) + out.gain(i) * out.gain(i) - 1) < 1e-5);
    CHECK(out.done(1000) && !out.done(999) && Ramp(1, Ramp::In, 0).gain(0) == 1);
    return 0;
}
