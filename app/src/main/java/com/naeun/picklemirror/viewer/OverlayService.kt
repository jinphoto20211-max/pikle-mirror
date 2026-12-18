package com.naeun.picklemirror.viewer

import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.graphics.Bitmap
import android.graphics.Matrix
import android.graphics.PixelFormat
import android.graphics.RectF
import android.graphics.SurfaceTexture
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.SystemClock
import android.provider.Settings
import android.util.Log
import android.view.Gravity
import android.view.LayoutInflater
import android.view.MotionEvent
import android.view.TextureView
import android.view.View
import android.view.WindowManager
import android.view.inputmethod.InputMethodManager
import android.view.ContextThemeWrapper
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import com.naeun.picklemirror.Controls
import com.naeun.picklemirror.MainActivity
import com.naeun.picklemirror.Notifs
import com.naeun.picklemirror.Prefs
import com.naeun.picklemirror.R
import com.naeun.picklemirror.ViewerOrientation

/**
 * 메인폰에서 도는 플로팅 오버레이 뷰어.
 *
 * 카드형 창(둥근 모서리 + 그림자)을 띄우고, 안에 공기계 화면을 그린다.
 *  - 타이틀 바 드래그로 이동
 *  - 크기 버튼으로 작게/크게
 *  - 창 안을 탭/드래그하면 공기계로 터치·스와이프 전송
 *  - 하단 바: 뒤로 / 홈 / 최근앱 / 키보드 / 접기
 */
class OverlayService : Service(), VideoSink {

    companion object {
        private const val TAG = "PickleMirrorOverlay"

        const val ACTION_STOP = "com.naeun.picklemirror.STOP_OVERLAY"
        const val ACTION_RESTART = "com.naeun.picklemirror.RESTART_OVERLAY"

        /** 설정 화면 슬라이더 → 떠 있는 미니창 투명도 실시간 반영 */
        const val ACTION_UPDATE_ALPHA = "com.naeun.picklemirror.UPDATE_OVERLAY_ALPHA"
        const val EXTRA_ALPHA_PERCENT = "alpha_percent"

        /** 미니창 ◐ 버튼이 순환하는 단계 (%) */
        val ALPHA_STEPS = intArrayOf(100, 75, 50, 35)

        private const val NOTIF_ID = 11

        @Volatile
        var isRunning: Boolean = false
            private set

        @Volatile
        var lastStatus: String = "대기 중"
            private set
    }

    private lateinit var wm: WindowManager
    private lateinit var prefs: Prefs
    private lateinit var params: WindowManager.LayoutParams
    private val main = Handler(Looper.getMainLooper())

    private var root: View? = null
    private var card: View? = null
    private var image: ImageView? = null
    private var videoView: TextureView? = null
    private var imageHolder: View? = null
    private var frameStatus: TextView? = null
    private var titleName: TextView? = null
    private var profileBadge: TextView? = null
    private var navBar: View? = null
    private var textRow: View? = null
    private var textInput: EditText? = null
    private var btnSize: TextView? = null
    private var btnCollapse: TextView? = null
    private var btnAlpha: TextView? = null
    private var btnMin: TextView? = null
    private var btnClosePill: TextView? = null
    private var btnRotate: TextView? = null
    private var alphaHint: TextView? = null

    /** 0.2.2: 최소화(-) 상태 — 카드 대신 작은 알약([minPill])만 보인다. */
    private var minPill: View? = null
    private var minPillLabel: TextView? = null
    private var minimized = false

    /** 미니창 투명도(%) — Prefs.overlayAlpha 와 항상 같이 간다. */
    private var alphaPercent = 100
    private val hideAlphaHint = Runnable { alphaHint?.visibility = View.GONE }

    private var link: Link? = null

    private var big = false

    /** 지금 H.264(TextureView) 로 그리는 중인지. JPEG 이면 ImageView. */
    private var videoMode = false

