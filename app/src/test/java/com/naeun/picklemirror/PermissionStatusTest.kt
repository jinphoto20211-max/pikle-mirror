package com.naeun.picklemirror

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** v0.2.2 권한 체크리스트 판정 로직. */
class PermissionStatusTest {

    private val pkg = "com.naeun.picklemirror"
    private val cls = PermissionStatus.ACCESSIBILITY_CLASS

    @Test
    fun accessibilityEnabledWithFullClassName() {
        val setting = "$pkg/$cls"
        assertTrue(PermissionStatus.isAccessibilityEnabled(setting))
    }

    @Test
    fun accessibilityEnabledWithShortClassName() {
        val setting = "$pkg/.sender.MirrorAccessibilityService"
        assertTrue(PermissionStatus.isAccessibilityEnabled(setting))
    }

    @Test
    fun accessibilityFoundInsideColonSeparatedList() {
        val setting = "com.android.talkback/com.android.talkback.TalkBackService:$pkg/.sender.MirrorAccessibilityService:com.other/.Svc"
        assertTrue(PermissionStatus.isAccessibilityEnabled(setting))
    }

    @Test
    fun accessibilityDisabledWhenEmptyNullOrOtherApp() {
        assertFalse(PermissionStatus.isAccessibilityEnabled(null))
        assertFalse(PermissionStatus.isAccessibilityEnabled(""))
        assertFalse(PermissionStatus.isAccessibilityEnabled("   "))
        // 다른 앱의 비슷한 이름, 다른 클래스
        assertFalse(PermissionStatus.isAccessibilityEnabled("com.other/$cls"))
        assertFalse(PermissionStatus.isAccessibilityEnabled("$pkg/.sender.OtherService"))
        // 패키지만 있고 클래스가 없는 깨진 항목
        assertFalse(PermissionStatus.isAccessibilityEnabled("$pkg/"))
    }

    @Test
    fun checklistKeepsFourItemsInFixedOrder() {
        val items = PermissionStatus.checklist(
            accessibility = true,
            overlay = false,
            batteryUnrestricted = true,
            projectionConsent = false
        )
        assertEquals(4, items.size)
        assertEquals(
            listOf(
                PermissionStatus.KEY_ACCESSIBILITY,
                PermissionStatus.KEY_OVERLAY,
                PermissionStatus.KEY_BATTERY,
                PermissionStatus.KEY_PROJECTION
            ),
            items.map { it.key }
        )
        assertEquals(listOf(true, false, true, false), items.map { it.granted })
    }

    @Test
    fun summaryAndCounts() {
        val items = PermissionStatus.checklist(
            accessibility = true,
            overlay = true,
            batteryUnrestricted = false,
            projectionConsent = true
        )
        assertEquals("3/4 허용", PermissionStatus.summary(items))
        assertEquals(1, PermissionStatus.missingCount(items))
        assertFalse(PermissionStatus.allGranted(items))

        val all = PermissionStatus.checklist(true, true, true, true)
        assertEquals("4/4 허용", PermissionStatus.summary(all))
        assertTrue(PermissionStatus.allGranted(all))
    }

    @Test
    fun v023ChecklistCollapsesOnlyWhenAllGranted() {
        val all = PermissionStatus.checklist(true, true, true, true)
        val missing = PermissionStatus.checklist(true, false, true, true)
        // 모두 허용 → 기본 접힘, 사용자가 펼치면 펼침
        assertFalse(PermissionStatus.isExpanded(PermissionStatus.allGranted(all), false))
        assertTrue(PermissionStatus.isExpanded(PermissionStatus.allGranted(all), true))
        // 하나라도 빠지면 사용자가 접어도 항상 펼침
        assertTrue(PermissionStatus.isExpanded(PermissionStatus.allGranted(missing), false))
        assertTrue(PermissionStatus.isExpanded(PermissionStatus.allGranted(missing), true))
    }

    @Test
    fun v023HeaderTextForCollapsedAndExpanded() {
        val all = PermissionStatus.checklist(true, true, true, true)
        val missing = PermissionStatus.checklist(true, false, true, true)
        assertEquals("✓ 권한 4/4 준비 완료 · 펼치기", PermissionStatus.headerText(all, false))
        assertEquals("✓ 권한 4/4 준비 완료 · 접기", PermissionStatus.headerText(all, true))
        assertEquals("3/4 허용 · 접기", PermissionStatus.headerText(missing, true))
        assertEquals("3/4 허용 · 펼치기", PermissionStatus.headerText(missing, false))
    }
}
