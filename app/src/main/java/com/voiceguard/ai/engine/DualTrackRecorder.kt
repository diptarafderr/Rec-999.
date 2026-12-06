package com.voiceguard.ai.engine

import android.annotation.SuppressLint
import android.media.AudioFormat
import android.media.AudioRecord
import android.media.MediaRecorder
import com.voiceguard.ai.audio.ActiveEngine
import com.voiceguard.ai.audio.AudioConfig
import com.voiceguard.ai.audio.FallbackReason
import com.voiceguard.ai.audio.HybridAudioDenoiser
import com.voiceguard.ai.audio.WavCodec
import java.io.BufferedOutputStream
import java.io.File
import java.io.FileOutputStream
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.concurrent.thread
import kotlin.math.log10
import kotlin.math.max
import kotlin.math.roundToInt

data class LiveAudioTelemetry(
    val elapsedMs: Long = 0L,
    val inputDb: Float = -60f,
    val outputDb: Float = -60f,
    val suppressionDb: Float = 0f,
    val speechDetected: Boolean = false,
    val activeEngine: ActiveEngine = ActiveEngine.DSP_WIENER,
    val fallbackReason: FallbackReason = FallbackReason.NONE,
    val avgInferenceMs: Double = 0.0,
    val inputBars: List<Float> = List(40) { 0f },
    val cleanBars: List<Float> = List(40) { 0f }
)

data class CaptureResult(
    val cleanFile: File,
    val rawFile: File,
    val durationMs: Long,
    val finalEngine: ActiveEngine,
    val fallbackReason: FallbackReason
)

/**
 * Real-time dual-track PCM/WAV disk-streaming recorder.
 * Uses a carry-over ring across AudioRecord.read() chunks so zero PCM samples
 * are dropped regardless of hardware HAL buffer granularity.
 */
