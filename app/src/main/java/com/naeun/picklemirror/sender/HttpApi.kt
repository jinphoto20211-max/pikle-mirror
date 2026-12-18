package com.naeun.picklemirror.sender

import java.net.URLDecoder

/**
 * v0.3.0-poc: 외부 에이전트·미니PC(u2/ADB)·하마뮤즈가 쓰는 HTTP API 의 공용 모델 (순수 Kotlin — 단위 테스트 대상).
 *
 * MirrorWsServer 가 같은 포트에서 WebSocket 스트림과 HTTP API 를 함께 받는다.
 */
data class HttpRequest(
    val method: String,
    val path: String,
    val query: Map<String, String>,
    val headers: Map<String, String>,
    val body: String
) {
    fun header(name: String): String? = headers[name.lowercase()]
    fun queryInt(name: String): Int? = query[name]?.trim()?.toIntOrNull()
    fun queryFlag(name: String): Boolean {
        val v = query[name]?.trim()?.lowercase() ?: return false
        return v == "1" || v == "true" || v == "yes" || v == "on" || v.isEmpty()
    }
}

data class HttpResponse(
    val status: Int,
    val reason: String,
    val body: ByteArray,
    val contentType: String = JSON_TYPE
) {
    companion object {
        const val JSON_TYPE = "application/json; charset=utf-8"
        const val JPEG_TYPE = "image/jpeg"

        fun json(status: Int, json: String): HttpResponse =
            HttpResponse(status, HttpStatus.reason(status), json.toByteArray(Charsets.UTF_8), JSON_TYPE)

        fun text(status: Int, text: String): HttpResponse =
            HttpResponse(status, HttpStatus.reason(status), text.toByteArray(Charsets.UTF_8), "text/plain; charset=utf-8")

        fun raw(status: Int, bytes: ByteArray, contentType: String): HttpResponse =
            HttpResponse(status, HttpStatus.reason(status), bytes, contentType)

        fun empty(status: Int): HttpResponse =
            HttpResponse(status, HttpStatus.reason(status), ByteArray(0), JSON_TYPE)
    }
}

object HttpStatus {
    fun reason(code: Int): String = when (code) {
        200 -> "OK"
        201 -> "Created"
        202 -> "Accepted"
        204 -> "No Content"
        400 -> "Bad Request"
        401 -> "Unauthorized"
        403 -> "Forbidden"
        404 -> "Not Found"
        405 -> "Method Not Allowed"
        409 -> "Conflict"
        413 -> "Payload Too Large"
        500 -> "Internal Server Error"
        501 -> "Not Implemented"
        503 -> "Service Unavailable"
        else -> if (code in 200..299) "OK" else "Error"
    }
}

object HttpParse {

    /** "displayId=2&raw=1" → map (URL 디코딩, 마지막 값 우선) */
    fun parseQuery(raw: String): Map<String, String> {
        if (raw.isBlank()) return emptyMap()
        val out = LinkedHashMap<String, String>()
        for (part in raw.split('&')) {
            if (part.isEmpty()) continue
            val i = part.indexOf('=')
            val key = if (i >= 0) part.substring(0, i) else part
            val value = if (i >= 0) part.substring(i + 1) else ""
            val dk = decode(key)
            val dv = decode(value)
            out[dk] = dv
        }
        return out
    }

    private fun decode(v: String): String = try {
        URLDecoder.decode(v, "UTF-8")
    } catch (e: Exception) {
        v
    }
}
