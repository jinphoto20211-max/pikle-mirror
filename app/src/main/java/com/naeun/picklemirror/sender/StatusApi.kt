package com.naeun.picklemirror.sender

import com.naeun.picklemirror.shizuku.VirtualDisplayInfo

/**
 * v0.2.2: `GET /status` 응답 JSON 생성 (순수 Kotlin — 단위 테스트 대상).
 *
 * 권한 · 연결 · 스트리밍 상태를 한 번에 돌려주는 경량 HTTP API.
 * 외부 에이전트가 curl 로 공기계 상태를 확인할 때 쓴다.
 *
 * v0.3.0-poc: Shizuku PoC 상태(`shizukuReady`, `virtualDisplays` 등)를 추가로 노출한다.
 */
object StatusApi {

    const val VERSION = "0.3.0-poc"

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
        viewerName: String,
        shizukuInstalled: Boolean = false,
        shizukuPermission: Boolean = false,
        shizukuReady: Boolean = false,
        shizukuUid: Int = 0,
        virtualDisplays: List<VirtualDisplayInfo> = emptyList(),
        virtualStreaming: Boolean = false,
        virtualPort: Int = 0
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
        // ---- v0.3.0-poc: Shizuku 가상화면 PoC 상태 ----
        append(",\"shizukuInstalled\":").append(shizukuInstalled)
        append(",\"shizukuPermission\":").append(shizukuPermission)
        append(",\"shizukuReady\":").append(shizukuReady)
        append(",\"shizukuUid\":").append(shizukuUid)
        append(",\"virtualDisplays\":[")
        for ((i, d) in virtualDisplays.withIndex()) {
            if (i > 0) append(",")
            append(virtualDisplayJson(d))
        }
        append("]")
        append(",\"virtualStreaming\":").append(virtualStreaming)
        append(",\"virtualPort\":").append(virtualPort)
        append("}")
    }

    /** 가상화면 한 개의 JSON (문서 순서 고정 — 테스트·에이전트 파싱 친화적) */
    fun virtualDisplayJson(d: VirtualDisplayInfo): String = buildString {
        append("{")
        append("\"displayId\":").append(d.displayId)
        append(",\"slot\":").append(d.slot)
        append(",\"channel\":").append(jsonString(d.channel))
        append(",\"name\":").append(jsonString(d.name))
        append(",\"width\":").append(d.width)
        append(",\"height\":").append(d.height)
        append(",\"dpi\":").append(d.dpi)
        append(",\"orientation\":").append(jsonString(d.orientation))
        append(",\"streaming\":").append(d.streaming)
        append(",\"port\":").append(d.port)
        append(",\"clients\":").append(d.clients)
        append(",\"streamInfo\":").append(jsonString(d.streamInfo))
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
