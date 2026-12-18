package com.naeun.picklemirror.shizuku

/**
 * v0.3.0-poc: Shizuku 가상화면 PoC 의 순수 Kotlin 규칙 (Android 의존 없음 — 단위 테스트 대상).
 *
 * - [ShizukuStatus]        : Shizuku 설치/바인더/권한/UserService 연결 상태와 다음 행동 안내
 * - [VirtualDisplaySpec]   : 가상화면 크기 정규화 · VirtualDisplay 플래그 후보(제조사/OS 호환) · 슬롯/포트/채널
 * - [DisplayInput]         : 정규화 좌표 → 픽셀 변환(가상화면 크기 기준) · 키 이름 → 키코드
 * - [ChannelEndpoint]      : 뷰어 화면 채널(공기계 / 가상화면 1·2) 과 WebSocket 주소 포트 치환
 * - [VirtualDisplayInfo]   : `/status` · `/displays` 가 노출하는 가상화면 상태
 */
object ShizukuStatus {

    /** Shizuku Manager 앱 패키지 이름 */
    const val MANAGER_PACKAGE = "moe.shizuku.manager"

    /** Shizuku UserService 가 실행되는 shell UID */
    const val SHELL_UID = 2000

    /** Shizuku 권한 요청 코드 */
    const val REQUEST_CODE_PERMISSION = 4201

    data class Snapshot(
        val installed: Boolean = false,
        val binderAlive: Boolean = false,
        val permissionGranted: Boolean = false,
        val userServiceConnected: Boolean = false,
        val uid: Int = 0,
        val version: Int = 0,
        val lastError: String? = null
    )

    /** 지금 사용자가 해야 할 다음 행동 */
    enum class NextAction {
        INSTALL_SHIZUKU,
        START_SHIZUKU,
        REQUEST_PERMISSION,
        CONNECT_SERVICE,
        READY
    }

    /** 가상화면 생성·스트리밍에 필요한 모든 조건이 준비됐는지 */
    fun isReady(s: Snapshot): Boolean =
        s.installed && s.binderAlive && s.permissionGranted && s.userServiceConnected

    fun nextAction(s: Snapshot): NextAction = when {
        !s.installed -> NextAction.INSTALL_SHIZUKU
        !s.binderAlive -> NextAction.START_SHIZUKU
        !s.permissionGranted -> NextAction.REQUEST_PERMISSION
        !s.userServiceConnected -> NextAction.CONNECT_SERVICE
        else -> NextAction.READY
    }

    /** 한 줄 상태 문구 (공기계 탭 PoC 카드 · 로그 · HTTP 오류 메시지에 공용) */
    fun shortStatus(s: Snapshot): String = when (nextAction(s)) {
        NextAction.INSTALL_SHIZUKU -> "○ Shizuku 미설치 — Shizuku 앱을 먼저 설치하세요"
        NextAction.START_SHIZUKU -> "○ Shizuku 서비스 꺼짐 — Shizuku 앱에서 '시작'을 누르세요"
        NextAction.REQUEST_PERMISSION -> "○ Shizuku 권한 필요 — [Shizuku 권한 허용]을 누르세요"
        NextAction.CONNECT_SERVICE -> "◐ Shizuku 연결 중 — UserService 바인딩 대기"
        NextAction.READY -> "✓ Shizuku 준비됨 · shell UID ${if (s.uid > 0) s.uid else SHELL_UID}"
    }

    /** 상세 안내 문구 */
    fun label(s: Snapshot): String = when (nextAction(s)) {
        NextAction.INSTALL_SHIZUKU -> "Shizuku 앱이 설치돼 있지 않아요"
        NextAction.START_SHIZUKU -> "Shizuku 앱에서 서비스가 실행 중이 아니에요"
        NextAction.REQUEST_PERMISSION -> "Shizuku 권한이 허용되지 않았어요"
        NextAction.CONNECT_SERVICE -> "Shizuku UserService 에 연결 중이에요"
        NextAction.READY -> "Shizuku 준비 완료 (shell UID ${if (s.uid > 0) s.uid else SHELL_UID})"
    }

