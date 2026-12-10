#!/usr/bin/env python3
"""Turn a raw NativeTagLib dump into the field set of TagLibMetadataExtractor.

The native dump comes from the unmodified shim and TagLib. This script applies
only the fallbacks and formatting that live in the original Swift extractor
(TagLibMetadataExtractor.swift and LibraryPolicy.sort), because Swift cannot
run on this Linux host. It never invents values: every field comes from the
dump or from the original source formula applied to those tags.

Usage: finish_tags.py <dump.json> <source-file> <artwork-bin-or-->
"""
import datetime
import hashlib
import json
import os
import pathlib
import re
import sys
import unicodedata


def fold(value):
    decomposed = unicodedata.normalize("NFD", value)
    stripped = "".join(c for c in decomposed if unicodedata.category(c) != "Mn")
    return unicodedata.normalize("NFC", stripped).replace("đ", "d").replace("Đ", "D")


def sort_key(value):
    result = re.sub(r"^(the|a|an)\s+", "", value, flags=re.IGNORECASE)
    result = fold(result)
    while result and all(
        unicodedata.category(c).startswith(("P", "S")) or c.isspace() for c in result[0]
    ):
        result = result[1:]
    for match in list(re.finditer(r"[0-9]+", result))[::-1]:
        number = match.group()
        result = result[: match.start()] + "0" * max(0, 4 - len(number)) + number + result[match.end() :]
    return result.strip()


def parse_date(raw):
    value = raw.strip()
    date = re.match(r"[^T ]*", value).group()
    match = re.fullmatch(r"([0-9]{4})(?:-([0-9]{2})(?:-([0-9]{2}))?)?", date)
    if not match:
        return None
    year = int(match.group(1))
    if year <= 0:
        return None
    month = int(match.group(2)) if match.group(2) else None
    day = int(match.group(3)) if match.group(3) else None
    # Swift's DateComponents rejects a present but zero month or day.
    if month == 0 or day == 0:
        return None
    time = value[len(date) :]
    clock = r"[T ][0-9]{2}(?::[0-9]{2}(?::[0-9]{2}(?:\.[0-9]+)?)?)?(?:Z|[+-][0-9]{2}:?[0-9]{2})?"
    if time and (day is None or not re.fullmatch(clock, time)):
        return None
    try:
        datetime.date(year, month if month is not None else 1, day if day is not None else 1)
    except ValueError:
        return None
    return date


def parse_int(value):
    if not re.fullmatch(r"[+-]?[0-9]+", value):
        return 0
    number = int(value)
    # Swift Int is a signed 64-bit value on this platform.
    return number if -(2**63) <= number <= 2**63 - 1 else 0


def main():
    if len(sys.argv) != 4:
        raise SystemExit("usage: finish_tags.py <dump.json> <source-file> <artwork-bin-or-->")
    dump = json.loads(pathlib.Path(sys.argv[1]).read_text(encoding="utf-8"))
    source = pathlib.Path(sys.argv[2])
    artwork_path = sys.argv[3]
    tags = dump["properties"]

    def first(*keys):
        for key in keys:
            values = tags.get(key, [])
            if values and values[0]:
                return values[0]
        return ""

    def all_values(*keys):
        seen = set()
        result = []
        for key in keys:
            for value in tags.get(key, []):
                if value and value not in seen:
                    seen.add(value)
                    result.append(value)
        return "; ".join(result)

    def date(*keys):
        for key in keys:
            for value in tags.get(key, []):
                parsed = parse_date(value)
                if parsed is not None:
                    return parsed
        return None

    title = first("TITLE")
    album_title = first("ALBUM")
    release = date("TDRL", "RELEASEDATE", "TDRC", "DATE", "TYER", "YEAR") or ""
    original = date("TDOR", "ORIGINALDATE", "TORY") or release
    track_parts = first("TRACKNUMBER", "TRACK").split("/")
    disc_parts = first("DISCNUMBER", "DISC").split("/")
    total_tracks = first("TRACKTOTAL", "TOTALTRACKS")
    total_discs = first("DISCTOTAL", "TOTALDISCS")
    audio = dump["audio"]

    artwork = dump["artwork"]
    if artwork is not None:
        data = pathlib.Path(artwork_path).read_bytes()
        if len(data) != artwork["size"]:
            raise SystemExit("artwork dump size does not match the extracted bytes")
        artwork = {
            "size": artwork["size"],
            "mime": artwork["mime"],
            "sha256": hashlib.sha256(data).hexdigest(),
        }

    result = {
        "file": os.path.basename(source),
        "fileSize": source.stat().st_size,
        "format": dump["format"],
        "title": title,
        "sortTitle": first("TITLESORT", "TSOT", "sonm") or sort_key(title),
        "rawArtistNames": all_values("ARTIST", "TPE1", "©ART"),
        "rawAlbumArtistNames": all_values("ALBUMARTIST", "ALBUM ARTIST", "TPE2", "aART", "BAND"),
        "rawGenreNames": all_values("GENRE", "TCON", "©gen"),
        "rawComposerNames": all_values("COMPOSER", "TCOM", "©wrt"),
        "copyright": first("COPYRIGHT", "TCOP", "cprt", "©cpr"),
        "bpm": parse_int(first("BPM", "TBPM", "tmpo")),
        "label": first("LABEL", "PUBLISHER", "TPUB", "pub "),
        "isrc": first("ISRC", "TSRC"),
        "releaseDate": release,
        "originalDate": original,
        "trackNumber": parse_int(track_parts[0]),
        "discNumber": parse_int(disc_parts[0]),
        "totalTracks": parse_int(
            total_tracks if total_tracks else (track_parts[1] if len(track_parts) == 2 else "")
        ),
        "totalDiscs": parse_int(
            total_discs if total_discs else (disc_parts[1] if len(disc_parts) == 2 else "")
        ),
        "duration": audio["duration"],
        "bitrate": audio["bitrate"],
        "sampleRate": audio["sampleRate"],
        "bitDepth": audio["bitDepth"],
        "codec": audio["codec"],
        "albumTitle": album_title,
        "albumSortTitle": first("ALBUMSORT", "TSOA", "soal") or sort_key(album_title),
        "lyrics": first("LYRICS"),
        "artwork": artwork,
        "properties": {key: tags[key] for key in sorted(tags)},
    }
    json.dump(result, sys.stdout, ensure_ascii=False, indent=1)
    sys.stdout.write("\n")


if __name__ == "__main__":
    main()
