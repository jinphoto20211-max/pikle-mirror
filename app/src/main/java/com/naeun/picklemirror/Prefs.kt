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
    }

    init {
        // 예전 버전의 단일 주소(ws_address)를 '집' 주소로 옮겨 둔다.
        if (!sp.contains("ws_home")) {
            val legacy = sp.getString("ws_address", "") ?: ""
            if (legacy.isNotBlank()) {
                sp.edit().putString("ws_home", legacy).apply()
            }
        }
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
        get() = sp.getInt("fps", 8)
        set(v) = sp.edit().putInt("fps", v.coerceIn(1, 30)).apply()

    var quality: Int
        get() = sp.getInt("quality", 60)
        set(v) = sp.edit().putInt("quality", v.coerceIn(20, 95)).apply()

    var maxWidth: Int
        get() = sp.getInt("max_width", 720)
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
}
