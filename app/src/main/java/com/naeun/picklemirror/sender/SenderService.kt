package com.naeun.picklemirror.sender

import android.app.Notification
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.graphics.Bitmap
import android.os.Build
import android.os.IBinder
import android.os.SystemClock
import android.util.Log
import android.view.WindowManager
import com.naeun.picklemirror.Notifs
import com.naeun.picklemirror.Prefs
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import kotlin.coroutines.resume

/**
 * 공기계에서 도는 화면 송신 서비스.
 *
 * - 내장 WebSocket 서버(기본 8765)를 열고, 접속한 메인폰으로 JPEG 프레임을 보낸다.
 * - 메인폰이 보낸 tap / swipe / key / text JSON 을 접근성 서비스로 실행한다.
 */
class SenderService : Service() {

    companion object {
        private const val TAG = "PickleMirrorSender"

        const val ACTION_START = "com.naeun.picklemirror.START_SENDER"
        const val ACTION_STOP = "com.naeun.picklemirror.STOP_SENDER"
        const val ACTION_PROJECTION = "com.naeun.picklemirror.SET_PROJECTION"
        const val EXTRA_RESULT_CODE = "result_code"
        const val EXTRA_RESULT_DATA = "result_data"

        private const val NOTIF_ID = 21

        @Volatile
        var isRunning: Boolean = false
            private set

        @Volatile
        var clientCount: Int = 0
            private set

        @Volatile
        var lastStatus: String = "중지됨"
            private set

        @Volatile
        var captureSource: String = "-"
            private set

        /** 설정 화면이 상태를 읽어 가기 위한 최소한의 핸들. */
        @Volatile
        var instance: SenderService? = null
            private set
    }

