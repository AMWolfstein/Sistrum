#!/usr/bin/env bash
# Regenerate the T001 golden outputs from the unmodified original sources.
#
# Usage: mobile/tools/parity/generate.sh <output-dir>
#
# Writes, with byte-identical content on every run:
#   <output-dir>/tags/<fixture>.json
#   <output-dir>/analysis/<fixture>.json
#   <output-dir>/analysis/signal-<name>.json
#   <output-dir>/provenance.json
set -euo pipefail

ROOT="$(cd "$(dirname "$0")/../../.." && pwd)"
MOBILE="${ROOT}/mobile"
BUILD="${MOBILE}/build/parity"
BIN="${BUILD}/bin"
BASE="e03ae81"

if [[ $# -ne 1 ]]; then
    echo "usage: $0 <output-dir>" >&2
    exit 2
fi
OUT="$1"
mkdir -p "${OUT}"

bash "${MOBILE}/tools/parity/build.sh"

FIXTURES="${ROOT}/AirmedyTests/LibraryFixtures.bundle"
SIGNALS="$(mktemp -d "${BUILD}/signals.XXXXXX")"
WORK="$(mktemp -d "${BUILD}/generate.XXXXXX")"
trap 'rm -rf "${SIGNALS}" "${WORK}"' EXIT

python3 "${ROOT}/workflow/tasks/M001/tools/signals.py" "${SIGNALS}"

rm -rf "${OUT}/tags" "${OUT}/analysis"
mkdir -p "${OUT}/tags" "${OUT}/analysis"

# The fixture inventory is the pinned original tree, not whatever is on disk.
mapfile -t NAMES < <(
    git -C "${ROOT}" ls-tree --name-only "${BASE}" -- "AirmedyTests/LibraryFixtures.bundle/" \
        | sed 's#.*/##' | grep -v '^README.md$' | sort
)
if [[ ${#NAMES[@]} -ne 15 ]]; then
    echo "expected 15 pinned audio fixtures, found ${#NAMES[@]}" >&2
    exit 1
fi

for name in "${NAMES[@]}"; do
    fixture="${FIXTURES}/${name}"
    [[ -f "${fixture}" ]] || { echo "missing fixture ${fixture}" >&2; exit 1; }
    art="${WORK}/artwork.bin"
    dump="${WORK}/tags.json"
    rm -f "${art}"
    if ! "${BIN}/analyze" "${fixture}" > "${OUT}/analysis/${name}.json" 2>/dev/null; then
        # The original build can reject a fixture (sample.dff has no dff
        # demuxer). The analyzer writes the real error object itself; accept it
        # only when the file is valid JSON with an error field.
        python3 - "${OUT}/analysis/${name}.json" <<'PY'
import json, sys
result = json.load(open(sys.argv[1], encoding="utf-8"))
if "error" not in result:
    raise SystemExit("analyzer failed without an error result")
PY
        echo "recorded original analyzer failure for ${name}" >&2
    fi
    "${BIN}/tagd" "${fixture}" "${art}" > "${dump}"
    if [[ -f "${art}" ]]; then
        python3 "${MOBILE}/tools/parity/finish_tags.py" "${dump}" "${fixture}" "${art}" \
            > "${OUT}/tags/${name}.json"
    else
        python3 "${MOBILE}/tools/parity/finish_tags.py" "${dump}" "${fixture}" - \
            > "${OUT}/tags/${name}.json"
    fi
done

for wav in "${SIGNALS}"/*.wav; do
    [[ -f "${wav}" ]] || continue
    name="$(basename "${wav}" .wav)"
    "${BIN}/analyze" "${wav}" > "${OUT}/analysis/signal-${name}.json"
done

python3 - "${ROOT}" "${OUT}" "${FIXTURES}" "${SIGNALS}" "${BUILD}/provenance.txt" <<'PY'
import hashlib, json, pathlib, sys

root, out, fixtures, signals, provenance = map(pathlib.Path, sys.argv[1:])
pins = {}
for line in provenance.read_text().splitlines():
    key, _, value = line.partition("=")
    pins[key] = value.split(" ")[0] if key in ("ffmpeg", "aubio", "fftw", "taglib") else value
pins["sha256"] = {
    key: value.split(" ")[1]
    for key, value in (line.split("=", 1) for line in provenance.read_text().splitlines() if "=" in line)
    if key in ("ffmpeg", "aubio", "fftw", "taglib")
}

config = root / "mobile/build/parity/ffmpeg-build/ffbuild/config.mak"
demuxers = {"iff": "absent", "dff": "absent", "dsf": "absent"}
if config.is_file():
    for line in config.read_text().splitlines():
        for name in demuxers:
            if line.startswith(f"CONFIG_{name.upper()}_DEMUXER="):
                demuxers[name] = line.split("=", 1)[1]

def digest(path):
    return hashlib.sha256(path.read_bytes()).hexdigest()

result = {
    "recipe": "bash mobile/tools/parity/generate.sh <dir>",
    "pins": pins,
    "ffmpeg_demuxers": demuxers,
    "sample_dff": json.loads((out / "analysis/sample.dff.json").read_text(encoding="utf-8")),
    "inputs": {
        "fixtures": {p.name: digest(p) for p in sorted(fixtures.iterdir()) if p.is_file() and p.name != "README.md"},
        "signals": {p.stem: digest(p) for p in sorted(signals.glob("*.wav"))},
    },
}
(out / "provenance.json").write_text(json.dumps(result, indent=1, sort_keys=True) + "\n")
PY

echo "golden outputs written to ${OUT}"
