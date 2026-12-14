package com.naeun.picklemirror.viewer

import android.graphics.Bitmap
import android.os.Handler
import android.os.Looper
import android.util.Log
import com.naeun.picklemirror.Images
import com.naeun.picklemirror.Prefs
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import okio.ByteString
import org.json.JSONObject
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean

/**
 * 모드 A: 공기계(또는 미니PC 브리지)의 WebSocket 으로 JPEG 프레임을 받고,
 * tap / swipe / key / text JSON 을 즉시 보낸다.
 *
 * 주소는 두 개(🏠 집 / 🌍 외부)를 저장해 두고 프로필에 따라 고른다.
 * - home: 집 주소만
 * - ext : 외부 주소만
 * - auto: 집 주소로 먼저 시도하고, 2.5초 안에 붙지 않으면 외부 주소로 자동 전환
 */
class WsLink(private val prefs: Prefs) : Link {

    companion object {
        private const val TAG = "PickleMirrorWsLink"
        private const val DEFAULT_PORT = 8765
        private const val ATTEMPT_TIMEOUT_MS = 2500L
        private const val RETRY_DELAY_MS = 3000L
    }

    private val client: OkHttpClient = OkHttpClient.Builder()
        .connectTimeout(6, TimeUnit.SECONDS)
        .readTimeout(0, TimeUnit.MILLISECONDS)
        .pingInterval(20, TimeUnit.SECONDS)
        .build()

    private val handler = Handler(Looper.getMainLooper())
    private val decoding = AtomicBoolean(false)

    private var socket: WebSocket? = null
    private var onFrameCb: ((Bitmap, Int, Int) -> Unit)? = null
    private var onStatusCb: ((String) -> Unit)? = null

    @Volatile
    private var targetWidth = 540

    @Volatile
    private var stopped = false

    private var candidates: List<String> = emptyList()
    private var cursor = 0
    private var generation = 0
    private var attemptTimer: Runnable? = null

    override fun setTargetWidth(px: Int) {
        if (px > 0) targetWidth = px
    }

    override fun connect(onFrame: (Bitmap, Int, Int) -> Unit, onStatus: (String) -> Unit) {
        onFrameCb = onFrame
        onStatusCb = onStatus
        stopped = false

        candidates = buildCandidates()
        if (candidates.isEmpty()) {
            onStatus("WebSocket 주소를 입력하세요 (🏠 집 또는 🌍 외부)")
            return
        }
        cursor = 0
        openNext()
    }

    // ------------------------------------------------------------ 연결 (자동 전환)

    private fun buildCandidates(): List<String> {
        val home = normalize(prefs.wsHome)
        val ext = normalize(prefs.wsExt)
        val list = when (prefs.wsProfile) {
            Prefs.PROFILE_EXT -> listOf(ext)
            Prefs.PROFILE_AUTO -> listOf(home, ext)
            else -> listOf(home)
        }
        return list.filter { it.isNotEmpty() }
    }

    private fun openNext() {
        if (stopped) return
        val status = onStatusCb ?: return

        if (cursor >= candidates.size) {
            status("연결 실패 · ${(RETRY_DELAY_MS / 1000)}초 후 재시도")
            handler.postDelayed({
                if (!stopped) {
                    cursor = 0
                    openNext()
                }
            }, RETRY_DELAY_MS)
            return
        }

        val url = candidates[cursor]
        generation += 1
        val gen = generation
        val label = if (candidates.size > 1) "연결 중 (${cursor + 1}/${candidates.size}) · $url" else "연결 중 · $url"
        status(label)

        val request = Request.Builder().url(url).build()
        socket = client.newWebSocket(request, object : WebSocketListener() {
            override fun onOpen(webSocket: WebSocket, response: Response) {
                if (gen != generation || stopped) {
                    webSocket.close(1000, "stale")
                    return
                }
                cancelAttemptTimer()
                cursor = 0
                status("연결됨 · $url")
                webSocket.send(queryJson("hello"))
                // 연결되면 공기계 화면을 자동으로 깨운다.
                webSocket.send(queryJson("wake"))
            }

            override fun onMessage(webSocket: WebSocket, bytes: ByteString) {
                if (gen != generation) return
                if (decoding.get()) return
                decoding.set(true)
                try {
                    val bitmap = Images.decodeJpeg(bytes.toByteArray(), targetWidth)
                    if (bitmap != null) {
                        val cb = onFrameCb
                        handler.post { cb?.invoke(bitmap, bitmap.width, bitmap.height) }
                    }
                } catch (e: Exception) {
                    Log.w(TAG, "frame decode failed", e)
                } finally {
                    decoding.set(false)
                }
            }

            override fun onMessage(webSocket: WebSocket, text: String) {
                if (gen != generation) return
                handleText(text)
            }

            override fun onFailure(webSocket: WebSocket, t: Throwable, response: Response?) {
                if (gen != generation || stopped) return
                cancelAttemptTimer()
                cursor += 1
                if (cursor < candidates.size) {
                    status("${t.message ?: "연결 실패"} · 다음 주소로 전환")
                }
                openNext()
            }

            override fun onClosed(webSocket: WebSocket, code: Int, reason: String) {
                if (gen != generation || stopped) return
                cancelAttemptTimer()
                cursor += 1
                openNext()
            }
        })

        cancelAttemptTimer()
        val timer = Runnable {
            if (!stopped && gen == generation) {
                // 2.5초 안에 붙지 않으면 이 주소는 포기하고 다음 주소로
                cursor += 1
                generation += 1
                try {
                    socket?.cancel()
                } catch (e: Exception) {
                    // 무시
                }
                openNext()
            }
        }
        attemptTimer = timer
        handler.postDelayed(timer, ATTEMPT_TIMEOUT_MS)
    }

