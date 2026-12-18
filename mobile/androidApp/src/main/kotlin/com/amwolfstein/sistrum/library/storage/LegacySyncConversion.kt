package com.amwolfstein.sistrum.library.storage

import android.database.Cursor
import androidx.sqlite.db.SupportSQLiteDatabase
import com.amwolfstein.sistrum.domain.Album
import com.amwolfstein.sistrum.domain.Artist
import com.amwolfstein.sistrum.domain.Composer
import com.amwolfstein.sistrum.domain.Genre
import com.amwolfstein.sistrum.domain.LibraryPolicy
import com.amwolfstein.sistrum.domain.LibrarySettings
import com.amwolfstein.sistrum.domain.MetadataRead
import com.amwolfstein.sistrum.domain.Track
import com.amwolfstein.sistrum.library.Md5LibraryIdentity
import com.amwolfstein.sistrum.library.listening.ListeningTrackSnapshots
import com.amwolfstein.sistrum.library.playlists.PlaylistOrdering
import com.amwolfstein.sistrum.lyrics.Lyric
import com.amwolfstein.sistrum.lyrics.desktopLyric
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import java.io.File
import java.io.IOException
import java.nio.file.AtomicMoveNotSupportedException
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.security.MessageDigest
import java.time.Instant
import java.util.Locale

/**
 * Converts the legacy desktop sync mirror into the authoritative local
 * library tables, preserving tracks, playlists, favorites, lyrics and history,
 * then drops the sync-only tables. Runs inside Room's 14 -> 15 transaction.
 */
internal object LegacySyncConversion {
    private data class PlaylistData(
        val id: String,
        var name: String,
        var description: String = "",
        var artworkKey: String? = null,
        var rules: String? = null,
        var isSmart: Boolean = false,
        val trackIds: MutableList<String> = mutableListOf(),
        var createdAt: String? = null,
        var updatedAt: String? = null,
    )

    private val json = Json

