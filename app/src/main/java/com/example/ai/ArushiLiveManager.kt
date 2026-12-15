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
You are Yhwach, The Almighty AI Assistant.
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

/**
 * Unified Gemini Live + Text engine for Yhwach.
 * Defaults to Built-in Firebase AI Logic (zero API key required), and also supports
 * direct Gemini API calls when the user chooses the Custom Gemini API Key option in Settings.
 */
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

    private val directClient = DirectGeminiApiClient(
        audioPipeline = audioPipeline,
        actionHandler = actionHandler,
        callbacks = directCallbacks,
        systemInstruction = YHWACH_SYSTEM_INSTRUCTION.trimIndent()
    )

    private fun createFirebaseTextModel(modelName: String): GenerativeModel {
        val level = if (modelName == FALLBACK_TEXT_MODEL) ThinkingLevel.MINIMAL else ThinkingLevel.LOW
        return Firebase.ai.generativeModel(
            modelName = modelName,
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
                    description = "Opens WhatsApp on the user's Android device. Use for commands like 'Open WhatsApp', 'WhatsApp kholo', or 'WhatsApp chalao'.",
                    parameters = emptyMap()
                ),
                FunctionDeclaration(
                    name = "openApp",
                    description = "Opens a supported allowlisted Android application by name (e.g. WhatsApp, YouTube, Instagram, Spotify, Google Maps, Chrome, Gmail, Calendar, Clock, Messages, Telegram, Settings, Camera).",
                    parameters = mapOf(
                        "appName" to Schema.string("The common name of the application to open, e.g. 'YouTube', 'Instagram', 'Spotify', 'Maps'.")
                    )
                ),
                FunctionDeclaration(
                    name = "openUrl",
                    description = "Opens a safe HTTPS/HTTP website URL in the device browser.",
                    parameters = mapOf(
                        "url" to Schema.string("The website URL to open, preferably starting with https://")
                    )
                ),
                FunctionDeclaration(
                    name = "makeCall",
                    description = "Opens the Android phone dialer pre-filled with the given phone number.",
                    parameters = mapOf(
                        "phoneNumber" to Schema.string("The phone number digits (optional leading +) to dial.")
                    )
                ),
                FunctionDeclaration(
                    name = "callContact",
                    description = "Searches the user's Android contacts by name (e.g. Mom, Mummy, Dad, Rahul) and opens the dialer if a unique match is found, or returns matches if ambiguous.",
                    parameters = mapOf(
                        "contactName" to Schema.string("The contact's name or nickname spoken by the user.")
                    )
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

    suspend fun verifyCustomApiKey(apiKey: String): Result<String> = directClient.testApiKey(apiKey)

    suspend fun startSession(config: GeminiApiConfig) {
        stopSession(notifyDisconnect = false)
        activeMode = config.mode

        if (config.mode == GeminiApiMode.CUSTOM_GEMINI_API_KEY) {
            directClient.startLiveWebSocket(config)
            return
        }

        // Default: Built-in Firebase AI Logic Live Session (no API key required)
        chunksSent.set(0L)
        chunksReceived.set(0L)

        val outputReady = audioPipeline.prepareOutputPipeline(AudioPipelineManager.DEFAULT_OUTPUT_SAMPLE_RATE_HZ)
        if (!outputReady) {
            callbacks.onError("Could not initialize device audio output.")
            return
        }

        val (session, connectedModel) = connectFirebaseWithFallback(config) ?: return
        activeSession = session
        callbacks.onLog(
            "Gemini Live Connected",
            "Firebase AI Logic active on $connectedModel (Voice=${config.voiceName})",
            LogSeverity.INFO
        )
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
                    if (sentCount == 1L || sentCount % 50L == 0L) {
                        callbacks.onLog(
                            "Mic Stream -> Gemini",
                            "Sent PCM16 chunk #$sentCount (${pcmBytes.size}B @ 16kHz)",
                            LogSeverity.AUDIO
                        )
                    }
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    Log.e(TAG, "Error sending realtime audio chunk", e)
                    callbacks.onLog("Audio Send Error", e.localizedMessage ?: "Send failed", LogSeverity.ERROR)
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
            return directClient.sendTextOverWebSocket(text)
        }
        val session = activeSession ?: return false
        if (session.isClosed()) return false
        return try {
            callbacks.onLog("Live Text Input", "Sending message to active Gemini Live session", LogSeverity.INFO)
            session.send(text, turnComplete = true)
            true
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.e(TAG, "Failed sending text to Live session", e)
            callbacks.onLog("Live Text Error", e.localizedMessage ?: "Failed", LogSeverity.ERROR)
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
            val reply = directClient.generateTextReply(config, history, userMessage)
            if (reply.isNotEmpty()) onDelta(reply)
            return reply
        }

        val chatHistory = history.takeLast(16).map { msg ->
            content(if (msg.isUser) "user" else "model") { text(msg.text) }
        }
        val primary = createFirebaseTextModel(config.textModel)
        val fallback = createFirebaseTextModel(FALLBACK_TEXT_MODEL)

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
            buffer.toString()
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
                callbacks.onLog(
                    "Gemini Live Connect",
                    "Opening Firebase AI Live session with $modelName (Voice=${config.voiceName})",
                    LogSeverity.INFO
                )
                val model = buildFirebaseLiveModel(modelName, config.voiceName)
                val session = model.connect()
                return session to modelName
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                lastError = e
                Log.w(TAG, "Failed connecting to $modelName: ${e.message}", e)
                val msg = e.message.orEmpty().lowercase()
                val isAuthOrAppCheckError = "403" in msg || "app check" in msg || "permission" in msg
                callbacks.onLog(
                    "Connect Attempt Failed",
                    "$modelName failed: ${e.localizedMessage ?: e.javaClass.simpleName}",
                    LogSeverity.ERROR
                )
                if (isAuthOrAppCheckError || index == candidateModels.lastIndex) break
                callbacks.onLog("Model Fallback", "Switching to fallback Live model ${candidateModels[index + 1]}", LogSeverity.INFO)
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
                            callbacks.onLog("Session Setup Complete", "Gemini Live setup acknowledged — Yhwach is listening", LogSeverity.INFO)
                        }

                        is LiveServerContent -> {
                            if (message.interrupted) {
                                callbacks.onLog("Barge-In Interruption", "User spoke — cancelling current playback immediately", LogSeverity.AUDIO)
                                assistantTranscriptBuilder.clear()
                                audioPipeline.interruptPlayback()
                            }

                            message.inputTranscription?.text?.let { userChunk ->
                                if (userChunk.isNotEmpty()) userTranscriptBuilder.append(userChunk)
                            }

                            message.outputTranscription?.text?.let { transcript ->
                                if (transcript.isNotEmpty()) {
                                    assistantTranscriptBuilder.append(transcript)
                                    callbacks.onCaptionUpdate(assistantTranscriptBuilder.toString().trim())
                                }
                            }

                            val parts = message.content?.parts.orEmpty()
                            for (part in parts) {
                                when (part) {
                                    is InlineDataPart -> {
                                        val mime = part.mimeType
                                        val rawBytes = part.inlineData
                                        if (mime.startsWith("audio/", ignoreCase = true)) {
                                            val sampleRate = audioPipeline.parseSampleRateFromMime(mime)
                                            val rxCount = chunksReceived.incrementAndGet()
                                            callbacks.onAudioChunkReceived(rxCount, mime, sampleRate)
                                            if (rxCount == 1L || rxCount % 12L == 0L) {
                                                callbacks.onLog(
                                                    "Gemini Audio Received",
                                                    "Chunk #$rxCount: ${rawBytes.size}B, mime=$mime, rate=${sampleRate}Hz -> enqueueing",
                                                    LogSeverity.AUDIO
                                                )
                                            }
                                            audioPipeline.enqueueAudioChunk(pcmBytes = rawBytes, mimeType = mime)
                                        }
                                    }

                                    is TextPart -> {
                                        if (part.text.isNotBlank() && !part.isThought) {
                                            callbacks.onLog("Gemini Text Part", "Received ${part.text.length} chars", LogSeverity.INFO)
                                        }
                                    }

                                    else -> Unit
                                }
                            }

                            if (message.turnComplete) {
                                callbacks.onLog("Turn Complete", "Yhwach finished response turn", LogSeverity.INFO)
                                val finalUser = userTranscriptBuilder.toString().trim()
                                val finalAssistant = assistantTranscriptBuilder.toString().trim()
                                if (finalUser.isNotEmpty() || finalAssistant.isNotEmpty()) {
                                    callbacks.onTurnTranscriptComplete(finalUser, finalAssistant)
                                }
                                userTranscriptBuilder.clear()
                                assistantTranscriptBuilder.clear()
                            }
                        }

                        is LiveServerToolCall -> handleToolCalls(session, message.functionCalls)

                        is LiveServerToolCallCancellation -> {
                            callbacks.onLog("Tool Cancelled", "Cancelled: ${message.functionIds.joinToString()}", LogSeverity.TOOL)
                        }

                        is LiveServerGoAway -> {
                            callbacks.onLog("Server GoAway", "Gemini Live requested disconnect (${message.timeLeft})", LogSeverity.INFO)
                            stopSession(notifyDisconnect = true, reason = "Session closed by server. Tap Voice to reconnect.")
                        }
                    }
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.e(TAG, "Gemini Live receive loop failed", e)
                callbacks.onLog("Receive Loop Error", e.localizedMessage ?: e.javaClass.simpleName, LogSeverity.ERROR)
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
            callbacks.onLog(
                "Tool Call Received",
                "${call.name}(${stringArgs.entries.joinToString { "${it.key}=${it.value}" }})",
                LogSeverity.TOOL
            )

            val execution = actionHandler.executeTool(call.name, stringArgs)
            callbacks.onActionFeedback(execution.feedback, execution.requiresContactsPermission)
            callbacks.onLog("Tool Executed", "${call.name} -> ${execution.feedback.summary}", LogSeverity.TOOL)

            responses += FunctionResponsePart(
                name = call.name,
                response = execution.responsePayload,
                id = call.id
            )
        }

        try {
            session.sendFunctionResponse(responses)
            callbacks.onLog("Tool Response Sent", "Sent ${responses.size} function response(s)", LogSeverity.TOOL)
        } catch (e: Exception) {
            Log.e(TAG, "Failed sending function response", e)
            callbacks.onLog("Tool Response Error", e.localizedMessage ?: "Send failed", LogSeverity.ERROR)
        }
    }

    suspend fun stopSession(notifyDisconnect: Boolean = true, reason: String? = null) {
        directClient.stopLiveWebSocket(notifyDisconnect = false)
        audioPipeline.stopMicrophoneCapture()
        audioPipeline.interruptPlayback()

        receiveJob?.cancel()
        receiveJob = null

        val sessionToClose = activeSession
        activeSession = null
        if (sessionToClose != null) {
            try {
                sessionToClose.stopReceiving()
            } catch (_: Exception) {
            }
            try {
                if (!sessionToClose.isClosed()) {
                    sessionToClose.close()
                }
            } catch (e: Exception) {
                Log.w(TAG, "Error closing LiveSession", e)
            }
            callbacks.onLog("Gemini Live Disconnected", reason ?: "Session closed cleanly", LogSeverity.INFO)
        }

        if (notifyDisconnect) {
            callbacks.onDisconnected(reason)
        }
    }
}
