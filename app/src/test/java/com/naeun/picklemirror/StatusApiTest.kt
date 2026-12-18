package com.naeun.picklemirror

import com.naeun.picklemirror.sender.StatusApi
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
        assertTrue(json.contains("\"version\":\"0.2.3\""))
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
