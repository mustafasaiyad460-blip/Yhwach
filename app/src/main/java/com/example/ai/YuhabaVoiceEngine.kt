package com.example.ai

import android.content.Context
import android.media.AudioAttributes
import android.media.AudioFocusRequest
import android.media.AudioManager
import android.media.MediaPlayer
import android.os.Build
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
import java.io.File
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
private const val FALLBACK_TTS_PITCH = 0.76f
private const val FALLBACK_TTS_RATE = 1.02f

/**
 * Bulletproof, audible-first voice synthesizer for Yuhaba (Yhwach):
 * 1. Ensures hardware microphone is released, AudioManager is in MODE_NORMAL, and transient
 *    USAGE_MEDIA audio focus is acquired before playing on the phone loudspeaker.
 * 2. Primary: Gemini TTS (`gemini-3.1-flash-tts-preview` / auto-discovered TTS model) supporting:
 *    - WAV PCM16 & raw PCM16 -> AudioPipelineManager (24kHz AudioTrack + real-time RMS lip-sync)
 *    - Big-endian audio/L16 -> automatic byte-swap to little-endian PCM16
 *    - Compressed audio (MP3/OGG/AAC/M4A) -> native MediaPlayer on loudspeaker
 *    - Session circuit breaker so unavailable Gemini TTS never delays subsequent turns.
 * 3. Rock-Solid Android TextToSpeech Fallback:
 *    - Explicitly sets AudioAttributes(USAGE_MEDIA, CONTENT_TYPE_SPEECH) so voice ALWAYS plays
 *      out of the main loudspeaker (never earpiece/silent stream).
 *    - Filters out un-downloaded voices (`KEY_FEATURE_NOT_INSTALLED`) that silently fail on Android!
 *    - Auto-detects Hindi (Devanagari) vs English, with Devanagari->Hinglish phonetic fallback if
 *      the phone lacks a Hindi TTS language pack, PLUS automatic default-voice retry on TTS error.
 */
