package com.naeun.picklemirror

import com.naeun.picklemirror.sender.SenderService
import com.naeun.picklemirror.viewer.OverlayService
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import java.io.File

/**
 * v0.2.3: 종료(끄기) 버튼 · 알림 액션 · 빠른 상태 표시 규칙.
 *  - 미니창/송신이 돈 때만 빨간 '■ 끄기/중지' 로 바뀐다.
 *  - 알림창 액션은 각 서비스의 ACTION_STOP 으로 연결된다.
 *  - 알림 액션 배선이 OverlayService·SenderService·Notifs 소스에 실제로 들어가 있는지 확인한다.
 */
class ControlsTest {

    @Test
    fun viewerToggleShowsRedStopOnlyWhenRunning() {
        val running = Controls.viewerToggle(true)
        assertTrue(running.isStop)
        assertTrue(running.danger)
        assertTrue(running.label.contains("미니창 끄기"))
        assertTrue(running.label.startsWith("■"))

        val stopped = Controls.viewerToggle(false)
        assertFalse(stopped.isStop)
        assertFalse(stopped.danger)
        assertTrue(stopped.label.contains("미니창 띄우기"))
        assertTrue(stopped.label.startsWith("▶"))
    }

    @Test
    fun senderToggleShowsRedStopOnlyWhenRunning() {
        val running = Controls.senderToggle(true)
        assertTrue(running.isStop)
        assertTrue(running.danger)
        assertTrue(running.label.contains("송신 중지"))
        assertTrue(running.label.startsWith("■"))

        val stopped = Controls.senderToggle(false)
        assertFalse(stopped.isStop)
        assertFalse(stopped.danger)
        assertTrue(stopped.label.contains("송신 시작"))
        assertTrue(stopped.label.startsWith("▶"))
    }

    @Test
    fun notificationActionsStopTheRightServices() {
        val viewer = Controls.viewerNotificationActions()
        assertEquals(1, viewer.size)
        assertEquals("미니창 끄기", viewer[0].title)
        assertEquals(OverlayService.ACTION_STOP, viewer[0].action)
        assertEquals("com.naeun.picklemirror.STOP_OVERLAY", viewer[0].action)

        val sender = Controls.senderNotificationActions()
        assertEquals(1, sender.size)
        assertEquals("송신 중지", sender[0].title)
        assertEquals(SenderService.ACTION_STOP, sender[0].action)
        assertEquals("com.naeun.picklemirror.STOP_SENDER", sender[0].action)
    }

    @Test
    fun notificationRequestCodesAreUniqueAndPositive() {
        val codes = Controls.viewerNotificationActions() + Controls.senderNotificationActions()
        val id = codes.map { it.requestCode }
        assertEquals(id.size, id.toSet().size)
        assertTrue(id.all { it > 0 })
    }

    @Test
    fun quickStatusReflectsRunningAndProfile() {
        val idle = Controls.quickStatus(false, false, Prefs.PROFILE_HOME, 100)
        assertTrue(idle.contains("미니창 ○ 닫힘"))
        assertTrue(idle.contains("송신 ○ 중지됨"))
        assertTrue(idle.contains("🏠 집"))
        assertTrue(idle.contains("투명도 100%"))

        val busy = Controls.quickStatus(true, true, Prefs.PROFILE_EXT, 50)
        assertTrue(busy.contains("미니창 ● 떠 있음"))
        assertTrue(busy.contains("송신 ● 송신 중"))
        assertTrue(busy.contains("🌍 외부"))
        assertTrue(busy.contains("투명도 50%"))

        val auto = Controls.quickStatus(false, true, Prefs.PROFILE_AUTO, 75)
        assertTrue(auto.contains("🔄 자동"))
    }

    @Test
    fun profileIconsAndNames() {
        assertEquals("🏠", Controls.profileIcon(Prefs.PROFILE_HOME))
        assertEquals("🌍", Controls.profileIcon(Prefs.PROFILE_EXT))
        assertEquals("🔄", Controls.profileIcon(Prefs.PROFILE_AUTO))
        assertEquals("집", Controls.profileName(Prefs.PROFILE_HOME))
        assertEquals("외부", Controls.profileName(Prefs.PROFILE_EXT))
        assertEquals("자동", Controls.profileName(Prefs.PROFILE_AUTO))
    }

    private fun sourceFile(relative: String): File {
        val candidates = listOf(
            "src/main/java/$relative",
            "app/src/main/java/$relative",
            "../app/src/main/java/$relative"
        )
        for (path in candidates) {
            val f = File(path)
            if (f.isFile) return f
        }
        fail("소스 파일을 찾지 못했습니다: $relative (작업 디렉터리: ${File(".").absolutePath})")
        throw AssertionError("unreachable")
    }

    @Test
    fun notificationStopActionsAreWiredIntoBothServices() {
        val overlay = sourceFile("com/naeun/picklemirror/viewer/OverlayService.kt").readText()
        assertTrue(
            "OverlayService 알림에 미니창 끄기 액션이 연결돼야 한다",
            overlay.contains("Controls.viewerNotificationActions()")
        )
        assertTrue(
            "OverlayService 가 Notifs.stopServiceActions 로 알림 액션을 만들어야 한다",
            overlay.contains("Notifs.stopServiceActions(")
        )

        val sender = sourceFile("com/naeun/picklemirror/sender/SenderService.kt").readText()
        assertTrue(
            "SenderService 알림에 송신 중지 액션이 연결돼야 한다",
            sender.contains("Controls.senderNotificationActions()")
        )
        assertTrue(
            "SenderService 가 Notifs.stopServiceActions 로 알림 액션을 만들어야 한다",
            sender.contains("Notifs.stopServiceActions(")
        )

        val common = sourceFile("com/naeun/picklemirror/Common.kt").readText()
        assertTrue(
            "Notifs.build 가 액션 버튼을 실제로 붙여야 한다",
            common.contains("builder.addAction(action)")
        )
        assertTrue(
            "알림 액션은 서비스로 ACTION_STOP 을 보내는 PendingIntent 여야 한다",
            common.contains("PendingIntent.getService(")
        )
    }

    @Test
    fun overlayCloseButtonsCallStop() {
        val overlay = sourceFile("com/naeun/picklemirror/viewer/OverlayService.kt").readText()
        assertTrue(
            "알약의 ✕(btnClosePill) 버튼이 서비스를 종료해야 한다",
            overlay.contains("btnClosePill?.setOnClickListener { stopSelf() }")
        )
        assertTrue(
            "타이틀바 ✕(btnClose) 버튼이 서비스를 종료해야 한다",
            overlay.contains("view.findViewById<View>(R.id.btnClose).setOnClickListener")
        )
    }
}
