package com.voiceguard.ai.audio

import ai.onnxruntime.NodeInfo
import ai.onnxruntime.OnnxTensor
import ai.onnxruntime.OrtEnvironment
import ai.onnxruntime.OrtSession
import ai.onnxruntime.TensorInfo
import android.content.res.AssetManager
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.FloatBuffer
import kotlin.math.hypot
import kotlin.math.log10
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sqrt

/**
 * Dual-Stage DTLN Neural Noise Suppressor powered by ONNX Runtime.
 *
 * Uses direct ByteBuffer-backed FloatBuffers for zero-copy tensor creation
 * and runs a JIT warmup pass during construction to prevent cold-start stalls.
 */
class NeuralAiDenoiser private constructor(
    private val env: OrtEnvironment,
    private val session1: OrtSession,
    private val session2: OrtSession,
    private val inMagName: String,
    private val state1Name: String,
    private val state1Shape: LongArray,
    private val inTimeName: String,
    private val state2Name: String,
    private val state2Shape: LongArray
) : FrameDenoiser {

    override var suppressionStrength: Float = 0.88f
        set(value) {
            field = value.coerceIn(0f, 1f)
        }

    private val blockLen = AudioConfig.BLOCK_LEN
    private val hopLen = AudioConfig.BLOCK_SHIFT
    private val bins = AudioConfig.FFT_BINS

    private val fft = Radix2Fft(blockLen)
    private val highPass = BiquadFilter(cutoffHz = 55.0, sampleRate = AudioConfig.SAMPLE_RATE)

    private val hpHop = FloatArray(hopLen)
    private val inBuffer = FloatArray(blockLen)
    private val outBuffer = FloatArray(blockLen)
    private val fftRe = FloatArray(bins)
    private val fftIm = FloatArray(bins)
    private val estRe = FloatArray(bins)
    private val estIm = FloatArray(bins)
    private val estTime = FloatArray(blockLen)

    private val magArray = FloatArray(bins)
    private val maskArray = FloatArray(bins)
    private val outBlockArray = FloatArray(blockLen)

    private val state1Len = state1Shape.fold(1L) { acc, d -> acc * d }.toInt()
    private val state2Len = state2Shape.fold(1L) { acc, d -> acc * d }.toInt()
    private val state1Data = FloatArray(state1Len)
    private val state2Data = FloatArray(state2Len)

    private val magDirect: FloatBuffer = directFloatBuffer(bins)
    private val state1Direct: FloatBuffer = directFloatBuffer(state1Len)
    private val timeDirect: FloatBuffer = directFloatBuffer(blockLen)
    private val state2Direct: FloatBuffer = directFloatBuffer(state2Len)

    private val magShape = longArrayOf(1L, 1L, bins.toLong())
    private val timeShape = longArrayOf(1L, 1L, blockLen.toLong())

    // 384-sample (24 ms) algorithmic delay line so wet/dry blend stays phase-aligned
    private val dryDelaySamples = blockLen - hopLen
    private val dryDelayRing = FloatArray(dryDelaySamples)
    private var dryRingPos = 0

    init {
        warmupAndReset()
    }

    private fun warmupAndReset() {
        val zeros = FloatArray(hopLen)
        val scratchOut = FloatArray(hopLen)
        repeat(2) {
            processHop(zeros, scratchOut)
        }
        reset()
    }

    override fun processHop(inputHop128: FloatArray, outputHop128: FloatArray): HopMetrics {
        require(inputHop128.size == hopLen && outputHop128.size == hopLen)
        val startNs = System.nanoTime()

        var inEnergy = 0.0
        for (i in 0 until hopLen) {
            val s = inputHop128[i]
            inEnergy += (s * s).toDouble()
        }
        val inputRms = sqrt(inEnergy / hopLen).toFloat()

        highPass.processBlock(inputHop128, hpHop, hopLen)

        System.arraycopy(inBuffer, hopLen, inBuffer, 0, blockLen - hopLen)
        System.arraycopy(hpHop, 0, inBuffer, blockLen - hopLen, hopLen)

        fft.rfft(inBuffer, fftRe, fftIm)
        for (k in 0 until bins) {
            magArray[k] = hypot(fftRe[k], fftIm[k])
        }

        // Stage 1: Magnitude Mask Estimation
        magDirect.clear(); magDirect.put(magArray); magDirect.rewind()
        state1Direct.clear(); state1Direct.put(state1Data); state1Direct.rewind()

        OnnxTensor.createTensor(env, magDirect, magShape).use { magTensor ->
            OnnxTensor.createTensor(env, state1Direct, state1Shape).use { s1Tensor ->
                session1.run(mapOf(inMagName to magTensor, state1Name to s1Tensor)).use { res1 ->
                    var readMask = false
                    var readState = false
                    for (idx in 0 until res1.size()) {
                        val tensor = res1[idx] as? OnnxTensor ?: continue
                        val buf = tensor.floatBuffer
                        buf.rewind()
                        val remaining = buf.remaining()
                        if (!readMask && remaining == bins) {
                            buf.get(maskArray, 0, bins)
                            readMask = true
                        } else if (!readState && remaining == state1Len) {
                            buf.get(state1Data, 0, state1Len)
                            readState = true
                        }
                    }
                    check(readMask && readState) { "Unexpected DTLN Stage-1 output shape" }
                }
            }
        }

        for (k in 0 until bins) {
            val m = maskArray[k]
            estRe[k] = fftRe[k] * m
            estIm[k] = fftIm[k] * m
        }
        fft.irfftNoAlloc(estRe, estIm, estTime)

        // Stage 2: Phase & Time-Domain Refinement
        timeDirect.clear(); timeDirect.put(estTime); timeDirect.rewind()
        state2Direct.clear(); state2Direct.put(state2Data); state2Direct.rewind()

        OnnxTensor.createTensor(env, timeDirect, timeShape).use { timeTensor ->
            OnnxTensor.createTensor(env, state2Direct, state2Shape).use { s2Tensor ->
                session2.run(mapOf(inTimeName to timeTensor, state2Name to s2Tensor)).use { res2 ->
                    var readOut = false
                    var readState = false
                    for (idx in 0 until res2.size()) {
                        val tensor = res2[idx] as? OnnxTensor ?: continue
                        val buf = tensor.floatBuffer
                        buf.rewind()
                        val remaining = buf.remaining()
                        if (!readOut && remaining == blockLen) {
                            buf.get(outBlockArray, 0, blockLen)
                            readOut = true
                        } else if (!readState && remaining == state2Len) {
                            buf.get(state2Data, 0, state2Len)
                            readState = true
                        }
                    }
                    check(readOut && readState) { "Unexpected DTLN Stage-2 output shape" }
                }
            }
        }

        // Overlap-Add Synthesis
        System.arraycopy(outBuffer, hopLen, outBuffer, 0, blockLen - hopLen)
        outBuffer.fill(0f, blockLen - hopLen, blockLen)
        for (n in 0 until blockLen) {
            outBuffer[n] += outBlockArray[n]
        }

        val wet = suppressionStrength
        val dry = 1f - wet
        var outEnergy = 0.0
        for (i in 0 until hopLen) {
            val delayedDry = dryDelayRing[dryRingPos]
            dryDelayRing[dryRingPos] = hpHop[i]
            dryRingPos = (dryRingPos + 1) % dryDelaySamples

            val mixed = (wet * outBuffer[i] + dry * delayedDry).coerceIn(-0.999f, 0.999f)
            outputHop128[i] = mixed
            outEnergy += (mixed * mixed).toDouble()
        }
        val outputRms = sqrt(outEnergy / hopLen).toFloat()

        val reductionDb = if (inputRms > 1e-6f && outputRms > 1e-6f) {
            max(0f, (20.0 * log10((inputRms / outputRms).toDouble())).toFloat())
        } else {
            0f
        }

        val elapsedMs = (System.nanoTime() - startNs) / 1_000_000.0
        return HopMetrics(
            inputRms = inputRms,
            outputRms = outputRms,
            speechDetected = outputRms > 0.008f,
            estimatedReductionDb = min(reductionDb, 40f),
            inferenceTimeMs = elapsedMs
        )
    }

    override fun reset() {
        highPass.reset()
        inBuffer.fill(0f)
        outBuffer.fill(0f)
        state1Data.fill(0f)
        state2Data.fill(0f)
        dryDelayRing.fill(0f)
        dryRingPos = 0
    }

    override fun close() {
        runCatching { session1.close() }
        runCatching { session2.close() }
    }

    companion object {
        private fun directFloatBuffer(capacityFloats: Int): FloatBuffer =
            ByteBuffer.allocateDirect(capacityFloats * 4)
                .order(ByteOrder.nativeOrder())
                .asFloatBuffer()

        fun assetsExist(assets: AssetManager): Boolean = try {
            assets.open(AudioConfig.MODEL_1_ASSET_PATH).close()
            assets.open(AudioConfig.MODEL_2_ASSET_PATH).close()
            true
        } catch (_: Exception) {
            false
        }

        fun assetSizesKb(assets: AssetManager): Pair<Long, Long> {
            fun sizeOf(path: String): Long = runCatching {
                assets.openFd(path).use { it.length / 1024L }
            }.getOrElse {
                runCatching {
                    assets.open(path).use { it.available().toLong() / 1024L }
                }.getOrDefault(0L)
            }
            return sizeOf(AudioConfig.MODEL_1_ASSET_PATH) to sizeOf(AudioConfig.MODEL_2_ASSET_PATH)
        }

        fun tryCreate(assets: AssetManager): NeuralAiDenoiser? {
            if (!assetsExist(assets)) return null
            return runCatching {
                val env = OrtEnvironment.getEnvironment()
                val options = OrtSession.SessionOptions().apply {
                    setIntraOpNumThreads(2)
                    setOptimizationLevel(OrtSession.SessionOptions.OptLevel.ALL_OPT)
                }

                val bytes1 = assets.open(AudioConfig.MODEL_1_ASSET_PATH).use { it.readBytes() }
                val bytes2 = assets.open(AudioConfig.MODEL_2_ASSET_PATH).use { it.readBytes() }

                val s1 = env.createSession(bytes1, options)
                val s2 = env.createSession(bytes2, options)

                val (magEntry, s1Entry) = matchSignalAndStateInputs(s1.inputInfo, AudioConfig.FFT_BINS.toLong())
                val (timeEntry, s2Entry) = matchSignalAndStateInputs(s2.inputInfo, AudioConfig.BLOCK_LEN.toLong())

                val s1Shape = normalizeShape((s1Entry.value.info as TensorInfo).shape)
                val s2Shape = normalizeShape((s2Entry.value.info as TensorInfo).shape)

                NeuralAiDenoiser(
                    env = env,
                    session1 = s1,
                    session2 = s2,
                    inMagName = magEntry.key,
                    state1Name = s1Entry.key,
                    state1Shape = s1Shape,
                    inTimeName = timeEntry.key,
                    state2Name = s2Entry.key,
                    state2Shape = s2Shape
                )
            }.getOrNull()
        }

        private fun matchSignalAndStateInputs(
            inputInfo: Map<String, NodeInfo>,
            expectedFeatureDim: Long
        ): Pair<Map.Entry<String, NodeInfo>, Map.Entry<String, NodeInfo>> {
            val entries = inputInfo.entries.toList()
            require(entries.size >= 2) { "Expected >=2 ONNX inputs" }
            val sig = entries.find {
                val shape = (it.value.info as? TensorInfo)?.shape ?: return@find false
                shape.size == 3 && shape.last() == expectedFeatureDim
            } ?: entries[0]
            val state = entries.first { it.key != sig.key }
            return sig to state
        }

        private fun normalizeShape(raw: LongArray): LongArray =
            LongArray(raw.size) { i -> if (raw[i] <= 0L) 1L else raw[i] }
    }
}
