package com.naeun.picklemirror

import com.naeun.picklemirror.sender.HttpParse
import com.naeun.picklemirror.sender.HttpRequest
import com.naeun.picklemirror.shizuku.ApiResult
import com.naeun.picklemirror.shizuku.DisplayApiRouter
import com.naeun.picklemirror.shizuku.DisplayBackend
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * v0.3.0-poc: 외부 에이전트·미니PC 용 가상화면 HTTP API 라우터.
 *  - GET /displays · POST /displays/create|destroy|launch|input|stream · GET /displays/screenshot
 *  - JSON 본문 파싱·메서드 검증·상태 코드 매핑
 */
class DisplayApiTest {

    private class FakeBackend : DisplayBackend {
        val calls = mutableListOf<String>()
        var lastBody: JSONObject? = null

        override fun statusJson(): String = """{"ok":true,"probe":"status"}"""
        override fun displaysJson(): String = """{"ok":true,"probe":"displays"}"""

        override fun createDisplay(body: JSONObject): ApiResult {
            calls += "create"
            lastBody = body
            return ApiResult(true, """{"ok":true,"displayId":2,"slot":1,"port":8766}""", 200)
        }

        override fun destroyDisplay(body: JSONObject): ApiResult {
            calls += "destroy"
            lastBody = body
            return ApiResult(true, """{"ok":true,"displayId":2}""", 200)
        }

        override fun launchApp(body: JSONObject): ApiResult {
            calls += "launch"
            lastBody = body
            return ApiResult(false, DisplayApiRouter.errorJson("가상화면 #9 가 없어요"), 404)
        }

        override fun input(body: JSONObject): ApiResult {
            calls += "input"
            lastBody = body
            return ApiResult(true, """{"ok":true,"method":"injectInputEvent+setDisplayId"}""", 200)
        }

        override fun stream(body: JSONObject): ApiResult {
            calls += "stream"
            lastBody = body
            return ApiResult(true, """{"ok":true,"streaming":true}""", 200)
        }

        override fun screenshot(displayId: Int, raw: Boolean): ApiResult {
            calls += "screenshot:$displayId:raw=$raw"
            return if (raw) {
                ApiResult(true, "", 200, rawBytes = byteArrayOf(1, 2, 3), contentType = "image/jpeg")
            } else {
                ApiResult(true, """{"ok":true,"displayId":$displayId,"mime":"image/jpeg","base64":"AQID"}""", 200)
            }
        }
    }

    private fun req(
        method: String,
        path: String,
        query: Map<String, String> = emptyMap(),
        body: String = ""
    ) = HttpRequest(method, path, query, emptyMap(), body)

    @Test
    fun getDisplaysAndStatusReturnBackendJson() {
        val backend = FakeBackend()
        val r1 = DisplayApiRouter.route(req("GET", "/displays"), backend)!!
        assertEquals(200, r1.status)
        assertEquals("OK", r1.reason)
        assertTrue(String(r1.body).contains("displays"))
        assertTrue(r1.contentType.contains("application/json"))

        val r2 = DisplayApiRouter.route(req("GET", "/status"), backend)!!
        assertEquals(200, r2.status)
        assertTrue(String(r2.body).contains("status"))
    }

    @Test
    fun postCreateParsesJsonBodyAndPassesToBackend() {
        val backend = FakeBackend()
        val resp = DisplayApiRouter.route(
            req("POST", "/displays/create", body = """{"width":720,"height":1280,"dpi":320}"""),
            backend
        )!!
        assertEquals(200, resp.status)
        assertEquals(listOf("create"), backend.calls)
        assertEquals(720, backend.lastBody!!.getInt("width"))
        assertEquals(1280, backend.lastBody!!.getInt("height"))
        assertEquals(320, backend.lastBody!!.getInt("dpi"))
        assertTrue(String(resp.body).contains("\"displayId\":2"))
    }

    @Test
    fun postWithEmptyBodyPassesEmptyJsonObject() {
        val backend = FakeBackend()
        val resp = DisplayApiRouter.route(req("POST", "/displays/create"), backend)!!
        assertEquals(200, resp.status)
        assertEquals(0, backend.lastBody!!.length())
    }

    @Test
    fun invalidJsonReturns400() {
        val backend = FakeBackend()
        val resp = DisplayApiRouter.route(req("POST", "/displays/create", body = "{not json"), backend)!!
        assertEquals(400, resp.status)
        assertTrue(String(resp.body).contains("\"ok\":false"))
        assertTrue(String(resp.body).contains("JSON"))
        assertTrue(backend.calls.isEmpty())
    }

    @Test
    fun wrongMethodReturns405() {
        val backend = FakeBackend()
        val get = DisplayApiRouter.route(req("GET", "/displays/create"), backend)!!
        assertEquals(405, get.status)
        assertTrue(String(get.body).contains("POST"))
        val post = DisplayApiRouter.route(req("POST", "/displays"), backend)!!
        assertEquals(405, post.status)
        assertTrue(String(post.body).contains("GET"))
    }

