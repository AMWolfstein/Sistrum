#!/usr/bin/env bash
# Build the unmodified Airmedy analyzer and TagLib shim for the Linux host.
#
# Sources, versions and SHA-256 values are pinned to the original repository:
#   Packages/NativeAnalysis  (analyzer, compiled unchanged from e03ae81)
#   Packages/NativeTagLib    (tag shim, compiled unchanged from e03ae81)
#   scripts/build-ffmpeg-darwin.sh, build-aubio-darwin.sh,
#   build-fftw3-darwin.sh, fetch-taglib.sh  (dependency versions and hashes)
#
# Output stays under mobile/build/parity/ (ignored by git). The script verifies
# every download before use and refuses to continue on a hash mismatch.
#
# Every dependency and both CLI wrappers have an input stamp. A stamp covers the
# pinned archive, the source extraction, the configure/CMake arguments, the
# compiler, and the linked archives. An existing output is reused only when its
# stamp matches; otherwise it is removed and rebuilt.
set -euo pipefail

ROOT="$(cd "$(dirname "$0")/../../.." && pwd)"
MOBILE="${ROOT}/mobile"
BUILD="${MOBILE}/build/parity"
CACHE="${BUILD}/cache"
SRC="${BUILD}/src"
DEPS="${BUILD}/deps"
BIN="${BUILD}/bin"
ORIGINALS="${BUILD}/originals"
JOBS="${PARITY_JOBS:-$(getconf _NPROCESSORS_ONLN)}"
BASE="e03ae81"

FFMPEG_VERSION="9.0.2"
FFMPEG_URL="https://ffmpeg.org/releases/ffmpeg-${FFMPEG_VERSION}.tar.gz"
FFMPEG_SHA256="84960df915059e8754fef2cd7c9afeb614062b1b5458ec471eecee619ee04e98"

AUBIO_VERSION="0.4.9"
AUBIO_URL="https://files.pythonhosted.org/packages/cd/80/302d89240603e5347c7f8026c8b02c59f8dfaec66c91a743d82de7c86006/aubio-${AUBIO_VERSION}.tar.gz"
AUBIO_SHA256="df1244f6c4cf5bea382c8c2d35aa43bc31f4cf631fe325ae3992c219546a4202"

FFTW_VERSION="3.3.11"
FFTW_URL="https://www.fftw.org/fftw-${FFTW_VERSION}.tar.gz"
FFTW_SHA256="5630c24cdeb33b131612f7eb4b1a9934234754f9f388ff8617458d0be6f239a1"

TAGLIB_VERSION="2.3.2"
TAGLIB_URL="https://taglib.org/releases/taglib-${TAGLIB_VERSION}.tar.gz"
TAGLIB_SHA256="3ca2d8afaa7f1cf7f6ed10e511ebc368bfacd6dcaa3dbfa690b89e502e8963dc"

CC_VERSION="$(cc --version | sed -n '1p')"
CXX_VERSION="$(g++ --version | sed -n '1p')"
CMAKE_VERSION="$(cmake --version | sed -n '1p')"
PYTHON_VERSION="$(python3 --version)"
ZLIB_VERSION="$(pkg-config --modversion zlib 2>/dev/null || echo unknown)"
HOST="$(uname -s)-$(uname -m)"

hash_words() {
    printf '%s\n' "$@" | sha256sum | cut -d' ' -f1
}

hash_file() {
    sha256sum "$1" | cut -d' ' -f1
}

stamp_matches() {
    local stamp="$1" value="$2"
    [[ -f "${stamp}" && "$(cat "${stamp}")" == "${value}" ]]
}

write_stamp() {
    printf '%s' "$2" > "$1"
}

