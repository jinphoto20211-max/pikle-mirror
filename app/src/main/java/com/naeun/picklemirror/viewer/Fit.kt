package com.naeun.picklemirror.viewer

/**
 * 미니창 안에서 영상이 **실제로 그려지는 영역** 계산 (순수 Kotlin — 단위 테스트 대상).
 *
 * ImageView(scaleType=fitCenter)와 TextureView(H.264 모드) 둘 다 창 비율과 영상 비율이
 * 다르면 위아래(또는 좌우)에 검은 여백이 생긴다. 그 여백을 터치 좌표에서 빼야
 * 공기계의 정확한 위치가 눌린다.
 */
object Fit {

    /** 영상이 그려지는 사각형 (뷰 좌표계, px). */
    data class Box(val left: Float, val top: Float, val width: Float, val height: Float) {
        val right: Float get() = left + width
        val bottom: Float get() = top + height

        /** 뷰 x 좌표 → 영상 정규화 x (0..1) */
        fun normalizeX(x: Float): Float = Fit.normalize(x, left, width)

        /** 뷰 y 좌표 → 영상 정규화 y (0..1) */
        fun normalizeY(y: Float): Float = Fit.normalize(y, top, height)
    }

    /**
     * fitCenter 로 그려졌을 때의 영상 사각형. 가운데 정렬.
     * 크기가 0 이하이면 null (아직 레이아웃 전).
     */
    fun fitCenter(videoW: Int, videoH: Int, viewW: Int, viewH: Int): Box? {
        if (videoW <= 0 || videoH <= 0 || viewW <= 0 || viewH <= 0) return null
        val scale = minOf(viewW.toFloat() / videoW, viewH.toFloat() / videoH)
        val w = videoW * scale
        val h = videoH * scale
        return Box((viewW - w) / 2f, (viewH - h) / 2f, w, h)
    }

    /** 값을 [areaStart, areaStart+areaSize] 기준 0..1 로 정규화한다. */
    fun normalize(value: Float, areaStart: Float, areaSize: Float): Float {
        if (areaSize <= 0f) return 0f
        return ((value - areaStart) / areaSize).coerceIn(0f, 1f)
    }
}
