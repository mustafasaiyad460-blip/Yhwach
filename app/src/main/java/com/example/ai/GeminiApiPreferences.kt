package com.example.ai

import android.content.Context
import com.example.model.GeminiApiConfig
import com.example.model.GeminiApiMode
import com.example.model.VoiceEngineMode

private const val PREFS_NAME = "yhwach_gemini_api_prefs"
private const val KEY_MODE = "api_mode"
private const val KEY_VOICE_MODE = "voice_engine_mode"
private const val KEY_CUSTOM_API_KEY = "custom_api_key"
private const val KEY_LIVE_MODEL = "live_model"
private const val KEY_TEXT_MODEL = "text_model"
private const val KEY_VOICE_NAME = "voice_name"

/**
 * Private on-device SharedPreferences storage for the user's Gemini API and Voice settings.
 * Defaults to Built-in Firebase AI Logic + Fast Smart Voice with Algenib deep voice.
 */
class GeminiApiPreferences(context: Context) {
    private val prefs = context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

    fun load(): GeminiApiConfig {
        val modeName = prefs.getString(KEY_MODE, GeminiApiMode.FIREBASE_AI_BUILTIN.name)
        val mode = runCatching { GeminiApiMode.valueOf(modeName ?: "") }
            .getOrDefault(GeminiApiMode.FIREBASE_AI_BUILTIN)

        val voiceModeName = prefs.getString(KEY_VOICE_MODE, VoiceEngineMode.SMART_VOICE_FAST.name)
        val voiceMode = runCatching { VoiceEngineMode.valueOf(voiceModeName ?: "") }
            .getOrDefault(VoiceEngineMode.SMART_VOICE_FAST)

        val customKey = prefs.getString(KEY_CUSTOM_API_KEY, "")?.trim().orEmpty()
        val storedLive = prefs.getString(KEY_LIVE_MODEL, GeminiApiConfig.DEFAULT_LIVE_MODEL)
        val liveModel = storedLive?.takeIf { it in GeminiApiConfig.LIVE_MODEL_OPTIONS }
            ?: GeminiApiConfig.DEFAULT_LIVE_MODEL

        val storedText = prefs.getString(KEY_TEXT_MODEL, GeminiApiConfig.DEFAULT_TEXT_MODEL)
        val textModel = storedText?.takeIf { it in GeminiApiConfig.TEXT_MODEL_OPTIONS }
            ?: GeminiApiConfig.DEFAULT_TEXT_MODEL

        val voiceName = prefs.getString(KEY_VOICE_NAME, GeminiApiConfig.DEFAULT_VOICE_NAME)
            ?.takeIf { it.isNotBlank() } ?: GeminiApiConfig.DEFAULT_VOICE_NAME

        return GeminiApiConfig(
            mode = mode,
            voiceMode = voiceMode,
            customApiKey = customKey,
            liveModel = liveModel,
            textModel = textModel,
            voiceName = voiceName
        )
    }

    fun save(config: GeminiApiConfig) {
        prefs.edit()
            .putString(KEY_MODE, config.mode.name)
            .putString(KEY_VOICE_MODE, config.voiceMode.name)
            .putString(KEY_CUSTOM_API_KEY, config.customApiKey.trim())
            .putString(KEY_LIVE_MODEL, config.liveModel)
            .putString(KEY_TEXT_MODEL, config.textModel)
            .putString(KEY_VOICE_NAME, config.voiceName)
            .apply()
    }

    fun clearCustomKey() {
        prefs.edit()
            .remove(KEY_CUSTOM_API_KEY)
            .putString(KEY_MODE, GeminiApiMode.FIREBASE_AI_BUILTIN.name)
            .apply()
    }
}
