package com.naeun.picklemirror.sender

import android.app.Notification
import android.app.Service
import android.content.Intent
import android.content.pm.ServiceInfo
import android.graphics.Bitmap
import android.media.projection.MediaProjection
import android.media.projection.MediaProjectionManager
import android.os.Build
import android.os.IBinder
import android.os.SystemClock
import android.util.Log
import android.app.KeyguardManager
import android.os.PowerManager
import android.provider.Settings
import com.naeun.picklemirror.Controls
import com.naeun.picklemirror.Notifs
import com.naeun.picklemirror.PermissionStatus
import com.naeun.picklemirror.Prefs
import com.naeun.picklemirror.proto.StreamSize
import com.naeun.picklemirror.proto.WireProtocol
import com.naeun.picklemirror.shizuku.DisplayApiRouter
import com.naeun.picklemirror.shizuku.ShizukuBridge
import com.naeun.picklemirror.shizuku.ShizukuStatus
import com.naeun.picklemirror.shizuku.VirtualDisplayService
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.util.concurrent.atomic.AtomicReference
import kotlin.coroutines.resume

/**
 * 공기계에서 도는 화면 송신 서비스.
 *
 * - 내장 WebSocket 서버(기본 8765)를 열고, 접속한 메인폰으로 화면을 보낸다.
 * - 0.2.0 부터 화면은 두 가지 경로로 보낸다:
 *   1) **H.264 하드웨어 인코딩** ([H264Streamer]) — MediaProjection 의 VirtualDisplay 를
 *      `MediaCodec.createInputSurface()` 에 직접 연결(zero-copy). 목표 60fps.
 *   2) **호환 JPEG** (0.1.5 방식) — MediaProjection 프레임 캡처 또는 접근성 캡처.
 *   H.264 를 시작할 수 없으면(권한 거부·인코더 실패·호환 모드 설정) 자동으로 JPEG 로 폴백한다.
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

        /** JPEG 경로 캡처 루프 fps 상한 */
        private const val MAX_FPS = 24

        /** 터치·키 직후 다음 캡처를 당길 때 기다리는 시간 */
        private const val WAKE_CAPTURE_DELAY_MS = 50L

        /** 프로젝션 화면이 멈춰 있을 때 마지막 프레임을 다시 보내는 간격 */
        private const val KEEPALIVE_FRAME_MS = 1000L

        /** 캡처 루프가 물리 화면 크기를 다시 읽는 간격 */
        private const val SCREEN_SIZE_TTL_MS = 500L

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

        /** H.264 스트리밍 중이면 "H.264 720x1560 · 60fps", JPEG 이면 "JPEG" */
        @Volatile
        var streamInfo: String = "-"
            private set

        /** 화면 캡처(MediaProjection) 동의를 받아 캡처가 돌고 있는지 — 설정 화면 안내용 */
        @Volatile
        var projectionActive: Boolean = false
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

    /** JPEG 폴백 경로의 캡처기 */
    @Volatile
    private var projection: ProjectionCapture? = null

    /** H.264 경로의 인코더 */
    @Volatile
    private var h264: H264Streamer? = null

    /** 마지막으로 받은 화면 캡처 동의 (H.264 ↔ JPEG 전환에 재사용) */
    private var projectionToken: MediaProjection? = null

    @Volatile
    private var h264Config: ByteArray? = null

    /** 화면을 깨우는 8초짜리 펄스 */
    private var wakePulse: PowerManager.WakeLock? = null

    /** 메인폰이 연결돼 있는 동안 화면을 켜 둔다 */
    private var keepAwake: PowerManager.WakeLock? = null

    private var emptyFrames = 0

    // ---- 0.1.5 물리 화면 크기 (상태바·내비바 포함) ------------------------------

    /** 캡처 루프용 캐시. 매 프레임 WindowManager 를 조회하지 않도록 0.5초에 한 번만 갱신한다. */
    private var cachedScreenW = 0
    private var cachedScreenH = 0
    private var cachedScreenAt = 0L

    // ---- 0.1.4 파이프라인 상태 -------------------------------------------------

    /** 터치/키 직후 캡처 루프의 대기를 깨우는 신호. 여러 번 와도 1개로 합쳐진다. */
    private val poke = Channel<Unit>(Channel.CONFLATED)

    /** 아직 인코딩되지 않은 최신 원본 프레임 1장만 보관한다. 밀리면 오래된 것은 버린다. */
    private val pendingFrame = AtomicReference<Bitmap?>(null)

    /** 인코딩할 프레임이 준비됐다는 신호 */
    private val frameReady = Channel<Unit>(Channel.CONFLATED)

    private var encoderJob: Job? = null

    /** 마지막으로 보낸 JPEG (화면이 멈춰 있을 때 1초마다 재전송) */
    @Volatile
    private var lastJpeg: ByteArray? = null
    private var lastJpegAt = 0L

    /** MediaProjection 이 마지막으로 프레임을 준 시각 (0 = 아직 한 장도 없음) */
    private var lastProjectionFrameAt = 0L
    private var projectionStartedAt = 0L

    /** 접근성 캡처를 마지막으로 요청한 시각 (시스템이 너무 잦은 요청을 거절하므로 간격을 둡다) */
    private var lastAccessibilityRequestAt = 0L

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        prefs = Prefs(this)
        instance = this
        // v0.3.0-poc: GET /status 에 Shizuku 가상화면 상태를 노출하기 위해 브릿지를 준비한다.
        ShizukuBridge.init(this)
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
                if (!isRunning) startServer()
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
            clientCount > 0 -> "송신 중 · 메인폰 ${clientCount}대 연결됨 · $streamInfo · 포트 ${prefs.port}"
            else -> "송신 중 · 메인폰 연결 대기 · $streamInfo · 포트 ${prefs.port}"
        }
        // v0.2.3: 알림창에서도 '송신 중지' 원터치 종료
        val actions = Notifs.stopServiceActions(
            this,
            Controls.senderNotificationActions(),
            SenderService::class.java
        )
        return Notifs.build(this, Notifs.CHANNEL_SENDER, "피클 미러 · 화면 송신", text, true, actions)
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
                lastStatus = if (count > 0) "연결됨 · 메인폰 ${count}대" else "대기 중 · 포트 $port"
                if (count > 0) {
                    wakeDevice("connect")
                } else {
                    releaseWakeLocks()
                }
                refreshNotification()
            },
            onConnected = { client -> onViewerConnected(client) },
            onText = { text -> handleCommand(text) },
            onWake = { reason -> wakeFromHttp(reason) },
            statusProvider = { buildStatusJson() },
            // v0.3.0-poc: 메인 포트(8765)로도 GET /displays 와 /displays/* 를 쓸 수 있게 가상화면 서비스로 넘긴다.
            httpHandler = { req ->
                if (req.path == "/displays" || req.path.startsWith("/displays/")) {
                    val vd = VirtualDisplayService.instance
                    if (vd != null) {
                        DisplayApiRouter.route(req, vd)
                    } else if (req.method.equals("GET", ignoreCase = true) && req.path == "/displays") {
                        HttpResponse.json(
                            200,
                            "{\"ok\":true,\"displays\":[],\"shizukuReady\":false,\"controlPort\":${prefs.vdPort}," +
                                "\"note\":\"가상화면 서비스가 꺼져 있어요 — 공기계 탭 [🧪 가상화면 PoC]에서 시작하세요\"}"
                        )
                    } else {
                        HttpResponse.json(
                            503,
                            DisplayApiRouter.errorJson("가상화면 서비스가 꺼져 있어요 — 공기계 탭 [🧪 가상화면 PoC]에서 시작하세요")
                        )
                    }
                } else {
                    null
                }
            }
        ).also { it.start() }

        isRunning = true
        lastStatus = "대기 중 · 포트 $port"
        refreshNotification()
        startLoop()
        Log.i(TAG, "sender started on $port")
    }

    /** 새 뷰어가 붙으면: 인사(화면 크기) → H.264 면 SPS/PPS 즉시 → IDR 요청. */
    private fun onViewerConnected(client: MirrorWsServer.Client) {
        sendHello()
        val streamer = h264
        if (streamer != null) {
            val cfg = streamer.config ?: h264Config
            if (cfg != null) {
                client.sendBinary(WireProtocol.configFrame(cfg), keyFrame = true)
            }
            streamer.requestSyncFrame()
            sendStatus("H.264 ${streamer.spec.width}x${streamer.spec.height} · ${streamer.spec.fps}fps 로 보내는 중")
        } else {
            // JPEG 경로: 마지막 화면을 바로 한 장 보내 첫 화면을 빨리 띄운다.
            lastJpeg?.let { client.sendBinary(WireProtocol.jpegFrame(it), keyFrame = true) }
        }
    }

    // ------------------------------------------------------------ 0.2.2 GET /status

    /**
     * `GET /status` 응답 — 권한 · 연결 · 스트리밍 상태를 경량 JSON 한 장으로.
     * 프레임 경로와 무관하게 volatile 필드만 읽으므로 부하가 없다.
     */
    private fun buildStatusJson(): String {
        val streamer = h264
        val mode = when {
            streamer != null -> "h264"
            projection?.isRunning == true -> "jpeg"
            isRunning -> "jpeg"
            else -> "idle"
        }
        val spec = streamer?.spec
        val accEnabled = MirrorAccessibilityService.instance != null ||
            PermissionStatus.isAccessibilityEnabled(
                try {
                    Settings.Secure.getString(
                        contentResolver,
                        Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES
                    )
                } catch (e: Exception) {
                    null
                }
            )
        val overlayAllowed = try {
            Settings.canDrawOverlays(this)
        } catch (e: Exception) {
            false
        }
        val batteryFree = try {
            getSystemService(PowerManager::class.java)
                ?.isIgnoringBatteryOptimizations(packageName) ?: false
        } catch (e: Exception) {
            false
        }
        val sh = ShizukuBridge.snapshot()
        val vdInfos = VirtualDisplayService.snapshotDisplays()
        return StatusApi.build(
            listening = isRunning,
            port = prefs.port,
            clients = clientCount,
            streamMode = mode,
            streamWidth = spec?.width ?: 0,
            streamHeight = spec?.height ?: 0,
            streamFps = spec?.fps ?: if (mode == "jpeg") prefs.fps else 0,
            streamBitrateKbps = spec?.bitrateKbps ?: 0,
            streamInfo = streamInfo,
            captureSource = captureSource,
            accessibility = accEnabled,
            overlay = overlayAllowed,
            batteryUnrestricted = batteryFree,
            projectionConsent = projectionActive,
            viewerName = prefs.viewerName,
            shizukuInstalled = sh.installed,
            shizukuPermission = sh.permissionGranted,
            shizukuReady = ShizukuStatus.isReady(sh),
            shizukuUid = sh.uid,
            virtualDisplays = vdInfos,
            virtualStreaming = vdInfos.any { it.streaming },
            virtualPort = prefs.vdPort
        )
    }

    private fun shutdown() {
        loopJob?.cancel()
        loopJob = null
        encoderJob?.cancel()
        encoderJob = null
        dropPendingFrame()
        lastJpeg = null
        releaseWakeLocks()
        try {
            server?.stop()
        } catch (e: Exception) {
            // 무시
        }
        server = null
        stopStreaming()
        isRunning = false
        clientCount = 0
        lastStatus = "중지됨"
        streamInfo = "-"
        instance = null
        stopForeground(STOP_FOREGROUND_REMOVE)
        stopSelf()
    }

    override fun onDestroy() {
        loopJob?.cancel()
        dropPendingFrame()
        lastJpeg = null
        scope.cancel()
        releaseWakeLocks()
        try {
            server?.stop()
        } catch (e: Exception) {
            // 무시
        }
        server = null
        stopStreaming()
        isRunning = false
        instance = null
        super.onDestroy()
    }

    // ------------------------------------------------------------ 캡처 루프

    /**
     * JPEG 경로에서 캡처(생산자)와 인코딩·전송(소비자)을 분리한다.
     * 캡처는 1000/fps 간격으로 계속 돌고, 인코딩이 느리면 최신 프레임만 남기고 오래된 것은 버린다.
     * H.264 경로에서는 이 루프가 캡처를 하지 않고, 화면 회전/설정 변경만 감시한다.
     */
    private fun startLoop() {
        loopJob?.cancel()
        startEncoder()
        loopJob = scope.launch {
            while (isActive) {
                val srv = server
                if (srv == null || srv.clientCount == 0) {
                    delay(300)
                    continue
                }
                val started = SystemClock.elapsedRealtime()
                val fps = prefs.fps.coerceIn(1, MAX_FPS)
                val interval = 1000L / fps
                try {
                    if (clientCount > 0 && keepAwake?.isHeld != true) acquireKeepAwake()

                    val streamer = h264
                    if (streamer != null) {
                        // H.264 는 인코더가 알아서 프레임을 밀어 준다. 여기서는 회전·해상도 변경만 본다.
                        ensureStreamSpec(streamer)
                        delay(400)
                        continue
                    }

                    projection?.let { proj ->
                        proj.frameIntervalMs = interval
                        // 화면을 회전하면 물리 크기가 바뀐다 → 캡처 크기도 같이 맞춰야
                        // 뷰어 비율과 터치 좌표가 어긋나지 않는다.
                        val (rw, rh) = screenSizeCached()
                        proj.ensureSize(rw, rh)
                    }
                    val bitmap = captureFrame()
                    if (bitmap != null) {
                        emptyFrames = 0
                        offerFrame(bitmap)
                    } else {
                        // 프로젝션이 정상 동작 중인데 새 프레임이 없는 것(=정지 화면)은 오류가 아니다.
                        val projectionHealthy = projection?.isRunning == true && lastProjectionFrameAt > 0L
                        if (!projectionHealthy) {
                            emptyFrames++
                            if (emptyFrames == 40) {
                                sendStatus("화면을 캡처할 수 없어요 · 공기계 접근성 서비스를 켜세요")
                            }
                        }
                        // 프로젝션은 화면 변화가 없으면 새 프레임을 주지 않는다.
                        // 뷰어가 멈춘 것처럼 보이지 않게 1초에 한 번만 마지막 프레임을 다시 보낸다.
                        keepAliveFrame(srv)
                    }
                } catch (e: Exception) {
                    Log.w(TAG, "capture loop error", e)
                }
                val spent = SystemClock.elapsedRealtime() - started
                val wait = interval - spent
                val idle = if (wait < 5L) 5L else wait
                // 터치/키 직후에는 poke 가 들어와 기다리지 않고 바로 다음 프레임을 찍는다.
                withTimeoutOrNull(idle) { poke.receive() }
            }
        }
    }

    /** 목표 해상도·fps·비트레이트가 바뀌었으면(회전 포함) 같은 VirtualDisplay 위에서 인코더만 교체한다. */
    private fun ensureStreamSpec(streamer: H264Streamer) {
        val target = desiredSpec()
        if (target == streamer.spec) return
        if (streamer.reconfigure(target)) {
            streamInfo = streamLabel(target)
            lastStatus = "해상도 변경 · ${target.width}x${target.height}"
            Log.i(TAG, "h264 reconfigured ${target.width}x${target.height}")
            refreshNotification()
            sendHello()
        } else {
            Log.w(TAG, "h264 reconfigure failed · dropping to jpeg")
            sendStatus("H.264 재설정 실패 · 호환 JPEG 로 전환")
            h264 = null
            streamer.stop()
            streamInfo = "JPEG"
            // 같은 화면 캡처 동의로 JPEG 경로를 다시 붙인다 (없으면 접근성 캡처).
            val token = projectionToken
            if (token != null) startJpegProjection(token)
        }
    }

    private fun desiredSpec(): H264Streamer.Spec {
        val (sw, sh) = screenSizeCached()
        val (w, h) = StreamSize.scaled(sw, sh, prefs.streamMaxWidth)
        return H264Streamer.Spec(w, h, prefs.streamFps, prefs.streamBitrateKbps)
    }

    private fun streamLabel(spec: H264Streamer.Spec) =
        "H.264 ${spec.width}x${spec.height} · ${spec.fps}fps"

    /** JPEG 인코딩과 WebSocket 쓰기를 캡처 루프에서 떼어낸 소비자 코루틴. */
    private fun startEncoder() {
        encoderJob?.cancel()
        encoderJob = scope.launch(Dispatchers.Default) {
            for (signal in frameReady) {
                val bitmap = pendingFrame.getAndSet(null) ?: continue
                try {
                    deliverJpeg(encodeJpeg(bitmap))
                } catch (e: Exception) {
                    Log.w(TAG, "encode failed", e)
                    try {
                        bitmap.recycle()
                    } catch (ignored: Exception) {
                        // 이미 재활용됨
                    }
                }
            }
        }
    }

    /** 최신 프레임 1장만 보관한다. 아직 인코딩 전인 예전 프레임은 재활용해 버린다. */
    private fun offerFrame(bitmap: Bitmap) {
        val dropped = pendingFrame.getAndSet(bitmap)
        if (dropped != null && dropped !== bitmap) {
            try {
                dropped.recycle()
            } catch (ignored: Exception) {
                // 이미 재활용됨
            }
        }
        frameReady.trySend(Unit)
    }

    private fun deliverJpeg(jpeg: ByteArray) {
        val srv = server ?: return
        if (srv.clientCount == 0) return
        lastJpeg = jpeg
        lastJpegAt = SystemClock.elapsedRealtime()
        srv.broadcastJpeg(jpeg)
    }

    /** 화면 변화가 없어 새 프레임이 없을 때, 1초에 한 번 마지막 프레임을 재전송한다. */
    private fun keepAliveFrame(srv: MirrorWsServer) {
        val jpeg = lastJpeg ?: return
        val now = SystemClock.elapsedRealtime()
        if (now - lastJpegAt < KEEPALIVE_FRAME_MS) return
        lastJpegAt = now
        srv.broadcastJpeg(jpeg)
    }

    /** 터치/키/텍스트를 실행한 직후, 조금 뒤 바로 다음 프레임을 찍게 한다. */
    private fun wakeLoopSoon(delayMs: Long = WAKE_CAPTURE_DELAY_MS) {
        scope.launch {
            delay(delayMs)
            poke.trySend(Unit)
            // H.264 는 인코더가 화면 변화를 그대로 물어 가므로 터치 직후 IDR 까지는 필요 없다.
        }
    }

    // ------------------------------------------------------------ 캡처

    /**
     * 캡처 우선순위: **MediaProjection → 접근성**.
     * 프로젝션이 살아 있으면 느린 접근성 캡처로 떨어지지 않는다.
     */
    private suspend fun captureFrame(): Bitmap? {
        val proj = projection
        if (proj != null && proj.isRunning) {
            val bitmap = proj.grab()
            if (bitmap != null) {
                lastProjectionFrameAt = SystemClock.elapsedRealtime()
                setCaptureSource("MediaProjection")
                return bitmap
            }
            // 화면 변화가 없어 새 프레임이 없는 경우 → 이번 주기는 건너뛴다.
            // 단, 프로젝션이 시작 후 2.5초가 지나도 한 장도 못 줬다면 깨진 것으로 보고 접근성으로 대체한다.
            val now = SystemClock.elapsedRealtime()
            val neverWorked = lastProjectionFrameAt == 0L &&
                projectionStartedAt > 0L && now - projectionStartedAt > 2500L
            if (!neverWorked) return null
            Log.w(TAG, "projection gives no frame · falling back to accessibility")
        }
        return tryAccessibilityCapture()
    }

    /** 캡처 방식이 바뀌면 뷰어에 한 번만 알린다 (프로젝션이 실제로 쓰이는지 확인용). */
    private fun setCaptureSource(source: String) {
        if (captureSource == source) return
        captureSource = source
        sendStatus("캡처 방식: $source")
    }

    private suspend fun tryAccessibilityCapture(): Bitmap? {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.R) return null
        val acc = MirrorAccessibilityService.instance ?: return null

        var bitmap: Bitmap? = null
        // 먼저 바로 찍어 보고, "너무 빠른 요청(3)" 이면 90ms 간격만 맞춘 뒤 한 번만 더 시도한다.
        // (예전에는 무조건 90ms 를 기다려서 매 프레임에 지연이 붙었다)
        for (attempt in 0 until 2) {
            lastAccessibilityRequestAt = SystemClock.elapsedRealtime()
            val result = withContext(Dispatchers.Main) {
                suspendCancellableCoroutine<Pair<Bitmap?, Int>> { cont ->
                    acc.screenshot { bmp, code ->
                        if (cont.isActive) cont.resume(bmp to code)
                    }
                }
            }
            bitmap = result.first
            if (bitmap != null) break
            if (result.second != MirrorAccessibilityService.CAP_TOO_SOON) break
            val since = SystemClock.elapsedRealtime() - lastAccessibilityRequestAt
            delay(if (since < 90L) 90L - since else 40L)
        }
        val bmp = bitmap ?: return null
        setCaptureSource("접근성")
        return bmp
    }

    /** 원본 크기를 유지한 JPEG 인코딩. 넘긴 Bitmap 은 이 함수가 재활용한다. */
    private fun encodeJpeg(bitmap: Bitmap): ByteArray {
        val maxWidth = prefs.maxWidth
        val quality = prefs.quality
        var scaled: Bitmap? = null
        try {
            if (bitmap.width > maxWidth) {
                val h = (bitmap.height.toFloat() * maxWidth / bitmap.width).toInt().coerceAtLeast(1)
                scaled = Bitmap.createScaledBitmap(bitmap, maxWidth, h, true)
            }
            val out = ByteArrayOutputStream(if (quality >= 60) 64 * 1024 else 32 * 1024)
            (scaled ?: bitmap).compress(Bitmap.CompressFormat.JPEG, quality, out)
            return out.toByteArray()
        } finally {
            if (scaled != null && scaled !== bitmap) {
                try {
                    scaled.recycle()
                } catch (ignored: Exception) {
                    // 무시
                }
            }
            try {
                bitmap.recycle()
            } catch (ignored: Exception) {
                // 무시
            }
        }
    }

    // ------------------------------------------------------------ 화면 크기

    /**
     * 터치 좌표 변환용 **전체 물리 화면** 크기.
     *
     * 0.1.5 이전에는 캡처 프레임 크기를 우선 썼는데, MediaProjection 프레임이 앱 영역 크기여서
     * `dispatchGesture`(전체 화면 기준)보다 항상 위쪽에 찍혔다. 이제 캡처와 같은
     * [RealScreen] 값을 쓰고, 프레임 크기에는 의존하지 않는다.
     */
    private fun screenSize(): Pair<Int, Int> = RealScreen.size(this)

    /** 캡처 루프 전용 — 화면 회전을 놓치지 않을 만큼만 자주 다시 읽는다. */
    private fun screenSizeCached(): Pair<Int, Int> {
        val now = SystemClock.elapsedRealtime()
        if (cachedScreenW > 0 && cachedScreenH > 0 && now - cachedScreenAt < SCREEN_SIZE_TTL_MS) {
            return cachedScreenW to cachedScreenH
        }
        val (w, h) = RealScreen.size(this)
        cachedScreenW = w
        cachedScreenH = h
        cachedScreenAt = now
        return w to h
    }

    private fun sendHello() {
        val (w, h) = screenSize()
        val streamer = h264
        val json = JSONObject()
        json.put("type", "hello")
        json.put("name", prefs.viewerName)
        json.put("w", w)
        json.put("h", h)
        json.put("fps", streamer?.spec?.fps ?: prefs.fps)
        json.put("source", captureSource)
        json.put("stream", if (streamer != null) "h264" else "jpeg")
        if (streamer != null) {
            json.put("sw", streamer.spec.width)
            json.put("sh", streamer.spec.height)
            json.put("bitrate", streamer.spec.bitrateKbps)
        }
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

        // v0.3.0-poc: displayId 가 지정된 터치/키는 가상화면으로 전달한다 (여러 displayId 동시 제어).
        val targetDisplayId = obj.optInt("displayId", 0)
        if (targetDisplayId > 0 && type in setOf("tap", "swipe", "scroll", "key", "text")) {
            val vd = VirtualDisplayService.instance
            if (vd == null) {
                sendStatus("가상화면 #$targetDisplayId 서비스가 꺼져 있어요")
            } else {
                val r = vd.routeInput(obj)
                if (!r.ok) sendStatus("가상화면 #$targetDisplayId 입력 실패: ${r.json.take(200)}")
            }
            return
        }

        when (type) {
            "wake" -> wakeDevice("command")
            "sleep" -> releaseWakeLocks()
            "tap" -> {
                ensureAwake()
                val nx = obj.optDouble("x", 0.5).toFloat()
                val ny = obj.optDouble("y", 0.5).toFloat()
                val px = (nx * sw).toInt().coerceIn(0, sw - 1)
                val py = (ny * sh).toInt().coerceIn(0, sh - 1)
                val ok = acc?.tap(px, py) ?: false
                // 화면이 바뀌자마자 뷰어에 보이도록 다음 캡처를 당긴다.
                wakeLoopSoon()
                replyGesture("tap", px, py, ok, acc == null)
            }
            "swipe", "scroll" -> {
                ensureAwake()
                val x1 = (obj.optDouble("x1", 0.5).toFloat() * sw).toInt().coerceIn(0, sw - 1)
                val y1 = (obj.optDouble("y1", 0.5).toFloat() * sh).toInt().coerceIn(0, sh - 1)
                val x2 = (obj.optDouble("x2", 0.5).toFloat() * sw).toInt().coerceIn(0, sw - 1)
                val y2 = (obj.optDouble("y2", 0.5).toFloat() * sh).toInt().coerceIn(0, sh - 1)
                val duration = obj.optInt("duration", 240)
                val ok = acc?.swipe(x1, y1, x2, y2, duration) ?: false
                // 스와이프 관성·화면 전환이 끝날 즈음 한 번 더 찍는다.
                wakeLoopSoon(duration.toLong().coerceIn(60L, 1000L) + 40L)
                replyGesture("swipe", x1, y1, ok, acc == null)
            }
            "key" -> {
                ensureAwake()
                val key = obj.optString("key").ifBlank { obj.optString("name") }
                val ok = acc?.key(key) ?: false
                wakeLoopSoon()
                sendStatus(if (ok) "key $key" else "key 실패(접근성 필요)")
            }
            "text" -> {
                ensureAwake()
                val value = obj.optString("text")
                val ok = acc?.typeText(value) ?: false
                wakeLoopSoon()
                sendStatus(if (ok) "텍스트 전송" else "텍스트 전송 실패(입력창 포커스/접근성 확인)")
            }
            "hello" -> sendHello()
            "keyframe", "sync" -> h264?.requestSyncFrame()
            "ping" -> {
                val pong = JSONObject()
                pong.put("type", "pong")
                server?.sendTextToAll(pong.toString())
            }
            "config" -> {
                if (obj.has("fps")) prefs.fps = obj.optInt("fps", prefs.fps)
                if (obj.has("quality")) prefs.quality = obj.optInt("quality", prefs.quality)
                if (obj.has("maxWidth")) prefs.maxWidth = obj.optInt("maxWidth", prefs.maxWidth)
                if (obj.has("streamFps")) prefs.streamFps = obj.optInt("streamFps", prefs.streamFps)
                if (obj.has("streamWidth")) {
                    prefs.streamMaxWidth = obj.optInt("streamWidth", prefs.streamMaxWidth)
                }
                if (obj.has("streamBitrate")) {
                    prefs.streamBitrateKbps = obj.optInt("streamBitrate", prefs.streamBitrateKbps)
                }
                // H.264 비트레이트는 재시작 없이 바로 반영
                h264?.updateBitrate(prefs.streamBitrateKbps)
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

    // ------------------------------------------------------------ 화면 깨우기 / 잠금 해제

    /**
     * `GET /wake` 같은 단발 HTTP 호출로 들어온 깨우기.
     *
     * WebSocket 클라이언트가 없어 keep-awake 를 잡지 않으므로, 너무 빨리 다시 잠들지 않도록
     * 15초짜리 화면 유지 펄스를 주고 저절로 풀리게 한다(수동 해제 불필요).
     * 스와이프 잠금 해제는 첫 시도(0.9초)가 너무 이른 경우를 대비해 한 번 더 시도한다.
     */
    private fun wakeFromHttp(reason: String) {
        wakeDevice(reason)
        val pm = getSystemService(PowerManager::class.java)
        if (pm != null) {
            try {
                val lock = pm.newWakeLock(
                    PowerManager.SCREEN_BRIGHT_WAKE_LOCK or PowerManager.ACQUIRE_CAUSES_WAKEUP,
                    "PickleMirror:HttpWake"
                )
                lock.setReferenceCounted(false)
                lock.acquire(15_000L)
                val old = wakePulse
                wakePulse = lock
                try {
                    if (old != null && old.isHeld) old.release()
                } catch (e: Exception) {
                    // 무시
                }
            } catch (e: Exception) {
                Log.w(TAG, "http wake pulse failed", e)
            }
        }
        scope.launch {
            delay(1500L)
            unlockIfLocked()
        }
        lastStatus = "HTTP /wake · 화면 깨우는 중"
        refreshNotification()
    }

    /** 제어 명령이 왔을 때 화면이 꺼져 있으면 먼저 깨운다. */
    private fun ensureAwake() {
        val pm = getSystemService(PowerManager::class.java) ?: return
        if (!pm.isInteractive) wakeDevice("control")
    }

    /**
     * 화면 점등 + 잠금 해제 시도.
     * 화면만 끄고 두도록 '없음'/'스와이프' 잠금을 쓰는 공기계에서 바로 쓸 수 있다.
     */
    private fun wakeDevice(reason: String) {
        val pm = getSystemService(PowerManager::class.java)
        val screenOn = pm?.isInteractive ?: true

        if (pm != null && !screenOn) {
            try {
                val lock = pm.newWakeLock(
                    PowerManager.SCREEN_BRIGHT_WAKE_LOCK or
                        PowerManager.ACQUIRE_CAUSES_WAKEUP or
                        PowerManager.ON_AFTER_RELEASE,
                    "PickleMirror:Wake"
                )
                lock.setReferenceCounted(false)
                lock.acquire(8000L)
                val old = wakePulse
                wakePulse = lock
                try {
                    if (old != null && old.isHeld) old.release()
                } catch (e: Exception) {
                    // 무시
                }
            } catch (e: Exception) {
                Log.w(TAG, "wake lock failed", e)
            }
        }

        if (clientCount > 0) acquireKeepAwake()

        // 백그라운드 액티비티 시작이 막힌 기기에서는 그냥 실패한다 (기본 경로는 WakeLock + 스와이프).
        try {
            startActivity(
                Intent(this, WakeActivity::class.java)
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_NO_ANIMATION)
            )
        } catch (e: Exception) {
            Log.d(TAG, "WakeActivity not started: ${e.message}")
        }

        scope.launch {
            delay(if (screenOn) 200L else 900L)
            unlockIfLocked()
        }

        lastStatus = if (screenOn) "화면 켜짐" else "화면 깨우는 중"
        Log.i(TAG, "wake ($reason)")
        refreshNotification()
    }

    /** 연결이 유지되는 동안은 화면이 저절로 꺼지지 않도록 잡아 둔다. */
    private fun acquireKeepAwake() {
        val pm = getSystemService(PowerManager::class.java) ?: return
        val current = keepAwake
        if (current != null && current.isHeld) return
        try {
            val lock = pm.newWakeLock(
                PowerManager.SCREEN_BRIGHT_WAKE_LOCK or PowerManager.ACQUIRE_CAUSES_WAKEUP,
                "PickleMirror:Keep"
            )
            lock.setReferenceCounted(false)
            lock.acquire(60L * 60L * 1000L)
            keepAwake = lock
        } catch (e: Exception) {
            Log.w(TAG, "keep awake failed", e)
        }
    }

    /** 마지막 메인폰이 끊기면 즉시 플어서 공기계가 다시 잠들게 한다. */
    private fun releaseWakeLocks() {
        try {
            wakePulse?.let { if (it.isHeld) it.release() }
        } catch (e: Exception) {
            // 무시
        }
        wakePulse = null
        try {
            keepAwake?.let { if (it.isHeld) it.release() }
        } catch (e: Exception) {
            // 무시
        }
        keepAwake = null
    }

    /** 아직 인코딩되지 않은 프레임이 있으면 재활용해 버린다. */
    private fun dropPendingFrame() {
        val bmp = pendingFrame.getAndSet(null) ?: return
        try {
            bmp.recycle()
        } catch (ignored: Exception) {
            // 무시
        }
    }

    /** 잠금 화면이 남아 있으면 접근성 스와이프로 한 번 걷어 본다. */
    private fun unlockIfLocked() {
        try {
            val km = getSystemService(KeyguardManager::class.java) ?: return
            if (!km.isKeyguardLocked) return
            val acc = MirrorAccessibilityService.instance
            if (acc == null) {
                sendStatus("잠금 해제에는 공기계 접근성 서비스가 필요해요")
                return
            }
            val (sw, sh) = screenSize()
            val ok = acc.swipe(
                (sw * 0.5f).toInt(),(sh * 0.85f).toInt(),
                (sw * 0.5f).toInt(),(sh * 0.25f).toInt(),
                260
            )
            sendStatus(if (ok) "잠금 해제 스와이프" else "잠금 해제 실패 · 화면 잠금을 '없음/스와이프'로 두세요")
        } catch (e: Exception) {
            Log.w(TAG, "unlock failed", e)
        }
    }

    // ------------------------------------------------------------ 화면 캡처 시작 (H.264 / JPEG)

    /**
     * 사용자가 허용한 화면 캡처 동의로 스트리밍을 시작한다.
     * 1순위 H.264(자동·전용 모드), 실패하거나 호환 JPEG 모드면 기존 JPEG 경로로 폴백.
     */
    private fun startProjection(resultCode: Int, data: Intent) {
        stopStreaming()
        // Android 14 부터는 getMediaProjection() 전에 mediaProjection 타입 포그라운드 서비스가
        // 이미 떠 있어야 한다. 순서를 반드시 지킨다.
        startForegroundInternal(dataSync = true, withProjection = true)
        lastProjectionFrameAt = 0L
        projectionStartedAt = SystemClock.elapsedRealtime()

        val manager = getSystemService(MediaProjectionManager::class.java)
        val mp = try {
            manager?.getMediaProjection(resultCode, data)
        } catch (e: Exception) {
            Log.e(TAG, "getMediaProjection failed", e)
            null
        }
        if (mp == null) {
            lastStatus = "화면 캡처 시작 실패"
            sendStatus("화면 캡처를 시작하지 못했어요 · 접근성 캡처로 계속합니다")
            return
        }
        projectionToken = mp

        if (prefs.wantsH264 && startH264(mp)) return

        if (prefs.wantsH264) {
            sendStatus("H.264 를 시작하지 못했어요 · 호환 JPEG 로 전환합니다")
        }
        startJpegProjection(mp)
    }

    /** H.264 인코더를 붙인다. 실패하면 false (호출한 쪽이 JPEG 로 폴백). */
    private fun startH264(mp: MediaProjection): Boolean {
        val spec = desiredSpec()
        val streamer = H264Streamer(
            projection = mp,
            displayName = "pickle-mirror-h264",
            dpi = resources.displayMetrics.densityDpi,
            spec = spec,
            listener = object : H264Streamer.Listener {
                override fun onConfig(config: ByteArray) {
                    h264Config = config
                    // 설정을 못 받은 뷰어가 있으면 바로 보정해 준다 (새로 붙은 뷰어는 접속 콜백에서도 받는다).
                    server?.broadcastConfig(config)
                }

                override fun onAccessUnit(data: ByteArray, keyFrame: Boolean, ptsUs: Long) {
                    server?.broadcastAccessUnit(data, keyFrame, ptsUs)
                }

                override fun onStopped(reason: String) {
                    scope.launch { onProjectionStopped(reason) }
                }
            }
        )
        if (!streamer.start()) {
            streamer.stop()
            return false
        }
        h264 = streamer
        projection = null
        projectionActive = true
        captureSource = "MediaProjection(H.264)"
        streamInfo = streamLabel(spec)
        lastStatus = "H.264 스트리밍 중 · ${spec.width}x${spec.height}"
        sendStatus("H.264 스트리밍 시작 · ${spec.width}x${spec.height} ${spec.fps}fps")
        refreshNotification()
        return true
    }

    /** 예전 JPEG 경로(MediaProjection 프레임 → JPEG). 실패하면 접근성 캡처로 넘어간다. */
    private fun startJpegProjection(mp: MediaProjection) {
        h264 = null
        projection = ProjectionCapture(this).also { it.start(mp) }
        if (projection?.isRunning == true) {
            projectionActive = true
            captureSource = "MediaProjection"
            streamInfo = "JPEG"
            lastStatus = if (isRunning) "송신 중 · JPEG" else "JPEG 캡처 준비됨"
        } else {
            projectionActive = false
            captureSource = "접근성"
            streamInfo = "JPEG(접근성)"
            lastStatus = "화면 캡처 실패 · 접근성 캡처 사용"
            sendStatus("화면 캡처를 쓸 수 없어 접근성 캡처로 보냅니다 (속도가 느립니다)")
        }
        refreshNotification()
    }

    /** 프로젝션이 시스템에서 중지됐을 때 (사용자가 캡처 중지/다른 앱이 종료). */
    private fun onProjectionStopped(reason: String) {
        h264?.stop()
        h264 = null
        projection?.release()
        projection = null
        projectionToken = null
        h264Config = null
        projectionActive = false
        captureSource = "접근성"
        streamInfo = "JPEG(접근성)"
        lastStatus = reason
        sendStatus("$reason · 접근성 캡처로 계속합니다")
        refreshNotification()
    }

    private fun stopStreaming() {
        h264?.stop()
        h264 = null
        projection?.release()
        projection = null
        try {
            projectionToken?.stop()
        } catch (e: Exception) {
            // 무시
        }
        projectionToken = null
        h264Config = null
        lastProjectionFrameAt = 0L
        projectionActive = false
        streamInfo = "JPEG"
    }
}
