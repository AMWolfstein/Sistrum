#!/usr/bin/env bash
# Build the static analysis dependencies of NativeAnalysis for Android.
#
# Usage: mobile/NativeAnalysis/build-android.sh [arm64-v8a]
#
# Output (ignored by git): mobile/build/analysis-android/<abi>/{fftw,aubio,ffmpeg}
#
# Versions, archives and SHA-256 values are the latest stable releases, the
# same ones mobile/tools/parity/build.sh uses for the host:
#   FFTW 3.3.11 single precision, static, PIC, no Fortran or docs
#   aubio 0.4.9 (complete PyPI source distribution, waf), linked to FFTW3F
#   FFmpeg 9.1 static with the desktop analysis filters, decoders, demuxers,
#   parsers and protocol list copied line for line.
# No upstream C source is changed. The only edits are the two waf Python 3.11+
# compatibility fixes that the desktop script also applies.
#
# Every output carries an input stamp (archive, flags, compiler); an output is
# reused only when its stamp matches.
set -euo pipefail

ABI="${1:-arm64-v8a}"
case "${ABI}" in
    arm64-v8a) ARCH="aarch64"; TRIPLE="aarch64-linux-android" ;;
    *) echo "Unsupported ABI: ${ABI}" >&2; exit 1 ;;
esac

MOBILE="$(cd "$(dirname "$0")/.." && pwd)"
BUILD="${MOBILE}/build/analysis-android"
CACHE="${BUILD}/cache"
SRC="${BUILD}/src"
WORK="${BUILD}/work-${ABI}"
OUT="${BUILD}/${ABI}"
JOBS="$(getconf _NPROCESSORS_ONLN)"
API=31

SDK_DIR="${ANDROID_HOME:-}"
if [[ -f "${MOBILE}/local.properties" ]]; then
    configured="$(awk -F= '/^sdk.dir=/{print $2}' "${MOBILE}/local.properties")"
    [[ -n "${configured}" ]] && SDK_DIR="${configured}"
fi
NDK_VERSION="30.0.16248370"
NDK="${ANDROID_NDK_ROOT_OVERRIDE:-${SDK_DIR}/ndk/${NDK_VERSION}}"
case "$(uname -s)" in
    Darwin) HOST_TAG=darwin-x86_64 ;;
    Linux) HOST_TAG=linux-x86_64 ;;
    *) echo "Android analysis builds require macOS or x64 Linux" >&2; exit 1 ;;
esac
TOOLCHAIN="${NDK}/toolchains/llvm/prebuilt/${HOST_TAG}"
CC="${TOOLCHAIN}/bin/${TRIPLE}${API}-clang"
AR="${TOOLCHAIN}/bin/llvm-ar"
RANLIB="${TOOLCHAIN}/bin/llvm-ranlib"
NM="${TOOLCHAIN}/bin/llvm-nm"
[[ -x "${CC}" ]] || { echo "Android NDK ${NDK_VERSION} is required at ${NDK}" >&2; exit 1; }
CC_VERSION="$("${CC}" --version | sed -n '1p')"

FFMPEG_VERSION="9.1"
FFMPEG_URL="https://ffmpeg.org/releases/ffmpeg-${FFMPEG_VERSION}.tar.gz"
FFMPEG_SHA256="a7a5c7219a9232e2017f7584922b50e96c1d6d7b55737184f94e394a229d13c7"
AUBIO_VERSION="0.4.9"
AUBIO_URL="https://files.pythonhosted.org/packages/cd/80/302d89240603e5347c7f8026c8b02c59f8dfaec66c91a743d82de7c86006/aubio-${AUBIO_VERSION}.tar.gz"
AUBIO_SHA256="df1244f6c4cf5bea382c8c2d35aa43bc31f4cf631fe325ae3992c219546a4202"
FFTW_VERSION="3.3.11"
FFTW_URL="https://www.fftw.org/fftw-${FFTW_VERSION}.tar.gz"
FFTW_SHA256="5630c24cdeb33b131612f7eb4b1a9934234754f9f388ff8617458d0be6f239a1"

hash_words() { printf '%s\n' "$@" | sha256sum | cut -d' ' -f1; }
hash_file() { sha256sum "$1" | cut -d' ' -f1; }
stamp_matches() { [[ -f "$1" && "$(cat "$1")" == "$2" ]]; }
# nm output is read whole: with pipefail, grep -q closing the pipe early would
# fail the check through SIGPIPE.
has_symbol() {
    local symbols
    symbols="$("${NM}" "$1" 2>/dev/null)"
    grep -q -- "$2" <<<"${symbols}"
}

