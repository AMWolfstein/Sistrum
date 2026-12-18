package com.amwolfstein.sistrum.artistartwork

import com.amwolfstein.sistrum.lyrics.readBounded
import com.amwolfstein.sistrum.lyrics.readPluginArchive
import com.amwolfstein.sistrum.lyrics.validLyricsPluginId
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonPrimitive
import java.io.InputStream
import java.net.URI
import java.nio.file.Files
import java.nio.file.LinkOption.NOFOLLOW_LINKS
import java.nio.file.Path
import java.nio.file.StandardCopyOption.ATOMIC_MOVE
import java.nio.file.attribute.BasicFileAttributes
import java.util.UUID

internal const val WikimediaPluginId = "wikimedia"
internal const val ArtistManifestName = "plugin.json"
internal const val ArtistScriptName = "main.lua"
internal const val MaxArtistManifestBytes = 16 shl 10
internal const val MaxArtistScriptBytes = 1 shl 20

@Serializable
internal data class ArtistArtworkManifest(
    @SerialName("api_version") val apiVersion: Int,
    val type: String,
    val id: String,
    val name: String,
    val entry: String,
    @SerialName("allowed_hosts") val allowedHosts: List<String>,
    @SerialName("image_hosts") val imageHosts: List<String>? = null,
    @SerialName("requires_musicbrainz") val requiresMusicBrainz: Boolean = false,
    @SerialName("rate_limits") val rateLimits: Map<String, ArtistArtworkRateLimit>? = null,
    @SerialName("version") private val versionValue: JsonPrimitive? = null,
    val homepage: String? = null,
) {
    val version: String? get() = versionValue?.content

    companion object {
        private val json = Json { ignoreUnknownKeys = true }
        private val host = Regex("[a-z0-9](?:[a-z0-9-]*[a-z0-9])?(?:\\.[a-z0-9](?:[a-z0-9-]*[a-z0-9])?)*")

        fun read(
            bytes: ByteArray,
            directoryId: String? = null,
        ): ArtistArtworkManifest {
            require(bytes.size <= MaxArtistManifestBytes) { "Plugin manifest is too large" }
            val manifest = json.decodeFromString<ArtistArtworkManifest>(bytes.decodeToString(throwOnInvalidSequence = true))
            require(
                manifest.apiVersion == 1 && manifest.type == "artist_artwork_provider" &&
                    manifest.entry == ArtistScriptName && validLyricsPluginId(manifest.id) &&
                    (directoryId == null || manifest.id == directoryId) &&
                    manifest.name.isNotBlank() && manifest.allowedHosts.isNotEmpty() &&
                    (manifest.allowedHosts + manifest.imageHosts.orEmpty()).all(host::matches),
            ) { "Invalid or unsupported artist artwork plugin manifest" }
            require(manifest.versionValue == null || (manifest.versionValue.isString && !manifest.version.isNullOrBlank())) {
                "Invalid plugin version"
            }
            require(manifest.homepage == null || validArtistHomepage(manifest.homepage) != null) {
                "Invalid plugin homepage"
            }
            for ((key, limit) in manifest.rateLimits.orEmpty()) {
                require(key in manifest.allowedHosts && limit.minIntervalMs > 0) {
                    "Invalid artist artwork rate limit"
                }
            }
            return manifest
        }
    }
}

@Serializable
internal data class ArtistArtworkRateLimit(
    @SerialName("min_interval_ms") val minIntervalMs: Int,
)

internal fun validArtistHomepage(value: String?): String? {
    if (value == null) return null
    val uri = runCatching { URI(value) }.getOrNull() ?: return null
    return value.takeIf {
        uri.scheme?.lowercase() in setOf("http", "https") && !uri.host.isNullOrEmpty() && uri.userInfo == null
    }
}

internal interface ArtistArtworkPluginStore {
    suspend fun inspect(id: String): ArtistArtworkPlugin

    suspend fun provider(id: String): ArtistArtworkProvider

    suspend fun install(archive: ByteArray): String

    suspend fun remove(id: String)
}

internal interface ArtistArtworkProvider {
    val name: String
    val requiresMusicBrainz: Boolean
    val imageHosts: List<String>
    val allowedHosts: List<String>
    val rateLimits: Map<String, Long>

    suspend fun search(query: ArtistArtworkQuery): List<ArtistArtworkCandidate>
}

