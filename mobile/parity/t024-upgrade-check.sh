#!/usr/bin/env bash
# T024 upgrade acceptance check on the user's phone (historical M001 record).
#
# e03ae81 predates the Sistrum application IDs, so this documents the original
# same-package T024 run rather than a current cross-package upgrade.
#
# Builds the pinned e03ae81 dev APK in an external git worktree, installs it
# after uninstalling only com.amwolfstein.sistrum.dev, seeds real user data
# (two tracks sharing a WAV file, a playlist, favorites, pending favorite and
# listening history) in the legacy Room database, installs the current dev APK
# over it, and verifies that the upgraded local database kept every row and
# that both seeded tracks' audio files exist on the device with the original
# WAV's SHA-256.
#
# Only the dev package is touched. Other packages and user media are
# untouched. This is the separate real-APK upgrade run; the in-suite
# DeviceValidationTest#M001_upgradeKeepsData builds and opens its own isolated
# v13 fixture independently of this script.
#
# Usage: bash mobile/parity/t024-upgrade-check.sh
set -euo pipefail

ROOT="$(cd "$(dirname "$0")/../.." && pwd)"
MOBILE="$ROOT/mobile"
DEV_PACKAGE="com.amwolfstein.sistrum.dev"
SERIAL="${ANDROID_SERIAL:-4ae58ea6}"
ADB="${ADB:-${ANDROID_HOME:-$HOME/Android/Sdk}/platform-tools/adb}"
OLD_COMMIT="e03ae81"
WORK="$(mktemp -d /tmp/t024-upgrade.XXXXXX)"
RUN_ID="$(date +%s)-$$-$RANDOM"
OLD_WT="$WORK/e03ae81-wt-$RUN_ID"
REMOTE_DB="/data/local/tmp/t024-upgrade-$RUN_ID.db"
REMOTE_WAV="/data/local/tmp/t024-upgrade-$RUN_ID.wav"
PUSHED_REMOTE=0
CURRENT_APK="$MOBILE/androidApp/build/outputs/apk/dev/debug/androidApp-dev-debug.apk"

cleanup() {
  local code=$?
  set +e
  if [ -d "$OLD_WT" ]; then
    git -C "$ROOT" worktree remove --force "$OLD_WT" >/dev/null 2>&1 || rm -rf "$OLD_WT"
  fi
  if [ "$PUSHED_REMOTE" = "1" ]; then
    "$ADB" -s "$SERIAL" shell rm -f "$REMOTE_DB" "$REMOTE_WAV" >/dev/null 2>&1
  fi
  rm -rf "$WORK"
  exit "$code"
}
trap cleanup EXIT

git -C "$ROOT" worktree add --detach "$OLD_WT" "$OLD_COMMIT" >/dev/null

# Build-time dependencies are untracked build artifacts in the normal checkout.
cp "$MOBILE/local.properties" "$OLD_WT/mobile/local.properties"
mkdir -p "$OLD_WT/mobile/NativeLua/Sources/NativeLua" "$OLD_WT/mobile/androidApp/build" "$OLD_WT/mobile/androidApp/src/main"
cp -a "$MOBILE/NativeLua/Sources/NativeLua/lua" "$OLD_WT/mobile/NativeLua/Sources/NativeLua/lua"
cp -a "$MOBILE/androidApp/build/ffmpeg" "$OLD_WT/mobile/androidApp/build/ffmpeg"
cp -a "$MOBILE/androidApp/src/main/jniLibs" "$OLD_WT/mobile/androidApp/src/main/jniLibs"

echo "Building e03ae81 dev APK from $OLD_WT"
(cd "$OLD_WT/mobile" && ./gradlew :androidApp:assembleDevDebug --no-daemon --max-workers=2 --console=plain >/dev/null)
OLD_APK="$OLD_WT/mobile/androidApp/build/outputs/apk/dev/debug/androidApp-dev-debug.apk"
cp "$OLD_APK" "$WORK/e03ae81-dev.apk"

echo "Building current dev APK"
(cd "$MOBILE" && ./gradlew :androidApp:assembleDevDebug --max-workers=2 --console=plain >/dev/null)
test -f "$CURRENT_APK"

SEED="$WORK/seed"
mkdir -p "$SEED"
python3 - "$SEED" <<'PY'
import hashlib, json, pathlib, sqlite3, sys, wave

out = pathlib.Path(sys.argv[1])
wav_path = out / "t024-upgrade.wav"
with wave.open(str(wav_path), "wb") as w:
    w.setnchannels(1)
    w.setsampwidth(2)
    w.setframerate(8000)
    w.writeframes(b"\x00\x00" * 8000)
