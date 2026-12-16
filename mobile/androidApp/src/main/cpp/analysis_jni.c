/*
 * JNI wrapper around the unmodified desktop NativeAnalysis bridge
 * (mobile/NativeAnalysis/Sources/NativeAnalysis, byte-identical to e03ae81).
 * It only moves the path, the component mask, the cancellation flag and the
 * twelve result doubles across the JNI boundary. All analysis is done by
 * native_analyze() exactly as on the desktop.
 */
#include <jni.h>
#include <stdint.h>
#include <stdlib.h>

#include "NativeAnalysis.h"

JNIEXPORT jlong JNICALL
Java_com_amwolfstein_sistrum_library_analysis_NativeAnalysisBridge_nativeCreateFlag(JNIEnv *env, jclass type) {
    (void)env;
    (void)type;
    int32_t *flag = calloc(1, sizeof(int32_t));
    return (jlong)(intptr_t)flag;
}

JNIEXPORT void JNICALL
Java_com_amwolfstein_sistrum_library_analysis_NativeAnalysisBridge_nativeCancel(JNIEnv *env, jclass type, jlong handle) {
    (void)env;
    (void)type;
    if (handle != 0) native_cancel((volatile int32_t *)(intptr_t)handle);
}

JNIEXPORT void JNICALL
Java_com_amwolfstein_sistrum_library_analysis_NativeAnalysisBridge_nativeFreeFlag(JNIEnv *env, jclass type, jlong handle) {
    (void)env;
    (void)type;
    free((void *)(intptr_t)handle);
}

JNIEXPORT jint JNICALL
Java_com_amwolfstein_sistrum_library_analysis_NativeAnalysisBridge_nativeAnalyze(
    JNIEnv *env, jclass type, jbyteArray path, jint components, jlong handle, jdoubleArray out
) {
    (void)type;
    if (path == NULL || out == NULL || handle == 0 || (*env)->GetArrayLength(env, out) < 12) return -6;
    /* The path arrives as exact UTF-8 bytes (not JNI modified UTF-8). */
    jsize length = (*env)->GetArrayLength(env, path);
    char *chars = malloc((size_t)length + 1);
    if (chars == NULL) return -6;
    (*env)->GetByteArrayRegion(env, path, 0, length, (jbyte *)chars);
    chars[length] = '\0';
    NativeAnalysisResult result;
    int code = native_analyze(chars, &result, (volatile int32_t *)(intptr_t)handle, (int)components);
    free(chars);
    if (code == 0) {
        jdouble values[12] = {
            result.loudness_lufs, result.loudness_range, result.true_peak, result.rms, result.crest,
            result.spectral_centroid, result.spectral_rolloff, result.spectral_flatness,
            result.spectral_flux, result.zcr, result.tempo, result.onset_variance
        };
        (*env)->SetDoubleArrayRegion(env, out, 0, 12, values);
    }
    return code;
}