internal class AndroidArtistArtworkPluginStore(
    private val root: Path,
    private val openAsset: (String) -> InputStream,
    private val runtime: ArtistArtworkRuntime,
) : ArtistArtworkPluginStore {
    override suspend fun inspect(id: String): ArtistArtworkPlugin =
        withContext(Dispatchers.IO) {
            val bundled = id == WikimediaPluginId
            val plugin = ArtistArtworkPlugin(id, if (bundled) "Wikimedia" else id, bundled)
            try {
                require(validLyricsPluginId(id)) { "Invalid plugin ID" }
                val files = readPluginFiles(id, bundled)
                val manifest = ArtistArtworkManifest.read(files.first, id)
                runtime.validate(manifest, files.second)
                val provider = provider(manifest, files.second)
                ArtistArtworkPlugin(
                    id = id,
                    name = manifest.name,
                    bundled = bundled,
                    status = ArtistArtworkPluginStatus.Ready,
                    version = manifest.version,
                    homepage = validArtistHomepage(manifest.homepage),
                )
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: java.nio.file.NoSuchFileException) {
                plugin.copy(status = ArtistArtworkPluginStatus.Missing, error = "Plugin files are missing")
            } catch (failure: Exception) {
                plugin.copy(error = failure.message ?: "Invalid plugin")
            }
        }

    override suspend fun provider(id: String): ArtistArtworkProvider =
        withContext(Dispatchers.IO) {
            require(validLyricsPluginId(id)) { "Invalid plugin ID" }
            val files = readPluginFiles(id, id == WikimediaPluginId)
            val manifest = ArtistArtworkManifest.read(files.first, id)
            provider(manifest, files.second)
        }

    override suspend fun install(archive: ByteArray): String =
        withContext(Dispatchers.IO) {
            val files = readPluginArchive(archive)
            val manifest = ArtistArtworkManifest.read(files.getValue(ArtistManifestName))
            val id = manifest.id
            require(id != WikimediaPluginId) { "Reserved plugin ID" }
            ensureRoot()
            val destination = root.resolve(id)
            require(Files.notExists(destination, NOFOLLOW_LINKS)) { "Plugin already installed" }
            val staging = Files.createTempDirectory(root, ".install-")
            try {
                files.forEach { (name, bytes) ->
                    val path = staging.resolve(name)
                    check(path.normalize().startsWith(staging)) { "Plugin file escapes its folder" }
                    Files.createDirectories(path.parent)
                    Files.write(path, bytes, java.nio.file.StandardOpenOption.CREATE_NEW)
                }
                runtime.validate(manifest, files.getValue(ArtistScriptName))
                Files.move(staging, destination, ATOMIC_MOVE)
            } finally {
                deleteTree(staging)
            }
            id
        }

    override suspend fun remove(id: String) =
        withContext(Dispatchers.IO) {
            require(validLyricsPluginId(id) && id != WikimediaPluginId) { "Cannot remove bundled or invalid plugin" }
            deleteTree(root.resolve(id))
        }

    private suspend fun provider(
        manifest: ArtistArtworkManifest,
        script: ByteArray,
    ): ArtistArtworkProvider = ArtistArtworkLuaProvider(manifest, script, installationId(), runtime)

    private fun readPluginFiles(
        id: String,
        bundled: Boolean,
    ): Pair<ByteArray, ByteArray> {
        if (bundled) {
            val manifest = openAsset("$id/$ArtistManifestName").use { it.readBounded(MaxArtistManifestBytes) }
            val script = openAsset("$id/$ArtistScriptName").use { it.readBounded(MaxArtistScriptBytes) }
            return manifest to script
        }
        val directory = root.resolve(id)
        val paths = listOf(root, directory, directory.resolve(ArtistManifestName), directory.resolve(ArtistScriptName))
        paths.forEachIndexed { index, path ->
            val metadata = Files.readAttributes(path, BasicFileAttributes::class.java, NOFOLLOW_LINKS)
            require(if (index < 2) metadata.isDirectory else metadata.isRegularFile) {
                "Expected regular plugin files and directories"
            }
        }
        return Files
            .newInputStream(directory.resolve(ArtistManifestName), NOFOLLOW_LINKS)
            .use { it.readBounded(MaxArtistManifestBytes) } to
            Files
                .newInputStream(directory.resolve(ArtistScriptName), NOFOLLOW_LINKS)
                .use { it.readBounded(MaxArtistScriptBytes) }
    }

    private fun ensureRoot() {
        Files.createDirectories(root)
        require(Files.isDirectory(root, NOFOLLOW_LINKS)) { "Invalid plugin root" }
    }

    private fun installationId(): String {
        synchronized(InstallationIdLock) {
            ensureRoot()
            val path = root.resolve(".installation-id")
            if (Files.notExists(path, NOFOLLOW_LINKS)) {
                val temporary = Files.createTempFile(root, ".installation-id-", null)
                try {
                    Files.write(temporary, UUID.randomUUID().toString().encodeToByteArray())
                    try {
                        Files.move(temporary, path, ATOMIC_MOVE)
                    } catch (_: java.nio.file.FileAlreadyExistsException) {
                        // Another store won the race; reuse its ID.
                    }
                } finally {
                    Files.deleteIfExists(temporary)
                }
            }
            val id = Files.newInputStream(path, NOFOLLOW_LINKS).use { it.readBounded(36).decodeToString() }
            require(UUID.fromString(id).toString().equals(id, ignoreCase = true)) { "Invalid installation ID" }
            return id
        }
    }

    private fun deleteTree(path: Path) {
        if (Files.isDirectory(path, NOFOLLOW_LINKS)) {
            Files.newDirectoryStream(path).use { children -> children.forEach(::deleteTree) }
        }
        Files.deleteIfExists(path)
    }

    private companion object {
        val InstallationIdLock = Any()
    }
}
