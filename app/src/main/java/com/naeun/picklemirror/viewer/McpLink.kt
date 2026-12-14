package com.naeun.picklemirror.viewer

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.util.Base64
import android.util.Log
import com.naeun.picklemirror.Prefs
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONArray
import org.json.JSONObject
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger

/**
 * 모드 B: HTTP MCP(JSON-RPC) 폴링.
 *
 * `android-remote-control-mcp`(ARC MCP) 의 Streamable HTTP 엔드포인트 `<url>/mcp` 와 호환:
 *  - tools/call `android_get_screen_state` (include_screenshot=true) → image/jpeg + `screen:WxH`
 *  - tools/call `android_tap` {x, y} / `android_swipe` {x1, y1, x2, y2, duration}
 *  - tools/call `android_type_append_text` {text} / `android_press_back|home|recents`
 */
class McpLink(private val prefs: Prefs) : Link {

    companion object {
        private const val TAG = "PickleMirrorMcp"
        private val JSON = "application/json; charset=utf-8".toMediaType()
        private val SCREEN_RE = Regex("screen:\\s*(\\d+)\\s*x\\s*(\\d+)")
    }

    private val client: OkHttpClient = OkHttpClient.Builder()
        .connectTimeout(8, TimeUnit.SECONDS)
        .readTimeout(30, TimeUnit.SECONDS)
        .writeTimeout(20, TimeUnit.SECONDS)
        .build()

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val ids = AtomicInteger(1)

    @Volatile
    private var sessionId: String? = null

    @Volatile
    private var screenW: Int = 1080

    @Volatile
    private var screenH: Int = 2400

    @Volatile
    private var stopped = false

    private var onStatusSink: ((String) -> Unit)? = null

    @Volatile
    private var targetWidth = 540

    override fun setTargetWidth(px: Int) {
        if (px > 0) targetWidth = px
    }

    override fun connect(onFrame: (Bitmap, Int, Int) -> Unit, onStatus: (String) -> Unit) {
        val url = endpoint()
        if (url.isEmpty()) {
            onStatus("MCP 주소를 입력하세요")
            return
        }
        stopped = false
        onStatusSink = onStatus
        scope.launch {
            onStatus("MCP 준비 중 · $url")
            initialize(onStatus)
            var failures = 0
            while (!stopped && isActive) {
                val startedAt = System.currentTimeMillis()
                try {
                    val bitmap = fetchFrame()
                    if (bitmap != null) {
                        failures = 0
                        onFrame(bitmap, bitmap.width, bitmap.height)
                        onStatus("MCP 연결됨 · ${screenW}x$screenH")
                    } else {
                        failures++
                        if (failures == 3) onStatus("스크린샷이 오지 않아요 · MCP 설정에서 include_screenshot 확인")
                    }
                } catch (e: Exception) {
                    failures++
                    Log.w(TAG, "poll failed", e)
                    if (failures == 1 || failures % 5 == 0) {
                        onStatus("MCP 오류 · ${e.message ?: "연결 실패"} (재시도 $failures)")
                    }
                }
                val interval = (1000L / prefs.fps.coerceIn(1, 20)).coerceAtLeast(250L)
                val spent = System.currentTimeMillis() - startedAt
                delay(if (spent >= interval) 50L else interval - spent)
            }
        }
    }

    // ------------------------------------------------------------ 프레임

    private fun initialize(onStatus: (String) -> Unit) {
        val params = JSONObject().apply {
            put("protocolVersion", "2025-06-18")
            put("capabilities", JSONObject())
            put("clientInfo", JSONObject().apply {
                put("name", "pickle-mirror")
                put("version", "0.1.0")
            })
        }
        val res = rpc("initialize", params, ids.getAndIncrement())
        res?.second?.let { sessionId = it }
        if (res?.first == null) {
            onStatus("initialize 응답 없음 · 그래도 도구 호출을 시도합니다")
        }
        // 알림(응답 없음)
        val note = JSONObject().apply {
            put("jsonrpc", "2.0")
            put("method", "notifications/initialized")
        }
        runCatching { post(note) }
    }

    private fun fetchFrame(): Bitmap? {
        val args = JSONObject().apply {
            put("include_screenshot", true)
            put("annotate", false)
            put("include_offscreen", false)
            put("include_hierarchy", false)
        }
        val pair = rpc("tools/call", toolParams("android_get_screen_state", args), ids.getAndIncrement())
            ?: return null
        val result = pair.first ?: return null

        val content = result.optJSONArray("content") ?: return null
        var bitmap: Bitmap? = null
        for (i in 0 until content.length()) {
            val item = content.optJSONObject(i) ?: continue
            when (item.optString("type")) {
                "image" -> {
                    val data = item.optString("data")
                    if (data.isNotEmpty()) {
                        try {
                            val bytes = Base64.decode(data, Base64.DEFAULT)
                            bitmap = com.naeun.picklemirror.Images.decodeJpeg(bytes, targetWidth)
                        } catch (e: Exception) {
                            Log.w(TAG, "image decode failed", e)
                        }
                    }
                }
                "text" -> {
                    val text = item.optString("text")
                    val match = SCREEN_RE.find(text)
                    if (match != null) {
                        val w = match.groupValues[1].toIntOrNull()
                        val h = match.groupValues[2].toIntOrNull()
                        if (w != null && h != null) {
                            screenW = w
                            screenH = h
                        }
                    }
                }
            }
        }
        return bitmap
    }