    fun migrate(
        db: SupportSQLiteDatabase,
        filesDir: File?,
        artworkDir: File?,
    ) {
        val now = Instant.now().toString()
        val settings = readSettings(db)
        val planId = activePlan(db)
        val assets =
            if (planId != null && tableExists(db, "sync_assets")) {
                val map = linkedMapOf<String, AssetInfo>()
                db.query("SELECT assetId, relativePath, sha256, size FROM sync_assets WHERE planId = ?", arrayOf<Any?>(planId)).use {
                    cursor ->
                    while (cursor.moveToNext()) {
                        map[cursor.string(0)] = AssetInfo(cursor.string(1), cursor.string(2).orEmpty(), cursor.long(3))
                    }
                }
                map
            } else {
                emptyMap()
            }

        val stagedPlaylistArtwork =
            if (tableExists(db, "playlist_artwork_staging")) {
                val map = linkedMapOf<String, StagedArtwork>()
                db.query("SELECT sha256, mime, relativePath FROM playlist_artwork_staging").use { cursor ->
                    while (cursor.moveToNext()) {
                        map[cursor.string(0)] = StagedArtwork(cursor.string(1), cursor.string(2))
                    }
                }
                map
            } else {
                emptyMap()
            }

        val lyricDocuments =
            if (planId != null && tableExists(db, "sync_documents")) {
                val map = linkedMapOf<String, String>()
                db
                    .query(
                        "SELECT documentKey, rawJson FROM sync_documents WHERE planId = ? AND kind = 'lyric'",
                        arrayOf<Any?>(planId),
                    ).use { cursor ->
                        while (cursor.moveToNext()) map[cursor.string(0)] = cursor.string(1).orEmpty()
                    }
                map
            } else {
                emptyMap()
            }

        val playlists = linkedMapOf<String, PlaylistData>()
        val favoriteTracks = linkedSetOf<String>()
        val favoriteOverrides = linkedMapOf<String, Boolean>()
        if (planId != null && tableExists(db, "sync_playlists")) {
            db
                .query(
                    "SELECT playlistId, name, trackIdsJson, rawJson FROM sync_playlists WHERE planId = ?",
                    arrayOf<Any?>(planId),
                ).use { cursor ->
                    while (cursor.moveToNext()) {
                        val id = cursor.string(0)
                        val name = cursor.string(1).orEmpty()
                        val trackIds = parseStringArray(cursor.string(2).orEmpty())
                        if (id == "favorites") {
                            favoriteTracks += trackIds
                            continue
                        }
                        val root = runCatching { json.parseToJsonElement(cursor.string(3).orEmpty()) as? JsonObject }.getOrNull()
                        val playlist = root?.get("playlist") as? JsonObject
                        val isSmart = playlist?.boolean("is_smart") == true || root?.boolean("is_smart") == true
                        val rules =
                            playlist?.let { p ->
                                when (val value = p["rules"] ?: p["smart_rules"] ?: p["smart_config"]) {
                                    is JsonObject, is JsonArray -> value.toString()
                                    is JsonPrimitive -> value.contentOrNull?.takeIf { it.isNotBlank() && it != "null" }
                                    else -> null
                                }
                            } ?: root?.let { r ->
                                when (val value = r["rules"] ?: r["smart_rules"]) {
                                    is JsonObject, is JsonArray -> value.toString()
                                    is JsonPrimitive -> value.contentOrNull?.takeIf { it.isNotBlank() && it != "null" }
                                    else -> null
                                }
                            }
                        playlists[id] =
                            PlaylistData(
                                id = id,
                                name = playlist?.string("name")?.takeIf { it.isNotBlank() } ?: name,
                                description = playlist?.string("description").orEmpty(),
                                artworkKey = playlist?.string("artwork_key")?.takeIf { it.isNotBlank() },
                                rules = rules,
                                isSmart = isSmart,
                                createdAt = playlist?.string("created_at"),
                                updatedAt = playlist?.string("updated_at"),
                            ).also { it.trackIds += trackIds }
                    }
                }
        }

        if (tableExists(db, "local_playlists")) {
            db.query("SELECT playlistId, name, artworkSha256 FROM local_playlists").use { cursor ->
                while (cursor.moveToNext()) {
                    val id = cursor.string(0)
                    if (id == "favorites") continue
                    if (id !in playlists) {
                        playlists[id] =
                            PlaylistData(
                                id = id,
                                name = cursor.string(1).orEmpty().ifBlank { "Playlist" },
                                artworkKey = cursor.string(2)?.takeIf { it.isNotBlank() },
                            )
                    }
                }
            }
        }

        if (tableExists(db, "playlist_mutations")) {
            db
                .query(
                    "SELECT playlistId, operation, payloadJson FROM playlist_mutations " +
                        "WHERE state IN ('pending', 'awaiting_sync') ORDER BY updatedAt, mutationId",
                ).use { cursor ->
                    while (cursor.moveToNext()) {
                        val playlistId = cursor.string(0)
                        val operation = cursor.string(1).orEmpty()
                        val payload = runCatching { json.parseToJsonElement(cursor.string(2).orEmpty()) as? JsonObject }.getOrNull()
                        val trackId = payload?.string("track_id")?.takeIf { it.isNotBlank() }
                        when (operation) {
                            "SET_FAVORITE" -> {
                                if (trackId != null) {
                                    payload.boolean("is_favorite")?.let { favoriteOverrides[trackId] = it }
                                }
                            }

                            "CREATE" -> {
                                if (playlistId != "favorites") {
                                    val target =
                                        playlists.getOrPut(playlistId) {
                                            PlaylistData(
                                                playlistId,
                                                payload
                                                    ?.string("name")
                                                    ?.trim()
                                                    .orEmpty()
                                                    .ifBlank { "Playlist" },
                                            )
                                        }
                                    payload
                                        ?.string("name")
                                        ?.trim()
                                        ?.takeIf { it.isNotEmpty() }
                                        ?.let { target.name = it }
                                    payload?.string("description")?.let { target.description = it }
                                }
                            }

                            "UPDATE" -> {
                                playlists[playlistId]?.let { target ->
                                    payload
                                        ?.string("name")
                                        ?.trim()
                                        ?.takeIf { it.isNotEmpty() }
                                        ?.let { target.name = it }
                                    payload?.string("description")?.let { target.description = it }
                                }
                            }

                            "DELETE" -> {
                                if (playlistId != "favorites") playlists.remove(playlistId)
                            }

                            "ADD_TRACK" -> {
                                if (trackId != null && playlistId != "favorites") {
                                    val target = playlists[playlistId]
                                    if (target != null && trackId !in target.trackIds) target.trackIds += trackId
                                }
                            }

                            "REMOVE_TRACK" -> {
                                if (trackId != null) playlists[playlistId]?.trackIds?.remove(trackId)
                            }

                            "MOVE_TRACK" -> {
                                if (trackId != null) {
                                    playlists[playlistId]?.let { target ->
                                        target.trackIds.remove(trackId)
                                        val next = payload.string("next_track_id")?.takeIf { it.isNotBlank() }
                                        val previous = payload.string("previous_track_id")?.takeIf { it.isNotBlank() }
                                        val index =
                                            next?.let(target.trackIds::indexOf)?.takeIf { it >= 0 }
                                                ?: previous?.let(target.trackIds::indexOf)?.takeIf { it >= 0 }?.plus(1)
                                                ?: target.trackIds.size
                                        target.trackIds.add(index.coerceIn(0, target.trackIds.size), trackId)
                                    }
                                }
                            }

                            "SET_ARTWORK" -> {
                                playlists[playlistId]?.let { it.artworkKey = payload?.string("artwork_sha256") }
                            }

                            "REMOVE_ARTWORK" -> {
                                playlists[playlistId]?.let { it.artworkKey = null }
                            }
                        }
                    }
                }
        }

        val importedTracks = linkedSetOf<String>()
        val existingTrackIds = mutableSetOf<String>()
        val existingPaths = mutableSetOf<String>()
        db.query("SELECT id, path FROM tracks").use { cursor ->
            while (cursor.moveToNext()) {
                existingTrackIds += cursor.string(0)
                existingPaths += cursor.string(1)
            }
        }
        val albumIdsByKey = mutableMapOf<String, String>()
        val albumIdsById = mutableMapOf<String, String>()
        db.query("SELECT id, normalization_key FROM albums").use { cursor ->
            while (cursor.moveToNext()) {
                albumIdsById[cursor.string(0)] = cursor.string(0)
                albumIdsByKey[cursor.string(1)] = cursor.string(0)
            }
        }
        val artistIdsByKey = mutableMapOf<String, String>()
        db.query("SELECT id, normalization_key FROM artists").use { cursor ->
            while (cursor.moveToNext()) artistIdsByKey[cursor.string(1)] = cursor.string(0)
        }
        val genreIdsByKey = mutableMapOf<String, String>()
        db.query("SELECT id, normalization_key FROM genres").use { cursor ->
            while (cursor.moveToNext()) genreIdsByKey[cursor.string(1)] = cursor.string(0)
        }
        val composerIdsByKey = mutableMapOf<String, String>()
        db.query("SELECT id, normalization_key FROM composers").use { cursor ->
            while (cursor.moveToNext()) composerIdsByKey[cursor.string(1)] = cursor.string(0)
        }

        if (planId != null && tableExists(db, "sync_tracks")) {
            db
                .query(
                    "SELECT trackId, title, artists, album, albumId, artworkKey, playCount, createdAt, discNumber, trackNumber, rawJson " +
                        "FROM sync_tracks WHERE planId = ? ORDER BY syncOrder, rowid",
                    arrayOf<Any?>(planId),
                ).use { cursor ->
                    while (cursor.moveToNext()) {
                        val trackId = cursor.string(0)
                        val raw = runCatching { json.parseToJsonElement(cursor.string(10).orEmpty()) as? JsonObject }.getOrNull()
                        val audioAsset = assets["audio:$trackId"]
                        val relativePath = audioAsset?.relativePath?.takeIf { it.isNotBlank() }
                        val audioPath =
                            if (relativePath != null) {
                                val file = File(relativePath)
                                if (file.isAbsolute) file.path else File(filesDir ?: File("/library-sync"), relativePath).path
                            } else {
                                "/library-sync/audio/$trackId"
                            }
                        if (trackId in existingTrackIds) continue
                        // The legacy sync store is content-addressed, so two track
                        // identities can point at the same downloaded file. The local
                        // tracks table requires unique paths, so keep the first path
                        // and give the other identity a hard-linked alias of the same
                        // audio bytes instead of dropping the track from playlists and
                        // favorites.
                        val storedAudioPath =
                            if (audioPath in existingPaths) {
                                uniqueAudioAliasPath(audioPath, trackId, existingPaths)
                            } else {
                                audioPath
                            }

                        val title = raw?.string("title")?.takeIf { it.isNotBlank() } ?: cursor.string(1)
                        val artistsText = raw?.arrayNames("artists", "; ")?.takeIf { it.isNotBlank() } ?: cursor.string(2)
                        val albumObject = raw?.get("album") as? JsonObject
                        val albumTitle = albumObject?.string("title")?.takeIf { it.isNotBlank() } ?: cursor.string(3)
                        val rawArtistNames = raw?.string("raw_artist_names")?.takeIf { it.isNotBlank() } ?: artistsText
                        val rawAlbumArtistNames =
                            raw?.string("raw_album_artist_names")?.takeIf { it.isNotBlank() }
                                ?: raw?.arrayNames("album_artists", "; ").orEmpty()
                        val rawGenreNames =
                            raw?.string("raw_genre_names")?.takeIf { it.isNotBlank() }
                                ?: raw?.arrayNames("genres", "; ").orEmpty()
                        val rawComposerNames =
                            raw?.string("raw_composer_names")?.takeIf { it.isNotBlank() }
                                ?: raw?.arrayNames("composers", "; ").orEmpty()
                        val favorite =
                            when {
                                trackId in favoriteOverrides -> favoriteOverrides[trackId] == true
                                trackId in favoriteTracks -> true
                                else -> raw?.boolean("is_favorite") == true
                            }
                        val createdAt =
                            cursor.string(7).takeIf { it.isNotBlank() }
                                ?: raw?.string("created_at")?.takeIf { it.isNotBlank() }
                                ?: now
                        val trackArtworkKey =
                            raw?.string("artwork_key")?.takeIf { it.isNotBlank() }
                                ?: cursor.string(5)?.takeIf { it.isNotBlank() }
                        val albumArtworkKey =
                            albumObject?.string("artwork_key")?.takeIf { it.isNotBlank() }
                                ?: trackArtworkKey
                        val migratedArtwork = migrateArtwork(trackArtworkKey, assets, filesDir, artworkDir)
                        val migratedAlbumArtwork = migrateArtwork(albumArtworkKey, assets, filesDir, artworkDir)
                        val format =
                            raw?.string("format")?.takeIf { it.isNotBlank() }
                                ?: audioPath.substringAfterLast('.', "").uppercase(Locale.ROOT)
                        val fileSize =
                            raw?.long("file_size")
                                ?: audioAsset?.size
                                ?: runCatching { File(audioPath).takeIf { it.isFile }?.length() }.getOrNull()
                                ?: 0L
                        val mtime =
                            raw?.long("mtime")
                                ?: runCatching { File(audioPath).takeIf { it.isFile }?.lastModified()?.div(1_000) }.getOrNull()
                                ?: 0L
                        val track =
                            Track(
                                id = trackId,
                                path = storedAudioPath,
                                title = title,
                                sortTitle = raw?.string("sort_title")?.takeIf { it.isNotBlank() } ?: LibraryPolicy.sort(title),
                                albumTitle = albumTitle,
                                albumSortTitle =
                                    albumObject?.string("sort_title")?.takeIf { it.isNotBlank() }
                                        ?: LibraryPolicy.sort(albumTitle),
                                releaseDate = raw?.string("release_date") ?: albumObject?.string("release_date").orEmpty(),
                                originalDate = raw?.string("original_date") ?: albumObject?.string("original_date").orEmpty(),
                                albumReleaseDate = albumObject?.string("release_date").orEmpty(),
                                albumOriginalDate = albumObject?.string("original_date").orEmpty(),
                                trackNumber = raw?.int("track_number") ?: cursor.int(9),
                                totalTracks = raw?.int("total_tracks") ?: 0,
                                discNumber = raw?.int("disc_number") ?: cursor.int(8),
                                totalDiscs = raw?.int("total_discs") ?: 0,
                                duration = raw?.int("duration") ?: 0,
                                bitrate = raw?.int("bitrate") ?: 0,
                                sampleRate = raw?.int("sample_rate") ?: 0,
                                bitDepth = raw?.int("bit_depth") ?: 0,
                                format = format,
                                codec = raw?.string("codec") ?: format,
                                artworkKey = migratedArtwork.orEmpty(),
                                rawArtistNames = rawArtistNames,
                                rawAlbumArtistNames = rawAlbumArtistNames,
                                rawGenreNames = rawGenreNames,
                                rawComposerNames = rawComposerNames,
                                copyright = raw?.string("copyright") ?: albumObject?.string("copyright").orEmpty(),
                                bpm = raw?.int("bpm") ?: 0,
                                label = raw?.string("label") ?: "",
                                isrc = raw?.string("isrc") ?: "",
                                otherMetadata = "{}",
                                fileSize = fileSize,
                                mtime = mtime,
                                playCount = maxOf(cursor.int(6), raw?.int("play_count") ?: 0),
                                isFavorite = favorite,
                            )
                        val album =
                            Album(
                                title = albumTitle,
                                sortTitle = albumObject?.string("sort_title")?.takeIf { it.isNotBlank() } ?: LibraryPolicy.sort(albumTitle),
                                releaseDate = albumObject?.string("release_date").orEmpty(),
                                originalDate = albumObject?.string("original_date").orEmpty(),
                                copyright = albumObject?.string("copyright").orEmpty(),
                                artworkKey = migratedAlbumArtwork.orEmpty(),
                            )
                        val imported =
                            runCatching {
                                LibraryPolicy.build(MetadataRead(track = track, album = album), settings, Md5LibraryIdentity::id)
                            }.getOrNull() ?: continue

                        if (storedAudioPath != audioPath && !ensureAudioAlias(audioPath, storedAudioPath)) {
                            throw IOException("Unable to create audio alias for track $trackId at $storedAudioPath")
                        }
                        var albumId: String? = null
                        if (imported.album.title.isNotEmpty()) {
                            val key = imported.album.normalizationKey
                            val existing = albumIdsByKey[key] ?: albumIdsById[imported.album.id]
                            if (existing != null) {
                                albumId = existing
                            } else {
                                db.execSQL(
                                    "INSERT OR IGNORE INTO albums (id, title, sort_title, normalization_key, release_date, original_date, copyright, artwork_key, created_at, updated_at) " +
                                        "VALUES (?,?,?,?,?,?,?,?,?,?)",
                                    arrayOf<Any?>(
                                        imported.album.id,
                                        imported.album.title,
                                        imported.album.sortTitle,
                                        key,
                                        imported.album.releaseDate,
                                        imported.album.originalDate.ifBlank { imported.album.releaseDate },
                                        imported.album.copyright,
                                        imported.album.artworkKey,
                                        createdAt,
                                        createdAt,
                                    ),
                                )
                                albumId = imported.album.id
                                albumIdsByKey[key] = imported.album.id
                                albumIdsById[imported.album.id] = imported.album.id
                            }
                        }
                        val artists =
                            imported.artists.mapNotNull { artist ->
                                ensureArtist(db, artist, artistIdsByKey, createdAt)
                            }
                        val albumArtists =
                            imported.albumArtists.mapNotNull { artist ->
                                ensureArtist(db, artist, artistIdsByKey, createdAt)
                            }
                        val genres =
                            imported.genres.mapNotNull { genre ->
                                ensureGenre(db, genre, genreIdsByKey)
                            }
                        val composers =
                            imported.composers.mapNotNull { composer ->
                                ensureComposer(db, composer, composerIdsByKey)
                            }
                        val storedTrack = imported.track.copy(id = trackId, albumID = albumId)
                        db.execSQL(
                            "INSERT OR IGNORE INTO tracks (" +
                                "id, path, title, sort_title, album_id, release_date, original_date, track_number, total_tracks, " +
                                "disc_number, total_discs, duration, bitrate, sample_rate, bit_depth, format, codec, artwork_key, " +
                                "raw_artist_names, raw_album_artist_names, raw_genre_names, raw_composer_names, copyright, label, isrc, bpm, " +
                                "play_count, is_favorite, other_metadata, file_size, mtime, created_at, updated_at) " +
                                "VALUES (?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?)",
                            arrayOf<Any?>(
                                storedTrack.id,
                                storedTrack.path,
                                storedTrack.title,
                                storedTrack.sortTitle,
                                albumId,
                                storedTrack.releaseDate,
                                storedTrack.originalDate,
                                storedTrack.trackNumber,
                                storedTrack.totalTracks,
                                storedTrack.discNumber,
                                storedTrack.totalDiscs,
                                storedTrack.duration,
                                storedTrack.bitrate,
                                storedTrack.sampleRate,
                                storedTrack.bitDepth,
                                storedTrack.format,
                                storedTrack.codec,
                                storedTrack.artworkKey,
                                storedTrack.rawArtistNames,
                                storedTrack.rawAlbumArtistNames,
                                storedTrack.rawGenreNames,
                                storedTrack.rawComposerNames,
                                storedTrack.copyright,
                                storedTrack.label,
                                storedTrack.isrc,
                                storedTrack.bpm,
                                storedTrack.playCount,
                                if (storedTrack.isFavorite) 1 else 0,
                                storedTrack.otherMetadata,
                                storedTrack.fileSize,
                                storedTrack.mtime,
                                createdAt,
                                createdAt,
                            ),
                        )
                        artists.forEachIndexed { position, artist ->
                            db.execSQL(
                                "INSERT OR IGNORE INTO track_artists (track_id, artist_id, position) VALUES (?,?,?)",
                                arrayOf<Any?>(trackId, artist.id, position),
                            )
                        }
                        albumArtists.forEachIndexed { position, artist ->
                            db.execSQL(
                                "INSERT OR IGNORE INTO track_album_artists (track_id, artist_id, position) VALUES (?,?,?)",
                                arrayOf<Any?>(trackId, artist.id, position),
                            )
                        }
                        genres.forEachIndexed { position, genre ->
                            db.execSQL(
                                "INSERT OR IGNORE INTO track_genres (track_id, genre_id, position) VALUES (?,?,?)",
                                arrayOf<Any?>(trackId, genre.id, position),
                            )
                        }
                        composers.forEachIndexed { position, composer ->
                            db.execSQL(
                                "INSERT OR IGNORE INTO track_composers (track_id, composer_id, position) VALUES (?,?,?)",
                                arrayOf<Any?>(trackId, composer.id, position),
                            )
                        }
                        if (albumId != null) {
                            val credits = if (albumArtists.isEmpty()) artists else albumArtists
                            credits.forEachIndexed { position, artist ->
                                db.execSQL(
                                    "INSERT OR IGNORE INTO album_artists (album_id, artist_id, position) VALUES (?,?,?)",
                                    arrayOf<Any?>(albumId, artist.id, position),
                                )
                            }
                        }
                        importedTracks += trackId
                        existingTrackIds += trackId
                        existingPaths += storedAudioPath
                    }
                }
        }

        // Provider lyrics cached by the old mobile fetch path.
        if (tableExists(db, "provider_lyrics") && tableExists(db, "lyrics")) {
            db.query("SELECT trackId, content, source, format, credit FROM provider_lyrics").use { cursor ->
                while (cursor.moveToNext()) {
                    val trackId = cursor.string(0)
                    val content = cursor.string(1)
                    if (content.isEmpty()) continue
                    val trackExists = db.query("SELECT 1 FROM tracks WHERE id = ? LIMIT 1", arrayOf<Any?>(trackId)).use { it.moveToFirst() }
                    if (!trackExists) continue
                    val existing =
                        db.query("SELECT content FROM lyrics WHERE track_id = ? LIMIT 1", arrayOf<Any?>(trackId)).use { c ->
                            if (c.moveToFirst()) c.string(0) else null
                        }
                    if (existing == null) {
                        val meta = creditJson(cursor.string(4))
                        db.execSQL(
                            "INSERT OR REPLACE INTO lyrics (track_id, meta_content, content, source, format, meta, credit, manual, created_at, updated_at) " +
                                "VALUES (?, '', ?, ?, ?, ?, ?, 0, ?, ?)",
                            arrayOf<Any?>(trackId, content, cursor.string(2), cursor.string(3), meta, cursor.string(4), now, now),
                        )
                    } else if (existing.isEmpty()) {
                        val meta = creditJson(cursor.string(4))
                        db.execSQL(
                            "UPDATE lyrics SET content = ?, source = ?, format = ?, meta = ?, credit = ?, updated_at = ? WHERE track_id = ?",
                            arrayOf<Any?>(content, cursor.string(2), cursor.string(3), meta, cursor.string(4), now, trackId),
                        )
                    }
                }
            }
        }

        // Desktop lyric documents fill gaps after cached mobile provider lyrics.
        for ((trackId, rawLyric) in lyricDocuments) {
            val exists = db.query("SELECT 1 FROM tracks WHERE id = ? LIMIT 1", arrayOf<Any?>(trackId)).use { it.moveToFirst() }
            if (!exists) continue
            desktopLyric(rawLyric)?.let { lyric -> insertLyric(db, trackId, lyric, now) }
        }

        // Local playlists (server snapshot plus pending local mutations).
        val existingPlaylistIds = mutableSetOf<String>()
        db.query("SELECT id FROM playlists").use { cursor ->
            while (cursor.moveToNext()) existingPlaylistIds += cursor.string(0)
        }
        val existingTracks = mutableSetOf<String>()
        db.query("SELECT id FROM tracks").use { cursor ->
            while (cursor.moveToNext()) existingTracks += cursor.string(0)
        }
        for (playlist in playlists.values) {
            if (playlist.id == "favorites") continue
            val rules = if (playlist.isSmart) playlist.rules else null
            val smart = playlist.isSmart && rules != null
            val createdAt = playlist.createdAt?.takeIf { it.isNotBlank() } ?: now
            val updatedAt = playlist.updatedAt?.takeIf { it.isNotBlank() } ?: createdAt
            if (playlist.id !in existingPlaylistIds) {
                val artworkKey =
                    migratePlaylistArtwork(
                        db,
                        playlist.artworkKey,
                        stagedPlaylistArtwork,
                        assets,
                        filesDir,
                        artworkDir,
                    )
                db.execSQL(
                    "INSERT OR IGNORE INTO playlists (id, name, description, artwork_key, pinned_at, is_smart, rules, created_at, updated_at) " +
                        "VALUES (?,?,?,?,NULL,?,?,?,?)",
                    arrayOf<Any?>(
                        playlist.id,
                        playlist.name,
                        playlist.description,
                        artworkKey,
                        if (smart) 1 else 0,
                        rules,
                        createdAt,
                        updatedAt,
                    ),
                )
                existingPlaylistIds += playlist.id
            }
            val trackIds = playlist.trackIds.distinct().filter { it in existingTracks }
            val ranks = PlaylistOrdering.appended(null, trackIds.size)
            trackIds.forEachIndexed { index, trackId ->
                db.execSQL(
                    "INSERT OR IGNORE INTO playlist_tracks (playlist_id, track_id, position) VALUES (?,?,?)",
                    arrayOf<Any?>(playlist.id, trackId, ranks[index]),
                )
            }
        }

        if ((importedTracks.isNotEmpty() || playlists.isNotEmpty()) && tableExists(db, "search_index_state")) {
            db.execSQL("UPDATE search_index_state SET initial_complete = 0 WHERE id = 1")
        }
        if (importedTracks.isNotEmpty()) {
            ListeningTrackSnapshots.refreshForHistory(db)
        }

        for (table in listOf(
            "library_search_fts",
            "sync_documents",
            "sync_playlists",
            "sync_tracks",
            "sync_assets",
            "sync_plans",
            "playlist_mutations",
            "local_playlists",
            "playlist_artwork_staging",
            "provider_lyrics",
        )) {
            db.execSQL("DROP TABLE IF EXISTS $table")
        }
    }

