package com.naeun.picklemirror

import android.content.Context
import com.naeun.picklemirror.shizuku.ChannelEndpoint
import com.naeun.picklemirror.shizuku.VirtualDisplaySpec

/**
 * 앱 전체 설정. 서비스들은 각자 이 객체를 만들어 읽는다.
 */
class Prefs(context: Context) {

    private val sp = context.applicationContext
        .getSharedPreferences("pickle_mirror", Context.MODE_PRIVATE)

    companion object {
        const val MODE_WS = "ws"
        const val MODE_MCP = "mcp"

        /** 연결 프로필 */
        const val PROFILE_HOME = "home"   // 🏠 집 (WiFi)
        const val PROFILE_EXT = "ext"     // 🌍 외부 (Tailscale)
        const val PROFILE_AUTO = "auto"   // 🔄 자동 (집 → 외부)

        /** 미니창 투명도 허용 범위(%) */
        const val MIN_ALPHA = 30
        const val MAX_ALPHA = 100

        /** 0.2.0 스트리밍 모드 */
        const val STREAM_AUTO = "auto"     // 자동: H.264 먼저, 실패하면 JPEG
        const val STREAM_H264 = "h264"     // H.264 전용 (실패 시에도 JPEG 로 폴백)
        const val STREAM_JPEG = "jpeg"     // 호환 JPEG (예전 방식)

        /** 0.2.0 H.264 기본값 — 미니창(150~320dp)에서 60fps 를 내기 좋은 조합 */
        const val DEFAULT_STREAM_FPS = 60
        const val DEFAULT_STREAM_MAX_WIDTH = 720
        const val DEFAULT_STREAM_BITRATE_KBPS = 6000

        /** 0.1.4 기본값 — 미니창(150~300dp)에 충분하고 디코딩·전송이 가볍다 */
        const val DEFAULT_MAX_WIDTH = 480
        const val DEFAULT_QUALITY = 50
        const val DEFAULT_FPS = 12

        /** 0.1.3 까지의 기본값 (마이그레이션 판단용) */
        private const val OLD_MAX_WIDTH = 720
        private const val OLD_QUALITY = 60
        private const val OLD_FPS = 8

        /** v0.3.0-poc: 뷰어가 볼 화면 채널 (공기계 / 가상화면 1·2) */
        const val CHANNEL_MAIN = ChannelEndpoint.CHANNEL_MAIN
        const val CHANNEL_VD1 = ChannelEndpoint.CHANNEL_VD1
        const val CHANNEL_VD2 = ChannelEndpoint.CHANNEL_VD2

        /** v0.3.0-poc: 가상화면 제어/API 기본 포트 (두 번째 가상화면 스트림은 +1) */
        const val DEFAULT_VD_PORT = 8766
    }

    init {
        // 예전 버전의 단일 주소(ws_address)를 '집' 주소로 옮겨 둔다.
        if (!sp.contains("ws_home")) {
            val legacy = sp.getString("ws_address", "") ?: ""
            if (legacy.isNotBlank()) {
                sp.edit().putString("ws_home", legacy).apply()
            }
        }
        migratePerfDefaults()
    }

    /**
     * 0.1.4 속도 기본값으로 한 번만 올린다.
     *
     * 설정 화면에서 값을 저장하면 예전 기본값(720/60/8)도 그대로 기록되기 때문에,
     * '예전 기본값 그대로'인 항목만 새 기본값(480/50/12)으로 바꾼다.
     * 사용자가 직접 고른 값(예: 화질 85, 20fps)은 건드리지 않는다.
     */
    private fun migratePerfDefaults() {
        if (sp.getBoolean("perf_defaults_v2", false)) return
        val edit = sp.edit()
        if (sp.getInt("max_width", OLD_MAX_WIDTH) == OLD_MAX_WIDTH) edit.putInt("max_width", DEFAULT_MAX_WIDTH)
        if (sp.getInt("quality", OLD_QUALITY) == OLD_QUALITY) edit.putInt("quality", DEFAULT_QUALITY)
        if (sp.getInt("fps", OLD_FPS) == OLD_FPS) edit.putInt("fps", DEFAULT_FPS)
        edit.putBoolean("perf_defaults_v2", true)
        edit.apply()
    }

