package com.naeun.picklemirror.shizuku

import com.naeun.picklemirror.sender.HttpRequest
import com.naeun.picklemirror.sender.HttpResponse
import com.naeun.picklemirror.sender.HttpStatus
import com.naeun.picklemirror.sender.StatusApi
import org.json.JSONObject

/**
 * v0.3.0-poc: 외부 에이전트·미니PC(ADB/Tailscale)용 가상화면 HTTP API 라우터 (순수 Kotlin — 단위 테스트 대상).
 *
 * 엔드포인트 (제어 포트 = 기본 8766, 두 번째 가상화면 스트림 포트 8767 에서도 같은 API 응답):
 *   GET  /status                          → 전체 상태 + shizukuReady + virtualDisplays
 *   GET  /displays                        → 활성 가상화면 목록(displayId·크기·DPI·방향·포트·채널)
 *   POST /displays/create                 → {"width":720,"height":1280,"dpi":320,"name":"..."} 가상화면 생성
 *   POST /displays/destroy                → {"displayId":2} 가상화면 해제
 *   POST /displays/launch                 → {"displayId":2,"packageName":"com.android.settings"} 앱 실행
 *   POST /displays/input                  → {"displayId":2,"type":"tap|swipe|key","x":..,"y":..} 입력 주입
 *   POST /displays/stream                 → {"displayId":2,"action":"start"|"stop"} H.264 스트림 시작/중지
 *   GET  /displays/screenshot?displayId=2 → 스크린샷 JSON(base64 JPEG), &raw=1 이면 image/jpeg 원본
 *
 * 알 수 없는 경로는 null 을 돌려주어 서버의 기존 처리(/health · /wake · /status)로 넘긴다.
 */
data class ApiResult(
    val ok: Boolean,
    val json: String,
    val status: Int = if (ok) 200 else 400,
    val rawBytes: ByteArray? = null,
    val contentType: String? = null
)

interface DisplayBackend {
    fun statusJson(): String
    fun displaysJson(): String
    fun createDisplay(body: JSONObject): ApiResult
    fun destroyDisplay(body: JSONObject): ApiResult
    fun launchApp(body: JSONObject): ApiResult
    fun input(body: JSONObject): ApiResult
    fun stream(body: JSONObject): ApiResult
    fun screenshot(displayId: Int, raw: Boolean): ApiResult
}

object DisplayApiRouter {

    fun errorJson(message: String): String =
        "{\"ok\":false,\"error\":${StatusApi.jsonString(message)}}"

    fun route(req: HttpRequest, backend: DisplayBackend): HttpResponse? {
        val method = req.method.uppercase()
        if (method == "OPTIONS") return HttpResponse.empty(204)
        return when (req.path) {
            "/status" ->
                if (method == "GET" || method == "HEAD") json(200, backend.statusJson())
                else methodNotAllowed("GET")
            "/displays" ->
                if (method == "GET" || method == "HEAD") json(200, backend.displaysJson())
                else methodNotAllowed("GET")
            "/displays/create" -> post(req, "POST") { body -> backend.createDisplay(body) }
            "/displays/destroy" -> post(req, "POST") { body -> backend.destroyDisplay(body) }
            "/displays/launch" -> post(req, "POST") { body -> backend.launchApp(body) }
            "/displays/input" -> post(req, "POST") { body -> backend.input(body) }
            "/displays/stream" -> post(req, "POST") { body -> backend.stream(body) }
            "/displays/screenshot" -> screenshot(req, backend)
            else -> null
        }
    }

    private fun post(req: HttpRequest, method: String, fn: (JSONObject) -> ApiResult): HttpResponse {
        if (req.method.uppercase() != method) return methodNotAllowed(method)
        val json = try {
            if (req.body.isBlank()) JSONObject() else JSONObject(req.body)
        } catch (e: Exception) {
            return HttpResponse.json(
                400,
                errorJson("JSON 본문을 해석할 수 없어요: ${e.message ?: e.javaClass.simpleName}")
            )
        }
        val result = try {
            fn(json)
        } catch (t: Throwable) {
            return HttpResponse.json(
                500,
                errorJson("처리 중 오류: ${t.javaClass.simpleName}: ${t.message}")
            )
        }
        return toResponse(result)
    }

    private fun screenshot(req: HttpRequest, backend: DisplayBackend): HttpResponse {
        val method = req.method.uppercase()
        if (method != "GET" && method != "HEAD") return methodNotAllowed("GET")
        val displayId = req.query["displayId"]?.trim()?.toIntOrNull()
            ?: return HttpResponse.json(400, errorJson("displayId 쿼리 파라미터가 필요해요 (예: /displays/screenshot?displayId=2)"))
        if (displayId <= 0) {
            return HttpResponse.json(400, errorJson("displayId 는 1 이상이어야 해요"))
        }
        val raw = req.queryFlag("raw") || req.query["format"]?.lowercase() == "jpeg"
        val result = try {
            backend.screenshot(displayId, raw)
        } catch (t: Throwable) {
            return HttpResponse.json(
                500,
                errorJson("스크린샷 처리 중 오류: ${t.javaClass.simpleName}: ${t.message}")
            )
        }
        return toResponse(result)
    }

    private fun toResponse(result: ApiResult): HttpResponse {
        val raw = result.rawBytes
        if (raw != null) {
            return HttpResponse.raw(result.status, raw, result.contentType ?: HttpResponse.JPEG_TYPE)
        }
        return HttpResponse.json(result.status, result.json)
    }

    private fun json(status: Int, body: String): HttpResponse = HttpResponse.json(status, body)

    private fun methodNotAllowed(allowed: String): HttpResponse =
        HttpResponse.json(405, "{\"ok\":false,\"error\":\"use $allowed\"}")

    /** 상태 코드에 맞는 reason 을 붙여 ApiResult 를 만든다 */
    fun result(ok: Boolean, json: String, errorStatus: Int = 400): ApiResult =
        ApiResult(ok, json, if (ok) 200 else errorStatus)

    fun statusReason(code: Int): String = HttpStatus.reason(code)
}