    private lateinit var prefs: Prefs
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)

    private var server: MirrorWsServer? = null
    private var loopJob: Job? = null
    private var projection: ProjectionCapture? = null

    private var lastFrameWidth = 0
    private var lastFrameHeight = 0
    private var lastAccessibilityCaptureAt = 0L

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        prefs = Prefs(this)
        instance = this
        Notifs.ensureChannel(this, Notifs.CHANNEL_SENDER, "피클 미러 송신")
        startForegroundInternal(dataSync = true, withProjection = false)
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_STOP -> {
                shutdown()
                return START_NOT_STICKY
            }
            ACTION_PROJECTION -> {
                val code = intent.getIntExtra(EXTRA_RESULT_CODE, 0)
                val data = if (Build.VERSION.SDK_INT >= 33) {
                    intent.getParcelableExtra(EXTRA_RESULT_DATA, Intent::class.java)
                } else {
                    @Suppress("DEPRECATION")
                    intent.getParcelableExtra(EXTRA_RESULT_DATA)
                }
                if (data != null) startProjection(code, data)
                return START_STICKY
            }
            else -> {
                startServer()
                return START_STICKY
            }
        }
    }

    // ------------------------------------------------------------ 시작/중지

    private fun startForegroundInternal(dataSync: Boolean, withProjection: Boolean) {
        val notification = buildNotification()
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            var type = 0
            if (dataSync) type = type or ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC
            if (withProjection) type = type or ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROJECTION
            startForeground(NOTIF_ID, notification, type)
        } else {
            startForeground(NOTIF_ID, notification)
        }
    }

    private fun buildNotification(): Notification {
        val text = when {
            !isRunning -> "대기 중 · 아래에서 '송신 시작'을 누르세요"
            clientCount > 0 -> "송신 중 · 메인폰 $clientCount대 연결됨 · 포트 ${prefs.port}"
            else -> "송신 중 · 메인폰 연결 대기 · 포트 ${prefs.port}"
        }
        return Notifs.build(this, Notifs.CHANNEL_SENDER, "피클 미러 · 화면 송신", text, true)
    }

    private fun refreshNotification() {
        try {
            val nm = getSystemService(android.app.NotificationManager::class.java)
            nm?.notify(NOTIF_ID, buildNotification())
        } catch (e: Exception) {
            // 무시
        }
    }

    private fun startServer() {
        if (isRunning) {
            refreshNotification()
            return
        }
        val port = prefs.port
        server = MirrorWsServer(
            port = port,
            onCountChanged = { count ->
                clientCount = count
                lastStatus = if (count > 0) "연결됨 · 메인폰 $count대" else "대기 중 · 포트 $port"
                refreshNotification()
            },
            onConnected = { sendHello() },
            onText = { text -> handleCommand(text) }
        ).also { it.start() }

        isRunning = true
        lastStatus = "대기 중 · 포트 $port"
        refreshNotification()
        startLoop()
        Log.i(TAG, "sender started on $port")
    }

    private fun shutdown() {
        loopJob?.cancel()
        loopJob = null
        try {
            server?.stop()
        } catch (e: Exception) {
            // 무시
        }
        server = null
        projection?.release()
        projection = null
        isRunning = false
        clientCount = 0
        lastStatus = "중지됨"
        instance = null
        stopForeground(STOP_FOREGROUND_REMOVE)
        stopSelf()
    }

    override fun onDestroy() {
        loopJob?.cancel()
        scope.cancel()
        try {
            server?.stop()
        } catch (e: Exception) {
            // 무시
        }
        server = null
        projection?.release()
        projection = null
        isRunning = false
        instance = null
        super.onDestroy()
    }

    // ------------------------------------------------------------ 캡처 루프

    private fun startLoop() {
        loopJob?.cancel()
        loopJob = scope.launch {
            while (isActive) {
                val srv = server
                if (srv == null || srv.clientCount == 0) {
                    delay(400)
                    continue
                }
                val started = SystemClock.elapsedRealtime()
                val fps = prefs.fps.coerceIn(1, 20)
                val interval = (1000L / fps)
                try {
                    captureFrame()?.let { jpeg -> srv.broadcastJpeg(jpeg) }
                } catch (e: Exception) {
                    Log.w(TAG, "capture loop error", e)
                }
                val spent = SystemClock.elapsedRealtime() - started
                val wait = interval - spent
                delay(if (wait < 20L) 20L else wait)
            }
        }
    }

    private suspend fun captureFrame(): ByteArray? {
        val accUsed = tryAccessibilityCapture()
        if (accUsed != null) return accUsed
        return tryProjectionCapture()
    }

    private suspend fun tryAccessibilityCapture(): ByteArray? {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.R) return null
        val acc = MirrorAccessibilityService.instance ?: return null

        // 너무 잦은 요청은 시스템이 거절하므로 최소 간격을 둔다.
        val now = SystemClock.elapsedRealtime()
        val sinceLast = now - lastAccessibilityCaptureAt
        if (sinceLast in 0 until 90) delay(90 - sinceLast)
        lastAccessibilityCaptureAt = SystemClock.elapsedRealtime()

        val result = withContext(Dispatchers.Main) {
            suspendCancellableCoroutine<Pair<Bitmap?, Int>> { cont ->
                acc.screenshot { bitmap, code ->
                    if (cont.isActive) cont.resume(bitmap to code)
                }
            }
        }
        val bitmap = result.first ?: return null
        captureSource = "접근성"
        lastFrameWidth = bitmap.width
        lastFrameHeight = bitmap.height
        return encodeJpeg(bitmap)
    }

    private fun tryProjectionCapture(): ByteArray? {
        val proj = projection ?: return null
        val bitmap = proj.grab() ?: return null
        captureSource = "MediaProjection"
        lastFrameWidth = bitmap.width
        lastFrameHeight = bitmap.height
        return encodeJpeg(bitmap)
    }

    private fun encodeJpeg(bitmap: Bitmap): ByteArray {
        val maxWidth = prefs.maxWidth
        val quality = prefs.quality
        val scaled = if (bitmap.width > maxWidth) {
            val h = (bitmap.height.toFloat() * maxWidth / bitmap.width).toInt().coerceAtLeast(1)
            Bitmap.createScaledBitmap(bitmap, maxWidth, h, true)
        } else {
            bitmap
        }
        val out = ByteArrayOutputStream()
        scaled.compress(Bitmap.CompressFormat.JPEG, quality, out)
        if (scaled !== bitmap) scaled.recycle()
        bitmap.recycle()
        return out.toByteArray()
    }

    // ------------------------------------------------------------ 화면 크기

    private fun screenSize(): Pair<Int, Int> {
        if (lastFrameWidth > 0 && lastFrameHeight > 0) {
            return lastFrameWidth to lastFrameHeight
        }
        projection?.let { if (it.width > 0) return it.width to it.height }
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            val wm = getSystemService(WindowManager::class.java)
            val bounds = wm.currentWindowMetrics.bounds
            bounds.width() to bounds.height()
        } else {
            val dm = resources.displayMetrics
            dm.widthPixels to dm.heightPixels
        }
    }

    private fun sendHello() {
        val (w, h) = screenSize()
        val json = JSONObject()
        json.put("type", "hello")
        json.put("name", prefs.viewerName)
        json.put("w", w)
        json.put("h", h)
        json.put("fps", prefs.fps)
        json.put("source", captureSource)
        server?.sendTextToAll(json.toString())
    }

    // ------------------------------------------------------------ 명령 처리

    private fun handleCommand(text: String) {
        val obj = try {
            JSONObject(text)
        } catch (e: Exception) {
            return
        }
        val type = obj.optString("type").ifBlank { obj.optString("action") }
        val acc = MirrorAccessibilityService.instance
        val (sw, sh) = screenSize()

        when (type) {
            "tap" -> {
                val nx = obj.optDouble("x", 0.5).toFloat()
                val ny = obj.optDouble("y", 0.5).toFloat()
                val px = (nx * sw).toInt().coerceIn(0, sw - 1)
                val py = (ny * sh).toInt().coerceIn(0, sh - 1)
                val ok = acc?.tap(px, py) ?: false
                replyGesture("tap", px, py, ok, acc == null)
            }
            "swipe", "scroll" -> {
                val x1 = (obj.optDouble("x1", 0.5).toFloat() * sw).toInt().coerceIn(0, sw - 1)
                val y1 = (obj.optDouble("y1", 0.5).toFloat() * sh).toInt().coerceIn(0, sh - 1)
                val x2 = (obj.optDouble("x2", 0.5).toFloat() * sw).toInt().coerceIn(0, sw - 1)
                val y2 = (obj.optDouble("y2", 0.5).toFloat() * sh).toInt().coerceIn(0, sh - 1)
                val duration = obj.optInt("duration", 240)
                val ok = acc?.swipe(x1, y1, x2, y2, duration) ?: false
                replyGesture("swipe", x1, y1, ok, acc == null)
            }
            "key" -> {
                val key = obj.optString("key").ifBlank { obj.optString("name") }
                val ok = acc?.key(key) ?: false
                sendStatus(if (ok) "key $key" else "key 실패(접근성 필요)")
            }
            "text" -> {
                val value = obj.optString("text")
                val ok = acc?.typeText(value) ?: false
                sendStatus(if (ok) "텍스트 전송" else "텍스트 전송 실패(입력창 포커스/접근성 확인)")
            }
            "hello" -> sendHello()
            "ping" -> {
                val pong = JSONObject()
                pong.put("type", "pong")
                server?.sendTextToAll(pong.toString())
            }
            "config" -> {
                if (obj.has("fps")) prefs.fps = obj.optInt("fps", prefs.fps)
                if (obj.has("quality")) prefs.quality = obj.optInt("quality", prefs.quality)
                if (obj.has("maxWidth")) prefs.maxWidth = obj.optInt("maxWidth", prefs.maxWidth)
            }
        }
    }

    private fun replyGesture(kind: String, x: Int, y: Int, ok: Boolean, needsAccessibility: Boolean) {
        if (ok) return
        sendStatus(
            if (needsAccessibility) "$kind 무시됨 · 공기계 접근성 서비스를 켜세요"
            else "$kind 실패 ($x,$y)"
        )
    }

    private fun sendStatus(message: String) {
        val json = JSONObject()
        json.put("type", "status")
        json.put("message", message)
        server?.sendTextToAll(json.toString())
    }

    // ------------------------------------------------------------ 예비 캡처

    private fun startProjection(resultCode: Int, data: Intent) {
        projection?.release()
        // Android 14 부터는 getMediaProjection() 전에 mediaProjection 타입 포그라운드 서비스가
        // 이미 떠 있어야 한다. 순서를 반드시 지킨다.
        startForegroundInternal(dataSync = true, withProjection = true)
        projection = ProjectionCapture(this).also { it.start(resultCode, data) }
        if (projection?.isRunning == true) {
            captureSource = "MediaProjection"
            lastStatus = if (isRunning) "송신 중 · 예비 캡처" else "예비 캡처 준비됨"
            refreshNotification()
        } else {
            lastStatus = "예비 캡처 시작 실패"
        }
    }
}
