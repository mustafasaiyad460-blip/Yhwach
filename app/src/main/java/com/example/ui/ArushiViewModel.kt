package com.example.ui

import android.app.Application
import android.util.Log
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.example.actions.AndroidDeviceActionHandler
import com.example.ai.ArushiLiveManager
import com.example.ai.GeminiApiPreferences
import com.example.ai.LiveSessionCallbacks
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
import com.example.model.YhwachSection
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.atomic.AtomicLong

private const val TAG = "YhwachViewModel"
private const val MAX_LOG_ENTRIES = 120

class ArushiViewModel(application: Application) : AndroidViewModel(application) {

    private val timeFormat = SimpleDateFormat("HH:mm:ss.SSS", Locale.US)
    private val chatTimeFormat = SimpleDateFormat("HH:mm", Locale.US)
    private val idCounter = AtomicLong(1L)

    private val apiPrefs = GeminiApiPreferences(application.applicationContext)
    private val initialApiConfig = apiPrefs.load()

    private val _uiState = MutableStateFlow(
        ArushiUiState(
            apiConfig = initialApiConfig,
            telemetry = com.example.model.AudioTelemetry(
                activeModel = initialApiConfig.liveModel,
                activeProvider = providerDisplayName(initialApiConfig.mode)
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
    private var keyTestJob: Job? = null
    private var feedbackDismissJob: Job? = null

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
            _uiState.update { state ->
                state.copy(telemetry = state.telemetry.copy(chunksSent = totalSent))
            }
        }

        override fun onAudioChunkReceived(totalReceived: Long, mimeType: String, sampleRateHz: Int) {
            _uiState.update { state ->
                state.copy(
                    telemetry = state.telemetry.copy(
                        chunksReceived = totalReceived,
                        outputMimeType = mimeType,
                        outputSampleRateHz = sampleRateHz
                    )
                )
            }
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
                delay(6_000L)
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

    init {
        observeAudioStreams()
    }

    private fun observeAudioStreams() {
        viewModelScope.launch {
            audioPipeline.micLevel.collect { level ->
                _uiState.update { it.copy(micLevel = level) }
            }
        }
        viewModelScope.launch {
            audioPipeline.outputAudioLevel.collect { level ->
                _uiState.update { it.copy(outputAudioLevel = level) }
            }
        }
        viewModelScope.launch {
            audioPipeline.isPlayingAudio.collect { playing ->
                _uiState.update { state ->
                    val nextAssistantState = when {
                        state.isSpeakerTesting -> state.assistantState
                        !state.isSessionActive -> state.assistantState
                        playing -> AssistantState.SPEAKING
                        state.assistantState == AssistantState.SPEAKING -> AssistantState.LISTENING
                        else -> state.assistantState
                    }
                    state.copy(
                        assistantState = nextAssistantState,
                        isSpeakerTesting = if (!playing) false else state.isSpeakerTesting
                    )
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
                _uiState.update { state ->
                    state.copy(telemetry = state.telemetry.copy(chunksPlayed = played))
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

    // --- Gemini API Options Management ---

    fun updateApiMode(mode: GeminiApiMode) {
        val updated = _uiState.value.apiConfig.copy(mode = mode)
        apiPrefs.save(updated)
        appendLog("Gemini API Option", "Switched mode to ${providerDisplayName(mode)}", LogSeverity.INFO)
        _uiState.update { state ->
            state.copy(
                apiConfig = updated,
                apiKeyTestState = ApiKeyTestState.Idle,
                telemetry = state.telemetry.copy(activeProvider = providerDisplayName(mode))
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
        appendLog("Gemini API Option", "Saved custom Gemini API key locally (length=${cleanKey.length})", LogSeverity.INFO)
        _uiState.update { state ->
            state.copy(
                apiConfig = updated,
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
        val updated = _uiState.value.apiConfig.copy(
            customApiKey = "",
            mode = GeminiApiMode.FIREBASE_AI_BUILTIN
        )
        appendLog("Gemini API Option", "Cleared custom key; reverted to Built-in Firebase AI", LogSeverity.INFO)
        _uiState.update { state ->
            state.copy(
                apiConfig = updated,
                apiKeyTestState = ApiKeyTestState.Idle,
                telemetry = state.telemetry.copy(activeProvider = providerDisplayName(updated.mode))
            )
        }
    }

    fun selectLiveModel(model: String) {
        val updated = _uiState.value.apiConfig.copy(liveModel = model)
        apiPrefs.save(updated)
        appendLog("Gemini API Option", "Live Voice model set to $model", LogSeverity.INFO)
        _uiState.update { state ->
            state.copy(
                apiConfig = updated,
                telemetry = state.telemetry.copy(activeModel = model)
            )
        }
    }

    fun selectTextModel(model: String) {
        val updated = _uiState.value.apiConfig.copy(textModel = model)
        apiPrefs.save(updated)
        appendLog("Gemini API Option", "Text Chat model set to $model", LogSeverity.INFO)
        _uiState.update { it.copy(apiConfig = updated) }
    }

    fun selectVoiceName(voice: String) {
        val updated = _uiState.value.apiConfig.copy(voiceName = voice)
        apiPrefs.save(updated)
        appendLog("Gemini API Option", "Voice persona set to $voice", LogSeverity.INFO)
        _uiState.update { it.copy(apiConfig = updated) }
    }

    fun testCustomApiKey(candidateKey: String) {
        val keyToTest = candidateKey.trim().ifEmpty { _uiState.value.apiConfig.customApiKey.trim() }
        keyTestJob?.cancel()
        _uiState.update { it.copy(apiKeyTestState = ApiKeyTestState.Testing) }
        keyTestJob = viewModelScope.launch {
            val result = liveManager.verifyCustomApiKey(keyToTest)
            result.fold(
                onSuccess = { msg ->
                    appendLog("Gemini API Test", msg, LogSeverity.INFO)
                    _uiState.update { it.copy(apiKeyTestState = ApiKeyTestState.Success(msg)) }
                },
                onFailure = { err ->
                    val errMsg = err.localizedMessage ?: "Verification failed"
                    appendLog("Gemini API Test", errMsg, LogSeverity.ERROR)
                    _uiState.update { it.copy(apiKeyTestState = ApiKeyTestState.Failure(errMsg)) }
                }
            )
        }
    }

    // --- Chat & Tasks ---

    fun sendTypedMessage(explicitText: String? = null, openChatAfterSend: Boolean = false) {
        val text = (explicitText ?: _uiState.value.inputDraft).trim()
        if (text.isEmpty() || _uiState.value.isSendingText) return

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
            if (_uiState.value.isSessionActive) {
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
                        _uiState.update { state ->
                            val existingIndex = state.messages.indexOfFirst { it.id == replyId }
                            val updatedList = if (existingIndex >= 0) {
                                state.messages.toMutableList().apply {
                                    this[existingIndex] = this[existingIndex].copy(text = partial)
                                }
                            } else {
                                state.messages + ChatMessage(
                                    id = replyId,
                                    isUser = false,
                                    text = partial,
                                    isVoice = false,
                                    timestampLabel = chatTimeFormat.format(Date())
                                )
                            }
                            state.copy(messages = updatedList, liveCaption = partial)
                        }
                    }
                )
                if (finalReply.isBlank()) {
                    _uiState.update { it.copy(errorMessage = "Yhwach returned an empty response.") }
                }
            } catch (e: TimeoutCancellationException) {
                Log.e(TAG, "Text generation timed out", e)
                _uiState.update { it.copy(errorMessage = "Request timed out. Please try again.") }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.e(TAG, "Text generation failed", e)
                appendLog("Chat Error", e.localizedMessage ?: "Failed", LogSeverity.ERROR)
                _uiState.update { it.copy(errorMessage = e.localizedMessage ?: "Failed to reach Yhwach.") }
            } finally {
                _uiState.update { it.copy(isSendingText = false) }
            }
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
            state.copy(
                tasks = state.tasks.map { task ->
                    if (task.id == id) task.copy(isCompleted = !task.isCompleted) else task
                }
            )
        }
    }

    fun deleteTask(id: Long) {
        _uiState.update { state ->
            state.copy(tasks = state.tasks.filterNot { it.id == id })
        }
    }

    fun onMicPermissionDenied() {
        appendLog("Microphone Permission", "RECORD_AUDIO denied by user", LogSeverity.ERROR)
        _uiState.update {
            it.copy(
                assistantState = AssistantState.ERROR,
                errorMessage = "Microphone permission is required so Yhwach can hear your voice."
            )
        }
    }

    fun onContactsPermissionResult(granted: Boolean) {
        appendLog(
            "Contacts Permission",
            if (granted) "READ_CONTACTS granted" else "READ_CONTACTS denied",
            if (granted) LogSeverity.TOOL else LogSeverity.ERROR
        )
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
        val activeConfig = _uiState.value.apiConfig
        appendLog(
            "Session Triggered",
            "User activated Yhwach Voice (${providerDisplayName(activeConfig.mode)}, model=${activeConfig.liveModel})",
            LogSeverity.INFO
        )
        _uiState.update {
            it.copy(
                assistantState = AssistantState.CONNECTING,
                errorMessage = null,
                liveCaption = "",
                isMicMuted = false
            )
        }
        audioPipeline.setMuted(false)

        sessionJob?.cancel()
        sessionJob = viewModelScope.launch {
            try {
                liveManager.startSession(activeConfig)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.e(TAG, "Failed starting Live session", e)
                appendLog("Session Error", e.localizedMessage ?: "Start failed", LogSeverity.ERROR)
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

    fun stopLiveSession() {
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
        audioPipeline.interruptPlayback()
        _uiState.update { state ->
            state.copy(
                assistantState = if (state.isSessionActive) AssistantState.LISTENING else AssistantState.IDLE,
                liveCaption = ""
            )
        }
    }

    fun runSpeakerDiagnosticTest() {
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
        val logText = "[$stage] $detail"
        when (severity) {
            LogSeverity.ERROR -> Log.e(TAG, logText)
            else -> Log.d(TAG, logText)
        }
        val entry = AudioPipelineLog(
            timestamp = timeFormat.format(Date()),
            stage = stage,
            detail = detail,
            severity = severity
        )
        _uiState.update { state ->
            val updated = (listOf(entry) + state.diagnosticLogs).take(MAX_LOG_ENTRIES)
            state.copy(diagnosticLogs = updated)
        }
    }

    override fun onCleared() {
        super.onCleared()
        audioPipeline.releaseAll()
    }
}
