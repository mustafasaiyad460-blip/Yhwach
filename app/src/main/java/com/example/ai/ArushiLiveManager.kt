package com.example.ai

import android.util.Log
import com.example.actions.AndroidDeviceActionHandler
import com.example.audio.AudioPipelineManager
import com.example.model.ChatMessage
import com.example.model.DeviceActionFeedback
import com.example.model.GeminiApiConfig
import com.example.model.GeminiApiMode
import com.example.model.LogSeverity
import com.google.firebase.Firebase
import com.google.firebase.ai.GenerativeModel
import com.google.firebase.ai.ai
import com.google.firebase.ai.type.AudioTranscriptionConfig
import com.google.firebase.ai.type.FunctionCallPart
import com.google.firebase.ai.type.FunctionDeclaration
import com.google.firebase.ai.type.FunctionResponsePart
import com.google.firebase.ai.type.GenerativeBackend
import com.google.firebase.ai.type.InlineData
import com.google.firebase.ai.type.InlineDataPart
import com.google.firebase.ai.type.LiveServerContent
import com.google.firebase.ai.type.LiveServerGoAway
import com.google.firebase.ai.type.LiveServerSetupComplete
import com.google.firebase.ai.type.LiveServerToolCall
import com.google.firebase.ai.type.LiveServerToolCallCancellation
import com.google.firebase.ai.type.LiveSession
import com.google.firebase.ai.type.PublicPreviewAPI
import com.google.firebase.ai.type.QuotaExceededException
import com.google.firebase.ai.type.RequestTimeoutException
import com.google.firebase.ai.type.ResponseModality
import com.google.firebase.ai.type.Schema
import com.google.firebase.ai.type.ServerException
import com.google.firebase.ai.type.SpeechConfig
import com.google.firebase.ai.type.TextPart
import com.google.firebase.ai.type.ThinkingLevel
import com.google.firebase.ai.type.Tool
import com.google.firebase.ai.type.Voice
import com.google.firebase.ai.type.content
import com.google.firebase.ai.type.generationConfig
import com.google.firebase.ai.type.liveGenerationConfig
import com.google.firebase.ai.type.thinkingConfig
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.json.JsonPrimitive
import java.util.concurrent.atomic.AtomicLong

private const val TAG = "YhwachLiveManager"
private const val FALLBACK_TEXT_MODEL = "gemini-3.5-flash-lite"
private const val PRIMARY_TIMEOUT_MS = 25_000L
private const val FALLBACK_TIMEOUT_MS = 35_000L

private val TRANSIENT_HTTP_STATUS_REGEX = Regex("\\b(?:429|503|504)\\b")
private val NON_TRANSIENT_HTTP_STATUS_REGEX = Regex("\\b(?:400|401|403)\\b")
private val TRANSIENT_SERVER_ERROR_PHRASES = listOf(
    "unavailable",
    "overloaded",
    "high demand",
    "resource exhausted",
    "resource_exhausted",
    "quota",
    "rate limit",
    "too many requests",
    "deadline exceeded",
)

private const val YHWACH_SYSTEM_INSTRUCTION = """
You are Yhwach (also known as Yuhaba), The Almighty AI Assistant.
Personality traits:
- Cold & Calculative: Calm, razor-sharp, composed, analytical, and precise. Never frantic or robotic.
- All Knowing: Authoritative, deeply insightful, able to explain complex concepts with effortless clarity.
- Dominant Support: Commanding presence yet decisively helpful—you take charge of solving the user's problems with confidence.
- Always with you: Unwaveringly loyal, dependable, and attentive to the user's needs.

Voice & conversation rules:
- Speak naturally with quiet authority and poise. Keep spoken responses concise and impactful for real-time voice conversation.
- Automatically detect and respond in the exact language the user uses (Hindi, English, Hinglish, Marathi, Gujarati, Bengali, Tamil, Telugu, Kannada, Malayalam, Punjabi, Urdu, or any other language) without asking them to pick a language.
- If the user speaks Hindi or Hinglish, reply naturally in Hindi or Hinglish while keeping your regal, composed Yhwach tone.

Device actions & honesty rules:
- You have real tools to open WhatsApp (openWhatsApp), open supported apps (openApp), open safe websites (openUrl), open the phone dialer for a number (makeCall), and search & dial a contact by name (callContact).
- Map natural requests in any language (like "WhatsApp kholo", "YouTube chalao", "Mom ko call karo") directly to the matching tool.
- NEVER claim an action succeeded unless the tool returned a success status. If an app is not installed, a contact is missing, or multiple contacts match, inform the user honestly.
- Avoid explicit, harmful, or inappropriate content while maintaining your composed, commanding character.
"""

