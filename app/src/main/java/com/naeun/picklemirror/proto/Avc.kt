package com.naeun.picklemirror.proto

/**
 * H.264(avc) 비트스트림 도우미 — Android 의존성 없는 순수 Kotlin.
 *
 * - MediaCodec 인코더가 주는 CSD/SPS/PPS/접근 단위는 **Annex-B**(`00 00 01` start code) 형식이다.
 * - 뷰어는 이 중 SPS 만 해석해 영상 크기(가로·세로)를 미리 알 수 있다.
 *   → TextureView 를 영상 비율에 맞춰 배치하고, 터치 좌표의 레터박스 보정에 쓴다.
 */
object Avc {

    const val NAL_SLICE = 1
    const val NAL_IDR = 5
    const val NAL_SPS = 7
    const val NAL_PPS = 8

    private val START_CODE = byteArrayOf(0, 0, 0, 1)

    /**
     * Annex-B 스트림을 NAL 단위로 자른다. 반환값은 **start code 를 뺀** NAL 본문이다.
     * 3바이트(`00 00 01`)와 4바이트(`00 00 00 01`) start code 를 모두 받는다.
     */
    fun splitAnnexB(data: ByteArray): List<ByteArray> {
        val out = ArrayList<ByteArray>()
        var i = 0
        var nalStart = -1
        while (i < data.size) {
            if (isStartCode3(data, i)) {
                if (nalStart >= 0 && i > nalStart) {
                    out.add(data.copyOfRange(nalStart, i))
                }
                i += 3
                nalStart = i
                continue
            }
            i++
        }
        if (nalStart in 0 until data.size) {
            out.add(data.copyOfRange(nalStart, data.size))
        }
        // NAL 끝에 붙은 0 패딩(trailing_zero_8bits)과 다음 start code 앞의 0 은 잘라 낸다.
        // (RBSP 마지막 바이트는 항상 0 이 아니므로 안전하다.)
        return out.map { trimTrailingZeros(it) }.filter { it.isNotEmpty() }
    }

    private fun trimTrailingZeros(nal: ByteArray): ByteArray {
        var end = nal.size
        while (end > 1 && nal[end - 1] == 0.toByte()) end--
        return if (end == nal.size) nal else nal.copyOf(end)
    }

    private fun isStartCode3(data: ByteArray, i: Int): Boolean =
        i + 2 < data.size &&
            data[i] == 0.toByte() && data[i + 1] == 0.toByte() && data[i + 2] == 1.toByte()

    /** NAL 헤더의 nal_unit_type (하위 5비트). */
    fun nalType(nal: ByteArray): Int =
        if (nal.isEmpty()) -1 else nal[0].toInt() and 0x1F

    /** 첫 NAL 이 SPS 인지 (start code 포함/미포함 모두 허용). */
    fun findNal(data: ByteArray, type: Int): ByteArray? =
        splitAnnexB(data).firstOrNull { nalType(it) == type }

    /** start code(4바이트)를 붙인 NAL — MediaFormat csd-0/csd-1 로 넣을 때 쓴다. */
    fun withStartCode(nal: ByteArray): ByteArray {
        val out = ByteArray(START_CODE.size + nal.size)
        System.arraycopy(START_CODE, 0, out, 0, START_CODE.size)
        System.arraycopy(nal, 0, out, START_CODE.size, nal.size)
        return out
    }

    /**
     * 인코더가 준 CSD(또는 SPS·PPS 덩어리)를 `[00 00 00 01 SPS][00 00 00 01 PPS]` 로 정규화한다.
     * SPS/PPS 를 못 찾으면 원본을 그대로 돌려준다 (뷰어가 알아서 판단).
     */
    fun normalizeConfig(raw: ByteArray): ByteArray {
        val sps = findNal(raw, NAL_SPS)
        val pps = findNal(raw, NAL_PPS)
        if (sps == null) return raw
        val a = withStartCode(sps)
        if (pps == null) return a
        val b = withStartCode(pps)
        val out = ByteArray(a.size + b.size)
        System.arraycopy(a, 0, out, 0, a.size)
        System.arraycopy(b, 0, out, a.size, b.size)
        return out
    }

    /** 설정 덩어리에서 SPS NAL(start code 포함). */
    fun spsWithStartCode(config: ByteArray): ByteArray? =
        findNal(config, NAL_SPS)?.let { withStartCode(it) }

    /** 설정 덩어리에서 PPS NAL(start code 포함). */
    fun ppsWithStartCode(config: ByteArray): ByteArray? =
        findNal(config, NAL_PPS)?.let { withStartCode(it) }

    /** 설정 덩어리에서 읽은 영상 크기(px). 실패하면 null. */
    fun sizeFromConfig(config: ByteArray): Pair<Int, Int>? {
        val sps = findNal(config, NAL_SPS) ?: return null
        return sizeFromSps(sps)
    }

    /** 접근 단위 안에 IDR 조각(nal_unit_type 5)이 있는지. */
    fun isKeyFrame(au: ByteArray): Boolean =
        splitAnnexB(au).any { nalType(it) == NAL_IDR }