fetch() {
    local name="$1" url="$2" sha="$3"
    local archive="${CACHE}/${name}.tar.gz"
    mkdir -p "${CACHE}"
    # The host harness keeps the same verified archives; reuse them offline.
    local host="${MOBILE}/build/parity/cache/${name}.tar.gz"
    if [[ ! -f "${archive}" && -f "${host}" ]]; then cp "${host}" "${archive}"; fi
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
    local source="${SRC}/${name}" marker="${SRC}/.${name}.extracted"
    if [[ -f "${marker}" && "$(cat "${marker}")" == "${sha}" && -d "${source}" ]]; then return; fi
    rm -rf "${source}"
    mkdir -p "${source}"
    tar -xzf "${CACHE}/${name}.tar.gz" -C "${source}" --strip-components=1
    printf '%s' "${sha}" > "${marker}"
}

fetch ffmpeg "${FFMPEG_URL}" "${FFMPEG_SHA256}"
fetch aubio "${AUBIO_URL}" "${AUBIO_SHA256}"
fetch fftw "${FFTW_URL}" "${FFTW_SHA256}"
extract ffmpeg "${FFMPEG_SHA256}"
extract aubio "${AUBIO_SHA256}"
extract fftw "${FFTW_SHA256}"
mkdir -p "${OUT}" "${WORK}"

# ---- FFTW3F ---------------------------------------------------------------
FFTW_FLAGS=(
    --host="${TRIPLE}" --prefix="${OUT}/fftw"
    --disable-shared --enable-static --with-pic --enable-single
    --disable-fortran --disable-doc
)
FFTW_CFLAGS="-Oz -fPIC -ffunction-sections -fdata-sections -fno-asynchronous-unwind-tables -fno-unwind-tables"
FFTW_STAMP="fftw=${FFTW_VERSION}/${FFTW_SHA256} flags=$(hash_words "${FFTW_FLAGS[@]}" "${FFTW_CFLAGS}") cc=${CC_VERSION}"
if ! stamp_matches "${OUT}/.stamp-fftw" "${FFTW_STAMP}" || [[ ! -f "${OUT}/fftw/lib/libfftw3f.a" ]]; then
    echo "==> Building FFTW ${FFTW_VERSION} for ${ABI}"
    rm -rf "${WORK}/fftw" "${OUT}/fftw"
    mkdir -p "${WORK}/fftw"
    (
        cd "${WORK}/fftw"
        CC="${CC}" AR="${AR}" RANLIB="${RANLIB}" CFLAGS="${FFTW_CFLAGS}" \
            "${SRC}/fftw/configure" "${FFTW_FLAGS[@]}"
    )
    make -C "${WORK}/fftw" -j"${JOBS}"
    make -C "${WORK}/fftw" install
    has_symbol "${OUT}/fftw/lib/libfftw3f.a" 'fftwf_plan_dft_1d' \
        || { echo "fftwf_plan_dft_1d missing from libfftw3f.a" >&2; exit 1; }
    printf '%s' "${FFTW_STAMP}" > "${OUT}/.stamp-fftw"
