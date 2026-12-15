package com.naeun.picklemirror

import android.content.Context

/**
 * 앱 전체 설정. 서비스들은 각자 이 객체를 만들어 읽는다.
 */
class Prefs(context: Context) {

    private val sp = context.applicationContext
        .getSharedPreferences("pickle_mirror", Context.MODE_PRIVATE)

    companion object {
        const val MODE_WS = "ws"
        const val MODE_MCP = "mcp"

        /** 연결 프로필 */
        const val PROFILE_HOME = "home"   // 🏠 집 (WiFi)
        const val PROFILE_EXT = "ext"     // 🌍 외부 (Tailscale)
        const val PROFILE_AUTO = "auto"   // 🔄 자동 (집 → 외부)

        /** 미니창 투명도 허용 범위(%) */
        const val MIN_ALPHA = 30
        const val MAX_ALPHA = 100

        /** 0.2.0 스트리밍 모드 */
        const val STREAM_AUTO = "auto"     // 자동: H.264 먼저, 실패하면 JPEG
        const val STREAM_H264 = "h264"     // H.264 전용 (실패 시에도 JPEG 로 폴백)
        const val STREAM_JPEG = "jpeg"     // 호환 JPEG (예전 방식)

        /** 0.2.0 H.264 기본값 — 미니창(150~320dp)에서 60fps 를 내기 좋은 조합 */
        const val DEFAULT_STREAM_FPS = 60
        const val DEFAULT_STREAM_MAX_WIDTH = 720
        const val DEFAULT_STREAM_BITRATE_KBPS = 6000

        /** 0.1.4 기본값 — 미니창(150~300dp)에 충분하고 디코딩·전송이 가볍다 */
        const val DEFAULT_MAX_WIDTH = 480
        const val DEFAULT_QUALITY = 50
        const val DEFAULT_FPS = 12

        /** 0.1.3 까지의 기본값 (마이그레이션 판단용) */
        private const val OLD_MAX_WIDTH = 720
        private const val OLD_QUALITY = 60
        private const val OLD_FPS = 8
    }

    init {
        // 예전 버전의 단일 주소(ws_address)를 '집' 주소로 옮겨 둔다.
        if (!sp.contains("ws_home")) {
            val legacy = sp.getString("ws_address", "") ?: ""
            if (legacy.isNotBlank()) {
                sp.edit().putString("ws_home", legacy).apply()
            }
        }
        migratePerfDefaults()
    }

    /**
     * 0.1.4 속도 기본값으로 한 번만 올린다.
     *
     * 설정 화면에서 값을 저장하면 예전 기본값(720/60/8)도 그대로 기록되기 때문에,
     * '예전 기본값 그대로'인 항목만 새 기본값(480/50/12)으로 바꾼다.
     * 사용자가 직접 고른 값(예: 화질 85, 20fps)은 건드리지 않는다.
     */
    private fun migratePerfDefaults() {
        if (sp.getBoolean("perf_defaults_v2", false)) return
        val edit = sp.edit()
        if (sp.getInt("max_width", OLD_MAX_WIDTH) == OLD_MAX_WIDTH) edit.putInt("max_width", DEFAULT_MAX_WIDTH)
        if (sp.getInt("quality", OLD_QUALITY) == OLD_QUALITY) edit.putInt("quality", DEFAULT_QUALITY)
        if (sp.getInt("fps", OLD_FPS) == OLD_FPS) edit.putInt("fps", DEFAULT_FPS)
        edit.putBoolean("perf_defaults_v2", true)
        edit.apply()
    }

    var viewerName: String
        get() = sp.getString("viewer_name", "서브폰") ?: "서브폰"
        set(v) = sp.edit().putString("viewer_name", v.ifBlank { "서브폰" }).apply()

    var viewerMode: String
        get() = sp.getString("viewer_mode", MODE_WS) ?: MODE_WS
        set(v) = sp.edit().putString("viewer_mode", v).apply()

    /** 🏠 집 (WiFi) 주소 */
    var wsHome: String
        get() = sp.getString("ws_home", "") ?: ""
        set(v) = sp.edit().putString("ws_home", v.trim()).apply()

