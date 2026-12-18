package com.naeun.picklemirror

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import java.io.File

/**
 * v0.2.3: 화면 가로·세로 전환 규칙.
 *  - 미니창 방향: 자동 → 가로 → 세로 → 자동, 영상과 창 방향이 다르면 90° 회전.
 *  - 공기계 화면 회전: 자동 회전 / 가로 고정 / 세로 고정 시스템 설정 값.
 *  - 전환 기능이 레이아웃·서비스·매니페스트에 실제로 배선돼 있는지 확인.
 */
class RotationTest {

    private val portraitW = 720
    private val portraitH = 1560
    private val landscapeW = 1560
    private val landscapeH = 720

    @Test
    fun viewerModeCyclesAutoLandscapePortrait() {
        assertEquals(ViewerOrientation.AUTO, ViewerOrientation.normalize(null))
        assertEquals(ViewerOrientation.AUTO, ViewerOrientation.normalize("bogus"))
        assertEquals(ViewerOrientation.LANDSCAPE, ViewerOrientation.next(ViewerOrientation.AUTO))
        assertEquals(ViewerOrientation.PORTRAIT, ViewerOrientation.next(ViewerOrientation.LANDSCAPE))
        assertEquals(ViewerOrientation.AUTO, ViewerOrientation.next(ViewerOrientation.PORTRAIT))
        assertEquals("가로", ViewerOrientation.label(ViewerOrientation.LANDSCAPE))
        assertEquals("세로", ViewerOrientation.label(ViewerOrientation.PORTRAIT))
        assertEquals("자동", ViewerOrientation.label(ViewerOrientation.AUTO))
        assertEquals("⟳", ViewerOrientation.icon(ViewerOrientation.AUTO))
        assertEquals("▭", ViewerOrientation.icon(ViewerOrientation.LANDSCAPE))
        assertEquals("▯", ViewerOrientation.icon(ViewerOrientation.PORTRAIT))
    }

    @Test
    fun autoModeFollowsVideoOrientation() {
        val portrait = ViewerOrientation.compute(
            mode = ViewerOrientation.AUTO, big = false, maxWidthDp = 370,
            videoW = portraitW, videoH = portraitH, fallbackAspect = 2.167f
        )
        assertTrue(portrait.targetPortrait)
        assertEquals(0, portrait.rotationDeg)
        assertEquals(150, portrait.widthDp)
        assertEquals(325, portrait.heightDp)

        val landscape = ViewerOrientation.compute(
            mode = ViewerOrientation.AUTO, big = false, maxWidthDp = 370,
            videoW = landscapeW, videoH = landscapeH, fallbackAspect = 2.167f
        )
        assertFalse(landscape.targetPortrait)
        assertEquals(0, landscape.rotationDeg)
        assertEquals(325, landscape.widthDp)
        assertEquals(150, landscape.heightDp)

        // 아직 영상을 모를 때는 기본 세로 비율로 시작
        val unknown = ViewerOrientation.compute(
            mode = ViewerOrientation.AUTO, big = false, maxWidthDp = 370,
            videoW = 0, videoH = 0, fallbackAspect = 2.22f
        )
        assertTrue(unknown.targetPortrait)
        assertEquals(0, unknown.rotationDeg)
        assertEquals(150, unknown.widthDp)
        assertEquals(333, unknown.heightDp)
    }

    @Test
    fun forcedLandscapeRotatesPortraitVideoAndSwapsWindow() {
        val forced = ViewerOrientation.compute(
            mode = ViewerOrientation.LANDSCAPE, big = false, maxWidthDp = 370,
            videoW = portraitW, videoH = portraitH, fallbackAspect = 2.167f
        )
        assertFalse(forced.targetPortrait)
        assertEquals(90, forced.rotationDeg)
        assertEquals(325, forced.widthDp)
        assertEquals(150, forced.heightDp)

        // 이미 가로인 영상은 회전하지 않고 그대로 가로 창에 맞춘다
        val alreadyLandscape = ViewerOrientation.compute(
            mode = ViewerOrientation.LANDSCAPE, big = false, maxWidthDp = 370,
            videoW = landscapeW, videoH = landscapeH, fallbackAspect = 2.167f
        )
        assertEquals(0, alreadyLandscape.rotationDeg)
        assertEquals(325, alreadyLandscape.widthDp)
        assertEquals(150, alreadyLandscape.heightDp)
    }

    @Test
    fun forcedPortraitRotatesLandscapeVideoIntoTallWindow() {
        val forced = ViewerOrientation.compute(
            mode = ViewerOrientation.PORTRAIT, big = false, maxWidthDp = 370,
            videoW = landscapeW, videoH = landscapeH, fallbackAspect = 2.167f
        )
        assertTrue(forced.targetPortrait)
        assertEquals(90, forced.rotationDeg)
        assertEquals(150, forced.widthDp)
        assertEquals(325, forced.heightDp)

        val alreadyPortrait = ViewerOrientation.compute(
            mode = ViewerOrientation.PORTRAIT, big = false, maxWidthDp = 370,
            videoW = portraitW, videoH = portraitH, fallbackAspect = 2.167f
        )
        assertEquals(0, alreadyPortrait.rotationDeg)
        assertEquals(150, alreadyPortrait.widthDp)
    }

