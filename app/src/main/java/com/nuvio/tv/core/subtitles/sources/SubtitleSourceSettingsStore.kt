package com.nuvio.tv.core.subtitles.sources

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import android.util.Log
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.emptyPreferences
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.core.stringSetPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.withContext
import java.io.IOException
import java.security.KeyStore
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec
import javax.inject.Inject
import javax.inject.Singleton

private val Context.subtitleSourcesDataStore by preferencesDataStore(
    name = "subtitle_sources",
    corruptionHandler = androidx.datastore.core.handlers.ReplaceFileCorruptionHandler { emptyPreferences() }
)

/**
 * Stores the online subtitle source credentials (app-wide). The OpenSubtitles
 * password is encrypted with an AndroidKeyStore AES/GCM key; if it cannot be
 * decrypted (key lost after a backup restore, broken keystore) it is treated
 * as absent. Nothing here is ever logged.
 */
@Singleton
class SubtitleSourceSettingsStore @Inject constructor(
    @ApplicationContext private val context: Context
) {
    private object Keys {
        val OPENSUBTITLES_API_KEY = stringPreferencesKey("opensubtitles_api_key")
        val OPENSUBTITLES_USERNAME = stringPreferencesKey("opensubtitles_username")
        val OPENSUBTITLES_PASSWORD = stringPreferencesKey("opensubtitles_password_enc")
        val SUBDL_API_KEY = stringPreferencesKey("subdl_api_key")
        val DISABLED_PROVIDERS = stringSetPreferencesKey("disabled_providers")
    }

    private val dataStore get() = context.subtitleSourcesDataStore

    private val preferences: Flow<Preferences> = dataStore.data.catch { error ->
        if (error is IOException) emit(emptyPreferences()) else throw error
    }

    val settings: Flow<SubtitleSourceSettings> = preferences.map { prefs ->
        SubtitleSourceSettings(
            openSubtitlesApiKey = prefs[Keys.OPENSUBTITLES_API_KEY].orEmpty(),
            openSubtitlesUsername = prefs[Keys.OPENSUBTITLES_USERNAME].orEmpty(),
            hasOpenSubtitlesPassword = !prefs[Keys.OPENSUBTITLES_PASSWORD].isNullOrBlank(),
            subdlApiKey = prefs[Keys.SUBDL_API_KEY].orEmpty(),
            disabledProviders = prefs[Keys.DISABLED_PROVIDERS].orEmpty()
        )
    }.distinctUntilChanged()

    suspend fun current(): SubtitleSourceSettings = settings.first()

    suspend fun setOpenSubtitlesApiKey(key: String) {
        val trimmed = key.trim()
        dataStore.edit { prefs ->
            if (trimmed.isEmpty()) {
                prefs.remove(Keys.OPENSUBTITLES_API_KEY)
            } else {
                prefs[Keys.OPENSUBTITLES_API_KEY] = trimmed
            }
        }
    }

    /**
     * Saves the OpenSubtitles login. A blank [username] clears the login. A
     * blank [password] keeps the stored password only when the username did
     * not change (so a settings page can resubmit without retyping it).
     */
    suspend fun setOpenSubtitlesLogin(username: String, password: String) {
        val user = username.trim()
        if (user.isEmpty()) {
            clearOpenSubtitlesLogin()
            return
        }
        val encrypted = if (password.isNotEmpty()) {
            withContext(Dispatchers.IO) { runCatching { encrypt(password) }.getOrNull() }
                .also { if (it == null) Log.w(TAG, "Could not encrypt the OpenSubtitles password; it was not saved") }
        } else {
            null
        }
        dataStore.edit { prefs ->
            val previousUser = prefs[Keys.OPENSUBTITLES_USERNAME].orEmpty()
            prefs[Keys.OPENSUBTITLES_USERNAME] = user
            if (encrypted != null) {
                prefs[Keys.OPENSUBTITLES_PASSWORD] = encrypted
            } else if (password.isNotEmpty() || !previousUser.equals(user, ignoreCase = true)) {
                // Encryption failed, or a different account without a password.
                prefs.remove(Keys.OPENSUBTITLES_PASSWORD)
            }
        }
    }

    suspend fun clearOpenSubtitlesLogin() {
        dataStore.edit { prefs ->
            prefs.remove(Keys.OPENSUBTITLES_USERNAME)
            prefs.remove(Keys.OPENSUBTITLES_PASSWORD)
        }
    }

    suspend fun setSubdlApiKey(key: String) {
        val trimmed = key.trim()
        dataStore.edit { prefs ->
            if (trimmed.isEmpty()) {
                prefs.remove(Keys.SUBDL_API_KEY)
            } else {
                prefs[Keys.SUBDL_API_KEY] = trimmed
            }
        }
    }

    suspend fun setProviderEnabled(providerId: String, enabled: Boolean) {
        dataStore.edit { prefs ->
            val current = prefs[Keys.DISABLED_PROVIDERS].orEmpty()
            prefs[Keys.DISABLED_PROVIDERS] = if (enabled) current - providerId else current + providerId
        }
    }

    /** Decrypted password, ONLY for the OpenSubtitles provider. Never log it. */
    suspend fun openSubtitlesPassword(): String? {
        val stored = preferences.first()[Keys.OPENSUBTITLES_PASSWORD]?.takeIf { it.isNotBlank() } ?: return null
        return withContext(Dispatchers.IO) {
            runCatching { decrypt(stored) }.getOrNull()?.takeIf { it.isNotEmpty() }
        }
    }

    // ---- AndroidKeyStore AES/GCM: stored as Base64(iv) + "." + Base64(ciphertext) ----

    private fun encrypt(value: String): String {
        val cipher = Cipher.getInstance(TRANSFORMATION)
        cipher.init(Cipher.ENCRYPT_MODE, getOrCreateSecretKey())
        val iv = Base64.encodeToString(cipher.iv, Base64.NO_WRAP)
        val body = Base64.encodeToString(cipher.doFinal(value.toByteArray(Charsets.UTF_8)), Base64.NO_WRAP)
        return "$iv.$body"
    }

    private fun decrypt(value: String): String {
        val separator = value.indexOf('.')
        require(separator > 0 && separator < value.lastIndex)
        val iv = Base64.decode(value.substring(0, separator), Base64.NO_WRAP)
        val body = Base64.decode(value.substring(separator + 1), Base64.NO_WRAP)
        val keyStore = KeyStore.getInstance(KEYSTORE_PROVIDER).apply { load(null) }
        val key = keyStore.getKey(KEY_ALIAS, null) as? SecretKey
            ?: throw IllegalStateException("missing key")
        val cipher = Cipher.getInstance(TRANSFORMATION)
        cipher.init(Cipher.DECRYPT_MODE, key, GCMParameterSpec(GCM_TAG_BITS, iv))
        return cipher.doFinal(body).toString(Charsets.UTF_8)
    }

    private fun getOrCreateSecretKey(): SecretKey {
        val keyStore = KeyStore.getInstance(KEYSTORE_PROVIDER).apply { load(null) }
        (keyStore.getKey(KEY_ALIAS, null) as? SecretKey)?.let { return it }
        return KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, KEYSTORE_PROVIDER).run {
            init(
                KeyGenParameterSpec.Builder(
                    KEY_ALIAS,
                    KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT
                )
                    .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                    .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                    .setKeySize(256)
                    .build()
            )
            generateKey()
        }
    }

    private companion object {
        const val TAG = "SubtitleSources"
        const val KEYSTORE_PROVIDER = "AndroidKeyStore"
        const val KEY_ALIAS = "nuvio_subtitle_sources"
        const val TRANSFORMATION = "AES/GCM/NoPadding"
        const val GCM_TAG_BITS = 128
    }
}
