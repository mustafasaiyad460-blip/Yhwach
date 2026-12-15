package com.example.ai

import android.content.Context
import android.os.Bundle
import android.speech.tts.TextToSpeech
import android.speech.tts.UtteranceProgressListener
import android.util.Log
import com.example.audio.AudioPipelineManager
import com.example.model.GeminiApiConfig
import com.example.model.GeminiApiMode
import com.example.model.LogSeverity
import com.google.firebase.Firebase
import com.google.firebase.ai.ai
import com.google.firebase.ai.type.InlineDataPart
import com.google.firebase.ai.type.ResponseModality
import com.google.firebase.ai.type.generationConfig
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeout
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.Locale
import java.util.UUID
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.math.abs
import kotlin.math.sin

private const val TAG = "YuhabaVoiceEngine"
private const val YUHABA_STYLE_DIRECTION =
    "Speak in a deep, resonant, commanding regal male voice at a crisp, natural conversational pace."
private const val FIREBASE_TTS_TIMEOUT_MS = 4_000L
private const val DIRECT_TTS_TIMEOUT_MS = 4_800L
private const val FALLBACK_TTS_PITCH = 0.72f
private const val FALLBACK_TTS_RATE = 1.05f

/**
 * Fast, responsive deep voice synthesizer for Yuhaba (Yhwach):
 * 1. Primary: Gemini TTS (`gemini-3.1-flash-tts-preview` on Firebase AI, `gemini-2.5-flash-tts`
 *    with `Algenib` on Custom Key) with crisp 4s timeout + automatic session circuit breaker so
 *    unsupported TTS never causes 12-second hangs.
 * 2. Instant Multilingual Fallback: Native Android `TextToSpeech` at crisp natural speed (1.05x)
 *    and deep pitch (0.72x) with automatic Hindi (hi-IN) / English (en-US) script detection,
 *    synchronized lower-lip amplitude wave, and completion callback for hands-free voice loops.
 */
