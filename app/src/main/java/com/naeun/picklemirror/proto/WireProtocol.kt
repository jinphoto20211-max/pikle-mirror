package com.naeun.picklemirror.proto

/**
 * 공기계(송신) → 메인폰(뷰어) WebSocket **바이너리 프레임** 규격.
 *
 * 모든 새 프레임은 1바이트 타입 헤더로 시작한다:
 *
 * ```
 * 0x01 JPEG            [0x01][JPEG 바이트...]
 * 0x02 H.264 Config    [0x02][SPS/PPS Annex-B 바이트...]
 * 0x03 H.264 AU        [0x03][flags 1B][pts 8B big-endian][Annex-B AU...]
 * ```
 *
 * - v0.1.5 이전 송신기는 헤더 없이 **raw JPEG**(SOI `FF D8` 로 시작)을 보냈다.
 *   그래서 [parse] 는 `FF D8` 로 시작하는 덩어리를 예전 JPEG 로 알아본다.
 *   (새 송신기는 JPEG 도 `0x01` 을 붙여 보내고, 새 뷰어는 두 경우를 모두 받는다.)
 * - flags 의 bit0 = IDR(키프레임).
 *
 * Android 의존성이 없는 순수 Kotlin 이라 단위 테스트로 그대로 검증한다.
 */
object WireProtocol {

    const val TYPE_JPEG = 0x01
    const val TYPE_H264_CONFIG = 0x02
    const val TYPE_H264_AU = 0x03

    /** AU 헤더 길이: type(1) + flags(1) + pts(8) */
    const val AU_HEADER_SIZE = 10

    /** flags bit0 — IDR 키프레임 */
    const val FLAG_KEY_FRAME = 0x01

    /** 파싱 결과. */
    sealed class Parsed {
        /** [data] 는 헤더를 뺀 순수 JPEG 바이트. seekable/헤더 없는 예전 프레임도 이쪽. */
        data class Jpeg(val data: ByteArray) : Parsed()

        /** [data] 는 SPS/PPS Annex-B 바이트(4바이트 start code 로 정규화된 형태를 기대). */
        data class Config(val data: ByteArray) : Parsed()

        /** H.264 접근 단위(Access Unit). */
        data class AccessUnit(val data: ByteArray, val keyFrame: Boolean, val ptsUs: Long) : Parsed()
    }

    /** JPEG 프레임 (타입 헤더 포함). */
    fun jpegFrame(jpeg: ByteArray): ByteArray {
        val out = ByteArray(jpeg.size + 1)
        out[0] = TYPE_JPEG.toByte()
        System.arraycopy(jpeg, 0, out, 1, jpeg.size)
        return out
    }

    /** SPS/PPS 설정 프레임 (타입 헤더 포함). */
    fun configFrame(config: ByteArray): ByteArray {
        val out = ByteArray(config.size + 1)
        out[0] = TYPE_H264_CONFIG.toByte()
        System.arraycopy(config, 0, out, 1, config.size)
        return out
    }

    /** H.264 접근 단위 프레임 (타입 헤더 + flags + pts 포함). */
    fun accessUnitFrame(au: ByteArray, keyFrame: Boolean, ptsUs: Long): ByteArray {
        val out = ByteArray(AU_HEADER_SIZE + au.size)
        out[0] = TYPE_H264_AU.toByte()
        out[1] = if (keyFrame) FLAG_KEY_FRAME.toByte() else 0
        var v = ptsUs
        for (i in 0 until 8) {
            out[2 + i] = ((v ushr (56 - 8 * i)) and 0xFF).toByte()
        }
        System.arraycopy(au, 0, out, AU_HEADER_SIZE, au.size)
        return out
    }

    /** 헤더 없는 v0.1.5 이전 JPEG(SOI `FF D8`)인지. */
    fun isLegacyJpeg(bytes: ByteArray): Boolean =
        bytes.size >= 2 &&
            bytes[0] == 0xFF.toByte() &&
            bytes[1] == 0xD8.toByte()

    /** 첫 바이트 타입. 예전 raw JPEG 이면 [TYPE_JPEG], 알 수 없으면 -1. */
    fun typeOf(bytes: ByteArray): Int {
        if (bytes.isEmpty()) return -1
        if (isLegacyJpeg(bytes)) return TYPE_JPEG
        return when (bytes[0].toInt() and 0xFF) {
            TYPE_JPEG, TYPE_H264_CONFIG, TYPE_H264_AU -> bytes[0].toInt() and 0xFF
            else -> -1
        }
    }

    /** 들어온 바이너리를 해석한다. 알 수 없는 형식(예: 잘린 덩어리)이면 null. */
    fun parse(bytes: ByteArray): Parsed? {
        if (bytes.isEmpty()) return null
        if (isLegacyJpeg(bytes)) return Parsed.Jpeg(bytes)
        return when (bytes[0].toInt() and 0xFF) {
            TYPE_JPEG -> {
                if (bytes.size <= 1) null else Parsed.Jpeg(bytes.copyOfRange(1, bytes.size))
            }
            TYPE_H264_CONFIG -> {
                if (bytes.size <= 1) null else Parsed.Config(bytes.copyOfRange(1, bytes.size))
            }
            TYPE_H264_AU -> {
                if (bytes.size <= AU_HEADER_SIZE) {
                    null
                } else {
                    val key = (bytes[1].toInt() and FLAG_KEY_FRAME) != 0
                    var pts = 0L
                    for (i in 0 until 8) {
                        pts = (pts shl 8) or (bytes[2 + i].toLong() and 0xFF)
                    }
                    Parsed.AccessUnit(
                        data = bytes.copyOfRange(AU_HEADER_SIZE, bytes.size),
                        keyFrame = key,
                        ptsUs = pts
                    )
                }
            }
            else -> null
        }
    }
}
