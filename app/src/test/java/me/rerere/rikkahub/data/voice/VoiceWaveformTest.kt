package me.rerere.rikkahub.data.voice

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 四相波形（P4 打磨）纯函数单测：电平窗口/平滑、合成包络、柱高相位行为。
 */
class VoiceWaveformTest {

    // ── VoiceLevelMeter ────────────────────────────────────────────────

    @Test
    fun `dBFS window maps full scale and silence floor`() {
        assertEquals(1f, VoiceLevelMeter.normalized(1.0), 1e-4f)
        // -50dB 处（rms=10^(-2.5)≈0.00316）归零；更小夹到 0。
        assertEquals(0f, VoiceLevelMeter.normalized(Math.pow(10.0, -2.5)), 1e-4f)
        assertEquals(0f, VoiceLevelMeter.normalized(0.0), 1e-4f)
        // -25dB 恰好窗口中点。
        assertEquals(0.5f, VoiceLevelMeter.normalized(Math.pow(10.0, -1.25)), 1e-3f)
    }

    @Test
    fun `smoothing is convex and bounded`() {
        assertEquals(0.2f, VoiceLevelMeter.smoothed(0f, 1f), 1e-4f)
        assertEquals(0.8f, VoiceLevelMeter.smoothed(1f, 0f), 1e-4f)
        assertEquals(0.5f, VoiceLevelMeter.smoothed(0.5f, 0.5f), 1e-6f)
    }

    @Test
    fun `meter accumulates toward raw level`() {
        val meter = SmoothLevelMeter()
        var last = meter.update(1.0f) // 满幅
        assertTrue(last in 0.19f..0.21f) // 第一帧 0.2
        repeat(20) { last = meter.update(1.0f) }
        assertEquals(1f, last, 0.01f) // 收敛到 1
        meter.reset()
        assertEquals(0f, meter.level, 1e-6f)
    }

    // ── VoiceWaveMath ──────────────────────────────────────────────────

    @Test
    fun `idle bars are flat`() {
        assertEquals(0f, VoiceWaveMath.barHeight(VoiceWavePhase.Idle, 0f, 0, 5), 0f)
        assertEquals(0f, VoiceWaveMath.barHeight(VoiceWavePhase.Idle, 10f, 2, 5), 0f)
    }

    @Test
    fun `thinking is synthetic breathing with center bar tallest`() {
        val heights = (0 until 5).map {
            VoiceWaveMath.barHeight(VoiceWavePhase.Thinking, 0.3f, it, 5)
        }
        // 中间柱最高（空间包络）；全部 > 0（呼吸不冻结）。
        assertTrue(heights[2] >= heights[0])
        assertTrue(heights[2] >= heights[4])
        assertTrue(heights.all { it > 0f })
        // Thinking 幅度克制（× 0.5 封顶 < 0.5）。
        assertTrue(heights.all { it <= 0.5f })
    }

    @Test
    fun `listening scales with level above floor`() {
        val quiet = VoiceWaveMath.barHeight(VoiceWavePhase.Listening(0f), 0f, 2, 5)
        val loud = VoiceWaveMath.barHeight(VoiceWavePhase.Listening(1f), 0f, 2, 5)
        assertTrue(loud > quiet)
        // 零电平仍有基线（0.25 地板），不归零。
        assertTrue(quiet > 0f)
    }

    @Test
    fun `speaking equals listening math`() {
        // 同电平同相位两相柱高一致（文案与环境色区分，波幅不分）。
        assertEquals(
            VoiceWaveMath.barHeight(VoiceWavePhase.Listening(0.6f), 1.2f, 1, 5),
            VoiceWaveMath.barHeight(VoiceWavePhase.Speaking(0.6f), 1.2f, 1, 5),
            0f,
        )
    }

    @Test
    fun `synthetic pulse stays in unit range`() {
        for (t in 0..100) {
            for (i in 0..4) {
                val v = VoiceWaveMath.syntheticPulse(t * 0.13f, i, 5)
                assertTrue("bar out of range: t=$t i=$i v=$v", v in 0f..1f)
            }
        }
    }
}