class DualTrackRecorder(
    private val denoiser: HybridAudioDenoiser
) {
    private val isRecording = AtomicBoolean(false)
    private val isPaused = AtomicBoolean(false)

    private var audioRecord: AudioRecord? = null
    private var captureThread: Thread? = null

    private var cleanOutFile: File? = null
    private var rawOutFile: File? = null
    private var totalWrittenBytes: Long = 0L

    @SuppressLint("MissingPermission")
    @Synchronized
    fun start(
        cleanDestination: File,
        rawDestination: File,
        onTelemetry: (LiveAudioTelemetry) -> Unit,
        onFatalError: (String) -> Unit
    ) {
        check(!isRecording.get()) { "Recorder is already active" }

        val minBufBytes = AudioRecord.getMinBufferSize(
            AudioConfig.SAMPLE_RATE,
            AudioFormat.CHANNEL_IN_MONO,
            AudioFormat.ENCODING_PCM_16BIT
        )
        check(minBufBytes > 0) { "Microphone hardware unavailable" }

        val readShorts = AudioConfig.BLOCK_SHIFT * 4 // 512 shorts (32ms read)
        val bufferBytes = maxOf(minBufBytes * 2, readShorts * 2 * 4)

        val rec = AudioRecord(
            MediaRecorder.AudioSource.VOICE_RECOGNITION,
            AudioConfig.SAMPLE_RATE,
            AudioFormat.CHANNEL_IN_MONO,
            AudioFormat.ENCODING_PCM_16BIT,
            bufferBytes
        )
        check(rec.state == AudioRecord.STATE_INITIALIZED) {
            rec.release()
            "AudioRecord failed to initialize"
        }

        cleanDestination.parentFile?.mkdirs()
        rawDestination.parentFile?.mkdirs()

        cleanOutFile = cleanDestination
        rawOutFile = rawDestination
        totalWrittenBytes = 0L

        denoiser.resetSession()
        denoiser.prepare()

        isPaused.set(false)
        isRecording.set(true)
        audioRecord = rec

        rec.startRecording()

        captureThread = thread(name = "VoiceGuard-AudioCapture", priority = Thread.MAX_PRIORITY) {
            val shortChunk = ShortArray(readShorts)
            val carryHop = ShortArray(AudioConfig.BLOCK_SHIFT)
            var carryFill = 0

            val hopIn = FloatArray(AudioConfig.BLOCK_SHIFT)
            val hopOut = FloatArray(AudioConfig.BLOCK_SHIFT)
            val rawByteHop = ByteArray(AudioConfig.BLOCK_SHIFT * 2)
            val cleanByteHop = ByteArray(AudioConfig.BLOCK_SHIFT * 2)

            val rawRing = ArrayDeque<Float>(40).apply { repeat(40) { add(0f) } }
            val cleanRing = ArrayDeque<Float>(40).apply { repeat(40) { add(0f) } }

            var cleanFos: FileOutputStream? = null
            var rawFos: FileOutputStream? = null
            var cleanBos: BufferedOutputStream? = null
            var rawBos: BufferedOutputStream? = null

            var capturedSamples = 0L
            var uiHopCounter = 0
            var accInRms = 0f
            var accOutRms = 0f
            var accRedDb = 0f
            var anySpeech = false

            fun emitFullHop(
                cleanOut: BufferedOutputStream,
                rawOut: BufferedOutputStream
            ) {
                for (i in 0 until AudioConfig.BLOCK_SHIFT) {
                    val s = carryHop[i]
                    hopIn[i] = s / 32768f
                    val sv = s.toInt()
                    rawByteHop[i * 2] = (sv and 0xFF).toByte()
                    rawByteHop[i * 2 + 1] = ((sv ushr 8) and 0xFF).toByte()
                }

                val metrics = denoiser.processHop(hopIn, hopOut)

                for (i in 0 until AudioConfig.BLOCK_SHIFT) {
                    val pcm = (hopOut[i] * 32767f).roundToInt().coerceIn(-32768, 32767)
                    cleanByteHop[i * 2] = (pcm and 0xFF).toByte()
                    cleanByteHop[i * 2 + 1] = ((pcm ushr 8) and 0xFF).toByte()
                }

                rawOut.write(rawByteHop)
                cleanOut.write(cleanByteHop)
                totalWrittenBytes += AudioConfig.BLOCK_SHIFT * 2L
                capturedSamples += AudioConfig.BLOCK_SHIFT

                accInRms = max(accInRms, metrics.inputRms)
                accOutRms = max(accOutRms, metrics.outputRms)
                accRedDb = max(accRedDb, metrics.estimatedReductionDb)
                anySpeech = anySpeech || metrics.speechDetected

                uiHopCounter++
                if (uiHopCounter >= 6) {
                    val normIn = dbToBar(rmsToDb(accInRms))
                    val normOut = dbToBar(rmsToDb(accOutRms))
                    rawRing.removeFirst(); rawRing.addLast(normIn)
                    cleanRing.removeFirst(); cleanRing.addLast(normOut)

                    val status = denoiser.currentStatus()
                    onTelemetry(
                        LiveAudioTelemetry(
                            elapsedMs = (capturedSamples * 1000L) / AudioConfig.SAMPLE_RATE,
                            inputDb = rmsToDb(accInRms),
                            outputDb = rmsToDb(accOutRms),
                            suppressionDb = accRedDb,
                            speechDetected = anySpeech,
                            activeEngine = status.activeEngine,
                            fallbackReason = status.fallbackReason,
                            avgInferenceMs = status.avgInferenceMs,
                            inputBars = rawRing.toList(),
                            cleanBars = cleanRing.toList()
                        )
                    )
                    uiHopCounter = 0
                    accInRms = 0f
                    accOutRms = 0f
                    accRedDb = 0f
                    anySpeech = false
                }
            }

            try {
                cleanFos = FileOutputStream(cleanDestination)
                rawFos = FileOutputStream(rawDestination)
                WavCodec.writeHeaderPlaceholder(cleanFos)
                WavCodec.writeHeaderPlaceholder(rawFos)

                cleanBos = BufferedOutputStream(cleanFos, 32 * 1024)
                rawBos = BufferedOutputStream(rawFos, 32 * 1024)

                while (isRecording.get()) {
                    val count = rec.read(shortChunk, 0, shortChunk.size, AudioRecord.READ_BLOCKING)
                    if (count <= 0) continue

                    if (isPaused.get()) {
                        carryFill = 0
                        continue
                    }

                    var srcOffset = 0
                    while (srcOffset < count) {
                        val needed = AudioConfig.BLOCK_SHIFT - carryFill
                        val take = minOf(needed, count - srcOffset)
                        System.arraycopy(shortChunk, srcOffset, carryHop, carryFill, take)
                        carryFill += take
                        srcOffset += take

                        if (carryFill == AudioConfig.BLOCK_SHIFT) {
                            emitFullHop(cleanBos, rawBos)
                            carryFill = 0
                        }
                    }
                }
            } catch (t: Throwable) {
                onFatalError(t.message ?: "Audio capture error")
            } finally {
                runCatching { cleanBos?.flush(); cleanBos?.close() }
                runCatching { rawBos?.flush(); rawBos?.close() }
                runCatching { cleanFos?.close() }
                runCatching { rawFos?.close() }
            }
        }
    }

    fun setPaused(paused: Boolean) {
        isPaused.set(paused)
        if (!paused) {
            denoiser.resetSession()
        }
    }

    @Synchronized
    fun stop(): CaptureResult? {
        if (!isRecording.getAndSet(false)) return null
        isPaused.set(false)

        runCatching { audioRecord?.stop() }
        captureThread?.join(2500)
        runCatching { audioRecord?.release() }
        audioRecord = null
        captureThread = null

        val cleanFile = cleanOutFile ?: return null
        val rawFile = rawOutFile ?: return null

        val bytes = totalWrittenBytes
        if (bytes > 0L) {
            WavCodec.finalizeHeader(cleanFile, bytes)
            WavCodec.finalizeHeader(rawFile, bytes)
        }

        val status = denoiser.currentStatus()
        val durationMs = (bytes / 2L * 1000L) / AudioConfig.SAMPLE_RATE
        return CaptureResult(
            cleanFile = cleanFile,
            rawFile = rawFile,
            durationMs = durationMs,
            finalEngine = status.activeEngine,
            fallbackReason = status.fallbackReason
        )
    }

    private fun rmsToDb(rms: Float): Float =
        if (rms <= 1e-5f) -60f else (20.0 * log10(rms.toDouble())).toFloat().coerceIn(-60f, 0f)

    private fun dbToBar(db: Float): Float = ((db + 56f) / 56f).coerceIn(0.03f, 1f)
}