fi
mkdir -p "${OUT}/fftw/lib/pkgconfig"
cat > "${OUT}/fftw/lib/pkgconfig/fftw3f.pc" <<EOF
prefix=${OUT}/fftw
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
    --with-target-platform=android
    --prefix="${OUT}/aubio"
)
AUBIO_CFLAGS="-Oz -fPIC -ffunction-sections -fdata-sections -fno-asynchronous-unwind-tables -fno-unwind-tables -I${OUT}/fftw/include"
AUBIO_LDFLAGS="-L${OUT}/fftw/lib"
AUBIO_STAMP="aubio=${AUBIO_VERSION}/${AUBIO_SHA256} flags=$(hash_words "${AUBIO_FLAGS[@]}" "${AUBIO_CFLAGS}" "${AUBIO_LDFLAGS}") fftw=$(hash_file "${OUT}/fftw/lib/libfftw3f.a") cc=${CC_VERSION} python=$(python3 --version)"
if ! stamp_matches "${OUT}/.stamp-aubio" "${AUBIO_STAMP}" \
      || [[ ! -f "${OUT}/aubio/lib/libaubio.a" || ! -f "${OUT}/aubio/include/aubio/aubio.h" ]]; then
    echo "==> Building aubio ${AUBIO_VERSION} for ${ABI}"
    rm -rf "${WORK}/aubio" "${OUT}/aubio"
    cp -R "${SRC}/aubio" "${WORK}/aubio"
    # The bundled waf predates Python 3.11/3.12: the same two upstream
    # compatibility fixes as scripts/build-aubio-darwin.sh. Build tooling only.
    sed -i -e 's/^import os,re,imp,sys$/import os,re,sys,types/' "${WORK}/aubio/waflib/Context.py"
    sed -i 's/imp\.new_module(WSCRIPT_FILE)/types.ModuleType(WSCRIPT_FILE)/' "${WORK}/aubio/waflib/Context.py"
    sed -i "s/m='rU'/m='r'/" "${WORK}/aubio/waflib/ConfigSet.py" "${WORK}/aubio/waflib/Context.py"
    sed -i "s/node.read('rU',encoding)/node.read('r',encoding)/" "${WORK}/aubio/waflib/Context.py"
    (
        cd "${WORK}/aubio"
        export CC AR
        export CFLAGS="${AUBIO_CFLAGS}"
        export LDFLAGS="${AUBIO_LDFLAGS}"
        export LIBS="-lfftw3f"
        export PKG_CONFIG_PATH="${OUT}/fftw/lib/pkgconfig"
        export PKG_CONFIG_LIBDIR="${OUT}/fftw/lib/pkgconfig"
        python3 ./waf configure "${AUBIO_FLAGS[@]}"
        python3 ./waf build
    )
    archive="$(find "${WORK}/aubio/build" -name 'libaubio.a' | head -1)"
    [[ -n "${archive}" ]] || { echo "aubio did not produce libaubio.a" >&2; exit 1; }
    grep -q '^#define HAVE_FFTW3F 1$' "${WORK}/aubio/build/src/config.h" \
        || { echo "aubio was not configured with FFTW3F" >&2; exit 1; }
    mkdir -p "${OUT}/aubio/lib" "${OUT}/aubio/include/aubio"
    cp "${archive}" "${OUT}/aubio/lib/libaubio.a"
    (cd "${SRC}/aubio/src" && find . -name '*.h' -print0) | while IFS= read -r -d '' header; do
        mkdir -p "${OUT}/aubio/include/aubio/$(dirname "${header}")"
        cp "${SRC}/aubio/src/${header}" "${OUT}/aubio/include/aubio/${header}"
    done
    has_symbol "${OUT}/aubio/lib/libaubio.a" 'aubio_tempo' || { echo "aubio_tempo missing" >&2; exit 1; }
    has_symbol "${OUT}/aubio/lib/libaubio.a" 'fftwf_' || { echo "aubio is not linked to FFTW3F" >&2; exit 1; }
    printf '%s' "${AUBIO_STAMP}" > "${OUT}/.stamp-aubio"
fi

# ---- FFmpeg (analysis build) ------------------------------------------------
FFMPEG_FLAGS=(
    --prefix="${OUT}/ffmpeg"
    --target-os=android --arch="${ARCH}" --enable-cross-compile
    --cc="${CC}" --ar="${AR}" --ranlib="${RANLIB}" --nm="${NM}"
    --disable-everything
    --disable-doc
    --disable-programs
    --disable-debug
    --disable-network
    --disable-autodetect
    --enable-static
    --disable-shared
    --enable-pic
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
    --extra-cflags="-Oz -fPIC -ffunction-sections -fdata-sections -fno-asynchronous-unwind-tables -fno-unwind-tables"
)
FFMPEG_STAMP="ffmpeg=${FFMPEG_VERSION}/${FFMPEG_SHA256} flags=$(hash_words "${FFMPEG_FLAGS[@]}") cc=${CC_VERSION}"
if ! stamp_matches "${OUT}/.stamp-ffmpeg" "${FFMPEG_STAMP}" || [[ ! -f "${OUT}/ffmpeg/lib/libavfilter.a" ]]; then
    echo "==> Building FFmpeg ${FFMPEG_VERSION} analysis libraries for ${ABI}"
    rm -rf "${WORK}/ffmpeg" "${OUT}/ffmpeg"
    mkdir -p "${WORK}/ffmpeg"
    (
        cd "${WORK}/ffmpeg"
        "${SRC}/ffmpeg/configure" "${FFMPEG_FLAGS[@]}"
    )
    make -C "${WORK}/ffmpeg" -j"${JOBS}"
    make -C "${WORK}/ffmpeg" install
    printf '%s' "${FFMPEG_STAMP}" > "${OUT}/.stamp-ffmpeg"
fi
for filter in ebur128 aspectralstats astats; do
    has_symbol "${OUT}/ffmpeg/lib/libavfilter.a" "ff_af_${filter}" \
        || { echo "FFmpeg filter ${filter} missing" >&2; exit 1; }
done

{
    echo "original-commit=e03ae81"
    echo "ffmpeg=${FFMPEG_VERSION} ${FFMPEG_SHA256}"
    echo "aubio=${AUBIO_VERSION} ${AUBIO_SHA256}"
    echo "fftw=${FFTW_VERSION} ${FFTW_SHA256}"
    echo "abi=${ABI} api=${API}"
    echo "compiler=${CC_VERSION}"
} > "${OUT}/provenance.txt"
echo "NativeAnalysis Android dependencies ready in ${OUT}"
