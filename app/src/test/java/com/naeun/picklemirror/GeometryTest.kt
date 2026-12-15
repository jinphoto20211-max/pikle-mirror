package com.naeun.picklemirror

import com.naeun.picklemirror.proto.StreamSize
import com.naeun.picklemirror.viewer.Fit
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/** 미니창 좌표·크기 계산 (레터박스 보정 포함). */
class GeometryTest {

    @Test
    fun fitCenterPutsLetterboxSymmetrically() {
        // 1080x2340 영상을 300x500 뷰에 fitCenter 로 그리면 좌우가 남는다.
        val box = Fit.fitCenter(1080, 2340, 300, 500)!!
        assertEquals(0f, box.top, 0.01f)
        assertEquals(500f, box.height, 0.01f)
        assertEquals(230.77f, box.width, 0.1f)
        assertEquals(34.6f, box.left, 0.1f)
        assertEquals(box.left, 300f - box.right, 0.01f)
    }

    @Test
    fun touchInsideVideoMapsToNormalizedCoordinates() {
        val box = Fit.fitCenter(1080, 2340, 300, 500)!!
        assertEquals(0f, box.normalizeX(box.left), 0.0001f)
        assertEquals(1f, box.normalizeX(box.right), 0.0001f)
        assertEquals(0.5f, box.normalizeX(150f), 0.0001f)
        assertEquals(0f, box.normalizeY(0f), 0.0001f)
        assertEquals(1f, box.normalizeY(500f), 0.0001f)
    }

    @Test
    fun touchInLetterboxIsClampedToEdge() {
        val box = Fit.fitCenter(1080, 2340, 300, 500)!!
        // 왼쪽 검은 여백을 눌러도 영상 왼쪽 끝(0)으로 보정된다
        assertEquals(0f, box.normalizeX(2f), 0.0001f)
        // 오른쪽 여백
        assertEquals(1f, box.normalizeX(298f), 0.0001f)
    }

    @Test
    fun equalAspectFillsWholeView() {
        val box = Fit.fitCenter(720, 1560, 300, 650)!!
        assertEquals(0f, box.left, 0.01f)
        assertEquals(0f, box.top, 0.01f)
        assertEquals(300f, box.width, 0.01f)
        assertEquals(650f, box.height, 0.01f)
    }

    @Test
    fun portraitVideoInWideViewGetsLeftRightBars() {
        val box = Fit.fitCenter(480, 1040, 400, 400)!!
        assertEquals(0f, box.top, 0.01f)
        assertEquals(400f, box.height, 0.01f)
        // 480:1040 = 0.4615 → 폭 184.6
        assertEquals(184.6f, box.width, 0.2f)
        assertEquals(107.7f, box.left, 0.2f)
    }

    @Test
    fun zeroSizesGiveNull() {
        assertNull(Fit.fitCenter(0, 100, 100, 100))
        assertNull(Fit.fitCenter(100, 0, 100, 100))
        assertNull(Fit.fitCenter(100, 100, 0, 100))
    }

    @Test
    fun normalizeHandlesDegenerateArea() {
        assertEquals(0f, Fit.normalize(50f, 0f, 0f), 0.0001f)
        assertEquals(0.5f, Fit.normalize(50f, 0f, 100f), 0.0001f)
        assertEquals(0f, Fit.normalize(-10f, 0f, 100f), 0.0001f)
        assertEquals(1f, Fit.normalize(500f, 0f, 100f), 0.0001f)
    }

    @Test
    fun streamSizeScalesKeepingAspectAndEvenSides() {
        // 1080x2340 화면을 가로 720 으로 → 720x1560
        assertEquals(720 to 1560, StreamSize.scaled(1080, 2340, 720))
        // 720x1558 → 높이가 짝수로 맞춰진다
        val (w, h) = StreamSize.scaled(1080, 2337, 720)
        assertEquals(720, w)
        assertEquals(0, h % 2)
        // 원본이 더 작으면 그대로(짝수 보정)
        assertEquals(480 to 1040, StreamSize.scaled(480, 1040, 720))
        // 최소 크기
        assertEquals(StreamSize.MIN_SIDE, StreamSize.scaled(10, 10, 720).first)
        // 회전(가로 방향) 도 같은 규칙
        val landscape = StreamSize.scaled(2340, 1080, 1080)
        assertEquals(1080 to 498, landscape)
    }
}
