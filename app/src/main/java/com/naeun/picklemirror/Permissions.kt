package com.naeun.picklemirror

/**
 * v0.2.2: 권한 체크리스트의 판정 로직 (순수 Kotlin — 단위 테스트 대상).
 *
 * 메인 화면 상단 카드와 송신기 `GET /status` 가 같은 기준을 쓴다.
 *  - 접근성 서비스   : Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES 문자열에서 확인
 *  - 다른 앱 위에 표시: Settings.canDrawOverlays(context)
 *  - 배터리 최적화 제외: PowerManager.isIgnoringBatteryOptimizations(packageName)
 *  - 화면 캡처 동의   : SenderService.projectionActive (MediaProjection 은 앱을 다시 시작하면
 *                       시스템 팝업으로 다시 승인받아야 한다)
 */
object PermissionStatus {

    /** 매니페스트에 등록된 접근성 서비스 클래스 이름 */
    const val ACCESSIBILITY_CLASS = "com.naeun.picklemirror.sender.MirrorAccessibilityService"

    const val KEY_ACCESSIBILITY = "accessibility"
    const val KEY_OVERLAY = "overlay"
    const val KEY_BATTERY = "battery"
    const val KEY_PROJECTION = "projection"

    data class Item(val key: String, val label: String, val granted: Boolean)

    /**
     * `Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES` 값에서 우리 접근성 서비스가 켜져 있는지.
     *
     * 형식은 "패키지/클래스:패키지/클래스" 이고, 클래스는
     * `com.naeun.picklemirror.sender.MirrorAccessibilityService` 또는
     * 패키지를 줄인 `.sender.MirrorAccessibilityService` 둘 다 올 수 있다.
     */
    fun isAccessibilityEnabled(
        enabledServices: String?,
        packageName: String = "com.naeun.picklemirror",
        serviceClass: String = ACCESSIBILITY_CLASS
    ): Boolean {
        if (enabledServices.isNullOrBlank()) return false
        return enabledServices.split(':').any { entry ->
            val e = entry.trim()
            val slash = e.indexOf('/')
            if (slash <= 0 || slash >= e.length - 1) return@any false
            val pkg = e.substring(0, slash).trim()
            if (pkg != packageName) return@any false
            var cls = e.substring(slash + 1).trim()
            if (cls.startsWith(".")) cls = pkg + cls
            cls == serviceClass
        }
    }

    /** 네 항목을 항상 같은 순서로 만든다. */
    fun checklist(
        accessibility: Boolean,
        overlay: Boolean,
        batteryUnrestricted: Boolean,
        projectionConsent: Boolean
    ): List<Item> = listOf(
        Item(KEY_ACCESSIBILITY, "접근성 서비스 (화면 캡처 · 터치)", accessibility),
        Item(KEY_OVERLAY, "다른 앱 위에 표시 (오버레이)", overlay),
        Item(KEY_BATTERY, "배터리 최적화 제외", batteryUnrestricted),
        Item(KEY_PROJECTION, "화면 캡처 동의 (H.264 · 재시작 시 재승인)", projectionConsent)
    )

    /** "3/4 허용" 요약 */
    fun summary(items: List<Item>): String = "${items.count { it.granted }}/${items.size} 허용"

    fun allGranted(items: List<Item>): Boolean = items.isNotEmpty() && items.all { it.granted }

    fun missingCount(items: List<Item>): Int = items.count { !it.granted }

    /**
     * v0.2.3: 체크리스트 본문 펼침 여부.
     * 미허용 항목이 있으면 항상 펼치고, 4개 모두 허용일 때만 접을 수 있다(기본 접힘).
     */
    fun isExpanded(allGranted: Boolean, userExpanded: Boolean): Boolean = !allGranted || userExpanded

    /**
     * v0.2.3: 카드 헤더 한 줄 요약.
     *  - 모두 허용: "✓ 권한 4/4 준비 완료 · 펼치기" / "✓ 권한 4/4 준비 완료 · 접기"
     *  - 미허용 있음: "3/4 허용 · 접기"
     */
    fun headerText(items: List<Item>, expanded: Boolean): String {
        val arrow = if (expanded) "접기" else "펼치기"
        return if (allGranted(items)) {
            "✓ 권한 ${items.size}/${items.size} 준비 완료 · $arrow"
        } else {
            "${summary(items)} · $arrow"
        }
    }
}
