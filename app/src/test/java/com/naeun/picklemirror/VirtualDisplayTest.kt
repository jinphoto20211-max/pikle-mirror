package com.naeun.picklemirror

import com.naeun.picklemirror.shizuku.ChannelEndpoint
import com.naeun.picklemirror.shizuku.DisplayInput
import com.naeun.picklemirror.shizuku.VirtualDisplayInfo
import com.naeun.picklemirror.shizuku.VirtualDisplaySpec
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import java.io.File

/**
 * v0.3.0-poc: 가상화면 규칙 · 터치 라우팅 · 뷰어 채널 포트 치환 · Shizuku 배선 확인.
 */
class VirtualDisplayTest {

    @Test
    fun specNormalizesOddValuesAndClampsSizeAndDpi() {
        val s = VirtualDisplaySpec.normalize(721, 1281, 320)
        assertEquals(720, s.width)
        assertEquals(1280, s.height)
        assertEquals(320, s.dpi)

        val tiny = VirtualDisplaySpec.normalize(10, 10, 0)
        assertEquals(VirtualDisplaySpec.MIN_SIDE, tiny.width)
        assertEquals(VirtualDisplaySpec.MIN_SIDE, tiny.height)
        assertEquals(VirtualDisplaySpec.DEFAULT_DPI, tiny.dpi)

        val huge = VirtualDisplaySpec.normalize(99999, 99999, 9999)
        assertEquals(VirtualDisplaySpec.MAX_SIDE, huge.width)
        assertEquals(VirtualDisplaySpec.MAX_SIDE, huge.height)
        assertEquals(VirtualDisplaySpec.MAX_DPI, huge.dpi)

        assertEquals("portrait", VirtualDisplaySpec.orientationLabel(720, 1280))
        assertEquals("landscape", VirtualDisplaySpec.orientationLabel(1280, 720))
    }

    @Test
    fun flagCandidatesAreProgressiveAndNeverMirrorPhysicalScreen() {
        assertEquals(4, VirtualDisplaySpec.flagCandidates(30).size)
        val on34 = VirtualDisplaySpec.flagCandidates(34)
        assertEquals(4, on34.size)
        assertEquals("후보는 중복 없이 달라야 한다", on34.size, on34.toSet().size)

        // 모든 후보는 자신만의 콘텐츠(OWN_CONTENT_ONLY) 이고 물리 화면 미러링(AUTO_MIRROR)이 아니다
        for (flags in on34) {
            assertTrue("OWN_CONTENT_ONLY 가 있어야 한다", flags and VirtualDisplaySpec.FLAG_OWN_CONTENT_ONLY != 0)
            assertEquals("AUTO_MIRROR 는 절대 넣지 않는다", 0, flags and VirtualDisplaySpec.FLAG_AUTO_MIRROR)
        }
        // API 33+ 첫 후보에는 TRUSTED(비-resizable 앱 실행 허용)가 들어간다
        assertTrue(on34[0] and VirtualDisplaySpec.FLAG_TRUSTED != 0)
        assertTrue(on34[0] and VirtualDisplaySpec.FLAG_SUPPORTS_TOUCH != 0)
        assertTrue("API 34 후보에는 OWN_FOCUS 가 포함", on34[0] and VirtualDisplaySpec.FLAG_OWN_FOCUS != 0)
        // 마지막 후보는 고전적인 PUBLIC | OWN_CONTENT_ONLY
        assertEquals(
            VirtualDisplaySpec.FLAG_PUBLIC or VirtualDisplaySpec.FLAG_OWN_CONTENT_ONLY,
            on34.last()
        )
        // API 30 에는 TRUSTED 가 없다
        assertTrue(on34[1] and VirtualDisplaySpec.FLAG_TRUSTED != 0)
        for (flags in VirtualDisplaySpec.flagCandidates(30)) {
            assertEquals(0, flags and VirtualDisplaySpec.FLAG_TRUSTED)
        }
    }

