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
    }

    var viewerName: String
        get() = sp.getString("viewer_name", "서브폰") ?: "서브폰"
        set(v) = sp.edit().putString("viewer_name", v.ifBlank { "서브폰" }).apply()

    var viewerMode: String
        get() = sp.getString("viewer_mode", MODE_WS) ?: MODE_WS
        set(v) = sp.edit().putString("viewer_mode", v).apply()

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

    var port: Int
        get() = sp.getInt("port", 8765)
        set(v) = sp.edit().putInt("port", v.coerceIn(1024, 65535)).apply()
}