wav = wav_path.read_bytes()
digest = hashlib.sha256(wav).hexdigest()
size = len(wav)
raw = {
    "title": "T024 Upgrade One",
    "sort_title": "t024 upgrade one",
    "album_id": "t024-upgrade-album",
    "release_date": "2026",
    "original_date": "2026",
    "track_number": 1,
    "total_tracks": 2,
    "disc_number": 1,
    "total_discs": 1,
    "duration": 1000,
    "bitrate": 128,
    "sample_rate": 8000,
    "bit_depth": 16,
    "format": "WAV",
    "codec": "PCM",
    "artwork_key": "",
    "raw_artist_names": "T024 Upgrade Artist",
    "raw_album_artist_names": "T024 Upgrade Artist",
    "raw_genre_names": "",
    "raw_composer_names": "",
    "copyright": "",
    "bpm": 0,
    "label": "",
    "isrc": "",
    "play_count": 7,
    "other_metadata": "{}",
    "file_size": size,
    "mtime": 1767225600,
    "is_favorite": True,
    "created_at": "2026-01-02T03:04:05.000Z",
    "updated_at": "2026-01-02T03:04:05.000Z",
    "artists": [{"name": "T024 Upgrade Artist"}],
    "album": {
        "title": "T024 Upgrade Album",
        "sort_title": "t024 upgrade album",
        "release_date": "2026",
        "original_date": "2026",
        "copyright": "",
        "artwork_key": "",
    },
    "album_artists": [{"name": "T024 Upgrade Artist"}],
    "genres": [],
    "composers": [],
}
raw2 = dict(raw, title="T024 Upgrade Two", sort_title="t024 upgrade two", track_number=2, is_favorite=False)

db_path = out / "library-sync.db"
db = sqlite3.connect(db_path)
statements = [
    "CREATE TABLE IF NOT EXISTS `sync_plans` (`planId` TEXT NOT NULL, `desktopId` TEXT NOT NULL, `manifestJson` TEXT NOT NULL, `state` TEXT NOT NULL, `active` INTEGER NOT NULL, PRIMARY KEY(`planId`))",
    "CREATE TABLE IF NOT EXISTS `sync_assets` (`planId` TEXT NOT NULL, `assetId` TEXT NOT NULL, `kind` TEXT NOT NULL, `sha256` TEXT NOT NULL, `size` INTEGER NOT NULL, `relativePath` TEXT, PRIMARY KEY(`planId`, `assetId`))",
    "CREATE TABLE IF NOT EXISTS `sync_tracks` (`planId` TEXT NOT NULL, `trackId` TEXT NOT NULL, `title` TEXT NOT NULL, `artists` TEXT NOT NULL, `album` TEXT NOT NULL, `albumId` TEXT NOT NULL, `artworkKey` TEXT, `playCount` INTEGER NOT NULL, `createdAt` TEXT NOT NULL, `discNumber` INTEGER NOT NULL, `trackNumber` INTEGER NOT NULL, `syncOrder` INTEGER NOT NULL, `rawJson` TEXT NOT NULL, PRIMARY KEY(`planId`, `trackId`))",
    "CREATE TABLE IF NOT EXISTS `sync_playlists` (`planId` TEXT NOT NULL, `playlistId` TEXT NOT NULL, `name` TEXT NOT NULL, `trackIdsJson` TEXT NOT NULL, `rawJson` TEXT NOT NULL, PRIMARY KEY(`planId`, `playlistId`))",
    "CREATE VIRTUAL TABLE IF NOT EXISTS `library_search_fts` USING FTS4(`planId` TEXT NOT NULL, `entityType` TEXT NOT NULL, `entityId` TEXT NOT NULL, `content` TEXT NOT NULL)",
    "CREATE TABLE IF NOT EXISTS `playlist_mutations` (`mutationId` TEXT NOT NULL, `playlistId` TEXT NOT NULL, `operation` TEXT NOT NULL, `updatedAt` INTEGER NOT NULL, `payloadJson` TEXT NOT NULL, `state` TEXT NOT NULL, PRIMARY KEY(`mutationId`))",
    "CREATE TABLE IF NOT EXISTS `local_playlists` (`playlistId` TEXT NOT NULL, `name` TEXT NOT NULL, `mutationId` TEXT NOT NULL, `syncState` TEXT NOT NULL, `artworkSha256` TEXT, PRIMARY KEY(`playlistId`))",
    "CREATE TABLE IF NOT EXISTS `playlist_artwork_staging` (`sha256` TEXT NOT NULL, `mime` TEXT NOT NULL, `size` INTEGER NOT NULL, `relativePath` TEXT NOT NULL, PRIMARY KEY(`sha256`))",
    "CREATE TABLE IF NOT EXISTS `sync_documents` (`planId` TEXT NOT NULL, `kind` TEXT NOT NULL, `documentKey` TEXT NOT NULL, `rawJson` TEXT NOT NULL, PRIMARY KEY(`planId`, `kind`, `documentKey`))",
    "CREATE TABLE IF NOT EXISTS `provider_lyrics` (`trackId` TEXT NOT NULL, `content` TEXT NOT NULL, `source` TEXT NOT NULL, `format` TEXT, `credit` TEXT, PRIMARY KEY(`trackId`))",
    "CREATE TABLE IF NOT EXISTS `listening_sessions` (`id` TEXT NOT NULL, `sourceDeviceId` TEXT NOT NULL, `trackId` TEXT NOT NULL, `startedAt` INTEGER NOT NULL, `endedAt` INTEGER NOT NULL, `listenedSeconds` INTEGER NOT NULL, `qualifiedPlay` INTEGER NOT NULL, PRIMARY KEY(`id`))",
    "CREATE TABLE IF NOT EXISTS `playback_attempts` (`id` TEXT NOT NULL, `sourceDeviceId` TEXT NOT NULL, `trackId` TEXT NOT NULL, `startedAt` INTEGER NOT NULL, `endedAt` INTEGER NOT NULL, `startPositionMs` INTEGER NOT NULL, `listenedSeconds` INTEGER NOT NULL, `endReason` TEXT, PRIMARY KEY(`id`))",
    "CREATE TABLE IF NOT EXISTS `daily_track_listening_stats` (`sourceDeviceId` TEXT NOT NULL, `localDate` TEXT NOT NULL, `trackId` TEXT NOT NULL, `listenedSeconds` INTEGER NOT NULL, `playCount` INTEGER NOT NULL, PRIMARY KEY(`sourceDeviceId`, `localDate`, `trackId`))",
    "CREATE TABLE IF NOT EXISTS `daily_playback_attempt_stats` (`sourceDeviceId` TEXT NOT NULL, `localDate` TEXT NOT NULL, `attempts` INTEGER NOT NULL, `completed` INTEGER NOT NULL, `skipped` INTEGER NOT NULL, `stopped` INTEGER NOT NULL, `listenedSeconds` INTEGER NOT NULL, PRIMARY KEY(`sourceDeviceId`, `localDate`))",
    "CREATE TABLE room_master_table (id INTEGER PRIMARY KEY, identity_hash TEXT)",
    "INSERT OR REPLACE INTO room_master_table (id, identity_hash) VALUES(42, 'd6b7a979dcd3c8fa83aa4ced1784f2da')",
]
for sql in statements:
    db.execute(sql)
