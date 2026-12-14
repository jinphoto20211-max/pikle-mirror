package com.naeun.picklemirror.viewer

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.os.Handler
import android.os.Looper
import android.util.Log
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
 */
class WsLink(private val prefs: Prefs) : Link {

    companion object {
        private const val TAG = "PickleMirrorWsLink"
        private const val DEFAULT_PORT = 8765
    }

    private val client: OkHttpClient = OkHttpClient.Builder()
        .connectTimeout(8, TimeUnit.SECONDS)
        .readTimeout(0, TimeUnit.MILLISECONDS)
        .pingInterval(20, TimeUnit.SECONDS)
        .build()

    private val handler = Handler(Looper.getMainLooper())
    private val decoding = AtomicBoolean(false)

    private var socket: WebSocket? = null
    private var onFrameCb: ((Bitmap, Int, Int) -> Unit)? = null
    private var onStatusCb: ((String) -> Unit)? = null
    private var closing = false

    @Volatile
    private var targetWidth = 540

    override fun setTargetWidth(px: Int) {
        if (px > 0) targetWidth = px
    }

    override fun connect(onFrame: (Bitmap, Int, Int) -> Unit, onStatus: (String) -> Unit) {
        onFrameCb = onFrame
        onStatusCb = onStatus
        closing = false

        val url = normalize(prefs.wsAddress)
        if (url.isEmpty()) {
            onStatus("WebSocket 주소를 입력하세요")
            return
        }
        onStatus("연결 중 · $url")

        val request = Request.Builder().url(url).build()
        socket = client.newWebSocket(request, object : WebSocketListener() {
            override fun onOpen(webSocket: WebSocket, response: Response) {
                onStatus("연결됨 · $url")
                webSocket.send(queryJson("hello"))
                // 연결되면 공기계 화면을 자동으로 깨운다.
                webSocket.send(queryJson("wake"))
            }

            override fun onMessage(webSocket: WebSocket, bytes: ByteString) {
                if (decoding.get()) return
                decoding.set(true)
                try {
                    val data = bytes.toByteArray()
                    val bitmap = com.naeun.picklemirror.Images.decodeJpeg(data, targetWidth)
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
                handleText(text)
            }

            override fun onFailure(webSocket: WebSocket, t: Throwable, response: Response?) {
                if (!closing) {
                    onStatus("연결 실패 · ${t.message ?: "알 수 없는 오류"}")
                }
            }

            override fun onClosed(webSocket: WebSocket, code: Int, reason: String) {
                if (!closing) onStatus("연결 종료 ($code)")
            }
        })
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
        closing = true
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