    var viewerName: String
        get() = sp.getString("viewer_name", DeviceProfiles.DEFAULT_NAME) ?: DeviceProfiles.DEFAULT_NAME
        set(v) = sp.edit().putString("viewer_name", v.ifBlank { DeviceProfiles.DEFAULT_NAME }).apply()

    var viewerMode: String
        get() = sp.getString("viewer_mode", MODE_WS) ?: MODE_WS
        set(v) = sp.edit().putString("viewer_mode", v).apply()

    /** 🏠 집 (WiFi) 주소 */
    var wsHome: String
        get() = sp.getString("ws_home", "") ?: ""
        set(v) = sp.edit().putString("ws_home", v.trim()).apply()

    /** 🌍 외부 (Tailscale) 주소 */
    var wsExt: String
        get() = sp.getString("ws_ext", "") ?: ""
        set(v) = sp.edit().putString("ws_ext", v.trim()).apply()

    /** 현재 선택된 연결 프로필 (home / ext / auto) */
    var wsProfile: String
        get() = sp.getString("ws_profile", PROFILE_HOME) ?: PROFILE_HOME
        set(v) = sp.edit().putString("ws_profile", v).apply()

    /** 예전 단일 주소 (마이그레이션용으로만 남겨 둔다) */
    var wsAddress: String
        get() = sp.getString("ws_address", "") ?: ""
        set(v) = sp.edit().putString("ws_address", v.trim()).apply()

    // ------------------------------------------------------------ 0.2.2 다중 기기 프로필

    /**
     * 저장된 공기계(기기) 프로필 목록. 아직 없으면 지금 설정 값으로 첫 기기를 만든다.
     * (v0.2.1 이하에서 올라온 경우 기존 이름·주소가 그대로 '서브폰' 프로필이 된다)
     */
    fun deviceProfiles(): MutableList<DeviceProfile> {
        val list = ProfileCodec.decode(sp.getString("device_profiles", "") ?: "")
        if (list.isNotEmpty()) return list
        val seed = DeviceProfile(
            id = DeviceProfiles.DEFAULT_ID,
            name = viewerName,
            wsHome = wsHome,
            wsExt = wsExt,
            mcpUrl = mcpUrl
        )
        saveDeviceProfiles(listOf(seed))
        if (!sp.contains("active_device_id")) {
            sp.edit().putString("active_device_id", seed.id).apply()
        }
        return mutableListOf(seed)
    }

    fun saveDeviceProfiles(list: List<DeviceProfile>) {
        sp.edit().putString("device_profiles", ProfileCodec.encode(list)).apply()
    }

    /** 지금 쓰고 있는(미니창이 연결하는) 기기 프로필 id */
    var activeDeviceId: String
        get() = sp.getString("active_device_id", DeviceProfiles.DEFAULT_ID) ?: DeviceProfiles.DEFAULT_ID
        set(v) = sp.edit().putString("active_device_id", v).apply()

    fun activeDeviceProfile(): DeviceProfile? =
        DeviceProfiles.pickActive(deviceProfiles(), activeDeviceId)

    /** 지금의 이름·주소 설정을 활성 기기 프로필에 저장한다. */
    fun syncActiveDeviceProfile() {
        val list = deviceProfiles()
        val current = DeviceProfiles.pickActive(list, activeDeviceId) ?: DeviceProfile(
            id = DeviceProfiles.DEFAULT_ID,
            name = viewerName,
            wsHome = wsHome,
            wsExt = wsExt,
            mcpUrl = mcpUrl
        )
        current.name = viewerName
        current.wsHome = wsHome
        current.wsExt = wsExt
        current.mcpUrl = mcpUrl
        DeviceProfiles.upsert(list, current)
        saveDeviceProfiles(list)
        if (activeDeviceId != current.id) activeDeviceId = current.id
    }

