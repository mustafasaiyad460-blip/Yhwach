package com.example.ui

import android.app.Application
import android.os.SystemClock
import android.util.Log
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.example.actions.AndroidDeviceActionHandler
import com.example.ai.ArushiLiveManager
import com.example.ai.GeminiApiPreferences
import com.example.ai.LiveSessionCallbacks
import com.example.ai.YuhabaVoiceEngine
import com.example.audio.AudioPipelineManager
import com.example.model.ApiKeyTestState
import com.example.model.ArushiUiState
import com.example.model.AssistantState
import com.example.model.AudioPipelineLog
import com.example.model.ChatMessage
import com.example.model.DeviceActionFeedback
import com.example.model.GeminiApiConfig
import com.example.model.GeminiApiMode
import com.example.model.LogSeverity
import com.example.model.TaskItem
import com.example.model.VoiceEngineMode
import com.example.model.YhwachSection
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.atomic.AtomicLong
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.sin

private const val TAG = "YhwachViewModel"
private const val MAX_LOG_ENTRIES = 80
private const val ANIMATION_TEST_DURATION_MS = 3_000L
private const val TELEMETRY_UI_THROTTLE_MS = 900L

class ArushiViewModel(application: Application) : AndroidViewModel(application) {

    private val timeFormat = SimpleDateFormat("HH:mm:ss", Locale.US)
    private val chatTimeFormat = SimpleDateFormat("HH:mm", Locale.US)
    private val idCounter = AtomicLong(1L)

    private val apiPrefs = GeminiApiPreferences(application.applicationContext)
    private val initialApiConfig = apiPrefs.load()

    private val _uiState = MutableStateFlow(
        ArushiUiState(
            apiConfig = initialApiConfig,
            telemetry = com.example.model.AudioTelemetry(
                activeModel = initialApiConfig.textModel,
                activeProvider = providerDisplayName(initialApiConfig.mode),
                activeVoiceSource = "Deep Voice (${initialApiConfig.voiceName})"
            )
        )
    )
    val uiState: StateFlow<ArushiUiState> = _uiState.asStateFlow()

    private val audioPipeline = AudioPipelineManager(
        onLog = { stage, detail, severity -> appendLog(stage, detail, severity) }
    )

    private val deviceActionHandler = AndroidDeviceActionHandler(application.applicationContext)

    private var sessionJob: Job? = null
    private var textJob: Job? = null
    private var smartVoiceTurnJob: Job? = null
    private var resumeListeningJob: Job? = null
    private var keyTestJob: Job? = null
    private var feedbackDismissJob: Job? = null
    private var animationTestJob: Job? = null

    private var lastTelemetryPushMs = 0L
    private var pendingChunksSent = 0L
    private var pendingChunksReceived = 0L

    private val _simulatedSpeechLevel = MutableStateFlow(0f)

