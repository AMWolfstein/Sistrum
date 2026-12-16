package com.amwolfstein.sistrum.lastfm

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import java.security.KeyStore
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec
import kotlinx.coroutines.flow.first

private val Context.lastFmDataStore by preferencesDataStore(name = "lastfm")
private val SessionKey = stringPreferencesKey("encrypted_session_key")
private val UsernameKey = stringPreferencesKey("username")
private val AvatarPathKey = stringPreferencesKey("avatar_path")

internal interface LastFmSessionCipher {
    fun encrypt(value: String): ByteArray
    fun decrypt(value: ByteArray): String
}

/** Android Keystore replaces the desktop Keychain (D-DEP-25). */
internal class AndroidKeystoreLastFmCipher(
    private val alias: String = "sistrum.mobile.lastfm.session.v1",
) : LastFmSessionCipher {
    override fun encrypt(value: String): ByteArray {
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.ENCRYPT_MODE, key())
        return cipher.iv + cipher.doFinal(value.toByteArray(Charsets.UTF_8))
    }

    override fun decrypt(value: ByteArray): String {
        require(value.size > 12) { "Invalid Last.fm session" }
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.DECRYPT_MODE, key(), GCMParameterSpec(128, value.copyOfRange(0, 12)))
        return cipher.doFinal(value.copyOfRange(12, value.size)).toString(Charsets.UTF_8)
    }

    private fun key(): SecretKey {
        val store = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
        (store.getKey(alias, null) as? SecretKey)?.let { return it }
        return KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore").apply {
            init(
                KeyGenParameterSpec.Builder(alias, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
                    .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                    .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                    .build(),
            )
        }.generateKey()
    }
}

internal class KeystoreLastFmSessionStore(
    private val context: Context,
    private val cipher: LastFmSessionCipher = AndroidKeystoreLastFmCipher(),
) : LastFmSessionStore {
    private val appContext = context.applicationContext

    override suspend fun load(): LastFmSession? {
        val values = appContext.lastFmDataStore.data.first()
        val encrypted = values[SessionKey] ?: return null
        val username = values[UsernameKey].orEmpty()
        if (username.isBlank()) return null
        val key = runCatching { cipher.decrypt(Base64.decode(encrypted, Base64.NO_WRAP)) }.getOrElse {
            throw LastFmError.InvalidResponse
        }
        if (key.isBlank()) throw LastFmError.InvalidResponse
        return LastFmSession(username, key)
    }

    override suspend fun save(session: LastFmSession) {
        val encrypted = Base64.encodeToString(cipher.encrypt(session.key), Base64.NO_WRAP)
        appContext.lastFmDataStore.edit { values ->
            values[SessionKey] = encrypted
            values[UsernameKey] = session.username
        }
    }

    override suspend fun delete() {
        appContext.lastFmDataStore.edit { values ->
            values.remove(SessionKey)
            values.remove(UsernameKey)
            values.remove(AvatarPathKey)
        }
    }

    override suspend fun avatarPath(): String? = appContext.lastFmDataStore.data.first()[AvatarPathKey]

    override suspend fun setAvatarPath(path: String?) {
        appContext.lastFmDataStore.edit { values ->
            if (path == null) values.remove(AvatarPathKey) else values[AvatarPathKey] = path
        }
    }
}

internal class InMemoryLastFmSessionStore(private var session: LastFmSession? = null) : LastFmSessionStore {
    override suspend fun load(): LastFmSession? = session
    override suspend fun save(session: LastFmSession) { this.session = session }
    override suspend fun delete() { session = null }
}
