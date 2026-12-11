#!/usr/bin/env bash
# Fetch the pinned TagLib release used by the Android and host tag readers.
#
# Usage: mobile/NativeTagLib/fetch.sh <destination>
#
# The destination is a build-owned extraction directory. The script refuses to
# delete a directory it did not create. The only trusted input is the archive
# with the pinned SHA-256: it is extracted on every run, and an existing tree is
# kept only when it is identical to that extraction.
set -euo pipefail

VERSION="2.3.2"
SHA256="3ca2d8afaa7f1cf7f6ed10e511ebc368bfacd6dcaa3dbfa690b89e502e8963dc"
URL="https://taglib.org/releases/taglib-${VERSION}.tar.gz"
OWNED=".airmedy-taglib-build-owned"

if [[ $# -ne 1 ]]; then
    echo "usage: $0 <destination>" >&2
    exit 2
fi
DEST="$1"
MOBILE_ROOT="$(cd "$(dirname "$0")/.." && pwd)"
CACHE="${MOBILE_ROOT}/build/taglib-cache"
ARCHIVE="${CACHE}/taglib-${VERSION}.tar.gz"

verify() {
    if command -v sha256sum >/dev/null 2>&1; then
        sha256sum -c -
    else
        shasum -a 256 -c -
    fi
}

mkdir -p "${CACHE}"
if [[ ! -f "${ARCHIVE}" ]] || ! printf '%s  %s\n' "${SHA256}" "${ARCHIVE}" | verify >/dev/null 2>&1; then
    TEMP="$(mktemp "${CACHE}/taglib-${VERSION}.XXXXXX")"
    trap 'rm -f "${TEMP}"' EXIT
    echo "==> Downloading TagLib ${VERSION} from ${URL}" >&2
    curl --fail --location --retry 3 "${URL}" -o "${TEMP}"
    printf '%s  %s\n' "${SHA256}" "${TEMP}" | verify
    mv -f "${TEMP}" "${ARCHIVE}"
    trap - EXIT
fi
printf '%s  %s\n' "${SHA256}" "${ARCHIVE}" | verify

if [[ -e "${DEST}" && ! -d "${DEST}" ]]; then
    echo "refusing to replace non-directory TagLib destination: ${DEST}" >&2
    exit 2
fi
if [[ -d "${DEST}" && -n "$(ls -A "${DEST}" 2>/dev/null)" && ! -f "${DEST}/${OWNED}" ]]; then
    echo "refusing to delete a TagLib directory this script did not create: ${DEST}" >&2
    exit 2
fi

WORK="$(mktemp -d "${CACHE}/extract.XXXXXX")"
trap 'rm -rf "${WORK}"' EXIT
tar -xzf "${ARCHIVE}" -C "${WORK}"
SOURCE="${WORK}/taglib-${VERSION}"
[[ -f "${SOURCE}/CMakeLists.txt" ]] || { echo "TagLib archive has no CMakeLists.txt" >&2; exit 1; }
printf 'TagLib %s build-owned extraction\n' "${VERSION}" > "${SOURCE}/${OWNED}"

# Keeping an identical tree preserves incremental builds.
if [[ -d "${DEST}" ]] && diff -r -q "${SOURCE}" "${DEST}" >/dev/null 2>&1; then
    echo "TagLib ${VERSION} source at ${DEST} matches the verified archive" >&2
    exit 0
fi
rm -rf "${DEST}"
mkdir -p "$(dirname "${DEST}")"
mv "${SOURCE}" "${DEST}"
echo "TagLib ${VERSION} ready at ${DEST}" >&2
