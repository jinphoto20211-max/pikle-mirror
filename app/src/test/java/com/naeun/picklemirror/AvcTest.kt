package com.naeun.picklemirror

import com.naeun.picklemirror.proto.Avc
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * SPS/PPS 분리와 SPS 해석.
 *
 * 벡터는 ffmpeg(libx264)로 실제 인코딩한 SPS/PPS 다 — emulation prevention(`00 00 03`)과
 * 프레임 크롭이 그대로 들어 있어 실기 인코더 출력과 같은 조건이다.
 */
class AvcTest {

    private fun hex(s: String): ByteArray {
        val clean = s.replace(" ", "")
        val out = ByteArray(clean.length / 2)
        for (i in out.indices) {
            out[i] = clean.substring(i * 2, i * 2 + 2).toInt(16).toByte()
        }
        return out
    }

    // 720x1560 High profile (1560 은 16의 배수가 아니어서 하단 크롭이 들어 있다)
    private val sps720 = hex("67640020acd940b40c5f97011000000300100000030320f1831960")
    private val pps720 = hex("68ebe3cb22c0")

    // 1080x2340 Baseline
    private val sps1080 = hex("6742c032d900440127e59f011000000300100000030320f1832480")
    private val pps1080 = hex("68cb83cb20")

    // 640x480 Baseline
    private val sps640 = hex("6742c01ed900a03db011000003000100000300320f162e48")

    // 480x1040 High
    private val sps480 = hex("6764001facd941e020ec0440000003004000000c83c60c6580")

    private fun annexB(vararg nals: ByteArray): ByteArray {
        val out = ArrayList<Byte>()
        for (nal in nals) {
            out.add(0); out.add(0); out.add(0); out.add(1)
            for (b in nal) out.add(b)
        }
        return out.toByteArray()
    }

    @Test
    fun splitsAnnexBWithThreeAndFourByteStartCodes() {
        val stream = byteArrayOf(
            0, 0, 0, 1, 0x67, 0x11, 0x22,   // SPS (4바이트)
            0, 0, 1, 0x68.toByte(), 0x33,   // PPS (3바이트)
            0, 0, 1, 0x65, 0x44, 0x55        // IDR (3바이트)
        )
        val nals = Avc.splitAnnexB(stream)
        assertEquals(3, nals.size)
        assertEquals(Avc.NAL_SPS, Avc.nalType(nals[0]))
        assertEquals(Avc.NAL_PPS, Avc.nalType(nals[1]))
        assertEquals(Avc.NAL_IDR, Avc.nalType(nals[2]))
        assertArrayEquals(byteArrayOf(0x67, 0x11, 0x22), nals[0])
        assertArrayEquals(byteArrayOf(0x68.toByte(), 0x33), nals[1])
        assertArrayEquals(byteArrayOf(0x65, 0x44, 0x55), nals[2])
    }

    @Test
    fun findsSpsAndPpsInMixedCsd() {
        val csd = annexB(sps720, pps720)
        assertNotNull(Avc.findNal(csd, Avc.NAL_SPS))
        assertNotNull(Avc.findNal(csd, Avc.NAL_PPS))
        assertNull(Avc.findNal(csd, Avc.NAL_IDR))
    }

    @Test
    fun normalizesConfigToFourByteStartCodes() {
        // 3바이트 start code 로 들어온 CSD 도 4바이트로 정규화된다.
        val threeByte = byteArrayOf(
            0, 0, 1, 0x67, 0x42, 0x11,
            0, 0, 1, 0x68, 0xCE.toByte()
        )
        val normalized = Avc.normalizeConfig(threeByte)
        assertArrayEquals(
            byteArrayOf(0, 0, 0, 1, 0x67, 0x42, 0x11, 0, 0, 0, 1, 0x68.toByte(), 0xCE.toByte()),
            normalized
        )
    }

    @Test
    fun normalizeReturnsInputWhenNoSps() {
        val junk = byteArrayOf(1, 2, 3, 4)
        assertArrayEquals(junk, Avc.normalizeConfig(junk))
    }

    @Test
    fun readsVideoSizeFromRealSpsVectors() {
        assertEquals(720 to 1560, Avc.sizeFromSps(sps720))
        assertEquals(1080 to 2340, Avc.sizeFromSps(sps1080))
        assertEquals(640 to 480, Avc.sizeFromSps(sps640))
        assertEquals(480 to 1040, Avc.sizeFromSps(sps480))
    }

    @Test
    fun readsVideoSizeFromConfig() {
        assertEquals(720 to 1560, Avc.sizeFromConfig(annexB(sps720, pps720)))
        assertEquals(1080 to 2340, Avc.sizeFromConfig(annexB(sps1080, pps1080)))
    }

    @Test
    fun rejectsNonSpsPayloads() {
        assertNull(Avc.sizeFromSps(pps720))
        assertNull(Avc.sizeFromSps(byteArrayOf(0x65, 1, 2, 3)))
        assertNull(Avc.sizeFromSps(ByteArray(0)))
        assertNull(Avc.sizeFromConfig(byteArrayOf(0, 0, 0, 1, 0x68.toByte(), 1)))
    }

    @Test
    fun keyFrameDetectionUsesNalType5() {
        val idr = annexB(byteArrayOf(0x65, 1, 2, 3))
        val pFrame = annexB(byteArrayOf(0x41, 1, 2, 3))
        assertTrue(Avc.isKeyFrame(idr))
        assertFalse(Avc.isKeyFrame(pFrame))
    }

    @Test
    fun spsAndPpsWithStartCodeForDecoderFormat() {
        val csd = annexB(sps720, pps720)
        val csd0 = Avc.spsWithStartCode(csd)
        val csd1 = Avc.ppsWithStartCode(csd)
        assertNotNull(csd0)
        assertNotNull(csd1)
        assertArrayEquals(byteArrayOf(0, 0, 0, 1), csd0!!.copyOfRange(0, 4))
        assertArrayEquals(sps720, csd0.copyOfRange(4, csd0.size))
        assertArrayEquals(sps720, Avc.findNal(csd0, Avc.NAL_SPS))
    }
}