    @Test
    fun unknownPathReturnsNullSoServerCanUseLegacyHandlers() {
        val backend = FakeBackend()
        assertNull(DisplayApiRouter.route(req("GET", "/health"), backend))
        assertNull(DisplayApiRouter.route(req("GET", "/wake"), backend))
        assertNull(DisplayApiRouter.route(req("GET", "/"), backend))
    }

    @Test
    fun optionsReturns204ForCorsPreflight() {
        val backend = FakeBackend()
        val resp = DisplayApiRouter.route(req("OPTIONS", "/displays/create"), backend)!!
        assertEquals(204, resp.status)
        assertEquals(0, resp.body.size)
    }

    @Test
    fun destroyLaunchInputAndStreamRouteToBackendWithStatusCodes() {
        val backend = FakeBackend()

        val destroy = DisplayApiRouter.route(req("POST", "/displays/destroy", body = """{"displayId":2}"""), backend)!!
        assertEquals(200, destroy.status)
        assertEquals(2, backend.lastBody!!.getInt("displayId"))

        val launch = DisplayApiRouter.route(
            req("POST", "/displays/launch", body = """{"displayId":9,"packageName":"com.android.settings"}"""),
            backend
        )!!
        assertEquals(404, launch.status)
        assertEquals("Not Found", launch.reason)
        assertTrue(String(launch.body).contains("가상화면 #9"))

        val input = DisplayApiRouter.route(
            req("POST", "/displays/input", body = """{"displayId":2,"type":"tap","x":0.5,"y":0.5}"""),
            backend
        )!!
        assertEquals(200, input.status)
        assertEquals("tap", backend.lastBody!!.getString("type"))

        val stream = DisplayApiRouter.route(
            req("POST", "/displays/stream", body = """{"displayId":2,"action":"start"}"""),
            backend
        )!!
        assertEquals(200, stream.status)
        assertEquals("start", backend.lastBody!!.getString("action"))
    }

    @Test
    fun screenshotValidatesDisplayIdAndSupportsRawJpeg() {
        val backend = FakeBackend()
        val missing = DisplayApiRouter.route(req("GET", "/displays/screenshot"), backend)!!
        assertEquals(400, missing.status)
        assertTrue(String(missing.body).contains("displayId"))

        val bad = DisplayApiRouter.route(req("GET", "/displays/screenshot", mapOf("displayId" to "0")), backend)!!
        assertEquals(400, bad.status)

        val json = DisplayApiRouter.route(
            req("GET", "/displays/screenshot", mapOf("displayId" to "2")), backend
        )!!
        assertEquals(200, json.status)
        assertTrue(String(json.body).contains("base64"))
        assertTrue(backend.calls.contains("screenshot:2:raw=false"))

        val raw = DisplayApiRouter.route(
            req("GET", "/displays/screenshot", mapOf("displayId" to "2", "raw" to "1")), backend
        )!!
        assertEquals(200, raw.status)
        assertEquals("image/jpeg", raw.contentType)
        assertEquals(listOf<Byte>(1, 2, 3), raw.body.toList())
        assertTrue(backend.calls.contains("screenshot:2:raw=true"))

        val post = DisplayApiRouter.route(req("POST", "/displays/screenshot", mapOf("displayId" to "2")), backend)!!
        assertEquals(405, post.status)
    }

    @Test
    fun backendExceptionBecomes500Json() {
        val backend = object : DisplayBackend by FakeBackend() {
            override fun createDisplay(body: JSONObject): ApiResult = throw IllegalStateException("boom")
        }
        val resp = DisplayApiRouter.route(req("POST", "/displays/create", body = "{}"), backend)!!
        assertEquals(500, resp.status)
        assertTrue(String(resp.body).contains("boom"))
        assertTrue(String(resp.body).contains("\"ok\":false"))
    }

    @Test
    fun queryParserDecodesPairsAndFlags() {
        val q = HttpParse.parseQuery("displayId=2&raw=1&name=%EA%B0%80%EC%83%81&flag")
        assertEquals("2", q["displayId"])
        assertEquals("1", q["raw"])
        assertEquals("가상", q["name"])
        assertEquals("", q["flag"])
        assertTrue(HttpParse.parseQuery("").isEmpty())
        val request = HttpRequest("GET", "/x", q, mapOf("content-type" to "application/json"), "")
        assertEquals(2, request.queryInt("displayId"))
        assertTrue(request.queryFlag("raw"))
        assertTrue(request.queryFlag("flag"))
        assertEquals("application/json", request.header("Content-Type"))
    }

    @Test
    fun errorJsonEscapesQuotes() {
        val s = DisplayApiRouter.errorJson("say \"hi\"")
        assertNotNull(JSONObject(s).optString("error"))
        assertEquals("say \"hi\"", JSONObject(s).getString("error"))
        assertEquals(false, JSONObject(s).getBoolean("ok"))
    }
}