class YuhabaVoiceEngine(
    context: Context,
    private val audioPipeline: AudioPipelineManager,
    private val directClient: DirectGeminiApiClient,
    private val onLog: (stage: String, detail: String, severity: LogSeverity) -> Unit,
    private val onVoiceSourceChanged: (String) -> Unit,
    private val onFallbackUtteranceFinished: () -> Unit = {}
) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val appContext = context.applicationContext

    private val _isFallbackSpeaking = MutableStateFlow(false)
    val isFallbackSpeaking: StateFlow<Boolean> = _isFallbackSpeaking.asStateFlow()

    private val _fallbackSpeechLevel = MutableStateFlow(0f)
    val fallbackSpeechLevel: StateFlow<Float> = _fallbackSpeechLevel.asStateFlow()

    private val ttsReady = AtomicBoolean(false)
    private val firebaseTtsCircuitOpen = AtomicBoolean(false)
    private var androidTts: TextToSpeech? = null
    private var activeSpeakJob: Job? = null
    private var fallbackAmplitudeJob: Job? = null

    @Volatile
    private var wordPulseBoost: Float = 0f

    init {
        initAndroidTts()
    }

    private fun initAndroidTts() {
        try {
            androidTts = TextToSpeech(appContext) { status ->
                if (status == TextToSpeech.SUCCESS) {
                    ttsReady.set(true)
                    configureVoiceForLocale(Locale.US)
                    onLog(
                        "Voice Fallback Ready",
                        "Android TTS ready (pitch=$FALLBACK_TTS_PITCH, rate=$FALLBACK_TTS_RATE, Hindi+English)",
                        LogSeverity.AUDIO
                    )
                } else {
                    ttsReady.set(false)
                }
            }
            androidTts?.setOnUtteranceProgressListener(object : UtteranceProgressListener() {
                override fun onStart(utteranceId: String?) {
                    _isFallbackSpeaking.value = true
                    startFallbackAmplitudeWave()
                }

                override fun onRangeStart(utteranceId: String?, start: Int, end: Int, frame: Int) {
                    wordPulseBoost = 0.85f
                }

                override fun onDone(utteranceId: String?) {
                    stopFallbackAmplitudeWave()
                    onFallbackUtteranceFinished()
                }

                @Deprecated("Deprecated in Java")
                override fun onError(utteranceId: String?) {
                    stopFallbackAmplitudeWave()
                    onFallbackUtteranceFinished()
                }

                override fun onError(utteranceId: String?, errorCode: Int) {
                    stopFallbackAmplitudeWave()
                    onFallbackUtteranceFinished()
                }

                override fun onStop(utteranceId: String?, interrupted: Boolean) {
                    stopFallbackAmplitudeWave()
                }
            })
        } catch (e: Exception) {
            Log.w(TAG, "Unable to initialize Android TextToSpeech", e)
        }
    }

    private fun containsDevanagari(text: String): Boolean {
        for (ch in text) {
            if (ch in '\u0900'..'\u097F') return true
        }
        return false
    }

    private fun configureVoiceForLocale(targetLocale: Locale) {
        val tts = androidTts ?: return
        try {
            val langResult = tts.setLanguage(targetLocale)
            val effectiveLocale = if (
                langResult == TextToSpeech.LANG_MISSING_DATA ||
                langResult == TextToSpeech.LANG_NOT_SUPPORTED
            ) {
                tts.setLanguage(Locale.US)
                Locale.US
            } else {
                targetLocale
            }

            tts.setPitch(FALLBACK_TTS_PITCH)
            tts.setSpeechRate(FALLBACK_TTS_RATE)

            val voices = tts.voices.orEmpty()
            val matchingVoices = voices.filter { v ->
                v.locale.language.equals(effectiveLocale.language, ignoreCase = true)
            }
            val preferredMale = matchingVoices.firstOrNull { v ->
                !v.isNetworkConnectionRequired && (
                    v.name.contains("male", ignoreCase = true) ||
                        v.name.contains("iol", ignoreCase = true) ||
                        v.name.contains("iom", ignoreCase = true) ||
                        v.name.contains("hid", ignoreCase = true) ||
                        v.name.contains("rjs", ignoreCase = true) ||
                        v.name.contains("-m-", ignoreCase = true)
                    )
            } ?: matchingVoices.firstOrNull { !it.isNetworkConnectionRequired }
                ?: matchingVoices.firstOrNull()

            if (preferredMale != null) {
                tts.voice = preferredMale
            }
        } catch (e: Exception) {
            Log.w(TAG, "Could not configure TTS voice for $targetLocale", e)
        }
    }

    fun speakReply(text: String, config: GeminiApiConfig) {
        val cleanText = sanitizeForSpeech(text)
        if (cleanText.isEmpty()) {
            onFallbackUtteranceFinished()
            return
        }

        stop()
        audioPipeline.prepareOutputPipeline(AudioPipelineManager.DEFAULT_OUTPUT_SAMPLE_RATE_HZ)

        val voiceName = config.voiceName.ifBlank { GeminiApiConfig.DEFAULT_VOICE_NAME }
        val useCustomKey = config.mode == GeminiApiMode.CUSTOM_GEMINI_API_KEY && config.hasValidCustomKey

        // If Firebase TTS already proved unavailable in this session, speak immediately with ZERO delay!
        if (!useCustomKey && firebaseTtsCircuitOpen.get()) {
            speakViaAndroidTtsFallback(cleanText)
            return
        }

        activeSpeakJob = scope.launch {
            try {
                val timeoutMs = if (useCustomKey) DIRECT_TTS_TIMEOUT_MS else FIREBASE_TTS_TIMEOUT_MS
                val result = withTimeout(timeoutMs) {
                    synthesizeViaGeminiTts(cleanText, config, voiceName)
                }
                val (pcmBytes, pcmMime) = extractPcm16IfWav(result.audioBytes, result.mimeType)
                if (pcmBytes.isNotEmpty()) {
                    onVoiceSourceChanged("Gemini TTS (${result.modelUsed} • $voiceName)")
                    onLog(
                        "Yuhaba Gemini TTS",
                        "Synthesized ${pcmBytes.size / 1024}KB via ${result.modelUsed} ($voiceName)",
                        LogSeverity.AUDIO
                    )
                    audioPipeline.enqueueAudioChunk(pcmBytes, pcmMime)
                    return@launch
                }
                throw IllegalStateException("Gemini TTS returned empty audio.")
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                val msg = e.localizedMessage.orEmpty().lowercase()
                if (!useCustomKey && (
                        "404" in msg || "400" in msg || "not found" in msg ||
                            "unsupported" in msg || "no audio" in msg || "403" in msg
                        )
                ) {
                    firebaseTtsCircuitOpen.set(true)
                }
                Log.w(TAG, "Gemini TTS fast-fallback (${e.localizedMessage}) -> Android deep TTS")
                onLog(
                    "Instant Voice Fallback",
                    "Speaking immediately via deep device voice (pitch=$FALLBACK_TTS_PITCH, rate=$FALLBACK_TTS_RATE)",
                    LogSeverity.AUDIO
                )
                speakViaAndroidTtsFallback(cleanText)
            }
        }
    }

    private suspend fun synthesizeViaGeminiTts(
        text: String,
        config: GeminiApiConfig,
        voiceName: String
    ): SynthesizedAudioResult {
        if (config.mode == GeminiApiMode.CUSTOM_GEMINI_API_KEY && config.hasValidCustomKey) {
            return directClient.synthesizeTtsAudio(
                apiKey = config.customApiKey,
                text = text,
                voiceName = voiceName,
                styleDirection = YUHABA_STYLE_DIRECTION
            )
        }

        val prompt = "$YUHABA_STYLE_DIRECTION\n\n$text"
        val modelName = GeminiApiConfig.FIREBASE_TTS_MODEL
        val ttsModel = Firebase.ai.generativeModel(
            modelName = modelName,
            generationConfig = generationConfig {
                responseModalities = listOf(ResponseModality.AUDIO)
            }
        )
        val response = ttsModel.generateContent(prompt)
        val parts = response.candidates.firstOrNull()?.content?.parts.orEmpty()
        for (part in parts) {
            if (part is InlineDataPart && part.mimeType.startsWith("audio/", ignoreCase = true) && part.inlineData.isNotEmpty()) {
                return SynthesizedAudioResult(
                    audioBytes = part.inlineData,
                    mimeType = part.mimeType,
                    modelUsed = modelName
                )
            }
        }
        throw IllegalStateException("Firebase TTS $modelName returned no audio part.")
    }

    private fun speakViaAndroidTtsFallback(text: String) {
        val tts = androidTts
        if (tts == null || !ttsReady.get()) {
            onVoiceSourceChanged("Device TTS unavailable")
            onFallbackUtteranceFinished()
            return
        }

        val isHindi = containsDevanagari(text)
        val targetLocale = if (isHindi) Locale("hi", "IN") else Locale.US
        configureVoiceForLocale(targetLocale)

        val langBadge = if (isHindi) "Hindi" else "English"
        onVoiceSourceChanged("Deep Voice ($langBadge • ${FALLBACK_TTS_RATE}x)")

        val params = Bundle().apply {
            putFloat(TextToSpeech.Engine.KEY_PARAM_VOLUME, 1.0f)
        }
        val utteranceId = "yuhaba-${UUID.randomUUID()}"
        val status = tts.speak(text, TextToSpeech.QUEUE_FLUSH, params, utteranceId)
        if (status != TextToSpeech.SUCCESS) {
            stopFallbackAmplitudeWave()
            onFallbackUtteranceFinished()
        }
    }

    private fun startFallbackAmplitudeWave() {
        fallbackAmplitudeJob?.cancel()
        fallbackAmplitudeJob = scope.launch {
            var phase = 0.0
            while (isActive && _isFallbackSpeaking.value) {
                val baseSyllable = (0.36 + 0.30 * abs(sin(phase * 2.1)) + 0.20 * abs(sin(phase * 4.5))).toFloat()
                val boost = wordPulseBoost
                wordPulseBoost = (wordPulseBoost * 0.70f).coerceAtLeast(0f)
                val target = (baseSyllable * 0.74f + boost * 0.44f).coerceIn(0.14f, 0.94f)
                _fallbackSpeechLevel.value = (_fallbackSpeechLevel.value * 0.35f + target * 0.65f).coerceIn(0f, 1f)
                phase += 0.20
                delay(36L)
            }
            _fallbackSpeechLevel.value = 0f
        }
    }

    private fun stopFallbackAmplitudeWave() {
        _isFallbackSpeaking.value = false
        fallbackAmplitudeJob?.cancel()
        fallbackAmplitudeJob = null
        _fallbackSpeechLevel.value = 0f
        wordPulseBoost = 0f
    }

    fun stop() {
        activeSpeakJob?.cancel()
        activeSpeakJob = null
        try {
            androidTts?.stop()
        } catch (_: Exception) {
        }
        stopFallbackAmplitudeWave()
    }

    fun release() {
        stop()
        try {
            androidTts?.shutdown()
        } catch (_: Exception) {
        }
        androidTts = null
        ttsReady.set(false)
    }

    private fun sanitizeForSpeech(raw: String): String {
        return raw
            .replace(Regex("[*_`#~]+"), "")
            .replace(Regex("\\s+"), " ")
            .trim()
            .take(500)
    }

    private fun extractPcm16IfWav(bytes: ByteArray, mimeType: String): Pair<ByteArray, String> {
        if (bytes.size > 44 &&
            bytes[0] == 'R'.code.toByte() &&
            bytes[1] == 'I'.code.toByte() &&
            bytes[2] == 'F'.code.toByte() &&
            bytes[3] == 'F'.code.toByte()
        ) {
            val sampleRate = ByteBuffer.wrap(bytes, 24, 4).order(ByteOrder.LITTLE_ENDIAN).int
                .takeIf { it in 8_000..96_000 } ?: AudioPipelineManager.DEFAULT_OUTPUT_SAMPLE_RATE_HZ
            var pos = 12
            while (pos + 8 <= bytes.size) {
                val id = String(bytes, pos, 4, Charsets.US_ASCII)
                val chunkSize = ByteBuffer.wrap(bytes, pos + 4, 4).order(ByteOrder.LITTLE_ENDIAN).int
                if (id == "data") {
                    val dataStart = pos + 8
                    val dataEnd = minOf(bytes.size, dataStart + chunkSize.coerceAtLeast(0))
                    return bytes.copyOfRange(dataStart, dataEnd) to "audio/pcm;rate=$sampleRate"
                }
                pos += 8 + chunkSize.coerceAtLeast(0)
            }
            return bytes.copyOfRange(44, bytes.size) to "audio/pcm;rate=$sampleRate"
        }
        return bytes to mimeType
    }
}
