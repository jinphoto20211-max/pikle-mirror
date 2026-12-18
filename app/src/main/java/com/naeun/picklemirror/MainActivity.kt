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
import android.os.PowerManager
import android.os.SystemClock
import android.provider.Settings
import android.view.Gravity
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
import com.naeun.picklemirror.shizuku.ChannelEndpoint
import com.naeun.picklemirror.shizuku.ShizukuBridge
import com.naeun.picklemirror.shizuku.ShizukuStatus
import com.naeun.picklemirror.shizuku.VirtualDisplayInfo
import com.naeun.picklemirror.shizuku.VirtualDisplayService
import com.naeun.picklemirror.shizuku.VirtualDisplaySpec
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

    // ---- v0.2.2 권한 체크리스트 카드 ----
    private lateinit var textChecklistSummary: TextView
    private lateinit var textCheckAccessibility: TextView
    private lateinit var btnFixAccessibility: TextView
    private lateinit var textCheckOverlay: TextView
    private lateinit var btnFixOverlay: TextView
    private lateinit var textCheckBattery: TextView
    private lateinit var btnFixBattery: TextView
    private lateinit var textCheckProjection: TextView
    private lateinit var btnFixProjection: TextView

    // ---- v0.2.2 다중 기기 프로필 ----
    private lateinit var profileChips: LinearLayout

    // ---- v0.2.3 빠른 상태 · 원터치 종료 · 접이식 섹션 ----
    private lateinit var textQuickStatus: TextView
    private lateinit var btnQuickViewer: TextView
    private lateinit var btnQuickSender: TextView
    private lateinit var checklistHeader: View
    private lateinit var checklistBody: View
    private lateinit var btnToggleViewerAdvanced: TextView
    private lateinit var viewerAdvanced: View
    private lateinit var btnToggleSenderAdvanced: TextView
    private lateinit var senderAdvanced: View
    private lateinit var btnToggleHelp: TextView
    private lateinit var helpBody: View
    private lateinit var btnSenderRotate: TextView

    // ---- v0.3.0-poc: Shizuku 가상화면 PoC ----
    private lateinit var vdHeader: TextView
    private lateinit var vdBody: View
    private lateinit var textVdShizukuStatus: TextView
    private lateinit var btnVdShizukuPermission: TextView
    private lateinit var btnVdShizukuReconnect: TextView
    private lateinit var inputVdWidth: EditText
    private lateinit var inputVdHeight: EditText
    private lateinit var inputVdPackage: EditText
    private lateinit var btnVdCreate: TextView
    private lateinit var btnVdApiStop: TextView
    private lateinit var vdListContainer: LinearLayout
    private lateinit var textVdApiStatus: TextView
    private lateinit var textVdAddresses: TextView
    private lateinit var radioChannelMain: RadioButton
    private lateinit var radioChannelVd1: RadioButton
    private lateinit var radioChannelVd2: RadioButton
    private var lastVdSignature: String = "__init__"
    private val shizukuListener: () -> Unit = { handler.post { refreshVdUi() } }

    /** 체크리스트 강제 펼침 여부(모두 허용일 때만 의미 있음) */
    private var checklistUserExpanded = false
    /** 직전 틱의 "모두 허용" 상태 — 미허용→허용으로 바뀔 때 자동 접기/펼치기 판단에 쓴다 */
    private var lastAllGranted: Boolean? = null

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

        textChecklistSummary = findViewById(R.id.textChecklistSummary)
        textCheckAccessibility = findViewById(R.id.textCheckAccessibility)
        btnFixAccessibility = findViewById(R.id.btnFixAccessibility)
        textCheckOverlay = findViewById(R.id.textCheckOverlay)
        btnFixOverlay = findViewById(R.id.btnFixOverlay)
        textCheckBattery = findViewById(R.id.textCheckBattery)
        btnFixBattery = findViewById(R.id.btnFixBattery)
        textCheckProjection = findViewById(R.id.textCheckProjection)
        btnFixProjection = findViewById(R.id.btnFixProjection)
        profileChips = findViewById(R.id.profileChips)

        // v0.2.3: 첫 화면 빠른 상태 · 원터치 켜기/끄기 · 접이식 섹션
        textQuickStatus = findViewById(R.id.textQuickStatus)
        btnQuickViewer = findViewById(R.id.btnQuickViewer)
        btnQuickSender = findViewById(R.id.btnQuickSender)
        checklistHeader = findViewById(R.id.checklistHeader)
        checklistBody = findViewById(R.id.checklistBody)
        btnToggleViewerAdvanced = findViewById(R.id.btnToggleViewerAdvanced)
        viewerAdvanced = findViewById(R.id.viewerAdvanced)
        btnToggleSenderAdvanced = findViewById(R.id.btnToggleSenderAdvanced)
        senderAdvanced = findViewById(R.id.senderAdvanced)
        btnToggleHelp = findViewById(R.id.btnToggleHelp)
        helpBody = findViewById(R.id.helpBody)
        btnSenderRotate = findViewById(R.id.btnSenderRotate)

        // v0.3.0-poc: Shizuku 가상화면 PoC
        vdHeader = findViewById(R.id.vdHeader)
        vdBody = findViewById(R.id.vdBody)
        textVdShizukuStatus = findViewById(R.id.textVdShizukuStatus)
        btnVdShizukuPermission = findViewById(R.id.btnVdShizukuPermission)
        btnVdShizukuReconnect = findViewById(R.id.btnVdShizukuReconnect)
        inputVdWidth = findViewById(R.id.inputVdWidth)
        inputVdHeight = findViewById(R.id.inputVdHeight)
        inputVdPackage = findViewById(R.id.inputVdPackage)
        btnVdCreate = findViewById(R.id.btnVdCreate)
        btnVdApiStop = findViewById(R.id.btnVdApiStop)
        vdListContainer = findViewById(R.id.vdListContainer)
        textVdApiStatus = findViewById(R.id.textVdApiStatus)
        textVdAddresses = findViewById(R.id.textVdAddresses)
        radioChannelMain = findViewById(R.id.radioChannelMain)
        radioChannelVd1 = findViewById(R.id.radioChannelVd1)
        radioChannelVd2 = findViewById(R.id.radioChannelVd2)

        findViewById<TextView>(R.id.textHelp).text = helpText()

        tabViewer.setOnClickListener { selectTab(viewer = true) }
        tabSender.setOnClickListener { selectTab(viewer = false) }

        // v0.2.3: 빠른 토글 — 떠 있으면 빨간 끄기/중지, 아니면 바로 켜기
        btnQuickViewer.setOnClickListener {
            if (OverlayService.isRunning) stopViewer() else startViewer()
        }
        btnQuickSender.setOnClickListener {
            if (SenderService.isRunning) stopSender() else startSender()
        }
        checklistHeader.setOnClickListener { toggleChecklist() }
        btnToggleViewerAdvanced.setOnClickListener {
            toggleSection(
                viewerAdvanced,
                btnToggleViewerAdvanced,
                "고급 설정 (주소 입력 · 연결 방식 · 투명도)"
            )
        }
        btnToggleSenderAdvanced.setOnClickListener {
            toggleSection(
                senderAdvanced,
                btnToggleSenderAdvanced,
                "고급 설정 (스트리밍 모드 · FPS · 해상도 · 포트)"
            )
        }
        btnToggleHelp.setOnClickListener {
            toggleSection(helpBody, btnToggleHelp, "사용법 보기")
        }
        btnSenderRotate.setOnClickListener { cycleSenderRotation() }

        // v0.3.0-poc: 가상화면 PoC 카드
        vdHeader.setOnClickListener {
            toggleSection(vdBody, vdHeader, "🧪 가상화면 PoC (Shizuku)")
        }
        btnVdShizukuPermission.setOnClickListener { onShizukuActionClick() }
        btnVdShizukuReconnect.setOnClickListener {
            ShizukuBridge.refresh()
            val snap = ShizukuBridge.snapshot()
            toast(ShizukuStatus.shortStatus(snap))
        }
        btnVdCreate.setOnClickListener { sendVdAction(VirtualDisplayService.ACTION_CREATE) }
        btnVdApiStop.setOnClickListener { sendVdAction(VirtualDisplayService.ACTION_STOP) }
        radioChannelMain.setOnClickListener { switchViewerChannel(Prefs.CHANNEL_MAIN) }
        radioChannelVd1.setOnClickListener { switchViewerChannel(Prefs.CHANNEL_VD1) }
        radioChannelVd2.setOnClickListener { switchViewerChannel(Prefs.CHANNEL_VD2) }
        ShizukuBridge.init(this)
        ShizukuBridge.addListener(shizukuListener)

        findViewById<Button>(R.id.btnOverlayPermission).setOnClickListener { requestOverlayPermission() }
        findViewById<Button>(R.id.btnStartViewer).setOnClickListener { startViewer() }
        findViewById<Button>(R.id.btnStopViewer).setOnClickListener { stopViewer() }

        findViewById<Button>(R.id.btnAccessibility).setOnClickListener { openAccessibilitySettings() }
        findViewById<Button>(R.id.btnStartSender).setOnClickListener { startSender() }
        findViewById<Button>(R.id.btnStopSender).setOnClickListener { stopSender() }
        findViewById<Button>(R.id.btnProjection).setOnClickListener { requestProjection() }

        // v0.2.2: 권한 체크리스트 — 꺼진 항목은 버튼 한 번으로 해당 설정으로 이동/재요청
        btnFixAccessibility.setOnClickListener { openAccessibilitySettings() }
        btnFixOverlay.setOnClickListener { requestOverlayPermission() }
        btnFixBattery.setOnClickListener { requestIgnoreBatteryOptimization() }
        btnFixProjection.setOnClickListener { requestProjection() }

        // v0.2.2: 다중 기기 프로필
        findViewById<TextView>(R.id.btnAddProfile).setOnClickListener { addDeviceProfile() }
        findViewById<TextView>(R.id.btnDeleteProfile).setOnClickListener { deleteActiveDeviceProfile() }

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
        refreshChecklist()
        renderProfileChips()
        renderSenderRotation()
        ShizukuBridge.refresh()
        refreshVdUi()
        // 시스템 설정 변경이 허용됐으면 고정해 둔 회전을 다시 적용한다
        if (prefs.senderRotation != SenderRotation.AUTO && canWriteSystemSettings()) {
            applySenderRotation(quiet = true)
        }
        handler.post(statusTicker)
    }

    override fun onPause() {
        handler.removeCallbacks(statusTicker)
        savePrefs()
        super.onPause()
    }

    override fun onDestroy() {
        ShizukuBridge.removeListener(shizukuListener)
        super.onDestroy()
    }

    // ------------------------------------------------------------ UI

    private fun selectTab(viewer: Boolean) {
        panelViewer.visibility = if (viewer) View.VISIBLE else View.GONE
        panelSender.visibility = if (viewer) View.GONE else View.VISIBLE
        tabViewer.alpha = if (viewer) 1f else 0.55f
        tabSender.alpha = if (viewer) 0.55f else 1f
    }

    // ------------------------------------------------------------ v0.2.3 접이식 섹션 · 체크리스트 접기

    /** 접이식 섹션 본문을 열고 닫으며 버튼 화살표(▾/▴)를 바꾼다. */
    private fun toggleSection(body: View, button: TextView, base: String) {
        val show = body.visibility != View.VISIBLE
        body.visibility = if (show) View.VISIBLE else View.GONE
        button.text = base + if (show) " ▴" else " ▾"
    }

    /** 권한 체크리스트 헤더 탭: 모두 허용일 때만 펼치기/접기 토글. */
    private fun toggleChecklist() {
        val all = lastAllGranted ?: false
        if (!all) {
            toast("남은 권한을 모두 허용하면 한 줄로 접힙니다")
            return
        }
        checklistUserExpanded = !checklistUserExpanded
        refreshChecklist()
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
        // v0.3.0-poc: 가상화면 PoC 설정
        inputVdWidth.setText(prefs.vdWidth.toString())
        inputVdHeight.setText(prefs.vdHeight.toString())
        inputVdPackage.setText(prefs.vdPackage)
        when (prefs.viewerChannel) {
            Prefs.CHANNEL_VD1 -> radioChannelVd1.isChecked = true
            Prefs.CHANNEL_VD2 -> radioChannelVd2.isChecked = true
            else -> radioChannelMain.isChecked = true
        }
        syncAlpha()
        renderProfileChips()
    }

    // ------------------------------------------------------------ v0.2.2 다중 기기 프로필

    /** 저장된 공기계 프로필을 칩으로 그린다. 탭하면 그 기기로 전환. */
    private fun renderProfileChips() {
        val list = prefs.deviceProfiles()
        val active = DeviceProfiles.pickActive(list, prefs.activeDeviceId)?.id
        profileChips.removeAllViews()
        val density = resources.displayMetrics.density
        for (p in list) {
            val selected = p.id == active
            val chip = TextView(this).apply {
                text = if (selected) "● ${p.name}" else p.name
                textSize = 12f
                setTextColor(
                    ContextCompat.getColor(
                        this@MainActivity,
                        if (selected) R.color.accent else R.color.text
                    )
                )
                setBackgroundResource(if (selected) R.drawable.bg_chip_selected else R.drawable.bg_chip)
                gravity = Gravity.CENTER
                setPadding(
                    (12 * density).toInt(),
                    (7 * density).toInt(),
                    (12 * density).toInt(),
                    (7 * density).toInt()
                )
                isClickable = true
                isFocusable = true
                setOnClickListener { switchDeviceProfile(p.id) }
            }
            val lp = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            )
            lp.marginEnd = (6 * density).toInt()
            chip.layoutParams = lp
            profileChips.addView(chip)
        }
    }

    /** 기기 프로필 전환 — 이름·주소를 불러오고 떠 있는 미니창을 새 기기로 재연결 */
    private fun switchDeviceProfile(id: String) {
        if (id == prefs.activeDeviceId) {
            toast("이미 '${prefs.viewerName}' 기기를 쓰고 있어요")
            return
        }
        savePrefs()
        if (!prefs.switchDeviceProfile(id)) return
        loadPrefs()
        restartOverlayIfRunning()
        toast("📱 '${prefs.viewerName}' 기기로 전환")
    }

    private fun addDeviceProfile() {
        savePrefs()
        val profile = prefs.addDeviceProfile("")
        if (profile == null) {
            toast("기기는 최대 ${DeviceProfiles.MAX_PROFILES}대까지 저장할 수 있어요")
            return
        }
        loadPrefs()
        restartOverlayIfRunning()
        toast("새 기기 '${profile.name}' 추가 — 이름과 주소를 입력해 주세요")
    }

    private fun deleteActiveDeviceProfile() {
        val name = prefs.viewerName
        if (!prefs.removeDeviceProfile(prefs.activeDeviceId)) {
            toast("마지막 기기는 삭제할 수 없어요")
            return
        }
        loadPrefs()
        restartOverlayIfRunning()
        toast("'$name' 기기를 삭제했어요")
    }

    /** 떠 있는 미니창이 있으면 새 설정(기기·주소)으로 재연결 */
    private fun restartOverlayIfRunning() {
        if (!OverlayService.isRunning) return
        try {
            startService(
                Intent(this, OverlayService::class.java).apply {
                    action = OverlayService.ACTION_RESTART
                }
            )
        } catch (e: Exception) {
            // 무시
        }
    }

    // ------------------------------------------------------------ v0.2.2 권한 체크리스트

    /** 네 가지 권한 상태를 읽어 카드에 반영한다. 1초 틱·onResume 마다 불린다. */
    private fun refreshChecklist() {
        val batteryFree = try {
            getSystemService(PowerManager::class.java)?.isIgnoringBatteryOptimizations(packageName)
                ?: false
        } catch (e: Exception) {
            false
        }
        val accSetting = try {
            Settings.Secure.getString(
                contentResolver,
                Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES
            )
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
        val projectionConsent = SenderService.projectionActive

        val items = PermissionStatus.checklist(
            accessibility = accEnabled,
            overlay = overlayAllowed,
            batteryUnrestricted = batteryFree,
            projectionConsent = projectionConsent
        )
        // v0.2.3: 4개 모두 허용이면 한 줄 요약으로 자동 접기, 미허용 항목이 있으면 항상 펼침
        val all = PermissionStatus.allGranted(items)
        if (lastAllGranted != all) {
            lastAllGranted = all
            checklistUserExpanded = false
        }
        val expanded = PermissionStatus.isExpanded(all, checklistUserExpanded)
        checklistBody.visibility = if (expanded) View.VISIBLE else View.GONE
        textChecklistSummary.text = PermissionStatus.headerText(items, expanded)
        textChecklistSummary.setTextColor(
            ContextCompat.getColor(this, if (all) R.color.ok else R.color.accent)
        )
        for (item in items) {
            when (item.key) {
                PermissionStatus.KEY_ACCESSIBILITY ->
                    renderCheckRow(textCheckAccessibility, btnFixAccessibility, item, "켜기")
                PermissionStatus.KEY_OVERLAY ->
                    renderCheckRow(textCheckOverlay, btnFixOverlay, item, "허용")
                PermissionStatus.KEY_BATTERY ->
                    renderCheckRow(textCheckBattery, btnFixBattery, item, "제외")
                PermissionStatus.KEY_PROJECTION ->
                    renderCheckRow(textCheckProjection, btnFixProjection, item, "동의")
            }
        }
    }

    private fun renderCheckRow(
        status: TextView,
        action: TextView,
        item: PermissionStatus.Item,
        actionWhenOff: String
    ) {
        status.text = (if (item.granted) "✓ " else "○ ") + item.label
        status.setTextColor(
            ContextCompat.getColor(this, if (item.granted) R.color.ok else R.color.text_dim)
        )
        action.text = if (item.granted) "설정" else actionWhenOff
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
        restartOverlayIfRunning()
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
        // v0.3.0-poc: 가상화면 PoC 설정 저장
        inputVdWidth.text.toString().toIntOrNull()?.let { prefs.vdWidth = it }
        inputVdHeight.text.toString().toIntOrNull()?.let { prefs.vdHeight = it }
        inputVdPackage.text.toString().trim().takeIf { it.isNotEmpty() }?.let { prefs.vdPackage = it }
        prefs.viewerChannel = when {
            radioChannelVd1.isChecked -> Prefs.CHANNEL_VD1
            radioChannelVd2.isChecked -> Prefs.CHANNEL_VD2
            else -> Prefs.CHANNEL_MAIN
        }
        // 지금 편집 중인 이름·주소를 활성 기기 프로필에 함께 저장
        prefs.syncActiveDeviceProfile()
    }

    private fun refreshStatus() {
        // 뷰어 · 송신기 공통 상태
        val overlayAllowed = Settings.canDrawOverlays(this)
        val viewerRunning = OverlayService.isRunning
        val senderRunning = SenderService.isRunning

        // v0.2.3: 첫 화면 빠른 상태 · 빨간 끄기/중지 버튼
        applyQuickButton(btnQuickViewer, Controls.viewerToggle(viewerRunning))
        applyQuickButton(btnQuickSender, Controls.senderToggle(senderRunning))
        textQuickStatus.text = Controls.quickStatus(
            viewerRunning = viewerRunning,
            senderRunning = senderRunning,
            profile = prefs.wsProfile,
            alphaPercent = prefs.overlayAlpha
        )

        textViewerStatus.text = when {
            !overlayAllowed -> "'다른 앱 위에 표시' 권한이 필요해요 — [표시 권한]을 누르세요"
            viewerRunning -> "미니창 떠 있음 · ${OverlayService.lastStatus}"
            else -> "미니창 닫힘 · [▶ 미니창 띄우기]를 누르면 바로 표시"
        }

        // 송신기
        val acc = MirrorAccessibilityService.instance
        textAccStatus.text = if (acc != null) {
            "접근성 서비스: 켜짐 ✓ (캡처·터치 사용 가능, Android 11+ 는 팝업 없음)"
        } else {
            "접근성 서비스: 꺼짐 — 아래 버튼으로 켜 주세요"
        }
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

        // 권한 체크리스트도 같이 갱신 (설정 화면에서 돌아오면 바로 반영)
        refreshChecklist()
        refreshVdUi()
    }

    // ------------------------------------------------------------ v0.3.0-poc 가상화면 PoC UI

    /** Shizuku 상태 버튼: 다음 행동에 맞춰 안내·권한 요청·앱 열기 */
    private fun onShizukuActionClick() {
        val snap = ShizukuBridge.snapshot()
        when (ShizukuStatus.nextAction(snap)) {
            ShizukuStatus.NextAction.INSTALL_SHIZUKU -> {
                toast("Shizuku 앱을 먼저 설치해 주세요 (Play 스토어 또는 github.com/RikkaApps/Shizuku releases)")
            }
            ShizukuStatus.NextAction.START_SHIZUKU -> {
                toast("Shizuku 앱을 열어 '시작'을 누른 뒤 이 화면으로 돌아와 주세요")
                try {
                    packageManager.getLaunchIntentForPackage(ShizukuStatus.MANAGER_PACKAGE)
                        ?.let { startActivity(it) }
                } catch (e: Exception) {
                    // 무시
                }
            }
            ShizukuStatus.NextAction.REQUEST_PERMISSION -> {
                if (!ShizukuBridge.requestPermission()) {
                    toast("Shizuku 서비스가 아직 준비되지 않았어요 — Shizuku 앱을 먼저 실행해 주세요")
                } else {
                    toast("Shizuku 권한 허용 창을 띄웠어요")
                }
            }
            ShizukuStatus.NextAction.CONNECT_SERVICE -> {
                ShizukuBridge.ensureBound()
                toast("Shizuku UserService 연결 중…")
            }
            ShizukuStatus.NextAction.READY -> {
                toast("Shizuku 준비 완료 · shell UID ${if (snap.uid > 0) snap.uid else ShizukuStatus.SHELL_UID}")
            }
        }
    }

    /** 뷰어 화면 채널 전환 — 떠 있는 미니창은 새 채널 포트로 바로 재연결 */
    private fun switchViewerChannel(channel: String) {
        prefs.viewerChannel = channel
        restartOverlayIfRunning()
        toast("뷰어 화면 채널: ${ChannelEndpoint.label(channel)}")
    }

    private var vdRetryCount = 0

    /** 가상화면 서비스로 명령 전달 */
    private fun sendVdAction(action: String, displayId: Int = 0, pkg: String? = null) {
        if (action == VirtualDisplayService.ACTION_LAUNCH && pkg.isNullOrBlank()) {
            toast("실행할 패키지명을 입력해 주세요 (예: com.android.settings)")
            return
        }
        // Shizuku 권한은 있는데 UserService 연결이 아직 안 된 순간이면 잠시 뒤 한 번 더 시도한다.
        if (action == VirtualDisplayService.ACTION_CREATE || action == VirtualDisplayService.ACTION_STREAM_START) {
            val snap = ShizukuBridge.snapshot()
            if (!ShizukuStatus.isReady(snap) && snap.binderAlive && snap.permissionGranted && vdRetryCount < 2) {
                vdRetryCount += 1
                ShizukuBridge.refresh()
                handler.postDelayed({ sendVdAction(action, displayId, pkg) }, 1200)
                return
            }
        }
        vdRetryCount = 0
        val intent = Intent(this, VirtualDisplayService::class.java).apply {
            this.action = action
            putExtra(VirtualDisplayService.EXTRA_DISPLAY_ID, displayId)
            if (pkg != null) putExtra(VirtualDisplayService.EXTRA_PACKAGE, pkg.trim())
            putExtra(VirtualDisplayService.EXTRA_WIDTH, inputVdWidth.text.toString().toIntOrNull() ?: VirtualDisplaySpec.DEFAULT_WIDTH)
            putExtra(VirtualDisplayService.EXTRA_HEIGHT, inputVdHeight.text.toString().toIntOrNull() ?: VirtualDisplaySpec.DEFAULT_HEIGHT)
            putExtra(VirtualDisplayService.EXTRA_DPI, resources.displayMetrics.densityDpi)
        }
        try {
            if (action == VirtualDisplayService.ACTION_STREAM_STOP ||
                action == VirtualDisplayService.ACTION_RELEASE ||
                action == VirtualDisplayService.ACTION_STOP
            ) {
                startService(intent)
            } else {
                ContextCompat.startForegroundService(this, intent)
            }
        } catch (e: Exception) {
            toast("가상화면 명령 실패: ${e.message}")
        }
        handler.postDelayed({ refreshVdUi() }, 400)
        handler.postDelayed({ refreshVdUi() }, 1500)
    }

    /** Shizuku 상태·가상화면 목록·주소를 갱신한다. 1초 틱과 Shizuku 리스너에서 불린다. */
    private fun refreshVdUi() {
        if (!::textVdShizukuStatus.isInitialized) return
        val snap = ShizukuBridge.snapshot()
        val ready = ShizukuStatus.isReady(snap)
        textVdShizukuStatus.text = ShizukuStatus.shortStatus(snap) +
            (snap.lastError?.takeIf { it.isNotBlank() }?.let { " · $it" } ?: "")
        textVdShizukuStatus.setTextColor(
            ContextCompat.getColor(this, if (ready) R.color.ok else R.color.accent)
        )
        btnVdShizukuPermission.text = ShizukuStatus.actionButtonText(snap)

        val displays = VirtualDisplayService.snapshotDisplays()
        val running = VirtualDisplayService.isRunning
        val port = prefs.vdPort
        textVdApiStatus.text = if (running) {
            "가상화면 API ● 실행 중 · 포트 $port · 가상화면 ${displays.size}/${VirtualDisplaySpec.MAX_DISPLAYS}" +
                (VirtualDisplayService.lastError?.takeIf { it.isNotBlank() }?.let { " · $it" } ?: "")
        } else {
            "가상화면 API ○ 꺼짐 — [＋ 가상화면 생성]을 누르면 켜져요"
        }
        textVdApiStatus.setTextColor(
            ContextCompat.getColor(this, if (running) R.color.ok else R.color.text_dim)
        )

        val addrs = Net.tailscaleFirst()
        textVdAddresses.text = if (addrs.isEmpty()) {
            "이 폰의 IP를 찾지 못했어요 (Wi-Fi/Tailscale 확인)"
        } else {
            buildString {
                append("API: ")
                append(addrs.joinToString(", ") { "http://$it:$port" })
                for (slot in 1..VirtualDisplaySpec.MAX_DISPLAYS) {
                    append("\n가상화면 $slot 스트림: ")
                    append(addrs.joinToString(", ") { "ws://$it:${VirtualDisplaySpec.slotPort(port, slot)}" })
                }
            }
        }

        val sig = displays.joinToString("|") {
            "${it.displayId}:${it.slot}:${it.streaming}:${it.clients}:${it.width}x${it.height}"
        } + "@" + VirtualDisplayService.lastStatus
        if (sig != lastVdSignature) {
            lastVdSignature = sig
            renderVdRows(displays)
        }
    }

    /** 활성 가상화면 목록을 행마다 [스트림 시작/중지] [앱 실행] [해제] 버튼과 함께 그린다. */
    private fun renderVdRows(displays: List<VirtualDisplayInfo>) {
        vdListContainer.removeAllViews()
        val density = resources.displayMetrics.density
        if (displays.isEmpty()) {
            val tv = TextView(this).apply {
                text = "활성 가상화면 없음 — [＋ 가상화면 생성] (최대 ${VirtualDisplaySpec.MAX_DISPLAYS}개 · displayId 2, 3…)"
                textSize = 11f
                setTextColor(ContextCompat.getColor(this@MainActivity, R.color.text_dim))
                setPadding(0, (6 * density).toInt(), 0, 0)
            }
            vdListContainer.addView(tv)
            return
        }
        for (d in displays) {
            val box = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                setPadding(0, (8 * density).toInt(), 0, 0)
            }
            val title = TextView(this).apply {
                text = "가상화면 ${d.slot} · displayId #${d.displayId} · ${d.width}x${d.height} (${d.dpi}dpi)" +
                    (if (d.streaming) "\n● 스트리밍 중 · ${d.streamInfo} · 뷰어 ${d.clients}대 · ws://<IP>:${d.port}" else "\n○ 스트리밍 중지 · ws://<IP>:${d.port}") +
                    (VirtualDisplayService.lastStatus.takeIf { it.contains("#${d.displayId}") }?.let { "\n$it" } ?: "")
                textSize = 11f
                setTextColor(ContextCompat.getColor(this@MainActivity, if (d.streaming) R.color.ok else R.color.text_dim))
            }
            box.addView(title)
            val row = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                layoutParams = LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT
                ).apply { topMargin = (4 * density).toInt() }
            }
            row.addView(vdRowButton(if (d.streaming) "■ 스트림 중지" else "▶ 스트림 시작", danger = d.streaming) {
                sendVdAction(
                    if (d.streaming) VirtualDisplayService.ACTION_STREAM_STOP else VirtualDisplayService.ACTION_STREAM_START,
                    d.displayId
                )
            })
            row.addView(vdRowButton("▶ 앱 실행", danger = false) {
                sendVdAction(VirtualDisplayService.ACTION_LAUNCH, d.displayId, inputVdPackage.text.toString())
            })
            row.addView(vdRowButton("■ 해제", danger = true) {
                sendVdAction(VirtualDisplayService.ACTION_RELEASE, d.displayId)
            })
            box.addView(row)
            vdListContainer.addView(box)
        }
    }

    private fun vdRowButton(label: String, danger: Boolean, onClick: () -> Unit): TextView {
        val density = resources.displayMetrics.density
        return TextView(this).apply {
            text = label
            textSize = 11f
            gravity = Gravity.CENTER
            isClickable = true
            isFocusable = true
            setBackgroundResource(if (danger) R.drawable.bg_danger else R.drawable.bg_input)
            setTextColor(
                ContextCompat.getColor(this@MainActivity, if (danger) R.color.on_danger else R.color.accent)
            )
            layoutParams = LinearLayout.LayoutParams(0, (34 * density).toInt(), 1f).apply {
                marginEnd = (4 * density).toInt()
            }
            setOnClickListener { onClick() }
        }
    }

    /** v0.2.3: 공기계 화면 회전 버튼 문구 갱신 */
    private fun renderSenderRotation() {
        btnSenderRotate.text = SenderRotation.buttonText(prefs.senderRotation)
    }

    private fun canWriteSystemSettings(): Boolean = try {
        Settings.System.canWrite(this)
    } catch (e: Exception) {
        false
    }

    /** v0.2.3: 공기계 화면 회전 토글 — 자동 → 가로 고정 → 세로 고정 */
    private fun cycleSenderRotation() {
        val next = SenderRotation.next(prefs.senderRotation)
        prefs.senderRotation = next
        renderSenderRotation()
        if (SenderRotation.normalize(next) != SenderRotation.AUTO && !canWriteSystemSettings()) {
            toast("'시스템 설정 변경 허용'을 켜면 공기계 화면을 가로/세로로 고정할 수 있어요")
            try {
                startActivity(
                    Intent(
                        Settings.ACTION_MANAGE_WRITE_SETTINGS,
                        Uri.parse("package:$packageName")
                    )
                )
            } catch (e: Exception) {
                // 무시
            }
            return
        }
        applySenderRotation(quiet = false)
    }

    /** 공기계의 자동 회전/사용자 회전 설정을 바꾼다 (WRITE_SETTINGS 필요). */
    private fun applySenderRotation(quiet: Boolean) {
        val mode = prefs.senderRotation
        try {
            Settings.System.putInt(
                contentResolver,
                Settings.System.ACCELEROMETER_ROTATION,
                SenderRotation.accelerometerEnabled(mode)
            )
            Settings.System.putInt(
                contentResolver,
                Settings.System.USER_ROTATION,
                SenderRotation.userRotation(mode)
            )
            if (!quiet) toast("공기계 화면 회전: ${SenderRotation.label(mode)}")
        } catch (e: Exception) {
            if (!quiet) toast("화면 회전을 바꾸지 못했어요: ${e.message}")
        }
    }

    /** 빠른 토글 버튼 색·문구 — 종료 상태면 빨간 배경에 흰 글씨 */
    private fun applyQuickButton(button: TextView, state: Controls.QuickButton) {
        button.text = state.label
        if (state.danger) {
            button.setBackgroundResource(R.drawable.bg_danger)
            button.setTextColor(ContextCompat.getColor(this, R.color.on_danger))
        } else {
            button.setBackgroundResource(R.drawable.bg_input)
            button.setTextColor(ContextCompat.getColor(this, R.color.accent))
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
        handler.postDelayed({ refreshStatus() }, 250)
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
        handler.postDelayed({ refreshStatus() }, 250)
    }

    private fun startSender() {
        savePrefs()
        ContextCompat.startForegroundService(
            this,
            Intent(this, SenderService::class.java).apply { action = SenderService.ACTION_START }
        )
        toast("화면 송신을 시작했어요 (포트 ${prefs.port})")
        handler.postDelayed({ refreshStatus() }, 250)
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
        handler.postDelayed({ refreshStatus() }, 250)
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

    private fun openAccessibilitySettings() {
        try {
            startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS))
        } catch (e: Exception) {
            toast("접근성 설정을 열지 못했어요")
        }
    }

    /** v0.2.2: 배터리 최적화 제외 요청 — 시스템 팝업을 띄우고, 안 열리면 설정 목록으로 이동 */
    private fun requestIgnoreBatteryOptimization() {
        val already = try {
            getSystemService(PowerManager::class.java)?.isIgnoringBatteryOptimizations(packageName)
                ?: false
        } catch (e: Exception) {
            false
        }
        if (already) {
            toast("이미 배터리 최적화에서 제외돼 있어요")
            try {
                startActivity(Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS))
            } catch (e: Exception) {
                // 무시
            }
            return
        }
        try {
            startActivity(
                Intent(
                    Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS,
                    Uri.parse("package:$packageName")
                )
            )
        } catch (e: Exception) {
            try {
                startActivity(Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS))
            } catch (e2: Exception) {
                toast("배터리 최적화 설정을 열지 못했어요")
            }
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
           · 첫 화면의 [▶ 송신 시작]을 누릅니다. 화면에 보이는 ws:// 주소를 메인폰에 입력합니다.
             (스트리밍 모드·FPS·해상도·포트는 [고급 설정] 안에 있습니다)
           · [📱 공기계 화면 회전]을 누르면 자동 회전 → 가로 고정 → 세로 고정으로 바뀝니다.
             (처음 한 번 '시스템 설정 변경 허용'을 켜는 화면으로 이동합니다)
           · Tailscale두 폰이 같은 계정으로 연결돼 있어야 합니다.
           · 자동 잠금 해제를 위해 공기계 화면 잠금 방식은 '없음' 또는 '드래그(밀어서 잠금 해제)'로 두세요.
             (PIN·패턴·생체인식은 보안상 앱이 풀 수 없고, 잠금 화면 스와이프까지만 도와줍니다)

        2) 메인폰(보기) 준비
           · 메인폰에 같은 APK를 설치하고 '메인폰(보기)' 탭을 엽니다.
           · 맨 위 [권한 체크리스트] 카드에서 접근성 서비스 · 다른 앱 위에 표시 ·
             배터리 최적화 제외 · 화면 캡처 동의 4개 상태를 한눈에 보고, 꺼진 항목은
             옆 버튼(켜기/허용/제외/동의) 한 번으로 해당 설정으로 이동합니다.
           · 4개 모두 허용되면 체크리스트 카드는 '✓ 권한 4/4 준비 완료 · 펼치기' 한 줄로 자동으로 접힙니다.
           · [표시 권한]으로 '다른 앱 위에 표시'를 허용합니다. (주소 입력·연결 방식·투명도는 [고급 설정])
           · [공기계 기기 프로필]에서 여러 공기계(이름·집/외부/MCP 주소)를 칩으로 저장하고
             탭 한 번으로 전환합니다. ＋ 이 기기 추가 / 현재 기기 삭제로 관리합니다.
           · 🏠 집(WiFi) 주소와 🌍 외부(Tailscale) 주소를 각각 넣어 두고,
             🏠 집 / 🌍 외부 / 🔄 자동 중 하나를 고릅니다. (앱을 꺼도 계속 저장됨)
           · 🔄 자동은 집 주소로 먼저 붙고, 2.5초 안에 안 되면 외부 주소로 넘어갑니다.
           · H.264 화면은 TextureView 로 그려 투명도·둥근 모서리가 그대로 유지되고,
             탭 좌표도 레터박스 여백을 빼고 정확히 전달됩니다.
           · [🏠 집] / [🌍 외부] 스위치를 누르면 열려 있는 미니창이 바로 재연결됩니다.

        3) 미니창 조작 · 끄기 (v0.2.3)
           · 타이틀 바를 끌어서 위치 이동, ⤢ 로 크게/작게, − 로 최소화, 오른쪽 빨간 ✕ 로 바로 끄기.
           · − (최소화) 를 누르면 창이 작은 알약(⤢ 기기 이름 ✕)만 남습니다.
             알약의 ⤢ 라벨을 탭하면 창이 다시 펼쳐지고, 빨간 ✕ 를 탭하면 바로 끕니다.
           · 앱 첫 화면 맨 위의 빨간 [■ 미니창 끄기] · [■ 송신 중지] 버튼,
             그리고 알림창의 [미니창 끄기] / [송신 중지] 버튼으로도 원터치 종료됩니다.
           · 창 안을 탭하면 공기계에 탭, 끌면 스와이프가 전달됩니다.
           · 하단 ◀ ● ■ 는 뒤로/홈/최근앱, ⌨ 는 텍스트 보내기, ☀ 는 공기계 깨우기, ◐ 는 투명도 순환(100→75→50→35%), ⟳ 는 창 방향(자동→가로→세로), ▾ 는 접기.
           · 창 방향을 가로/세로로 고정하면 영상이 어긋날 때 영상을 90° 돌려 넓은 가로 창(또는 세로 창)으로 보여 줍니다.
           · 타이틀 바 왼쪽 🏠/🌍 배지를 탭하면 집/외부/자동 프로필을 순서대로 바꾸며 재연결합니다.
           · 연결하면 공기계가 자동으로 켜지고 잠금 해제를 시도합니다.
             메인폰 연결이 끊기면 공기계는 다시 화면이 꺼져 쉴 수 있습니다.

        ※ 🧪 가상화면 PoC (Shizuku · v0.3.0-poc)
           · 공기계 탭 맨 아래 [🧪 가상화면 PoC (Shizuku)] 카드를 펼쳐 씁니다.
           · 사전 준비: 공기계에 Shizuku 앱 설치 → 개발자 옵션·무선 디버깅(또는 USB ADB)으로 Shizuku 시작
             → 앱에서 [Shizuku 권한 허용] → 상태가 '✓ Shizuku 준비됨 · shell UID 2000' 이 되면 됩니다.
           · [＋ 가상화면 생성] → 표시된 가상화면의 [▶ 앱 실행] → [▶ 스트림 시작].
             가상화면은 displayId 2, 3… 의 독립 화면이고 물리 화면을 켜지 않아도 스트리밍됩니다(최대 2개 권장).
           · 메인폰 뷰어: [고급 설정] → 화면 채널에서 [🧪 가상화면 1] 또는 [🧪 가상화면 2]를 고르면
             같은 공기계 주소의 가상화면 포트(8766·8767)로 바로 연결됩니다.
           · 외부 에이전트·미니PC(ADB/Tailscale): http://<공기계 IP>:8766/status · /displays ·
             POST /displays/create · /displays/launch · /displays/input · /displays/stream ·
             GET /displays/screenshot?displayId=2 를 써서 가상화면을 만들고 제어할 수 있습니다.
             ADB 로 붙을 땐 `adb forward tcp:8766 tcp:8766` 후 http://127.0.0.1:8766/status 를 쓰면 됩니다.

        ※ 연결 방식
           · WebSocket + H.264: 공기계 앱이 직접 서버를 열고 MediaCodec 하드웨어 인코더로
             30~60fps 실시간 (0.2.0 권장). 스트리밍 모드는 '자동 / H.264 전용 / 호환 JPEG' 중 선택.
           · WebSocket + JPEG(호환): 예전 방식. 5~15fps, 접근성 캡처일 때는 더 느립니다.
           · HTTP MCP: android-remote-control-mcp 같은 MCP 서버 주소를 넣어 폴링 (1~3fps).
             주소 예: http://100.64.0.5:8080/mcp , 토큰이 있으면 함께 입력.
           · 연결이 끊기면 0.8초 → 1.6초 → 3.2초 … 최대 15초 지수 백오프로 자동 재연결합니다.
             오래 정상 동작하다 끊어진 경우는 백오프를 초기화해 바로 다시 붙습니다.

        ※ 외부에서 화면 깨우기 · 상태 확인 (HTTP)
           · 공기계 '송신 중' 상태에서 같은 주소로 아래처럼 부르면 화면을 켜고 잠금을 풀어 봅니다.
             curl http://192.168.x.x:8765/wake       → {"ok":true,"msg":"woken"}
             curl http://192.168.x.x:8765/health     → {"ok":true,"listening":true,"clients":0}
             curl http://192.168.x.x:8765/status     → 권한·연결·스트리밍 상태 JSON (v0.2.2)
           · 깨운 뒤 약 15초 화면을 유지했다가 자동으로 풀립니다(잠금 방식이 '없음/스와이프'일 때).

        ※ 참고
           · Android 11 이상이면 접근성 캡처로 팝업 없이 동작합니다.
           · Android 10 이하는 'MediaProjection 화면 캡처 허용'을 함께 켜야 화면이 보입니다
             (터치 제어는 어느 경우든 접근성 서비스가 필요).
    """.trimIndent()
}