fetch() {
    local name="$1" url="$2" sha="$3"
    local archive="${CACHE}/${name}.tar.gz"
    mkdir -p "${CACHE}"
    if [[ -f "${archive}" ]] && printf '%s  %s\n' "${sha}" "${archive}" | sha256sum -c - >/dev/null 2>&1; then
        return
    fi
    local temporary
    temporary="$(mktemp "${archive}.XXXXXX")"
    echo "==> Downloading ${name} from ${url}"
    if ! curl --fail --location --retry 3 "${url}" -o "${temporary}"; then
        rm -f "${temporary}"
        return 1
    fi
    printf '%s  %s\n' "${sha}" "${temporary}" | sha256sum -c -
    mv -f "${temporary}" "${archive}"
}

extract() {
    local name="$1" sha="$2"
    local source="${SRC}/${name}"
    local marker="${SRC}/.${name}.extracted"
    if [[ -f "${marker}" && "$(cat "${marker}")" == "${sha}" && -d "${source}" ]]; then
        return
    fi
    rm -rf "${source}"
    mkdir -p "${source}"
    tar -xzf "${CACHE}/${name}.tar.gz" -C "${source}" --strip-components=1
    printf '%s' "${sha}" > "${marker}"
}

fetch ffmpeg "${FFMPEG_URL}" "${FFMPEG_SHA256}"
fetch aubio "${AUBIO_URL}" "${AUBIO_SHA256}"
fetch fftw "${FFTW_URL}" "${FFTW_SHA256}"
fetch taglib "${TAGLIB_URL}" "${TAGLIB_SHA256}"
extract ffmpeg "${FFMPEG_SHA256}"
extract aubio "${AUBIO_SHA256}"
extract fftw "${FFTW_SHA256}"
extract taglib "${TAGLIB_SHA256}"

mkdir -p "${DEPS}" "${BIN}" "${ORIGINALS}"

# ---- FFTW3F ---------------------------------------------------------------
FFTW_FLAGS=(
    --prefix="${DEPS}/fftw"
    --disable-shared --enable-static --with-pic --enable-single
    --disable-fortran --disable-doc
)
FFTW_STAMP="fftw=${FFTW_VERSION}/${FFTW_SHA256} flags=$(hash_words "${FFTW_FLAGS[@]}") cc=${CC_VERSION} host=${HOST}"
if ! stamp_matches "${BUILD}/.stamp-fftw" "${FFTW_STAMP}" \
      || [[ ! -f "${DEPS}/fftw/lib/libfftw3f.a" ]]; then
    echo "==> Building FFTW ${FFTW_VERSION} (single precision)"
    rm -rf "${BUILD}/fftw-build" "${DEPS}/fftw"
    mkdir -p "${BUILD}/fftw-build"
    (
        cd "${BUILD}/fftw-build"
        "${SRC}/fftw/configure" "${FFTW_FLAGS[@]}"
    )
    make -C "${BUILD}/fftw-build" -j"${JOBS}"
    make -C "${BUILD}/fftw-build" install
    [[ -f "${DEPS}/fftw/lib/libfftw3f.a" ]] || { echo "FFTW3F archive was not produced" >&2; exit 1; }
    write_stamp "${BUILD}/.stamp-fftw" "${FFTW_STAMP}"
fi
mkdir -p "${DEPS}/fftw/lib/pkgconfig"
cat > "${DEPS}/fftw/lib/pkgconfig/fftw3f.pc" <<EOF
prefix=${DEPS}/fftw
exec_prefix=\${prefix}
libdir=\${prefix}/lib
includedir=\${prefix}/include

Name: FFTW3F
Description: Fast Fourier Transform library, single precision
Version: ${FFTW_VERSION}
Libs: -L\${libdir} -lfftw3f
Cflags: -I\${includedir}
EOF

