package com.naeun.picklemirror.viewer

import android.graphics.Bitmap
import android.graphics.SurfaceTexture
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.util.Log
import android.view.Surface
import com.naeun.picklemirror.Images
import com.naeun.picklemirror.Prefs
import com.naeun.picklemirror.proto.Avc
import com.naeun.picklemirror.proto.WireProtocol
import com.naeun.picklemirror.shizuku.ChannelEndpoint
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
 * 모드 A: 공기계(또는 미니PC 브리지)의 WebSocket 으로 화면을 받고,
 * tap / swipe / key / text JSON 을 즉시 보낸다.
 *
 * 0.2.0: 바이노리 프레임은 [WireProtocol] 로 구분한다.
 *  - `0x01`/raw JPEG  → [Images.decodeJpeg] 로 Bitmap (ImageView)
 *  - `0x02` SPS/PPS    → [H264Decoder] 를 TextureView Surface 에 연결
 *  - `0x03` H.264 AU   → 디코더에 바로 투입
 *
 * 주소는 두 개(🏠 집 / 🌍 외부)를 저장해 두고 프로필에 따라 고른다.
 * - home: 집 주소만
 * - ext : 외부 주소만
 * - auto: 집 주소로 먼저 시도하고, 2.5초 안에 붙지 않으면 외부 주소로 자동 전환
 *
 * 0.2.2: 자동 재연결을 강화 — 연속 실패 시 지수 백오프([Backoff], 0.8초 → 1.6 → 3.2 … 최대 15초,
 * 무작위 지터 포함)로 재시도하고, 오래 오소편 연결이 유지되다가 끊어진 경우는
 * 백오프를 초기화한다.
 */
class WsLink(private val prefs: Prefs) : Link {

