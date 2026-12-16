package com.amwolfstein.sistrum.lastfm

import android.content.Context
import android.graphics.BitmapFactory
import java.io.File
import java.security.MessageDigest
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request

internal class HttpLastFmAvatarDownloader(
    private val context: Context,
    private val client: OkHttpClient = OkHttpClient.Builder()
        .connectTimeout(10, TimeUnit.SECONDS)
        .readTimeout(15, TimeUnit.SECONDS)
        .build(),
) : LastFmAvatarDownloader {
    override suspend fun download(url: String): String? = withContext(Dispatchers.IO) {
        if (!url.startsWith("https://")) return@withContext null
        val name = MessageDigest.getInstance("SHA-256")
            .digest(url.toByteArray(Charsets.UTF_8))
            .joinToString("") { "%02x".format(it) }
        val relative = "lastfm/avatar/$name"
        val target = File(context.filesDir, relative)
        if (target.isFile) return@withContext relative
        runCatching {
            client.newCall(Request.Builder().url(url).get().build()).execute().use { response ->
                if (!response.isSuccessful) return@runCatching null
                val body = response.body ?: return@runCatching null
                if (body.contentLength() > MaxAvatarBytes) return@runCatching null
                val bytes = body.bytes()
                if (bytes.size > MaxAvatarBytes) return@runCatching null
                val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
                BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds)
                if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return@runCatching null
                target.parentFile?.mkdirs()
                val temporary = File(target.parentFile, "$name.tmp")
                temporary.writeBytes(bytes)
                if (!temporary.renameTo(target)) return@runCatching null
                relative
            }
        }.getOrNull()
    }

    private companion object {
        const val MaxAvatarBytes = 2 * 1024 * 1024
    }
}
