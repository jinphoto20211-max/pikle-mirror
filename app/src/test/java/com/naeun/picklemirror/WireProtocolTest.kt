package com.naeun.picklemirror

import com.naeun.picklemirror.proto.WireProtocol
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** 0.2.0 WebSocket 바이너리 프레이밍: 타입 헤더 / 예전 JPEG 호환 / AU 헤더. */
class WireProtocolTest {

    private val jpeg = byteArrayOf(0xFF.toByte(), 0xD8.toByte(), 0xFF.toByte(), 0xE0.toByte(), 1, 2, 3)

    @Test
    fun jpegFrameHasTypeHeaderAndRoundTrips() {
        val framed = WireProtocol.jpegFrame(jpeg)
        assertEquals(jpeg.size + 1, framed.size)
        assertEquals(WireProtocol.TYPE_JPEG, framed[0].toInt() and 0xFF)

        val parsed = WireProtocol.parse(framed)
        assertTrue(parsed is WireProtocol.Parsed.Jpeg)
        assertArrayEquals(jpeg, (parsed as WireProtocol.Parsed.Jpeg).data)
    }

    @Test
    fun legacyRawJpegFromV015IsStillUnderstood() {
        // v0.1.5 송신기는 헤더 없이 SOI(FF D8)로 시작하는 JPEG 를 그대로 보냈다.
        assertTrue(WireProtocol.isLegacyJpeg(jpeg))
        val parsed = WireProtocol.parse(jpeg)
        assertTrue(parsed is WireProtocol.Parsed.Jpeg)
        assertArrayEquals(jpeg, (parsed as WireProtocol.Parsed.Jpeg).data)
        assertEquals(WireProtocol.TYPE_JPEG, WireProtocol.typeOf(jpeg))
    }

    @Test
    fun configFrameCarriesSpsAndPps() {
        val config = byteArrayOf(0, 0, 0, 1, 0x67, 0x42, 0, 0, 0, 1, 0x68, 0xCE.toByte())
        val framed = WireProtocol.configFrame(config)
        assertEquals(WireProtocol.TYPE_H264_CONFIG, framed[0].toInt() and 0xFF)

        val parsed = WireProtocol.parse(framed)
        assertTrue(parsed is WireProtocol.Parsed.Config)
        assertArrayEquals(config, (parsed as WireProtocol.Parsed.Config).data)
    }

    @Test
    fun accessUnitCarriesFlagsAndPts() {
        val au = byteArrayOf(0, 0, 0, 1, 0x65, 0x11, 0x22)
        val pts = 1_234_567_890_123L
        val framed = WireProtocol.accessUnitFrame(au, keyFrame = true, ptsUs = pts)

        assertEquals(WireProtocol.AU_HEADER_SIZE + au.size, framed.size)
        assertEquals(WireProtocol.TYPE_H264_AU, framed[0].toInt() and 0xFF)
        assertEquals(WireProtocol.FLAG_KEY_FRAME, framed[1].toInt() and 0xFF)

        val parsed = WireProtocol.parse(framed)
        assertTrue(parsed is WireProtocol.Parsed.AccessUnit)
        parsed as WireProtocol.Parsed.AccessUnit
        assertArrayEquals(au, parsed.data)
        assertEquals(pts, parsed.ptsUs)
        assertTrue(parsed.keyFrame)
    }

    @Test
    fun nonKeyAccessUnitClearsFlagBit() {
        val framed = WireProtocol.accessUnitFrame(byteArrayOf(0, 0, 0, 1, 0x41), keyFrame = false, ptsUs = 0)
        val parsed = WireProtocol.parse(framed) as WireProtocol.Parsed.AccessUnit
        assertFalse(parsed.keyFrame)
        assertEquals(0L, parsed.ptsUs)
    }

    @Test
    fun shortOrUnknownFramesAreRejected() {
        assertNull(WireProtocol.parse(byteArrayOf()))
        assertNull(WireProtocol.parse(byteArrayOf(WireProtocol.TYPE_JPEG.toByte())))
        // AU 인데 헤더만 있고 본문이 없는 경우
        assertNull(WireProtocol.parse(ByteArray(WireProtocol.AU_HEADER_SIZE).also {
            it[0] = WireProtocol.TYPE_H264_AU.toByte()
        }))
        // 알 수 없는 타입 (예: v0.1.5 뷰어가 새 프레임을 받았을 때)
        assertEquals(-1, WireProtocol.typeOf(byteArrayOf(0x7F, 1, 2)))
        assertNull(WireProtocol.parse(byteArrayOf(0x7F, 1, 2)))
    }

    @Test
    fun typeByteIsNotConfusedWithJpegSoi() {
        // 타입 헤더가 붙은 JPEG 를 예전 JPEG 로 오인하면 안 된다(SOI 검사는 첫 두 바이트).
        val framed = WireProtocol.jpegFrame(jpeg)
        assertEquals(WireProtocol.TYPE_JPEG, WireProtocol.typeOf(framed))
        // 0x01 로 시작하는 덩어리는 legacy 로 보지 않는다.
        assertFalse(WireProtocol.isLegacyJpeg(framed))
    }
}
