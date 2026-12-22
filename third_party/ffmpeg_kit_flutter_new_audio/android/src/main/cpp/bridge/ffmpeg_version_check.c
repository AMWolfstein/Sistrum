/* Fails the build when the vendored headers stop matching the FFmpeg of the ffmpeg-kit-audio AAR. */
#include <libavcodec/version.h>
#include <libavfilter/version.h>
#include <libavformat/version.h>
#include <libavutil/version.h>
#include <libswresample/version.h>

#define EXPECT(value, major, minor, micro, name) \
    _Static_assert((value) == AV_VERSION_INT(major, minor, micro), \
        name " headers do not match com.antonkarpenko:ffmpeg-kit-audio:3.0.0 (FFmpeg n9.1). " \
        "Update the headers and the AAR together: see UPSTREAM.md.")

EXPECT(LIBAVUTIL_VERSION_INT, 61, 19, 100, "libavutil");
EXPECT(LIBAVCODEC_VERSION_INT, 63, 24, 100, "libavcodec");
EXPECT(LIBAVFORMAT_VERSION_INT, 63, 16, 100, "libavformat");
EXPECT(LIBAVFILTER_VERSION_INT, 12, 8, 100, "libavfilter");
EXPECT(LIBSWRESAMPLE_VERSION_INT, 7, 6, 100, "libswresample");
