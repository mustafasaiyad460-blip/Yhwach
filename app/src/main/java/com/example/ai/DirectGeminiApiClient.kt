package com.example.ai

import android.util.Base64
import android.util.Log
import com.example.actions.AndroidDeviceActionHandler
import com.example.audio.AudioPipelineManager
import com.example.model.ChatMessage
import com.example.model.GeminiApiConfig
import com.example.model.LogSeverity
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import okio.ByteString
import org.json.JSONArray
import org.json.JSONObject
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicLong

private const val TAG = "DirectGeminiApiClient"
private const val REST_BASE = "https://generativelanguage.googleapis.com/v1beta"
private const val LIVE_WS_BASE =
    "wss://generativelanguage.googleapis.com/ws/google.ai.generativelanguage.v1beta.GenerativeService.BidiGenerateContent"

/**
 * Direct Gemini API client used ONLY when the user explicitly selects the
 * "Custom Gemini API Key" option in Settings and enters their own key.
 * Supports:
 * 1. API Key verification (`GET /v1beta/models`)
 * 2. Direct REST text generation (`POST /v1beta/models/{model}:generateContent`)
 * 3. Direct Gemini Live WebSocket bidirectional audio-to-audio + tool calling
 */
class DirectGeminiApiClient(
    private val audioPipeline: AudioPipelineManager,
    private val actionHandler: AndroidDeviceActionHandler,
    private val callbacks: LiveSessionCallbacks,
    private val systemInstruction: String
) {
    private val httpClient = OkHttpClient.Builder()
        .connectTimeout(20, TimeUnit.SECONDS)
        .readTimeout(0, TimeUnit.MILLISECONDS) // Required for persistent WebSockets
        .writeTimeout(20, TimeUnit.SECONDS)
        .pingInterval(25, TimeUnit.SECONDS)
        .build()

    private val jsonMediaType = "application/json; charset=utf-8".toMediaType()

    private var activeSocket: WebSocket? = null
    private val chunksSent = AtomicLong(0L)
    private val chunksReceived = AtomicLong(0L)

    /**
     * Verifies a user-provided Gemini API key against the Gemini Models endpoint.
     */
    suspend fun testApiKey(apiKey: String): Result<String> = withContext(Dispatchers.IO) {
        val cleanKey = apiKey.trim()
        if (cleanKey.length < 16) {
            return@withContext Result.failure(IllegalArgumentException("API key looks too short."))
        }
        val request = Request.Builder()
            .url("$REST_BASE/models?pageSize=5")
            .header("x-goog-api-key", cleanKey)
            .get()
            .build()

        try {
            httpClient.newCall(request).execute().use { response ->
                val bodyStr = response.body?.string().orEmpty()
                if (response.isSuccessful) {
                    val count = runCatching {
                        JSONObject(bodyStr).optJSONArray("models")?.length() ?: 0
                    }.getOrDefault(0)
                    Result.success("Gemini API key verified ($count+ models accessible)")
                } else {
                    val errorMsg = runCatching {
                        JSONObject(bodyStr).optJSONObject("error")?.optString("message")
                    }.getOrNull().takeIf { !it.isNullOrBlank() } ?: "HTTP ${response.code}"
                    Result.failure(IllegalStateException("Verification failed: $errorMsg"))
                }
            }
        } catch (e: Exception) {
            Result.failure(IllegalStateException(e.localizedMessage ?: "Network error while verifying key"))
        }
    }

    /**
     * Generates a Yhwach text chat response using the user's Custom Gemini API Key.
     */
    suspend fun generateTextReply(
        config: GeminiApiConfig,
        history: List<ChatMessage>,
        userMessage: String
    ): String = withContext(Dispatchers.IO) {
        val cleanKey = config.customApiKey.trim()
        if (cleanKey.isEmpty()) {
            throw IllegalStateException("Custom Gemini API key is empty. Enter a key or switch to Built-in Firebase AI.")
        }

        val contentsArray = JSONArray()
        history.takeLast(14).forEach { msg ->
            contentsArray.put(
                JSONObject().apply {
                    put("role", if (msg.isUser) "user" else "model")
                    put("parts", JSONArray().put(JSONObject().put("text", msg.text)))
                }
            )
        }
        contentsArray.put(
            JSONObject().apply {
                put("role", "user")
                put("parts", JSONArray().put(JSONObject().put("text", userMessage)))
            }
        )

        val payload = JSONObject().apply {
            put(
                "systemInstruction",
                JSONObject().put("parts", JSONArray().put(JSONObject().put("text", systemInstruction)))
            )
            put("contents", contentsArray)
        }

        val request = Request.Builder()
            .url("$REST_BASE/models/${config.textModel}:generateContent")
            .header("x-goog-api-key", cleanKey)
            .post(payload.toString().toRequestBody(jsonMediaType))
            .build()

        httpClient.newCall(request).execute().use { response ->
            val bodyStr = response.body?.string().orEmpty()
            if (!response.isSuccessful) {
                val errMsg = runCatching {
                    JSONObject(bodyStr).optJSONObject("error")?.optString("message")
                }.getOrNull().takeIf { !it.isNullOrBlank() } ?: "HTTP ${response.code}"
                throw IllegalStateException("Gemini API error: $errMsg")
            }

            val root = JSONObject(bodyStr)
            val candidates = root.optJSONArray("candidates")
            val parts = candidates?.optJSONObject(0)
                ?.optJSONObject("content")
                ?.optJSONArray("parts")
            val textBuilder = StringBuilder()
            if (parts != null) {
                for (i in 0 until parts.length()) {
                    val text = parts.optJSONObject(i)?.optString("text").orEmpty()
                    if (text.isNotEmpty()) textBuilder.append(text)
                }
            }
            textBuilder.toString().trim()
        }
    }

    /**
     * Connects a direct Gemini Live WebSocket session using the user's Custom Gemini API Key.
     */
    suspend fun startLiveWebSocket(config: GeminiApiConfig): Boolean {
        stopLiveWebSocket(notifyDisconnect = false)
        chunksSent.set(0L)
        chunksReceived.set(0L)

        val cleanKey = config.customApiKey.trim()
        if (cleanKey.isEmpty()) {
            callbacks.onError("Please enter your Gemini API key in Settings or switch to Built-in Firebase AI.")
            return false
        }

        val outputReady = audioPipeline.prepareOutputPipeline(AudioPipelineManager.DEFAULT_OUTPUT_SAMPLE_RATE_HZ)
        if (!outputReady) {
            callbacks.onError("Could not initialize device audio output.")
            return false
        }

        val setupReady = CompletableDeferred<Result<Unit>>()
        val userTranscript = StringBuilder()
        val assistantTranscript = StringBuilder()

        val wsUrl = "$LIVE_WS_BASE?key=$cleanKey"
        callbacks.onLog(
            "Direct Gemini Live",
            "Connecting WebSocket with Custom API Key (model=${config.liveModel}, voice=${config.voiceName})",
            LogSeverity.INFO
        )

        val request = Request.Builder().url(wsUrl).build()
        val socket = httpClient.newWebSocket(request, object : WebSocketListener() {
            override fun onOpen(webSocket: WebSocket, response: Response) {
                callbacks.onLog("Direct Live Open", "WebSocket connected — sending setup frame", LogSeverity.INFO)
                val setupJson = buildSetupJson(config)
                webSocket.send(setupJson.toString())
            }

            override fun onMessage(webSocket: WebSocket, text: String) {
                handleServerJson(webSocket, text, setupReady, userTranscript, assistantTranscript)
            }

            override fun onMessage(webSocket: WebSocket, bytes: ByteString) {
                handleServerJson(webSocket, bytes.utf8(), setupReady, userTranscript, assistantTranscript)
            }

            override fun onFailure(webSocket: WebSocket, t: Throwable, response: Response?) {
                val msg = t.localizedMessage ?: response?.message ?: "Direct Gemini Live connection failed"
                Log.e(TAG, "Direct Live WebSocket failure: $msg", t)
                callbacks.onLog("Direct Live Error", msg, LogSeverity.ERROR)
                if (!setupReady.isCompleted) {
                    setupReady.complete(Result.failure(IllegalStateException(msg)))
                } else {
                    audioPipeline.stopMicrophoneCapture()
                    audioPipeline.interruptPlayback()
                    activeSocket = null
                    callbacks.onError(msg)
                }
            }

            override fun onClosed(webSocket: WebSocket, code: Int, reason: String) {
                callbacks.onLog("Direct Live Closed", "code=$code ${reason.ifBlank { "closed" }}", LogSeverity.INFO)
                if (!setupReady.isCompleted) {
                    setupReady.complete(Result.failure(IllegalStateException("Socket closed ($code): $reason")))
                }
                audioPipeline.stopMicrophoneCapture()
                audioPipeline.interruptPlayback()
                if (activeSocket === webSocket) {
                    activeSocket = null
                    callbacks.onDisconnected(if (code == 1000) null else "Disconnected ($code): $reason")
                }
            }
        })
        activeSocket = socket

        val setupOutcome = try {
            withTimeout(18_000L) { setupReady.await() }
        } catch (e: Exception) {
            stopLiveWebSocket(notifyDisconnect = false)
            callbacks.onError("Timed out connecting to Direct Gemini Live API.")
            return false
        }

        if (setupOutcome.isFailure) {
            stopLiveWebSocket(notifyDisconnect = false)
            callbacks.onError(setupOutcome.exceptionOrNull()?.localizedMessage ?: "Direct Gemini Live setup failed.")
            return false
        }

        callbacks.onModelConnected(config.liveModel, "Direct Gemini API Key")

        val micStarted = audioPipeline.startMicrophoneCapture { pcmBytes ->
            val currentSocket = activeSocket
            if (currentSocket != null) {
                val b64 = Base64.encodeToString(pcmBytes, Base64.NO_WRAP)
                val frame = JSONObject().put(
                    "realtimeInput",
                    JSONObject().put(
                        "mediaChunks",
                        JSONArray().put(
                            JSONObject()
                                .put("mimeType", "audio/pcm;rate=${AudioPipelineManager.INPUT_SAMPLE_RATE_HZ}")
                                .put("data", b64)
                        )
                    )
                )
                currentSocket.send(frame.toString())
                val sent = chunksSent.incrementAndGet()
                callbacks.onAudioChunkSent(sent)
                if (sent == 1L || sent % 50L == 0L) {
                    callbacks.onLog("Mic Stream -> Direct API", "Sent PCM16 chunk #$sent (${pcmBytes.size}B @ 16kHz)", LogSeverity.AUDIO)
                }
            }
        }

        if (!micStarted) {
            stopLiveWebSocket(notifyDisconnect = false)
            callbacks.onError("Unable to start microphone capture.")
            return false
        }
        return true
    }

    fun sendTextOverWebSocket(text: String): Boolean {
        val socket = activeSocket ?: return false
        val payload = JSONObject().put(
            "clientContent",
            JSONObject()
                .put(
                    "turns",
                    JSONArray().put(
                        JSONObject()
                            .put("role", "user")
                            .put("parts", JSONArray().put(JSONObject().put("text", text)))
                    )
                )
                .put("turnComplete", true)
        )
        callbacks.onLog("Direct Live Text", "Sent text turn into active Direct Gemini Live session", LogSeverity.INFO)
        return socket.send(payload.toString())
    }

    fun stopLiveWebSocket(notifyDisconnect: Boolean = true, reason: String? = null) {
        audioPipeline.stopMicrophoneCapture()
        audioPipeline.interruptPlayback()
        val socket = activeSocket
        activeSocket = null
        if (socket != null) {
            runCatching { socket.close(1000, "User stopped session") }
        }
        if (notifyDisconnect) {
            callbacks.onDisconnected(reason)
        }
    }

    private fun handleServerJson(
        socket: WebSocket,
        rawJson: String,
        setupReady: CompletableDeferred<Result<Unit>>,
        userTranscript: StringBuilder,
        assistantTranscript: StringBuilder
    ) {
        try {
            val root = JSONObject(rawJson)

            if (root.has("setupComplete")) {
                callbacks.onLog("Direct Setup Complete", "Direct Gemini Live session ready", LogSeverity.INFO)
                if (!setupReady.isCompleted) setupReady.complete(Result.success(Unit))
                return
            }

            root.optJSONObject("serverContent")?.let { content ->
                if (content.optBoolean("interrupted", false)) {
                    callbacks.onLog("Barge-In Interruption", "User interrupted — flushing playback queue", LogSeverity.AUDIO)
                    assistantTranscript.clear()
                    audioPipeline.interruptPlayback()
                }

                content.optJSONObject("inputTranscription")?.optString("text")?.let { txt ->
                    if (txt.isNotEmpty()) userTranscript.append(txt)
                }
                content.optJSONObject("outputTranscription")?.optString("text")?.let { txt ->
                    if (txt.isNotEmpty()) {
                        assistantTranscript.append(txt)
                        callbacks.onCaptionUpdate(assistantTranscript.toString().trim())
                    }
                }

                val parts = content.optJSONObject("modelTurn")?.optJSONArray("parts")
                if (parts != null) {
                    for (i in 0 until parts.length()) {
                        val part = parts.optJSONObject(i) ?: continue
                        val inline = part.optJSONObject("inlineData") ?: continue
                        val mime = inline.optString("mimeType")
                        val b64 = inline.optString("data")
                        if (mime.startsWith("audio/", ignoreCase = true) && b64.isNotEmpty()) {
                            val decoded = Base64.decode(b64, Base64.DEFAULT)
                            val sampleRate = audioPipeline.parseSampleRateFromMime(mime)
                            val rx = chunksReceived.incrementAndGet()
                            callbacks.onAudioChunkReceived(rx, mime, sampleRate)
                            if (rx == 1L || rx % 12L == 0L) {
                                callbacks.onLog(
                                    "Direct Audio Received",
                                    "Chunk #$rx: ${decoded.size}B, mime=$mime, rate=${sampleRate}Hz",
                                    LogSeverity.AUDIO
                                )
                            }
                            audioPipeline.enqueueAudioChunk(decoded, mime)
                        }
                    }
                }

                if (content.optBoolean("turnComplete", false)) {
                    val u = userTranscript.toString().trim()
                    val a = assistantTranscript.toString().trim()
                    if (u.isNotEmpty() || a.isNotEmpty()) {
                        callbacks.onTurnTranscriptComplete(u, a)
                    }
                    userTranscript.clear()
                    assistantTranscript.clear()
                }
            }

            root.optJSONObject("toolCall")?.optJSONArray("functionCalls")?.let { fnCalls ->
                val responses = JSONArray()
                for (i in 0 until fnCalls.length()) {
                    val call = fnCalls.optJSONObject(i) ?: continue
                    val name = call.optString("name")
                    val id = call.optString("id")
                    val argsObj = call.optJSONObject("args")
                    val argsMap = mutableMapOf<String, String>()
                    if (argsObj != null) {
                        val keys = argsObj.keys()
                        while (keys.hasNext()) {
                            val k = keys.next()
                            argsMap[k] = argsObj.optString(k)
                        }
                    }
                    callbacks.onLog("Direct Tool Call", "$name($argsMap)", LogSeverity.TOOL)
                    val execution = actionHandler.executeTool(name, argsMap)
                    callbacks.onActionFeedback(execution.feedback, execution.requiresContactsPermission)
                    responses.put(
                        JSONObject().apply {
                            put("id", id)
                            put("name", name)
                            put("response", JSONObject(execution.responsePayload.toString()))
                        }
                    )
                }
                if (responses.length() > 0) {
                    val toolRespFrame = JSONObject().put(
                        "toolResponse",
                        JSONObject().put("functionResponses", responses)
                    )
                    socket.send(toolRespFrame.toString())
                    callbacks.onLog("Direct Tool Response", "Sent ${responses.length()} response(s)", LogSeverity.TOOL)
                }
            }
        } catch (e: Exception) {
            Log.e(TAG, "Failed parsing Direct Live message", e)
            callbacks.onLog("Direct Parse Error", e.localizedMessage ?: "JSON error", LogSeverity.ERROR)
        }
    }

    private fun buildSetupJson(config: GeminiApiConfig): JSONObject {
        val modelPath = if (config.liveModel.startsWith("models/")) {
            config.liveModel
        } else {
            "models/${config.liveModel}"
        }

        val declarations = JSONArray().apply {
            put(functionDeclJson("openWhatsApp", "Opens WhatsApp on the user's Android device.", emptyMap()))
            put(
                functionDeclJson(
                    "openApp",
                    "Opens a supported allowlisted Android app (WhatsApp, YouTube, Instagram, Spotify, Maps, Chrome, Gmail, Calendar, Clock, Messages, Telegram, Settings, Camera).",
                    mapOf("appName" to "The app name to open")
                )
            )
            put(
                functionDeclJson(
                    "openUrl",
                    "Opens a validated HTTPS/HTTP website URL in the browser.",
                    mapOf("url" to "The website URL to open")
                )
            )
            put(
                functionDeclJson(
                    "makeCall",
                    "Opens the Android phone dialer pre-filled with the phone number.",
                    mapOf("phoneNumber" to "Phone number digits to dial")
                )
            )
            put(
                functionDeclJson(
                    "callContact",
                    "Searches Android contacts by name and opens the dialer for a unique match.",
                    mapOf("contactName" to "Contact name spoken by the user")
                )
            )
        }

        return JSONObject().put(
            "setup",
            JSONObject().apply {
                put("model", modelPath)
                put(
                    "generationConfig",
                    JSONObject().apply {
                        put("responseModalities", JSONArray().put("AUDIO"))
                        put(
                            "speechConfig",
                            JSONObject().put(
                                "voiceConfig",
                                JSONObject().put(
                                    "prebuiltVoiceConfig",
                                    JSONObject().put("voiceName", config.voiceName)
                                )
                            )
                        )
                    }
                )
                put(
                    "systemInstruction",
                    JSONObject().put("parts", JSONArray().put(JSONObject().put("text", systemInstruction)))
                )
                put("inputAudioTranscription", JSONObject())
                put("outputAudioTranscription", JSONObject())
                put("tools", JSONArray().put(JSONObject().put("functionDeclarations", declarations)))
            }
        )
    }

    private fun functionDeclJson(
        name: String,
        description: String,
        stringParams: Map<String, String>
    ): JSONObject = JSONObject().apply {
        put("name", name)
        put("description", description)
        if (stringParams.isNotEmpty()) {
            val props = JSONObject()
            val req = JSONArray()
            stringParams.forEach { (k, desc) ->
                props.put(k, JSONObject().put("type", "STRING").put("description", desc))
                req.put(k)
            }
            put(
                "parameters",
                JSONObject()
                    .put("type", "OBJECT")
                    .put("properties", props)
                    .put("required", req)
            )
        }
    }
}
