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
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.Locale
import java.util.UUID
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.sin

private const val TAG = "YuhabaVoiceEngine"

/**
 * Bleach Yhwach (Quincy King) vocal direction for Gemini TTS (Algenib deep gravelly voice).
 */
private const val YHWACH_VOICE_DIRECTION =
    "Speak as Yhwach, the Almighty Quincy King from Bleach: an ultra-deep, bass-heavy, gravelly, calm, commanding regal male voice with resonant presence and clear natural pacing. Read the following text aloud in its exact language without adding extra words:"

private const val FIREBASE_TTS_TIMEOUT_MS = 9_500L
private const val DIRECT_TTS_TIMEOUT_MS = 11_000L
private const val TTS_START_WATCHDOG_MS = 1_800L

// Deep Bleach-Yhwach character tuning for on-device Android TextToSpeech fallback
private const val YHWACH_DEEP_PITCH = 0.62f
private const val YHWACH_REGAL_RATE = 0.96f

/**
 * Bulletproof Yhwach (Bleach) Deep Voice Engine:
 * 1. Primary: Gemini TTS (`Algenib` deep gravelly male voice via `gemini-2.5-flash-preview-tts` /
 *    `gemini-3.1-flash-tts-preview`) with Yhwach Quincy King style direction, loudness-normalized
 *    PCM16 playback (with warm bass presence), and MediaPlayer support for compressed streams.
 * 2. Guaranteed Audible Fallback: Native Android `TextToSpeech` executed on `Dispatchers.Main`
 *    with `USAGE_MEDIA` loudspeaker routing, deep Yhwach pitch (0.62x) & commanding pace (0.96x),
 *    strictly verified installed voices (never `KEY_FEATURE_NOT_INSTALLED`), automatic Devanagari->
 *    Hinglish phonetic fallback whenever Hindi TTS voice pack is absent (eliminating silent English
 *    TTS reads of Devanagari!), AND a 1.8s start watchdog that auto-retries on default voice.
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
    private var ttsStartWatchdogJob: Job? = null

    @Volatile
    private var currentUtteranceId: String? = null
    @Volatile
    private var pendingRawText: String? = null
    @Volatile
    private var retriedWithSystemDefault: Boolean = false
    @Volatile
    private var wordPulseBoost: Float = 0f

    init {
        scope.launch(Dispatchers.Main) {
            initAndroidTtsOnMain(preferGoogleEngine = true)
        }
    }

    private fun initAndroidTtsOnMain(preferGoogleEngine: Boolean) {
        try {
            val listener = TextToSpeech.OnInitListener { status ->
                if (status == TextToSpeech.SUCCESS) {
                    ttsReady.set(true)
                    androidTts?.setAudioAttributes(speechAudioAttributes)
                    attachTtsProgressListener()
                    onLog(
                        "Deep Voice Ready",
                        "Android TTS active (loudspeaker USAGE_MEDIA, Yhwach pitch=$YHWACH_DEEP_PITCH, rate=$YHWACH_REGAL_RATE)",
                        LogSeverity.AUDIO
                    )
                    val queued = pendingRawText
                    if (!queued.isNullOrBlank()) {
                        scope.launch {
                            speakViaAndroidTtsFallback(queued, forceSystemDefaultVoice = false)
                        }
                    }
                } else if (preferGoogleEngine) {
                    // Retry with platform default engine if com.google.android.tts isn't present
                    ttsReady.set(false)
                    runCatching { androidTts?.shutdown() }
                    androidTts = null
                    initAndroidTtsOnMain(preferGoogleEngine = false)
                } else {
                    ttsReady.set(false)
                    onLog("TTS Init Error", "Android TextToSpeech init failed (status=$status)", LogSeverity.ERROR)
                }
            }

            androidTts = if (preferGoogleEngine) {
                TextToSpeech(appContext, listener, "com.google.android.tts")
            } else {
                TextToSpeech(appContext, listener)
            }
        } catch (e: Exception) {
            Log.w(TAG, "Unable to initialize Android TextToSpeech (google=$preferGoogleEngine)", e)
            if (preferGoogleEngine) {
                initAndroidTtsOnMain(preferGoogleEngine = false)
            }
        }
    }

    private fun attachTtsProgressListener() {
        androidTts?.setOnUtteranceProgressListener(object : UtteranceProgressListener() {
            override fun onStart(utteranceId: String?) {
                ttsStartWatchdogJob?.cancel()
                _isFallbackSpeaking.value = true
                startFallbackAmplitudeWave()
            }

            override fun onRangeStart(utteranceId: String?, start: Int, end: Int, frame: Int) {
                wordPulseBoost = 0.88f
            }

            override fun onDone(utteranceId: String?) {
                if (utteranceId != null && currentUtteranceId != null && utteranceId != currentUtteranceId) {
                    return
                }
                ttsStartWatchdogJob?.cancel()
                pendingRawText = null
                retriedWithSystemDefault = false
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
                ttsStartWatchdogJob?.cancel()
                stopFallbackAmplitudeWave()
                abandonAudioFocus()
            }
        })
    }

    private fun handleTtsPlaybackError(errorCode: Int) {
        ttsStartWatchdogJob?.cancel()
        Log.e(TAG, "Android TTS playback error code=$errorCode")
        onLog("TTS Error", "Android TTS errorCode=$errorCode", LogSeverity.ERROR)
        val raw = pendingRawText
        if (!retriedWithSystemDefault && !raw.isNullOrBlank()) {
            retriedWithSystemDefault = true
            onLog("TTS Auto-Retry", "Retrying with default loudspeaker voice + Hinglish phonetics", LogSeverity.AUDIO)
            scope.launch {
                speakViaAndroidTtsFallback(raw, forceSystemDefaultVoice = true)
            }
            return
        }
        pendingRawText = null
        retriedWithSystemDefault = false
        stopFallbackAmplitudeWave()
        abandonAudioFocus()
        onFallbackUtteranceFinished()
    }

    private fun prepareLoudspeakerRouting() {
        val am = audioManager ?: return
        try {
            if (am.mode != AudioManager.MODE_NORMAL) {
                am.mode = AudioManager.MODE_NORMAL
            }
            @Suppress("DEPRECATION")
            if (am.isSpeakerphoneOn.not() && !am.isWiredHeadsetOn && !am.isBluetoothA2dpOn) {
                // Keep normal media loudspeaker routing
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
     * Configures Android TTS strictly with a GUARANTEED locally-installed deep voice.
     * Returns true ONLY if an actually installed Hindi (`hi`) voice is active; otherwise returns
     * false so caller converts Devanagari -> Hinglish phonetics and English TTS speaks it audibly!
     */
    private fun configureInstalledDeepVoice(preferHindi: Boolean, forceSystemDefaultVoice: Boolean): Boolean {
        val tts = androidTts ?: return false
        return try {
            tts.setAudioAttributes(speechAudioAttributes)
            tts.setPitch(YHWACH_DEEP_PITCH)
            tts.setSpeechRate(YHWACH_REGAL_RATE)

            if (forceSystemDefaultVoice) {
                tts.language = Locale.US
                tts.defaultVoice?.let { def ->
                    if (!def.features.orEmpty().contains(TextToSpeech.Engine.KEY_FEATURE_NOT_INSTALLED)) {
                        tts.voice = def
                    }
                }
                return false // Force phonetic Latin for Devanagari on default retry so it's NEVER silent!
            }

            val allInstalled = tts.voices.orEmpty().filter { v ->
                !v.isNetworkConnectionRequired &&
                    !v.features.orEmpty().contains(TextToSpeech.Engine.KEY_FEATURE_NOT_INSTALLED)
            }

            if (preferHindi) {
                val installedHindi = allInstalled.filter { it.locale.language.equals("hi", ignoreCase = true) }
                if (installedHindi.isNotEmpty()) {
                    tts.language = Locale("hi", "IN")
                    val deepHindiMale = installedHindi.firstOrNull { v ->
                        v.name.contains("hid", ignoreCase = true) ||
                            v.name.contains("hie", ignoreCase = true) ||
                            v.name.contains("male", ignoreCase = true) ||
                            v.name.contains("-m-", ignoreCase = true)
                    } ?: installedHindi.first()
                    tts.voice = deepHindiMale
                    onLog("Deep Hindi Voice", "Selected installed Hindi voice: ${deepHindiMale.name}", LogSeverity.AUDIO)
                    return true
                }
            }

            // Use English (preferring en-IN or en-US deep male installed voice)
            val enLocale = if (tts.isLanguageAvailable(Locale("en", "IN")) >= TextToSpeech.LANG_AVAILABLE) {
                Locale("en", "IN")
            } else {
                Locale.US
            }
            tts.language = enLocale

            val installedEnglish = allInstalled.filter { it.locale.language.equals("en", ignoreCase = true) }
            val deepEnglishMale = installedEnglish.firstOrNull { v ->
                v.name.contains("en-us-x-iol", ignoreCase = true) ||
                    v.name.contains("en-us-x-iom", ignoreCase = true) ||
                    v.name.contains("en-gb-x-rjs", ignoreCase = true) ||
                    v.name.contains("en-in-x-end", ignoreCase = true) ||
                    v.name.contains("en-in-x-ene", ignoreCase = true) ||
                    v.name.contains("male", ignoreCase = true) ||
                    v.name.contains("-m-", ignoreCase = true)
            } ?: installedEnglish.firstOrNull { it.locale.country.equals("IN", ignoreCase = true) }
                ?: installedEnglish.firstOrNull()

            if (deepEnglishMale != null) {
                tts.voice = deepEnglishMale
                onLog("Deep Voice", "Selected installed voice: ${deepEnglishMale.name}", LogSeverity.AUDIO)
            }
            false
        } catch (e: Exception) {
            Log.w(TAG, "Could not configure deep TTS voice", e)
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
            activeSpeakJob = scope.launch {
                speakViaAndroidTtsFallback(cleanText, forceSystemDefaultVoice = false)
            }
            return
        }

        activeSpeakJob = scope.launch {
            try {
                onVoiceSourceChanged("Generating Yhwach Voice ($voiceName)…")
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
                    onVoiceSourceChanged("Yhwach Gemini Voice (${result.modelUsed} • $voiceName)")
                    onLog("Yhwach Gemini TTS", "Playing ${result.mimeType} (${result.audioBytes.size / 1024}KB) via MediaPlayer", LogSeverity.AUDIO)
                    audioPipeline.pauseOutputForExternalSpeech()
                    playCompressedAudioViaMediaPlayer(result.audioBytes, mimeLower)
                    return@launch
                }

                val parsed = extractPcm16FromBytes(result.audioBytes, result.mimeType)
                if (parsed != null && parsed.first.isNotEmpty()) {
                    // Normalize loudness & enrich deep bass presence so Yhwach sounds booming on phone speakers!
                    val boostedPcm = normalizeAndWarmPcm16(parsed.first)
                    audioPipeline.prepareOutputPipeline(audioPipeline.parseSampleRateFromMime(parsed.second))
                    onVoiceSourceChanged("Yhwach Deep Voice (${result.modelUsed} • $voiceName)")
                    onLog(
                        "Yhwach Gemini TTS",
                        "Playing ${boostedPcm.size / 1024}KB deep PCM via ${result.modelUsed} ($voiceName)",
                        LogSeverity.AUDIO
                    )
                    audioPipeline.enqueueAudioChunk(boostedPcm, parsed.second)
                    return@launch
                }

                audioPipeline.pauseOutputForExternalSpeech()
                playCompressedAudioViaMediaPlayer(result.audioBytes, mimeLower)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                val msg = e.localizedMessage.orEmpty().lowercase()
                // Only open circuit breaker on permanent model unavailability (404/400/unsupported), NOT on transient timeouts!
                val isPermanentModelMiss = "404" in msg || "not found" in msg ||
                    "unsupported" in msg || "no longer" in msg
                if (isPermanentModelMiss) {
                    if (useCustomKey) directTtsCircuitOpen.set(true) else firebaseTtsCircuitOpen.set(true)
                }
                Log.w(TAG, "Gemini TTS fallback (${e.localizedMessage}) -> Deep Yhwach Device Voice")
                onLog(
                    "Yhwach Deep Fallback",
                    "Gemini TTS skipped (${e.localizedMessage?.take(60)}) -> Loudspeaker Deep Voice (pitch=$YHWACH_DEEP_PITCH)",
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
        val tmpFile = File(appContext.cacheDir, "yhwach_voice_${System.currentTimeMillis()}.$ext")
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
                styleDirection = YHWACH_VOICE_DIRECTION
            )
        }

        val prompt = "$YHWACH_VOICE_DIRECTION\n\n$text"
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

    private suspend fun speakViaAndroidTtsFallback(rawText: String, forceSystemDefaultVoice: Boolean) {
        audioPipeline.pauseOutputForExternalSpeech()
        prepareLoudspeakerRouting()

        withContext(Dispatchers.Main) {
            val tts = androidTts
            if (tts == null || !ttsReady.get()) {
                pendingRawText = rawText
                onVoiceSourceChanged("Starting Yhwach Deep Voice…")
                if (tts == null) initAndroidTtsOnMain(preferGoogleEngine = true)
                return@withContext
            }

            val hasHindiScript = containsDevanagari(rawText)
            val hindiVoiceInstalled = configureInstalledDeepVoice(
                preferHindi = hasHindiScript,
                forceSystemDefaultVoice = forceSystemDefaultVoice
            )

            // CRITICAL: NEVER send Devanagari Unicode to an English voice (causes 100% silence!).
            val speakableText = if (hasHindiScript && !hindiVoiceInstalled) {
                transliterateDevanagariToPhoneticLatin(rawText).ifBlank { rawText }
            } else {
                rawText
            }

            pendingRawText = rawText
            val langBadge = when {
                hasHindiScript && hindiVoiceInstalled -> "Hindi Bass"
                hasHindiScript -> "Hinglish Bass"
                else -> "Deep Bass"
            }
            onVoiceSourceChanged("Yhwach Device Voice ($langBadge • pitch $YHWACH_DEEP_PITCH)")

            val params = Bundle().apply {
                putFloat(TextToSpeech.Engine.KEY_PARAM_VOLUME, 1.0f)
            }
            val utteranceId = "yhwach-${UUID.randomUUID()}"
            currentUtteranceId = utteranceId

            val status = tts.speak(speakableText, TextToSpeech.QUEUE_FLUSH, params, utteranceId)
            if (status != TextToSpeech.SUCCESS) {
                Log.e(TAG, "tts.speak failed status=$status")
                handleTtsPlaybackError(status)
                return@withContext
            }

            // Watchdog: if OEM TTS silently hangs and never fires onStart() within 1.8s, auto-retry!
            ttsStartWatchdogJob?.cancel()
            ttsStartWatchdogJob = scope.launch {
                delay(TTS_START_WATCHDOG_MS)
                if (!_isFallbackSpeaking.value && currentUtteranceId == utteranceId) {
                    Log.w(TAG, "TTS onStart watchdog expired for $utteranceId; triggering auto-retry")
                    handleTtsPlaybackError(-99)
                }
            }
        }
    }

    /**
     * Peak-normalizes Gemini TTS PCM16 audio to ~88% full-scale with soft bass warmth
     * so Yhwach's voice sounds commanding and clearly audible on mobile speakers.
     */
    private fun normalizeAndWarmPcm16(pcmBytes: ByteArray): ByteArray {
        val len = pcmBytes.size and 1.inv()
        if (len < 4) return pcmBytes

        var maxAbs = 1
        var i = 0
        while (i < len) {
            val lo = pcmBytes[i].toInt() and 0xFF
            val hi = pcmBytes[i + 1].toInt()
            val sample = (hi shl 8) or lo
            val a = abs(sample)
            if (a > maxAbs) maxAbs = a
            i += 2
        }

        // Boost up to 2.2x if the source audio is quiet, targeting 88% full scale
        val targetPeak = 28_800f
        val gain = (targetPeak / maxAbs.toFloat()).coerceIn(1.0f, 2.2f)

        val out = ByteArray(len)
        var prevLowPass = 0f
        i = 0
        while (i < len) {
            val lo = pcmBytes[i].toInt() and 0xFF
            val hi = pcmBytes[i + 1].toInt()
            val sample = ((hi shl 8) or lo).toFloat()
            // Subtle 1-pole low-pass warmth (~18% deep bass shelf) for resonant Yhwach chest voice
            prevLowPass = prevLowPass * 0.86f + sample * 0.14f
            val enriched = (sample + prevLowPass * 0.18f) * gain
            val clamped = enriched.toInt().coerceIn(Short.MIN_VALUE.toInt(), Short.MAX_VALUE.toInt())
            out[i] = (clamped and 0xFF).toByte()
            out[i + 1] = ((clamped shr 8) and 0xFF).toByte()
            i += 2
        }
        return out
    }

    private fun startFallbackAmplitudeWave() {
        fallbackAmplitudeJob?.cancel()
        fallbackAmplitudeJob = scope.launch {
            var phase = 0.0
            while (isActive && _isFallbackSpeaking.value) {
                val baseSyllable = (0.38 + 0.30 * abs(sin(phase * 2.0)) + 0.20 * abs(sin(phase * 4.4))).toFloat()
                val boost = wordPulseBoost
                wordPulseBoost = (wordPulseBoost * 0.70f).coerceAtLeast(0f)
                val target = (baseSyllable * 0.74f + boost * 0.44f).coerceIn(0.16f, 0.94f)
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
        ttsStartWatchdogJob?.cancel()
        ttsStartWatchdogJob = null
        currentUtteranceId = null
        pendingRawText = null
        retriedWithSystemDefault = false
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
            .take(480)
    }

    private fun extractPcm16FromBytes(bytes: ByteArray, mimeType: String): Pair<ByteArray, String>? {
        val mimeLower = mimeType.lowercase()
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
                return null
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

        if ("pcm" in mimeLower && "l16" !in mimeLower) {
            return bytes to mimeType
        }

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
                        i++
                    } else if (next != null && next in matras) {
                        sb.append(matras[next])
                        i++
                    } else if (next != null && (next in consonants || next == 'ं' || next == 'ँ')) {
                        sb.append('a')
                    }
                }
                ch in vowels -> sb.append(vowels[ch])
                ch in matras -> sb.append(matras[ch])
                ch == 'ं' || ch == 'ँ' -> sb.append('n')
                ch == 'ः' -> sb.append('h')
                ch == '।' -> sb.append(". ")
                ch == '़' -> Unit
                else -> sb.append(ch)
            }
            i++
        }
        return sb.toString()
    }
}