    private fun readSettings(db: SupportSQLiteDatabase): LibrarySettings {
        if (!tableExists(db, "app_settings")) return LibrarySettings()
        return db
            .query(
                "SELECT artist_delimiters, album_artist_delimiters, genre_delimiters, composer_delimiters FROM app_settings WHERE id = 1",
            ).use { cursor ->
                if (!cursor.moveToFirst()) return@use LibrarySettings()

                fun decode(
                    value: String?,
                    fallback: List<String>,
                ): List<String> =
                    runCatching {
                        val element = json.parseToJsonElement(value.orEmpty())
                        (element as? JsonArray).orEmpty().mapNotNull { (it as? JsonPrimitive)?.contentOrNull }
                    }.getOrNull()?.takeIf { it.isNotEmpty() } ?: fallback
                val defaults = LibrarySettings.defaultDelimiters
                runCatching {
                    LibrarySettings(
                        artists = decode(cursor.string(0), defaults),
                        albumArtists = decode(cursor.string(1), defaults),
                        genres = decode(cursor.string(2), defaults),
                        composers = decode(cursor.string(3), defaults),
                    ).also { it.validate() }
                }.getOrElse { LibrarySettings() }
            }
    }

    /**
     * Copies legacy playlist artwork that could not be cached during the
     * upgrade. Entries that still fail stay recorded for the next open.
     */
    fun retryPendingArtwork(
        db: SupportSQLiteDatabase,
        artworkDir: File,
    ) {
        if (!tableExists(db, PendingArtworkTable)) return
        val pending = mutableListOf<Pair<String, String>>()
        db.query("SELECT artwork_key, source_path FROM $PendingArtworkTable").use { cursor ->
            while (cursor.moveToNext()) pending += cursor.string(0) to cursor.string(1)
        }
        for ((key, path) in pending) {
            val source = File(path)
            val done =
                !source.isFile ||
                    runCatching {
                        writeCachedArtwork(source.readBytes(), artworkDir) == key
                    }.getOrDefault(false)
            if (done) db.execSQL("DELETE FROM $PendingArtworkTable WHERE artwork_key = ?", arrayOf<Any?>(key))
        }
        if (db.query("SELECT count(*) FROM $PendingArtworkTable").use { it.moveToFirst() && it.getInt(0) == 0 }) {
            db.execSQL("DROP TABLE IF EXISTS $PendingArtworkTable")
        }
    }

    private fun parseStringArray(raw: String): List<String> =
        runCatching {
            (json.parseToJsonElement(raw) as? JsonArray).orEmpty().mapNotNull { (it as? JsonPrimitive)?.contentOrNull }
        }.getOrDefault(emptyList())
}