    @Test
    fun slotsPortsAndChannels() {
        assertEquals(8766, VirtualDisplaySpec.slotPort(8766, 1))
        assertEquals(8767, VirtualDisplaySpec.slotPort(8766, 2))
        assertEquals("vd1", VirtualDisplaySpec.channelName(1))
        assertEquals("vd2", VirtualDisplaySpec.channelName(2))
        assertNull(VirtualDisplaySpec.nextFreeSlot(listOf(1, 2)))
        assertEquals(1, VirtualDisplaySpec.nextFreeSlot(emptyList()))
        assertEquals(2, VirtualDisplaySpec.nextFreeSlot(listOf(1)))
        assertEquals(VirtualDisplaySpec.MAX_DISPLAYS, VirtualDisplaySpec.MAX_DISPLAYS)
        assertTrue(VirtualDisplaySpec.MAX_DISPLAYS in 1..2)
    }

    @Test
    fun normalizedTouchMapsToVirtualDisplayPixelsAndClamps() {
        assertEquals(360 to 640, DisplayInput.tap(0.5f, 0.5f, 720, 1280))
        assertEquals(0 to 0, DisplayInput.tap(-1f, -1f, 720, 1280))
        assertEquals(719 to 1279, DisplayInput.tap(2f, 2f, 720, 1280))

        assertEquals(100 to 200, DisplayInput.clampPixel(100f, 200f, 720, 1280))
        assertEquals(719 to 0, DisplayInput.clampPixel(9999f, -5f, 720, 1280))

        val c = DisplayInput.swipe(0.5f, 0.8f, 0.5f, 0.2f, 720, 1280)
        assertEquals(360, c[0])
        assertEquals(1024, c[1])
        assertEquals(360, c[2])
        assertEquals(256, c[3])

        val p = DisplayInput.swipePixels(1f, 2f, 9999f, 9999f, 720, 1280)
        assertEquals(1, p[0])
        assertEquals(2, p[1])
        assertEquals(719, p[2])
        assertEquals(1279, p[3])
    }

    @Test
    fun keyNamesMapToAndroidKeyCodes() {
        assertEquals(4, DisplayInput.keyCode("back"))
        assertEquals(3, DisplayInput.keyCode("HOME"))
        assertEquals(187, DisplayInput.keyCode("recents"))
        assertEquals(83, DisplayInput.keyCode("notifications"))
        assertEquals(-1, DisplayInput.keyCode("nope"))
        assertEquals("KEYCODE_BACK", DisplayInput.keyEventName("back"))
        assertEquals("KEYCODE_HOME", DisplayInput.keyEventName("home"))
        assertEquals("KEYCODE_APP_SWITCH", DisplayInput.keyEventName("recents"))
        assertEquals("KEYCODE_VOLUME_UP", DisplayInput.keyEventName("volume_up"))
    }

    @Test
    fun channelEndpointRewritesPortsForVirtualDisplays() {
        assertEquals("main", ChannelEndpoint.normalizeChannel(null))
        assertEquals("main", ChannelEndpoint.normalizeChannel("bogus"))
        assertEquals("vd1", ChannelEndpoint.normalizeChannel("vd1"))
        assertEquals("vd2", ChannelEndpoint.normalizeChannel("vd2"))
        assertFalse(ChannelEndpoint.isVirtual("main"))
        assertTrue(ChannelEndpoint.isVirtual("vd2"))

        assertEquals(8765, ChannelEndpoint.portForChannel("main", 8765, 8766))
        assertEquals(8766, ChannelEndpoint.portForChannel("vd1", 8765, 8766))
        assertEquals(8767, ChannelEndpoint.portForChannel("vd2", 8765, 8766))

        assertEquals("ws://100.64.0.5:8766", ChannelEndpoint.withPort("ws://100.64.0.5:8765", 8766))
        assertEquals("ws://100.64.0.5:8767", ChannelEndpoint.withPort("ws://100.64.0.5:8765", 8767))
        assertEquals("ws://192.168.0.2:8766/path", ChannelEndpoint.withPort("ws://192.168.0.2:8765/path", 8766))
        assertEquals("ws://192.168.0.2:8766", ChannelEndpoint.withPort("ws://192.168.0.2", 8766))
        assertEquals("ws://[::1]:8766/x", ChannelEndpoint.withPort("ws://[::1]:8765/x", 8766))
        assertEquals("", ChannelEndpoint.withPort("  ", 8766))

        assertTrue(ChannelEndpoint.label("vd1").contains("가상화면 1"))
        assertTrue(ChannelEndpoint.label("vd2").contains("가상화면 2"))
        assertEquals("공기계 화면", ChannelEndpoint.label("main"))
        assertEquals(1, ChannelEndpoint.slotForChannel("vd1"))
        assertEquals(2, ChannelEndpoint.slotForChannel("vd2"))
        assertEquals(0, ChannelEndpoint.slotForChannel("main"))
    }