# ---- aubio ----------------------------------------------------------------
AUBIO_FLAGS=(
    --enable-fftw3f --disable-intelipp --disable-accelerate
    --disable-apple-audio --disable-sndfile --disable-samplerate
    --disable-jack --disable-avcodec --disable-blas --disable-docs
    --disable-tests --disable-examples --notests
    --prefix="${DEPS}/aubio"
)
AUBIO_CFLAGS="-O2 -fPIC -I${DEPS}/fftw/include"
AUBIO_LDFLAGS="-L${DEPS}/fftw/lib"
AUBIO_LIBS="-lfftw3f"
AUBIO_STAMP="aubio=${AUBIO_VERSION}/${AUBIO_SHA256} flags=$(hash_words "${AUBIO_FLAGS[@]}") cflags=$(hash_words "${AUBIO_CFLAGS}") ldflags=$(hash_words "${AUBIO_LDFLAGS}") libs=$(hash_words "${AUBIO_LIBS}") fftw=$(hash_file "${DEPS}/fftw/lib/libfftw3f.a") cc=${CC_VERSION} python=${PYTHON_VERSION}"
if ! stamp_matches "${BUILD}/.stamp-aubio" "${AUBIO_STAMP}" \
      || [[ ! -f "${DEPS}/aubio/lib/libaubio.a" || ! -f "${DEPS}/aubio/include/aubio/aubio.h" ]]; then
    echo "==> Building aubio ${AUBIO_VERSION}"
    # The bundled waf predates Python 3.11/3.12. Apply only the two upstream
    # compatibility fixes (same ones as scripts/build-aubio-darwin.sh).
    if grep -q '^import os,re,imp,sys$' "${SRC}/aubio/waflib/Context.py"; then
        sed -i -e 's/^import os,re,imp,sys$/import os,re,sys,types/' "${SRC}/aubio/waflib/Context.py"
        sed -i 's/imp\.new_module(WSCRIPT_FILE)/types.ModuleType(WSCRIPT_FILE)/' "${SRC}/aubio/waflib/Context.py"
    fi
    grep -q '^import os,re,sys,types$' "${SRC}/aubio/waflib/Context.py"
    if grep -q "m='rU'" "${SRC}/aubio/waflib/ConfigSet.py" "${SRC}/aubio/waflib/Context.py"; then
        sed -i "s/m='rU'/m='r'/" "${SRC}/aubio/waflib/ConfigSet.py" "${SRC}/aubio/waflib/Context.py"
    fi
    if grep -q "node.read('rU',encoding)" "${SRC}/aubio/waflib/Context.py"; then
        sed -i "s/node.read('rU',encoding)/node.read('r',encoding)/" "${SRC}/aubio/waflib/Context.py"
    fi
    rm -rf "${BUILD}/aubio-build" "${DEPS}/aubio"
    cp -R "${SRC}/aubio" "${BUILD}/aubio-build"
    (
        cd "${BUILD}/aubio-build"
        export CC="gcc"
        export CFLAGS="${AUBIO_CFLAGS}"
        export LDFLAGS="${AUBIO_LDFLAGS}"
        export LIBS="${AUBIO_LIBS}"
        export PKG_CONFIG_PATH="${DEPS}/fftw/lib/pkgconfig${PKG_CONFIG_PATH:+:${PKG_CONFIG_PATH}}"
        python3 ./waf configure "${AUBIO_FLAGS[@]}"
        python3 ./waf build
    )
    archive="$(find "${BUILD}/aubio-build/build" -name 'libaubio.a' | head -1)"
    [[ -n "${archive}" ]] || { echo "aubio did not produce libaubio.a" >&2; exit 1; }
    mkdir -p "${DEPS}/aubio/lib" "${DEPS}/aubio/include/aubio"
    cp "${archive}" "${DEPS}/aubio/lib/libaubio.a"
    cp "${SRC}/aubio/src/aubio.h" "${DEPS}/aubio/include/aubio/aubio.h"
    (cd "${SRC}/aubio/src" && find . -name '*.h' -print0) | while IFS= read -r -d '' header; do
        mkdir -p "${DEPS}/aubio/include/aubio/$(dirname "${header}")"
        cp "${SRC}/aubio/src/${header}" "${DEPS}/aubio/include/aubio/${header}"
    done
    nm "${DEPS}/aubio/lib/libaubio.a" | grep 'aubio_tempo' >/dev/null \
        || { echo "aubio_tempo missing" >&2; exit 1; }
    nm "${DEPS}/aubio/lib/libaubio.a" | grep 'fftwf_' >/dev/null \
        || { echo "aubio is not linked to FFTW3F" >&2; exit 1; }
    write_stamp "${BUILD}/.stamp-aubio" "${AUBIO_STAMP}"
