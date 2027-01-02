package com.vantara.plugins.translation

import org.junit.Assert.*
import org.junit.Test

/** ما يقوله الجوال عن إطاراته وأنت تلف: 120 كما هي، و60 حين تفوت نصف المواعيد، والوقفة بين لفتين ليست تأخرًا. */
class FrameTallyTest {
    private val hz120 = 8_333_333L
    private fun FrameTally.run(from: Long, every: Long, n: Int, busy: Boolean, period: Long = hz120): Long { var t = from; repeat(n) { frame(t, period, busy); t += every }; return t }

    @Test fun `a smooth stroke is 120, and the same stroke missing every other frame is 60 and late`() {
        val t = FrameTally()
        t.run(1_000, hz120, 121, busy = false); t.stop()
        t.run(5_000_000_000, hz120 * 2, 61, busy = true)
        assertEquals(120.0, t.quiet.fps, .1); assertEquals(0, t.quiet.late)
        assertEquals(60.0, t.translating.fps, .1); assertEquals(60, t.translating.late); assertEquals(16, t.translating.worstNs / 1_000_000)
    }

    @Test fun `a screen held at 60 by power saving is not late at 60`() {
        val t = FrameTally(); t.run(1_000, 16_666_667, 61, busy = true, period = 16_666_667)
        assertEquals(60.0, t.translating.fps, .1); assertEquals(0, t.translating.late)
    }

    @Test fun `standing still between two strokes, or while the page does not move, is not a dropped frame`() {
        val t = FrameTally()
        val end = t.run(1_000, hz120, 50, busy = false); t.stop()
        t.run(end + 100_000_000, hz120, 50, busy = false)
        t.run(end + 3_000_000_000, hz120, 50, busy = false)
        assertEquals(0, t.quiet.late); assertTrue(t.quiet.worstNs <= hz120)
    }
}