    /** 기기 프로필로 전환 — 이름·주소를 설정 필드에 복사한다. */
    fun switchDeviceProfile(id: String): Boolean {
        val list = deviceProfiles()
        val profile = list.firstOrNull { it.id == id } ?: return false
        activeDeviceId = id
        viewerName = profile.name
        wsHome = profile.wsHome
        wsExt = profile.wsExt
        mcpUrl = profile.mcpUrl
        return true
    }

    /** 새 기기 프로필을 추가하고 바로 전환한다. */
    fun addDeviceProfile(
        name: String,
        home: String = "",
        ext: String = "",
        mcp: String = ""
    ): DeviceProfile? {
        val list = deviceProfiles()
        if (list.size >= DeviceProfiles.MAX_PROFILES) return null
        val profile = DeviceProfile(
            id = DeviceProfiles.newId(list),
            name = name.trim().ifBlank { "공기계 ${list.size + 1}" },
            wsHome = home.trim(),
            wsExt = ext.trim(),
            mcpUrl = mcp.trim()
        )
        list.add(profile)
        saveDeviceProfiles(list)
        // 새 기기는 주소가 비어 있으므로 연결 프로필을 집(기본)으로 돌려 둔다.
        wsProfile = PROFILE_HOME
        switchDeviceProfile(profile.id)
        return profile
    }

    /** 기기 프로필 삭제. 마지막 한 대는 지울 수 없고 false. */
    fun removeDeviceProfile(id: String): Boolean {
        val list = deviceProfiles()
        if (!DeviceProfiles.remove(list, id)) return false
        saveDeviceProfiles(list)
        if (activeDeviceId == id) switchDeviceProfile(list.first().id)
        return true
    }

    var mcpUrl: String
        get() = sp.getString("mcp_url", "") ?: ""
        set(v) = sp.edit().putString("mcp_url", v.trim()).apply()

    var mcpToken: String
        get() = sp.getString("mcp_token", "") ?: ""
        set(v) = sp.edit().putString("mcp_token", v.trim()).apply()

    var fps: Int
        get() = sp.getInt("fps", DEFAULT_FPS)
        set(v) = sp.edit().putInt("fps", v.coerceIn(1, 30)).apply()

    var quality: Int
        get() = sp.getInt("quality", DEFAULT_QUALITY)
        set(v) = sp.edit().putInt("quality", v.coerceIn(20, 95)).apply()

    var maxWidth: Int
        get() = sp.getInt("max_width", DEFAULT_MAX_WIDTH)
        set(v) = sp.edit().putInt("max_width", v.coerceIn(360, 1440)).apply()

    var big: Boolean
        get() = sp.getBoolean("viewer_big", false)
        set(v) = sp.edit().putBoolean("viewer_big", v).apply()

    /** v0.2.3: 미니창 방향 (auto / landscape / portrait) */
    var viewerOrientation: String
        get() = ViewerOrientation.normalize(sp.getString("viewer_orientation", ViewerOrientation.AUTO))
        set(v) = sp.edit().putString("viewer_orientation", ViewerOrientation.normalize(v)).apply()

    /** v0.2.3: 공기계 화면 회전 설정 (auto / landscape / portrait) */
    var senderRotation: String
        get() = SenderRotation.normalize(sp.getString("sender_rotation", SenderRotation.AUTO))
        set(v) = sp.edit().putString("sender_rotation", SenderRotation.normalize(v)).apply()

    /**
     * 미니창 투명도(%). 30 ~ 100, 기본 100(불투명).
     * 설정 화면 슬라이더와 미니창의 ◐ 버튼이 같은 값을 공유한다.
     */
    var overlayAlpha: Int
        get() = sp.getInt("overlay_alpha", 100).coerceIn(MIN_ALPHA, MAX_ALPHA)
        set(v) = sp.edit().putInt("overlay_alpha", v.coerceIn(MIN_ALPHA, MAX_ALPHA)).apply()

    var port: Int
        get() = sp.getInt("port", 8765)
        set(v) = sp.edit().putInt("port", v.coerceIn(1024, 65535)).apply()

