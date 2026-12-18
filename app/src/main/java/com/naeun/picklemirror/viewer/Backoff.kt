package com.naeun.picklemirror.viewer

/**
 * v0.2.2: 뷰어 WebSocket 자동 재연결 지수 백오프 (순수 Kotlin — 단위 테스트 대상).
 *
 * 연속 실패 횟수(attempt)가 늘수록 base × 2^attempt (최대 maxMs) 만큼 기다리고,
 * 최대 jitter 비율만큼의 무작위 지연을 더해 연결이 몰리지 않게 한다.
 * attempt = 0 → 약 0.8초, 1 → 약 1.6초, 2 → 약 3.2초 … 최대 15초.
 */
object Backoff {

    const val BASE_MS = 800L
    const val MAX_MS = 15_000L
    const val JITTER = 0.2

    fun delayMs(
        attempt: Int,
        baseMs: Long = BASE_MS,
        maxMs: Long = MAX_MS,
        jitter: Double = JITTER,
        random: Double = Math.random()
    ): Long {
        val safeBase = baseMs.coerceAtLeast(1L)
        val safeMax = maxMs.coerceAtLeast(safeBase)
        var capped = safeBase
        val exp = attempt.coerceIn(0, 30)
        for (i in 0 until exp) {
            if (capped >= safeMax) {
                capped = safeMax
                break
            }
            capped = minOf(safeMax, capped * 2)
        }
        val r = random.coerceIn(0.0, 1.0)
        val extra = (capped.toDouble() * jitter.coerceAtLeast(0.0) * r).toLong()
        return (capped + extra).coerceAtMost(safeMax)
    }

    /** 사람이 읽는 대기 시간: 800 → "0.8초", 15000 → "15초" */
    fun label(delayMs: Long): String {
        val tenths = (delayMs.coerceAtLeast(0L) + 50) / 100
        return if (tenths % 10 == 0L) "${tenths / 10}초" else "${tenths / 10}.${tenths % 10}초"
    }
}
