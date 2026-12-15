package com.example.audio

import android.annotation.SuppressLint
import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioRecord
import android.media.AudioTrack
import android.media.MediaRecorder
import android.media.audiofx.AcousticEchoCanceler
import android.media.audiofx.NoiseSuppressor
import android.os.SystemClock
import android.util.Log
import com.example.model.LogSeverity
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import java.io.ByteArrayOutputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.min
import kotlin.math.sin
import kotlin.math.sqrt

private const val TAG = "YhwachAudioPipeline"

data class QueuedPcmChunk(
    val pcmBytes: ByteArray,
    val sampleRateHz: Int,
    val mimeType: String,
    val isDiagnosticTone: Boolean = false
)

/**
 * Low-latency, zero-lag Android audio pipeline:
 * - Smart Utterance Capture (16kHz PCM16 -> WAV) with full-gain MIC source + adaptive noise floor VAD
 *   + instant manual "Send Now" flush so voice input ALWAYS works reliably even in noisy rooms.
 * - Live Streaming Capture for Gemini Live mode.
 * - Persistent sequential AudioTrack emitting throttled 30fps RMS lip-sync amplitude.
 */
class AudioPipelineManager(
    private val onLog: (stage: String, detail: String, severity: LogSeverity) -> Unit
) {
    companion object {
        const val INPUT_SAMPLE_RATE_HZ = 16_000
        const val DEFAULT_OUTPUT_SAMPLE_RATE_HZ = 24_000
        private const val SUBFRAME_DURATION_MS = 25
        private const val SPEAKING_TAIL_HOLD_MS = 160L
        private const val UI_EMIT_MIN_INTERVAL_MS = 33L
        private const val UI_LEVEL_DELTA_EPS = 0.018f
        private val SAMPLE_RATE_REGEX = Regex("rate=(\\d+)", RegexOption.IGNORE_CASE)
    }

    private val audioScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    private val _micLevel = MutableStateFlow(0f)
    val micLevel: StateFlow<Float> = _micLevel.asStateFlow()

    private val _outputAudioLevel = MutableStateFlow(0f)
    val outputAudioLevel: StateFlow<Float> = _outputAudioLevel.asStateFlow()

    private val _isPlayingAudio = MutableStateFlow(false)
    val isPlayingAudio: StateFlow<Boolean> = _isPlayingAudio.asStateFlow()

    private val _audioTrackStateLabel = MutableStateFlow("READY")
    val audioTrackStateLabel: StateFlow<String> = _audioTrackStateLabel.asStateFlow()

    private val _activeOutputSampleRate = MutableStateFlow(DEFAULT_OUTPUT_SAMPLE_RATE_HZ)
    val activeOutputSampleRate: StateFlow<Int> = _activeOutputSampleRate.asStateFlow()

    private val _chunksPlayed = MutableStateFlow(0L)
    val chunksPlayed: StateFlow<Long> = _chunksPlayed.asStateFlow()

    private val isMuted = AtomicBoolean(false)
    private val isInterrupting = AtomicBoolean(false)
    private val forceFlushUtterance = AtomicBoolean(false)
    private val playbackGeneration = AtomicLong(0L)

    private var audioRecord: AudioRecord? = null
    private var echoCanceler: AcousticEchoCanceler? = null
    private var noiseSuppressor: NoiseSuppressor? = null
    private var recordJob: Job? = null

    private val trackLock = Any()
    private var audioTrack: AudioTrack? = null
    private var currentTrackSampleRate = 0
    private var playbackQueue = Channel<Pair<Long, QueuedPcmChunk>>(Channel.UNLIMITED)
    private var playbackJob: Job? = null
    private var speakingTailJob: Job? = null

    fun setMuted(muted: Boolean) {
        isMuted.set(muted)
        if (muted) _micLevel.value = 0f
        onLog("Microphone", if (muted) "Microphone muted" else "Microphone unmuted", LogSeverity.AUDIO)
    }

    fun flushCurrentUtteranceNow() {
        forceFlushUtterance.set(true)
    }

    fun prepareOutputPipeline(sampleRateHz: Int = DEFAULT_OUTPUT_SAMPLE_RATE_HZ): Boolean {
        synchronized(trackLock) {
            val existing = audioTrack
            if (existing != null &&
                existing.state == AudioTrack.STATE_INITIALIZED &&
                currentTrackSampleRate == sampleRateHz
            ) {
                if (existing.playState != AudioTrack.PLAYSTATE_PLAYING) {
                    existing.play()
                }
                _audioTrackStateLabel.value = playStateLabel(existing.playState)
                ensurePlaybackWorkerRunning()
                return true
            }

            releaseAudioTrackLocked()

            val minBufBytes = AudioTrack.getMinBufferSize(
                sampleRateHz,
                AudioFormat.CHANNEL_OUT_MONO,
                AudioFormat.ENCODING_PCM_16BIT
            )
            if (minBufBytes <= 0) {
                onLog("AudioTrack Error", "Invalid min buffer size ($minBufBytes) for ${sampleRateHz}Hz", LogSeverity.ERROR)
                return false
            }

            val bufferBytes = maxOf(minBufBytes * 3, sampleRateHz * 2 / 5)
            val attributes = AudioAttributes.Builder()
                .setUsage(AudioAttributes.USAGE_MEDIA)
                .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
                .build()
            val format = AudioFormat.Builder()
                .setSampleRate(sampleRateHz)
                .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                .setChannelMask(AudioFormat.CHANNEL_OUT_MONO)
                .build()

            return try {
                val track = AudioTrack.Builder()
                    .setAudioAttributes(attributes)
                    .setAudioFormat(format)
                    .setTransferMode(AudioTrack.MODE_STREAM)
                    .setBufferSizeInBytes(bufferBytes)
                    .build()

                if (track.state != AudioTrack.STATE_INITIALIZED) {
                    track.release()
                    _audioTrackStateLabel.value = "INIT_FAILED"
                    onLog("AudioTrack Error", "AudioTrack failed to initialize @ ${sampleRateHz}Hz", LogSeverity.ERROR)
                    return false
                }

                track.setVolume(AudioTrack.getMaxVolume())
                track.play()
                audioTrack = track
                currentTrackSampleRate = sampleRateHz
                _activeOutputSampleRate.value = sampleRateHz
                _audioTrackStateLabel.value = playStateLabel(track.playState)
                ensurePlaybackWorkerRunning()
                true
            } catch (e: Exception) {
                Log.e(TAG, "Failed to create AudioTrack", e)
                _audioTrackStateLabel.value = "ERROR"
                onLog("AudioTrack Error", "Create failed: ${e.localizedMessage}", LogSeverity.ERROR)
                false
            }
        }
    }

    private fun ensurePlaybackWorkerRunning() {
        if (playbackJob?.isActive == true) return
        playbackJob = audioScope.launch {
            for ((gen, chunk) in playbackQueue) {
                if (!isActive) break
                if (gen != playbackGeneration.get()) continue
                playChunkSequentially(gen, chunk)
            }
        }
    }

    fun enqueueAudioChunk(pcmBytes: ByteArray, mimeType: String, isDiagnosticTone: Boolean = false) {
        if (pcmBytes.isEmpty()) return
        val sampleRate = parseSampleRateFromMime(mimeType)
        isInterrupting.set(false)
        ensurePlaybackWorkerRunning()
        val gen = playbackGeneration.get()
        playbackQueue.trySend(
            gen to QueuedPcmChunk(
                pcmBytes = pcmBytes,
                sampleRateHz = sampleRate,
                mimeType = mimeType,
                isDiagnosticTone = isDiagnosticTone
            )
        )
    }

    private suspend fun playChunkSequentially(generation: Long, chunk: QueuedPcmChunk) {
        try {
            if (!prepareOutputPipeline(chunk.sampleRateHz)) {
                onLog("Playback Error", "Output pipeline unavailable (${chunk.pcmBytes.size}B)", LogSeverity.ERROR)
                return
            }

            val track = synchronized(trackLock) { audioTrack } ?: return
            if (track.playState != AudioTrack.PLAYSTATE_PLAYING) {
                track.play()
                _audioTrackStateLabel.value = playStateLabel(track.playState)
            }

            speakingTailJob?.cancel()
            if (!_isPlayingAudio.value) {
                _isPlayingAudio.value = true
            }

            val usableLength = chunk.pcmBytes.size and 1.inv()
            val subframeBytes = ((chunk.sampleRateHz * SUBFRAME_DURATION_MS) / 1000) * 2
            var offset = 0
            var smoothedRms = _outputAudioLevel.value
            var lastEmitMs = 0L
            var lastEmittedVal = smoothedRms

            while (offset < usableLength) {
                if (isInterrupting.get() || generation != playbackGeneration.get()) {
                    _outputAudioLevel.value = 0f
                    return
                }

                val sliceSize = min(subframeBytes, usableLength - offset)
                val rms = computePcm16RmsNormalized(chunk.pcmBytes, offset, sliceSize)
                smoothedRms = if (rms > smoothedRms) {
                    smoothedRms * 0.35f + rms * 0.65f
                } else {
                    smoothedRms * 0.65f + rms * 0.35f
                }
                val clamped = smoothedRms.coerceIn(0f, 1f)
                val now = SystemClock.elapsedRealtime()
                if (now - lastEmitMs >= UI_EMIT_MIN_INTERVAL_MS && abs(clamped - lastEmittedVal) >= UI_LEVEL_DELTA_EPS) {
                    _outputAudioLevel.value = clamped
                    lastEmitMs = now
                    lastEmittedVal = clamped
                }

                val written = synchronized(trackLock) {
                    val activeTrack = audioTrack
                    if (activeTrack != null && activeTrack.state == AudioTrack.STATE_INITIALIZED) {
                        activeTrack.write(chunk.pcmBytes, offset, sliceSize, AudioTrack.WRITE_BLOCKING)
                    } else {
                        AudioTrack.ERROR_INVALID_OPERATION
                    }
                }
                if (written < 0) {
                    onLog("Playback Error", "AudioTrack.write failed with code $written", LogSeverity.ERROR)
                    break
                }
                offset += sliceSize
            }

            _chunksPlayed.value = _chunksPlayed.value + 1

            speakingTailJob?.cancel()
            speakingTailJob = audioScope.launch {
                delay(SPEAKING_TAIL_HOLD_MS)
                if (generation == playbackGeneration.get()) {
                    _outputAudioLevel.value = 0f
                    if (_isPlayingAudio.value) {
                        _isPlayingAudio.value = false
                    }
                }
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.e(TAG, "Error during sequential PCM playback", e)
            onLog("Playback Error", e.localizedMessage ?: "Unknown playback failure", LogSeverity.ERROR)
            _outputAudioLevel.value = 0f
            _isPlayingAudio.value = false
        }
    }

    fun interruptPlayback() {
        isInterrupting.set(true)
        playbackGeneration.incrementAndGet()
        speakingTailJob?.cancel()
        while (playbackQueue.tryReceive().isSuccess) {
            // drain queued chunks
        }
        synchronized(trackLock) {
            val track = audioTrack
            if (track != null && track.state == AudioTrack.STATE_INITIALIZED) {
                try {
                    track.pause()
                    track.flush()
                    track.play()
                    _audioTrackStateLabel.value = playStateLabel(track.playState)
                } catch (e: Exception) {
                    Log.e(TAG, "Failed to flush AudioTrack on interrupt", e)
                }
            }
        }
        _outputAudioLevel.value = 0f
        _isPlayingAudio.value = false
    }

    fun playDiagnosticTone() {
        val sampleRate = _activeOutputSampleRate.value.takeIf { it > 0 } ?: DEFAULT_OUTPUT_SAMPLE_RATE_HZ
        val durationMs = 480
        val totalSamples = (sampleRate * durationMs) / 1000
        val fadeSamples = (sampleRate * 25) / 1000
        val pcmBuffer = ByteBuffer.allocate(totalSamples * 2).order(ByteOrder.LITTLE_ENDIAN)

        for (i in 0 until totalSamples) {
            val envelope = when {
                i < fadeSamples -> i.toDouble() / fadeSamples
                i > totalSamples - fadeSamples -> (totalSamples - i).toDouble() / fadeSamples
                else -> 1.0
            }
            val sample = (sin(2.0 * PI * 440.0 * i / sampleRate) * 0.48 * envelope * Short.MAX_VALUE)
                .toInt()
                .coerceIn(Short.MIN_VALUE.toInt(), Short.MAX_VALUE.toInt())
                .toShort()
            pcmBuffer.putShort(sample)
        }
        enqueueAudioChunk(pcmBuffer.array(), "audio/pcm;rate=$sampleRate", isDiagnosticTone = true)
    }

    /**
     * Fast, ultra-reliable Smart Voice Capture with adaptive noise floor VAD:
     * - Opens MIC (full gain) with automatic fallback to VOICE_RECOGNITION / VOICE_COMMUNICATION.
     * - Keeps a 360ms pre-roll ring buffer so initial syllables are never clipped.
     * - Auto-submits cleanly after ~950ms of silence OR immediately on flushCurrentUtteranceNow().
     * - Outputs a standard 16kHz PCM16 mono WAV byte array for direct Gemini multimodal understanding.
     */
    @SuppressLint("MissingPermission")
    fun startUtteranceCapture(
        onSpeechDetectedChanged: (Boolean) -> Unit,
        onUtteranceCaptured: suspend (ByteArray) -> Unit,
        onCaptureError: (String) -> Unit
    ): Boolean {
        stopMicrophoneCapture()
        forceFlushUtterance.set(false)

        val recorder = openBestAudioRecord(preferCommunicationSource = false)
        if (recorder == null) {
            onCaptureError("Unable to open device microphone. Please check microphone permission.")
            return false
        }

        audioRecord = recorder
        try {
            recorder.startRecording()
        } catch (e: Exception) {
            stopMicrophoneCapture()
            onCaptureError("Failed to start microphone recording: ${e.localizedMessage}")
            return false
        }

        onLog("Smart Mic Active", "Listening @ 16kHz mono (adaptive VAD + instant send)", LogSeverity.AUDIO)

        recordJob = audioScope.launch {
            val frameBytes = 1280 // 40ms @ 16kHz mono PCM16
            val readBuffer = ByteArray(frameBytes)
            val preRollFrames = ArrayDeque<ByteArray>(10)
            val utteranceStream = ByteArrayOutputStream(64 * 1024)

            var noiseFloor = 0.018f
            var calibrationFrames = 0
            var consecutiveSpeechFrames = 0
            var isCapturingSpeech = false
            var speechStartMs = 0L
            var lastVoiceMs = 0L
            var smoothedMic = 0f
            var lastEmitMs = 0L
            var lastEmittedMic = 0f

            try {
                while (isActive && recorder.recordingState == AudioRecord.RECORDSTATE_RECORDING) {
                    val bytesRead = recorder.read(readBuffer, 0, readBuffer.size)
                    if (bytesRead <= 0) {
                        delay(10L)
                        continue
                    }

                    if (isMuted.get()) {
                        if (_micLevel.value != 0f) _micLevel.value = 0f
                        continue
                    }

                    val chunkCopy = readBuffer.copyOf(bytesRead)
                    val rawRms = computeRawRms(chunkCopy, 0, bytesRead)
                    val normalizedLevel = ((rawRms - 0.008f).coerceAtLeast(0f) * 5.2f).coerceIn(0f, 1f)
                    smoothedMic = smoothedMic * 0.50f + normalizedLevel * 0.50f

                    val now = SystemClock.elapsedRealtime()
                    if (now - lastEmitMs >= UI_EMIT_MIN_INTERVAL_MS && abs(smoothedMic - lastEmittedMic) >= UI_LEVEL_DELTA_EPS) {
                        _micLevel.value = smoothedMic
                        lastEmitMs = now
                        lastEmittedMic = smoothedMic
                    }

                    // Adaptive noise floor calibration during silence
                    if (!isCapturingSpeech) {
                        if (calibrationFrames < 6) {
                            noiseFloor = if (calibrationFrames == 0) rawRms else (noiseFloor * 0.7f + rawRms * 0.3f)
                            calibrationFrames++
                        } else if (rawRms < noiseFloor * 1.8f) {
                            noiseFloor = (noiseFloor * 0.94f + rawRms * 0.06f).coerceIn(0.006f, 0.085f)
                        }
                    }

                    val speechThreshold = maxOf(0.022f, noiseFloor * 2.15f).coerceAtMost(0.14f)
                    val isSpeechFrame = rawRms >= speechThreshold

                    if (!isCapturingSpeech) {
                        preRollFrames.addLast(chunkCopy)
                        while (preRollFrames.size > 9) preRollFrames.removeFirst()

                        if (isSpeechFrame) {
                            consecutiveSpeechFrames++
                        } else {
                            consecutiveSpeechFrames = 0
                        }

                        // Trigger speech capture after 2 voiced frames (~80ms) OR manual flush if user spoke
                        if (consecutiveSpeechFrames >= 2 || forceFlushUtterance.get()) {
                            isCapturingSpeech = true
                            speechStartMs = now
                            lastVoiceMs = now
                            utteranceStream.reset()
                            for (pre in preRollFrames) {
                                utteranceStream.write(pre)
                            }
                            preRollFrames.clear()
                            onSpeechDetectedChanged(true)
                        }
                    } else {
                        utteranceStream.write(chunkCopy)
                        if (isSpeechFrame) {
                            lastVoiceMs = now
                        }

                        val speechDurationMs = now - speechStartMs
                        val silenceDurationMs = now - lastVoiceMs
                        val manualFlush = forceFlushUtterance.getAndSet(false)

                        val shouldFinish = manualFlush ||
                            (speechDurationMs >= 360L && silenceDurationMs >= 950L) ||
                            speechDurationMs >= 13_500L

                        if (shouldFinish) {
                            val rawPcm = utteranceStream.toByteArray()
                            onSpeechDetectedChanged(false)
                            _micLevel.value = 0f

                            if (rawPcm.size >= 4_000) {
                                // CRITICAL: Stop & release hardware AudioRecord BEFORE sending or speaking,
                                // otherwise many Android phones mute/attenuate TextToSpeech & MediaPlayer!
                                releaseRecorderInstance(recorder)
                                val wavBytes = wrapPcm16AsWav(rawPcm, INPUT_SAMPLE_RATE_HZ)
                                onLog(
                                    "Voice Captured",
                                    "Captured ${(speechDurationMs / 1000f).let { String.format("%.1fs", it) }} (${wavBytes.size / 1024}KB WAV) -> mic released, sending to Gemini",
                                    LogSeverity.AUDIO
                                )
                                onUtteranceCaptured(wavBytes)
                                return@launch
                            } else {
                                // Too brief / accidental click -> keep listening seamlessly
                                isCapturingSpeech = false
                                consecutiveSpeechFrames = 0
                                utteranceStream.reset()
                            }
                        }
                    }
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.e(TAG, "Smart voice capture loop error", e)
                onCaptureError(e.localizedMessage ?: "Microphone capture failed")
            } finally {
                releaseRecorderInstance(recorder)
                onSpeechDetectedChanged(false)
                _micLevel.value = 0f
            }
        }
        return true
    }

    /**
     * Pauses and flushes the PCM AudioTrack before Android TextToSpeech or MediaPlayer speaks
     * so there is zero audio stream contention on the device speaker.
     */
    fun pauseOutputForExternalSpeech() {
        isInterrupting.set(true)
        playbackGeneration.incrementAndGet()
        speakingTailJob?.cancel()
        while (playbackQueue.tryReceive().isSuccess) {
            // drain queued PCM
        }
        synchronized(trackLock) {
            val track = audioTrack
            if (track != null && track.state == AudioTrack.STATE_INITIALIZED) {
                try {
                    if (track.playState == AudioTrack.PLAYSTATE_PLAYING) {
                        track.pause()
                        track.flush()
                    }
                    _audioTrackStateLabel.value = playStateLabel(track.playState)
                } catch (e: Exception) {
                    Log.w(TAG, "Failed pausing AudioTrack for TTS", e)
                }
            }
        }
        _outputAudioLevel.value = 0f
        _isPlayingAudio.value = false
    }

    private fun releaseRecorderInstance(recorder: AudioRecord) {
        try {
            echoCanceler?.release()
            noiseSuppressor?.release()
        } catch (_: Exception) {
        }
        echoCanceler = null
        noiseSuppressor = null
        try {
            if (recorder.recordingState == AudioRecord.RECORDSTATE_RECORDING) {
                recorder.stop()
            }
        } catch (_: Exception) {
        }
        try {
            recorder.release()
        } catch (_: Exception) {
        }
        if (audioRecord === recorder) {
            audioRecord = null
        }
    }

    @SuppressLint("MissingPermission")
    fun startMicrophoneCapture(onAudioChunkCaptured: suspend (ByteArray) -> Unit): Boolean {
        stopMicrophoneCapture()

        val recorder = openBestAudioRecord(preferCommunicationSource = true)
        if (recorder == null) {
            onLog("Mic Error", "Failed to initialize AudioRecord for Live Stream", LogSeverity.ERROR)
            return false
        }

        audioRecord = recorder
        recorder.startRecording()
        onLog(
            "Live Mic Started",
            "Capturing 16kHz PCM16 mono (AEC=${echoCanceler?.enabled == true}, NS=${noiseSuppressor?.enabled == true})",
            LogSeverity.AUDIO
        )

        recordJob = audioScope.launch {
            val readBuffer = ByteArray(1280)
            var smoothedMic = 0f
            var lastEmitMs = 0L
            var lastEmittedMic = 0f
            try {
                while (isActive && recorder.recordingState == AudioRecord.RECORDSTATE_RECORDING) {
                    val bytesRead = recorder.read(readBuffer, 0, readBuffer.size)
                    if (bytesRead > 0) {
                        if (isMuted.get()) {
                            if (_micLevel.value != 0f) _micLevel.value = 0f
                            continue
                        }
                        val rms = computePcm16RmsNormalized(readBuffer, 0, bytesRead)
                        smoothedMic = smoothedMic * 0.55f + rms * 0.45f
                        val now = SystemClock.elapsedRealtime()
                        if (now - lastEmitMs >= UI_EMIT_MIN_INTERVAL_MS && abs(smoothedMic - lastEmittedMic) >= UI_LEVEL_DELTA_EPS) {
                            _micLevel.value = smoothedMic.coerceIn(0f, 1f)
                            lastEmitMs = now
                            lastEmittedMic = smoothedMic
                        }
                        onAudioChunkCaptured(readBuffer.copyOf(bytesRead))
                    }
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                onLog("Mic Error", e.localizedMessage ?: "Capture loop failed", LogSeverity.ERROR)
            } finally {
                _micLevel.value = 0f
            }
        }
        return true
    }

    @SuppressLint("MissingPermission")
    private fun openBestAudioRecord(preferCommunicationSource: Boolean): AudioRecord? {
        val minBufBytes = AudioRecord.getMinBufferSize(
            INPUT_SAMPLE_RATE_HZ,
            AudioFormat.CHANNEL_IN_MONO,
            AudioFormat.ENCODING_PCM_16BIT
        )
        if (minBufBytes <= 0) return null
        val bufferSize = maxOf(minBufBytes * 2, 4096)

        val candidateSources = if (preferCommunicationSource) {
            listOf(
                MediaRecorder.AudioSource.VOICE_COMMUNICATION,
                MediaRecorder.AudioSource.MIC,
                MediaRecorder.AudioSource.VOICE_RECOGNITION
            )
        } else {
            listOf(
                MediaRecorder.AudioSource.MIC,
                MediaRecorder.AudioSource.VOICE_RECOGNITION,
                MediaRecorder.AudioSource.VOICE_COMMUNICATION
            )
        }

        for (source in candidateSources) {
            try {
                val rec = AudioRecord(
                    source,
                    INPUT_SAMPLE_RATE_HZ,
                    AudioFormat.CHANNEL_IN_MONO,
                    AudioFormat.ENCODING_PCM_16BIT,
                    bufferSize
                )
                if (rec.state == AudioRecord.STATE_INITIALIZED) {
                    val sessionId = rec.audioSessionId
                    if (preferCommunicationSource && AcousticEchoCanceler.isAvailable()) {
                        echoCanceler = runCatching { AcousticEchoCanceler.create(sessionId)?.apply { enabled = true } }.getOrNull()
                    }
                    if (NoiseSuppressor.isAvailable()) {
                        noiseSuppressor = runCatching { NoiseSuppressor.create(sessionId)?.apply { enabled = true } }.getOrNull()
                    }
                    return rec
                }
                rec.release()
            } catch (e: Exception) {
                Log.w(TAG, "AudioSource $source failed: ${e.localizedMessage}")
            }
        }
        return null
    }

    fun stopMicrophoneCapture() {
        forceFlushUtterance.set(false)
        recordJob?.cancel()
        recordJob = null
        try {
            echoCanceler?.release()
            noiseSuppressor?.release()
        } catch (_: Exception) {
        }
        echoCanceler = null
        noiseSuppressor = null

        audioRecord?.let { rec ->
            try {
                if (rec.recordingState == AudioRecord.RECORDSTATE_RECORDING) rec.stop()
                rec.release()
            } catch (_: Exception) {
            }
        }
        audioRecord = null
        _micLevel.value = 0f
    }

    fun releaseAll() {
        stopMicrophoneCapture()
        interruptPlayback()
        playbackJob?.cancel()
        playbackJob = null
        synchronized(trackLock) { releaseAudioTrackLocked() }
        _audioTrackStateLabel.value = "RELEASED"
    }

    private fun releaseAudioTrackLocked() {
        audioTrack?.let { track ->
            try {
                if (track.playState == AudioTrack.PLAYSTATE_PLAYING) {
                    track.pause()
                    track.flush()
                }
                track.release()
            } catch (_: Exception) {
            }
        }
        audioTrack = null
        currentTrackSampleRate = 0
    }

    fun parseSampleRateFromMime(mimeType: String): Int {
        val parsed = SAMPLE_RATE_REGEX.find(mimeType)?.groupValues?.getOrNull(1)?.toIntOrNull()
        return if (parsed != null && parsed in 8_000..96_000) parsed else DEFAULT_OUTPUT_SAMPLE_RATE_HZ
    }

    private fun wrapPcm16AsWav(pcmData: ByteArray, sampleRateHz: Int): ByteArray {
        val channels = 1
        val bitsPerSample = 16
        val byteRate = sampleRateHz * channels * bitsPerSample / 8
        val blockAlign = channels * bitsPerSample / 8
        val totalDataLen = pcmData.size + 36

        val out = ByteBuffer.allocate(44 + pcmData.size).order(ByteOrder.LITTLE_ENDIAN)
        out.put("RIFF".toByteArray(Charsets.US_ASCII))
        out.putInt(totalDataLen)
        out.put("WAVE".toByteArray(Charsets.US_ASCII))
        out.put("fmt ".toByteArray(Charsets.US_ASCII))
        out.putInt(16) // PCM fmt chunk size
        out.putShort(1) // AudioFormat = 1 (PCM)
        out.putShort(channels.toShort())
        out.putInt(sampleRateHz)
        out.putInt(byteRate)
        out.putShort(blockAlign.toShort())
        out.putShort(bitsPerSample.toShort())
        out.put("data".toByteArray(Charsets.US_ASCII))
        out.putInt(pcmData.size)
        out.put(pcmData)
        return out.array()
    }

    private fun computeRawRms(bytes: ByteArray, offset: Int, length: Int): Float {
        if (length < 2) return 0f
        var sumSquares = 0.0
        var samples = 0
        var i = offset
        val end = offset + (length and 1.inv())
        while (i < end) {
            val low = bytes[i].toInt() and 0xFF
            val high = bytes[i + 1].toInt()
            val sample = (high shl 8) or low
            val normalized = sample / 32768.0
            sumSquares += normalized * normalized
            samples++
            i += 2
        }
        if (samples == 0) return 0f
        return sqrt(sumSquares / samples).toFloat()
    }

    private fun computePcm16RmsNormalized(bytes: ByteArray, offset: Int, length: Int): Float {
        val rms = computeRawRms(bytes, offset, length)
        val gated = (rms - 0.012f).coerceAtLeast(0f)
        return (gated * 4.2f).coerceIn(0f, 1f)
    }

    private fun playStateLabel(playState: Int): String = when (playState) {
        AudioTrack.PLAYSTATE_PLAYING -> "PLAYING"
        AudioTrack.PLAYSTATE_PAUSED -> "PAUSED"
        AudioTrack.PLAYSTATE_STOPPED -> "STOPPED"
        else -> "UNKNOWN($playState)"
    }
}
