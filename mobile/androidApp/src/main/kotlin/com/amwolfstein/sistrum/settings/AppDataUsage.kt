package com.amwolfstein.sistrum.settings

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.provider.Settings
import android.text.format.Formatter
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import java.nio.file.Files

/** App-private data size and the system storage screen for this package. */
internal object AppDataUsage {
    suspend fun compute(directory: File): Long =
        withContext(Dispatchers.IO) {
            if (!directory.isDirectory) return@withContext 0L
            var total = 0L
            directory
                .walkTopDown()
                .onEnter { entry -> !Files.isSymbolicLink(entry.toPath()) }
                .filter { it.isFile && !Files.isSymbolicLink(it.toPath()) }
                .forEach { file ->
                    total += runCatching { file.length() }.getOrDefault(0L)
                }
            total
        }

    fun format(
        context: Context,
        bytes: Long,
    ): String = Formatter.formatFileSize(context.applicationContext, bytes)

    fun storageSettingsIntent(context: Context): Intent =
        Intent(
            Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
            Uri.parse("package:${context.packageName}"),
        )
}