fi

# ---- FFmpeg --------------------------------------------------------------
FFMPEG_FLAGS=(
    --prefix="${DEPS}/ffmpeg"
    --target-os=linux --arch="$(uname -m)"
    --disable-x86asm
    --disable-everything
    --disable-doc
    --disable-programs
    --disable-debug
    --disable-network
    --disable-autodetect
    --enable-static
    --disable-shared
    --enable-avcodec
    --enable-avformat
    --enable-avutil
    --enable-swresample
    --enable-avfilter
    --enable-filter=ebur128,aspectralstats,astats,aresample,aformat,anull,abuffer,abuffersink
    --enable-decoder=mp3,mp3float
    --enable-decoder=aac,aac_latm
    --enable-decoder=alac
    --enable-decoder=flac
    --enable-decoder=pcm_s16le,pcm_s24le,pcm_s32le,pcm_f32le
    --enable-decoder=pcm_s16be,pcm_s24be,pcm_s32be
    --enable-decoder=pcm_alaw,pcm_mulaw
    --enable-decoder=vorbis
    --enable-decoder=opus
    --enable-decoder=ape
    --enable-decoder=wavpack
    --enable-decoder=dsd_lsbf,dsd_msbf,dsd_lsbf_planar,dsd_msbf_planar
    --enable-demuxer=mp3
    --enable-demuxer=aac
    --enable-demuxer=mov,m4v
    --enable-demuxer=flac
    --enable-demuxer=wav
    --enable-demuxer=aiff
    --enable-demuxer=ogg
    --enable-demuxer=ape
    --enable-demuxer=wv
    --enable-demuxer=dsf,dff
    --enable-parser=mpegaudio
    --enable-parser=aac,aac_latm
    --enable-parser=flac
    --enable-parser=vorbis
    --enable-parser=opus
    --enable-protocol=file
    --extra-cflags="-O2 -fPIC"
    --extra-ldflags="-fPIC"
)
FFMPEG_STAMP="ffmpeg=${FFMPEG_VERSION}/${FFMPEG_SHA256} flags=$(hash_words "${FFMPEG_FLAGS[@]}") cc=${CC_VERSION} host=${HOST}"
if ! stamp_matches "${BUILD}/.stamp-ffmpeg" "${FFMPEG_STAMP}" \
      || [[ ! -f "${DEPS}/ffmpeg/lib/libavfilter.a" ]]; then
    echo "==> Building FFmpeg ${FFMPEG_VERSION} (analysis filters, static)"
    # The filter, decoder, demuxer, parser and protocol list below is copied
    # line for line from scripts/build-ffmpeg-darwin.sh. Keep dsf,dff even
    # though FFmpeg 9 has no dff component: the point is to reproduce what
    # the original build does, including its failure on sample.dff.
    rm -rf "${BUILD}/ffmpeg-build" "${DEPS}/ffmpeg"
    mkdir -p "${BUILD}/ffmpeg-build"
    (
        cd "${BUILD}/ffmpeg-build"
        "${SRC}/ffmpeg/configure" "${FFMPEG_FLAGS[@]}"
    )
    make -C "${BUILD}/ffmpeg-build" -j"${JOBS}"
    make -C "${BUILD}/ffmpeg-build" install
    [[ -f "${DEPS}/ffmpeg/lib/libavfilter.a" ]] || { echo "FFmpeg archives were not produced" >&2; exit 1; }
    write_stamp "${BUILD}/.stamp-ffmpeg" "${FFMPEG_STAMP}"
fi
for filter in ebur128 aspectralstats astats; do
    nm "${DEPS}/ffmpeg/lib/libavfilter.a" 2>/dev/null | grep "ff_af_${filter}" >/dev/null \
        || { echo "FFmpeg filter ${filter} missing" >&2; exit 1; }