    /** 영상(프레임) 원본 크기 — 비율과 터치 좌표 보정에 쓴다. */
    private var videoWidth = 0
    private var videoHeight = 0

    /** 미니창의 화면 영역 너비(dp) — 작게/크게 버튼으로 바뀐다. */
    private var windowWidth = 0

    /** v0.2.3: 창 방향(자동/가로/세로) 과 영상 뷰 회전 각도 */
    private var orientationMode = ViewerOrientation.AUTO
    private var contentRotationDeg = 0
    private var holderWidthPx = 0
    private var holderHeightPx = 0

    private var aspectRatio = 2.22f

    @Volatile
    private var lastFrameAt = 0L
    private var collapsed = false

    private var downX = 0f
    private var downY = 0f
    private var downAt = 0L
    private var moved = false

    private val tick = object : Runnable {
        override fun run() {
            val fresh = SystemClock.elapsedRealtime() - lastFrameAt < 2500
            val hasFrame = if (videoMode) videoWidth > 0 else image?.drawable != null
            // 프레임이 오는 동안은 배지를 진하게, 끊기면 흐리게
            profileBadge?.alpha = if (fresh) 1.0f else 0.45f
            if (!fresh && hasFrame) {
                frameStatus?.visibility = View.VISIBLE
                frameStatus?.text = lastStatus
            }
            main.postDelayed(this, 1000)
        }
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        prefs = Prefs(this)
        Notifs.ensureChannel(this, Notifs.CHANNEL_VIEWER, "피클 미러 보기")
        startForegroundCompat()
        isRunning = true

        if (!Settings.canDrawOverlays(this)) {
            lastStatus = "'다른 앱 위에 표시' 권한이 필요해요"
            stopSelf()
            return
        }

        big = prefs.big
        alphaPercent = prefs.overlayAlpha
        orientationMode = ViewerOrientation.normalize(prefs.viewerOrientation)
        windowWidth = dp(if (big) 320 else 150)
        wm = getSystemService(WindowManager::class.java)
        attachOverlay()
        startLink()
        main.postDelayed(tick, 1000)
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_STOP -> {
                stopSelf()
                return START_NOT_STICKY
            }
            ACTION_RESTART -> {
                restartLink()
                return START_STICKY
            }
            ACTION_UPDATE_ALPHA -> {
                // 설정 화면 슬라이더 값 — 이미 떠 있는 창에 바로 반영
                applyAlpha(intent.getIntExtra(EXTRA_ALPHA_PERCENT, prefs.overlayAlpha), save = false)
                return START_STICKY
            }
        }
        // 이미 떠 있는데 다시 시작 요청이 오면 설정을 다시 읽고 재연결
        if (root != null) {
            applyAlpha(prefs.overlayAlpha, save = false)
            restartLink()
        }
        return START_STICKY
    }

    override fun onDestroy() {
        isRunning = false
        main.removeCallbacks(tick)
        main.removeCallbacks(hideAlphaHint)
        try {
            link?.close()
        } catch (e: Exception) {
            // 무시
        }
        link = null
        root?.let { view ->
            try {
                if (view.isAttachedToWindow) {
                    wm.removeView(view)
                }
            } catch (e: Exception) {
                Log.w(TAG, "removeView failed", e)
            }
            Unit
        }
        root = null
        super.onDestroy()
    }

    private fun startForegroundCompat() {
        // v0.2.3: 알림창에서도 '미니창 끄기' 원터치 종료
        val actions = Notifs.stopServiceActions(
            this,
            Controls.viewerNotificationActions(),
            OverlayService::class.java
        )
        val notification = Notifs.build(
            this,
            Notifs.CHANNEL_VIEWER,
            "피클 미러 · 미니창",
            "공기계 화면을 보는 중",
            true,
            actions
        )
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            startForeground(NOTIF_ID, notification, ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC)
        } else {
            startForeground(NOTIF_ID, notification)
        }
    }

    // ------------------------------------------------------------ 창 구성

    private fun attachOverlay() {
        val context = ContextThemeWrapper(this, R.style.Theme_PickleMirror)
        val inflater = LayoutInflater.from(context)
        val view = try {
            inflater.inflate(R.layout.overlay_card, null)
        } catch (e: Exception) {
            Log.e(TAG, "inflate failed", e)
            lastStatus = "미니창 화면을 만들지 못했어요: ${e.message}"
            stopSelf()
            return
        }
        root = view
        card = view.findViewById(R.id.card)
        image = view.findViewById(R.id.screenImage)
        videoView = view.findViewById(R.id.videoView)
        imageHolder = view.findViewById(R.id.imageHolder)
        frameStatus = view.findViewById(R.id.frameStatus)
        titleName = view.findViewById(R.id.titleName)
        profileBadge = view.findViewById(R.id.profileBadge)
        navBar = view.findViewById(R.id.navBar)
        textRow = view.findViewById(R.id.textRow)
        textInput = view.findViewById(R.id.textInput)
        btnSize = view.findViewById(R.id.btnSize)
        btnCollapse = view.findViewById(R.id.btnCollapse)
        btnAlpha = view.findViewById(R.id.btnAlpha)
        btnMin = view.findViewById(R.id.btnMin)
        btnClosePill = view.findViewById(R.id.btnClosePill)
        btnRotate = view.findViewById(R.id.btnRotate)
        alphaHint = view.findViewById(R.id.alphaHint)
        minPill = view.findViewById(R.id.minPill)
        minPillLabel = view.findViewById(R.id.minPillLabel)

        titleName?.text = prefs.viewerName
        profileBadge?.text = profileIcon(prefs.wsProfile)
        btnSize?.text = if (big) "⤡" else "⤢"
        btnRotate?.text = ViewerOrientation.icon(orientationMode)

        params = WindowManager.LayoutParams(
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL or
                WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
            PixelFormat.TRANSLUCENT
        ).apply {
            gravity = Gravity.TOP or Gravity.START
            x = dp(16)
            y = dp(150)
            alpha = alphaPercent / 100f
        }

        try {
            wm.addView(view, params)
        } catch (e: Exception) {
            Log.e(TAG, "addView failed", e)
            lastStatus = "미니창을 띄우지 못했어요: ${e.message}"
            stopSelf()
            return
        }

        applyImageSize()
        wireTitleBar(view)
        wireTouch(view.findViewById(R.id.screenImage))
        videoView?.let { tv ->
            wireTouch(tv)
            tv.surfaceTextureListener = videoTextureListener
        }
        wireButtons(view)
        applyAlpha(alphaPercent, save = false)
    }

    // ------------------------------------------------------------ 투명도

    /**
     * 미니창 전체(카드·그림자 포함)의 투명도를 맞춘다.
     *
     * WindowManager.LayoutParams.alpha 를 쓰면 창을 한 장으로 합쳐서 투명하게 만들기 때문에
     * 루트 뷰 alpha 처럼 반투명 겹침·잔상이 생기지 않고, 터치 영역도 그대로 유지된다.
     */
    private fun applyAlpha(percent: Int, save: Boolean, hint: Boolean = false) {
        val value = percent.coerceIn(Prefs.MIN_ALPHA, Prefs.MAX_ALPHA)
        alphaPercent = value
        if (save) prefs.overlayAlpha = value

        val view = root ?: return
        params.alpha = value / 100f
        try {
            wm.updateViewLayout(view, params)
        } catch (e: Exception) {
            Log.w(TAG, "alpha update failed", e)
        }

        btnAlpha?.alpha = if (value >= Prefs.MAX_ALPHA) 0.85f else 1.0f
        lastStatus = if (value >= Prefs.MAX_ALPHA) "투명도 100%" else "투명도 $value%"
        if (hint) showAlphaHint(value)
    }

    /** 미니창의 ◐ 버튼: 100% → 75% → 50% → 35% → 100% 순환 (설정에도 저장). */
    private fun cycleAlpha() {
        val next = ALPHA_STEPS.firstOrNull { it < alphaPercent } ?: ALPHA_STEPS.first()
        applyAlpha(next, save = true, hint = true)
    }

    /** 바꾼 값이 눈에 보이도록 화면 아래에 잠깐 퍼센트를 보여 준다. */
    private fun showAlphaHint(percent: Int) {
        showHint(if (percent >= Prefs.MAX_ALPHA) "투명도 100%" else "투명도 $percent%")
    }

    /** 화면 아래에 짧은 안내 문구를 잠시 보여 준다 (투명도 · 창 방향). */
    private fun showHint(text: String) {
        val view = alphaHint ?: return
        view.text = text
        view.visibility = View.VISIBLE
        main.removeCallbacks(hideAlphaHint)
        main.postDelayed(hideAlphaHint, 1300)
    }

    /** 창을 (dx, dy) 만큼 옮긴다. 화면 밖으로 완전히 나가지 않게만 막아 둔다. */
    private fun moveWindow(dx: Int, dy: Int) {
        val metrics = resources.displayMetrics
        val screenW = metrics.widthPixels
        val screenH = metrics.heightPixels
        params.x = (params.x + dx).coerceIn(-screenW / 2, screenW - dp(48))
        params.y = (params.y + dy).coerceIn(-dp(40), screenH - dp(48))
        try {
            wm.updateViewLayout(root, params)
        } catch (e: Exception) {
            Log.w(TAG, "move failed", e)
        }
    }

    private fun applyImageSize() {
        val holder = imageHolder ?: return
        val lp = holder.layoutParams as? LinearLayout.LayoutParams ?: return
        val density = resources.displayMetrics.density
        val screenWd = (resources.displayMetrics.widthPixels / density).toInt()
        val maxWd = (screenWd - 20).coerceAtLeast(140)
        val layout = ViewerOrientation.compute(
            mode = orientationMode,
            big = big,
            maxWidthDp = maxWd,
            videoW = videoWidth,
            videoH = videoHeight,
            fallbackAspect = aspectRatio
        )
        val wPx = dp(layout.widthDp)
        val hPx = dp(layout.heightDp)
        lp.width = wPx
        lp.height = hPx
        holder.layoutParams = lp
        holderWidthPx = wPx
        holderHeightPx = hPx
        contentRotationDeg = layout.rotationDeg
        applyContentTransform()
    }

    /**
     * v0.2.3: 가로↔세로 전환 — 영상 비율을 유지한 크기로 뷰를 맞추고,
     * 90° 회전할 때는 영상 뷰의 가로/세로 크기를 바꿔 끼운 뒤 회전한다.
     * (회전된 뷰는 터치 좌표도 안드로이드가 뷰 로컬 좌표로 되돌려 주므로 터치 매핑은 그대로 맞는다)
     */
    private fun applyContentTransform() {
        val holderW = holderWidthPx
        val holderH = holderHeightPx
        val rotated = contentRotationDeg == 90 || contentRotationDeg == 270
        val hasVideo = videoWidth > 0 && videoHeight > 0
        var contentW = 0
        var contentH = 0
        if (hasVideo) {
            // 회전하는 경우에는 회전 후 화면 기준(가로/세로 교환한 영상)을 창에 fitCenter 로 맞춘다
            val boxW = if (rotated) videoHeight else videoWidth
            val boxH = if (rotated) videoWidth else videoHeight
            val box = Fit.fitCenter(boxW, boxH, holderW, holderH)
            if (box != null) {
                if (rotated) {
                    contentW = box.height.toInt()
                    contentH = box.width.toInt()
                } else {
                    contentW = box.width.toInt()
                    contentH = box.height.toInt()
                }
            }
        }
        for (v in listOfNotNull(image, videoView)) {
            val lp = v.layoutParams as? FrameLayout.LayoutParams ?: continue
            lp.width = if (contentW > 0) contentW else FrameLayout.LayoutParams.MATCH_PARENT
            lp.height = if (contentH > 0) contentH else FrameLayout.LayoutParams.MATCH_PARENT
            lp.gravity = Gravity.CENTER
            v.layoutParams = lp
            v.rotation = contentRotationDeg.toFloat()
        }
    }

    /** v0.2.3: 창 방향 버튼 — 자동 → 가로 → 세로 → 자동 */
    private fun cycleOrientation() {
        val next = ViewerOrientation.next(orientationMode)
        orientationMode = next
        prefs.viewerOrientation = next
        btnRotate?.text = ViewerOrientation.icon(orientationMode)
        applyImageSize()
        showHint("창 방향: ${ViewerOrientation.label(orientationMode)}")
        lastStatus = "창 방향 ${ViewerOrientation.label(orientationMode)}"
    }

    private fun wireTitleBar(view: View) {
        // 타이틀 바 + 하단 바 + 최소화 알약 어디를 잡아도 창을 끌 수 있다.
        // (버튼 위에서 시작해도 슬롭 이상 움직이면 드래그가 이긴다 — DraggableTitleBar)
        for (id in intArrayOf(R.id.titleBar, R.id.navBar, R.id.minPill)) {
            val bar = view.findViewById<View>(id)
            if (bar is DraggableTitleBar) {
                bar.onDrag = { dx, dy -> moveWindow(dx, dy) }
            }
        }

        // 0.2.2: 최소화(-) → 작은 알약만 남김. 알약 라벨을 탭하면 복원, ✕ 를 탭하면 종료.
        btnMin?.setOnClickListener { setMinimized(true) }
        minPillLabel?.setOnClickListener { setMinimized(false) }
        btnClosePill?.setOnClickListener { stopSelf() }

        view.findViewById<View>(R.id.btnSize).setOnClickListener {
            big = !big
            prefs.big = big
            windowWidth = dp(if (big) 320 else 150)
            btnSize?.text = if (big) "⤡" else "⤢"
            applyImageSize()
            link?.setTargetWidth(windowWidth)
            lastStatus = if (big) "큰 창" else "작은 창"
        }
        view.findViewById<View>(R.id.btnMenu).setOnClickListener {
            try {
                startActivity(
                    Intent(this, MainActivity::class.java)
                        .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                )
            } catch (e: Exception) {
                // 무시
            }
        }

        view.findViewById<View>(R.id.btnClose).setOnClickListener {
            stopSelf()
        }

        // 🏠/🌍/🔄 배지: 탭할 때마다 프로필을 바꾸고 바로 재연결
        profileBadge?.setOnClickListener { cycleProfile() }
    }

    private fun profileIcon(profile: String): String = when (profile) {
        Prefs.PROFILE_EXT -> "🌍"
        Prefs.PROFILE_AUTO -> "🔄"
        else -> "🏠"
    }

    /**
     * 0.2.2: 최소화(-) 토글 — 카드를 숨기고 작은 알약(아이콘 + 기기 이름)만 남긴다.
     * 알약은 드래그로 이동할 수 있고, 탭하면 창을 복원한다. 연결(스트리밍)은 그대로 유지된다.
     */
    private fun setMinimized(min: Boolean) {
        if (minimized == min) return
        minimized = min
        card?.visibility = if (min) View.GONE else View.VISIBLE
        minPill?.visibility = if (min) View.VISIBLE else View.GONE
        if (min) {
            setTextRowVisible(false)
            minPillLabel?.text = "⤢ ${prefs.viewerName}"
            lastStatus = "최소화 · ⤢ 탭하면 복원 · ✕ 종료"
        } else {
            lastStatus = "창 복원"
        }
    }

    private fun cycleProfile() {
        val next = when (prefs.wsProfile) {
            Prefs.PROFILE_HOME -> Prefs.PROFILE_EXT
            Prefs.PROFILE_EXT -> Prefs.PROFILE_AUTO
            else -> Prefs.PROFILE_HOME
        }
        prefs.wsProfile = next
        profileBadge?.text = profileIcon(next)
        profileBadge?.alpha = 1.0f
        lastStatus = "프로필 ${profileIcon(next)} 로 전환"
        restartLink()
    }

    /**
     * 터치를 공기계 좌표로 바꿔 보낸다. ImageView(JPEG)와 TextureView(H.264) 둘 다 같은 규칙:
     * 뷰 안에서 영상이 실제로 그려진 영역([imageDrawRect])만 기준으로 정규화한다.
     */
    private fun wireTouch(v: View) {
        v.setOnTouchListener { touched, event ->
            val width = touched.width.coerceAtLeast(1).toFloat()
            val height = touched.height.coerceAtLeast(1).toFloat()
            when (event.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    downX = event.x
                    downY = event.y
                    downAt = System.currentTimeMillis()
                    moved = false
                    true
                }
                MotionEvent.ACTION_MOVE -> {
                    val dx = event.x - downX
                    val dy = event.y - downY
                    if (Math.hypot(dx.toDouble(), dy.toDouble()) > dp(14).toDouble()) moved = true
                    true
                }
                MotionEvent.ACTION_UP -> {
                    // fitCenter 의 여백(레터박스)을 뺀, 비트맵이 실제로 그려진 영역 기준으로 정규화한다.
                    val draw = imageDrawRect(touched)
                    val nx = normalize(event.x, 0f, width, draw?.left ?: 0f, draw?.width() ?: width)
                    val ny = normalize(event.y, 0f, height, draw?.top ?: 0f, draw?.height() ?: height)
                    val elapsed = (System.currentTimeMillis() - downAt).toInt()
                    if (!moved && elapsed < 600) {
                        link?.tap(nx, ny)
                    } else {
                        val sx = normalize(downX, 0f, width, draw?.left ?: 0f, draw?.width() ?: width)
                        val sy = normalize(downY, 0f, height, draw?.top ?: 0f, draw?.height() ?: height)
                        link?.swipe(sx, sy, nx, ny, elapsed.coerceIn(120, 2500))
                    }
                    lastStatus = "터치 전송"
                    true
                }
                MotionEvent.ACTION_CANCEL -> true
                else -> false
            }
        }
    }

    /** 뷰 좌표 → 비트맵 정규화 좌표(0..1). 그려진 영역이 없으면 뷰 전체 기준으로 폴백한다. */
    private fun normalize(value: Float, viewStart: Float, viewSize: Float, areaStart: Float, areaSize: Float): Float {
        if (areaSize <= 0f) return ((value - viewStart) / viewSize).coerceIn(0f, 1f)
        return ((value - areaStart) / areaSize).coerceIn(0f, 1f)
    }

    /**
     * 뷰 안에서 영상이 **실제로 그려진 영역**.
     *
     * 창 비율과 영상 비율이 조금이라도 다르면 fitCenter 가 위아래(또는 좌우)에 검은 여백을
     * 만들기 때문에, 뷰 전체 크기로 나누면 여백만큼 좌표가 밀린다.
     * - H.264(TextureView): 영상 크기와 뷰 크기로 fitCenter 사각형을 계산한다.
     * - JPEG(ImageView): imageMatrix 의 스케일·이동 값으로 비트맵 모서리에 맞춘다.
     */
    private fun imageDrawRect(view: View): RectF? {
        if (videoMode) {
            val box = Fit.fitCenter(videoWidth, videoHeight, view.width, view.height) ?: return null
            return RectF(box.left, box.top, box.right, box.bottom)
        }
        val iv = view as? ImageView ?: image
        val drawable = iv?.drawable ?: return null
        val dw = drawable.intrinsicWidth.toFloat()
        val dh = drawable.intrinsicHeight.toFloat()
        if (dw <= 0f || dh <= 0f) return null
        val values = FloatArray(9)
        iv.imageMatrix.getValues(values)
        val scaleX = values[Matrix.MSCALE_X]
        val scaleY = values[Matrix.MSCALE_Y]
        if (scaleX <= 0f || scaleY <= 0f) return null
        val left = values[Matrix.MTRANS_X]
        val top = values[Matrix.MTRANS_Y]
        return RectF(left, top, left + dw * scaleX, top + dh * scaleY)
    }

    private fun wireButtons(view: View) {
        view.findViewById<View>(R.id.btnBack).setOnClickListener { link?.key("back") }
        view.findViewById<View>(R.id.btnHome).setOnClickListener { link?.key("home") }
        view.findViewById<View>(R.id.btnRecents).setOnClickListener { link?.key("recents") }
        view.findViewById<View>(R.id.btnWake).setOnClickListener {
            link?.wake()
            lastStatus = "공기계 깨우기 요청"
        }
        view.findViewById<View>(R.id.btnKeyboard).setOnClickListener {
            val showing = textRow?.visibility == View.VISIBLE
            setTextRowVisible(!showing)
        }
        view.findViewById<View>(R.id.btnSendText).setOnClickListener {
            val value = textInput?.text?.toString().orEmpty()
            if (value.isNotBlank()) {
                link?.text(value)
                textInput?.setText("")
            }
            setTextRowVisible(false)
        }
        btnCollapse?.setOnClickListener {
            collapsed = !collapsed
            imageHolder?.visibility = if (collapsed) View.GONE else View.VISIBLE
            navBar?.visibility = if (collapsed) View.GONE else View.VISIBLE
            if (collapsed) setTextRowVisible(false)
            btnCollapse?.text = if (collapsed) "▴" else "▾"
        }
        btnAlpha?.setOnClickListener { cycleAlpha() }
        view.findViewById<View>(R.id.btnRotate).setOnClickListener { cycleOrientation() }
    }

    private fun setTextRowVisible(show: Boolean) {
        textRow?.visibility = if (show) View.VISIBLE else View.GONE
        val flags = params.flags
        params.flags = if (show) {
            flags and WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE.inv()
        } else {
            flags or WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE
        }
        try {
            wm.updateViewLayout(root, params)
        } catch (e: Exception) {
            // 무시
        }
        val imm = getSystemService(InputMethodManager::class.java)
        if (show) {
            textInput?.post {
                textInput?.requestFocus()
                imm?.showSoftInput(textInput, InputMethodManager.SHOW_IMPLICIT)
            }
        } else {
            imm?.hideSoftInputFromWindow(root?.windowToken, 0)
            textInput?.clearFocus()
        }
    }

    // ------------------------------------------------------------ 연결

    private fun startLink() {
        val mode = prefs.viewerMode
        val client: Link = if (mode == Prefs.MODE_MCP) McpLink(prefs) else WsLink(prefs)
        client.setTargetWidth(windowWidth)
        // H.264 수신 창구 — 이 서비스가 TextureView 에 직접 그린다.
        client.setVideoSink(this)
        videoView?.surfaceTexture?.let { client.setVideoSurface(it) }
        link = client
        lastStatus = "연결 중"
        client.connect(
            onFrame = { bitmap, w, h -> onFrame(bitmap, w, h) },
            onStatus = { message ->
                lastStatus = message
                Log.i(TAG, "link status: $message")
                main.post {
                    if (frameStatus?.visibility == View.VISIBLE) {
                        frameStatus?.text = message
                    }
                }
            }
        )
    }

    private fun restartLink() {
        try {
            link?.close()
        } catch (e: Exception) {
            // 무시
        }
        link = null
        val name = prefs.viewerName
        titleName?.text = name
        minPillLabel?.text = "⤢ $name"
        profileBadge?.text = profileIcon(prefs.wsProfile)
        applyAlpha(prefs.overlayAlpha, save = false)
        startLink()
    }

    private fun onFrame(bitmap: Bitmap, w: Int, h: Int) {
        lastFrameAt = SystemClock.elapsedRealtime()
        val newAspect = if (w > 0) h.toFloat() / w.toFloat() else aspectRatio
        main.post {
            val iv = image ?: return@post
            if (videoMode) exitVideoMode()
            iv.setImageBitmap(bitmap)
            frameStatus?.visibility = View.GONE
            if (Math.abs(newAspect - aspectRatio) > 0.02f) {
                aspectRatio = newAspect
                applyImageSize()
            }
        }
    }

    // ------------------------------------------------------------ H.264 (TextureView)

    /**
     * TextureView 의 SurfaceTexture 준비/해제.
     * H.264 모드에서 TextureView 를 VISIBLE 로 바꾸면 이 콜백이 오고, 그때 디코더 출력 Surface 를 넘긴다.
     */
    private val videoTextureListener = object : TextureView.SurfaceTextureListener {
        override fun onSurfaceTextureAvailable(surface: SurfaceTexture, width: Int, height: Int) {
            Log.i(TAG, "texture available ${width}x$height")
            link?.setVideoSurface(surface)
        }

        override fun onSurfaceTextureSizeChanged(surface: SurfaceTexture, width: Int, height: Int) {
            // 창 크기 변경 — 다음 프레임이 그대로 채운다.
        }

        override fun onSurfaceTextureDestroyed(surface: SurfaceTexture): Boolean {
            // 디코더가 이 SurfaceTexture 를 쓰고 있으면 먼저 놓아 준다.
            link?.setVideoSurface(null)
            return true
        }

        override fun onSurfaceTextureUpdated(surface: SurfaceTexture) {
            lastFrameAt = SystemClock.elapsedRealtime()
        }
    }

    override fun onVideoConfig(width: Int, height: Int) {
        main.post { enterVideoMode(width, height) }
    }

    override fun onVideoSize(width: Int, height: Int) {
        main.post {
            if (width <= 0 || height <= 0) return@post
            videoWidth = width
            videoHeight = height
            val ratio = height.toFloat() / width.toFloat()
            if (Math.abs(ratio - aspectRatio) > 0.005f) {
                aspectRatio = ratio
                applyImageSize()
            }
        }
    }

    override fun onVideoFrame() {
        lastFrameAt = SystemClock.elapsedRealtime()
    }

    override fun onJpegMode() {
        main.post { exitVideoMode() }
    }

    /**
     * H.264 모드로 전환한다. TextureView 를 보여 줘야 SurfaceTexture 가 만들어지고,
     * 그 콜백에서 링크에 Surface 를 넘긴다. 투명도·둥근 모서리는 창 전체에 그대로 적용된다.
     */
    private fun enterVideoMode(width: Int, height: Int) {
        if (width > 0 && height > 0) {
            videoWidth = width
            videoHeight = height
            val ratio = height.toFloat() / width.toFloat()
            if (Math.abs(ratio - aspectRatio) > 0.005f) {
                aspectRatio = ratio
                applyImageSize()
            }
        }
        if (!videoMode) {
            videoMode = true
            image?.visibility = View.GONE
            videoView?.visibility = View.VISIBLE
            // 이미 SurfaceTexture 가 있으면(재연결) 바로 넘긴다.
            videoView?.surfaceTexture?.let { link?.setVideoSurface(it) }
        }
        frameStatus?.visibility = View.GONE
        lastStatus = if (videoWidth > 0) "H.264 화면 ${videoWidth}x${videoHeight}" else "H.264 화면"
    }

    /** JPEG 로 돌아왔을 때 — TextureView 는 숨기고 ImageView 를 쓴다. */
    private fun exitVideoMode() {
        if (!videoMode) return
        videoMode = false
        videoView?.visibility = View.GONE
        image?.visibility = View.VISIBLE
    }

    private fun dp(value: Int): Int =
        (value * resources.displayMetrics.density).toInt()

    @Suppress("unused")
    private fun toast(message: String) {
        android.widget.Toast.makeText(this, message, android.widget.Toast.LENGTH_SHORT).show()
    }
}