class YuhabaVoiceEngine(
    context: Context,
    private val audioPipeline: AudioPipelineManager,
    private val directClient: DirectGeminiApiClient,
    private val onLog: (stage: String, detail: String, severity: LogSeverity) -> Unit,
    private val onVoiceSourceChanged: (String) -> Unit,
    private val onFallbackUtteranceFinished: () -> Unit = {},
    private val onVolumeWarning: (String) -> Unit = {}
) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val appContext = context.applicationContext
    private val audioManager = appContext.getSystemService(Context.AUDIO_SERVICE) as? AudioManager

    private val speechAudioAttributes: AudioAttributes = AudioAttributes.Builder()
        .setUsage(AudioAttributes.USAGE_MEDIA)
        .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
        .build()

    private val _isFallbackSpeaking = MutableStateFlow(false)
    val isFallbackSpeaking: StateFlow<Boolean> = _isFallbackSpeaking.asStateFlow()

    private val _fallbackSpeechLevel = MutableStateFlow(0f)
    val fallbackSpeechLevel: StateFlow<Float> = _fallbackSpeechLevel.asStateFlow()

    private val ttsReady = AtomicBoolean(false)
    private val firebaseTtsCircuitOpen = AtomicBoolean(false)
    private val directTtsCircuitOpen = AtomicBoolean(false)

    private var androidTts: TextToSpeech? = null
    private var mediaPlayer: MediaPlayer? = null
    private var audioFocusRequest: AudioFocusRequest? = null
    private var activeSpeakJob: Job? = null
    private var fallbackAmplitudeJob: Job? = null

    @Volatile
    private var pendingUtteranceText: String? = null
    @Volatile
    private var pendingUtteranceRetriedDefault: Boolean = false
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
                    androidTts?.setAudioAttributes(speechAudioAttributes)
                    onLog(
                        "Device Voice Ready",
                        "Android TTS initialized (USAGE_MEDIA loudspeaker, pitch=$FALLBACK_TTS_PITCH, rate=$FALLBACK_TTS_RATE)",
                        LogSeverity.AUDIO
                    )
                    // If a reply arrived while TTS was still binding, speak it immediately!
                    val queued = pendingUtteranceText
                    if (!queued.isNullOrBlank()) {
                        pendingUtteranceText = null
                        speakViaAndroidTtsFallback(queued, forceSystemDefaultVoice = false)
                    }
                } else {
                    ttsReady.set(false)
                    onLog("TTS Init Error", "Android TextToSpeech init failed with status=$status", LogSeverity.ERROR)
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
                    pendingUtteranceText = null
                    pendingUtteranceRetriedDefault = false
                    stopFallbackAmplitudeWave()
                    abandonAudioFocus()
                    onFallbackUtteranceFinished()
                }

                @Deprecated("Deprecated in Java")
                override fun onError(utteranceId: String?) {
                    handleTtsPlaybackError(-1)
                }

                override fun onError(utteranceId: String?, errorCode: Int) {
                    handleTtsPlaybackError(errorCode)
                }

                override fun onStop(utteranceId: String?, interrupted: Boolean) {
                    stopFallbackAmplitudeWave()
                    abandonAudioFocus()
                }
            })
        } catch (e: Exception) {
            Log.w(TAG, "Unable to initialize Android TextToSpeech", e)
        }
    }

    private fun handleTtsPlaybackError(errorCode: Int) {
        Log.e(TAG, "Android TTS playback error code=$errorCode")
        onLog("TTS Playback Error", "Android TTS errorCode=$errorCode", LogSeverity.ERROR)
        val retryText = pendingUtteranceText
        if (!pendingUtteranceRetriedDefault && !retryText.isNullOrBlank()) {
            pendingUtteranceRetriedDefault = true
            onLog("TTS Auto-Retry", "Retrying speech with system default voice", LogSeverity.AUDIO)
            speakViaAndroidTtsFallback(retryText, forceSystemDefaultVoice = true)
            return
        }
        pendingUtteranceText = null
        pendingUtteranceRetriedDefault = false
        stopFallbackAmplitudeWave()
        abandonAudioFocus()
        onFallbackUtteranceFinished()
    }

    private fun prepareLoudspeakerRouting() {
        val am = audioManager ?: return
        try {
            // Ensure device is NOT stuck in MODE_IN_COMMUNICATION (which routes audio to earpiece!)
            if (am.mode != AudioManager.MODE_NORMAL) {
                am.mode = AudioManager.MODE_NORMAL
            }
            val currentVol = am.getStreamVolume(AudioManager.STREAM_MUSIC)
            if (currentVol == 0) {
                onLog("Volume Muted", "Phone media volume is 0 — please raise volume to hear Yhwach", LogSeverity.ERROR)
                onVolumeWarning("Phone media volume is muted (0%). Turn up volume to hear Yhwach.")
            }

            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                val req = AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN_TRANSIENT_MAY_DUCK)
                    .setAudioAttributes(speechAudioAttributes)
                    .setAcceptsDelayedFocusGain(false)
                    .build()
                audioFocusRequest = req
                am.requestAudioFocus(req)
            } else {
                @Suppress("DEPRECATION")
                am.requestAudioFocus(
                    null,
                    AudioManager.STREAM_MUSIC,
                    AudioManager.AUDIOFOCUS_GAIN_TRANSIENT_MAY_DUCK
                )
            }
        } catch (e: Exception) {
            Log.w(TAG, "Could not configure loudspeaker routing", e)
        }
    }

    private fun abandonAudioFocus() {
        val am = audioManager ?: return
        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                audioFocusRequest?.let { am.abandonAudioFocusRequest(it) }
                audioFocusRequest = null
            } else {
                @Suppress("DEPRECATION")
                am.abandonAudioFocus(null)
            }
        } catch (_: Exception) {
        }
    }

    private fun containsDevanagari(text: String): Boolean {
        for (ch in text) {
            if (ch in '\u0900'..'\u097F') return true
        }
        return false
    }

    /**
     * Configures Android TTS safely:
     * - Always enforces USAGE_MEDIA loudspeaker AudioAttributes.
     * - NEVER assigns an uninstalled (`KEY_FEATURE_NOT_INSTALLED`) or network-only voice!
     * - Returns true if Hindi (`hi-IN`) is actually installed & supported on this phone.
     */
    private fun configureInstalledVoice(preferHindi: Boolean, forceSystemDefaultVoice: Boolean): Boolean {
        val tts = androidTts ?: return false
        return try {
            tts.setAudioAttributes(speechAudioAttributes)
            tts.setPitch(FALLBACK_TTS_PITCH)
            tts.setSpeechRate(FALLBACK_TTS_RATE)

            if (forceSystemDefaultVoice) {
                tts.defaultVoice?.let { tts.voice = it }
                return !preferHindi
            }

            val hindiLocale = Locale("hi", "IN")
            val indianEnglishLocale = Locale("en", "IN")

            val targetLocale: Locale
            val hindiSupported: Boolean
            if (preferHindi) {
                val hiStatus = tts.isLanguageAvailable(hindiLocale)
                if (hiStatus >= TextToSpeech.LANG_AVAILABLE) {
                    tts.language = hindiLocale
                    targetLocale = hindiLocale
                    hindiSupported = true
                } else {
                    // Phone doesn't have Hindi TTS pack installed -> fall back to Indian/US English
                    val enInStatus = tts.isLanguageAvailable(indianEnglishLocale)
                    targetLocale = if (enInStatus >= TextToSpeech.LANG_AVAILABLE) indianEnglishLocale else Locale.US
                    tts.language = targetLocale
                    hindiSupported = false
                }
            } else {
                val enInStatus = tts.isLanguageAvailable(indianEnglishLocale)
                targetLocale = if (enInStatus >= TextToSpeech.LANG_AVAILABLE) indianEnglishLocale else Locale.US
                tts.language = targetLocale
                hindiSupported = false
            }

            // ONLY pick a voice that is actually installed locally (never notInstalled!)
            val installedVoices = tts.voices.orEmpty().filter { v ->
                !v.isNetworkConnectionRequired &&
                    !v.features.orEmpty().contains(TextToSpeech.Engine.KEY_FEATURE_NOT_INSTALLED) &&
                    v.locale.language.equals(targetLocale.language, ignoreCase = true)
            }

            val preferredMale = installedVoices.firstOrNull { v ->
                v.name.contains("male", ignoreCase = true) ||
                    v.name.contains("iol", ignoreCase = true) ||
                    v.name.contains("iom", ignoreCase = true) ||
                    v.name.contains("hid", ignoreCase = true) ||
                    v.name.contains("hie", ignoreCase = true) ||
                    v.name.contains("rjs", ignoreCase = true) ||
                    v.name.contains("-m-", ignoreCase = true)
            }

            // Only override tts.voice if we found a guaranteed-installed male voice;
            // otherwise let Android TTS use its own verified default voice for targetLocale!
            if (preferredMale != null) {
                tts.voice = preferredMale
            }

            hindiSupported
        } catch (e: Exception) {
            Log.w(TAG, "Could not configure installed TTS voice", e)
            false
        }
    }

    fun speakReply(text: String, config: GeminiApiConfig) {
        val cleanText = sanitizeForSpeech(text)
        if (cleanText.isEmpty()) {
            onFallbackUtteranceFinished()
            return
        }

        stop()
        // CRITICAL: Ensure microphone is completely stopped and released before speaking!
        audioPipeline.stopMicrophoneCapture()
        prepareLoudspeakerRouting()

        val voiceName = config.voiceName.ifBlank { GeminiApiConfig.DEFAULT_VOICE_NAME }
        val useCustomKey = config.mode == GeminiApiMode.CUSTOM_GEMINI_API_KEY && config.hasValidCustomKey

        val circuitOpen = if (useCustomKey) directTtsCircuitOpen.get() else firebaseTtsCircuitOpen.get()
        if (circuitOpen) {
            speakViaAndroidTtsFallback(cleanText, forceSystemDefaultVoice = false)
            return
        }

        activeSpeakJob = scope.launch {
            try {
                val timeoutMs = if (useCustomKey) DIRECT_TTS_TIMEOUT_MS else FIREBASE_TTS_TIMEOUT_MS
                val result = withTimeout(timeoutMs) {
                    synthesizeViaGeminiTts(cleanText, config, voiceName)
                }

                if (result.audioBytes.isEmpty()) {
                    throw IllegalStateException("Gemini TTS returned empty audio.")
                }

                val mimeLower = result.mimeType.lowercase()
                val isCompressedAudio = "mpeg" in mimeLower || "mp3" in mimeLower ||
                    "ogg" in mimeLower || "aac" in mimeLower || "mp4" in mimeLower ||
                    "m4a" in mimeLower || "webm" in mimeLower || "flac" in mimeLower

                if (isCompressedAudio) {
                    onVoiceSourceChanged("Gemini TTS (${result.modelUsed} • $voiceName)")
                    onLog("Yuhaba Gemini TTS", "Playing compressed ${result.mimeType} (${result.audioBytes.size / 1024}KB) via MediaPlayer", LogSeverity.AUDIO)
                    audioPipeline.pauseOutputForExternalSpeech()
                    playCompressedAudioViaMediaPlayer(result.audioBytes, mimeLower)
                    return@launch
                }

                val parsed = extractPcm16FromBytes(result.audioBytes, result.mimeType)
                if (parsed != null && parsed.first.isNotEmpty()) {
                    audioPipeline.prepareOutputPipeline(AudioPipelineManager.DEFAULT_OUTPUT_SAMPLE_RATE_HZ)
                    onVoiceSourceChanged("Gemini TTS (${result.modelUsed} • $voiceName)")
                    onLog(
                        "Yuhaba Gemini TTS",
                        "Playing ${parsed.first.size / 1024}KB PCM via ${result.modelUsed} ($voiceName, ${parsed.second})",
                        LogSeverity.AUDIO
                    )
                    audioPipeline.enqueueAudioChunk(parsed.first, parsed.second)
                    return@launch
                }

                // Unknown/non-PCM WAV container -> fall back to MediaPlayer!
                audioPipeline.pauseOutputForExternalSpeech()
                playCompressedAudioViaMediaPlayer(result.audioBytes, mimeLower)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                val msg = e.localizedMessage.orEmpty().lowercase()
                val isPermanentModelMiss = "404" in msg || "400" in msg || "not found" in msg ||
                    "unsupported" in msg || "no audio" in msg || "403" in msg || "no longer" in msg
                if (isPermanentModelMiss) {
                    if (useCustomKey) directTtsCircuitOpen.set(true) else firebaseTtsCircuitOpen.set(true)
                }
                Log.w(TAG, "Gemini TTS unavailable (${e.localizedMessage}) -> instant Android loudspeaker TTS")
                onLog(
                    "Loudspeaker Voice",
                    "Using instant deep device voice (pitch=$FALLBACK_TTS_PITCH, rate=$FALLBACK_TTS_RATE)",
                    LogSeverity.AUDIO
                )
                speakViaAndroidTtsFallback(cleanText, forceSystemDefaultVoice = false)
            }
        }
    }

    private fun playCompressedAudioViaMediaPlayer(bytes: ByteArray, mimeLower: String) {
        releaseMediaPlayer()
        val ext = when {
            "mp3" in mimeLower || "mpeg" in mimeLower -> "mp3"
            "ogg" in mimeLower -> "ogg"
            "wav" in mimeLower -> "wav"
            "m4a" in mimeLower || "mp4" in mimeLower -> "m4a"
            else -> "bin"
        }
        val tmpFile = File(appContext.cacheDir, "yuhaba_reply_${System.currentTimeMillis()}.$ext")
        tmpFile.writeBytes(bytes)

        val mp = MediaPlayer().apply {
            setAudioAttributes(speechAudioAttributes)
            setVolume(1.0f, 1.0f)
            setDataSource(tmpFile.absolutePath)
            setOnPreparedListener { player ->
                _isFallbackSpeaking.value = true
                startFallbackAmplitudeWave()
                player.start()
            }
            setOnCompletionListener {
                stopFallbackAmplitudeWave()
                abandonAudioFocus()
                runCatching { tmpFile.delete() }
                releaseMediaPlayer()
                onFallbackUtteranceFinished()
            }
            setOnErrorListener { _, what, extra ->
                Log.e(TAG, "MediaPlayer error what=$what extra=$extra")
                stopFallbackAmplitudeWave()
                abandonAudioFocus()
                runCatching { tmpFile.delete() }
                releaseMediaPlayer()
                onFallbackUtteranceFinished()
                true
            }
        }
        mediaPlayer = mp
        mp.prepareAsync()
    }

    private fun releaseMediaPlayer() {
        mediaPlayer?.let { mp ->
            try {
                if (mp.isPlaying) mp.stop()
                mp.release()
            } catch (_: Exception) {
            }
        }
        mediaPlayer = null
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

    private fun speakViaAndroidTtsFallback(text: String, forceSystemDefaultVoice: Boolean) {
        // Pause AudioTrack cleanly so Android TextToSpeech owns the loudspeaker with zero conflict
        audioPipeline.pauseOutputForExternalSpeech()
        prepareLoudspeakerRouting()

        val tts = androidTts
        if (tts == null || !ttsReady.get()) {
            // Queue the text so as soon as TTS finishes binding (a few ms), it speaks immediately!
            pendingUtteranceText = text
            onVoiceSourceChanged("Initializing Device Voice…")
            if (tts == null) initAndroidTts()
            return
        }

        val hasHindiScript = containsDevanagari(text)
        val hindiSupported = configureInstalledVoice(
            preferHindi = hasHindiScript,
            forceSystemDefaultVoice = forceSystemDefaultVoice
        )

        // If the reply is in Devanagari Hindi but this phone has NO Hindi TTS voice pack installed,
        // transliterate Devanagari to Hinglish phonetics so English TTS STILL speaks audibly!
        val speakableText = if (hasHindiScript && !hindiSupported) {
            transliterateDevanagariToPhoneticLatin(text).ifBlank { text }
        } else {
            text
        }

        pendingUtteranceText = speakableText
        val langBadge = when {
            hasHindiScript && hindiSupported -> "Hindi"
            hasHindiScript -> "Hinglish"
            else -> "English"
        }
        onVoiceSourceChanged("Loudspeaker Deep Voice ($langBadge • ${FALLBACK_TTS_RATE}x)")

        val params = Bundle().apply {
            putFloat(TextToSpeech.Engine.KEY_PARAM_VOLUME, 1.0f)
            putInt(TextToSpeech.Engine.KEY_PARAM_STREAM, AudioManager.STREAM_MUSIC)
        }
        val utteranceId = "yuhaba-${UUID.randomUUID()}"
        val status = tts.speak(speakableText, TextToSpeech.QUEUE_FLUSH, params, utteranceId)
        if (status != TextToSpeech.SUCCESS) {
            Log.e(TAG, "tts.speak returned error status=$status")
            if (!forceSystemDefaultVoice) {
                speakViaAndroidTtsFallback(speakableText, forceSystemDefaultVoice = true)
            } else {
                stopFallbackAmplitudeWave()
                abandonAudioFocus()
                onFallbackUtteranceFinished()
            }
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
        pendingUtteranceText = null
        pendingUtteranceRetriedDefault = false
        releaseMediaPlayer()
        try {
            androidTts?.stop()
        } catch (_: Exception) {
        }
        stopFallbackAmplitudeWave()
        abandonAudioFocus()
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

    private fun extractPcm16FromBytes(bytes: ByteArray, mimeType: String): Pair<ByteArray, String>? {
        val mimeLower = mimeType.lowercase()
        // 1. RIFF WAV container
        if (bytes.size > 44 &&
            bytes[0] == 'R'.code.toByte() &&
            bytes[1] == 'I'.code.toByte() &&
            bytes[2] == 'F'.code.toByte() &&
            bytes[3] == 'F'.code.toByte()
        ) {
            val audioFormat = ByteBuffer.wrap(bytes, 20, 2).order(ByteOrder.LITTLE_ENDIAN).short.toInt()
            val sampleRate = ByteBuffer.wrap(bytes, 24, 4).order(ByteOrder.LITTLE_ENDIAN).int
                .takeIf { it in 8_000..96_000 } ?: AudioPipelineManager.DEFAULT_OUTPUT_SAMPLE_RATE_HZ
            val bitsPerSample = ByteBuffer.wrap(bytes, 34, 2).order(ByteOrder.LITTLE_ENDIAN).short.toInt()
            if (audioFormat != 1 || bitsPerSample != 16) {
                return null // Non-PCM16 WAV -> let MediaPlayer decode it
            }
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

        // 2. Raw PCM16 (little-endian)
        if ("pcm" in mimeLower && "l16" !in mimeLower) {
            return bytes to mimeType
        }

        // 3. RFC 2586 audio/L16 (linear 16-bit big-endian unless codec=pcm specifies LE)
        if ("l16" in mimeLower) {
            val sampleRate = audioPipeline.parseSampleRateFromMime(mimeType)
            return if ("codec=pcm" in mimeLower) {
                bytes to "audio/pcm;rate=$sampleRate"
            } else {
                val swapped = ByteArray(bytes.size and 1.inv())
                var i = 0
                while (i + 1 < swapped.size) {
                    swapped[i] = bytes[i + 1]
                    swapped[i + 1] = bytes[i]
                    i += 2
                }
                swapped to "audio/pcm;rate=$sampleRate"
            }
        }

        return null
    }

    /**
     * Lightweight Devanagari -> phonetic Latin transliterator used ONLY when a phone lacks
     * an installed Hindi TTS voice pack, so Hindi replies are STILL spoken audibly instead of silent!
     */
    private fun transliterateDevanagariToPhoneticLatin(input: String): String {
        val sb = StringBuilder(input.length * 2)
        val consonants = mapOf(
            'क' to "k", 'ख' to "kh", 'ग' to "g", 'घ' to "gh", 'ङ' to "ng",
            'च' to "ch", 'छ' to "chh", 'ज' to "j", 'झ' to "jh", 'ञ' to "ny",
            'ट' to "t", 'ठ' to "th", 'ड' to "d", 'ढ' to "dh", 'ण' to "n",
            'त' to "t", 'थ' to "th", 'द' to "d", 'ध' to "dh", 'न' to "n",
            'प' to "p", 'फ' to "ph", 'ब' to "b", 'भ' to "bh", 'म' to "m",
            'य' to "y", 'र' to "r", 'ल' to "l", 'व' to "v", 'श' to "sh",
            'ष' to "sh", 'स' to "s", 'ह' to "h", 'ळ' to "l"
        )
        val vowels = mapOf(
            'अ' to "a", 'आ' to "aa", 'इ' to "i", 'ई' to "ee", 'उ' to "u", 'ऊ' to "oo",
            'ए' to "e", 'ऐ' to "ai", 'ओ' to "o", 'औ' to "au", 'ऋ' to "ri"
        )
        val matras = mapOf(
            'ा' to "aa", 'ि' to "i", 'ी' to "ee", 'ु' to "u", 'ू' to "oo",
            'े' to "e", 'ै' to "ai", 'ो' to "o", 'ौ' to "au", 'ृ' to "ri"
        )

        var i = 0
        while (i < input.length) {
            val ch = input[i]
            when {
                ch in consonants -> {
                    sb.append(consonants[ch])
                    val next = input.getOrNull(i + 1)
                    if (next == '्') {
                        i++ // halant suppresses inherent 'a'
                    } else if (next != null && next in matras) {
                        sb.append(matras[next])
                        i++
                    } else if (next != null && next in consonants || next == 'ं' || next == 'ँ') {
                        sb.append('a')
                    }
                }
                ch in vowels -> sb.append(vowels[ch])
                ch in matras -> sb.append(matras[ch])
                ch == 'ं' || ch == 'ँ' -> sb.append('n')
                ch == 'ः' -> sb.append('h')
                ch == '।' -> sb.append(". ")
                ch == '़' -> Unit // nukta
                else -> sb.append(ch)
            }
            i++
        }
        return sb.toString()
    }
}