    /** 버튼 라벨 — 다음 행동에 맞춰 바꾼다 */
    fun actionButtonText(s: Snapshot): String = when (nextAction(s)) {
        NextAction.INSTALL_SHIZUKU -> "Shizuku 설치 안내"
        NextAction.START_SHIZUKU -> "Shizuku 앱 열기"
        NextAction.REQUEST_PERMISSION -> "Shizuku 권한 허용"
        NextAction.CONNECT_SERVICE -> "서비스 연결 중…"
        NextAction.READY -> "권한 허용됨 ✓"
    }

    /** 실패 문구에 원인을 함께 붙인다 */
    fun notReadyError(s: Snapshot): String =
        "Shizuku 서비스가 준비되지 않았어요 — ${label(s)}" + (s.lastError?.let { " ($it)" } ?: "")
}

object VirtualDisplaySpec {

    const val MIN_SIDE = 240
    const val MAX_SIDE = 2400
    const val MIN_DPI = 120
    const val MAX_DPI = 640

    const val DEFAULT_WIDTH = 720
    const val DEFAULT_HEIGHT = 1280
    const val DEFAULT_DPI = 320
    const val DEFAULT_PACKAGE = "com.android.settings"

    /** 1차 PoC 권장 상한 — 공기계 RAM 을 고려해 기본 화면 + 가상화면 1~2개 */
    const val MAX_DISPLAYS = 2

    // android.hardware.display.DisplayManager 의 VIRTUAL_DISPLAY_FLAG_* 숫자값을 그대로 복사해 둔다.
    // (구버전 OS 에서 상수가 없어도 NoSuchFieldError 가 나지 않게 scrcpy 와 같은 방식을 쓴다)
    const val FLAG_PUBLIC = 1 shl 0               // 1
    const val FLAG_PRESENTATION = 1 shl 1         // 2
    const val FLAG_SECURE = 1 shl 2               // 4
    const val FLAG_OWN_CONTENT_ONLY = 1 shl 3     // 8
    const val FLAG_AUTO_MIRROR = 1 shl 4          // 16
    const val FLAG_SUPPORTS_TOUCH = 1 shl 6       // 64
    const val FLAG_ROTATES_WITH_CONTENT = 1 shl 7 // 128
    const val FLAG_DESTROY_CONTENT_ON_REMOVAL = 1 shl 8 // 256
    const val FLAG_SHOULD_SHOW_SYSTEM_DECORATIONS = 1 shl 9 // 512
    const val FLAG_TRUSTED = 1 shl 10             // 1024
    const val FLAG_OWN_DISPLAY_GROUP = 1 shl 11   // 2048
    const val FLAG_ALWAYS_UNLOCKED = 1 shl 12     // 4096
    const val FLAG_TOUCH_FEEDBACK_DISABLED = 1 shl 13 // 8192
    const val FLAG_OWN_FOCUS = 1 shl 14           // 16384
    const val FLAG_DEVICE_DISPLAY_GROUP = 1 shl 15 // 32768

    data class Spec(val width: Int, val height: Int, val dpi: Int)

    /** 짝수로 맞춘다(홀수 크기는 일부 인코더·디스플레이에서 거부됨) */
    fun even(v: Int): Int {
        val e = v and 0xFFFE
        return if (e < MIN_SIDE) MIN_SIDE else e
    }

    fun normalize(width: Int, height: Int, dpi: Int = DEFAULT_DPI): Spec {
        val w = even(width.coerceIn(MIN_SIDE, MAX_SIDE))
        val h = even(height.coerceIn(MIN_SIDE, MAX_SIDE))
        val d = if (dpi <= 0) DEFAULT_DPI else dpi.coerceIn(MIN_DPI, MAX_DPI)
        return Spec(w, h, d)
    }

    fun orientationLabel(width: Int, height: Int): String =
        if (width > height) "landscape" else "portrait"

