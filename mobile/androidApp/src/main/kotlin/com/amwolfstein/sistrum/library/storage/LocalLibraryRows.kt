package com.amwolfstein.sistrum.library.storage

import androidx.room.Dao
import androidx.room.Query
import androidx.room.SkipQueryVerification

internal data class LocalSettingsRow(
    val interval: String,
    val artists: String,
    val albumArtists: String,
    val genres: String,
    val composers: String,
)

internal data class LocalLyricsRow(
    val metaContent: String,
    val content: String,
    val source: String,
    val format: String,
    val meta: String,
    val credit: String,
    val manual: Boolean,
)

internal data class LocalLyricsSettingsRow(
    val preferLocal: Boolean,
    val subfolderEnabled: Boolean,
    val subfolderName: String,
    val folderEnabled: Boolean,
    val folderPath: String,
    val folderUri: String,
)

internal data class LocalSyncStateRow(
    val signature: String,
    val metadataVersion: Int,
    val updatedAt: String,
)

internal data class LocalFileStampRow(
    val fileSize: Long,
    val mtime: Long,
)

internal data class LocalFolderRow(
    val id: String,
    val path: String,
    val bookmark: ByteArray,
    val createdAt: String,
)

internal data class RawTrackRow(
    val id: String,
    val path: String,
    val title: String,
    val sortTitle: String,
    val albumId: String?,
    val albumTitle: String,
    val albumSortTitle: String,
    val albumNormalizationKey: String,
    val albumReleaseDate: String,
    val albumOriginalDate: String,
    val albumCopyright: String,
    val albumArtworkKey: String,
    val format: String,
    val codec: String,
    val artworkKey: String,
    val rawArtists: String,
    val rawAlbumArtists: String,
    val rawGenres: String,
    val rawComposers: String,
    val copyright: String,
    val label: String,
    val isrc: String,
    val otherMetadata: String,
    val releaseDate: String,
    val originalDate: String,
    val trackNumber: Int,
    val totalTracks: Int,
    val discNumber: Int,
    val totalDiscs: Int,
    val duration: Int,
    val bitrate: Int,
    val sampleRate: Int,
    val bitDepth: Int,
    val bpm: Int,
    val fileSize: Long,
    val mtime: Long,
    val playCount: Int,
    val isFavorite: Boolean,
    val createdAt: String,
)

internal data class LocalAlbumRow(
    val id: String,
    val title: String,
    val sortTitle: String,
    val normalizationKey: String,
    val releaseDate: String,
    val originalDate: String,
    val copyright: String,
    val artworkKey: String,
    val createdAt: String,
)

internal data class LocalAlbumCreditRow(
    val albumId: String,
    val id: String,
    val name: String,
    val sortName: String,
    val normalizationKey: String,
    val position: Int,
)

internal data class LocalArtistRow(
    val id: String,
    val name: String,
    val sortName: String,
    val normalizationKey: String,
)

internal data class LocalNamedRow(
    val id: String,
    val name: String,
    val normalizationKey: String,
)

internal data class LocalArtistDetailRow(
    val name: String,
    val artworkKey: String,
)

internal data class LocalNamedEntityRow(
    val name: String,
)

internal data class LocalTrackArtistRow(
    val trackId: String,
    val id: String,
    val name: String,
    val position: Int,
)

internal data class LocalTrackFacetRow(
    val trackId: String,
    val id: String,
    val name: String,
    val normalizationKey: String,
    val position: Int,
)

internal data class LocalFavoriteRow(
    val id: String,
    val isFavorite: Boolean,
)

internal data class LocalTrackStampRow(
    val id: String,
    val path: String,
    val fileSize: Long,
    val mtime: Long,
)

internal data class LocalTrackMetadataRow(
    val title: String,
    val rawArtists: String,
    val isrc: String,
    val duration: Int,
    val albumTitle: String?,
)

internal data class LocalTrackPathRow(
    val id: String,
    val path: String,
)

internal data class LocalMoodRadioRow(
    val id: String,
    val albumId: String,
    val artistId: String,
    val energy: Double?,
    val danceability: Double?,
    val brightness: Double?,
    val tempo: Double?,
)

internal data class LocalArtistIDRow(
    val id: String,
)

internal data class LocalArtistArtworkRow(
    val id: String,
    val name: String,
    val manualKey: String?,
    val localKey: String?,
    val onlineKey: String?,
    val provider: String?,
    val sourceURL: String?,
    val attempted: Boolean,
)

internal data class LocalArtistArtworkSettingsRow(
    val providersJson: String,
    val automaticFetch: Boolean,
)

internal data class LocalLyricsPluginSettingsRow(
    val providersJson: String,
    val formatsJson: String,
    val migrated: Boolean,
)
