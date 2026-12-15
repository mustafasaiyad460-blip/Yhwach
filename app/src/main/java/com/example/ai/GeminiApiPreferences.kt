package com.example.ai

import android.content.Context
import com.example.model.GeminiApiConfig
import com.example.model.GeminiApiMode

private const val PREFS_NAME = "yhwach_gemini_api_prefs"
private const val KEY_API_MODE = "api_mode"
private const val KEY_CUSTOM_API_KEY = "custom_api_key"
private const val KEY_LIVE_MODEL = "live_model"
private const val KEY_TEXT_MODEL = "text_model"
private const val KEY_VOICE_NAME = "voice_name"

/**
 * Persists user-selected Gemini API option (Built-in Firebase AI vs Custom Gemini API Key)
 * privately on-device in MODE_PRIVATE SharedPreferences.
 */
class GeminiApiPreferences(context: Context) {
    private val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

    fun load(): GeminiApiConfig {
        val modeName = prefs.getString(KEY_API_MODE, GeminiApiMode.FIREBASE_AI_BUILTIN.name)
        val mode = runCatching { GeminiApiMode.valueOf(modeName ?: "") }
            .getOrDefault(GeminiApiMode.FIREBASE_AI_BUILTIN)
        return GeminiApiConfig(
            mode = mode,
            customApiKey = prefs.getString(KEY_CUSTOM_API_KEY, "").orEmpty(),
            liveModel = prefs.getString(KEY_LIVE_MODEL, GeminiApiConfig.DEFAULT_LIVE_MODEL)
                ?: GeminiApiConfig.DEFAULT_LIVE_MODEL,
            textModel = prefs.getString(KEY_TEXT_MODEL, GeminiApiConfig.DEFAULT_TEXT_MODEL)
                ?: GeminiApiConfig.DEFAULT_TEXT_MODEL,
            voiceName = prefs.getString(KEY_VOICE_NAME, GeminiApiConfig.DEFAULT_VOICE_NAME)
                ?: GeminiApiConfig.DEFAULT_VOICE_NAME
        )
    }

    fun save(config: GeminiApiConfig) {
        prefs.edit()
            .putString(KEY_API_MODE, config.mode.name)
            .putString(KEY_CUSTOM_API_KEY, config.customApiKey.trim())
            .putString(KEY_LIVE_MODEL, config.liveModel)
            .putString(KEY_TEXT_MODEL, config.textModel)
            .putString(KEY_VOICE_NAME, config.voiceName)
            .apply()
    }

    fun clearCustomKey() {
        prefs.edit()
            .remove(KEY_CUSTOM_API_KEY)
            .putString(KEY_API_MODE, GeminiApiMode.FIREBASE_AI_BUILTIN.name)
            .apply()
    }
}
