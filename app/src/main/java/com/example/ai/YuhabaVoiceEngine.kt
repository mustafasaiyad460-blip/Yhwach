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
private const val YUHABA_STYLE_DIRECTION = "Speak in a slow, deep, commanding, regal tone."
private const val GEMINI_TTS_TIMEOUT_MS = 12_000L

/**
 * Deep regal voice synthesizer for Yuhaba (Yhwach):
 * 1. Primary: Gemini TTS (`gemini-2.5-flash-tts` / `gemini-3.1-flash-tts-preview`) with prebuilt
 *    voice `Algenib` directed with: "Speak in a slow, deep, commanding, regal tone."
 *    Decoded PCM audio routes through `AudioPipelineManager`'s real-time RMS analyzer to drive
 *    the lower-lip mouth animation in exact sync with the voice.
 * 2. Automatic Fallback: On Gemini TTS timeout or failure, seamlessly falls back to native
 *    Android `TextToSpeech` set to deep pitch (`0.6f`) and slow regal rate (`0.85f`), emitting
 *    live synchronized speech amplitude so Yuhaba still speaks audibly and animates his lower lip.
 */
class YuhabaVoiceEngine(
    context: Context,
    private val audioPipeline: AudioPipelineManager,
    private val directClient: DirectGeminiApiClient,
    private val onLog: (stage: String, detail: String, severity: LogSeverity) -> Unit,
    private val onVoiceSourceChanged: (String) -> Unit
) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val appContext = context.applicationContext

    private val _isFallbackSpeaking = MutableStateFlow(false)
    val isFallbackSpeaking: StateFlow<Boolean> = _isFallbackSpeaking.asStateFlow()

    private val _fallbackSpeechLevel = MutableStateFlow(0f)
    val fallbackSpeechLevel: StateFlow<Float> = _fallbackSpeechLevel.asStateFlow()

    private val ttsReady = AtomicBoolean(false)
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
                    configureDeepRegalTtsVoice()
                    onLog("Voice Fallback Ready", "Android TextToSpeech ready (pitch=0.60, rate=0.85)", LogSeverity.AUDIO)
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
                    wordPulseBoost = 0.88f
                }

                override fun onDone(utteranceId: String?) {
                    stopFallbackAmplitudeWave()
                }

                @Deprecated("Deprecated in Java")
                override fun onError(utteranceId: String?) {
                    stopFallbackAmplitudeWave()
                }

                override fun onError(utteranceId: String?, errorCode: Int) {
                    stopFallbackAmplitudeWave()
                }

                override fun onStop(utteranceId: String?, interrupted: Boolean) {
                    stopFallbackAmplitudeWave()
                }
            })
        } catch (e: Exception) {
            Log.w(TAG, "Unable to initialize Android TextToSpeech", e)
        }
    }

    private fun configureDeepRegalTtsVoice() {
        val tts = androidTts ?: return
        try {
            tts.language = Locale.US
            tts.setPitch(0.6f)
            tts.setSpeechRate(0.85f)
            val voices = tts.voices.orEmpty()
            val deepMaleVoice = voices.firstOrNull { v ->
                !v.isNetworkConnectionRequired &&
                    v.locale.language == "en" &&
                    (v.name.contains("male", ignoreCase = true) ||
                        v.name.contains("en-us-x-iol", ignoreCase = true) ||
                        v.name.contains("en-us-x-iom", ignoreCase = true) ||
                        v.name.contains("en-gb-x-rjs", ignoreCase = true) ||
                        v.name.contains("-m-", ignoreCase = true))
            }
            if (deepMaleVoice != null) {
                tts.voice = deepMaleVoice
            }
        } catch (e: Exception) {
            Log.w(TAG, "Could not configure deep TTS voice", e)
        }
    }

    fun speakReply(text: String, config: GeminiApiConfig) {
        val cleanText = sanitizeForSpeech(text)
        if (cleanText.isEmpty()) return

        stop()
        audioPipeline.prepareOutputPipeline(AudioPipelineManager.DEFAULT_OUTPUT_SAMPLE_RATE_HZ)

        val voiceName = config.voiceName.ifBlank { GeminiApiConfig.DEFAULT_VOICE_NAME }
        activeSpeakJob = scope.launch {
            try {
                val result = withTimeout(GEMINI_TTS_TIMEOUT_MS) {
                    synthesizeViaGeminiTts(cleanText, config, voiceName)
                }
                val (pcmBytes, pcmMime) = extractPcm16IfWav(result.audioBytes, result.mimeType)
                if (pcmBytes.isNotEmpty()) {
                    onVoiceSourceChanged("Gemini TTS (${result.modelUsed} • $voiceName)")
                    onLog(
                        "Yuhaba Gemini TTS",
                        "Synthesized ${pcmBytes.size}B via ${result.modelUsed} ($voiceName) -> real-time lip-sync analyzer",
                        LogSeverity.AUDIO
                    )
                    audioPipeline.enqueueAudioChunk(pcmBytes, pcmMime)
                    return@launch
                }
                throw IllegalStateException("Gemini TTS returned empty audio.")
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.w(TAG, "Gemini TTS failed/timed out (${e.localizedMessage}); falling back to deep Android TTS", e)
                onLog(
                    "Yuhaba TTS Fallback",
                    "Gemini TTS unavailable -> Android deep TTS (pitch=0.6, rate=0.85)",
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
        val candidateTtsModels = listOf(
            GeminiApiConfig.DEFAULT_TTS_MODEL,
            GeminiApiConfig.FIREBASE_TTS_MODEL
        ).distinct()

        var lastError: Exception? = null
        for (modelName in candidateTtsModels) {
            try {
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
                lastError = IllegalStateException("Firebase TTS $modelName returned no audio part.")
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                lastError = e
            }
        }
        throw (lastError ?: IllegalStateException("Firebase Gemini TTS failed."))
    }

    private fun speakViaAndroidTtsFallback(text: String) {
        val tts = androidTts
        if (tts == null || !ttsReady.get()) {
            onVoiceSourceChanged("Fallback TTS unavailable")
            return
        }

        onVoiceSourceChanged("Device Deep Voice (pitch 0.6 • rate 0.85)")
        tts.setPitch(0.6f)
        tts.setSpeechRate(0.85f)
        val params = Bundle().apply {
            putFloat(TextToSpeech.Engine.KEY_PARAM_VOLUME, 1.0f)
        }
        val utteranceId = "yuhaba-${UUID.randomUUID()}"
        val status = tts.speak(text, TextToSpeech.QUEUE_FLUSH, params, utteranceId)
        if (status != TextToSpeech.SUCCESS) {
            stopFallbackAmplitudeWave()
        }
    }

    private fun startFallbackAmplitudeWave() {
        fallbackAmplitudeJob?.cancel()
        fallbackAmplitudeJob = scope.launch {
            var phase = 0.0
            while (isActive && _isFallbackSpeaking.value) {
                val baseSyllable = (0.35 + 0.30 * abs(sin(phase * 1.9)) + 0.20 * abs(sin(phase * 4.3))).toFloat()
                val boost = wordPulseBoost
                wordPulseBoost = (wordPulseBoost * 0.72f).coerceAtLeast(0f)
                val target = (baseSyllable * 0.75f + boost * 0.45f).coerceIn(0.12f, 0.96f)
                _fallbackSpeechLevel.value = (_fallbackSpeechLevel.value * 0.35f + target * 0.65f).coerceIn(0f, 1f)
                phase += 0.16
                delay(32L)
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
            .take(550)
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