    @Test
    fun virtualDisplayInfoDerivesChannelAndOrientation() {
        val info = VirtualDisplayInfo(2, 1, "pickle-vd-1", 720, 1280, 320, true, 8766)
        assertEquals("vd1", info.channel)
        assertEquals("portrait", info.orientation)
        val land = info.copy(width = 1280, height = 720, slot = 2, port = 8767)
        assertEquals("vd2", land.channel)
        assertEquals("landscape", land.orientation)
    }

    @Test
    fun virtualNotificationActionStopsDisplayService() {
        val actions = Controls.virtualNotificationActions()
        assertEquals(1, actions.size)
        assertEquals("가상화면 끄기", actions[0].title)
        assertEquals(com.naeun.picklemirror.shizuku.VirtualDisplayService.ACTION_STOP, actions[0].action)
        val all = (Controls.viewerNotificationActions() + Controls.senderNotificationActions() + actions)
            .map { it.requestCode }
        assertEquals(all.size, all.toSet().size)
    }

    // ------------------------------------------------------------ 배선(소스·매니페스트) 확인

    private fun sourceFile(relative: String): File {
        val candidates = listOf(
            "src/main/$relative",
            "app/src/main/$relative",
            "../app/src/main/$relative"
        )
        for (path in candidates) {
            val f = File(path)
            if (f.isFile) return f
        }
        fail("파일을 찾지 못했습니다: $relative (작업 디렉터리: ${File(".").absolutePath})")
        throw AssertionError("unreachable")
    }

    @Test
    fun shizukuSdkIsDeclaredAndManifestRegistersProviderAndServices() {
        val gradle = File("build.gradle").let { root ->
            val app = File("app/build.gradle")
            if (app.isFile) app.readText() else root.readText()
        }
        assertTrue("Shizuku API 의존성", gradle.contains("dev.rikka.shizuku:api:"))
        assertTrue("Shizuku provider 의존성", gradle.contains("dev.rikka.shizuku:provider:"))
        assertTrue("AIDL 빌드 켜짐", gradle.contains("aidl true"))
        assertTrue("versionName 0.3.0-poc", gradle.contains("versionName \"0.3.0-poc\""))
        assertTrue("versionCode 11", gradle.contains("versionCode 11"))

        val manifest = sourceFile("AndroidManifest.xml").readText()
        assertTrue("ShizukuProvider 등록", manifest.contains("rikka.shizuku.ShizukuProvider"))
        assertTrue("provider authority", manifest.contains("${'$'}{applicationId}.shizuku"))
        assertTrue("UserService 등록", manifest.contains(".shizuku.UserService"))
        assertTrue("VirtualDisplayService 등록", manifest.contains(".shizuku.VirtualDisplayService"))
        assertTrue("INTERACT_ACROSS_USERS_FULL", manifest.contains("android.permission.INTERACT_ACROSS_USERS_FULL"))

        val aidl = sourceFile("aidl/com/naeun/picklemirror/shizuku/IUserService.aidl")
        assertNotNull(aidl)
        val text = aidl.readText()
        for (m in listOf(
            "createVirtualDisplay", "resizeVirtualDisplay", "releaseVirtualDisplay",
            "launchApp", "injectTap", "injectSwipe", "injectKey", "screenshot"
        )) {
            assertTrue("AIDL 에 $m 이 있어야 한다", text.contains(m))
        }
        assertTrue("AIDL Surface 파라미터", text.contains("android.view.Surface"))
    }

