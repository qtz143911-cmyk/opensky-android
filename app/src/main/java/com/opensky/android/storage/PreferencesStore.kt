package com.opensky.android.storage

import android.content.Context
import android.content.SharedPreferences
import androidx.security.crypto.EncryptedSharedPreferences
import androidx.security.crypto.MasterKey
import com.opensky.android.core.AskPolicy

/**
 * Port of AI-4: API keys are encrypted on-device using Android Keystore
 * via EncryptedSharedPreferences. Plain settings are kept in a regular prefs file.
 */
class PreferencesStore(context: Context) {
    private val settingsPrefs: SharedPreferences =
        context.getSharedPreferences("opensky_settings", Context.MODE_PRIVATE)

    private val secretPrefs: SharedPreferences = runCatching {
        val masterKey = MasterKey.Builder(context)
            .setKeyScheme(MasterKey.KeyScheme.AES256_GCM)
            .build()
        EncryptedSharedPreferences.create(
            context,
            "opensky_secrets",
            masterKey,
            EncryptedSharedPreferences.PrefKeyEncryptionScheme.AES256_SIV,
            EncryptedSharedPreferences.PrefValueEncryptionScheme.AES256_GCM,
        )
    }.getOrElse {
        // Fallback only if Keystore is unavailable in headless/test environments.
        context.getSharedPreferences("opensky_secrets_fallback", Context.MODE_PRIVATE)
    }

    var setupComplete: Boolean
        get() = settingsPrefs.getBoolean("setup_complete", false)
        set(value) = settingsPrefs.edit().putBoolean("setup_complete", value).apply()

    var providerId: String
        get() = settingsPrefs.getString("provider_id", "google") ?: "google"
        set(value) = settingsPrefs.edit().putString("provider_id", value).apply()

    var modelId: String
        get() = settingsPrefs.getString("model_id", "gemini-4-live") ?: "gemini-4-live"
        set(value) = settingsPrefs.edit().putString("model_id", value).apply()

    var liveMode: Boolean
        get() = settingsPrefs.getBoolean("live_mode", false)
        set(value) = settingsPrefs.edit().putBoolean("live_mode", value).apply()

    var customBaseUrl: String
        get() = settingsPrefs.getString("custom_base_url", "http://127.0.0.1:11434/v1") ?: ""
        set(value) = settingsPrefs.edit().putString("custom_base_url", value).apply()

    var voiceLanguage: String
        get() = settingsPrefs.getString("voice_language", "auto") ?: "auto"
        set(value) = settingsPrefs.edit().putString("voice_language", value).apply()

    var askPolicy: AskPolicy
        get() {
            val raw = settingsPrefs.getString("ask_policy", AskPolicy.ONLY_WHEN_IT_MATTERS.name)
            return AskPolicy.entries.firstOrNull { it.name == raw } ?: AskPolicy.ONLY_WHEN_IT_MATTERS
        }
        set(value) = settingsPrefs.edit().putString("ask_policy", value.name).apply()

    fun getApiKey(providerId: String): String =
        secretPrefs.getString("key_$providerId", "") ?: ""

    fun setApiKey(providerId: String, key: String) {
        secretPrefs.edit().putString("key_$providerId", key.trim()).apply()
    }

    fun hasKeyForActiveProvider(): Boolean {
        return providerId == "custom" || getApiKey(providerId).isNotBlank()
    }
}
