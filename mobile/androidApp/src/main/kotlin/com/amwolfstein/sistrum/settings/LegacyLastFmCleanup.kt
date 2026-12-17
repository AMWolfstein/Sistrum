package com.amwolfstein.sistrum.settings

import java.io.File
import java.security.KeyStore

/**
 * Removes the Last.fm session, avatar cache and Keystore key left on disk by
 * Sistrum 1.0.0. The integration is gone; this only scrubs legacy data.
 */
internal object LegacyLastFmCleanup {
    internal const val KeystoreAlias = "sistrum.mobile.lastfm.session.v1"
    private const val DataStoreFile = "lastfm.preferences_pb"

    fun clear(
        filesDir: File,
        deleteKey: (String) -> Unit = ::deletePlatformKey,
        onError: (Throwable) -> Unit = {},
    ) {
        runCatching {
            val dataStoreDir = File(filesDir, "datastore")
            dataStoreDir.listFiles()?.forEach { file ->
                if (file.isFile && (file.name == DataStoreFile || file.name.startsWith("$DataStoreFile."))) {
                    file.delete()
                }
            }
            File(filesDir, "lastfm").deleteRecursively()
        }.onFailure(onError)
        runCatching { deleteKey(KeystoreAlias) }.onFailure(onError)
    }

    private fun deletePlatformKey(alias: String) {
        val keyStore = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
        if (keyStore.containsAlias(alias)) keyStore.deleteEntry(alias)
    }
}
