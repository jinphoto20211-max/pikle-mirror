package com.naeun.picklemirror.shizuku

import android.app.Notification
import android.app.Service
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.PowerManager
import android.provider.Settings
import android.util.Base64
import android.util.Log
import android.view.Surface
import com.naeun.picklemirror.Controls
import com.naeun.picklemirror.Net
import com.naeun.picklemirror.Notifs
import com.naeun.picklemirror.PermissionStatus
import com.naeun.picklemirror.Prefs
import com.naeun.picklemirror.proto.WireProtocol
import com.naeun.picklemirror.sender.H264Streamer
import com.naeun.picklemirror.sender.MirrorWsServer
import com.naeun.picklemirror.sender.StatusApi
import com.naeun.picklemirror.sender.MirrorAccessibilityService
import org.json.JSONArray
import org.json.JSONObject
import java.util.concurrent.Executors

/**
 * v0.3.0-poc: Shizuku 단독형 가상화면(displayId 2, 3 …) 서비스.
 *
 * - 제어/API 서버(기본 포트 `vdPort`=8766) + 두 번째 슬롯 스트림 서버(8767)를 연다.
 *   같은 포트에서 HTTP API(`/status`, `/displays`, `/displays/create|destroy|launch|input|stream|screenshot`)와
 *   WebSocket H.264 스트림을 함께 제공한다.
 * - 슬롯 1~2(권장 상한) 까지 가상화면을 만들고 각각 독립 H.264 인코더(`H264Streamer` + 외부 가상화면 어댑터)로
 *   스트리밍한다. 물리 화면은 켜지 않아도 된다.
 * - WebSocket 제어 메시지는 `displayId` 필드를 지원해 다른 슬롯의 가상화면으로도 입력을 보낼 수 있다.
 * - 미니PC(u2/ADB)·하마뮤즈 같은 외부 에이전트가 HTTP 로 가상화면을 만들고 앱을 실행하고
 *   화면을 보고 터치를 주입할 수 있는 구조다.
 */
class VirtualDisplayService : Service(), DisplayBackend {

    companion object {
        private const val TAG = "PickleMirrorVD"

        const val CHANNEL_VD = "pickle_mirror_vd"
        const val NOTIF_ID = 31

        const val ACTION_START_API = "com.naeun.picklemirror.VD_START_API"
        const val ACTION_STOP = "com.naeun.picklemirror.VD_STOP"
        const val ACTION_CREATE = "com.naeun.picklemirror.VD_CREATE"
        const val ACTION_RELEASE = "com.naeun.picklemirror.VD_RELEASE"
        const val ACTION_LAUNCH = "com.naeun.picklemirror.VD_LAUNCH"
        const val ACTION_STREAM_START = "com.naeun.picklemirror.VD_STREAM_START"
        const val ACTION_STREAM_STOP = "com.naeun.picklemirror.VD_STREAM_STOP"

        const val EXTRA_DISPLAY_ID = "display_id"
        const val EXTRA_WIDTH = "width"
        const val EXTRA_HEIGHT = "height"
        const val EXTRA_DPI = "dpi"
        const val EXTRA_PACKAGE = "package"

        const val MAX_DISPLAYS = VirtualDisplaySpec.MAX_DISPLAYS

        @Volatile
        var isRunning: Boolean = false
            private set

        @Volatile
        var apiListening: Boolean = false
            private set

        @Volatile
        var lastStatus: String = "중지됨"
            private set

        @Volatile
        var lastError: String? = null
            private set

        @Volatile
        var instance: VirtualDisplayService? = null
            private set

        fun snapshotDisplays(): List<VirtualDisplayInfo> = instance?.displaysSnapshot() ?: emptyList()

        fun isStreaming(): Boolean = snapshotDisplays().any { it.streaming }
    }

    private class Session(
        val slot: Int,
        val displayId: Int,
        val name: String,
        val width: Int,
        val height: Int,
        val dpi: Int
    ) {
        @Volatile
        var streaming: Boolean = false
        var streamer: H264Streamer? = null
        @Volatile
        var streamInfo: String = "-"
        @Volatile
        var config: ByteArray? = null
    }

