package com.example.audio

import android.annotation.SuppressLint
import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioRecord
import android.media.AudioTrack
import android.media.MediaRecorder
import android.media.audiofx.AcousticEchoCanceler
import android.media.audiofx.NoiseSuppressor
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
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong
import kotlin.math.PI
import kotlin.math.min
import kotlin.math.sin
import kotlin.math.sqrt

private const val TAG = "ArushiAudioPipeline"

data class QueuedPcmChunk(
    val pcmBytes: ByteArray,
    val sampleRateHz: Int,
    val mimeType: String,
    val isDiagnosticTone: Boolean = false
)

/**
 * Manages the native Android real-time audio I/O pipeline for Arushi:
 * - Capture: 16 kHz, 16-bit signed little-endian mono PCM via AudioRecord with hardware AEC/NS.
 * - Playback: Single persistent AudioTrack drained sequentially from a FIFO queue, extracting
 *   real-time smoothed RMS speech energy to drive Arushi's lip-sync animation accurately.
 * - Interruption: Immediate queue drain + AudioTrack pause/flush for crisp barge-in.
 * - Speaker Diagnostic: Plays a 440 Hz test tone through the exact same persistent AudioTrack.
 */
class AudioPipelineManager(
    private val onLog: (stage: String, detail: String, severity: LogSeverity) -> Unit
) {
    companion object {
        const val INPUT_SAMPLE_RATE_HZ = 16_000
        const val DEFAULT_OUTPUT_SAMPLE_RATE_HZ = 24_000
        private const val SUBFRAME_DURATION_MS = 20
        private const val SPEAKING_TAIL_HOLD_MS = 180L
        private val SAMPLE_RATE_REGEX = Regex("rate=(\\d+)", RegexOption.IGNORE_CASE)
    }

    private val audioScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    private val _micLevel = MutableStateFlow(0f)
    val micLevel: StateFlow<Float> = _micLevel.asStateFlow()

    private val _outputAudioLevel = MutableStateFlow(0f)
    val outputAudioLevel: StateFlow<Float> = _outputAudioLevel.asStateFlow()

    private val _isPlayingAudio = MutableStateFlow(false)
    val isPlayingAudio: StateFlow<Boolean> = _isPlayingAudio.asStateFlow()

    private val _audioTrackStateLabel = MutableStateFlow("UNINITIALIZED")
    val audioTrackStateLabel: StateFlow<String> = _audioTrackStateLabel.asStateFlow()

    private val _activeOutputSampleRate = MutableStateFlow(DEFAULT_OUTPUT_SAMPLE_RATE_HZ)
    val activeOutputSampleRate: StateFlow<Int> = _activeOutputSampleRate.asStateFlow()

    private val _chunksPlayed = MutableStateFlow(0L)
    val chunksPlayed: StateFlow<Long> = _chunksPlayed.asStateFlow()

    private val isMuted = AtomicBoolean(false)
    private val isInterrupting = AtomicBoolean(false)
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
        if (muted) {
            _micLevel.value = 0f
        }
        onLog("Microphone", if (muted) "Microphone muted" else "Microphone unmuted", LogSeverity.AUDIO)
    }

    /**
     * Initializes or resumes the single persistent output AudioTrack on genuine user interaction.
     */
    fun prepareOutputPipeline(sampleRateHz: Int = DEFAULT_OUTPUT_SAMPLE_RATE_HZ): Boolean {
        synchronized(trackLock) {
            val existing = audioTrack
            if (existing != null &&
                existing.state == AudioTrack.STATE_INITIALIZED &&
                currentTrackSampleRate == sampleRateHz
            ) {
                if (existing.playState != AudioTrack.PLAYSTATE_PLAYING) {
                    existing.play()
                    onLog(
                        "AudioTrack",
                        "Resumed persistent AudioTrack @ ${sampleRateHz}Hz (playState=${playStateLabel(existing.playState)})",
                        LogSeverity.AUDIO
                    )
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
                onLog(
                    "AudioTrack Error",
                    "Invalid min buffer size ($minBufBytes) for ${sampleRateHz}Hz",
                    LogSeverity.ERROR
                )
                return false
            }

            val bufferBytes = maxOf(minBufBytes * 4, sampleRateHz * 2 / 5) // >= 200ms headroom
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

                Log.d(TAG, "Persistent AudioTrack initialized & playing @ ${sampleRateHz}Hz, buf=$bufferBytes bytes")
                onLog(
                    "AudioTrack Ready",
                    "Persistent output graph active @ ${sampleRateHz}Hz mono PCM16 (buf=${bufferBytes}B, vol=MAX, state=${playStateLabel(track.playState)})",
                    LogSeverity.AUDIO
                )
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
            Log.d(TAG, "Sequential audio playback worker started")
            for ((gen, chunk) in playbackQueue) {
                if (!isActive) break
                if (gen != playbackGeneration.get()) {
                    // Discard stale chunk from before an interruption
                    continue
                }
                playChunkSequentially(gen, chunk)
            }
        }
    }

    /**
     * Enqueues a decoded PCM16 audio chunk onto the sequential FIFO playback queue.
     */
    fun enqueueAudioChunk(pcmBytes: ByteArray, mimeType: String, isDiagnosticTone: Boolean = false) {
        if (pcmBytes.isEmpty()) {
            onLog("PCM Decode", "Skipped empty audio chunk ($mimeType)", LogSeverity.INFO)
            return
        }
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
                onLog("Playback Error", "Output pipeline unavailable for chunk (${chunk.pcmBytes.size}B)", LogSeverity.ERROR)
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
                onLog(
                    "Playback Started",
                    if (chunk.isDiagnosticTone) {
                        "Playing 440Hz speaker diagnostic tone (${chunk.pcmBytes.size}B @ ${chunk.sampleRateHz}Hz)"
                    } else {
                        "Playing Gemini PCM16 audio (${chunk.pcmBytes.size}B @ ${chunk.sampleRateHz}Hz, mime=${chunk.mimeType})"
                    },
                    LogSeverity.AUDIO
                )
            }

            // Ensure even byte count for 16-bit signed PCM little-endian samples
            val usableLength = chunk.pcmBytes.size and 1.inv()
            val subframeBytes = ((chunk.sampleRateHz * SUBFRAME_DURATION_MS) / 1000) * 2
            var offset = 0
            var smoothedRms = _outputAudioLevel.value

            while (offset < usableLength) {
                if (isInterrupting.get() || generation != playbackGeneration.get()) {
                    onLog("Playback Interrupted", "Halted active PCM chunk mid-stream for barge-in", LogSeverity.AUDIO)
                    _outputAudioLevel.value = 0f
                    return
                }

                val sliceSize = min(subframeBytes, usableLength - offset)
                val rms = computePcm16RmsNormalized(chunk.pcmBytes, offset, sliceSize)
                // Fast attack, smooth release for expressive natural lip-sync
                smoothedRms = if (rms > smoothedRms) {
                    smoothedRms * 0.35f + rms * 0.65f
                } else {
                    smoothedRms * 0.68f + rms * 0.32f
                }
                _outputAudioLevel.value = smoothedRms.coerceIn(0f, 1f)

                val written = synchronized(trackLock) {
                    val activeTrack = audioTrack
                    if (activeTrack != null && activeTrack.state == AudioTrack.STATE_INITIALIZED) {
                        activeTrack.write(
                            chunk.pcmBytes,
                            offset,
                            sliceSize,
                            AudioTrack.WRITE_BLOCKING
                        )
                    } else {
                        AudioTrack.ERROR_INVALID_OPERATION
                    }
                }

                if (written < 0) {
                    Log.e(TAG, "AudioTrack.write returned error code: $written")
                    onLog("Playback Error", "AudioTrack.write failed with code $written", LogSeverity.ERROR)
                    break
                }
                offset += sliceSize
            }

            _chunksPlayed.value = _chunksPlayed.value + 1

            // Schedule clean return to silent closed mouth if no subsequent chunk arrives promptly
            speakingTailJob?.cancel()
            speakingTailJob = audioScope.launch {
                delay(SPEAKING_TAIL_HOLD_MS)
                if (generation == playbackGeneration.get()) {
                    _outputAudioLevel.value = 0f
                    if (_isPlayingAudio.value) {
                        _isPlayingAudio.value = false
                        onLog(
                            "Playback Ended",
                            if (chunk.isDiagnosticTone) {
                                "440Hz speaker diagnostic tone finished cleanly"
                            } else {
                                "Audio playback queue drained (chunksPlayed=${_chunksPlayed.value})"
                            },
                            LogSeverity.AUDIO
                        )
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

    /**
     * Immediately stops active audio playback and clears all queued response chunks (barge-in).
     */
    fun interruptPlayback() {
        isInterrupting.set(true)
        playbackGeneration.incrementAndGet()
        speakingTailJob?.cancel()

        // Drain all queued old chunks immediately
        var dropped = 0
        while (playbackQueue.tryReceive().isSuccess) {
            dropped++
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
        onLog(
            "Playback Interrupted",
            "Cleared $dropped queued audio chunks and flushed AudioTrack for immediate barge-in",
            LogSeverity.AUDIO
        )
    }

    /**
     * Speaker Diagnostic Test:
     * Generates a 450 ms 440 Hz sine wave (with smooth fade envelope) and plays it through the
     * EXACT SAME persistent AudioTrack output pipeline used for Gemini Live audio.
     */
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

        onLog(
            "Speaker Test",
            "Generated 440Hz diagnostic tone (${totalSamples * 2}B @ ${sampleRate}Hz) -> routing to persistent AudioTrack",
            LogSeverity.AUDIO
        )
        enqueueAudioChunk(
            pcmBytes = pcmBuffer.array(),
            mimeType = "audio/pcm;rate=$sampleRate",
            isDiagnosticTone = true
        )
    }

    /**
     * Starts continuous 16kHz 16-bit mono PCM microphone capture and emits raw PCM chunks
     * directly to Gemini Live.
     */
    @SuppressLint("MissingPermission")
    fun startMicrophoneCapture(onAudioChunkCaptured: suspend (ByteArray) -> Unit): Boolean {
        stopMicrophoneCapture()

        val minBufBytes = AudioRecord.getMinBufferSize(
            INPUT_SAMPLE_RATE_HZ,
            AudioFormat.CHANNEL_IN_MONO,
            AudioFormat.ENCODING_PCM_16BIT
        )
        if (minBufBytes <= 0) {
            onLog("Mic Error", "Invalid AudioRecord buffer size: $minBufBytes", LogSeverity.ERROR)
            return false
        }

        val bufferSize = maxOf(minBufBytes * 2, 3200) // ~100ms buffer
        val recorder = try {
            AudioRecord(
                MediaRecorder.AudioSource.VOICE_COMMUNICATION,
                INPUT_SAMPLE_RATE_HZ,
                AudioFormat.CHANNEL_IN_MONO,
                AudioFormat.ENCODING_PCM_16BIT,
                bufferSize
            )
        } catch (e: Exception) {
            Log.e(TAG, "AudioRecord creation failed", e)
            onLog("Mic Error", "Failed to initialize AudioRecord: ${e.localizedMessage}", LogSeverity.ERROR)
            return false
        }

        if (recorder.state != AudioRecord.STATE_INITIALIZED) {
            recorder.release()
            onLog("Mic Error", "AudioRecord failed to reach STATE_INITIALIZED", LogSeverity.ERROR)
            return false
        }

        // Enable hardware Acoustic Echo Cancellation & Noise Suppression when available
        val sessionId = recorder.audioSessionId
        if (AcousticEchoCanceler.isAvailable()) {
            echoCanceler = AcousticEchoCanceler.create(sessionId)?.apply { enabled = true }
        }
        if (NoiseSuppressor.isAvailable()) {
            noiseSuppressor = NoiseSuppressor.create(sessionId)?.apply { enabled = true }
        }

        audioRecord = recorder
        recorder.startRecording()
        onLog(
            "Microphone Started",
            "Capturing 16kHz 16-bit mono PCM (AEC=${echoCanceler?.enabled == true}, NS=${noiseSuppressor?.enabled == true})",
            LogSeverity.AUDIO
        )

        recordJob = audioScope.launch {
            val readBuffer = ByteArray(1280) // 40ms frames @ 16kHz mono PCM16
            var smoothedMic = 0f
            try {
                while (isActive && recorder.recordingState == AudioRecord.RECORDSTATE_RECORDING) {
                    val bytesRead = recorder.read(readBuffer, 0, readBuffer.size)
                    if (bytesRead > 0) {
                        if (isMuted.get()) {
                            _micLevel.value = 0f
                            continue
                        }
                        val rms = computePcm16RmsNormalized(readBuffer, 0, bytesRead)
                        smoothedMic = smoothedMic * 0.55f + rms * 0.45f
                        _micLevel.value = smoothedMic.coerceIn(0f, 1f)

                        val chunkCopy = readBuffer.copyOf(bytesRead)
                        onAudioChunkCaptured(chunkCopy)
                    } else if (bytesRead < 0) {
                        Log.w(TAG, "AudioRecord.read returned $bytesRead")
                    }
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.e(TAG, "Microphone capture loop failed", e)
                onLog("Mic Error", e.localizedMessage ?: "Capture loop failed", LogSeverity.ERROR)
            } finally {
                _micLevel.value = 0f
            }
        }
        return true
    }

    fun stopMicrophoneCapture() {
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
                if (rec.recordingState == AudioRecord.RECORDSTATE_RECORDING) {
                    rec.stop()
                }
                rec.release()
                onLog("Microphone Stopped", "AudioRecord released cleanly", LogSeverity.AUDIO)
            } catch (e: Exception) {
                Log.w(TAG, "Error stopping AudioRecord", e)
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
        synchronized(trackLock) {
            releaseAudioTrackLocked()
        }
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
        val match = SAMPLE_RATE_REGEX.find(mimeType)
        val parsed = match?.groupValues?.getOrNull(1)?.toIntOrNull()
        return if (parsed != null && parsed in 8_000..96_000) {
            parsed
        } else {
            DEFAULT_OUTPUT_SAMPLE_RATE_HZ
        }
    }

    /**
     * Computes normalized RMS speech loudness (0f..1f) from signed 16-bit little-endian PCM bytes.
     * Applies gentle perceptual boost so normal speaking volume drives expressive lip-sync.
     */
    private fun computePcm16RmsNormalized(bytes: ByteArray, offset: Int, length: Int): Float {
        if (length < 2) return 0f
        var sumSquares = 0.0
        var samples = 0
        var i = offset
        val end = offset + (length and 1.inv())
        while (i < end) {
            val low = bytes[i].toInt() and 0xFF
            val high = bytes[i + 1].toInt()
            val sample = (high shl 8) or low // signed 16-bit LE
            val normalized = sample / 32768.0
            sumSquares += normalized * normalized
            samples++
            i += 2
        }
        if (samples == 0) return 0f
        val rms = sqrt(sumSquares / samples).toFloat()
        // Speech RMS typically sits around 0.03..0.28; map smoothly onto 0f..1f with noise gate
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
