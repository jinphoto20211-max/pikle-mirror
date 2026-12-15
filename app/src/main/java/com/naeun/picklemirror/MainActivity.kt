package com.naeun.picklemirror

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.media.projection.MediaProjectionManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.provider.Settings
import android.view.View
import android.widget.Button
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.RadioButton
import android.widget.SeekBar
import android.widget.TextView
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import com.naeun.picklemirror.sender.MirrorAccessibilityService
import com.naeun.picklemirror.sender.SenderService
import com.naeun.picklemirror.viewer.OverlayService

class MainActivity : AppCompatActivity() {

    private lateinit var prefs: Prefs

    private lateinit var panelViewer: LinearLayout
    private lateinit var panelSender: LinearLayout
    private lateinit var tabViewer: Button
    private lateinit var tabSender: Button

    private lateinit var inputDeviceName: EditText
    private lateinit var radioWs: RadioButton
    private lateinit var radioMcp: RadioButton
    private lateinit var inputWsHome: EditText
    private lateinit var inputWsExt: EditText
    private lateinit var radioHome: RadioButton
    private lateinit var radioExt: RadioButton
    private lateinit var radioAuto: RadioButton
    private lateinit var inputMcp: EditText
    private lateinit var inputMcpToken: EditText
    private lateinit var inputFps: EditText
    private lateinit var inputQuality: EditText
    private lateinit var radioStreamAuto: RadioButton
    private lateinit var radioStreamH264: RadioButton
    private lateinit var radioStreamJpeg: RadioButton
    private lateinit var inputStreamFps: EditText
    private lateinit var inputStreamWidth: EditText
    private lateinit var inputStreamBitrate: EditText
    private lateinit var inputAlpha: SeekBar
    private lateinit var textAlpha: TextView
    private lateinit var textViewerStatus: TextView

    /** 코드에서 슬라이더를 맞출 때는 콜백이 다시 돌지 않게 한다 */
    private var bindingAlpha = false

    private lateinit var textAccStatus: TextView
    private lateinit var inputPort: EditText
    private lateinit var textSenderStatus: TextView
    private lateinit var textAddresses: TextView

    private val handler = Handler(Looper.getMainLooper())

    private val projectionLauncher = registerForActivityResult(
        ActivityResultContracts.StartActivityForResult()
    ) { result ->
        val data = result.data
        if (result.resultCode == RESULT_OK && data != null) {
            val intent = Intent(this, SenderService::class.java).apply {
                action = SenderService.ACTION_PROJECTION
                putExtra(SenderService.EXTRA_RESULT_CODE, result.resultCode)
                putExtra(SenderService.EXTRA_RESULT_DATA, data)
            }
            ContextCompat.startForegroundService(this, intent)
            toast("화면 캡처를 허용했어요 · H.264 로 보냅니다")
        } else {
            toast("화면 캡처가 취소됐어요")
        }
    }

    private val notificationLauncher = registerForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { granted ->
        if (!granted) toast("알림을 허용하면 미니창 상태를 알림으로 볼 수 있어요")
    }