done

# ---- TagLib --------------------------------------------------------------
TAGLIB_CMAKE_FLAGS=(
    -S "${SRC}/taglib"
    -B "${BUILD}/taglib-build"
    -DCMAKE_BUILD_TYPE=Release
    -DCMAKE_INSTALL_PREFIX="${DEPS}/taglib"
    -DCMAKE_POSITION_INDEPENDENT_CODE=ON
    -DBUILD_SHARED_LIBS=OFF
    -DBUILD_TESTING=OFF
    -DBUILD_EXAMPLES=OFF
    -DBUILD_BINDINGS=ON
    -DWITH_ZLIB=ON
)
TAGLIB_STAMP="taglib=${TAGLIB_VERSION}/${TAGLIB_SHA256} flags=$(hash_words "${TAGLIB_CMAKE_FLAGS[@]}") cxx=${CXX_VERSION} cmake=${CMAKE_VERSION} zlib=${ZLIB_VERSION} host=${HOST}"
if ! stamp_matches "${BUILD}/.stamp-taglib" "${TAGLIB_STAMP}" \
      || [[ ! -f "${DEPS}/taglib/lib/libtag.a" || ! -f "${DEPS}/taglib/lib/libtag_c.a" ]]; then
    echo "==> Building TagLib ${TAGLIB_VERSION}"
    rm -rf "${BUILD}/taglib-build" "${DEPS}/taglib"
    cmake "${TAGLIB_CMAKE_FLAGS[@]}"
    cmake --build "${BUILD}/taglib-build" --parallel "${JOBS}"
    cmake --install "${BUILD}/taglib-build"
    [[ -f "${DEPS}/taglib/lib/libtag.a" ]] || { echo "TagLib static archive missing" >&2; exit 1; }
    [[ -f "${DEPS}/taglib/lib/libtag_c.a" ]] || { echo "TagLib C bindings archive missing" >&2; exit 1; }
    [[ -f "${DEPS}/taglib/include/taglib/tag_c.h" ]] || { echo "TagLib C bindings header missing" >&2; exit 1; }
    write_stamp "${BUILD}/.stamp-taglib" "${TAGLIB_STAMP}"
fi
[[ -f "${DEPS}/taglib/include/taglib/tag_c.h" ]] || { echo "TagLib C bindings header missing" >&2; exit 1; }

# ---- original sources, read from the pinned commit -----------------------
echo "==> Extracting original sources from ${BASE}"
rm -rf "${ORIGINALS}"
mkdir -p "${ORIGINALS}"
git -C "${ROOT}" archive "${BASE}" Packages/NativeAnalysis Packages/NativeTagLib \
    | tar -x -C "${ORIGINALS}"
[[ -f "${ORIGINALS}/Packages/NativeAnalysis/Sources/NativeAnalysis/ffmpeg_analyzer.h" ]]
[[ -f "${ORIGINALS}/Packages/NativeTagLib/Sources/NativeTagLib/Properties.cpp" ]]

