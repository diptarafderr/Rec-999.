package com.voiceguard.ai.engine

import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioTrack
import com.voiceguard.ai.audio.AudioConfig
import com.voiceguard.ai.audio.WavCodec
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.io.File
import java.io.RandomAccessFile
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong
import kotlin.concurrent.thread

enum class PlaybackTrackSource { CLEANED, ORIGINAL }

data class PlaybackState(
    val recordingId: String? = null,
    val source: PlaybackTrackSource = PlaybackTrackSource.CLEANED,
    val isPlaying: Boolean = false,
    val positionMs: Long = 0L,
    val durationMs: Long = 0L
)

class PlaybackEngine {
    private val _state = MutableStateFlow(PlaybackState())
    val state: StateFlow<PlaybackState> = _state.asStateFlow()

    private var cleanFile: File? = null
    private var rawFile: File? = null

    private val running = AtomicBoolean(false)
    private val seekByteRequest = AtomicLong(-1L)
    private var workerThread: Thread? = null
    private var audioTrack: AudioTrack? = null

    @Synchronized
    fun play(
        recordingId: String,
        cleanWav: File,
        rawWav: File,
        source: PlaybackTrackSource = PlaybackTrackSource.CLEANED,
        startAtMs: Long = 0L
    ) {
        stopInternal()

        cleanFile = cleanWav
        rawFile = rawWav

        val targetFile = if (source == PlaybackTrackSource.CLEANED) cleanWav else rawWav
        if (!targetFile.exists()) return

        val meta = runCatching { WavCodec.readWavMetadata(targetFile) }.getOrNull() ?: return
        val bytesPerMs = (meta.sampleRate * meta.channels * (meta.bitsPerSample / 8)) / 1000L
        val startByte = ((startAtMs.coerceIn(0L, meta.durationMs)) * maxOf(1L, bytesPerMs)) and -2L

        val minBuf = AudioTrack.getMinBufferSize(
            meta.sampleRate,
            AudioFormat.CHANNEL_OUT_MONO,
            AudioFormat.ENCODING_PCM_16BIT
        )
        if (minBuf <= 0) return

        val track = AudioTrack.Builder()
            .setAudioAttributes(
                AudioAttributes.Builder()
                    .setUsage(AudioAttributes.USAGE_MEDIA)
                    .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
                    .build()
            )
            .setAudioFormat(
                AudioFormat.Builder()
                    .setSampleRate(meta.sampleRate)
                    .setChannelMask(AudioFormat.CHANNEL_OUT_MONO)
                    .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                    .build()
            )
            .setBufferSizeInBytes(maxOf(minBuf * 2, 8192))
            .setTransferMode(AudioTrack.MODE_STREAM)
            .build()

        if (track.state != AudioTrack.STATE_INITIALIZED) {
            track.release()
            return
        }

        running.set(true)
        audioTrack = track
        track.play()

        _state.value = PlaybackState(
            recordingId = recordingId,
            source = source,
            isPlaying = true,
            positionMs = startAtMs,
            durationMs = meta.durationMs
        )

        startStreamingLoop(track, targetFile, meta.sampleRate, meta.dataOffset, meta.dataSizeBytes, startByte)
    }

    @Synchronized
    fun toggleTrackSource(newSource: PlaybackTrackSource) {
        val current = _state.value
        val recId = current.recordingId ?: return
        val cFile = cleanFile ?: return
        val rFile = rawFile ?: return
        if (current.source == newSource && current.isPlaying) return

        play(recId, cFile, rFile, newSource, startAtMs = current.positionMs)
    }

    @Synchronized
    fun seekTo(fraction: Float) {
        val current = _state.value
        if (!running.get() || current.durationMs <= 0L) return
        val bytesPerSec = AudioConfig.SAMPLE_RATE * 2L
        val targetMs = (fraction.coerceIn(0f, 1f) * current.durationMs).toLong()
        val targetOffset = ((targetMs * bytesPerSec) / 1000L) and -2L
        seekByteRequest.set(targetOffset)
        _state.value = current.copy(positionMs = targetMs)
    }

    @Synchronized
    fun stop() {
        stopInternal()
        _state.value = PlaybackState()
    }

    private fun startStreamingLoop(
        track: AudioTrack,
        file: File,
        sampleRate: Int,
        dataOffset: Long,
        dataSizeBytes: Long,
        initialRelativeByte: Long
    ) {
        workerThread = thread(name = "VoiceGuard-Playback") {
            val buf = ByteArray(4096)
            val bytesPerSec = maxOf(1L, sampleRate.toLong() * 2L)
            var relativePos = initialRelativeByte.coerceIn(0L, dataSizeBytes)

            try {
                RandomAccessFile(file, "r").use { raf ->
                    raf.seek(dataOffset + relativePos)
                    while (running.get() && relativePos < dataSizeBytes) {
                        val reqSeek = seekByteRequest.getAndSet(-1L)
                        if (reqSeek >= 0L) {
                            relativePos = reqSeek.coerceIn(0L, dataSizeBytes) and -2L
                            raf.seek(dataOffset + relativePos)
                            track.flush()
                        }

                        val toRead = minOf(buf.size.toLong(), dataSizeBytes - relativePos).toInt()
                        val read = raf.read(buf, 0, toRead)
                        if (read <= 0) break

                        var written = 0
                        while (written < read && running.get()) {
                            val n = track.write(buf, written, read - written)
                            if (n < 0) break
                            written += n
                        }
                        relativePos += read

                        val posMs = (relativePos * 1000L) / bytesPerSec
                        _state.value = _state.value.copy(positionMs = posMs)
                    }
                }
            } catch (_: Exception) {
            } finally {
                val naturalEnd = running.getAndSet(false)
                runCatching {
                    if (naturalEnd) track.stop() else track.pause()
                    track.release()
                }
                if (audioTrack === track) audioTrack = null
                if (naturalEnd) {
                    _state.value = PlaybackState()
                }
            }
        }
    }

    private fun stopInternal() {
        running.set(false)
        runCatching {
            audioTrack?.pause()
            audioTrack?.flush()
            audioTrack?.release()
        }
        audioTrack = null
        workerThread?.join(500)
        workerThread = null
    }
}