    private val statusTicker = object : Runnable {
        override fun run() {
            refreshStatus()
            handler.postDelayed(this, 1000)
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_main)
        prefs = Prefs(this)

        panelViewer = findViewById(R.id.panelViewer)
        panelSender = findViewById(R.id.panelSender)
        tabViewer = findViewById(R.id.tabViewer)
        tabSender = findViewById(R.id.tabSender)

        inputDeviceName = findViewById(R.id.inputDeviceName)
        radioWs = findViewById(R.id.radioWs)
        radioMcp = findViewById(R.id.radioMcp)
        inputWsHome = findViewById(R.id.inputWsHome)
        inputWsExt = findViewById(R.id.inputWsExt)
        radioHome = findViewById(R.id.radioHome)
        radioExt = findViewById(R.id.radioExt)
        radioAuto = findViewById(R.id.radioAuto)
        inputMcp = findViewById(R.id.inputMcp)
        inputMcpToken = findViewById(R.id.inputMcpToken)
        inputFps = findViewById(R.id.inputFps)
        inputQuality = findViewById(R.id.inputQuality)
        radioStreamAuto = findViewById(R.id.radioStreamAuto)
        radioStreamH264 = findViewById(R.id.radioStreamH264)
        radioStreamJpeg = findViewById(R.id.radioStreamJpeg)
        inputStreamFps = findViewById(R.id.inputStreamFps)
        inputStreamWidth = findViewById(R.id.inputStreamWidth)
        inputStreamBitrate = findViewById(R.id.inputStreamBitrate)
        inputAlpha = findViewById(R.id.inputAlpha)
        textAlpha = findViewById(R.id.textAlpha)
        textViewerStatus = findViewById(R.id.textViewerStatus)

        textAccStatus = findViewById(R.id.textAccStatus)
        inputPort = findViewById(R.id.inputPort)
        textSenderStatus = findViewById(R.id.textSenderStatus)
        textAddresses = findViewById(R.id.textAddresses)

        findViewById<TextView>(R.id.textHelp).text = helpText()

        tabViewer.setOnClickListener { selectTab(viewer = true) }
        tabSender.setOnClickListener { selectTab(viewer = false) }

        findViewById<Button>(R.id.btnOverlayPermission).setOnClickListener { requestOverlayPermission() }
        findViewById<Button>(R.id.btnStartViewer).setOnClickListener { startViewer() }
        findViewById<Button>(R.id.btnStopViewer).setOnClickListener { stopViewer() }

        findViewById<Button>(R.id.btnAccessibility).setOnClickListener {
            startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS))
        }
        findViewById<Button>(R.id.btnStartSender).setOnClickListener { startSender() }
        findViewById<Button>(R.id.btnStopSender).setOnClickListener { stopSender() }
        findViewById<Button>(R.id.btnProjection).setOnClickListener { requestProjection() }

        // 주소 스위치: 누르면 바로 저장하고, 미니창이 떠 있으면 새 주소로 재연결
        radioHome.setOnClickListener { switchProfile(Prefs.PROFILE_HOME) }
        radioExt.setOnClickListener { switchProfile(Prefs.PROFILE_EXT) }
        radioAuto.setOnClickListener { switchProfile(Prefs.PROFILE_AUTO) }
        radioWs.setOnClickListener { savePrefs() }
        radioMcp.setOnClickListener { savePrefs() }

        // 스트리밍 모드: 고르면 저장. H.264 를 고르면 캡처 동의를 안내한다.
        radioStreamAuto.setOnClickListener { onStreamModeChanged() }
        radioStreamH264.setOnClickListener { onStreamModeChanged() }
        radioStreamJpeg.setOnClickListener { onStreamModeChanged() }

        // 미니창 투명도: 저장 + 떠 있는 창에 실시간 반영
        inputAlpha.setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
            override fun onProgressChanged(bar: SeekBar?, progress: Int, fromUser: Boolean) {
                val percent = progress.coerceIn(Prefs.MIN_ALPHA, Prefs.MAX_ALPHA)
                textAlpha.text = "투명도: $percent%"
                if (bindingAlpha || !fromUser) return
                prefs.overlayAlpha = percent
                pushAlpha(percent)
            }

            override fun onStartTrackingTouch(bar: SeekBar?) {}
            override fun onStopTrackingTouch(bar: SeekBar?) {}
        })

        loadPrefs()
        selectTab(viewer = true)
        askNotificationPermission()
    }

    override fun onResume() {
        super.onResume()
        syncAlpha()
        handler.post(statusTicker)
    }

    override fun onPause() {
        handler.removeCallbacks(statusTicker)
        savePrefs()
        super.onPause()
    }

    // ------------------------------------------------------------ UI

    private fun selectTab(viewer: Boolean) {
        panelViewer.visibility = if (viewer) View.VISIBLE else View.GONE
        panelSender.visibility = if (viewer) View.GONE else View.VISIBLE
        tabViewer.alpha = if (viewer) 1f else 0.55f
        tabSender.alpha = if (viewer) 0.55f else 1f
    }

    private fun loadPrefs() {
        inputDeviceName.setText(prefs.viewerName)
        if (prefs.viewerMode == Prefs.MODE_MCP) radioMcp.isChecked = true else radioWs.isChecked = true
        inputWsHome.setText(prefs.wsHome)
        inputWsExt.setText(prefs.wsExt)
        when (prefs.wsProfile) {
            Prefs.PROFILE_EXT -> radioExt.isChecked = true
            Prefs.PROFILE_AUTO -> radioAuto.isChecked = true
            else -> radioHome.isChecked = true
        }
        inputMcp.setText(prefs.mcpUrl)
        inputMcpToken.setText(prefs.mcpToken)
        inputFps.setText(prefs.fps.toString())
        inputQuality.setText(prefs.quality.toString())
        inputPort.setText(prefs.port.toString())
        when (prefs.streamMode) {
            Prefs.STREAM_H264 -> radioStreamH264.isChecked = true
            Prefs.STREAM_JPEG -> radioStreamJpeg.isChecked = true
            else -> radioStreamAuto.isChecked = true
        }
        inputStreamFps.setText(prefs.streamFps.toString())
        inputStreamWidth.setText(prefs.streamMaxWidth.toString())
        inputStreamBitrate.setText(prefs.streamBitrateKbps.toString())
        syncAlpha()
    }

    /** 설정값(미니창 ◐ 로 바뀐 값 포함)을 슬라이더에 다시 채운다. */
    private fun syncAlpha() {
        val percent = prefs.overlayAlpha
        bindingAlpha = true
        inputAlpha.progress = percent
        textAlpha.text = "투명도: $percent%"
        bindingAlpha = false
    }

    /** 떠 있는 미니창에 투명도를 바로 전달한다. */
    private fun pushAlpha(percent: Int) {
        if (!OverlayService.isRunning) return
        val intent = Intent(this, OverlayService::class.java).apply {
            action = OverlayService.ACTION_UPDATE_ALPHA
            putExtra(OverlayService.EXTRA_ALPHA_PERCENT, percent)
        }
        try {
            startService(intent)
        } catch (e: Exception) {
            // 이미 꺼져 있으면 저장만 해 둔다
        }
    }

    /** 스트리밍 모드 변경 — 저장하고, H.264 를 고르면 화면 캡처 동의를 안내한다. */
    private fun onStreamModeChanged() {
        savePrefs()
        if (prefs.wantsH264 && !SenderService.projectionActive) {
            toast("H.264 로 보내려면 [화면 캡처 허용]을 한 번 눌러 주세요")
        } else if (!prefs.wantsH264) {
            toast("호환 JPEG 모드 — 다음 송신 시작부터 적용 (최대 24fps)")
        }
    }

    /** 🏠/🌍/🔄 스위치: 즉시 저장 + 떠 있는 미니창은 새 주소로 재연결 */
    private fun switchProfile(profile: String) {
        savePrefs()
        prefs.wsProfile = profile
        if (OverlayService.isRunning) {
            val intent = Intent(this, OverlayService::class.java).apply {
                action = OverlayService.ACTION_RESTART
            }
            try {
                startService(intent)
            } catch (e: Exception) {
                // 무시
            }
        }
        toast(
            when (profile) {
                Prefs.PROFILE_HOME -> "🏠 집 주소로 전환"
                Prefs.PROFILE_EXT -> "🌍 외부 주소로 전환"
                else -> "🔄 자동 (집 → 외부)"
            }
        )
    }

    private fun savePrefs() {
        val name = inputDeviceName.text.toString().trim()
        if (name.isNotEmpty()) prefs.viewerName = name
        prefs.viewerMode = if (radioMcp.isChecked) Prefs.MODE_MCP else Prefs.MODE_WS
        prefs.wsHome = inputWsHome.text.toString()
        prefs.wsExt = inputWsExt.text.toString()
        prefs.wsProfile = when {
            radioExt.isChecked -> Prefs.PROFILE_EXT
            radioAuto.isChecked -> Prefs.PROFILE_AUTO
            else -> Prefs.PROFILE_HOME
        }
        prefs.mcpUrl = inputMcp.text.toString()
        prefs.mcpToken = inputMcpToken.text.toString()
        inputFps.text.toString().toIntOrNull()?.let { prefs.fps = it }
        inputQuality.text.toString().toIntOrNull()?.let { prefs.quality = it }
        inputPort.text.toString().toIntOrNull()?.let { prefs.port = it }
        prefs.streamMode = when {
            radioStreamH264.isChecked -> Prefs.STREAM_H264
            radioStreamJpeg.isChecked -> Prefs.STREAM_JPEG
            else -> Prefs.STREAM_AUTO
        }
        inputStreamFps.text.toString().toIntOrNull()?.let { prefs.streamFps = it }
        inputStreamWidth.text.toString().toIntOrNull()?.let { prefs.streamMaxWidth = it }
        inputStreamBitrate.text.toString().toIntOrNull()?.let { prefs.streamBitrateKbps = it }
    }

    private fun refreshStatus() {
        // 뷰어
        val overlayAllowed = Settings.canDrawOverlays(this)
        val viewerRunning = OverlayService.isRunning
        textViewerStatus.text = buildString {
            append(if (overlayAllowed) "'다른 앱 위에 표시' 권한: 허용 ✓" else "'다른 앱 위에 표시' 권한: 필요 (표시 권한 버튼)")
            append(" · 미니창: ")
            append(if (viewerRunning) "떠 있음" else "닫힘")
            append(" · 투명도 ").append(prefs.overlayAlpha).append("%")
            if (prefs.viewerMode == Prefs.MODE_WS) {
                append(" · 프로필: ")
                append(
                    when (prefs.wsProfile) {
                        Prefs.PROFILE_EXT -> "🌍 외부"
                        Prefs.PROFILE_AUTO -> "🔄 자동"
                        else -> "🏠 집"
                    }
                )
            }
            if (viewerRunning) append(" · ").append(OverlayService.lastStatus)
        }

        // 송신기
        val acc = MirrorAccessibilityService.instance
        textAccStatus.text = if (acc != null) {
            "접근성 서비스: 켜짐 ✓ (캡처·터치 사용 가능, Android 11+ 는 팝업 없음)"
        } else {
            "접근성 서비스: 꺼짐 — 아래 버튼으로 켜 주세요"
        }
        val senderRunning = SenderService.isRunning
        textSenderStatus.text = buildString {
            append("상태: ")
            append(if (senderRunning) "송신 중" else SenderService.lastStatus)
            if (senderRunning) {
                append(" · 연결된 메인폰 ").append(SenderService.clientCount).append("대")
                append(" · ").append(SenderService.streamInfo)
                append(" · 캡처 ").append(SenderService.captureSource)
            }
        }
        val port = inputPort.text.toString().toIntOrNull() ?: prefs.port
        val addresses = Net.tailscaleFirst()
        textAddresses.text = if (addresses.isEmpty()) {
            "이 폰의 IP를 찾지 못했어요 (Wi-Fi/Tailscale 연결 확인)"
        } else {
            addresses.joinToString("\n") { "ws://$it:$port" }
        }
    }

    // ------------------------------------------------------------ 동작

    private fun startViewer() {
        savePrefs()
        if (!Settings.canDrawOverlays(this)) {
            toast("'다른 앱 위에 표시' 권한을 먼저 허용해 주세요")
            requestOverlayPermission()
            return
        }
        val profile = prefs.wsProfile
        val addressMissing = if (prefs.viewerMode == Prefs.MODE_MCP) {
            prefs.mcpUrl.isBlank()
        } else when (profile) {
            Prefs.PROFILE_EXT -> prefs.wsExt.isBlank()
            Prefs.PROFILE_AUTO -> prefs.wsHome.isBlank() && prefs.wsExt.isBlank()
            else -> prefs.wsHome.isBlank()
        }
        if (addressMissing) {
            toast(
                when (profile) {
                    Prefs.PROFILE_EXT -> "🌍 외부(Tailscale) 주소를 입력해 주세요"
                    Prefs.PROFILE_AUTO -> "🏠 집 또는 🌍 외부 주소를 하나 이상 입력해 주세요"
                    else -> "🏠 집(WiFi) 주소를 입력해 주세요"
                }
            )
            return
        }
        ContextCompat.startForegroundService(this, Intent(this, OverlayService::class.java))
        toast("미니창을 띄웠어요")
    }

    private fun stopViewer() {
        val intent = Intent(this, OverlayService::class.java).apply {
            action = OverlayService.ACTION_STOP
        }
        try {
            startService(intent)
        } catch (e: Exception) {
            // 이미 꺼져 있음
        }
        toast("미니창을 닫았어요")
    }

    private fun startSender() {
        savePrefs()
        ContextCompat.startForegroundService(
            this,
            Intent(this, SenderService::class.java).apply { action = SenderService.ACTION_START }
        )
        toast("화면 송신을 시작했어요 (포트 ${prefs.port})")
        // H.264(60fps)는 화면 캡처 동의가 필요하다 → 아직 없으면 바로 물어본다.
        if (prefs.wantsH264 && !SenderService.projectionActive) {
            handler.postDelayed({ requestProjection() }, 400)
        }
    }

    private fun stopSender() {
        val intent = Intent(this, SenderService::class.java).apply {
            action = SenderService.ACTION_STOP
        }
        try {
            startService(intent)
        } catch (e: Exception) {
            // 이미 꺼져 있음
        }
        toast("송신을 멈췄어요")
    }

    private fun requestProjection() {
        val manager = getSystemService(MediaProjectionManager::class.java)
        if (manager == null) {
            toast("이 기기에서는 화면 캡처를 쓸 수 없어요")
            return
        }
        projectionLauncher.launch(manager.createScreenCaptureIntent())
    }

    private fun requestOverlayPermission() {
        if (Settings.canDrawOverlays(this)) {
            toast("이미 허용돼 있어요")
            return
        }
        try {
            startActivity(
                Intent(
                    Settings.ACTION_MANAGE_OVERLAY_PERMISSION,
                    Uri.parse("package:$packageName")
                )
            )
        } catch (e: Exception) {
            startActivity(Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION))
        }
    }

    private fun askNotificationPermission() {
        if (Build.VERSION.SDK_INT >= 33) {
            val granted = ContextCompat.checkSelfPermission(
                this,
                Manifest.permission.POST_NOTIFICATIONS
            ) == PackageManager.PERMISSION_GRANTED
            if (!granted) notificationLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
        }
    }

    private fun toast(message: String) {
        Toast.makeText(this, message, Toast.LENGTH_SHORT).show()
    }

    private fun helpText(): String = """
        1) 공기계(송신) 준비
           · 공기계에 이 APK를 설치하고 '공기계(송신)' 탭을 엽니다.
           · [접근성 서비스 켜기] → 목록에서 '피클 미러 화면 송신'을 켭니다. (1회)
           · [화면 캡처 허용 (H.264 고속 스트리밍)]을 누르고 '지금 시작'을 고릅니다. (1회)
             → H.264 하드웨어 인코딩으로 최대 60fps. 허용하지 않으면 예전처럼 JPEG(최대 24fps)로 보냅니다.
           · [송신 시작]을 누릅니다. 화면에 보이는 ws:// 주소를 메인폰에 입력합니다.
           · Tailscale두 폰이 같은 계정으로 연결돼 있어야 합니다.
           · 자동 잠금 해제를 위해 공기계 화면 잠금 방식은 '없음' 또는 '드래그(밀어서 잠금 해제)'로 두세요.
             (PIN·패턴·생체인식은 보안상 앱이 풀 수 없고, 잠금 화면 스와이프까지만 도와줍니다)

        2) 메인폰(보기) 준비
           · 메인폰에 같은 APK를 설치하고 '메인폰(보기)' 탭을 엽니다.
           · [표시 권한]으로 '다른 앱 위에 표시'를 허용합니다.
           · 🏠 집(WiFi) 주소와 🌍 외부(Tailscale) 주소를 각각 넣어 두고,
             🏠 집 / 🌍 외부 / 🔄 자동 중 하나를 고릅니다. (앱을 꺼도 계속 저장됨)
           · 🔄 자동은 집 주소로 먼저 붙고, 2.5초 안에 안 되면 외부 주소로 넘어갑니다.
           · H.264 화면은 TextureView 로 그려 투명도·둥근 모서리가 그대로 유지되고,
             탭 좌표도 레터박스 여백을 빼고 정확히 전달됩니다.
           · [🏠 집] / [🌍 외부] 스위치를 누르면 열려 있는 미니창이 바로 재연결됩니다.

        3) 미니창 조작
           · 타이틀 바를 끌어서 위치 이동, ⤢ 로 크게/작게, ✕ 로 닫기.
           · 창 안을 탭하면 공기계에 탭, 끌면 스와이프가 전달됩니다.
           · 하단 ◀ ● ■ 는 뒤로/홈/최근앱, ⌨ 는 텍스트 보내기, ☀ 는 공기계 깨우기, ◐ 는 투명도 순환(100→75→50→35%), ▾ 는 접기.
           · 타이틀 바 왼쪽 🏠/🌍 배지를 탭하면 집/외부/자동 프로필을 순서대로 바꾸며 재연결합니다.
           · 연결하면 공기계가 자동으로 켜지고 잠금 해제를 시도합니다.
             메인폰 연결이 끊기면 공기계는 다시 화면이 꺼져 쉴 수 있습니다.

        ※ 연결 방식
           · WebSocket + H.264: 공기계 앱이 직접 서버를 열고 MediaCodec 하드웨어 인코더로
             30~60fps 실시간 (0.2.0 권장). 스트리밍 모드는 '자동 / H.264 전용 / 호환 JPEG' 중 선택.
           · WebSocket + JPEG(호환): 예전 방식. 5~15fps, 접근성 캡처일 때는 더 느립니다.
           · HTTP MCP: android-remote-control-mcp 같은 MCP 서버 주소를 넣어 폴링 (1~3fps).
             주소 예: http://100.64.0.5:8080/mcp , 토큰이 있으면 함께 입력.

        ※ 외부에서 화면 깨우기 (HTTP)
           · 공기계 '송신 중' 상태에서 같은 주소로 아래처럼 부르면 화면을 켜고 잠금을 풀어 봅니다.
             curl http://192.168.x.x:8765/wake       → {"ok":true,"msg":"woken"}
             curl http://192.168.x.x:8765/health     → {"ok":true,"listening":true,"clients":0}
           · 깨운 뒤 약 15초 화면을 유지했다가 자동으로 풀립니다(잠금 방식이 '없음/스와이프'일 때).

        ※ 참고
           · Android 11 이상이면 접근성 캡처로 팝업 없이 동작합니다.
           · Android 10 이하는 'MediaProjection 화면 캡처 허용'을 함께 켜야 화면이 보입니다
             (터치 제어는 어느 경우든 접근성 서비스가 필요).
    """.trimIndent()
}
