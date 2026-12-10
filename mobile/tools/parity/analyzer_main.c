/*
 * Reference analyzer CLI. Calls the unmodified NativeAnalysis code from the
 * pinned original commit and prints one deterministic JSON object.
 */
#include <math.h>
#include <stdint.h>
#include <stdio.h>
#include <string.h>

#include <libavutil/log.h>

#include "NativeAnalysis.h"

static void number(const char *name, double value, int last) {
    printf("  \"%s\": ", name);
    if (isfinite(value)) {
        printf("%.17g", value);
    } else if (isnan(value)) {
        printf("\"nan\"");
    } else {
        printf("\"%s\"", value > 0 ? "inf" : "-inf");
    }
    printf("%s\n", last ? "" : ",");
}

static const char *error_name(int code) {
    switch (code) {
        case -1: return "FFA_ERR_OPEN";
        case -2: return "FFA_ERR_DECODER";
        case -3: return "FFA_ERR_GRAPH";
        case -4: return "FFA_ERR_PROCESS";
        case -5: return "FFA_ERR_CANCELLED";
        case -6: return "FFA_ERR_ALLOC";
        default: return "FFA_ERR_UNKNOWN";
    }
}

static const char *base_name(const char *path) {
    const char *name = strrchr(path, '/');
    return name ? name + 1 : path;
}

int main(int argc, char **argv) {
    if (argc != 2) {
        fprintf(stderr, "usage: analyze <audio-file>\n");
        return 2;
    }
    NativeAnalysisResult result;
    volatile int32_t cancel = 0;
    av_log_set_level(AV_LOG_ERROR);
    int code = native_analyze(argv[1], &result, &cancel, 3 /* FFmpeg + aubio */);
    if (code != 0) {
        /* Record the original's real failure deterministically. The desktop
         * build has no dff demuxer, so sample.dff ends here with FFA_ERR_OPEN. */
        printf("{\n");
        printf("  \"file\": \"%s\",\n", base_name(argv[1]));
        printf("  \"error\": \"%s\",\n", error_name(code));
        printf("  \"code\": %d\n", code);
        printf("}\n");
        fprintf(stderr, "native_analyze failed with %d for %s\n", code, argv[1]);
        return 3;
    }
    const char *name = base_name(argv[1]);
    printf("{\n");
    printf("  \"file\": \"%s\",\n", name);
    number("loudness_lufs", result.loudness_lufs, 0);
    number("loudness_range", result.loudness_range, 0);
    number("true_peak", result.true_peak, 0);
    number("rms", result.rms, 0);
    number("crest", result.crest, 0);
    number("spectral_centroid", result.spectral_centroid, 0);
    number("spectral_rolloff", result.spectral_rolloff, 0);
    number("spectral_flatness", result.spectral_flatness, 0);
    number("spectral_flux", result.spectral_flux, 0);
    number("zcr", result.zcr, 0);
    number("tempo", result.tempo, 0);
    number("onset_variance", result.onset_variance, 1);
    printf("}\n");
    return 0;
}
