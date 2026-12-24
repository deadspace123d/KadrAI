package ru.kadrai.app

import android.content.Context
import androidx.security.crypto.EncryptedSharedPreferences
import androidx.security.crypto.MasterKey
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull

/**
 * Stores online-provider credentials encrypted with a key protected by Android Keystore.
 * Online mode is opt-in and disabled by default.
 */
object AiConfigStore {
    private const val FILE_NAME = "jarvis_ai_secure"
    private const val KEY_ONLINE_ENABLED = "online_enabled"
    private const val KEY_BASE_URL = "base_url"
    private const val KEY_MODEL = "model"
    private const val KEY_API_KEY = "api_key"

    private fun preferences(context: Context) =
        EncryptedSharedPreferences.create(
            context,
            FILE_NAME,
            MasterKey.Builder(context.applicationContext)
                .setKeyScheme(MasterKey.KeyScheme.AES256_GCM)
                .build(),
            EncryptedSharedPreferences.PrefKeyEncryptionScheme.AES256_SIV,
            EncryptedSharedPreferences.PrefValueEncryptionScheme.AES256_GCM
        )

    fun isOnlineEnabled(context: Context): Boolean =
        runCatching { preferences(context).getBoolean(KEY_ONLINE_ENABLED, false) }.getOrDefault(false)

    fun setOnlineEnabled(context: Context, enabled: Boolean) {
        preferences(context).edit().putBoolean(KEY_ONLINE_ENABLED, enabled).apply()
    }

    fun baseUrl(context: Context): String =
        runCatching { preferences(context).getString(KEY_BASE_URL, "").orEmpty() }.getOrDefault("")

    fun model(context: Context): String =
        runCatching { preferences(context).getString(KEY_MODEL, "").orEmpty() }.getOrDefault("")

    fun apiKey(context: Context): String =
        runCatching { preferences(context).getString(KEY_API_KEY, "").orEmpty() }.getOrDefault("")

    fun saveProvider(context: Context, baseUrl: String, model: String, apiKey: String) {
        preferences(context).edit()
            .putString(KEY_BASE_URL, baseUrl.trim().trimEnd('/'))
            .putString(KEY_MODEL, model.trim())
            .apply { if (apiKey.isNotBlank()) putString(KEY_API_KEY, apiKey.trim()) }
    }

    fun isProviderConfigured(context: Context): Boolean =
        baseUrl(context).toHttpUrlOrNull()?.isHttps == true &&
            model(context).isNotBlank() &&
            apiKey(context).isNotBlank()
}
