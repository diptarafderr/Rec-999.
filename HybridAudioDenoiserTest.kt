package com.voiceguard.ai

import com.voiceguard.ai.audio.ActiveEngine
import com.voiceguard.ai.audio.AudioConfig
import com.voiceguard.ai.audio.FallbackReason
import com.voiceguard.ai.audio.FrameDenoiser
import com.voiceguard.ai.audio.HopMetrics
import com.voiceguard.ai.audio.HybridAudioDenoiser
import com.voiceguard.ai.audio.ProcessingMode
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Test

class HybridAudioDenoiserTest {

    private class FakeNeuralDenoiser(
        private val simulatedLatencyMs: Double,
        private val throwOnCall: Boolean = false
    ) : FrameDenoiser {
        override var suppressionStrength: Float = 1f
        override fun processHop(inputHop128: FloatArray, outputHop128: FloatArray): HopMetrics {
            if (throwOnCall) throw RuntimeException("Simulated ONNX failure")
            System.arraycopy(inputHop128, 0, outputHop128, 0, inputHop128.size)
            return HopMetrics(inferenceTimeMs = simulatedLatencyMs)
        }
        override fun reset() {}
        override fun close() {}
    }

    @Test
    fun fallsBackToDspWhenModelsMissing() {
        val hybrid = HybridAudioDenoiser(neuralFactory = { null })
        val status = hybrid.prepare(ProcessingMode.AUTO_HYBRID)
        assertEquals(ActiveEngine.DSP_WIENER, status.activeEngine)
        assertEquals(FallbackReason.MODEL_MISSING, status.fallbackReason)
        hybrid.close()
    }

    @Test
    fun watchdogFallsBackToDspWhenNeuralExceedsLatencyBudget() {
        val slowNeural = FakeNeuralDenoiser(simulatedLatencyMs = 18.5)
        val hybrid = HybridAudioDenoiser(neuralFactory = { slowNeural })
        val initial = hybrid.prepare(ProcessingMode.AUTO_HYBRID)
        assertEquals(ActiveEngine.NEURAL_DTLN, initial.activeEngine)

        val hopIn = FloatArray(AudioConfig.BLOCK_SHIFT) { 0.02f }
        val hopOut = FloatArray(AudioConfig.BLOCK_SHIFT)
        repeat(AudioConfig.WATCHDOG_CONSECUTIVE_SLOW_LIMIT + 1) {
            hybrid.processHop(hopIn, hopOut)
        }

        val after = hybrid.currentStatus()
        assertEquals(ActiveEngine.DSP_WIENER, after.activeEngine)
        assertEquals(FallbackReason.LATENCY_BUDGET_EXCEEDED, after.fallbackReason)
        hybrid.close()
    }

    @Test
    fun fallsBackImmediatelyOnInferenceException() {
        val brokenNeural = FakeNeuralDenoiser(simulatedLatencyMs = 1.0, throwOnCall = true)
        val hybrid = HybridAudioDenoiser(neuralFactory = { brokenNeural })
        hybrid.prepare(ProcessingMode.AUTO_HYBRID)

        val hopIn = FloatArray(AudioConfig.BLOCK_SHIFT) { 0.05f }
        val hopOut = FloatArray(AudioConfig.BLOCK_SHIFT)
        hybrid.processHop(hopIn, hopOut)

        val after = hybrid.currentStatus()
        assertEquals(ActiveEngine.DSP_WIENER, after.activeEngine)
        assertEquals(FallbackReason.INFERENCE_ERROR, after.fallbackReason)
        hybrid.close()
    }

    @Test
    fun rawBypassPreservesInputSamplesBitForBit() {
        val hybrid = HybridAudioDenoiser(neuralFactory = { null })
        val status = hybrid.prepare(ProcessingMode.RAW_BYPASS)
        assertEquals(ActiveEngine.RAW_BYPASS, status.activeEngine)

        val hopIn = FloatArray(AudioConfig.BLOCK_SHIFT) { (it - 64) / 128f }
        val hopOut = FloatArray(AudioConfig.BLOCK_SHIFT)
        hybrid.processHop(hopIn, hopOut)

        assertArrayEquals(hopIn, hopOut, 0f)
        hybrid.close()
    }
}