    private val liveCallbacks = object : LiveSessionCallbacks {
        override fun onModelConnected(modelName: String, providerLabel: String) {
            _uiState.update { state ->
                state.copy(
                    assistantState = AssistantState.LISTENING,
                    isSessionActive = true,
                    errorMessage = null,
                    telemetry = state.telemetry.copy(
                        activeModel = modelName,
                        activeProvider = providerLabel
                    )
                )
            }
        }

        override fun onDisconnected(reason: String?) {
            _uiState.update { state ->
                state.copy(
                    assistantState = if (reason != null) AssistantState.ERROR else AssistantState.IDLE,
                    isSessionActive = false,
                    isMicMuted = false,
                    isSpeechDetected = false,
                    liveCaption = "",
                    errorMessage = reason
                )
            }
        }

        override fun onError(message: String) {
            _uiState.update { state ->
                state.copy(
                    assistantState = AssistantState.ERROR,
                    isSessionActive = false,
                    isSpeechDetected = false,
                    errorMessage = message
                )
            }
        }

        override fun onCaptionUpdate(text: String) {
            _uiState.update { it.copy(liveCaption = text) }
        }

        override fun onTurnTranscriptComplete(userText: String, assistantText: String) {
            val now = chatTimeFormat.format(Date())
            _uiState.update { state ->
                val additions = mutableListOf<ChatMessage>()
                if (userText.isNotBlank()) {
                    additions += ChatMessage(
                        id = idCounter.incrementAndGet(),
                        isUser = true,
                        text = userText,
                        isVoice = true,
                        timestampLabel = now
                    )
                }
                if (assistantText.isNotBlank()) {
                    additions += ChatMessage(
                        id = idCounter.incrementAndGet(),
                        isUser = false,
                        text = assistantText,
                        isVoice = true,
                        timestampLabel = now
                    )
                }
                state.copy(messages = state.messages + additions)
            }
        }

        override fun onAudioChunkSent(totalSent: Long) {
            pendingChunksSent = totalSent
            maybeFlushTelemetryToUi()
        }

        override fun onAudioChunkReceived(totalReceived: Long, mimeType: String, sampleRateHz: Int) {
            pendingChunksReceived = totalReceived
            maybeFlushTelemetryToUi(mimeType = mimeType, sampleRateHz = sampleRateHz)
        }

        override fun onActionFeedback(feedback: DeviceActionFeedback, requiresContactsPermission: Boolean) {
            _uiState.update { state ->
                state.copy(
                    actionFeedback = feedback,
                    needsContactsPermission = state.needsContactsPermission || requiresContactsPermission
                )
            }
            feedbackDismissJob?.cancel()
            feedbackDismissJob = viewModelScope.launch {
                delay(5_500L)
                _uiState.update { state ->
                    if (state.actionFeedback?.timestampMs == feedback.timestampMs) {
                        state.copy(actionFeedback = null)
                    } else {
                        state
                    }
                }
            }
        }

        override fun onLog(stage: String, detail: String, severity: LogSeverity) {
            appendLog(stage, detail, severity)
        }
    }

    private val liveManager = ArushiLiveManager(
        audioPipeline = audioPipeline,
        actionHandler = deviceActionHandler,
        callbacks = liveCallbacks
    )

    private val voiceEngine = YuhabaVoiceEngine(
        context = application.applicationContext,
        audioPipeline = audioPipeline,
        directClient = liveManager.directApiClient,
        onLog = { stage, detail, severity -> appendLog(stage, detail, severity) },
        onVoiceSourceChanged = { source ->
            _uiState.update { state ->
                state.copy(telemetry = state.telemetry.copy(activeVoiceSource = source))
            }
        },
        onFallbackUtteranceFinished = {
            scheduleResumeSmartListeningIfActive()
        },
        onVolumeWarning = { warning ->
            _uiState.update { state -> state.copy(errorMessage = warning) }
        }
    )

    /**
     * Dedicated high-frequency audio level flows kept OUT of ArushiUiState so root UI never lags.
     */
    val micLevelFlow: StateFlow<Float> = audioPipeline.micLevel