db.execute("INSERT INTO sync_plans VALUES ('t024-plan','t024-desktop','{}','active',1)")
for track_id in ("t024-upgrade-track-1", "t024-upgrade-track-2"):
    db.execute(
        "INSERT INTO sync_assets (planId, assetId, kind, sha256, size, relativePath) VALUES (?,?,?,?,?,?)",
        ("t024-plan", "audio:" + track_id, "audio", digest, size, "library-sync/assets/t024-upgrade.wav"),
    )
for index, (track_id, title, raw_json) in enumerate(
    (("t024-upgrade-track-1", "T024 Upgrade One", raw), ("t024-upgrade-track-2", "T024 Upgrade Two", raw2))
):
    db.execute(
        "INSERT INTO sync_tracks (planId, trackId, title, artists, album, albumId, artworkKey, playCount, createdAt, discNumber, trackNumber, syncOrder, rawJson) "
        "VALUES (?,?,?,?,?,?,?,?,?,?,?,?,?)",
        (
            "t024-plan", track_id, title, "T024 Upgrade Artist", "T024 Upgrade Album", "t024-upgrade-album",
            None, 7 if index == 0 else 0, "2026-01-02T03:04:05.000Z", 1, index + 1, index, json.dumps(raw_json, separators=(",", ":")),
        ),
    )