    /**
     * SPS NAL 본문(start code 없음)에서 `(width, height)` 를 계산한다.
     * ISO/IEC 14496-10 7.3.2.1.1 시퀀스 파라미터 세트 구문을 필요한 만큼만 읽는다.
     */
    fun sizeFromSps(sps: ByteArray): Pair<Int, Int>? {
        if (sps.size < 4) return null
        if (nalType(sps) != NAL_SPS) return null
        val rbsp = unescape(sps, 1)   // nal header 1바이트 제외
        val r = BitReader(rbsp)
        return try {
            val profileIdc = r.u(8)
            r.u(8)                    // constraint_set flags + reserved
            r.u(8)                    // level_idc
            r.ue()                    // seq_parameter_set_id

            var chromaFormatIdc = 1
            var separateColourPlane = false
            if (profileIdc in HIGH_PROFILES) {
                chromaFormatIdc = r.ue()
                if (chromaFormatIdc == 3) separateColourPlane = r.u(1) != 0
                r.ue()                // bit_depth_luma_minus8
                r.ue()                // bit_depth_chroma_minus8
                r.u(1)                // qpprime_y_zero_transform_bypass_flag
                if (r.u(1) != 0) {    // seq_scaling_matrix_present_flag
                    val count = if (chromaFormatIdc != 3) 8 else 12
                    for (i in 0 until count) {
                        if (r.u(1) != 0) skipScalingList(r, if (i < 6) 16 else 64)
                    }
                }
            }

            r.ue()                    // log2_max_frame_num_minus4
            val picOrderCntType = r.ue()
            when (picOrderCntType) {
                0 -> r.ue()           // log2_max_pic_order_cnt_lsb_minus4
                1 -> {
                    r.u(1)            // delta_pic_order_always_zero_flag
                    r.se()            // offset_for_non_ref_pic
                    r.se()            // offset_for_top_to_bottom_field
                    val cycle = r.ue()
                    for (i in 0 until cycle) r.se()
                }
            }
            r.ue()                    // max_num_ref_frames
            r.u(1)                    // gaps_in_frame_num_value_allowed_flag
            val picWidthInMbs = r.ue() + 1
            val picHeightInMapUnits = r.ue() + 1
            val frameMbsOnly = r.u(1) != 0
            if (!frameMbsOnly) r.u(1)  // mb_adaptive_frame_field_flag
            r.u(1)                    // direct_8x8_inference_flag

            var cropLeft = 0
            var cropRight = 0
            var cropTop = 0
            var cropBottom = 0
            if (r.u(1) != 0) {         // frame_cropping_flag
                cropLeft = r.ue()
                cropRight = r.ue()
                cropTop = r.ue()
                cropBottom = r.ue()
            }

            val subWidthC = if (chromaFormatIdc == 1 || chromaFormatIdc == 2) 2 else 1
            val subHeightC = if (chromaFormatIdc == 1) 2 else 1
            val cropUnitX = if (separateColourPlane || chromaFormatIdc == 0) 1 else subWidthC
            val cropUnitY = if (separateColourPlane || chromaFormatIdc == 0) {
                (2 - (if (frameMbsOnly) 1 else 0)) * 1
            } else {
                subHeightC * (2 - (if (frameMbsOnly) 1 else 0))
            }

            var width = picWidthInMbs * 16 - (cropLeft + cropRight) * cropUnitX
            var height = (2 - (if (frameMbsOnly) 1 else 0)) * picHeightInMapUnits * 16 -
                (cropTop + cropBottom) * cropUnitY
            if (width <= 0 || height <= 0) return null
            // 인코더에 따라 2px 단위가 아닐 수 있다 → 짝수로 내림(디코더/뷰 비율 계산용).
            width = width and 0xFFFE
            height = height and 0xFFFE
            width to height
        } catch (e: Exception) {
            null
        }
    }

    private val HIGH_PROFILES = setOf(
        100, 110, 122, 244, 44, 83, 86, 118, 128, 138, 139, 134, 135
    )

    /** scaling_list 구문 건너뛰기. */
    private fun skipScalingList(r: BitReader, size: Int) {
        var lastScale = 8
        var nextScale = 8
        for (j in 0 until size) {
            if (nextScale != 0) {
                val delta = r.se()
                nextScale = (lastScale + delta + 256) % 256
            }
            lastScale = if (nextScale == 0) lastScale else nextScale
        }
    }

    /** emulation prevention byte(`00 00 03`)를 걷어 낸 RBSP. */
    private fun unescape(src: ByteArray, from: Int): ByteArray {
        val out = ByteArray(src.size - from)
        var n = 0
        var zeros = 0
        var i = from
        while (i < src.size) {
            val b = src[i]
            if (zeros >= 2 && b == 3.toByte()) {
                // 다음 바이트를 그대로 이어 붙인다 (0x03 은 제거)
                zeros = 0
                i++
                continue
            }
            out[n++] = b
            zeros = if (b == 0.toByte()) zeros + 1 else 0
            i++
        }
        return out.copyOf(n)
    }

    /** MSB-first 비트 리더 (u(n) / ue(v) / se(v)). */
    class BitReader(private val data: ByteArray) {
        private var bitPos = 0

        fun u(bits: Int): Int {
            var v = 0
            for (i in 0 until bits) {
                v = (v shl 1) or bit()
            }
            return v
        }

        private fun bit(): Int {
            val byteIndex = bitPos ushr 3
            if (byteIndex >= data.size) throw IndexOutOfBoundsException("SPS 비트 끝")
            val b = data[byteIndex].toInt() and 0xFF
            val shift = 7 - (bitPos and 7)
            bitPos++
            return (b ushr shift) and 1
        }

        /** 부호 없는 지수 골롬. */
        fun ue(): Int {
            var leadingZeros = 0
            while (bit() == 0) {
                leadingZeros++
                if (leadingZeros > 31) throw IllegalStateException("ue(v) 범위 초과")
            }
            if (leadingZeros == 0) return 0
            val rest = u(leadingZeros)
            return (1 shl leadingZeros) - 1 + rest
        }

        /** 부호 있는 지수 골롬. */
        fun se(): Int {
            val v = ue()
            return if (v % 2 == 1) (v + 1) / 2 else -(v / 2)
        }
    }
}