    /**
     * VirtualDisplay 생성 플래그 후보 목록 — 실패하면 다음 후보로 넘어가며 모든 예외를 모은다.
     * 1) API 33/34 의 최신 플래그까지 포함한 전체 scrcpy 방식(TRUSTED · OWN_DISPLAY_GROUP · OWN_FOCUS 등)
     * 2) TRUSTED 중심 최소 플래그
     * 3) PUBLIC + OWN_CONTENT_ONLY + SUPPORTS_TOUCH + DESTROY_CONTENT_ON_REMOVAL
     * 4) PUBLIC + OWN_CONTENT_ONLY (가장 고전적인 조합)
     *
     * AUTO_MIRROR 는 절대 넣지 않는다 — 물리 화면을 켜지 않고 독립 앱을 실행하는 가상화면이어야 한다.
     */
    fun flagCandidates(sdkInt: Int): List<Int> {
        val base = FLAG_PUBLIC or FLAG_PRESENTATION or FLAG_SUPPORTS_TOUCH or
            FLAG_ROTATES_WITH_CONTENT or FLAG_OWN_CONTENT_ONLY or FLAG_DESTROY_CONTENT_ON_REMOVAL
        var full = base
        if (sdkInt >= 33) {
            full = full or FLAG_TRUSTED or FLAG_OWN_DISPLAY_GROUP or
                FLAG_ALWAYS_UNLOCKED or FLAG_TOUCH_FEEDBACK_DISABLED
        }
        if (sdkInt >= 34) {
            full = full or FLAG_OWN_FOCUS or FLAG_DEVICE_DISPLAY_GROUP
        }

        var trusted = FLAG_OWN_CONTENT_ONLY or FLAG_SUPPORTS_TOUCH or
            FLAG_DESTROY_CONTENT_ON_REMOVAL or FLAG_ROTATES_WITH_CONTENT
        if (sdkInt >= 33) {
            trusted = trusted or FLAG_TRUSTED or FLAG_OWN_DISPLAY_GROUP or
                FLAG_ALWAYS_UNLOCKED or FLAG_TOUCH_FEEDBACK_DISABLED
        }

        val basic = FLAG_PUBLIC or FLAG_OWN_CONTENT_ONLY or FLAG_SUPPORTS_TOUCH or
            FLAG_DESTROY_CONTENT_ON_REMOVAL
        val minimal = FLAG_PUBLIC or FLAG_OWN_CONTENT_ONLY

        return listOf(full, trusted, basic, minimal).distinct()
    }

    /** 슬롯(1..MAX_DISPLAYS) → 스트리밍 포트. 1번 슬롯은 제어/API 겸용 기본 포트(vdPort) */
    fun slotPort(basePort: Int, slot: Int): Int = basePort + (slot.coerceIn(1, MAX_DISPLAYS) - 1)

    fun channelName(slot: Int): String = "vd${slot.coerceIn(1, MAX_DISPLAYS)}"

    /** 슬롯 배정 — 비어 있는 가장 낮은 슬롯(1..MAX_DISPLAYS), 가득 차면 null */
    fun nextFreeSlot(usedSlots: Collection<Int>): Int? =
        (1..MAX_DISPLAYS).firstOrNull { it !in usedSlots }
}

object DisplayInput {

    /** 정규화(0..1) 좌표를 가상화면 픽셀로 — 화면 밖은 가장자리로 자른다 */
    fun tap(nx: Float, ny: Float, width: Int, height: Int): Pair<Int, Int> {
        val w = width.coerceAtLeast(1)
        val h = height.coerceAtLeast(1)
        val px = (nx.coerceIn(0f, 1f) * w).toInt().coerceIn(0, w - 1)
        val py = (ny.coerceIn(0f, 1f) * h).toInt().coerceIn(0, h - 1)
        return px to py
    }

    /** 이미 픽셀 단위로 들어온 좌표를 화면 안으로 자른다 */
    fun clampPixel(x: Float, y: Float, width: Int, height: Int): Pair<Int, Int> {
        val w = width.coerceAtLeast(1)
        val h = height.coerceAtLeast(1)
        return x.toInt().coerceIn(0, w - 1) to y.toInt().coerceIn(0, h - 1)
    }

    /** 정규화 스와이프 → [x1, y1, x2, y2] 픽셀 */
    fun swipe(
        nx1: Float, ny1: Float, nx2: Float, ny2: Float,
        width: Int, height: Int
    ): IntArray {
        val (x1, y1) = tap(nx1, ny1, width, height)
        val (x2, y2) = tap(nx2, ny2, width, height)
        return intArrayOf(x1, y1, x2, y2)
    }

    fun swipePixels(
        x1: Float, y1: Float, x2: Float, y2: Float,
        width: Int, height: Int
    ): IntArray {
        val (a, b) = clampPixel(x1, y1, width, height)
        val (c, d) = clampPixel(x2, y2, width, height)
        return intArrayOf(a, b, c, d)
    }

