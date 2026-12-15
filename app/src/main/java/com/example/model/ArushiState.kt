package com.example.model

enum class AssistantState {
    IDLE,
    CONNECTING,
    LISTENING,
    SPEAKING,
    ERROR
}

enum class YhwachSection {
    HOME,
    CHAT,
    TASKS,
    COMPANION,
    SETTINGS,
    ABOUT
}

enum class LogSeverity {
    INFO,
    AUDIO,
    TOOL,
    ERROR
}

data class AudioPipelineLog(
    val timestamp: String,
    val stage: String,
    val detail: String,
    val severity: LogSeverity = LogSeverity.INFO
)

data class DeviceActionFeedback(
    val toolName: String,
    val summary: String,
    val success: Boolean,
    val timestampMs: Long = System.currentTimeMillis()
)

data class ChatMessage(
    val id: Long,
    val isUser: Boolean,
    val text: String,
    val isVoice: Boolean = false,
    val timestampLabel: String = ""
)

data class TaskItem(
    val id: Long,
    val title: String,
    val isCompleted: Boolean = false
)

enum class GeminiApiMode {
    FIREBASE_AI_BUILTIN,
    CUSTOM_GEMINI_API_KEY
}

sealed interface ApiKeyTestState {
    data object Idle : ApiKeyTestState
    data object Testing : ApiKeyTestState
    data class Success(val message: String) : ApiKeyTestState
    data class Failure(val message: String) : ApiKeyTestState
}

data class GeminiApiConfig(
    val mode: GeminiApiMode = GeminiApiMode.FIREBASE_AI_BUILTIN,
    val customApiKey: String = "",
    val liveModel: String = DEFAULT_LIVE_MODEL,
    val textModel: String = DEFAULT_TEXT_MODEL,
    val voiceName: String = DEFAULT_VOICE_NAME
) {
    companion object {
        const val DEFAULT_LIVE_MODEL = "gemini-3.1-flash-live-preview"
        const val FALLBACK_LIVE_MODEL = "gemini-3.8-live"
        const val DEFAULT_TEXT_MODEL = "gemini-4-hydrogen"
        const val DEFAULT_TTS_MODEL = "gemini-2.5-flash-tts"
        const val FIREBASE_TTS_MODEL = "gemini-3.1-flash-tts-preview"
        const val DEFAULT_VOICE_NAME = "Algenib"

        val LIVE_MODEL_OPTIONS = listOf(
            "gemini-3.1-flash-live-preview",
            "gemini-3.8-live"
        )
        val TEXT_MODEL_OPTIONS = listOf(
            "gemini-4-hydrogen",
            "gemini-3.5-flash-lite",
            "gemini-3.8-flash"
        )
        val VOICE_OPTIONS = listOf(
            "Algenib",
            "Fenrir",
            "Charon",
            "Puck",
            "Aoede",
            "Kore"
        )
    }

    val hasValidCustomKey: Boolean
        get() = customApiKey.trim().length >= 16
}

data class AudioTelemetry(
    val activeModel: String = GeminiApiConfig.DEFAULT_LIVE_MODEL,
    val activeProvider: String = "Firebase AI Logic",
    val activeVoiceSource: String = "Gemini TTS (Algenib)",
    val inputSampleRateHz: Int = 16000,
    val outputSampleRateHz: Int = 24000,
    val outputMimeType: String = "audio/pcm;rate=24000",
    val chunksSent: Long = 0L,
    val chunksReceived: Long = 0L,
    val chunksPlayed: Long = 0L,
    val audioTrackState: String = "UNINITIALIZED"
)

data class ArushiUiState(
    val currentSection: YhwachSection = YhwachSection.HOME,
    val assistantState: AssistantState = AssistantState.IDLE,
    val isSessionActive: Boolean = false,
    val isMicMuted: Boolean = false,
    val isSpeakerTesting: Boolean = false,
    val isSendingText: Boolean = false,
    val isTestingAnimation: Boolean = false,
    val isTtsSpeaking: Boolean = false,
    val micLevel: Float = 0f,
    val outputAudioLevel: Float = 0f,
    val simulatedSpeechLevel: Float = 0f,
    val ttsSpeechLevel: Float = 0f,
    val animationTestBlinkPulse: Int = 0,
    val liveCaption: String = "",
    val inputDraft: String = "",
    val errorMessage: String? = null,
    val actionFeedback: DeviceActionFeedback? = null,
    val needsContactsPermission: Boolean = false,
    val messages: List<ChatMessage> = emptyList(),
    val tasks: List<TaskItem> = emptyList(),
    val apiConfig: GeminiApiConfig = GeminiApiConfig(),
    val apiKeyTestState: ApiKeyTestState = ApiKeyTestState.Idle,
    val telemetry: AudioTelemetry = AudioTelemetry(),
    val diagnosticLogs: List<AudioPipelineLog> = emptyList()
) {
    val effectiveMouthAmplitude: Float
        get() = maxOf(outputAudioLevel, ttsSpeechLevel, simulatedSpeechLevel).coerceIn(0f, 1f)
}