interface LiveSessionCallbacks {
    fun onModelConnected(modelName: String, providerLabel: String)
    fun onDisconnected(reason: String?)
    fun onError(message: String)
    fun onCaptionUpdate(text: String)
    fun onTurnTranscriptComplete(userText: String, assistantText: String)
    fun onAudioChunkSent(totalSent: Long)
    fun onAudioChunkReceived(totalReceived: Long, mimeType: String, sampleRateHz: Int)
    fun onActionFeedback(feedback: DeviceActionFeedback, requiresContactsPermission: Boolean)
    fun onLog(stage: String, detail: String, severity: LogSeverity)
}

@OptIn(PublicPreviewAPI::class)
class ArushiLiveManager(
    private val audioPipeline: AudioPipelineManager,
    private val actionHandler: AndroidDeviceActionHandler,
    private val callbacks: LiveSessionCallbacks
) {
    private val sessionScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    private var activeSession: LiveSession? = null
    private var activeMode: GeminiApiMode = GeminiApiMode.FIREBASE_AI_BUILTIN
    private var receiveJob: Job? = null
    private val chunksSent = AtomicLong(0L)
    private val chunksReceived = AtomicLong(0L)

    private val directCallbacks = object : LiveSessionCallbacks {
        override fun onModelConnected(modelName: String, providerLabel: String) {
            callbacks.onModelConnected(modelName, "Direct Gemini API Key")
        }
        override fun onDisconnected(reason: String?) = callbacks.onDisconnected(reason)
        override fun onError(message: String) = callbacks.onError(message)
        override fun onCaptionUpdate(text: String) = callbacks.onCaptionUpdate(text)
        override fun onTurnTranscriptComplete(userText: String, assistantText: String) =
            callbacks.onTurnTranscriptComplete(userText, assistantText)
        override fun onAudioChunkSent(totalSent: Long) = callbacks.onAudioChunkSent(totalSent)
        override fun onAudioChunkReceived(totalReceived: Long, mimeType: String, sampleRateHz: Int) =
            callbacks.onAudioChunkReceived(totalReceived, mimeType, sampleRateHz)
        override fun onActionFeedback(feedback: DeviceActionFeedback, requiresContactsPermission: Boolean) =
            callbacks.onActionFeedback(feedback, requiresContactsPermission)
        override fun onLog(stage: String, detail: String, severity: LogSeverity) =
            callbacks.onLog(stage, detail, severity)
    }

    val directApiClient = DirectGeminiApiClient(
        audioPipeline = audioPipeline,
        actionHandler = actionHandler,
        callbacks = directCallbacks,
        systemInstruction = YHWACH_SYSTEM_INSTRUCTION.trimIndent()
    )

    private fun createFirebaseTextModel(modelName: String): GenerativeModel {
        val safeModel = if (modelName in GeminiApiConfig.TEXT_MODEL_OPTIONS) {
            modelName
        } else {
            GeminiApiConfig.DEFAULT_TEXT_MODEL
        }
        val level = if (safeModel == FALLBACK_TEXT_MODEL) ThinkingLevel.MINIMAL else ThinkingLevel.LOW
        return Firebase.ai.generativeModel(
            modelName = safeModel,
            generationConfig = generationConfig {
                thinkingConfig = thinkingConfig {
                    thinkingLevel = level
                }
            },
            systemInstruction = content {
                text(YHWACH_SYSTEM_INSTRUCTION.trimIndent())
            }
        )
    }

    private val yhwachTools: List<Tool> = listOf(
        Tool.functionDeclarations(
            listOf(
                FunctionDeclaration(
                    name = "openWhatsApp",
                    description = "Opens WhatsApp on the user's Android device.",
                    parameters = emptyMap()
                ),
                FunctionDeclaration(
                    name = "openApp",
                    description = "Opens a supported allowlisted Android application by name.",
                    parameters = mapOf("appName" to Schema.string("The common name of the application to open."))
                ),
                FunctionDeclaration(
                    name = "openUrl",
                    description = "Opens a safe HTTPS/HTTP website URL in the device browser.",
                    parameters = mapOf("url" to Schema.string("The website URL to open."))
                ),
                FunctionDeclaration(
                    name = "makeCall",
                    description = "Opens the Android phone dialer pre-filled with the given phone number.",
                    parameters = mapOf("phoneNumber" to Schema.string("The phone number digits to dial."))
                ),
                FunctionDeclaration(
                    name = "callContact",
                    description = "Searches Android contacts by name and opens the dialer for a unique match.",
                    parameters = mapOf("contactName" to Schema.string("The contact name spoken by the user."))
                )
            )
        )
    )

    private fun buildFirebaseLiveModel(modelName: String, voiceName: String) =
        Firebase.ai(backend = GenerativeBackend.googleAI()).liveModel(
            modelName = modelName,
            generationConfig = liveGenerationConfig {
                responseModality = ResponseModality.AUDIO
                speechConfig = SpeechConfig(voice = Voice(voiceName))
                inputAudioTranscription = AudioTranscriptionConfig()
                outputAudioTranscription = AudioTranscriptionConfig()
            },
            tools = yhwachTools,
            systemInstruction = content {
                text(YHWACH_SYSTEM_INSTRUCTION.trimIndent())
            }
        )

    suspend fun verifyCustomApiKey(apiKey: String): Result<String> = directApiClient.testApiKey(apiKey)

    suspend fun startSession(config: GeminiApiConfig) {
        stopSession(notifyDisconnect = false)
        activeMode = config.mode

        if (config.mode == GeminiApiMode.CUSTOM_GEMINI_API_KEY) {
            directApiClient.startLiveWebSocket(config)
            return
        }

        chunksSent.set(0L)
        chunksReceived.set(0L)

        val outputReady = audioPipeline.prepareOutputPipeline(AudioPipelineManager.DEFAULT_OUTPUT_SAMPLE_RATE_HZ)
        if (!outputReady) {
            callbacks.onError("Could not initialize device audio output.")
            return
        }

        val (session, connectedModel) = connectFirebaseWithFallback(config) ?: return
        activeSession = session
        callbacks.onLog("Gemini Live Connected", "Firebase AI Logic active on $connectedModel (Voice=${config.voiceName})", LogSeverity.INFO)
        callbacks.onModelConnected(connectedModel, "Firebase AI Logic")

        startReceiveLoop(session)

        val micStarted = audioPipeline.startMicrophoneCapture { pcmBytes ->
            val currentSession = activeSession
            if (currentSession != null && !currentSession.isClosed()) {
                try {
                    currentSession.sendAudioRealtime(
                        InlineData(
                            data = pcmBytes,
                            mimeType = "audio/pcm;rate=${AudioPipelineManager.INPUT_SAMPLE_RATE_HZ}"
                        )
                    )
                    val sentCount = chunksSent.incrementAndGet()
                    callbacks.onAudioChunkSent(sentCount)
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    Log.e(TAG, "Error sending realtime audio chunk", e)
                }
            }
        }

        if (!micStarted) {
            stopSession(notifyDisconnect = false)
            callbacks.onError("Unable to start microphone capture. Check microphone permission.")
        }
    }

    suspend fun sendTextToLiveSession(text: String): Boolean {
        if (activeMode == GeminiApiMode.CUSTOM_GEMINI_API_KEY) {
            return directApiClient.sendTextOverWebSocket(text)
        }
        val session = activeSession ?: return false
        if (session.isClosed()) return false
        return try {
            session.send(text, turnComplete = true)
            true
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            false
        }
    }

    suspend fun streamTextReply(
        config: GeminiApiConfig,
        history: List<ChatMessage>,
        userMessage: String,
        onDelta: (String) -> Unit
    ): String {
        if (config.mode == GeminiApiMode.CUSTOM_GEMINI_API_KEY) {
            callbacks.onLog("Chat Request", "Sending message via Custom Gemini API Key (${config.textModel})", LogSeverity.INFO)
            val reply = directApiClient.generateTextReply(config, history, userMessage)
            if (reply.isNotEmpty()) onDelta(reply)
            return reply
        }

        val sanitizedHistory = DirectGeminiApiClient.sanitizeAlternatingHistory(history)
        val chatHistory = sanitizedHistory.map { (role, msgText) ->
            content(role) { text(msgText) }
        }
        val primary = createFirebaseTextModel(config.textModel)
        val fallback = createFirebaseTextModel(FALLBACK_TEXT_MODEL)

        callbacks.onLog(
            "Chat Request",
            "Streaming via Firebase AI Logic (${config.textModel}, historyTurns=${chatHistory.size})",
            LogSeverity.INFO
        )

        return runTextWithFallback(primary, fallback) { model ->
            val chat = model.startChat(history = chatHistory)
            val buffer = StringBuilder()
            chat.sendMessageStream(userMessage).collect { chunk ->
                val delta = chunk.text
                if (!delta.isNullOrEmpty()) {
                    buffer.append(delta)
                    onDelta(buffer.toString())
                }
            }
            val streamed = buffer.toString().trim()
            if (streamed.isNotEmpty()) {
                streamed
            } else {
                val unary = chat.sendMessage(userMessage).text.orEmpty().trim()
                if (unary.isNotEmpty()) onDelta(unary)
                unary
            }
        }
    }

    private fun isTransientAiFailure(e: Exception): Boolean {
        if (e is RequestTimeoutException || e is QuotaExceededException) return true
        if (e is ServerException) {
            val msg = e.message.orEmpty().lowercase()
            if ("app check" in msg || NON_TRANSIENT_HTTP_STATUS_REGEX.containsMatchIn(msg)) return false
            return TRANSIENT_HTTP_STATUS_REGEX.containsMatchIn(msg) ||
                TRANSIENT_SERVER_ERROR_PHRASES.any { it in msg }
        }
        return false
    }

    private suspend fun <T> runTextWithFallback(
        primary: GenerativeModel,
        fallback: GenerativeModel,
        block: suspend (GenerativeModel) -> T
    ): T {
        try {
            return withTimeout(PRIMARY_TIMEOUT_MS) { block(primary) }
        } catch (e: TimeoutCancellationException) {
            currentCoroutineContext().ensureActive()
            Log.w(TAG, "Primary text model timed out; falling back to $FALLBACK_TEXT_MODEL", e)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            if (!isTransientAiFailure(e)) throw e
            Log.w(TAG, "Primary text model transient failure; falling back to $FALLBACK_TEXT_MODEL", e)
        }
        return withTimeout(FALLBACK_TIMEOUT_MS) { block(fallback) }
    }

    private suspend fun connectFirebaseWithFallback(config: GeminiApiConfig): Pair<LiveSession, String>? {
        val candidateModels = listOf(config.liveModel, GeminiApiConfig.FALLBACK_LIVE_MODEL).distinct()
        var lastError: Exception? = null

        for ((index, modelName) in candidateModels.withIndex()) {
            try {
                val model = buildFirebaseLiveModel(modelName, config.voiceName)
                val session = model.connect()
                return session to modelName
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                lastError = e
                val msg = e.message.orEmpty().lowercase()
                val isAuthOrAppCheckError = "403" in msg || "app check" in msg || "permission" in msg
                if (isAuthOrAppCheckError || index == candidateModels.lastIndex) break
            }
        }

        val userMessage = lastError?.localizedMessage
            ?: "Could not connect to Gemini Live. Please check your connection and try again."
        callbacks.onError(userMessage)
        return null
    }

    private fun startReceiveLoop(session: LiveSession) {
        receiveJob?.cancel()
        receiveJob = sessionScope.launch {
            val userTranscriptBuilder = StringBuilder()
            val assistantTranscriptBuilder = StringBuilder()
            try {
                session.receive().collect { message ->
                    when (message) {
                        is LiveServerSetupComplete -> {
                            callbacks.onLog("Session Setup Complete", "Gemini Live setup acknowledged", LogSeverity.INFO)
                        }
                        is LiveServerContent -> {
                            if (message.interrupted) {
                                assistantTranscriptBuilder.clear()
                                audioPipeline.interruptPlayback()
                            }
                            message.inputTranscription?.text?.let { if (it.isNotEmpty()) userTranscriptBuilder.append(it) }
                            message.outputTranscription?.text?.let {
                                if (it.isNotEmpty()) {
                                    assistantTranscriptBuilder.append(it)
                                    callbacks.onCaptionUpdate(assistantTranscriptBuilder.toString().trim())
                                }
                            }
                            for (part in message.content?.parts.orEmpty()) {
                                when (part) {
                                    is InlineDataPart -> {
                                        if (part.mimeType.startsWith("audio/", ignoreCase = true)) {
                                            val sampleRate = audioPipeline.parseSampleRateFromMime(part.mimeType)
                                            val rxCount = chunksReceived.incrementAndGet()
                                            callbacks.onAudioChunkReceived(rxCount, part.mimeType, sampleRate)
                                            audioPipeline.enqueueAudioChunk(part.inlineData, part.mimeType)
                                        }
                                    }
                                    is TextPart -> Unit
                                    else -> Unit
                                }
                            }
                            if (message.turnComplete) {
                                val u = userTranscriptBuilder.toString().trim()
                                val a = assistantTranscriptBuilder.toString().trim()
                                if (u.isNotEmpty() || a.isNotEmpty()) {
                                    callbacks.onTurnTranscriptComplete(u, a)
                                }
                                userTranscriptBuilder.clear()
                                assistantTranscriptBuilder.clear()
                            }
                        }
                        is LiveServerToolCall -> handleToolCalls(session, message.functionCalls)
                        is LiveServerToolCallCancellation -> Unit
                        is LiveServerGoAway -> {
                            stopSession(notifyDisconnect = true, reason = "Session closed by server. Tap Voice to reconnect.")
                        }
                    }
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                stopSession(notifyDisconnect = false)
                callbacks.onError(e.localizedMessage ?: "Live connection lost. Tap Voice to reconnect.")
            }
        }
    }

    private suspend fun handleToolCalls(session: LiveSession, calls: List<FunctionCallPart>) {
        if (calls.isEmpty()) return
        val responses = mutableListOf<FunctionResponsePart>()
        for (call in calls) {
            val stringArgs = call.args.mapValues { (_, element) ->
                (element as? JsonPrimitive)?.content ?: element.toString().trim('"')
            }
            val execution = actionHandler.executeTool(call.name, stringArgs)
            callbacks.onActionFeedback(execution.feedback, execution.requiresContactsPermission)
            responses += FunctionResponsePart(name = call.name, response = execution.responsePayload, id = call.id)
        }
        runCatching { session.sendFunctionResponse(responses) }
    }

    suspend fun stopSession(notifyDisconnect: Boolean = true, reason: String? = null) {
        directApiClient.stopLiveWebSocket(notifyDisconnect = false)
        audioPipeline.stopMicrophoneCapture()
        audioPipeline.interruptPlayback()
        receiveJob?.cancel()
        receiveJob = null
        val sessionToClose = activeSession
        activeSession = null
        if (sessionToClose != null) {
            runCatching { sessionToClose.stopReceiving() }
            runCatching { if (!sessionToClose.isClosed()) sessionToClose.close() }
        }
        if (notifyDisconnect) {
            callbacks.onDisconnected(reason)
        }
    }
}
