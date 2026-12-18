package com.amwolfstein.sistrum.library.scan

import android.net.Uri
import android.os.Environment
import android.provider.DocumentsContract
import java.util.Locale

/**
 * Android SAF replacement for desktop security-scoped bookmarks.
 *
 * Only the platform external-storage provider exposes document IDs that map
 * one-to-one to a filesystem path. The canonical path is built from that
 * document ID, never from a display name, so identity and containment stay
 * stable. Cloud or synthetic providers have no stable path identity and are
 * refused as unavailable rather than given a made-up path.
 */
internal object SafPaths {
    const val ExternalStorageAuthority = "com.android.externalstorage.documents"

    fun externalStorageRoot(): String =
        Environment
            .getExternalStorageDirectory()
            .absolutePath
            .trimEnd('/')
            .ifEmpty { "/" }

    fun canonicalPath(
        treeUri: Uri,
        primaryRoot: String = externalStorageRoot(),
    ): String {
        if (treeUri.authority != ExternalStorageAuthority || !treeUri.isHierarchical) unavailableFolder()
        val documentId =
            try {
                DocumentsContract.getTreeDocumentId(treeUri)
            } catch (_: IllegalArgumentException) {
                unavailableFolder()
            }
        return documentPath(documentId, primaryRoot)
    }

    fun documentPath(
        documentId: String,
        primaryRoot: String,
    ): String {
        if (documentId.isEmpty() || documentId.contains('\u0000')) unavailableFolder()
        val separator = documentId.indexOf(':')
        if (separator <= 0) unavailableFolder()
        val volume = documentId.substring(0, separator)
        val relative = documentId.substring(separator + 1)
        if (!volume.matches(Regex("[A-Za-z0-9_.-]+"))) unavailableFolder()
        val base =
            if (volume.equals("primary", ignoreCase = true)) {
                primaryRoot.trimEnd('/').ifEmpty { "/" }
            } else {
                "/storage/$volume"
            }
        if (relative.isEmpty()) return base
        val segments = relative.split('/')
        if (segments.any { it.isEmpty() || it == "." || it == ".." || it.contains('\u0000') }) unavailableFolder()
        return buildString {
            append(base.trimEnd('/'))
            for (segment in segments) append('/').append(segment)
        }
    }

    fun volumeLabel(treeUri: Uri): String? =
        runCatching {
            DocumentsContract.getTreeDocumentId(treeUri).substringBefore(':').lowercase(Locale.ROOT)
        }.getOrNull()
}