    private lateinit var prefs: Prefs
    private val main = Handler(Looper.getMainLooper())
    private val io = Executors.newSingleThreadExecutor { r ->
        Thread(r, "pickle-vd-io").apply { isDaemon = true }
    }
    private val lock = Any()
    private val sessions = LinkedHashMap<Int, Session>()
    private val servers = arrayOfNulls<MirrorWsServer>(MAX_DISPLAYS)
    private var shizukuListener: (() -> Unit)? = null

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        prefs = Prefs(this)
        instance = this
        isRunning = true
        lastStatus = "가상화면 서비스 준비 중"
        Notifs.ensureChannel(this, CHANNEL_VD, "피클 미러 가상화면")
        startForegroundCompat()
        ShizukuBridge.init(this)
        val listener: () -> Unit = {
            // Shizuku 연결/권한이 바뀌면 알림·상태를 갱신한다
            updateNotification()
        }
        shizukuListener = listener
        ShizukuBridge.addListener(listener)
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val action = intent?.action
        if (action == null) {
            io.execute { ensureServers() }
            return START_STICKY
        }
        val copy = Intent(intent)
        io.execute {
            try {
                handleAction(action, copy)
            } catch (t: Throwable) {
                Log.e(TAG, "action failed: $action", t)
                synchronized(lock) {
                    lastError = "${t.javaClass.simpleName}: ${t.message}"
                    lastStatus = "가상화면 명령 실패: $lastError"
                }
                postRefresh()
            }
        }
        return if (action == ACTION_STOP) START_NOT_STICKY else START_STICKY
    }

    override fun onDestroy() {
        try {
            shizukuListener?.let { ShizukuBridge.removeListener(it) }
        } catch (t: Throwable) {
            // 무시
        }
        shizukuListener = null
        cleanupAll()
        instance = null
        isRunning = false
        super.onDestroy()
    }

    private fun startForegroundCompat() {
        val actions = Notifs.stopServiceActions(this, Controls.virtualNotificationActions(), VirtualDisplayService::class.java)
        val notification = Notifs.build(
            this, CHANNEL_VD, "피클 미러 · 가상화면 PoC", buildNotificationText(), true, actions
        )
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            startForeground(NOTIF_ID, notification, ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC)
        } else {
            startForeground(NOTIF_ID, notification)
        }
    }

    private fun buildNotificationText(): String {
        val infos = displaysSnapshot()
        val streaming = infos.count { it.streaming }
        return when {
            !isRunning -> "가상화면 서비스 대기 중"
            infos.isEmpty() -> "Shizuku 가상화면 API · 포트 ${prefs.vdPort} · ${ShizukuStatus.shortStatus(ShizukuBridge.snapshot())}"
            else -> "가상화면 ${infos.size}/${MAX_DISPLAYS}개 · 스트리밍 ${streaming}개 · API 포트 ${prefs.vdPort}"
        }
    }

    private fun updateNotification() {
        main.post {
            if (!isRunning) return@post
            try {
                val nm = getSystemService(android.app.NotificationManager::class.java)
                val actions = Notifs.stopServiceActions(
                    this, Controls.virtualNotificationActions(), VirtualDisplayService::class.java
                )
                nm?.notify(NOTIF_ID, Notifs.build(this, CHANNEL_VD, "피클 미러 · 가상화면 PoC", buildNotificationText(), true, actions))
            } catch (t: Throwable) {
                // 무시
            }
        }
    }

    private fun postRefresh() {
        updateNotification()
    }

    // ------------------------------------------------------------ 액션 처리

    private fun handleAction(action: String, intent: Intent) {
        when (action) {
            ACTION_START_API -> {
                ensureServers()
                synchronized(lock) {
                    lastStatus = if (apiListening || servers[0] != null) {
                        "가상화면 API 서버 실행 중 · 포트 ${prefs.vdPort}"
                    } else {
                        "가상화면 API 서버를 열지 못했어요: ${lastError ?: "원인 불명"}"
                    }
                }
                postRefresh()
            }
            ACTION_STOP -> {
                stopEverything()
            }
            ACTION_CREATE -> {
                ensureServers()
                val width = intent.getIntExtra(EXTRA_WIDTH, prefs.vdWidth)
                val height = intent.getIntExtra(EXTRA_HEIGHT, prefs.vdHeight)
                val dpi = intent.getIntExtra(EXTRA_DPI, resources.displayMetrics.densityDpi)
                val r = createDisplayCore(width, height, dpi, null)
                if (!r.ok) {
                    synchronized(lock) {
                        lastError = extractError(r.json)
                        lastStatus = "가상화면 생성 실패: $lastError"
                    }
                }
                postRefresh()
            }
            ACTION_RELEASE -> {
                val id = intent.getIntExtra(EXTRA_DISPLAY_ID, 0)
                if (id > 0) {
                    val r = destroyById(id)
                    if (!r.ok) {
                        synchronized(lock) {
                            lastError = extractError(r.json)
                            lastStatus = "가상화면 해제 실패: $lastError"
                        }
                    }
                }
                postRefresh()
            }
            ACTION_STREAM_START -> {
                ensureServers()
                val id = intent.getIntExtra(EXTRA_DISPLAY_ID, 0)
                val session = synchronized(lock) { sessions[id] }
                if (session == null) {
                    synchronized(lock) { lastError = "가상화면 #$id 가 없어요"; lastStatus = lastError ?: "" }
                } else if (!startStream(session)) {
                    synchronized(lock) { lastStatus = "가상화면 #$id 스트리밍 실패: ${lastError ?: "원인 불명"}" }
                }
                postRefresh()
            }
            ACTION_STREAM_STOP -> {
                val id = intent.getIntExtra(EXTRA_DISPLAY_ID, 0)
                synchronized(lock) {
                    sessions[id]?.let { stopStreamLocked(it) }
                    lastStatus = "가상화면 #$id 스트리밍 중지"
                }
                postRefresh()
            }
            ACTION_LAUNCH -> {
                val id = intent.getIntExtra(EXTRA_DISPLAY_ID, 0)
                val pkg = intent.getStringExtra(EXTRA_PACKAGE) ?: prefs.vdPackage
                val r = launchApp(JSONObject().put("displayId", id).put("packageName", pkg))
                if (!r.ok) {
                    synchronized(lock) {
                        lastError = extractError(r.json)
                        lastStatus = "테스트 앱 실행 실패: $lastError"
                    }
                }
                postRefresh()
            }
        }
    }

    private fun extractError(json: String): String = try {
        JSONObject(json).optString("error").ifBlank { json.take(200) }
    } catch (e: Exception) {
        json.take(200)
    }

    // ------------------------------------------------------------ Shizuku 상태

    private fun requireShizuku(): IUserService? {
        var snap = ShizukuBridge.snapshot()
        if (!ShizukuStatus.isReady(snap)) {
            ShizukuBridge.refresh()
            snap = ShizukuBridge.snapshot()
        }
        if (!ShizukuStatus.isReady(snap)) return null
        return ShizukuBridge.userService
    }

    private fun notReadyResult(): ApiResult {
        val snap = ShizukuBridge.snapshot()
        return ApiResult(false, DisplayApiRouter.errorJson(ShizukuStatus.notReadyError(snap)), 503)
    }

    // ------------------------------------------------------------ 서버 (HTTP API + WebSocket 스트림)

    @Synchronized
    private fun ensureServers() {
        if (servers[0] != null) return
        for (slot in 1..MAX_DISPLAYS) {
            val port = VirtualDisplaySpec.slotPort(prefs.vdPort, slot)
            val srv = MirrorWsServer(
                port = port,
                onCountChanged = { count -> onServerCount(slot, count) },
                onConnected = { client -> onWsConnected(slot, client) },
                onText = { text -> handleWsText(slot, text) },
                onWake = { },
                statusProvider = { statusJson() },
                httpHandler = { req -> DisplayApiRouter.route(req, this) },
                onListenError = { err -> onServerError(slot, port, err) }
            )
            servers[slot - 1] = srv
            srv.start()
        }
        apiListening = true
        updateNotification()
    }

    private fun serverFor(slot: Int): MirrorWsServer? =
        if (slot in 1..MAX_DISPLAYS) servers[slot - 1] else null

    private fun onServerError(slot: Int, port: Int, message: String) {
        synchronized(lock) {
            lastError = "포트 $port 바인딩 실패 ($message)"
            lastStatus = "가상화면 서버 오류: $lastError"
        }
        postRefresh()
    }

    private fun onServerCount(slot: Int, count: Int) {
        if (count > 0) {
            synchronized(lock) {
                val s = sessions.values.firstOrNull { it.slot == slot } ?: return@synchronized
                lastStatus = "가상화면 #${s.displayId} 뷰어 ${count}대 연결됨"
            }
        }
        updateNotification()
    }

    private fun sessionInSlot(slot: Int): Session? =
        synchronized(lock) { sessions.values.firstOrNull { it.slot == slot } }

    private fun sessionPort(slot: Int): Int = VirtualDisplaySpec.slotPort(prefs.vdPort, slot)

    private fun displaysSnapshot(): List<VirtualDisplayInfo> =
        synchronized(lock) { sessions.values.sortedBy { it.slot }.map { toInfo(it) } }

    private fun toInfo(s: Session): VirtualDisplayInfo = VirtualDisplayInfo(
        displayId = s.displayId,
        slot = s.slot,
        name = s.name,
        width = s.width,
        height = s.height,
        dpi = s.dpi,
        streaming = s.streaming,
        port = sessionPort(s.slot),
        clients = serverFor(s.slot)?.clientCount ?: 0,
        streamInfo = s.streamInfo
    )

    // ------------------------------------------------------------ WebSocket 접속/명령

    private fun onWsConnected(slot: Int, client: MirrorWsServer.Client) {
        val session = sessionInSlot(slot)
        if (session == null) {
            client.sendText(statusMessageJson("가상화면이 없어요 — POST /displays/create 로 만든 뒤 다시 연결하세요 (슬롯 $slot · 포트 ${sessionPort(slot)})"))
            sendHello(slot, null)
            return
        }
        if (!session.streaming) {
            startStream(session)
        }
        sendHello(slot, session)
        val streamer = session.streamer
        val cfg = streamer?.config ?: session.config
        if (cfg != null) {
            client.sendBinary(WireProtocol.configFrame(cfg), keyFrame = true)
        }
        streamer?.requestSyncFrame()
        if (session.streaming) {
            client.sendText(statusMessageJson("가상화면 #${session.displayId} · H.264 ${session.width}x${session.height} · ${prefs.streamFps}fps"))
        } else {
            client.sendText(statusMessageJson("가상화면 #${session.displayId} 스트림 시작 실패: ${lastError ?: "원인 불명"}"))
        }
    }

    private fun sendHello(slot: Int, session: Session?) {
        val json = JSONObject()
        json.put("type", "hello")
        json.put("name", prefs.viewerName)
        if (session != null) {
            json.put("displayId", session.displayId)
            json.put("slot", session.slot)
            json.put("channel", VirtualDisplaySpec.channelName(session.slot))
            json.put("w", session.width)
            json.put("h", session.height)
            val streamer = session.streamer
            json.put("fps", streamer?.spec?.fps ?: prefs.streamFps)
            json.put("source", "Shizuku VirtualDisplay#${session.displayId}")
            json.put("stream", if (streamer != null) "h264" else "idle")
            if (streamer != null) {
                json.put("sw", streamer.spec.width)
                json.put("sh", streamer.spec.height)
                json.put("bitrate", streamer.spec.bitrateKbps)
            }
        } else {
            json.put("name", "가상화면 없음")
            json.put("displayId", 0)
            json.put("slot", slot)
            json.put("w", 0)
            json.put("h", 0)
            json.put("stream", "none")
        }
        serverFor(slot)?.sendTextToAll(json.toString())
    }

    private fun statusMessageJson(message: String): String =
        JSONObject().put("type", "status").put("message", message).toString()

    private fun sendText(slot: Int, text: String) {
        serverFor(slot)?.sendTextToAll(text)
    }

    /**
     * WebSocket 텍스트 명령 처리.
     * `displayId` 필드가 있으면 그 가상화면으로, 없으면 이 서버 슬롯의 가상화면으로 입력을 보낸다.
     */
    private fun handleWsText(slot: Int, text: String) {
        val obj = try {
            JSONObject(text)
        } catch (e: Exception) {
            return
        }
        val type = obj.optString("type").ifBlank { obj.optString("action") }
        val requestedId = obj.optInt("displayId", -1)
        val session = if (requestedId > 0) {
            synchronized(lock) { sessions[requestedId] }
        } else {
            sessionInSlot(slot)
        }
        when (type) {
            "hello" -> {
                sendHello(slot, session)
                return
            }
            "ping" -> {
                sendText(slot, JSONObject().put("type", "pong").toString())
                return
            }
            "keyframe", "sync" -> {
                session?.streamer?.requestSyncFrame()
                return
            }
            "wake", "sleep" -> {
                sendText(slot, statusMessageJson("가상화면은 항상 켜져 있어요"))
                return
            }
        }
        if (session == null) {
            sendText(slot, statusMessageJson("가상화면을 찾지 못했어요 (displayId=${if (requestedId > 0) requestedId else slot}) — /displays 로 확인하세요"))
            return
        }
        val svc = ShizukuBridge.userService
        if (svc == null) {
            sendText(slot, statusMessageJson("Shizuku UserService 가 연결되지 않았어요"))
            return
        }
        val pixel = obj.optBoolean("pixel", false)
        when (type) {
            "tap" -> {
                val nx = obj.optDouble("x", 0.5).toFloat()
                val ny = obj.optDouble("y", 0.5).toFloat()
                val (px, py) = if (pixel) DisplayInput.clampPixel(nx, ny, session.width, session.height)
                else DisplayInput.tap(nx, ny, session.width, session.height)
                io.execute {
                    val ok = injectTapQuiet(svc, session.displayId, px.toFloat(), py.toFloat())
                    if (!ok) sendText(slot, statusMessageJson("가상화면 #${session.displayId} tap 실패 ($px,$py)"))
                }
            }
            "swipe", "scroll" -> {
                val nx1 = obj.optDouble("x1", 0.5).toFloat()
                val ny1 = obj.optDouble("y1", 0.5).toFloat()
                val nx2 = obj.optDouble("x2", 0.5).toFloat()
                val ny2 = obj.optDouble("y2", 0.5).toFloat()
                val duration = obj.optInt("duration", 240)
                val c = if (pixel) DisplayInput.swipePixels(nx1, ny1, nx2, ny2, session.width, session.height)
                else DisplayInput.swipe(nx1, ny1, nx2, ny2, session.width, session.height)
                io.execute {
                    val ok = injectSwipeQuiet(svc, session.displayId, c[0].toFloat(), c[1].toFloat(), c[2].toFloat(), c[3].toFloat(), duration)
                    if (!ok) sendText(slot, statusMessageJson("가상화면 #${session.displayId} swipe 실패"))
                }
            }
            "key" -> {
                val key = obj.optString("key").ifBlank { obj.optString("name") }
                if (key.isBlank()) return
                io.execute {
                    val ok = injectKeyQuiet(svc, session.displayId, key)
                    if (!ok) sendText(slot, statusMessageJson("가상화면 #${session.displayId} key 실패 ($key)"))
                }
            }
            "text" -> sendText(slot, statusMessageJson("가상화면 텍스트 입력은 PoC 에서 지원하지 않아요 (adb shell input -d ${session.displayId} text ... 를 쓰세요)"))
            "config" -> {
                // 가상화면 스트림 설정은 /displays/stream 또는 공기계 고급 설정에서 바꾼다.
            }
        }
    }

    private fun injectTapQuiet(svc: IUserService, displayId: Int, x: Float, y: Float): Boolean = try {
        JSONObject(svc.injectTap(displayId, x, y)).optBoolean("ok", false)
    } catch (t: Throwable) {
        false
    }

    private fun injectSwipeQuiet(svc: IUserService, displayId: Int, x1: Float, y1: Float, x2: Float, y2: Float, ms: Int): Boolean = try {
        JSONObject(svc.injectSwipe(displayId, x1, y1, x2, y2, ms)).optBoolean("ok", false)
    } catch (t: Throwable) {
        false
    }

    private fun injectKeyQuiet(svc: IUserService, displayId: Int, key: String): Boolean = try {
        JSONObject(svc.injectKey(displayId, key)).optBoolean("ok", false)
    } catch (t: Throwable) {
        false
    }

    // ------------------------------------------------------------ 가상화면 생성/해제

    private fun createDisplayCore(widthIn: Int, heightIn: Int, dpiIn: Int, nameIn: String?): ApiResult {
        val svc = requireShizuku() ?: return notReadyResult()
        val spec = VirtualDisplaySpec.normalize(widthIn, heightIn, dpiIn)
        synchronized(lock) {
            if (sessions.size >= MAX_DISPLAYS) {
                return ApiResult(false, DisplayApiRouter.errorJson("가상화면은 최대 ${MAX_DISPLAYS}개까지 만들 수 있어요 (공기계 RAM 절약)"), 409)
            }
            val slot = VirtualDisplaySpec.nextFreeSlot(sessions.values.map { it.slot })
                ?: return ApiResult(false, DisplayApiRouter.errorJson("빈 슬롯이 없어요 (최대 ${MAX_DISPLAYS}개)"), 409)
            val name = nameIn?.trim().orEmpty().ifBlank { "pickle-vd-$slot" }
            ensureServers()
            val resText = try {
                svc.createVirtualDisplay(name, spec.width, spec.height, spec.dpi, null)
            } catch (t: Throwable) {
                return ApiResult(false, DisplayApiRouter.errorJson("UserService 호출 실패: ${t.javaClass.simpleName}: ${t.message}"), 500)
            }
            val res = try {
                JSONObject(resText)
            } catch (e: Exception) {
                return ApiResult(false, DisplayApiRouter.errorJson("UserService 응답을 해석하지 못했어요: ${resText.take(200)}"), 500)
            }
            if (!res.optBoolean("ok", false)) {
                lastError = extractError(resText)
                lastStatus = "가상화면 생성 실패: $lastError"
                postRefresh()
                return ApiResult(false, resText, 500)
            }
            val displayId = res.optInt("displayId", 0)
            if (displayId <= 0) {
                return ApiResult(false, DisplayApiRouter.errorJson("displayId 를 얻지 못했어요"), 500)
            }
            val session = Session(slot, displayId, name, spec.width, spec.height, spec.dpi)
            sessions[displayId] = session
            lastError = null
            lastStatus = "가상화면 #$displayId 생성 · vd$slot 포트 ${sessionPort(slot)} (${spec.width}x${spec.height})"
            postRefresh()
            val out = JSONObject(resText)
            out.put("slot", slot)
            out.put("channel", VirtualDisplaySpec.channelName(slot))
            out.put("port", sessionPort(slot))
            out.put("orientation", VirtualDisplaySpec.orientationLabel(spec.width, spec.height))
            out.put("wsUrls", JSONArray(wsUrlsFor(slot)))
            out.put("streaming", false)
            return ApiResult(true, out.toString(), 200)
        }
    }

    private fun wsUrlsFor(slot: Int): List<String> {
        val port = sessionPort(slot)
        return Net.tailscaleFirst().map { "ws://$it:$port" }
    }

    private fun destroyById(displayId: Int): ApiResult {
        synchronized(lock) {
            val session = sessions[displayId]
                ?: return ApiResult(false, DisplayApiRouter.errorJson("가상화면 #$displayId 가 없어요"), 404)
            stopStreamLocked(session)
            try {
                ShizukuBridge.userService?.releaseVirtualDisplay(displayId)
            } catch (t: Throwable) {
                Log.w(TAG, "releaseVirtualDisplay failed", t)
            }
            sessions.remove(displayId)
            lastStatus = "가상화면 #$displayId 해제 (완료)"
            postRefresh()
            return ApiResult(true, JSONObject().put("ok", true).put("displayId", displayId).toString(), 200)
        }
    }

    // ------------------------------------------------------------ 스트리밍 시작/중지

    private inner class SessionDisplay(private val session: Session) : H264Streamer.ExternalDisplay {
        override fun attach(displayId: Int, surface: Surface, width: Int, height: Int, dpi: Int): Int {
            val svc = ShizukuBridge.userService
                ?: throw IllegalStateException("Shizuku UserService 가 연결되어 있지 않아요")
            val text = svc.resizeVirtualDisplay(displayId, width, height, dpi, surface)
            val res = JSONObject(text)
            if (!res.optBoolean("ok", false)) {
                throw IllegalStateException(res.optString("error", "가상화면 Surface 연결 실패"))
            }
            return res.optInt("displayId", displayId)
        }

        override fun detach(displayId: Int) {
            try {
                ShizukuBridge.userService?.detachSurface(displayId)
            } catch (t: Throwable) {
                Log.w(TAG, "detachSurface failed", t)
            }
        }
    }

    private fun startStream(session: Session): Boolean {
        synchronized(lock) {
            if (session.streaming) return true
            val svc = requireShizuku()
            if (svc == null) {
                lastError = ShizukuStatus.notReadyError(ShizukuBridge.snapshot())
                lastStatus = "가상화면 #${session.displayId} 스트리밍 실패: $lastError"
                postRefresh()
                return false
            }
            ensureServers()
            val slot = session.slot
            val spec = H264Streamer.Spec(
                width = session.width,
                height = session.height,
                fps = prefs.streamFps,
                bitrateKbps = prefs.streamBitrateKbps
            )
            val streamer = H264Streamer(
                projection = null,
                displayName = session.name,
                dpi = session.dpi,
                spec = spec,
                listener = object : H264Streamer.Listener {
                    override fun onConfig(config: ByteArray) {
                        session.config = config
                        serverFor(slot)?.broadcastConfig(config)
                    }

                    override fun onAccessUnit(data: ByteArray, keyFrame: Boolean, ptsUs: Long) {
                        serverFor(slot)?.broadcastAccessUnit(data, keyFrame, ptsUs)
                    }

                    override fun onStopped(reason: String) {
                        io.execute { onStreamerStopped(session, reason) }
                    }
                },
                externalDisplay = SessionDisplay(session),
                externalDisplayId = session.displayId
            )
            if (!streamer.start()) {
                val err = streamer.lastError ?: "H.264 인코더 시작 실패"
                lastError = err
                lastStatus = "가상화면 #${session.displayId} 스트리밍 실패: $err"
                try {
                    streamer.stop()
                } catch (ignored: Throwable) {
                }
                postRefresh()
                return false
            }
            session.streamer = streamer
            session.streaming = true
            session.streamInfo = "H.264 ${spec.width}x${spec.height} · ${spec.fps}fps"
            lastError = null
            lastStatus = "가상화면 #${session.displayId} 스트리밍 중 · vd$slot 포트 ${sessionPort(slot)}"
            postRefresh()
            return true
        }
    }

    private fun stopStreamLocked(session: Session) {
        val streamer = session.streamer
        session.streamer = null
        session.streaming = false
        session.config = null
        session.streamInfo = "-"
        try {
            streamer?.stop()
        } catch (t: Throwable) {
            Log.w(TAG, "streamer stop failed", t)
        }
    }

    private fun onStreamerStopped(session: Session, reason: String) {
        synchronized(lock) {
            if (sessions[session.displayId] !== session) return
            session.streamer = null
            session.streaming = false
            session.config = null
            session.streamInfo = "-"
            lastError = reason
            lastStatus = "가상화면 #${session.displayId} 스트림 중지: $reason"
        }
        postRefresh()
    }

    // ------------------------------------------------------------ DisplayBackend (HTTP API)

    override fun statusJson(): String {
        val sh = ShizukuBridge.snapshot()
        val infos = displaysSnapshot()
        val streamingSession = synchronized(lock) { sessions.values.firstOrNull { it.streaming } }
        val accSetting = try {
            Settings.Secure.getString(contentResolver, Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES)
        } catch (e: Exception) {
            null
        }
        val accEnabled = MirrorAccessibilityService.instance != null ||
            PermissionStatus.isAccessibilityEnabled(accSetting)
        val overlayAllowed = try {
            Settings.canDrawOverlays(this)
        } catch (e: Exception) {
            false
        }
        val batteryFree = try {
            getSystemService(PowerManager::class.java)?.isIgnoringBatteryOptimizations(packageName) ?: false
        } catch (e: Exception) {
            false
        }
        return StatusApi.build(
            listening = apiListening || servers[0] != null,
            port = prefs.vdPort,
            clients = infos.sumOf { it.clients },
            streamMode = if (streamingSession != null) "h264" else "idle",
            streamWidth = streamingSession?.width ?: 0,
            streamHeight = streamingSession?.height ?: 0,
            streamFps = if (streamingSession != null) prefs.streamFps else 0,
            streamBitrateKbps = if (streamingSession != null) prefs.streamBitrateKbps else 0,
            streamInfo = streamingSession?.streamInfo ?: "-",
            captureSource = if (streamingSession != null) "Shizuku VirtualDisplay" else "-",
            accessibility = accEnabled,
            overlay = overlayAllowed,
            batteryUnrestricted = batteryFree,
            projectionConsent = false,
            viewerName = prefs.viewerName,
            shizukuInstalled = sh.installed,
            shizukuPermission = sh.permissionGranted,
            shizukuReady = ShizukuStatus.isReady(sh),
            shizukuUid = sh.uid,
            virtualDisplays = infos,
            virtualStreaming = infos.any { it.streaming },
            virtualPort = prefs.vdPort
        )
    }

    override fun displaysJson(): String {
        val infos = displaysSnapshot()
        val arr = JSONArray()
        for (d in infos) {
            val o = JSONObject()
            o.put("displayId", d.displayId)
            o.put("slot", d.slot)
            o.put("channel", d.channel)
            o.put("name", d.name)
            o.put("width", d.width)
            o.put("height", d.height)
            o.put("dpi", d.dpi)
            o.put("orientation", d.orientation)
            o.put("streaming", d.streaming)
            o.put("port", d.port)
            o.put("clients", d.clients)
            o.put("streamInfo", d.streamInfo)
            o.put("wsUrls", JSONArray(wsUrlsFor(d.slot)))
            o.put("inputApi", "POST /displays/input · WS {\"type\":\"tap\",\"displayId\":${d.displayId},\"x\":0.5,\"y\":0.5}")
            arr.put(o)
        }
        val sh = ShizukuBridge.snapshot()
        val obj = JSONObject()
        obj.put("ok", true)
        obj.put("controlPort", prefs.vdPort)
        obj.put("maxDisplays", MAX_DISPLAYS)
        obj.put("hosts", JSONArray(Net.tailscaleFirst()))
        obj.put("shizukuReady", ShizukuStatus.isReady(sh))
        obj.put("displays", arr)
        return obj.toString()
    }

    override fun createDisplay(body: JSONObject): ApiResult {
        val width = body.optInt("width", prefs.vdWidth)
        val height = body.optInt("height", prefs.vdHeight)
        val dpi = body.optInt("dpi", resources.displayMetrics.densityDpi)
        val name = body.optString("name").ifBlank { null }
        return createDisplayCore(width, height, dpi, name)
    }

    override fun destroyDisplay(body: JSONObject): ApiResult {
        val id = body.optInt("displayId", 0)
        if (id <= 0) return ApiResult(false, DisplayApiRouter.errorJson("displayId 가 필요해요"), 400)
        return destroyById(id)
    }

    override fun launchApp(body: JSONObject): ApiResult {
        val id = body.optInt("displayId", 0)
        val pkg = body.optString("packageName").ifBlank { body.optString("package") }.trim()
        if (id <= 0) return ApiResult(false, DisplayApiRouter.errorJson("displayId 가 필요해요"), 400)
        if (pkg.isEmpty()) return ApiResult(false, DisplayApiRouter.errorJson("packageName 이 필요해요 (예: com.android.settings)"), 400)
        val session = synchronized(lock) { sessions[id] }
            ?: return ApiResult(false, DisplayApiRouter.errorJson("가상화면 #$id 가 없어요"), 404)
        val svc = requireShizuku() ?: return notReadyResult()
        return try {
            val text = svc.launchApp(session.displayId, pkg)
            val res = JSONObject(text)
            val ok = res.optBoolean("ok", false)
            if (ok) {
                synchronized(lock) { lastStatus = "가상화면 #$id 에 '$pkg' 실행 (${res.optString("method")})" }
                postRefresh()
            }
            ApiResult(ok, text, if (ok) 200 else 500)
        } catch (t: Throwable) {
            ApiResult(false, DisplayApiRouter.errorJson("앱 실행 실패: ${t.javaClass.simpleName}: ${t.message}"), 500)
        }
    }

    override fun input(body: JSONObject): ApiResult {
        val id = body.optInt("displayId", 0)
        val type = body.optString("type").ifBlank { body.optString("action") }.lowercase()
        if (id <= 0) return ApiResult(false, DisplayApiRouter.errorJson("displayId 가 필요해요"), 400)
        val session = synchronized(lock) { sessions[id] }
            ?: return ApiResult(false, DisplayApiRouter.errorJson("가상화면 #$id 가 없어요"), 404)
        val svc = requireShizuku() ?: return notReadyResult()
        val pixel = body.optBoolean("pixel", false)
        return when (type) {
            "tap" -> {
                if (!body.has("x") || !body.has("y")) {
                    return ApiResult(false, DisplayApiRouter.errorJson("tap 에는 x, y 가 필요해요 (정규화 0..1, pixel:true 면 픽셀)"), 400)
                }
                val x = body.optDouble("x", 0.5).toFloat()
                val y = body.optDouble("y", 0.5).toFloat()
                val (px, py) = if (pixel) DisplayInput.clampPixel(x, y, session.width, session.height)
                else DisplayInput.tap(x, y, session.width, session.height)
                val r = callInject { svc.injectTap(session.displayId, px.toFloat(), py.toFloat()) }
                if (r.ok) postInjectStatus("tap", id, px, py)
                r
            }
            "swipe", "scroll" -> {
                val x1 = body.optDouble("x1", 0.5).toFloat()
                val y1 = body.optDouble("y1", 0.5).toFloat()
                val x2 = body.optDouble("x2", 0.5).toFloat()
                val y2 = body.optDouble("y2", 0.5).toFloat()
                val duration = body.optInt("duration", 240)
                val c = if (pixel) DisplayInput.swipePixels(x1, y1, x2, y2, session.width, session.height)
                else DisplayInput.swipe(x1, y1, x2, y2, session.width, session.height)
                val r = callInject { svc.injectSwipe(session.displayId, c[0].toFloat(), c[1].toFloat(), c[2].toFloat(), c[3].toFloat(), duration) }
                if (r.ok) postInjectStatus("swipe", id, c[0], c[1])
                r
            }
            "key" -> {
                val key = body.optString("key").ifBlank { body.optString("name") }
                if (key.isBlank()) return ApiResult(false, DisplayApiRouter.errorJson("key 가 필요해요 (back | home | recents)"), 400)
                val r = callInject { svc.injectKey(session.displayId, key) }
                if (r.ok) postInjectStatus("key $key", id, 0, 0)
                r
            }
            "text" -> ApiResult(false, DisplayApiRouter.errorJson("가상화면 텍스트 입력은 PoC 에서 지원하지 않아요 — adb shell input -d ${session.displayId} text ... 를 쓰세요"), 400)
            else -> ApiResult(false, DisplayApiRouter.errorJson("type 은 tap | swipe | key 여야 해요"), 400)
        }
    }

    private fun postInjectStatus(kind: String, displayId: Int, x: Int, y: Int) {
        synchronized(lock) {
            lastStatus = "가상화면 #$displayId $kind" + if (x > 0 || y > 0) " ($x,$y)" else ""
        }
    }

    private inline fun callInject(block: () -> String): ApiResult {
        return try {
            val text = block()
            val res = JSONObject(text)
            val ok = res.optBoolean("ok", false)
            ApiResult(ok, text, if (ok) 200 else 500)
        } catch (t: Throwable) {
            ApiResult(false, DisplayApiRouter.errorJson("입력 주입 실패: ${t.javaClass.simpleName}: ${t.message}"), 500)
        }
    }

    override fun stream(body: JSONObject): ApiResult {
        val id = body.optInt("displayId", 0)
        if (id <= 0) return ApiResult(false, DisplayApiRouter.errorJson("displayId 가 필요해요"), 400)
        val action = body.optString("action").lowercase()
        val start = when (action) {
            "start" -> true
            "stop" -> false
            else -> body.optBoolean("start", false)
        }
        val session = synchronized(lock) { sessions[id] }
            ?: return ApiResult(false, DisplayApiRouter.errorJson("가상화면 #$id 가 없어요"), 404)
        if (!start) {
            synchronized(lock) { stopStreamLocked(session) }
            return ApiResult(true, JSONObject().put("ok", true).put("displayId", id).put("streaming", false).toString(), 200)
        }
        if (!startStream(session)) {
            return ApiResult(false, DisplayApiRouter.errorJson(lastError ?: "스트림 시작 실패"), 500)
        }
        val info = toInfo(session)
        val obj = JSONObject()
        obj.put("ok", true)
        obj.put("displayId", id)
        obj.put("streaming", true)
        obj.put("port", info.port)
        obj.put("channel", info.channel)
        obj.put("streamInfo", info.streamInfo)
        obj.put("wsUrls", JSONArray(wsUrlsFor(session.slot)))
        return ApiResult(true, obj.toString(), 200)
    }

    override fun screenshot(displayId: Int, raw: Boolean): ApiResult {
        if (displayId <= 0) return ApiResult(false, DisplayApiRouter.errorJson("displayId 가 필요해요"), 400)
        val session = synchronized(lock) { sessions[displayId] }
            ?: return ApiResult(false, DisplayApiRouter.errorJson("가상화면 #$displayId 가 없어요"), 404)
        val svc = requireShizuku() ?: return notReadyResult()
        val text = try {
            svc.screenshot(session.displayId, 720, 70)
        } catch (t: Throwable) {
            return ApiResult(false, DisplayApiRouter.errorJson("스크린샷 실패: ${t.javaClass.simpleName}: ${t.message}"), 500)
        }
        val obj = try {
            JSONObject(text)
        } catch (e: Exception) {
            return ApiResult(false, DisplayApiRouter.errorJson("스크린샷 응답을 해석하지 못했어요"), 500)
        }
        if (!obj.optBoolean("ok", false)) {
            return ApiResult(false, DisplayApiRouter.errorJson(obj.optString("error", "스크린샷 실패")), 500)
        }
        if (!raw) return ApiResult(true, text, 200)
        return try {
            val bytes = Base64.decode(obj.getString("base64"), Base64.DEFAULT)
            ApiResult(true, "", 200, rawBytes = bytes, contentType = obj.optString("mime", "image/jpeg"))
        } catch (t: Throwable) {
            ApiResult(false, DisplayApiRouter.errorJson("스크린샷 디코드 실패: ${t.message}"), 500)
        }
    }

    /** 메인 화면(8765) WebSocket 으로 `displayId` 가 지정된 입력이 들어오면 여기로 전달된다. */
    fun routeInput(body: JSONObject): ApiResult = try {
        input(body)
    } catch (t: Throwable) {
        ApiResult(false, DisplayApiRouter.errorJson("가상화면 입력 전달 실패: ${t.message}"), 500)
    }

    // ------------------------------------------------------------ 종료/정리

    private fun stopEverything() {
        cleanupAll()
        isRunning = false
        lastStatus = "중지됨"
        lastError = null
        stopForeground(STOP_FOREGROUND_REMOVE)
        stopSelf()
    }

    private fun cleanupAll() {
        synchronized(lock) {
            val svc = try {
                ShizukuBridge.userService
            } catch (t: Throwable) {
                null
            }
            for (s in sessions.values.toList()) {
                stopStreamLocked(s)
                try {
                    svc?.releaseVirtualDisplay(s.displayId)
                } catch (t: Throwable) {
                    Log.w(TAG, "release on cleanup failed #${s.displayId}", t)
                }
            }
            sessions.clear()
            for (i in 0 until MAX_DISPLAYS) {
                try {
                    servers[i]?.stop()
                } catch (t: Throwable) {
                    // 무시
                }
                servers[i] = null
            }
            apiListening = false
        }
        try {
            io.shutdown()
        } catch (t: Throwable) {
            // 무시
        }
    }
}