    val mouthAmplitudeFlow: StateFlow<Float> = combine(
        audioPipeline.outputAudioLevel,
        voiceEngine.fallbackSpeechLevel,
        _simulatedSpeechLevel
    ) { pcmOut, ttsOut, simOut ->
        maxOf(pcmOut, ttsOut, simOut).coerceIn(0f, 1f)
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), 0f)

    init {
        observeLowFrequencyAudioState()
    }

    private fun maybeFlushTelemetryToUi(mimeType: String? = null, sampleRateHz: Int? = null) {
        val now = SystemClock.elapsedRealtime()
        if (now - lastTelemetryPushMs < TELEMETRY_UI_THROTTLE_MS) return
        lastTelemetryPushMs = now
        _uiState.update { state ->
            state.copy(
                telemetry = state.telemetry.copy(
                    chunksSent = pendingChunksSent,
                    chunksReceived = pendingChunksReceived,
                    outputMimeType = mimeType ?: state.telemetry.outputMimeType,
                    outputSampleRateHz = sampleRateHz ?: state.telemetry.outputSampleRateHz
                )
            )
        }
    }

    private fun observeLowFrequencyAudioState() {
        viewModelScope.launch {
            var wasPlayingPcm = false
            audioPipeline.isPlayingAudio.collect { playing ->
                val justFinishedPcm = wasPlayingPcm && !playing
                wasPlayingPcm = playing
                _uiState.update { state ->
                    val nextAssistantState = when {
                        state.isSpeakerTesting -> state.assistantState
                        playing -> AssistantState.SPEAKING
                        state.isTtsSpeaking -> AssistantState.SPEAKING
                        state.assistantState == AssistantState.THINKING -> AssistantState.THINKING
                        state.isSessionActive && state.assistantState == AssistantState.SPEAKING -> AssistantState.LISTENING
                        !state.isSessionActive && state.assistantState == AssistantState.SPEAKING -> AssistantState.IDLE
                        else -> state.assistantState
                    }
                    state.copy(
                        assistantState = nextAssistantState,
                        isSpeakerTesting = if (!playing) false else state.isSpeakerTesting
                    )
                }
                if (justFinishedPcm && !_uiState.value.isSpeakerTesting) {
                    scheduleResumeSmartListeningIfActive()
                }
            }
        }
        viewModelScope.launch {
            voiceEngine.isFallbackSpeaking.collect { speaking ->
                _uiState.update { state ->
                    val nextState = when {
                        speaking -> AssistantState.SPEAKING
                        state.assistantState == AssistantState.THINKING -> AssistantState.THINKING
                        state.isSessionActive && state.assistantState == AssistantState.SPEAKING -> AssistantState.LISTENING
                        !state.isSessionActive && state.assistantState == AssistantState.SPEAKING -> AssistantState.IDLE
                        else -> state.assistantState
                    }
                    state.copy(isTtsSpeaking = speaking, assistantState = nextState)
                }
            }
        }
        viewModelScope.launch {
            audioPipeline.audioTrackStateLabel.collect { trackState ->
                _uiState.update { state ->
                    state.copy(telemetry = state.telemetry.copy(audioTrackState = trackState))
                }
            }
        }
        viewModelScope.launch {
            audioPipeline.chunksPlayed.collect { played ->
                val now = SystemClock.elapsedRealtime()
                if (played <= 2L || now - lastTelemetryPushMs >= TELEMETRY_UI_THROTTLE_MS) {
                    lastTelemetryPushMs = now
                    _uiState.update { state ->
                        state.copy(telemetry = state.telemetry.copy(chunksPlayed = played))
                    }
                }
            }
        }
    }

    fun selectSection(section: YhwachSection) {
        _uiState.update { it.copy(currentSection = section) }
    }

    fun updateInputDraft(text: String) {
        _uiState.update { it.copy(inputDraft = text) }
    }

    fun dismissError() {
        _uiState.update { state ->
            state.copy(
                errorMessage = null,
                assistantState = if (state.assistantState == AssistantState.ERROR) {
                    if (state.isSessionActive) AssistantState.LISTENING else AssistantState.IDLE
                } else {
                    state.assistantState
                }
            )
        }
    }

    fun runOfflineAnimationTest() {
        if (_uiState.value.isTestingAnimation) {
            animationTestJob?.cancel()
            _simulatedSpeechLevel.value = 0f
            _uiState.update { it.copy(isTestingAnimation = false) }
            return
        }

        audioPipeline.prepareOutputPipeline(AudioPipelineManager.DEFAULT_OUTPUT_SAMPLE_RATE_HZ)

        animationTestJob?.cancel()
        animationTestJob = viewModelScope.launch {
            appendLog("Test Animation", "Running 3-second offline speech amplitude & eyelash blink simulation", LogSeverity.INFO)
            _uiState.update { state ->
                state.copy(
                    isTestingAnimation = true,
                    animationTestBlinkPulse = state.animationTestBlinkPulse + 1
                )
            }
            try {
                val startMs = SystemClock.elapsedRealtime()
                var secondBlinkTriggered = false
                while (isActive) {
                    val elapsed = SystemClock.elapsedRealtime() - startMs
                    if (elapsed >= ANIMATION_TEST_DURATION_MS) break

                    if (!secondBlinkTriggered && elapsed >= 1_700L) {
                        secondBlinkTriggered = true
                        _uiState.update { it.copy(animationTestBlinkPulse = it.animationTestBlinkPulse + 1) }
                    }

                    val t = elapsed / 1000.0
                    val pauseEnvelope = if (t in 1.35..1.60) 0.12 else 1.0
                    val fadeEnvelope = when {
                        t < 0.15 -> t / 0.15
                        t > 2.75 -> ((3.0 - t) / 0.25).coerceAtLeast(0.0)
                        else -> 1.0
                    }
                    val syllableWave =
                        0.45 * abs(sin(2.0 * PI * 2.1 * t)) +
                            0.35 * abs(sin(2.0 * PI * 4.7 * t + 0.6)) +
                            0.20 * abs(sin(2.0 * PI * 7.3 * t + 1.4))
                    val amplitude = (syllableWave * pauseEnvelope * fadeEnvelope).toFloat().coerceIn(0f, 1f)

                    _simulatedSpeechLevel.value = amplitude
                    delay(32L)
                }
            } finally {
                _simulatedSpeechLevel.value = 0f
                _uiState.update { it.copy(isTestingAnimation = false) }
            }
        }
    }

    fun testYhwachVoice() {
        if (_uiState.value.assistantState == AssistantState.SPEAKING) {
            interruptYhwach()
            return
        }
        animationTestJob?.cancel()
        _simulatedSpeechLevel.value = 0f
        audioPipeline.prepareOutputPipeline(AudioPipelineManager.DEFAULT_OUTPUT_SAMPLE_RATE_HZ)

        val sampleLine = "मैं य्हवाच हूँ, सर्वशक्तिमान। बोलो, तुम्हारा क्या आदेश है?"
        _uiState.update { state ->
            state.copy(
                isTestingAnimation = false,
                errorMessage = null,
                liveCaption = sampleLine
            )
        }
        appendLog("Test Voice", "Playing Yhwach deep Bleach voice sample", LogSeverity.INFO)
        voiceEngine.speakReply(sampleLine, _uiState.value.apiConfig)
    }

    fun updateApiMode(mode: GeminiApiMode) {
        val updated = _uiState.value.apiConfig.copy(mode = mode)
        apiPrefs.save(updated)
        _uiState.update { state ->
            state.copy(
                apiConfig = updated,
                apiKeyTestState = ApiKeyTestState.Idle,
                errorMessage = null,
                telemetry = state.telemetry.copy(activeProvider = providerDisplayName(mode))
            )
        }
    }

    fun updateVoiceMode(voiceMode: VoiceEngineMode) {
        val updated = _uiState.value.apiConfig.copy(voiceMode = voiceMode)
        apiPrefs.save(updated)
        val wasActive = _uiState.value.isSessionActive
        if (wasActive) stopLiveSession()
        _uiState.update { state ->
            state.copy(
                apiConfig = updated,
                errorMessage = null,
                telemetry = state.telemetry.copy(
                    activeModel = if (voiceMode == VoiceEngineMode.SMART_VOICE_FAST) updated.textModel else updated.liveModel
                )
            )
        }
    }

    fun saveCustomApiKey(rawKey: String) {
        val cleanKey = rawKey.trim()
        val updated = _uiState.value.apiConfig.copy(
            customApiKey = cleanKey,
            mode = if (cleanKey.isNotEmpty()) GeminiApiMode.CUSTOM_GEMINI_API_KEY else GeminiApiMode.FIREBASE_AI_BUILTIN
        )
        apiPrefs.save(updated)
        _uiState.update { state ->
            state.copy(
                apiConfig = updated,
                errorMessage = null,
                apiKeyTestState = if (cleanKey.isNotEmpty()) {
                    ApiKeyTestState.Success("Custom Gemini API key saved on device.")
                } else {
                    ApiKeyTestState.Idle
                },
                telemetry = state.telemetry.copy(activeProvider = providerDisplayName(updated.mode))
            )
        }
    }

    fun clearCustomApiKey() {
        apiPrefs.clearCustomKey()
        val updated = _uiState.value.apiConfig.copy(customApiKey = "", mode = GeminiApiMode.FIREBASE_AI_BUILTIN)
        _uiState.update { state ->
            state.copy(
                apiConfig = updated,
                apiKeyTestState = ApiKeyTestState.Idle,
                errorMessage = null,
                telemetry = state.telemetry.copy(activeProvider = providerDisplayName(updated.mode))
            )
        }
    }

    fun selectLiveModel(model: String) {
        val updated = _uiState.value.apiConfig.copy(liveModel = model)
        apiPrefs.save(updated)
        _uiState.update { state ->
            state.copy(apiConfig = updated, telemetry = state.telemetry.copy(activeModel = model))
        }
    }

    fun selectTextModel(model: String) {
        val updated = _uiState.value.apiConfig.copy(textModel = model)
        apiPrefs.save(updated)
        _uiState.update { state ->
            state.copy(apiConfig = updated, telemetry = state.telemetry.copy(activeModel = model))
        }
    }

    fun selectVoiceName(voice: String) {
        val updated = _uiState.value.apiConfig.copy(voiceName = voice)
        apiPrefs.save(updated)
        _uiState.update { state ->
            state.copy(apiConfig = updated, telemetry = state.telemetry.copy(activeVoiceSource = "Deep Voice ($voice)"))
        }
    }

    fun testCustomApiKey(candidateKey: String) {
        val keyToTest = candidateKey.trim().ifEmpty { _uiState.value.apiConfig.customApiKey.trim() }
        keyTestJob?.cancel()
        _uiState.update { it.copy(apiKeyTestState = ApiKeyTestState.Testing) }
        keyTestJob = viewModelScope.launch {
            val result = liveManager.verifyCustomApiKey(keyToTest)
            result.fold(
                onSuccess = { msg -> _uiState.update { it.copy(apiKeyTestState = ApiKeyTestState.Success(msg)) } },
                onFailure = { err -> _uiState.update { it.copy(apiKeyTestState = ApiKeyTestState.Failure(err.localizedMessage ?: "Verification failed")) } }
            )
        }
    }

    fun sendTypedMessage(explicitText: String? = null, openChatAfterSend: Boolean = false) {
        val text = (explicitText ?: _uiState.value.inputDraft).trim()
        if (text.isEmpty() || _uiState.value.isSendingText) return

        audioPipeline.prepareOutputPipeline(AudioPipelineManager.DEFAULT_OUTPUT_SAMPLE_RATE_HZ)
        voiceEngine.stop()

        val now = chatTimeFormat.format(Date())
        val userMsg = ChatMessage(
            id = idCounter.incrementAndGet(),
            isUser = true,
            text = text,
            isVoice = false,
            timestampLabel = now
        )

        val historySnapshot = _uiState.value.messages
        val configSnapshot = _uiState.value.apiConfig
        _uiState.update { state ->
            state.copy(
                inputDraft = if (explicitText == null) "" else state.inputDraft,
                errorMessage = null,
                messages = state.messages + userMsg,
                currentSection = if (openChatAfterSend) YhwachSection.CHAT else state.currentSection
            )
        }

        textJob?.cancel()
        textJob = viewModelScope.launch {
            if (_uiState.value.isSessionActive && configSnapshot.voiceMode == VoiceEngineMode.GEMINI_LIVE_STREAM) {
                val sent = liveManager.sendTextToLiveSession(text)
                if (sent) return@launch
            }

            val replyId = idCounter.incrementAndGet()
            _uiState.update { it.copy(isSendingText = true) }
            try {
                val finalReply = liveManager.streamTextReply(
                    config = configSnapshot,
                    history = historySnapshot,
                    userMessage = text,
                    onDelta = { partial ->
                        upsertAssistantMessage(replyId, partial, isVoice = false)
                    }
                )
                if (finalReply.isBlank()) {
                    _uiState.update { it.copy(errorMessage = "Gemini returned an empty response. Please try again.") }
                } else {
                    upsertAssistantMessage(replyId, finalReply, isVoice = false)
                    voiceEngine.speakReply(finalReply, configSnapshot)
                }
            } catch (e: TimeoutCancellationException) {
                Log.e(TAG, "Text generation timed out", e)
                appendLog("Chat Timeout", "Gemini request timed out", LogSeverity.ERROR)
                _uiState.update { it.copy(errorMessage = "Gemini API request timed out. Check your internet connection and try again.") }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.e(TAG, "Text generation failed", e)
                val friendlyError = formatFriendlyApiError(e, configSnapshot)
                appendLog("Chat Error", friendlyError, LogSeverity.ERROR)
                _uiState.update { it.copy(errorMessage = friendlyError) }
            } finally {
                _uiState.update { it.copy(isSendingText = false) }
            }
        }
    }

    private fun upsertAssistantMessage(replyId: Long, text: String, isVoice: Boolean) {
        _uiState.update { state ->
            val existingIndex = state.messages.indexOfFirst { it.id == replyId }
            val updatedList = if (existingIndex >= 0) {
                state.messages.toMutableList().apply {
                    this[existingIndex] = this[existingIndex].copy(text = text)
                }
            } else {
                state.messages + ChatMessage(
                    id = replyId,
                    isUser = false,
                    text = text,
                    isVoice = isVoice,
                    timestampLabel = chatTimeFormat.format(Date())
                )
            }
            state.copy(messages = updatedList, liveCaption = text, errorMessage = null)
        }
    }

    private fun formatFriendlyApiError(e: Exception, config: GeminiApiConfig): String {
        val raw = e.localizedMessage?.trim().orEmpty()
        return when {
            raw.contains("Unable to resolve host", ignoreCase = true) ||
                raw.contains("UnknownHostException", ignoreCase = true) ||
                raw.contains("Failed to connect", ignoreCase = true) ->
                "Network error: Unable to reach Gemini servers. Check your internet connection."
            raw.contains("403", ignoreCase = true) || raw.contains("App Check", ignoreCase = true) ->
                "Gemini authorization error (403): $raw"
            raw.contains("API key", ignoreCase = true) ->
                "Invalid Gemini API key. Open Settings to verify your key or switch to Built-in Firebase AI."
            raw.isNotEmpty() ->
                "API Error (${providerDisplayName(config.mode)}): $raw"
            else ->
                "Failed to get a response from Gemini API. Please try again."
        }
    }

    fun addTask(title: String) {
        val clean = title.trim()
        if (clean.isEmpty()) return
        val newTask = TaskItem(id = idCounter.incrementAndGet(), title = clean)
        _uiState.update { it.copy(tasks = listOf(newTask) + it.tasks) }
    }

    fun toggleTask(id: Long) {
        _uiState.update { state ->
            state.copy(tasks = state.tasks.map { if (it.id == id) it.copy(isCompleted = !it.isCompleted) else it })
        }
    }

    fun deleteTask(id: Long) {
        _uiState.update { state -> state.copy(tasks = state.tasks.filterNot { it.id == id }) }
    }

    fun onMicPermissionDenied() {
        _uiState.update {
            it.copy(
                assistantState = AssistantState.ERROR,
                errorMessage = "Microphone permission is required so Yhwach can hear your voice."
            )
        }
    }

    fun onContactsPermissionResult(granted: Boolean) {
        _uiState.update {
            it.copy(
                needsContactsPermission = !granted,
                actionFeedback = DeviceActionFeedback(
                    toolName = "contacts",
                    summary = if (granted) "Contacts access enabled — try calling again." else "Contacts permission not granted",
                    success = granted
                )
            )
        }
    }

    fun startLiveSession() {
        if (_uiState.value.assistantState == AssistantState.CONNECTING) return
        audioPipeline.prepareOutputPipeline(AudioPipelineManager.DEFAULT_OUTPUT_SAMPLE_RATE_HZ)
        voiceEngine.stop()
        audioPipeline.interruptPlayback()
        resumeListeningJob?.cancel()
        smartVoiceTurnJob?.cancel()

        val activeConfig = _uiState.value.apiConfig
        audioPipeline.setMuted(false)

        if (activeConfig.voiceMode == VoiceEngineMode.SMART_VOICE_FAST) {
            startSmartVoiceSession(activeConfig)
            return
        }

        _uiState.update {
            it.copy(
                assistantState = AssistantState.CONNECTING,
                errorMessage = null,
                liveCaption = "",
                isMicMuted = false,
                isSpeechDetected = false
            )
        }

        sessionJob?.cancel()
        sessionJob = viewModelScope.launch {
            try {
                liveManager.startLiveStreamSession(activeConfig)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                _uiState.update {
                    it.copy(
                        assistantState = AssistantState.ERROR,
                        isSessionActive = false,
                        errorMessage = e.localizedMessage ?: "Failed to start Gemini Live session."
                    )
                }
            }
        }
    }

    private fun startSmartVoiceSession(config: GeminiApiConfig) {
        _uiState.update { state ->
            state.copy(
                isSessionActive = true,
                assistantState = AssistantState.LISTENING,
                isMicMuted = false,
                isSpeechDetected = false,
                errorMessage = null,
                telemetry = state.telemetry.copy(
                    activeModel = "gemini-3.5-flash-lite",
                    activeProvider = "${providerDisplayName(config.mode)} (Fast Voice)"
                )
            )
        }
        startSmartVoiceListeningTurn()
    }

    private fun startSmartVoiceListeningTurn() {
        if (!_uiState.value.isSessionActive) return
        if (_uiState.value.apiConfig.voiceMode != VoiceEngineMode.SMART_VOICE_FAST) return

        _uiState.update {
            it.copy(
                assistantState = AssistantState.LISTENING,
                isSpeechDetected = false
            )
        }

        val started = audioPipeline.startUtteranceCapture(
            onSpeechDetectedChanged = { detected ->
                _uiState.update { state ->
                    if (state.isSpeechDetected == detected) state else state.copy(isSpeechDetected = detected)
                }
            },
            onUtteranceCaptured = { wavBytes ->
                processCapturedVoiceUtterance(wavBytes)
            },
            onCaptureError = { err ->
                _uiState.update {
                    it.copy(
                        assistantState = AssistantState.ERROR,
                        isSessionActive = false,
                        isSpeechDetected = false,
                        errorMessage = err
                    )
                }
            }
        )

        if (!started) {
            _uiState.update {
                it.copy(
                    assistantState = AssistantState.ERROR,
                    isSessionActive = false,
                    isSpeechDetected = false,
                    errorMessage = "Unable to open microphone. Check microphone permission and try again."
                )
            }
        }
    }

    /**
     * Allows the user to tap "Send Now" while speaking to send their recorded audio immediately
     * without waiting for silence detection (helpful in noisy environments).
     */
    fun flushVoiceCaptureNow() {
        if (_uiState.value.isSessionActive && _uiState.value.assistantState == AssistantState.LISTENING) {
            audioPipeline.flushCurrentUtteranceNow()
        }
    }

    private fun processCapturedVoiceUtterance(wavBytes: ByteArray) {
        smartVoiceTurnJob?.cancel()
        smartVoiceTurnJob = viewModelScope.launch {
            val configSnapshot = _uiState.value.apiConfig
            val historySnapshot = _uiState.value.messages
            val now = chatTimeFormat.format(Date())

            val userVoicePlaceholder = ChatMessage(
                id = idCounter.incrementAndGet(),
                isUser = true,
                text = "Voice message",
                isVoice = true,
                timestampLabel = now
            )
            val replyId = idCounter.incrementAndGet()

            _uiState.update { state ->
                state.copy(
                    assistantState = AssistantState.THINKING,
                    isSpeechDetected = false,
                    errorMessage = null,
                    messages = state.messages + userVoicePlaceholder
                )
            }

            try {
                val reply = liveManager.sendVoiceAudioTurn(
                    config = configSnapshot,
                    history = historySnapshot,
                    wavBytes = wavBytes,
                    onDelta = { partial ->
                        upsertAssistantMessage(replyId, partial, isVoice = true)
                    }
                )

                if (reply.isBlank()) {
                    _uiState.update { state ->
                        state.copy(
                            assistantState = if (state.isSessionActive) AssistantState.LISTENING else AssistantState.IDLE,
                            errorMessage = "Could not hear clear speech. Please speak clearly and try again."
                        )
                    }
                    scheduleResumeSmartListeningIfActive(delayMs = 450L)
                } else {
                    upsertAssistantMessage(replyId, reply, isVoice = true)
                    _uiState.update { it.copy(assistantState = AssistantState.SPEAKING) }
                    voiceEngine.speakReply(reply, configSnapshot)
                }
            } catch (e: TimeoutCancellationException) {
                Log.e(TAG, "Smart voice turn timed out", e)
                appendLog("Voice Timeout", "Gemini voice request timed out", LogSeverity.ERROR)
                _uiState.update { state ->
                    state.copy(
                        assistantState = if (state.isSessionActive) AssistantState.LISTENING else AssistantState.IDLE,
                        errorMessage = "Voice request timed out. Check your internet connection and speak again."
                    )
                }
                scheduleResumeSmartListeningIfActive(delayMs = 600L)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.e(TAG, "Smart voice turn failed", e)
                val friendlyError = formatFriendlyApiError(e, configSnapshot)
                appendLog("Voice Error", friendlyError, LogSeverity.ERROR)
                _uiState.update { state ->
                    state.copy(
                        assistantState = if (state.isSessionActive) AssistantState.LISTENING else AssistantState.ERROR,
                        errorMessage = friendlyError
                    )
                }
                scheduleResumeSmartListeningIfActive(delayMs = 1_200L)
            }
        }
    }

    private fun scheduleResumeSmartListeningIfActive(delayMs: Long = 280L) {
        val state = _uiState.value
        if (!state.isSessionActive || state.apiConfig.voiceMode != VoiceEngineMode.SMART_VOICE_FAST) return

        resumeListeningJob?.cancel()
        resumeListeningJob = viewModelScope.launch {
            delay(delayMs)
            val latest = _uiState.value
            if (latest.isSessionActive &&
                latest.apiConfig.voiceMode == VoiceEngineMode.SMART_VOICE_FAST &&
                !latest.isTtsSpeaking &&
                !audioPipeline.isPlayingAudio.value &&
                latest.assistantState != AssistantState.THINKING
            ) {
                startSmartVoiceListeningTurn()
            }
        }
    }

    fun stopLiveSession() {
        resumeListeningJob?.cancel()
        smartVoiceTurnJob?.cancel()
        voiceEngine.stop()
        audioPipeline.stopMicrophoneCapture()
        audioPipeline.interruptPlayback()
        sessionJob?.cancel()
        sessionJob = viewModelScope.launch {
            liveManager.stopSession(notifyDisconnect = true, reason = null)
        }
    }

    fun toggleMute() {
        val nextMuted = !_uiState.value.isMicMuted
        audioPipeline.setMuted(nextMuted)
        _uiState.update { it.copy(isMicMuted = nextMuted) }
    }

    fun interruptYhwach() {
        resumeListeningJob?.cancel()
        voiceEngine.stop()
        audioPipeline.interruptPlayback()
        val isSmartActive = _uiState.value.isSessionActive &&
            _uiState.value.apiConfig.voiceMode == VoiceEngineMode.SMART_VOICE_FAST
        _uiState.update { state ->
            state.copy(
                assistantState = if (state.isSessionActive) AssistantState.LISTENING else AssistantState.IDLE,
                liveCaption = ""
            )
        }
        if (isSmartActive) {
            scheduleResumeSmartListeningIfActive(delayMs = 150L)
        }
    }

    fun runSpeakerDiagnosticTest() {
        audioPipeline.prepareOutputPipeline(AudioPipelineManager.DEFAULT_OUTPUT_SAMPLE_RATE_HZ)
        _uiState.update { it.copy(isSpeakerTesting = true) }
        audioPipeline.playDiagnosticTone()
    }

    fun clearDiagnosticLogs() {
        _uiState.update { it.copy(diagnosticLogs = emptyList()) }
    }

    private fun providerDisplayName(mode: GeminiApiMode): String = when (mode) {
        GeminiApiMode.FIREBASE_AI_BUILTIN -> "Firebase AI Logic (Built-in)"
        GeminiApiMode.CUSTOM_GEMINI_API_KEY -> "Custom Gemini API Key"
    }

    private fun appendLog(stage: String, detail: String, severity: LogSeverity) {
        val entry = AudioPipelineLog(
            timestamp = timeFormat.format(Date()),
            stage = stage,
            detail = detail,
            severity = severity
        )
        _uiState.update { state ->
            state.copy(diagnosticLogs = (listOf(entry) + state.diagnosticLogs).take(MAX_LOG_ENTRIES))
        }
    }

    override fun onCleared() {
        super.onCleared()
        animationTestJob?.cancel()
        resumeListeningJob?.cancel()
        smartVoiceTurnJob?.cancel()
        voiceEngine.release()
        audioPipeline.releaseAll()
    }
}
