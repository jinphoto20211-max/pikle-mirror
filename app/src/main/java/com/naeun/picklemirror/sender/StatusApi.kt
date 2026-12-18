package com.naeun.picklemirror.sender

/**
 * v0.2.2: `GET /status` 응답 JSON 생성 (순수 Kotlin — 단위 테스트 대상).
 *
 * 권한 · 연결 · 스트리밍 상태를 한 번에 돌려주는 경량 HTTP API.
 * 외부 에이전트가 curl 로 공기계 상태를 확인할 때 쓴다.
 */
object StatusApi {

    const val VERSION = "0.2.2"

    fun build(
        listening: Boolean,
        port: Int,
        clients: Int,
        streamMode: String,
        streamWidth: Int,
        streamHeight: Int,
        streamFps: Int,
        streamBitrateKbps: Int,
        streamInfo: String,
        captureSource: String,
        accessibility: Boolean,
        overlay: Boolean,
        batteryUnrestricted: Boolean,
        projectionConsent: Boolean,
        viewerName: String
    ): String = buildString {
        append("{\"ok\":true")
        append(",\"service\":\"pickle-mirror\"")
        append(",\"version\":").append(jsonString(VERSION))
        append(",\"listening\":").append(listening)
        append(",\"port\":").append(port)
        append(",\"clients\":").append(clients)
        append(",\"stream\":{")
        append("\"mode\":").append(jsonString(streamMode))
        append(",\"width\":").append(streamWidth)
        append(",\"height\":").append(streamHeight)
        append(",\"fps\":").append(streamFps)
        append(",\"bitrateKbps\":").append(streamBitrateKbps)
        append(",\"info\":").append(jsonString(streamInfo))
        append("}")
        append(",\"capture\":").append(jsonString(captureSource))
        append(",\"permissions\":{")
        append("\"accessibility\":").append(accessibility)
        append(",\"overlay\":").append(overlay)
        append(",\"batteryOptimizationIgnored\":").append(batteryUnrestricted)
        append(",\"projectionConsent\":").append(projectionConsent)
        append("}")
        append(",\"viewerName\":").append(jsonString(viewerName))
        append("}")
    }

    /** JSON 문자열 값 이스케이프 (따옴표 포함). */
    fun jsonString(value: String): String = buildString {
        append('"')
        for (c in value) {
            when (c) {
                '"' -> append("\\\"")
                '\\' -> append("\\\\")
                '\n' -> append("\\n")
                '\r' -> append("\\r")
                '\t' -> append("\\t")
                else -> {
                    if (c < ' ') append("\\u").append(c.code.toString(16).padStart(4, '0'))
                    else append(c)
                }
            }
        }
        append('"')
    }
}