    @Test
    fun bigWindowIsClampedToScreenWidth() {
        val bigLandscape = ViewerOrientation.compute(
            mode = ViewerOrientation.LANDSCAPE, big = true, maxWidthDp = 374,
            videoW = portraitW, videoH = portraitH, fallbackAspect = 2.167f
        )
        assertTrue("가로 큰 창은 화면 너비를 넘지 않아야 한다", bigLandscape.widthDp <= 374)
        assertEquals(374, bigLandscape.widthDp)
        assertEquals(90, bigLandscape.rotationDeg)
        assertTrue(bigLandscape.heightDp in 165..180)

        val bigPortrait = ViewerOrientation.compute(
            mode = ViewerOrientation.AUTO, big = true, maxWidthDp = 374,
            videoW = portraitW, videoH = portraitH, fallbackAspect = 2.167f
        )
        assertEquals(320, bigPortrait.widthDp)
        assertEquals(0, bigPortrait.rotationDeg)
        assertTrue(bigPortrait.heightDp > 650)
    }

    @Test
    fun absurdAspectIsClamped() {
        val layout = ViewerOrientation.compute(
            mode = ViewerOrientation.LANDSCAPE, big = false, maxWidthDp = 370,
            videoW = 1000, videoH = 4000, fallbackAspect = 2.167f
        )
        // 아주 긴 화면이라도 세로 비율은 2.6 까지만 허용해 가로 창이 지나치게 길어지지 않는다
        assertEquals(370, layout.widthDp)
        assertTrue(layout.heightDp in 135..150)
    }

    @Test
    fun senderRotationCyclesAndMapsToSystemSettings() {
        assertEquals(SenderRotation.AUTO, SenderRotation.normalize("nope"))
        assertEquals(SenderRotation.LANDSCAPE, SenderRotation.next(SenderRotation.AUTO))
        assertEquals(SenderRotation.PORTRAIT, SenderRotation.next(SenderRotation.LANDSCAPE))
        assertEquals(SenderRotation.AUTO, SenderRotation.next(SenderRotation.PORTRAIT))

        assertEquals("자동 회전", SenderRotation.label(SenderRotation.AUTO))
        assertEquals("가로 고정", SenderRotation.label(SenderRotation.LANDSCAPE))
        assertEquals("세로 고정", SenderRotation.label(SenderRotation.PORTRAIT))
        assertTrue(SenderRotation.buttonText(SenderRotation.LANDSCAPE).contains("가로 고정"))

        // 자동 회전 → ACCELEROMETER_ROTATION=1
        assertEquals(1, SenderRotation.accelerometerEnabled(SenderRotation.AUTO))
        // 고정 → ACCELEROMETER_ROTATION=0 + USER_ROTATION 고정
        assertEquals(0, SenderRotation.accelerometerEnabled(SenderRotation.LANDSCAPE))
        assertEquals(1, SenderRotation.userRotation(SenderRotation.LANDSCAPE)) // Surface.ROTATION_90
        assertEquals(0, SenderRotation.accelerometerEnabled(SenderRotation.PORTRAIT))
        assertEquals(0, SenderRotation.userRotation(SenderRotation.PORTRAIT)) // Surface.ROTATION_0
    }

    private fun sourceFile(relative: String): File {
        val candidates = listOf(
            "src/main/$relative",
            "app/src/main/$relative",
            "../app/src/main/$relative"
        )
        for (path in candidates) {
            val f = File(path)
            if (f.isFile) return f
        }
        fail("파일을 찾지 못했습니다: $relative (작업 디렉터리: ${File(".").absolutePath})")
        throw AssertionError("unreachable")
    }

    @Test
    fun rotationFeatureIsWiredIntoLayoutServicesAndManifest() {
        val overlay = sourceFile("java/com/naeun/picklemirror/viewer/OverlayService.kt").readText()
        assertTrue("미니창 회전 버튼 배선", overlay.contains("R.id.btnRotate"))
        assertTrue("미니창 회전 사이클 처리", overlay.contains("cycleOrientation()"))
        assertTrue("미니창 방향 계산에 ViewerOrientation.compute 사용", overlay.contains("ViewerOrientation.compute("))
        assertTrue("회전 시 영상 뷰 변환", overlay.contains("applyContentTransform()"))

        val main = sourceFile("java/com/naeun/picklemirror/MainActivity.kt").readText()
        assertTrue("공기계 회전 버튼 배선", main.contains("cycleSenderRotation()"))
        assertTrue("시스템 설정 변경 확인", main.contains("Settings.ACTION_MANAGE_WRITE_SETTINGS"))
        assertTrue("USER_ROTATION 적용", main.contains("Settings.System.USER_ROTATION"))

        val manifest = sourceFile("AndroidManifest.xml").readText()
        assertTrue("WRITE_SETTINGS 권한 선언", manifest.contains("android.permission.WRITE_SETTINGS"))

        val overlayXml = sourceFile("res/layout/overlay_card.xml").readText()
        assertTrue("하단 바에 btnRotate 버튼", overlayXml.contains("@+id/btnRotate"))
    }
}