favorites_doc = {"playlist": {"id": "favorites", "name": "Favorites", "description": "", "artwork_key": None, "is_smart": False}}
playlist_doc = {"playlist": {"id": "t024-upgrade-playlist", "name": "T024 Upgrade Playlist", "description": "Survived upgrade", "artwork_key": None, "is_smart": False}}
db.execute(
    "INSERT INTO sync_playlists VALUES (?,?,?,?,?)",
    ("t024-plan", "favorites", "Favorites", json.dumps(["t024-upgrade-track-1"]), json.dumps(favorites_doc)),
)
db.execute(
    "INSERT INTO sync_playlists VALUES (?,?,?,?,?)",
    (
        "t024-plan", "t024-upgrade-playlist", "T024 Upgrade Playlist",
        json.dumps(["t024-upgrade-track-1", "t024-upgrade-track-2"]), json.dumps(playlist_doc),
    ),
)
db.execute(
    "INSERT INTO playlist_mutations VALUES (?,?,?,?,?,?)",
    (
        "t024-mutation-fav", "favorites", "SET_FAVORITE", 1767225600000,
        json.dumps({"track_id": "t024-upgrade-track-2", "is_favorite": True}, separators=(",", ":")), "pending",
    ),
)
db.execute(
    "INSERT INTO listening_sessions VALUES (?,?,?,?,?,?,?)",
    ("t024-upgrade-session", "t024-upgrade-phone", "t024-upgrade-track-1", 1797249600000, 1797249642000, 42, 1),
)
db.execute(
    "INSERT INTO playback_attempts VALUES (?,?,?,?,?,?,?,?)",
    ("t024-upgrade-attempt", "t024-upgrade-phone", "t024-upgrade-track-1", 1797249600000, 1797249642000, 0, 42, "completed"),
)
db.execute(
    "INSERT INTO daily_track_listening_stats VALUES (?,?,?,?,?)",
    ("t024-upgrade-phone", "2026-12-14", "t024-upgrade-track-1", 42, 1),
)
db.execute(
    "INSERT INTO daily_playback_attempt_stats VALUES (?,?,?,?,?,?,?)",
    ("t024-upgrade-phone", "2026-12-14", 1, 1, 0, 0, 42),
)
db.execute("INSERT INTO library_search_fts VALUES ('t024-plan','track','t024-upgrade-track-1','T024 Upgrade One')")
db.execute("PRAGMA user_version = 13")
db.commit()
db.close()
PY

echo "Uninstalling dev package only and installing e03ae81"
if "$ADB" -s "$SERIAL" shell pm path "$DEV_PACKAGE" >/dev/null 2>&1; then
  "$ADB" -s "$SERIAL" uninstall "$DEV_PACKAGE" >/dev/null
fi
"$ADB" -s "$SERIAL" install -r -g "$WORK/e03ae81-dev.apk" >/dev/null
"$ADB" -s "$SERIAL" shell am start -n "$DEV_PACKAGE/com.amwolfstein.sistrum.MainActivity" >/dev/null
sleep 2
"$ADB" -s "$SERIAL" shell am force-stop "$DEV_PACKAGE"

echo "Seeding legacy data into $DEV_PACKAGE"
"$ADB" -s "$SERIAL" shell "run-as $DEV_PACKAGE mkdir -p databases files/library-sync/assets"
"$ADB" -s "$SERIAL" push "$SEED/library-sync.db" "$REMOTE_DB" >/dev/null
"$ADB" -s "$SERIAL" push "$SEED/t024-upgrade.wav" "$REMOTE_WAV" >/dev/null
PUSHED_REMOTE=1
"$ADB" -s "$SERIAL" shell "run-as $DEV_PACKAGE sh -c 'rm -f databases/library-sync.db databases/library-sync.db-wal databases/library-sync.db-shm databases/library-sync.db-journal && cp $REMOTE_DB databases/library-sync.db && cp $REMOTE_WAV files/library-sync/assets/t024-upgrade.wav'"
"$ADB" -s "$SERIAL" shell rm -f "$REMOTE_DB" "$REMOTE_WAV"
PUSHED_REMOTE=0

echo "Installing current dev APK over e03ae81 (data preserved)"
"$ADB" -s "$SERIAL" install -r -g "$CURRENT_APK" >/dev/null
"$ADB" -s "$SERIAL" shell am force-stop "$DEV_PACKAGE"
"$ADB" -s "$SERIAL" shell am start -n "$DEV_PACKAGE/com.amwolfstein.sistrum.MainActivity" >/dev/null
UPGRADED="$WORK/upgraded"
mkdir -p "$UPGRADED"
for _ in $(seq 1 30); do
  if "$ADB" -s "$SERIAL" shell "run-as $DEV_PACKAGE test -f files/amwolfstein.sistrum-dev/sistrum.sqlite"; then
    break
  fi
  sleep 1
done
sleep 1
"$ADB" -s "$SERIAL" shell am force-stop "$DEV_PACKAGE"
for suffix in "" "-wal" "-shm"; do
  name="sistrum.sqlite$suffix"
  if "$ADB" -s "$SERIAL" shell "run-as $DEV_PACKAGE test -f files/amwolfstein.sistrum-dev/$name"; then
    "$ADB" -s "$SERIAL" exec-out run-as "$DEV_PACKAGE" cat "files/amwolfstein.sistrum-dev/$name" > "$UPGRADED/$name"
  fi