    companion object {
        private const val TAG = "PickleMirrorWsLink"
        private const val DEFAULT_PORT = 8765
        private const val ATTEMPT_TIMEOUT_MS = 2500L

        /** 이 시간 이상 연결이 유지된 뒤 끊어진 경우는 안정적이었던 것으로 보고 백오프를 초기화 */
        private const val STABLE_CONNECTION_MS = 3000L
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

    // ---- 0.2.0 H.264 수신 상태 ---------------------------------------------

    private var sink: VideoSink? = null
    private var surfaceTexture: SurfaceTexture? = null
    private var surface: Surface? = null
    private var decoder: H264Decoder? = null

    /** 마지막으로 받은 SPS/PPS (Annex-B) */
    @Volatile
    private var videoConfig: ByteArray? = null

    @Volatile
    private var videoWidth = 0

    @Volatile
    private var videoHeight = 0

    @Volatile
    private var targetWidth = 540

    @Volatile
    private var stopped = false

    private var candidates: List<String> = emptyList()
    private var cursor = 0
    private var generation = 0
    private var attemptTimer: Runnable? = null

    /** 연속으로 실패한 재연결 라운드 수 (백오프 지수) */
    private var failStreak = 0

    /** 현재 열린 소켓이 열린 시각 (안정적 유지 판정용, 0 = 열린 적 없음) */
    private var openedAt = 0L

    override fun setTargetWidth(px: Int) {
        if (px > 0) targetWidth = px
    }

    override fun setVideoSink(sink: VideoSink?) {
        this.sink = sink
    }

    override fun setVideoSurface(texture: SurfaceTexture?) {
        surfaceTexture = texture
        releaseDecoder()
        releaseSurface()
        if (texture != null && videoConfig != null) ensureDecoder()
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
        failStreak = 0
        openedAt = 0L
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
        val filtered = list.filter { it.isNotEmpty() }
        // v0.3.0-poc: 뷰어 화면 채널이 가상화면이면 같은 호스트의 가상화면 스트림 포트(vdPort·vdPort+1)로 연결한다.
        val channel = ChannelEndpoint.normalizeChannel(prefs.viewerChannel)
        if (!ChannelEndpoint.isVirtual(channel)) return filtered
        val port = ChannelEndpoint.portForChannel(channel, prefs.port, prefs.vdPort)
        return filtered.map { ChannelEndpoint.withPort(it, port) }
    }

    private fun openNext() {
        if (stopped) return
        val status = onStatusCb ?: return

        if (cursor >= candidates.size) {
            val delay = Backoff.delayMs(failStreak)
            failStreak += 1
            status("연결 실패 · ${Backoff.label(delay)} 후 재연결 (${failStreak}회째)")
            handler.postDelayed({
                if (!stopped) {
                    cursor = 0
                    openNext()
                }
            }, delay)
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
                openedAt = SystemClock.elapsedRealtime()
                status("연결됨 · $url")
                webSocket.send(queryJson("hello"))
                // 연결되면 공기계 화면을 자동으로 깨운다.
                webSocket.send(queryJson("wake"))
            }

            override fun onMessage(webSocket: WebSocket, bytes: ByteString) {
                if (gen != generation) return
                handleBinary(bytes.toByteArray())
            }

            override fun onMessage(webSocket: WebSocket, text: String) {
                if (gen != generation) return
                handleText(text)
            }

            override fun onFailure(webSocket: WebSocket, t: Throwable, response: Response?) {
                if (gen != generation || stopped) return
                cancelAttemptTimer()
                markDisconnected()
                cursor += 1
                if (cursor < candidates.size) {
                    status("${t.message ?: "연결 실패"} · 다음 주소로 전환")
                }
                openNext()
            }

            override fun onClosed(webSocket: WebSocket, code: Int, reason: String) {
                if (gen != generation || stopped) return
                cancelAttemptTimer()
                markDisconnected()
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

    /**
     * 열린 소켓이 끊어졌을 때 — 3초 이상 정상적으로 초를 받았다면
     * 백오프를 초기화해 다음부터 빠르게 다시 연결하게 한다.
     */
    private fun markDisconnected() {
        val since = openedAt
        if (since > 0L && SystemClock.elapsedRealtime() - since >= STABLE_CONNECTION_MS) {
            failStreak = 0
        }
        openedAt = 0L
    }

    // ------------------------------------------------------------ 바이너리 프레임

    private fun handleBinary(raw: ByteArray) {
        when (val parsed = WireProtocol.parse(raw)) {
            is WireProtocol.Parsed.Jpeg -> handleJpeg(parsed.data)
            is WireProtocol.Parsed.Config -> handleVideoConfig(parsed.data)
            is WireProtocol.Parsed.AccessUnit ->
                decoder?.feed(parsed.data, parsed.keyFrame, parsed.ptsUs)
            null -> Unit
        }
    }

    private fun handleJpeg(data: ByteArray) {
        if (decoding.get()) return
        decoding.set(true)
        try {
            val bitmap = Images.decodeJpeg(data, targetWidth) ?: return
            // H.264 로 가다가 다시 JPEG 로 돌아온 경우(송신 폴백) → 디코더를 닫는다.
            if (decoder != null) {
                releaseDecoder()
            }
            sink?.onJpegMode()
            val cb = onFrameCb
            handler.post { cb?.invoke(bitmap, bitmap.width, bitmap.height) }
        } catch (e: Exception) {
            Log.w(TAG, "frame decode failed", e)
        } finally {
            decoding.set(false)
        }
    }

    private fun handleVideoConfig(config: ByteArray) {
        val changed = videoConfig?.let { !it.contentEquals(config) } ?: true
        videoConfig = config
        val size = Avc.sizeFromConfig(config)
        if (size != null) {
            videoWidth = size.first
            videoHeight = size.second
        }
        sink?.onVideoConfig(videoWidth, videoHeight)
        if (changed) releaseDecoder()
        ensureDecoder()
    }

    /** TextureView Surface 와 SPS/PPS 가 모두 준비되면 디코더를 연다. */
    private fun ensureDecoder() {
        if (decoder != null) return
        val texture = surfaceTexture ?: return
        val config = videoConfig ?: return
        val s = surface ?: Surface(texture).also { surface = it }
        val d = H264Decoder(
            surface = s,
            config = config,
            width = videoWidth,
            height = videoHeight,
            listener = object : H264Decoder.Listener {
                override fun onSizeChanged(width: Int, height: Int) {
                    videoWidth = width
                    videoHeight = height
                    sink?.onVideoSize(width, height)
                }

                override fun onFrame() {
                    sink?.onVideoFrame()
                }

                override fun onError(message: String) {
                    onStatusCb?.invoke(message)
                }
            }
        )
        if (d.start()) {
            decoder = d
            // 새 디코더는 키프레임부터 그린다 → 공기계에 IDR 을 바로 요청한다.
            // (최소화 복원·표면 재생성 시 첫 화면 지연을 줄인다)
            socket?.send(queryJson("keyframe"))
            onStatusCb?.invoke(
                if (videoWidth > 0) "H.264 화면 · ${videoWidth}x${videoHeight}" else "H.264 화면"
            )
        } else {
            d.release()
        }
    }

    private fun releaseDecoder() {
        val d = decoder
        decoder = null
        try {
            d?.release()
        } catch (e: Exception) {
            // 무시
        }
    }

    private fun releaseSurface() {
        val s = surface
        surface = null
        try {
            s?.release()
        } catch (e: Exception) {
            // 무시
        }
    }

    // ------------------------------------------------------------ 텍스트 메시지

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
                val stream = obj.optString("stream")
                val suffix = if (stream == "h264") " · H.264" else ""
                onStatusCb?.invoke("연결됨 · $name ${w}x$h$suffix")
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
        handler.removeCallbacksAndMessages(null)
        releaseDecoder()
        releaseSurface()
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
