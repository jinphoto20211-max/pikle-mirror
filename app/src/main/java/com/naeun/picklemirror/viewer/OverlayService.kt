package com.naeun.picklemirror.viewer

import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.graphics.Bitmap
import android.graphics.Matrix
import android.graphics.PixelFormat
import android.graphics.RectF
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
import android.view.View
import android.view.WindowManager
import android.view.inputmethod.InputMethodManager
import android.view.ContextThemeWrapper
import android.widget.EditText
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import com.naeun.picklemirror.MainActivity
import com.naeun.picklemirror.Notifs
import com.naeun.picklemirror.Prefs
import com.naeun.picklemirror.R

/**
 * 메인폰에서 도는 플로팅 오버레이 뷰어.
 *
 * 카드형 창(둥근 모서리 + 그림자)을 띄우고, 안에 공기계 화면을 그린다.
 *  - 타이틀 바 드래그로 이동
 *  - 크기 버튼으로 작게/크게
 *  - 창 안을 탭/드래그하면 공기계로 터치·스와이프 전송
 *  - 하단 바: 뒤로 / 홈 / 최근앱 / 키보드 / 접기
 */
class OverlayService : Service() {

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
    private var image: ImageView? = null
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
    private var alphaHint: TextView? = null

    /** 미니창 투명도(%) — Prefs.overlayAlpha 와 항상 같이 간다. */
    private var alphaPercent = 100
    private val hideAlphaHint = Runnable { alphaHint?.visibility = View.GONE }

    private var link: Link? = null

    private var big = false
    private var videoWidth = 0
    private var aspectRatio = 2.22f
    private var lastFrameAt = 0L
    private var collapsed = false

    private var downX = 0f
    private var downY = 0f
    private var downAt = 0L
    private var moved = false

    private val tick = object : Runnable {
        override fun run() {
            val fresh = SystemClock.elapsedRealtime() - lastFrameAt < 2500
            // 프레임이 오는 동안은 배지를 진하게, 끊기면 흐리게
            profileBadge?.alpha = if (fresh) 1.0f else 0.45f
            if (!fresh && image?.drawable != null) {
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
        videoWidth = dp(if (big) 320 else 150)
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
        val notification = Notifs.build(
            this,
            Notifs.CHANNEL_VIEWER,
            "피클 미러 · 미니창",
            "공기계 화면을 보는 중",
            true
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

        image = view.findViewById(R.id.screenImage)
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
        alphaHint = view.findViewById(R.id.alphaHint)

        titleName?.text = prefs.viewerName
        profileBadge?.text = profileIcon(prefs.wsProfile)
        btnSize?.text = if (big) "⤡" else "⤢"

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
        wireImage()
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
        val view = alphaHint ?: return
        view.text = if (percent >= Prefs.MAX_ALPHA) "투명도 100%" else "투명도 $percent%"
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
        lp.width = videoWidth
        lp.height = (videoWidth * aspectRatio).toInt().coerceAtLeast(dp(80))
        holder.layoutParams = lp
    }

    private fun wireTitleBar(view: View) {
        // 타이틀 바 + 하단 바 어디를 잡아도 창을 끌 수 있다.
        // (버튼 위에서 시작해도 슬롭 이상 움직이면 드래그가 이긴다 — DraggableTitleBar)
        for (id in intArrayOf(R.id.titleBar, R.id.navBar)) {
            val bar = view.findViewById<View>(id)
            if (bar is DraggableTitleBar) {
                bar.onDrag = { dx, dy -> moveWindow(dx, dy) }
            }
        }

        view.findViewById<View>(R.id.btnSize).setOnClickListener {
            big = !big
            prefs.big = big
            videoWidth = dp(if (big) 320 else 150)
            btnSize?.text = if (big) "⤡" else "⤢"
            applyImageSize()
            link?.setTargetWidth(videoWidth)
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

    private fun wireImage() {
        image?.setOnTouchListener { v, event ->
            val width = v.width.coerceAtLeast(1).toFloat()
            val height = v.height.coerceAtLeast(1).toFloat()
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
                    val draw = imageDrawRect(v as? ImageView)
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
     * ImageView(scaleType=fitCenter)에서 비트맵이 **실제로 그려진 영역**.
     *
     * 창 비율과 프레임 비율이 조금이라도 다르면 fitCenter 가 위아래(또는 좌우)에 검은 여백을
     * 만들기 때문에, 뷰 전체 크기로 나누면 여백만큼 좌표가 밀린다. imageMatrix 의 스케일·이동
     * 값으로 비트맵 모서리에 정확히 맞춘다.
     */
    private fun imageDrawRect(iv: ImageView?): RectF? {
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
        client.setTargetWidth(videoWidth)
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
        profileBadge?.text = profileIcon(prefs.wsProfile)
        applyAlpha(prefs.overlayAlpha, save = false)
        startLink()
    }

    private fun onFrame(bitmap: Bitmap, w: Int, h: Int) {
        lastFrameAt = SystemClock.elapsedRealtime()
        val newAspect = if (w > 0) h.toFloat() / w.toFloat() else aspectRatio
        main.post {
            val iv = image ?: return@post
            iv.setImageBitmap(bitmap)
            frameStatus?.visibility = View.GONE
            if (Math.abs(newAspect - aspectRatio) > 0.02f) {
                aspectRatio = newAspect
                applyImageSize()
            }
        }
    }

    private fun dp(value: Int): Int =
        (value * resources.displayMetrics.density).toInt()

    @Suppress("unused")
    private fun toast(message: String) {
        android.widget.Toast.makeText(this, message, android.widget.Toast.LENGTH_SHORT).show()
    }
}