    /** 뷰어·에이전트가 쓰는 키 이름 → Android 키코드 */
    fun keyCode(name: String): Int = when (name.trim().lowercase()) {
        "back" -> 4            // KEYCODE_BACK
        "home" -> 3            // KEYCODE_HOME
        "recents", "app_switch", "switch" -> 187 // KEYCODE_APP_SWITCH
        "notifications", "notification" -> 83    // KEYCODE_NOTIFICATION
        "enter" -> 66          // KEYCODE_ENTER
        "delete", "backspace" -> 67 // KEYCODE_DEL
        else -> -1
    }

    /** input keyevent 에 넘길 이름 (모르는 키는 그대로 KEYCODE_ 로 넘겨 본다) */
    fun keyEventName(name: String): String {
        val n = name.trim()
        if (n.startsWith("KEYCODE_")) return n.uppercase()
        return when (n.lowercase()) {
            "back" -> "KEYCODE_BACK"
            "home" -> "KEYCODE_HOME"
            "recents", "app_switch", "switch" -> "KEYCODE_APP_SWITCH"
            "notifications", "notification" -> "KEYCODE_NOTIFICATION"
            "enter" -> "KEYCODE_ENTER"
            "delete", "backspace" -> "KEYCODE_DEL"
            else -> "KEYCODE_${n.uppercase()}"
        }
    }
}

object ChannelEndpoint {

    const val CHANNEL_MAIN = "main"
    const val CHANNEL_VD1 = "vd1"
    const val CHANNEL_VD2 = "vd2"

    fun normalizeChannel(value: String?): String = when (value) {
        CHANNEL_VD1, CHANNEL_VD2 -> value
        else -> CHANNEL_MAIN
    }

    fun isVirtual(channel: String?): Boolean = normalizeChannel(channel) != CHANNEL_MAIN

    /** 채널에 해당하는 스트림 슬롯 (main=0, vd1=1, vd2=2) */
    fun slotForChannel(channel: String?): Int = when (normalizeChannel(channel)) {
        CHANNEL_VD1 -> 1
        CHANNEL_VD2 -> 2
        else -> 0
    }

    fun portForChannel(channel: String?, mainPort: Int, vdBasePort: Int): Int {
        val slot = slotForChannel(channel)
        return if (slot == 0) mainPort else VirtualDisplaySpec.slotPort(vdBasePort, slot)
    }

    fun label(channel: String?): String = when (normalizeChannel(channel)) {
        CHANNEL_VD1 -> "🧪 가상화면 1"
        CHANNEL_VD2 -> "🧪 가상화면 2"
        else -> "공기계 화면"
    }

    /**
     * WebSocket 주소의 포트만 바꾼다.
     * "ws://100.64.0.5:8765" · "ws://100.64.0.5:8765/path" · "ws://100.64.0.5" · "ws://[::1]:8765/x" 모두 처리.
     */
    fun withPort(wsUrl: String, newPort: Int): String {
        val trimmed = wsUrl.trim()
        if (trimmed.isEmpty()) return trimmed
        val schemeEnd = trimmed.indexOf("://")
        val scheme: String
        val rest: String
        if (schemeEnd >= 0) {
            scheme = trimmed.substring(0, schemeEnd + 3)
            rest = trimmed.substring(schemeEnd + 3)
        } else {
            scheme = ""
            rest = trimmed
        }
        val slash = rest.indexOf('/')
        val hostPort = if (slash >= 0) rest.substring(0, slash) else rest
        val path = if (slash >= 0) rest.substring(slash) else ""
        if (hostPort.isEmpty()) return trimmed
        val host: String = when {
            hostPort.startsWith("[") -> {
                val close = hostPort.indexOf(']')
                if (close >= 0) hostPort.substring(0, close + 1) else hostPort
            }
            hostPort.contains(':') -> hostPort.substringBefore(':')
            else -> hostPort
        }
        return "$scheme$host:$newPort$path"
    }
}

/** `/status` · `/displays` 와 UI 가 함께 쓰는 가상화면 한 개의 상태 */
data class VirtualDisplayInfo(
    val displayId: Int,
    val slot: Int,
    val name: String,
    val width: Int,
    val height: Int,
    val dpi: Int,
    val streaming: Boolean,
    val port: Int,
    val clients: Int = 0,
    val streamInfo: String = "-"
) {
    val channel: String get() = VirtualDisplaySpec.channelName(slot)
    val orientation: String get() = VirtualDisplaySpec.orientationLabel(width, height)
}