    // ------------------------------------------------------------ v0.3.0-poc 가상화면 (Shizuku)

    /** 가상화면 제어/API 기본 포트 (기본 8766, 2번 슬롯은 vdPort+1) */
    var vdPort: Int
        get() = sp.getInt("vd_port", DEFAULT_VD_PORT).coerceIn(1024, 65534)
        set(v) = sp.edit().putInt("vd_port", v.coerceIn(1024, 65534)).apply()

    /** 가상화면 기본 크기(px) */
    var vdWidth: Int
        get() = sp.getInt("vd_width", VirtualDisplaySpec.DEFAULT_WIDTH)
            .coerceIn(VirtualDisplaySpec.MIN_SIDE, VirtualDisplaySpec.MAX_SIDE)
        set(v) = sp.edit().putInt("vd_width", v.coerceIn(VirtualDisplaySpec.MIN_SIDE, VirtualDisplaySpec.MAX_SIDE)).apply()

    var vdHeight: Int
        get() = sp.getInt("vd_height", VirtualDisplaySpec.DEFAULT_HEIGHT)
            .coerceIn(VirtualDisplaySpec.MIN_SIDE, VirtualDisplaySpec.MAX_SIDE)
        set(v) = sp.edit().putInt("vd_height", v.coerceIn(VirtualDisplaySpec.MIN_SIDE, VirtualDisplaySpec.MAX_SIDE)).apply()

    /** 가상화면에 실행할 테스트 앱 패키지 */
    var vdPackage: String
        get() = sp.getString("vd_package", VirtualDisplaySpec.DEFAULT_PACKAGE) ?: VirtualDisplaySpec.DEFAULT_PACKAGE
        set(v) = sp.edit().putString("vd_package", v.trim().ifBlank { VirtualDisplaySpec.DEFAULT_PACKAGE }).apply()

    /** 뷰어가 볼 화면 채널: main(공기계) / vd1(가상화면 1) / vd2(가상화면 2) */
    var viewerChannel: String
        get() = ChannelEndpoint.normalizeChannel(sp.getString("viewer_channel", CHANNEL_MAIN))
        set(v) = sp.edit().putString("viewer_channel", ChannelEndpoint.normalizeChannel(v)).apply()

    // ------------------------------------------------------------ 0.2.0 스트리밍

    /** 스트리밍 모드: [STREAM_AUTO] / [STREAM_H264] / [STREAM_JPEG] */
    var streamMode: String
        get() = sp.getString("stream_mode", STREAM_AUTO) ?: STREAM_AUTO
        set(v) = sp.edit().putString(
            "stream_mode",
            if (v == STREAM_JPEG || v == STREAM_H264) v else STREAM_AUTO
        ).apply()

    /** H.264 로 보낼 의향이 있는지 (호환 JPEG 모드가 아니면 시도한다). */
    val wantsH264: Boolean
        get() = streamMode != STREAM_JPEG

    /** H.264 목표 FPS (15~60, 기본 60) */
    var streamFps: Int
        get() = sp.getInt("stream_fps", DEFAULT_STREAM_FPS).coerceIn(15, 60)
        set(v) = sp.edit().putInt("stream_fps", v.coerceIn(15, 60)).apply()

    /** H.264 스트리밍 해상도(가로 px). 세로는 화면 비율대로. */
    var streamMaxWidth: Int
        get() = sp.getInt("stream_max_width", DEFAULT_STREAM_MAX_WIDTH).coerceIn(360, 1440)
        set(v) = sp.edit().putInt("stream_max_width", v.coerceIn(360, 1440)).apply()

    /** H.264 비트레이트(kbps) */
    var streamBitrateKbps: Int
        get() = sp.getInt("stream_bitrate_kbps", DEFAULT_STREAM_BITRATE_KBPS)
            .coerceIn(500, 20_000)
        set(v) = sp.edit().putInt("stream_bitrate_kbps", v.coerceIn(500, 20_000)).apply()
}