    /** 🌍 외부 (Tailscale) 주소 */
    var wsExt: String
        get() = sp.getString("ws_ext", "") ?: ""
        set(v) = sp.edit().putString("ws_ext", v.trim()).apply()

    /** 현재 선택된 연결 프로필 (home / ext / auto) */
    var wsProfile: String
        get() = sp.getString("ws_profile", PROFILE_HOME) ?: PROFILE_HOME
        set(v) = sp.edit().putString("ws_profile", v).apply()

    /** 예전 단일 주소 (마이그레이션용으로만 남겨 둔다) */
    var wsAddress: String
        get() = sp.getString("ws_address", "") ?: ""
        set(v) = sp.edit().putString("ws_address", v.trim()).apply()

    var mcpUrl: String
        get() = sp.getString("mcp_url", "") ?: ""
        set(v) = sp.edit().putString("mcp_url", v.trim()).apply()

    var mcpToken: String
        get() = sp.getString("mcp_token", "") ?: ""
        set(v) = sp.edit().putString("mcp_token", v.trim()).apply()

    var fps: Int
        get() = sp.getInt("fps", DEFAULT_FPS)
        set(v) = sp.edit().putInt("fps", v.coerceIn(1, 30)).apply()

    var quality: Int
        get() = sp.getInt("quality", DEFAULT_QUALITY)
        set(v) = sp.edit().putInt("quality", v.coerceIn(20, 95)).apply()

    var maxWidth: Int
        get() = sp.getInt("max_width", DEFAULT_MAX_WIDTH)
        set(v) = sp.edit().putInt("max_width", v.coerceIn(360, 1440)).apply()

    var big: Boolean
        get() = sp.getBoolean("viewer_big", false)
        set(v) = sp.edit().putBoolean("viewer_big", v).apply()

    /**
     * 미니창 투명도(%). 30 ~ 100, 기본 100(불투명).
     * 설정 화면 슬라이더와 미니창의 ◐ 버튼이 같은 값을 공유한다.
     */
    var overlayAlpha: Int
        get() = sp.getInt("overlay_alpha", 100).coerceIn(MIN_ALPHA, MAX_ALPHA)
        set(v) = sp.edit().putInt("overlay_alpha", v.coerceIn(MIN_ALPHA, MAX_ALPHA)).apply()

    var port: Int
        get() = sp.getInt("port", 8765)
        set(v) = sp.edit().putInt("port", v.coerceIn(1024, 65535)).apply()

    // ------------------------------------------------------------ 0.2.0 스트리밍

    /** 스트리밍 모드: [STREAM_AUTO] / [STREAM_H264] / [STREAM_JPEG] */
    var streamMode: String
        get() = sp.getString("stream_mode", STREAM_AUTO) ?: STREAM_AUTO
        set(v) = sp.edit().putString(
            "stream_mode",
            if (v == STREAM_JPEG || v == STREAM_H264) v else STREAM_AUTO
        ).apply()

    /** H.264 로 보낼 의향이 있는지 (호환 JPEG 모드가 아니면 시도한다). */
    val wantsH264: Boolean
        get() = streamMode != STREAM_JPEG

    /** H.264 목표 FPS (15~60, 기본 60) */
    var streamFps: Int
        get() = sp.getInt("stream_fps", DEFAULT_STREAM_FPS).coerceIn(15, 60)
        set(v) = sp.edit().putInt("stream_fps", v.coerceIn(15, 60)).apply()

    /** H.264 스트리밍 해상도(가로 px). 세로는 화면 비율대로. */
    var streamMaxWidth: Int
        get() = sp.getInt("stream_max_width", DEFAULT_STREAM_MAX_WIDTH).coerceIn(360, 1440)
        set(v) = sp.edit().putInt("stream_max_width", v.coerceIn(360, 1440)).apply()

    /** H.264 비트레이트(kbps) */
    var streamBitrateKbps: Int
        get() = sp.getInt("stream_bitrate_kbps", DEFAULT_STREAM_BITRATE_KBPS)
            .coerceIn(500, 20_000)
        set(v) = sp.edit().putInt("stream_bitrate_kbps", v.coerceIn(500, 20_000)).apply()
}
