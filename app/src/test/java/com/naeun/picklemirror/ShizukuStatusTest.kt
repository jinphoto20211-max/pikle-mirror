package com.naeun.picklemirror

import com.naeun.picklemirror.shizuku.ShizukuStatus
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * v0.3.0-poc: Shizuku 상태 판정 · 다음 행동 안내.
 *  - 설치 → 바인더 → 권한 → UserService 연결 순서로 다음 행동을 안내한다.
 *  - 모든 조건이 맞아야만 가상화면을 만들 수 있다(isReady).
 */
class ShizukuStatusTest {

    private val empty = ShizukuStatus.Snapshot()

    @Test
    fun notInstalledAsksToInstallShizuku() {
        assertFalse(ShizukuStatus.isReady(empty))
        assertEquals(ShizukuStatus.NextAction.INSTALL_SHIZUKU, ShizukuStatus.nextAction(empty))
        assertTrue(ShizukuStatus.shortStatus(empty).contains("미설치"))
        assertTrue(ShizukuStatus.label(empty).contains("설치"))
        assertTrue(ShizukuStatus.actionButtonText(empty).contains("설치"))
    }

    @Test
    fun installedButBinderDeadAsksToStartShizuku() {
        val s = ShizukuStatus.Snapshot(installed = true)
        assertEquals(ShizukuStatus.NextAction.START_SHIZUKU, ShizukuStatus.nextAction(s))
        assertTrue(ShizukuStatus.shortStatus(s).contains("시작"))
        assertTrue(ShizukuStatus.actionButtonText(s).contains("Shizuku 앱"))
    }

    @Test
    fun permissionMissingAsksForPermission() {
        val s = ShizukuStatus.Snapshot(installed = true, binderAlive = true)
        assertFalse(ShizukuStatus.isReady(s))
        assertEquals(ShizukuStatus.NextAction.REQUEST_PERMISSION, ShizukuStatus.nextAction(s))
        assertTrue(ShizukuStatus.actionButtonText(s).contains("권한"))
    }

    @Test
    fun grantedButServiceNotConnectedAsksToWait() {
        val s = ShizukuStatus.Snapshot(
            installed = true, binderAlive = true, permissionGranted = true
        )
        assertFalse(ShizukuStatus.isReady(s))
        assertEquals(ShizukuStatus.NextAction.CONNECT_SERVICE, ShizukuStatus.nextAction(s))
        assertTrue(ShizukuStatus.shortStatus(s).contains("연결"))
    }

    @Test
    fun readyShowsShellUid2000() {
        val s = ShizukuStatus.Snapshot(
            installed = true, binderAlive = true, permissionGranted = true,
            userServiceConnected = true, uid = 2000, version = 13
        )
        assertTrue(ShizukuStatus.isReady(s))
        assertEquals(ShizukuStatus.NextAction.READY, ShizukuStatus.nextAction(s))
        assertTrue(ShizukuStatus.shortStatus(s).contains("2000"))
        assertTrue(ShizukuStatus.shortStatus(s).startsWith("✓"))
        assertTrue(ShizukuStatus.actionButtonText(s).contains("허용"))
    }

    @Test
    fun readyFallsBackTo2000WhenUidMissing() {
        val s = ShizukuStatus.Snapshot(
            installed = true, binderAlive = true, permissionGranted = true,
            userServiceConnected = true, uid = 0
        )
        assertTrue(ShizukuStatus.label(s).contains("2000"))
    }

    @Test
    fun notReadyErrorIncludesReasonAndLastError() {
        val s = ShizukuStatus.Snapshot(
            installed = true, binderAlive = true, permissionGranted = false,
            lastError = "binder died"
        )
        val msg = ShizukuStatus.notReadyError(s)
        assertTrue(msg.contains("준비되지 않았어요"))
        assertTrue(msg.contains("권한"))
        assertTrue(msg.contains("binder died"))
    }

    @Test
    fun constantsMatchShizukuManagerAndShell() {
        assertEquals("moe.shizuku.manager", ShizukuStatus.MANAGER_PACKAGE)
        assertEquals(2000, ShizukuStatus.SHELL_UID)
        assertTrue(ShizukuStatus.REQUEST_CODE_PERMISSION > 0)
    }
}
