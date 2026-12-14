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
    private lateinit var inputWs: EditText
    private lateinit var inputMcp: EditText
    private lateinit var inputMcpToken: EditText
    private lateinit var inputFps: EditText
    private lateinit var inputQuality: EditText
    private lateinit var textViewerStatus: TextView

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
            toast("화면 캡처를 허용했어요 (예비 캡처)")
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
        inputWs = findViewById(R.id.inputWs)
        inputMcp = findViewById(R.id.inputMcp)
        inputMcpToken = findViewById(R.id.inputMcpToken)
        inputFps = findViewById(R.id.inputFps)
        inputQuality = findViewById(R.id.inputQuality)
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

        loadPrefs()
        selectTab(viewer = true)
        askNotificationPermission()
    }

    override fun onResume() {
        super.onResume()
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
        inputWs.setText(prefs.wsAddress)
        inputMcp.setText(prefs.mcpUrl)
        inputMcpToken.setText(prefs.mcpToken)
        inputFps.setText(prefs.fps.toString())
        inputQuality.setText(prefs.quality.toString())
        inputPort.setText(prefs.port.toString())
    }

    private fun savePrefs() {
        val name = inputDeviceName.text.toString().trim()
        if (name.isNotEmpty()) prefs.viewerName = name
        prefs.viewerMode = if (radioMcp.isChecked) Prefs.MODE_MCP else Prefs.MODE_WS
        prefs.wsAddress = inputWs.text.toString()
        prefs.mcpUrl = inputMcp.text.toString()
        prefs.mcpToken = inputMcpToken.text.toString()
        inputFps.text.toString().toIntOrNull()?.let { prefs.fps = it }
        inputQuality.text.toString().toIntOrNull()?.let { prefs.quality = it }
        inputPort.text.toString().toIntOrNull()?.let { prefs.port = it }
    }

    private fun refreshStatus() {
        // 뷰어
        val overlayAllowed = Settings.canDrawOverlays(this)
        val viewerRunning = OverlayService.isRunning
        textViewerStatus.text = buildString {
            append(if (overlayAllowed) "'다른 앱 위에 표시' 권한: 허용 ✓" else "'다른 앱 위에 표시' 권한: 필요 (표시 권한 버튼)")
            append(" · 미니창: ")
            append(if (viewerRunning) "떠 있음" else "닫힘")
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
        val addressMissing = if (prefs.viewerMode == Prefs.MODE_MCP) {
            prefs.mcpUrl.isBlank()
        } else {
            prefs.wsAddress.isBlank()
        }
        if (addressMissing) {
            toast(if (prefs.viewerMode == Prefs.MODE_MCP) "MCP 주소를 입력해 주세요" else "WebSocket 주소를 입력해 주세요")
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
           · [송신 시작]을 누릅니다. 화면에 보이는 ws:// 주소를 메인폰에 입력합니다.
           · Tailscale두 폰이 같은 계정으로 연결돼 있어야 합니다.
           · 자동 잠금 해제를 위해 공기계 화면 잠금 방식은 '없음' 또는 '드래그(밀어서 잠금 해제)'로 두세요.
             (PIN·패턴·생체인식은 보안상 앱이 풀 수 없고, 잠금 화면 스와이프까지만 도와줍니다)

        2) 메인폰(보기) 준비
           · 메인폰에 같은 APK를 설치하고 '메인폰(보기)' 탭을 엽니다.
           · [표시 권한]으로 '다른 앱 위에 표시'를 허용합니다.
           · 공기계 주소(예: 100.64.0.5:8765)를 넣고 [미니창 띄우기]를 누릅니다.

        3) 미니창 조작
           · 타이틀 바를 끌어서 위치 이동, ⤢ 로 크게/작게, ✕ 로 닫기.
           · 창 안을 탭하면 공기계에 탭, 끌면 스와이프가 전달됩니다.
           · 하단 ◀ ● ■ 는 뒤로/홈/최근앱, ⌨ 는 텍스트 보내기, ☀ 는 공기계 깨우기, ▾ 는 접기.
           · 연결하면 공기계가 자동으로 켜지고 잠금 해제를 시도합니다.
             메인폰 연결이 끊기면 공기계는 다시 화면이 꺼져 쉴 수 있습니다.

        ※ 연결 방식
           · WebSocket: 공기계 앱이 직접 서버를 열어 5~15fps 실시간 (권장).
           · HTTP MCP: android-remote-control-mcp 같은 MCP 서버 주소를 넣어 폴링 (1~3fps).
             주소 예: http://100.64.0.5:8080/mcp , 토큰이 있으면 함께 입력.

        ※ 참고
           · Android 11 이상이면 접근성 캡처로 팝업 없이 동작합니다.
           · Android 10 이하는 'MediaProjection 화면 캡처 허용'을 함께 켜야 화면이 보입니다
             (터치 제어는 어느 경우든 접근성 서비스가 필요).
    """.trimIndent()
}
