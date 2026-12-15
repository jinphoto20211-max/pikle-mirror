package com.naeun.picklemirror.proto

/**
 * 스트리밍 해상도 계산 (순수 Kotlin).
 *
 * 화면 전체(예: 1080x2340)를 그대로 인코딩하면 비트레이트·발열이 커진다.
 * 미니창은 150~320dp 이므로 가로 [maxWidth] 까지 줄이고, 인코더가 요구하는
 * **짝수** 크기로 맞춘다(홀수는 일부 기기에서 configure 실패).
 */
object StreamSize {

    /** 인코더가 받아 주는 최소 크기 */
    const val MIN_SIDE = 16

    /** 원본 비율을 유지하며 가로를 [maxWidth] 이하로 줄인 (width, height). 둘 다 짝수. */
    fun scaled(screenWidth: Int, screenHeight: Int, maxWidth: Int): Pair<Int, Int> {
        if (screenWidth <= 0 || screenHeight <= 0) return MIN_SIDE to MIN_SIDE
        val cap = if (maxWidth < MIN_SIDE) MIN_SIDE else maxWidth
        val w: Int
        val h: Int
        if (screenWidth <= cap) {
            w = screenWidth
            h = screenHeight
        } else {
            w = cap
            h = Math.round(screenHeight.toDouble() * cap / screenWidth).toInt()
        }
        return even(w) to even(h)
    }

    private fun even(v: Int): Int {
        val e = v and 0xFFFE
        return if (e < MIN_SIDE) MIN_SIDE else e
    }
}