# ---- CLIs ----------------------------------------------------------------
# Both wrappers are keyed on their own bytes, the pinned originals, the linked
# archives, the compiler and this script.
CLI_STAMP="base=${BASE} build=$(hash_file "$0") analyzer=$(hash_file "${MOBILE}/tools/parity/analyzer_main.c") tag=$(hash_file "${MOBILE}/tools/parity/tag_main.cpp") cc=${CC_VERSION} cxx=${CXX_VERSION} libs=$(hash_file "${DEPS}/ffmpeg/lib/libavfilter.a")/$(hash_file "${DEPS}/ffmpeg/lib/libavformat.a")/$(hash_file "${DEPS}/ffmpeg/lib/libavcodec.a")/$(hash_file "${DEPS}/ffmpeg/lib/libswresample.a")/$(hash_file "${DEPS}/ffmpeg/lib/libavutil.a")/$(hash_file "${DEPS}/aubio/lib/libaubio.a")/$(hash_file "${DEPS}/fftw/lib/libfftw3f.a")/$(hash_file "${DEPS}/taglib/lib/libtag_c.a")/$(hash_file "${DEPS}/taglib/lib/libtag.a")"
if ! stamp_matches "${BUILD}/.stamp-cli" "${CLI_STAMP}" \
      || [[ ! -x "${BIN}/analyze" || ! -x "${BIN}/tagd" ]]; then
    echo "==> Compiling the original analyzer and TagLib shim"
    # The original header declares AVChannelLayout locals without initializing
    # them before av_channel_layout_copy(), and FFmpeg uninitializes the
    # destination first. Zero initialization is a Linux harness adaptation to
    # that undefined behavior; the macOS outcome is unverified. No source is
    # changed.
    if ! cc -ftrivial-auto-var-init=zero -x c -c /dev/null -o /dev/null 2>/dev/null; then
        echo "the compiler does not support -ftrivial-auto-var-init=zero" >&2
        exit 1
    fi
    cc -O2 -std=c11 -Wall -Wextra -ftrivial-auto-var-init=zero \
        -I"${ORIGINALS}/Packages/NativeAnalysis/Sources/NativeAnalysis/include" \
        -I"${ORIGINALS}/Packages/NativeAnalysis/Sources/NativeAnalysis" \
        -I"${DEPS}/ffmpeg/include" -I"${DEPS}/aubio/include" \
        "${MOBILE}/tools/parity/analyzer_main.c" \
        "${ORIGINALS}/Packages/NativeAnalysis/Sources/NativeAnalysis/bridge.c" \
        "${ORIGINALS}/Packages/NativeAnalysis/Sources/NativeAnalysis/ffmpeg_shared_mu.c" \
        -Wl,--start-group \
            "${DEPS}/ffmpeg/lib/libavfilter.a" \
            "${DEPS}/ffmpeg/lib/libavformat.a" \
            "${DEPS}/ffmpeg/lib/libavcodec.a" \
            "${DEPS}/ffmpeg/lib/libswresample.a" \
            "${DEPS}/ffmpeg/lib/libavutil.a" \
        -Wl,--end-group \
        "${DEPS}/aubio/lib/libaubio.a" "${DEPS}/fftw/lib/libfftw3f.a" \
        -lm -lpthread -ldl \
        -o "${BIN}/analyze"

    g++ -O2 -std=c++17 -Wall -Wextra \
        -I"${ORIGINALS}/Packages/NativeTagLib/Sources/NativeTagLib/include" \
        -I"${DEPS}/taglib/include/taglib" -I"${DEPS}/taglib/include" \
        "${MOBILE}/tools/parity/tag_main.cpp" \
        "${ORIGINALS}/Packages/NativeTagLib/Sources/NativeTagLib/Properties.cpp" \
        "${DEPS}/taglib/lib/libtag_c.a" \
        -Wl,--start-group "${DEPS}/taglib/lib/libtag.a" -Wl,--end-group -lz -lpthread \
        -o "${BIN}/tagd"
    write_stamp "${BUILD}/.stamp-cli" "${CLI_STAMP}"
fi

# ---- provenance -----------------------------------------------------------
{
    echo "original-commit=${BASE}"
    echo "ffmpeg=${FFMPEG_VERSION} ${FFMPEG_SHA256}"
    echo "aubio=${AUBIO_VERSION} ${AUBIO_SHA256}"
    echo "fftw=${FFTW_VERSION} ${FFTW_SHA256}"
    echo "taglib=${TAGLIB_VERSION} ${TAGLIB_SHA256}"
    echo "host=${HOST}"
    echo "compiler=${CC_VERSION}"
    echo "cxx=${CXX_VERSION}"
    echo "jobs=${JOBS}"
} > "${BUILD}/provenance.txt"

echo "parity native harness ready: ${BIN}/analyze, ${BIN}/tagd"