done

SEED_SHA="$(sha256sum "$SEED/t024-upgrade.wav" | awk '{print $1}')"
test -n "$SEED_SHA"

python3 - "$UPGRADED/sistrum.sqlite" "$UPGRADED/track-paths.tsv" <<'PY'
import pathlib, sqlite3, sys
db = sqlite3.connect(sys.argv[1])
version = db.execute("PRAGMA user_version").fetchone()[0]
assert version == 16, f"expected upgraded schema 16, got {version}"
tracks = db.execute("SELECT id, title FROM tracks WHERE id LIKE 't024-upgrade-track-%' ORDER BY id").fetchall()
assert tracks == [("t024-upgrade-track-1", "T024 Upgrade One"), ("t024-upgrade-track-2", "T024 Upgrade Two")], tracks
track_paths = db.execute(
    "SELECT id, path FROM tracks WHERE id LIKE 't024-upgrade-track-%' ORDER BY id"
).fetchall()
assert [row[0] for row in track_paths] == ["t024-upgrade-track-1", "t024-upgrade-track-2"], track_paths
assert all(isinstance(row[1], str) and row[1].startswith("/") for row in track_paths), track_paths
assert len({row[1] for row in track_paths}) == 2, track_paths
favorites = db.execute("SELECT id FROM tracks WHERE is_favorite = 1 AND id LIKE 't024-upgrade-track-%' ORDER BY id").fetchall()
assert favorites == [("t024-upgrade-track-1",), ("t024-upgrade-track-2",)], favorites
playlist = db.execute("SELECT name FROM playlists WHERE id = 't024-upgrade-playlist'").fetchone()
assert playlist == ("T024 Upgrade Playlist",), playlist
tracks_in_playlist = db.execute(
    "SELECT track_id FROM playlist_tracks WHERE playlist_id = 't024-upgrade-playlist' ORDER BY position"
).fetchall()
assert tracks_in_playlist == [("t024-upgrade-track-1",), ("t024-upgrade-track-2",)], tracks_in_playlist
assert db.execute("SELECT count(*) FROM listening_sessions WHERE id = 't024-upgrade-session'").fetchone()[0] == 1
assert db.execute("SELECT count(*) FROM playback_attempts WHERE id = 't024-upgrade-attempt'").fetchone()[0] == 1
assert db.execute("SELECT count(*) FROM daily_track_listening_stats WHERE trackId = 't024-upgrade-track-1' AND listenedSeconds = 42").fetchone()[0] == 1
assert db.execute("SELECT count(*) FROM sqlite_master WHERE type = 'table' AND name LIKE 'sync_%'").fetchone()[0] == 0
pathlib.Path(sys.argv[2]).write_text(
    "".join(f"{track_id}\t{path}\n" for track_id, path in track_paths),
    encoding="utf-8",
)
PY

VERIFIED_TRACKS=0
while IFS=$'\t' read -r track_id path; do
  [ -n "$track_id" ] || continue
  present="$("$ADB" -s "$SERIAL" shell "run-as $DEV_PACKAGE test -f '$path' && echo present" </dev/null 2>/dev/null || true)"
  if [ "$present" != "present" ]; then
    echo "ERROR: upgraded audio file for $track_id is missing on device: $path" >&2
    exit 1
  fi
  hash_output="$("$ADB" -s "$SERIAL" shell "run-as $DEV_PACKAGE sha256sum '$path'" </dev/null 2>/dev/null || true)"
  remote_hash="${hash_output%% *}"
  if [ "$remote_hash" != "$SEED_SHA" ]; then
    echo "ERROR: upgraded audio file for $track_id SHA-256 mismatch on device: ${remote_hash:-<unreadable>} (expected $SEED_SHA): $path" >&2
    exit 1
  fi
  VERIFIED_TRACKS=$((VERIFIED_TRACKS + 1))
done < "$UPGRADED/track-paths.tsv"
if [ "$VERIFIED_TRACKS" -ne 2 ]; then
  echo "ERROR: expected to verify 2 seeded track audio files on device, verified $VERIFIED_TRACKS" >&2
  exit 1
fi
echo "UPGRADE VERIFIED: schema 16; 2 tracks, 2 favorites, playlist membership, listening history and both audio files verified by SHA-256 on device ($SEED_SHA) survived e03ae81 -> current dev app"
echo "Upgrade check recorded; current $DEV_PACKAGE remains installed with the upgraded data."