    // ------------------------------------------------------------ 명령

    override fun tap(nx: Float, ny: Float) {
        val x = (nx * screenW).toInt().coerceIn(0, screenW - 1)
        val y = (ny * screenH).toInt().coerceIn(0, screenH - 1)
        sendTool("android_tap", JSONObject().apply {
            put("x", x)
            put("y", y)
        })
    }

    override fun swipe(x1: Float, y1: Float, x2: Float, y2: Float, durationMs: Int) {
        sendTool("android_swipe", JSONObject().apply {
            put("x1", (x1 * screenW).toInt().coerceIn(0, screenW - 1))
            put("y1", (y1 * screenH).toInt().coerceIn(0, screenH - 1))
            put("x2", (x2 * screenW).toInt().coerceIn(0, screenW - 1))
            put("y2", (y2 * screenH).toInt().coerceIn(0, screenH - 1))
            put("duration", durationMs.coerceIn(60, 5000))
        })
    }

    override fun key(name: String) {
        val tool = when (name) {
            "back" -> "android_press_back"
            "home" -> "android_press_home"
            "recents" -> "android_press_recents"
            "notifications" -> "android_open_notifications"
            else -> return
        }
        sendTool(tool, JSONObject())
    }

    override fun text(value: String) {
        if (value.isEmpty()) return
        sendTool("android_type_append_text", JSONObject().apply {
            put("text", value.take(2000))
        })
    }

    override fun wake() {
        // MCP 서버에는 화면 깨우기 도구가 없다. 홈을 누르면 잠금 화면을 지나 앱으로 돌아간다.
        onStatusSink?.invoke("MCP 모드에서는 공기계 깨우기를 지원하지 않아요 (WebSocket 모드 권장)")
    }

    override fun close() {
        stopped = true
        scope.cancel()
        client.dispatcher.executorService.shutdown()
    }

    private fun sendTool(name: String, args: JSONObject) {
        val id = ids.getAndIncrement()
        scope.launch {
            try {
                rpc("tools/call", toolParams(name, args), id)
            } catch (e: Exception) {
                Log.w(TAG, "tool $name failed", e)
            }
        }
    }

    private fun toolParams(name: String, args: JSONObject): JSONObject = JSONObject().apply {
        put("name", name)
        put("arguments", args)
    }

    // ------------------------------------------------------------ JSON-RPC

    private fun rpc(method: String, params: JSONObject?, id: Int): Pair<JSONObject?, String?>? {
        val body = JSONObject().apply {
            put("jsonrpc", "2.0")
            put("id", id)
            put("method", method)
            if (params != null) put("params", params)
        }
        val (json, newSession) = post(body)
        val error = json?.optJSONObject("error")
        if (error != null) {
            Log.w(TAG, "rpc $method error: ${error.optString("message")}")
        }
        val result = json?.optJSONObject("result")
        return result to newSession
    }

    private fun post(body: JSONObject): Pair<JSONObject?, String?> {
        val url = endpoint()
        val builder = Request.Builder()
            .url(url)
            .header("Content-Type", "application/json")
            .header("Accept", "application/json, text/event-stream")
        if (prefs.mcpToken.isNotBlank()) {
            builder.header("Authorization", "Bearer ${prefs.mcpToken}")
        }
        sessionId?.let { builder.header("Mcp-Session-Id", it) }
        builder.post(body.toString().toRequestBody(JSON))

        client.newCall(builder.build()).execute().use { response ->
            val newSession = response.header("Mcp-Session-Id")
            val text = response.body?.string().orEmpty()
            if (!response.isSuccessful) {
                throw IllegalStateException("HTTP ${response.code} ${text.take(120)}")
            }
            return parseBody(text) to newSession
        }
    }

    private fun parseBody(text: String): JSONObject? {
        val trimmed = text.trim()
        if (trimmed.isEmpty()) return null
        if (trimmed.startsWith("{")) {
            return runCatching { JSONObject(trimmed) }.getOrNull()
        }
        // SSE 형태로 올 때: data: 줄들 중 JSON 을 고른다
        for (line in trimmed.lineSequence()) {
            val payload = line.trim().removePrefix("data:").trim()
            if (!payload.startsWith("{")) continue
            val obj = runCatching { JSONObject(payload) }.getOrNull() ?: continue
            if (obj.has("result") || obj.has("error")) return obj
        }
        return null
    }

    private fun endpoint(): String {
        var s = prefs.mcpUrl.trim()
        if (s.isEmpty()) return ""
        if (!s.startsWith("http://") && !s.startsWith("https://")) {
            s = "http://$s"
        }
        if (!s.trimEnd('/').endsWith("/mcp")) {
            s = s.trimEnd('/') + "/mcp"
        }
        return s
    }

    @Suppress("unused")
    private fun contentText(result: JSONObject?): String {
        val content: JSONArray = result?.optJSONArray("content") ?: return ""
        val sb = StringBuilder()
        for (i in 0 until content.length()) {
            val item = content.optJSONObject(i) ?: continue
            if (item.optString("type") == "text") sb.append(item.optString("text")).append('\n')
        }
        return sb.toString()
    }
}
