package com.naeun.picklemirror

import com.naeun.picklemirror.viewer.Backoff
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** v0.2.2 뷰어 WebSocket 자동 재연결 지수 백오프. */
class BackoffTest {

    @Test
    fun growsExponentiallyFromBase() {
        // random = 0 이면 지터 없음
        assertEquals(800L, Backoff.delayMs(0, random = 0.0))
        assertEquals(1600L, Backoff.delayMs(1, random = 0.0))
        assertEquals(3200L, Backoff.delayMs(2, random = 0.0))
        assertEquals(6400L, Backoff.delayMs(3, random = 0.0))
        assertEquals(12800L, Backoff.delayMs(4, random = 0.0))
    }

    @Test
    fun capsAtMax() {
        assertEquals(15000L, Backoff.delayMs(5, random = 0.0))
        assertEquals(15000L, Backoff.delayMs(60, random = 0.0))
        assertEquals(15000L, Backoff.delayMs(1000, random = 0.0))
    }

    @Test
    fun jitterStaysWithinBounds() {
        for (attempt in 0..8) {
            val base = Backoff.delayMs(attempt, random = 0.0)
            val maxJitter = Backoff.delayMs(attempt, random = 1.0)
            assertTrue("attempt=$attempt jitter", maxJitter >= base)
            assertTrue("attempt=$attempt cap", maxJitter <= Backoff.MAX_MS)
            // 지터는 최대 20% 를 넘지 않는다
            assertTrue(
                "attempt=$attempt <= 20%",
                maxJitter <= base + (base * Backoff.JITTER).toLong()
            )
        }
    }

    @Test
    fun negativeAttemptAndOutOfRangeRandomAreClamped() {
        assertEquals(800L, Backoff.delayMs(-5, random = 0.0))
        val a = Backoff.delayMs(0, random = -1.0)
        assertEquals(800L, a)
        val b = Backoff.delayMs(0, random = 5.0)
        assertTrue(b <= 960L)
    }

    @Test
    fun customBaseAndMax() {
        assertEquals(250L, Backoff.delayMs(0, baseMs = 250, maxMs = 1000, random = 0.0))
        assertEquals(500L, Backoff.delayMs(1, baseMs = 250, maxMs = 1000, random = 0.0))
        assertEquals(1000L, Backoff.delayMs(2, baseMs = 250, maxMs = 1000, random = 0.0))
        assertEquals(1000L, Backoff.delayMs(10, baseMs = 250, maxMs = 1000, random = 0.0))
    }

    @Test
    fun labelIsHumanReadable() {
        assertEquals("0.8초", Backoff.label(800))
        assertEquals("1.6초", Backoff.label(1600))
        assertEquals("1초", Backoff.label(1000))
        assertEquals("15초", Backoff.label(15000))
        assertEquals("0초", Backoff.label(0))
    }
}