    private fun cancelAttemptTimer() {
        attemptTimer?.let { handler.removeCallbacks(it) }
        attemptTimer = null
    }

    private fun handleText(text: String) {
        val obj = try {
            JSONObject(text)
        } catch (e: Exception) {
            return
        }
        when (obj.optString("type")) {
            "hello" -> {
                val name = obj.optString("name")
                val w = obj.optInt("w")
                val h = obj.optInt("h")
                onStatusCb?.invoke("연결됨 · $name ${w}x$h")
            }
            "status" -> onStatusCb?.invoke(obj.optString("message"))
            "error" -> onStatusCb?.invoke("오류 · ${obj.optString("message")}")
            "pong" -> Unit
        }
    }

    // ------------------------------------------------------------ 명령

    override fun tap(nx: Float, ny: Float) {
        send("""{"type":"tap","x":${fmt(nx)},"y":${fmt(ny)}}""")
    }

    override fun swipe(x1: Float, y1: Float, x2: Float, y2: Float, durationMs: Int) {
        send(
            """{"type":"swipe","x1":${fmt(x1)},"y1":${fmt(y1)},"x2":${fmt(x2)},"y2":${fmt(y2)},"duration":$durationMs}"""
        )
    }

    override fun key(name: String) {
        send("""{"type":"key","key":"${name.replace("\"", "")}"}""")
    }

    override fun text(value: String) {
        val obj = JSONObject()
        obj.put("type", "text")
        obj.put("text", value)
        send(obj.toString())
    }

    override fun wake() {
        send(queryJson("wake"))
    }

    override fun close() {
        stopped = true
        generation += 1
        cancelAttemptTimer()
        try {
            socket?.close(1000, "bye")
        } catch (e: Exception) {
            // 무시
        }
        socket = null
        client.dispatcher.executorService.shutdown()
    }

    private fun send(json: String) {
        val ws = socket
        if (ws == null) {
            onStatusCb?.invoke("연결이 없어요")
            return
        }
        ws.send(json)
    }

    private fun queryJson(type: String): String {
        val obj = JSONObject()
        obj.put("type", type)
        return obj.toString()
    }

    private fun fmt(v: Float): String = String.format(java.util.Locale.US, "%.4f", v)

    /**
     * 사용자가 넣은 주소를 ws URL 로 정리한다.
     * "100.64.0.5" / "100.64.0.5:8765" / "http://100.64.0.5:8765/" 모두 허용.
     */
    private fun normalize(raw: String): String {
        var s = raw.trim()
        if (s.isEmpty()) return ""
        s = when {
            s.startsWith("ws://") || s.startsWith("wss://") -> s
            s.startsWith("http://") -> "ws://" + s.removePrefix("http://")
            s.startsWith("https://") -> "wss://" + s.removePrefix("https://")
            else -> "ws://$s"
        }
        val scheme = if (s.startsWith("wss://")) "wss://" else "ws://"
        val rest = s.removePrefix(scheme)
        val slash = rest.indexOf('/')
        val hostPort = if (slash >= 0) rest.substring(0, slash) else rest
        val path = if (slash >= 0) rest.substring(slash) else "/"
        if (hostPort.isEmpty()) return ""
        val withPort = if (hostPort.contains(":")) hostPort else "$hostPort:$DEFAULT_PORT"
        return scheme + withPort + path
    }
}
