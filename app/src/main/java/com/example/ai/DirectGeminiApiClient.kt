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

data class SynthesizedAudioResult(
    val audioBytes: ByteArray,
    val mimeType: String,
    val modelUsed: String
)

/**
 * Direct Gemini API client used ONLY when the user explicitly selects the
 * "Custom Gemini API Key" option in Settings and enters their own key.
 */
class DirectGeminiApiClient(
    private val audioPipeline: AudioPipelineManager,
    private val actionHandler: AndroidDeviceActionHandler,
    private val callbacks: LiveSessionCallbacks,
    private val systemInstruction: String
) {
    private val httpClient = OkHttpClient.Builder()
        .connectTimeout(20, TimeUnit.SECONDS)
        .readTimeout(0, TimeUnit.MILLISECONDS)
        .writeTimeout(20, TimeUnit.SECONDS)
        .pingInterval(25, TimeUnit.SECONDS)
        .build()

    private val restClient = OkHttpClient.Builder()
        .connectTimeout(15, TimeUnit.SECONDS)
        .readTimeout(25, TimeUnit.SECONDS)
        .writeTimeout(15, TimeUnit.SECONDS)
        .build()

    private val jsonMediaType = "application/json; charset=utf-8".toMediaType()

    private var activeSocket: WebSocket? = null
    private val chunksSent = AtomicLong(0L)
    private val chunksReceived = AtomicLong(0L)

    @Volatile
    private var cachedWorkingKeyHash: Int = 0
    @Volatile
    private var cachedDiscoveredTextModels: List<String> = emptyList()
    @Volatile
    private var cachedDiscoveredTtsModels: List<String> = emptyList()
    @Volatile
    private var cachedPreferredModel: String? = null

    /**
     * Queries GET /v1beta/models with the user's Custom Gemini API key to automatically discover
     * currently active, non-retired models so requests NEVER fail with "model is no longer available".
     */
    private fun discoverAvailableModels(apiKey: String, forceRefresh: Boolean = false): Pair<List<String>, List<String>> {
        val keyHash = apiKey.hashCode()
        if (!forceRefresh && cachedWorkingKeyHash == keyHash && cachedDiscoveredTextModels.isNotEmpty()) {
            return cachedDiscoveredTextModels to cachedDiscoveredTtsModels
        }

        val discoveredText = mutableListOf<String>()
        val discoveredTts = mutableListOf<String>()
        try {
            val request = Request.Builder()
                .url("$REST_BASE/models?pageSize=100")
                .header("x-goog-api-key", apiKey)
                .get()
                .build()

            restClient.newCall(request).execute().use { response ->
                if (!response.isSuccessful) return emptyList<String>() to emptyList()
                val bodyStr = response.body?.string().orEmpty()
                val modelsArr = JSONObject(bodyStr).optJSONArray("models") ?: return emptyList<String>() to emptyList()
                for (i in 0 until modelsArr.length()) {
                    val m = modelsArr.optJSONObject(i) ?: continue
                    val fullName = m.optString("name").removePrefix("models/").trim()
                    if (fullName.isEmpty()) continue
                    val methodsArr = m.optJSONArray("supportedGenerationMethods")
                    var supportsGenerate = false
                    if (methodsArr != null) {
                        for (j in 0 until methodsArr.length()) {
                            if (methodsArr.optString(j) == "generateContent") {
                                supportsGenerate = true
                                break
                            }
                        }
                    }
                    if (!supportsGenerate) continue
                    val lower = fullName.lowercase()
                    if (!lower.startsWith("gemini-")) continue
                    if ("embedding" in lower || "imagen" in lower || "veo" in lower || "aqa" in lower || "robotics" in lower || "computer-use" in lower) continue
                    if ("tts" in lower) {
                        discoveredTts += fullName
                    } else if ("image" !in lower && "live" !in lower && "native-audio" !in lower && "deep-research" !in lower &&
                        !lower.startsWith("gemini-1.") && !lower.startsWith("gemini-2.0") && !lower.startsWith("gemini-2.5")
                    ) {
                        discoveredText += fullName
                    }
                }
            }
        } catch (e: Exception) {
            Log.w(TAG, "Dynamic model discovery failed: ${e.localizedMessage}")
        }

        // Rank fastest, newest active flash-lite & flash models first
        val rankedText = discoveredText.distinct().sortedBy { name ->
            val l = name.lowercase()
            when {
                "flash-lite-latest" in l -> 0
                "flash-latest" in l -> 1
                "flash-lite" in l && ("3." in l || "4" in l) -> 2
                "hydrogen" in l -> 3
                "flash" in l && ("3." in l || "4" in l) && "preview" !in l -> 4
                "flash" in l && ("3." in l || "4" in l) -> 5
                "flash-lite" in l -> 6
                "flash" in l -> 7
                "pro" in l -> 9
                else -> 12
            }
        }
        val rankedTts = discoveredTts.distinct().sortedBy { name ->
            val l = name.lowercase()
            when {
                "2.5-flash-preview-tts" in l -> 0
                "3.1-flash-tts" in l -> 1
                "2.5-flash-tts" in l -> 2
                "2.5-pro-preview-tts" in l -> 3
                "flash" in l -> 4
                else -> 6
            }
        }

        if (rankedText.isNotEmpty() || rankedTts.isNotEmpty()) {
            cachedWorkingKeyHash = keyHash
            cachedDiscoveredTextModels = rankedText
            cachedDiscoveredTtsModels = rankedTts
            callbacks.onLog(
                "Models Discovered",
                "Active key models: ${rankedText.take(4).joinToString(", ").ifEmpty { "none" }}",
                LogSeverity.INFO
            )
        }
        return rankedText to rankedTts
    }

    private fun buildTextCandidateList(config: GeminiApiConfig, apiKey: String): List<String> {
        val (discovered, _) = discoverAvailableModels(apiKey)
        val combined = buildList {
            cachedPreferredModel?.let { add(it) }
            addAll(discovered)
            add("gemini-flash-lite-latest")
            add("gemini-flash-latest")
            add(config.textModel)
            add("gemini-3.5-flash-lite")
            add("gemini-4-hydrogen")
            add("gemini-3.8-flash")
            add("gemini-3-flash-preview")
            add("gemini-3.1-flash-lite-preview")
        }
        return combined.distinct().take(8)
    }

    suspend fun testApiKey(apiKey: String): Result<String> = withContext(Dispatchers.IO) {
        val cleanKey = apiKey.trim()
        if (cleanKey.length < 16) {
            return@withContext Result.failure(IllegalArgumentException("API key looks too short."))
        }
        val request = Request.Builder()
            .url("$REST_BASE/models?pageSize=50")
            .header("x-goog-api-key", cleanKey)
            .get()
            .build()

        try {
            restClient.newCall(request).execute().use { response ->
                val bodyStr = response.body?.string().orEmpty()
                if (response.isSuccessful) {
                    val (discoveredText, _) = discoverAvailableModels(cleanKey, forceRefresh = true)
                    val topModel = discoveredText.firstOrNull()
                    val summary = if (topModel != null) {
                        "Key verified (${discoveredText.size} active models, using $topModel)"
                    } else {
                        "Gemini API key verified"
                    }
                    Result.success(summary)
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

    suspend fun generateTextReply(
        config: GeminiApiConfig,
        history: List<ChatMessage>,
        userMessage: String
    ): String = withContext(Dispatchers.IO) {
        val cleanKey = config.customApiKey.trim()
        if (cleanKey.isEmpty()) {
            throw IllegalStateException("Custom Gemini API key is empty. Enter a key in Settings or switch to Built-in Firebase AI.")
        }

        val sanitizedHistory = sanitizeAlternatingHistory(history)
        val contentsArray = JSONArray()
        sanitizedHistory.forEach { (role, text) ->
            contentsArray.put(
                JSONObject().apply {
                    put("role", role)
                    put("parts", JSONArray().put(JSONObject().put("text", text)))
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

        val candidateModels = buildTextCandidateList(config, cleanKey)
        executeGenerateContentWithFallback(cleanKey, payload, candidateModels)
    }

    suspend fun generateAudioTurnReply(
        config: GeminiApiConfig,
        history: List<ChatMessage>,
        wavBytes: ByteArray
    ): String = withContext(Dispatchers.IO) {
        val cleanKey = config.customApiKey.trim()
        if (cleanKey.isEmpty()) {
            throw IllegalStateException("Custom Gemini API key is empty. Enter a key in Settings or switch to Built-in Firebase AI.")
        }

        val sanitizedHistory = sanitizeAlternatingHistory(history)
        val contentsArray = JSONArray()
        sanitizedHistory.forEach { (role, text) ->
            contentsArray.put(
                JSONObject().apply {
                    put("role", role)
                    put("parts", JSONArray().put(JSONObject().put("text", text)))
                }
            )
        }
        val audioB64 = Base64.encodeToString(wavBytes, Base64.NO_WRAP)
        val userParts = JSONArray().apply {
            put(
                JSONObject().put(
                    "inlineData",
                    JSONObject()
                        .put("mimeType", "audio/wav")
                        .put("data", audioB64)
                )
            )
            put(
                JSONObject().put(
                    "text",
                    "Listen carefully to the user's voice audio and respond directly in the exact same language they spoke (Hindi, Hinglish, English, etc.). Keep your spoken reply natural, sharp, and concise (1-3 sentences)."
                )
            )
        }
        contentsArray.put(
            JSONObject().apply {
                put("role", "user")
                put("parts", userParts)
            }
        )

        val payload = JSONObject().apply {
            put(
                "systemInstruction",
                JSONObject().put("parts", JSONArray().put(JSONObject().put("text", systemInstruction)))
            )
            put("contents", contentsArray)
        }

        val candidateModels = buildTextCandidateList(config, cleanKey)
        executeGenerateContentWithFallback(cleanKey, payload, candidateModels)
    }

    private fun executeGenerateContentWithFallback(
        cleanKey: String,
        payload: JSONObject,
        candidateModels: List<String>
    ): String {
        var lastError: Exception? = null
        for ((idx, modelName) in candidateModels.withIndex()) {
            val request = Request.Builder()
                .url("$REST_BASE/models/$modelName:generateContent")
                .header("x-goog-api-key", cleanKey)
                .post(payload.toString().toRequestBody(jsonMediaType))
                .build()

            try {
                restClient.newCall(request).execute().use { response ->
                    val bodyStr = response.body?.string().orEmpty()
                    if (!response.isSuccessful) {
                        val errMsg = runCatching {
                            JSONObject(bodyStr).optJSONObject("error")?.optString("message")
                        }.getOrNull().takeIf { !it.isNullOrBlank() } ?: "HTTP ${response.code}"

                        val isBadKey = errMsg.contains("API key", ignoreCase = true) || response.code == 401
                        val retryNextModel = !isBadKey && idx < candidateModels.lastIndex && (
                            response.code == 404 ||
                                response.code == 400 ||
                                response.code == 429 ||
                                response.code == 503 ||
                                errMsg.contains("no longer", ignoreCase = true) ||
                                errMsg.contains("not found", ignoreCase = true) ||
                                errMsg.contains("not supported", ignoreCase = true)
                            )

                        if (retryNextModel) {
                            Log.w(TAG, "Direct model $modelName unavailable (${response.code}: $errMsg); trying next active model")
                            if (cachedPreferredModel == modelName) cachedPreferredModel = null
                            lastError = IllegalStateException("Gemini API error ($modelName): $errMsg")
                            return@use
                        }
                        throw IllegalStateException("Gemini API error ($modelName): $errMsg")
                    }

                    val root = JSONObject(bodyStr)
                    val parts = root.optJSONArray("candidates")
                        ?.optJSONObject(0)
                        ?.optJSONObject("content")
                        ?.optJSONArray("parts")
                    val textBuilder = StringBuilder()
                    if (parts != null) {
                        for (i in 0 until parts.length()) {
                            val partObj = parts.optJSONObject(i) ?: continue
                            if (partObj.optBoolean("thought", false)) continue
                            val text = partObj.optString("text").orEmpty()
                            if (text.isNotEmpty()) textBuilder.append(text)
                        }
                    }
                    val resultText = textBuilder.toString().trim()
                    if (resultText.isNotEmpty()) {
                        cachedPreferredModel = modelName
                        return resultText
                    }
                    lastError = IllegalStateException("Gemini model $modelName returned an empty reply.")
                }
            } catch (e: Exception) {
                lastError = e
                if (idx == candidateModels.lastIndex || e.message?.contains("API key", ignoreCase = true) == true) {
                    throw e
                }
            }
        }
        throw (lastError ?: IllegalStateException("Failed to receive response from Gemini API."))
    }

    suspend fun synthesizeTtsAudio(
        apiKey: String,
        text: String,
        voiceName: String = GeminiApiConfig.DEFAULT_VOICE_NAME,
        styleDirection: String
    ): SynthesizedAudioResult = withContext(Dispatchers.IO) {
        val cleanKey = apiKey.trim()
        if (cleanKey.isEmpty()) {
            throw IllegalStateException("Custom Gemini API key is empty.")
        }

        val directedPrompt = "$styleDirection\n\n$text"
        val payload = JSONObject().apply {
            put(
                "contents",
                JSONArray().put(
                    JSONObject().apply {
                        put("role", "user")
                        put("parts", JSONArray().put(JSONObject().put("text", directedPrompt)))
                    }
                )
            )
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
                                JSONObject().put("voiceName", voiceName)
                            )
                        )
                    )
                }
            )
        }

        val (_, discoveredTts) = discoverAvailableModels(cleanKey)
        val ttsModels = (
            discoveredTts + listOf(
                "gemini-2.5-flash-preview-tts",
                "gemini-3.1-flash-tts-preview",
                "gemini-2.5-pro-preview-tts"
            )
            ).distinct().take(4)
        var lastError: Exception? = null

        for (modelName in ttsModels) {
            val request = Request.Builder()
                .url("$REST_BASE/models/$modelName:generateContent")
                .header("x-goog-api-key", cleanKey)
                .post(payload.toString().toRequestBody(jsonMediaType))
                .build()

            try {
                restClient.newCall(request).execute().use { response ->
                    val bodyStr = response.body?.string().orEmpty()
                    if (!response.isSuccessful) {
                        val errMsg = runCatching {
                            JSONObject(bodyStr).optJSONObject("error")?.optString("message")
                        }.getOrNull().takeIf { !it.isNullOrBlank() } ?: "HTTP ${response.code}"
                        lastError = IllegalStateException("TTS $modelName failed: $errMsg")
                        return@use
                    }

                    val root = JSONObject(bodyStr)
                    val parts = root.optJSONArray("candidates")
                        ?.optJSONObject(0)
                        ?.optJSONObject("content")
                        ?.optJSONArray("parts")

                    if (parts != null) {
                        for (i in 0 until parts.length()) {
                            val inline = parts.optJSONObject(i)?.optJSONObject("inlineData") ?: continue
                            val mime = inline.optString("mimeType")
                            val b64 = inline.optString("data")
                            if (mime.startsWith("audio/", ignoreCase = true) && b64.isNotEmpty()) {
                                val decoded = Base64.decode(b64, Base64.DEFAULT)
                                if (decoded.isNotEmpty()) {
                                    return@withContext SynthesizedAudioResult(
                                        audioBytes = decoded,
                                        mimeType = mime,
                                        modelUsed = modelName
                                    )
                                }
                            }
                        }
                    }
                    lastError = IllegalStateException("TTS $modelName returned no audio payload.")
                }
            } catch (e: Exception) {
                lastError = e
            }
        }

        throw (lastError ?: IllegalStateException("Gemini TTS unavailable."))
    }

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
                webSocket.send(buildSetupJson(config).toString())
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
                if (!setupReady.isCompleted) setupReady.complete(Result.success(Unit))
                return
            }

            root.optJSONObject("serverContent")?.let { content ->
                if (content.optBoolean("interrupted", false)) {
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
                        val inline = parts.optJSONObject(i)?.optJSONObject("inlineData") ?: continue
                        val mime = inline.optString("mimeType")
                        val b64 = inline.optString("data")
                        if (mime.startsWith("audio/", ignoreCase = true) && b64.isNotEmpty()) {
                            val decoded = Base64.decode(b64, Base64.DEFAULT)
                            val sampleRate = audioPipeline.parseSampleRateFromMime(mime)
                            val rx = chunksReceived.incrementAndGet()
                            callbacks.onAudioChunkReceived(rx, mime, sampleRate)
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
                }
            }
        } catch (e: Exception) {
            Log.e(TAG, "Failed parsing Direct Live message", e)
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
            put(functionDeclJson("openUrl", "Opens a validated HTTPS/HTTP website URL in the browser.", mapOf("url" to "The website URL to open")))
            put(functionDeclJson("makeCall", "Opens the Android phone dialer pre-filled with the phone number.", mapOf("phoneNumber" to "Phone number digits to dial")))
            put(functionDeclJson("callContact", "Searches Android contacts by name and opens the dialer for a unique match.", mapOf("contactName" to "Contact name spoken by the user")))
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
                                    JSONObject().put("voiceName", GeminiApiConfig.resolveLiveCompatibleVoice(config.voiceName))
                                )
                            )
                        )
                    }
                )
                put("systemInstruction", JSONObject().put("parts", JSONArray().put(JSONObject().put("text", systemInstruction))))
                put("inputAudioTranscription", JSONObject())
                put("outputAudioTranscription", JSONObject())
                put("tools", JSONArray().put(JSONObject().put("functionDeclarations", declarations)))
            }
        )
    }

    private fun functionDeclJson(name: String, description: String, stringParams: Map<String, String>): JSONObject =
        JSONObject().apply {
            put("name", name)
            put("description", description)
            if (stringParams.isNotEmpty()) {
                val props = JSONObject()
                val req = JSONArray()
                stringParams.forEach { (k, desc) ->
                    props.put(k, JSONObject().put("type", "STRING").put("description", desc))
                    req.put(k)
                }
                put("parameters", JSONObject().put("type", "OBJECT").put("properties", props).put("required", req))
            }
        }

    companion object {
        fun sanitizeAlternatingHistory(history: List<ChatMessage>): List<Pair<String, String>> {
            val merged = mutableListOf<Pair<String, String>>()
            for (msg in history.takeLast(16)) {
                val cleanText = msg.text.trim()
                if (cleanText.isEmpty()) continue
                val role = if (msg.isUser) "user" else "model"
                if (merged.isEmpty()) {
                    if (role == "user") merged += role to cleanText
                } else if (merged.last().first == role) {
                    val prev = merged.removeAt(merged.lastIndex)
                    merged += role to "${prev.second}\n$cleanText"
                } else {
                    merged += role to cleanText
                }
            }
            if (merged.isNotEmpty() && merged.last().first == "user") {
                merged.removeAt(merged.lastIndex)
            }
            return merged
        }
    }
}
