package com.naeun.picklemirror

import android.view.Surface

/**
 * v0.2.3: 화면 가로·세로 전환 규칙 (순수 Kotlin — 단위 테스트 대상).
 *
 *  - [ViewerOrientation] : 메인폰 미니창의 창 방향(자동 → 가로 → 세로 → 자동).
 *    영상 내용과 창 방향이 다르면 영상 뷰를 90° 회전해 창이 가로/세로로 자리 잡는다.
 *  - [SenderRotation]    : 공기계의 시스템 화면 회전(자동 회전 / 가로 고정 / 세로 고정).
 *    쓰려면 '시스템 설정 변경(WRITE_SETTINGS)' 허용이 필요하다.
 */
object ViewerOrientation {

    const val AUTO = "auto"
    const val LANDSCAPE = "landscape"
    const val PORTRAIT = "portrait"

    /** 기본 세로형 화면 비율(h/w) — 영상 정보를 아직 못 받았을 때 */
    const val DEFAULT_PORTRAIT_ASPECT = 2.167f

    fun normalize(mode: String?): String = when (mode) {
        LANDSCAPE, PORTRAIT -> mode
        else -> AUTO
    }

    /** 버튼 탭 순서: 자동 → 가로 → 세로 → 자동 */
    fun next(current: String?): String = when (normalize(current)) {
        AUTO -> LANDSCAPE
        LANDSCAPE -> PORTRAIT
        else -> AUTO
    }

    fun label(mode: String?): String = when (normalize(mode)) {
        LANDSCAPE -> "가로"
        PORTRAIT -> "세로"
        else -> "자동"
    }

    fun icon(mode: String?): String = when (normalize(mode)) {
        LANDSCAPE -> "▭"
        PORTRAIT -> "▯"
        else -> "⟳"
    }

    /** 계산된 미니창 크기(dp)와 영상 회전 각도 */
    data class Layout(
        val widthDp: Int,
        val heightDp: Int,
        val rotationDeg: Int,
        val targetPortrait: Boolean
    )

    /**
     * 미니창 영역의 크기(dp)와 영상 뷰 회전 각도를 구한다.
     *
     * @param mode [AUTO] / [LANDSCAPE] / [PORTRAIT]
     * @param big 큰 창(320dp)인지, 작은 창(150dp)인지
     * @param smallShortDp 작은 창의 짧은 변(dp) = 150
     * @param bigShortDp 큰 창의 짧은 변(dp) = 320
     * @param maxWidthDp 화면 밖으로 넘치지 않게 가로 최대값(화면 너비 - 여백)
     * @param videoW, videoH 수신 영상의 원본 크기 (0 이면 아직 모름)
     * @param fallbackAspect 영상 크기를 모를 때 쓰는 h/w 비율 (보통 2.22)
     */
    fun compute(
        mode: String?,
        big: Boolean,
        maxWidthDp: Int,
        videoW: Int,
        videoH: Int,
        fallbackAspect: Float,
        smallShortDp: Int = 150,
        bigShortDp: Int = 320
    ): Layout {
        val m = normalize(mode)
        val hasVideo = videoW > 0 && videoH > 0
        val fallback = if (fallbackAspect > 0.1f) fallbackAspect else DEFAULT_PORTRAIT_ASPECT
        val videoAspect = if (hasVideo) videoH.toFloat() / videoW.toFloat() else fallback
        val videoPortrait = videoAspect >= 1f

        // 영상이 가로든 세로든 "세로 화면 비율"을 구해 둔다 (가로 영상이면 역수)
        val portraitAspect = (if (videoPortrait) videoAspect else 1f / videoAspect)
            .coerceIn(1.2f, 2.6f)

        val targetPortrait = when (m) {
            PORTRAIT -> true
            LANDSCAPE -> false
            else -> videoPortrait
        }
        // 창의 h/w 비율
        val aspect = when {
            m == AUTO -> videoAspect
            targetPortrait -> portraitAspect
            else -> 1f / portraitAspect
        }

        val shortSide = (if (big) bigShortDp else smallShortDp).toFloat()
        var width: Float
        var height: Float
        if (aspect >= 1f) {
            width = shortSide
            height = width * aspect
        } else {
            height = shortSide
            width = height / aspect
        }
        val limit = maxWidthDp.coerceAtLeast(120)
        if (width > limit) {
            val scale = limit / width
            width *= scale
            height *= scale
        }
        val rotated = hasVideo && (targetPortrait != videoPortrait)
        return Layout(
            widthDp = width.toInt().coerceAtLeast(80),
            heightDp = height.toInt().coerceAtLeast(80),
            rotationDeg = if (rotated) 90 else 0,
            targetPortrait = targetPortrait
        )
    }
}

/** v0.2.3: 공기계(송신기)의 시스템 화면 회전 설정 */
object SenderRotation {

    const val AUTO = "auto"
    const val LANDSCAPE = "landscape"
    const val PORTRAIT = "portrait"

    fun normalize(mode: String?): String = when (mode) {
        LANDSCAPE, PORTRAIT -> mode
        else -> AUTO
    }

    /** 버튼 탭 순서: 자동 → 가로 고정 → 세로 고정 → 자동 */
    fun next(current: String?): String = when (normalize(current)) {
        AUTO -> LANDSCAPE
        LANDSCAPE -> PORTRAIT
        else -> AUTO
    }

    fun label(mode: String?): String = when (normalize(mode)) {
        LANDSCAPE -> "가로 고정"
        PORTRAIT -> "세로 고정"
        else -> "자동 회전"
    }

    fun buttonText(mode: String?): String = "📱 공기계 화면 회전: ${label(mode)}"

    /** Settings.System.ACCELEROMETER_ROTATION 값 (1 = 자동 회전, 0 = 고정) */
    fun accelerometerEnabled(mode: String?): Int =
        if (normalize(mode) == AUTO) 1 else 0

    /** Settings.System.USER_ROTATION 값 — 세로 기준 기기의 가로 고정은 ROTATION_90 */
    fun userRotation(mode: String?): Int = when (normalize(mode)) {
        LANDSCAPE -> Surface.ROTATION_90
        else -> Surface.ROTATION_0
    }
}
