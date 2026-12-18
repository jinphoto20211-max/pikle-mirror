package com.naeun.picklemirror

import com.naeun.picklemirror.sender.StatusApi
import com.naeun.picklemirror.shizuku.VirtualDisplayInfo
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** v0.2.2 `GET /status` JSON 생성. */
class StatusApiTest {

    @Test
    fun buildsStatusWithPermissionsAndStreamFields() {
        val json = StatusApi.build(
            listening = true,
            port = 8765,
            clients = 2,
            streamMode = "h264",
            streamWidth = 720,
            streamHeight = 1560,
            streamFps = 60,
            streamBitrateKbps = 6000,
            streamInfo = "H.264 720x1560 · 60fps",
            captureSource = "MediaProjection(H.264)",
            accessibility = true,
            overlay = false,
            batteryUnrestricted = true,
            projectionConsent = true,
            viewerName = "서브폰"
        )
        assertTrue(json.startsWith("{\"ok\":true"))
        assertTrue(json.contains("\"version\":\"0.3.0-poc\""))
        assertTrue(json.contains("\"listening\":true"))
        assertTrue(json.contains("\"port\":8765"))
        assertTrue(json.contains("\"clients\":2"))
        assertTrue(json.contains("\"stream\":{\"mode\":\"h264\",\"width\":720,\"height\":1560,\"fps\":60,\"bitrateKbps\":6000,\"info\":\"H.264 720x1560 · 60fps\"}"))
        assertTrue(json.contains("\"capture\":\"MediaProjection(H.264)\""))
        assertTrue(json.contains("\"permissions\":{\"accessibility\":true,\"overlay\":false,\"batteryOptimizationIgnored\":true,\"projectionConsent\":true}"))
        assertTrue(json.contains("\"viewerName\":\"서브폰\""))
        assertTrue(balancedBraces(json))
    }

    @Test
    fun jsonStringEscapesQuotesBackslashesAndControls() {
        assertEquals("\"plain\"", StatusApi.jsonString("plain"))
        assertEquals("\"a\\\"b\"", StatusApi.jsonString("a\"b"))
        assertEquals("\"a\\\\b\"", StatusApi.jsonString("a\\b"))
        assertEquals("\"line1\\nline2\\t!\"", StatusApi.jsonString("line1\nline2\t!"))
        assertEquals("\"x\\u0001y\"", StatusApi.jsonString("x\u0001y"))
    }

    @Test
    fun escapingAppliesToStatusFieldsToo() {
        val json = StatusApi.build(
            listening = false,
            port = 1,
            clients = 0,
            streamMode = "idle",
            streamWidth = 0,
            streamHeight = 0,
            streamFps = 0,
            streamBitrateKbps = 0,
            streamInfo = "a\"b\\c\nd",
            captureSource = "접근성",
            accessibility = false,
            overlay = false,
            batteryUnrestricted = false,
            projectionConsent = false,
            viewerName = "공기계 \"A\""
        )
        assertTrue(json.contains("\"info\":\"a\\\"b\\\\c\\nd\""))
        assertTrue(json.contains("\"viewerName\":\"공기계 \\\"A\\\"\""))
        assertTrue(balancedBraces(json))
    }

    @Test
    fun buildsPocShizukuAndVirtualDisplayFields() {
        val json = StatusApi.build(
            listening = true,
            port = 8766,
            clients = 1,
            streamMode = "h264",
            streamWidth = 720,
            streamHeight = 1280,
            streamFps = 60,
            streamBitrateKbps = 6000,
            streamInfo = "H.264 720x1280 · 60fps",
            captureSource = "Shizuku VirtualDisplay",
            accessibility = true,
            overlay = true,
            batteryUnrestricted = false,
            projectionConsent = false,
            viewerName = "공기계",
            shizukuInstalled = true,
            shizukuPermission = true,
            shizukuReady = true,
            shizukuUid = 2000,
            virtualDisplays = listOf(
                VirtualDisplayInfo(2, 1, "pickle-vd-1", 720, 1280, 320, true, 8766, 1, "H.264 720x1280 · 60fps"),
                VirtualDisplayInfo(3, 2, "pickle-vd-2", 480, 960, 320, false, 8767, 0, "-")
            ),
            virtualStreaming = true,
            virtualPort = 8766
        )
        assertTrue(json.contains("\"shizukuInstalled\":true"))
        assertTrue(json.contains("\"shizukuPermission\":true"))
        assertTrue(json.contains("\"shizukuReady\":true"))
        assertTrue(json.contains("\"shizukuUid\":2000"))
        assertTrue(json.contains("\"virtualStreaming\":true"))
        assertTrue(json.contains("\"virtualPort\":8766"))
        assertTrue(
            json.contains("\"virtualDisplays\":[{\"displayId\":2,\"slot\":1,\"channel\":\"vd1\",\"name\":\"pickle-vd-1\",\"width\":720,\"height\":1280,\"dpi\":320,\"orientation\":\"portrait\",\"streaming\":true,\"port\":8766,\"clients\":1,\"streamInfo\":\"H.264 720x1280 · 60fps\"}")
        )
        assertTrue(json.contains("\"displayId\":3,\"slot\":2,\"channel\":\"vd2\""))
        assertTrue(balancedBraces(json))
    }

    @Test
    fun defaultPocFieldsKeepOldCallersHappy() {
        val json = StatusApi.build(
            listening = false, port = 8765, clients = 0, streamMode = "idle",
            streamWidth = 0, streamHeight = 0, streamFps = 0, streamBitrateKbps = 0,
            streamInfo = "-", captureSource = "-", accessibility = false, overlay = false,
            batteryUnrestricted = false, projectionConsent = false, viewerName = "메인폰"
        )
        assertTrue(json.contains("\"shizukuReady\":false"))
        assertTrue(json.contains("\"virtualDisplays\":[]"))
        assertTrue(json.contains("\"virtualPort\":0"))
        assertTrue(balancedBraces(json))
    }

    private fun balancedBraces(s: String): Boolean {
        var depth = 0
        var inString = false
        var escaped = false
        for (c in s) {
            if (inString) {
                when {
                    escaped -> escaped = false
                    c == '\\' -> escaped = true
                    c == '"' -> inString = false
                }
                continue
            }
            when (c) {
                '"' -> inString = true
                '{' -> depth += 1
                '}' -> {
                    depth -= 1
                    if (depth < 0) return false
                }
            }
        }
        return depth == 0 && !inString
    }
}