    @Test
    fun userServiceUsesShellContextAndCompatibilityFallbacks() {
        val us = sourceFile("java/com/naeun/picklemirror/shizuku/UserService.kt").readText()
        assertTrue("shell 패키지 이름 우회", us.contains("com.android.shell"))
        assertTrue("AttributionSource (Android 12+)", us.contains("AttributionSource"))
        assertTrue("DisplayManager reflection", us.contains("getDeclaredConstructor(Context::class.java)"))
        assertTrue("VirtualDisplay 생성", us.contains("createVirtualDisplay("))
        assertTrue("setSurface 직결", us.contains("setSurface("))
        assertTrue("setLaunchDisplayId", us.contains("setLaunchDisplayId("))
        assertTrue("am start --display 폴백", us.contains("am start --display"))
        assertTrue("MotionEvent setDisplayId", us.contains("\"setDisplayId\""))
        assertTrue("InputManager injectInputEvent", us.contains("injectInputEvent"))
        assertTrue("input -d 폴백", us.contains("input -d "))
        assertTrue("screencap -d", us.contains("\"-d\", displayId.toString()"))
    }

    @Test
    fun streamerServiceAndViewerAreWiredForVirtualDisplays() {
        val streamer = sourceFile("java/com/naeun/picklemirror/sender/H264Streamer.kt").readText()
        assertTrue("H264Streamer 외부 가상화면 어댑터", streamer.contains("interface ExternalDisplay"))
        assertTrue("MediaProjection 없이 동작", streamer.contains("private val projection: MediaProjection?"))
        assertTrue("외부 detach", streamer.contains("ext.detach("))
        assertTrue("상세 오류 보관", streamer.contains("var lastError"))

        val vds = sourceFile("java/com/naeun/picklemirror/shizuku/VirtualDisplayService.kt").readText()
        assertTrue("HTTP 라우터 연결", vds.contains("DisplayApiRouter.route(req, this)"))
        assertTrue("슬롯 포트 사용", vds.contains("VirtualDisplaySpec.slotPort("))
        assertTrue("displayId 필드 WS 라우팅", vds.contains("optInt(\"displayId\""))
        assertTrue("H.264 외부 디스플레이 어댑터", vds.contains("H264Streamer.ExternalDisplay"))
        assertTrue("Shizuku 준비 검사", vds.contains("ShizukuStatus.isReady"))

        val ws = sourceFile("java/com/naeun/picklemirror/viewer/WsLink.kt").readText()
        assertTrue("뷰어 채널 포트 치환", ws.contains("ChannelEndpoint.withPort("))
        assertTrue("뷰어 채널 설정", ws.contains("prefs.viewerChannel"))

        val sender = sourceFile("java/com/naeun/picklemirror/sender/SenderService.kt").readText()
        assertTrue("메인 서버 status 에 PoC 필드", sender.contains("shizukuReady = ShizukuStatus.isReady(sh)"))
        assertTrue("displayId 입력 전달", sender.contains("vd.routeInput(obj)"))
        assertTrue("메인 포트 /displays 전달", sender.contains("DisplayApiRouter.route(req, vd)"))

        val main = sourceFile("java/com/naeun/picklemirror/MainActivity.kt").readText()
        assertTrue("MainActivity Shizuku 초기화", main.contains("ShizukuBridge.init(this)"))
        assertTrue("가상화면 생성 버튼", main.contains("VirtualDisplayService.ACTION_CREATE"))
        assertTrue("가상화면 스트림 버튼", main.contains("VirtualDisplayService.ACTION_STREAM_START"))
        assertTrue("가상화면 앱 실행", main.contains("VirtualDisplayService.ACTION_LAUNCH"))
        assertTrue("뷰어 채널 전환", main.contains("switchViewerChannel"))
        assertTrue("가상화면 목록 렌더", main.contains("renderVdRows"))
    }
}
