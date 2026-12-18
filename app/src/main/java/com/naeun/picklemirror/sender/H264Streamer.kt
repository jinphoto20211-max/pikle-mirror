package com.naeun.picklemirror.sender

import android.hardware.display.DisplayManager
import android.hardware.display.VirtualDisplay
import android.media.MediaCodec
import android.media.MediaCodecInfo
import android.media.MediaFormat
import android.media.projection.MediaProjection
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.util.Log
import android.view.Surface
import com.naeun.picklemirror.proto.Avc

/**
 * 0.2.0 H.264 하드웨어 인코더 (송신부).
 *
 * `MediaProjection` → `MediaCodec(video/avc)` 의 `createInputSurface()` 를
 * `VirtualDisplay` 에 **직접** 연결한다. 프레임이 GPU 안에서 인코더로 바로 들어가므로
 * (zero-copy) JPEG 처럼 매 프레임 Bitmap 변환·압축을 하지 않아도 되어 60fps 까지 낼 수 있다.
 *
 * - 인코더가 주는 SPS/PPS(`BUFFER_FLAG_CODEC_CONFIG` 또는 `INFO_OUTPUT_FORMAT_CHANGED`)를
 *   캐시해 두고, 뷰어가 붙을 때마다 [Listener.onConfig] 로 즉시 내보낸다.
 * - 새 뷰어에는 [requestSyncFrame] 으로 IDR 키프레임을 요청해 첫 화면이 바로 뜨게 한다.
 * - 화면 회전/해상도 변경은 [reconfigure] 로 **같은 VirtualDisplay** 를 유지한 채
 *   인코더만 새 크기로 갈아 끼운다 (MediaProjection 재사용 제한 회피).
 *
 * v0.3.0-poc: [projection] 대신 [externalDisplay] 를 주면 MediaProjection 없이
 * Shizuku UserService(shell UID 2000)가 만든 가상화면에 인코더 입력 Surface 를 직결한다.
 * 이때는 가상화면 소유권이 UserService 에 있으므로 stop() 은 surface 를 분리(detach)만 하고
 * 가상화면 자체는 해제하지 않는다.
 */
class H264Streamer(
    private val projection: MediaProjection?,
    private val displayName: String,
    private val dpi: Int,
    spec: Spec,
    private val listener: Listener,
    private val externalDisplay: ExternalDisplay? = null,
    private val externalDisplayId: Int = 0
) {

    /** 외부(Shizuku shell)가 만든 가상화면에 인코더 Surface 를 붙이고 떼는 어댑터 */
    interface ExternalDisplay {
        /** 가상화면 크기를 맞추고 surface 를 붙인다. 반환값은 displayId */
        fun attach(displayId: Int, surface: Surface, width: Int, height: Int, dpi: Int): Int
        /** surface 분리(가상화면은 유지) */
        fun detach(displayId: Int)
    }

    companion object {
        private const val TAG = "PickleMirrorH264"
        private const val MIME = "video/avc"

        /** 인코더 입력 버퍼 하나의 최대 크기(넉넉히) */
        private const val MAX_INPUT_SIZE = 512 * 1024
    }

    interface Listener {
        /** SPS/PPS (4바이트 start code 로 정규화된 Annex-B) */
        fun onConfig(config: ByteArray)

        /** 접근 단위 1개 (Annex-B) */
        fun onAccessUnit(data: ByteArray, keyFrame: Boolean, ptsUs: Long)

        /** 프로젝션이 시스템에서 중지됨 */
        fun onStopped(reason: String)
    }

    /** 스트리밍 해상도·속도 설정 */
    data class Spec(val width: Int, val height: Int, val fps: Int, val bitrateKbps: Int)

    var spec: Spec = normalize(spec)
        private set

    val isRunning: Boolean
        get() = running

    /** 마지막으로 받은 SPS/PPS (없으면 null) */
    @Volatile
    var config: ByteArray? = null
        private set

    /** v0.3.0-poc: 마지막 실패 원인 (화면·로그에 상세 메시지로 보여 준다) */
    @Volatile
    var lastError: String? = null
        private set

    @Volatile
    private var running = false

    private var codec: MediaCodec? = null
    private var inputSurface: Surface? = null
    private var virtualDisplay: VirtualDisplay? = null
    private var displayId: Int = 0
    private var drainThread: Thread? = null
    private var callbackRegistered = false

    private val projectionCallback = object : MediaProjection.Callback() {
        override fun onStop() {
            Log.i(TAG, "projection stopped by system")
            running = false
            stop()
            listener.onStopped("공기계 화면 캡처가 중지됐어요")
        }
    }

    private fun normalize(s: Spec) = Spec(
        width = even(s.width),
        height = even(s.height),
        fps = s.fps.coerceIn(10, 60),
        bitrateKbps = s.bitrateKbps.coerceIn(300, 40_000)
    )

    private fun even(v: Int): Int {
        val e = v and 0xFFFE
        return if (e < 16) 16 else e
    }

    // ------------------------------------------------------------ 시작/중지

    @Synchronized
    fun start(): Boolean {
        if (running) return true
        lastError = null
        return try {
            registerCallback()
            startCodec(spec)
            createDisplay()
            running = true
            startDrainThread()
            Log.i(TAG, "started ${spec.width}x${spec.height} ${spec.fps}fps ${spec.bitrateKbps}kbps")
            true
        } catch (e: Throwable) {
            Log.e(TAG, "start failed", e)
            lastError = describe(e)
            releaseAll()
            false
        }
    }

    private fun describe(e: Throwable): String =
        "${e.javaClass.simpleName}: ${e.message ?: "원인 불명"}"

    @Synchronized
    fun stop() {
        running = false
        stopDrainThread()
        releaseAll()
    }

    /**
     * 해상도·fps·비트레이트가 바뀌면 같은 VirtualDisplay 위에서 인코더만 새로 만든다.
     * 성공하면 true. 실패하면 스트리머는 멈춘 상태가 된다(호출한 쪽이 폴백 판단).
     */
    @Synchronized
    fun reconfigure(newSpec: Spec): Boolean {
        val target = normalize(newSpec)
        if (target == spec && running) return true
        Log.i(TAG, "reconfigure ${spec.width}x${spec.height} -> ${target.width}x${target.height}")
        running = false
        stopDrainThread()
        releaseCodec()
        spec = target
        config = null
        return try {
            startCodec(target)
            val ext = externalDisplay
            val display = virtualDisplay
            if (ext != null) {
                val surface = inputSurface ?: throw IllegalStateException("인코더 서피스가 없습니다")
                ext.attach(externalDisplayId, surface, target.width, target.height, dpi)
            } else if (display != null) {
                display.resize(target.width, target.height, dpi)
                display.setSurface(inputSurface)
            } else {
                createDisplay()
            }
            running = true
            startDrainThread()
            requestSyncFrame()
            true
        } catch (e: Throwable) {
            Log.e(TAG, "reconfigure failed", e)
            lastError = describe(e)
            releaseAll()
            false
        }
    }

    /** 다음 프레임을 IDR 로 만들어 달라고 요청한다 (새 뷰어가 붙었을 때). */
    fun requestSyncFrame() {
        val c = codec ?: return
        try {
            val params = Bundle()
            params.putInt(MediaCodec.PARAMETER_KEY_REQUEST_SYNC_FRAME, 0)
            c.setParameters(params)
        } catch (e: Exception) {
            Log.w(TAG, "request sync frame failed", e)
        }
    }

    /** 비트레이트만 즉시 바꾼다 (재시작 없이). */
    fun updateBitrate(kbps: Int) {
        val c = codec ?: return
        try {
            val params = Bundle()
            params.putInt(MediaCodec.PARAMETER_KEY_VIDEO_BITRATE, kbps.coerceIn(300, 40_000) * 1000)
            c.setParameters(params)
        } catch (e: Exception) {
            Log.w(TAG, "bitrate update failed", e)
        }
    }

    // ------------------------------------------------------------ 내부

    private fun registerCallback() {
        if (callbackRegistered) return
        val mp = projection ?: return
        try {
            mp.registerCallback(projectionCallback, Handler(Looper.getMainLooper()))
            callbackRegistered = true
        } catch (e: Exception) {
            Log.w(TAG, "registerCallback failed", e)
        }
    }

    private fun startCodec(target: Spec) {
        // 일부 기기는 CBR 을 받아 주지 않으므로 실패하면 기본(VBR) 모드로 다시 시도한다.
        var lastError: Throwable? = null
        for (cbr in booleanArrayOf(true, false)) {
            val format = MediaFormat.createVideoFormat(MIME, target.width, target.height).apply {
                setInteger(
                    MediaFormat.KEY_COLOR_FORMAT,
                    MediaCodecInfo.CodecCapabilities.COLOR_FormatSurface
                )
                setInteger(MediaFormat.KEY_BIT_RATE, target.bitrateKbps * 1000)
                setInteger(MediaFormat.KEY_FRAME_RATE, target.fps)
                // 1초마다 키프레임 — 새 뷰어가 늦게 붙어도 1초 안에 화면이 뜬다.
                setInteger(MediaFormat.KEY_I_FRAME_INTERVAL, 1)
                setInteger(MediaFormat.KEY_MAX_INPUT_SIZE, MAX_INPUT_SIZE)
                setInteger(
                    MediaFormat.KEY_BITRATE_MODE,
                    if (cbr) MediaCodecInfo.EncoderCapabilities.BITRATE_MODE_CBR
                    else MediaCodecInfo.EncoderCapabilities.BITRATE_MODE_VBR
                )
            }
            var c: MediaCodec? = null
            try {
                c = MediaCodec.createEncoderByType(MIME)
                c.configure(format, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE)
                val surface = c.createInputSurface()
                c.start()
                codec = c
                inputSurface = surface
                return
            } catch (e: Throwable) {
                Log.w(TAG, "configure failed (cbr=$cbr)", e)
                lastError = e
                try {
                    c?.release()
                } catch (ignored: Exception) {
                    // 무시
                }
            }
        }
        throw lastError ?: IllegalStateException("H.264 인코더를 열 수 없습니다")
    }

    private fun createDisplay() {
        val surface = inputSurface ?: throw IllegalStateException("인코더 서피스가 없습니다")
        val ext = externalDisplay
        if (ext != null) {
            displayId = ext.attach(externalDisplayId, surface, spec.width, spec.height, dpi)
            return
        }
        val mp = projection ?: throw IllegalStateException("MediaProjection 이 없습니다")
        virtualDisplay = mp.createVirtualDisplay(
            displayName,
            spec.width,
            spec.height,
            dpi,
            DisplayManager.VIRTUAL_DISPLAY_FLAG_AUTO_MIRROR,
            surface,
            null,
            null
        )
    }

    private fun startDrainThread() {
        drainThread = Thread({ drainLoop() }, "pickle-h264").apply {
            isDaemon = true
            start()
        }
    }

    private fun stopDrainThread() {
        val t = drainThread
        drainThread = null
        if (t != null) {
            try {
                t.join(400)
            } catch (e: InterruptedException) {
                Thread.currentThread().interrupt()
            }
        }
    }

    /** 인코더 출력을 계속 비워 내며 뷰어로 내보낸다. 화면이 멈춰 있어도 버퍼는 비워야 한다. */
    private fun drainLoop() {
        val info = MediaCodec.BufferInfo()
        while (running) {
            val c = codec ?: break
            val index: Int = try {
                c.dequeueOutputBuffer(info, 5000L)
            } catch (e: IllegalStateException) {
                // stop()/reconfigure() 로 코덱이 내려간 경우
                break
            } catch (e: Exception) {
                Log.w(TAG, "dequeue failed", e)
                break
            }

            when {
                index == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED -> {
                    publishFormatConfig(c)
                }
                index == MediaCodec.INFO_TRY_AGAIN_LATER -> {
                    // 새 프레임 없음
                }
                index == MediaCodec.INFO_OUTPUT_BUFFERS_CHANGED -> {
                    // 예전 API 호환 — 무시
                }
                index >= 0 -> {
                    try {
                        handleOutput(c, index, info)
                    } catch (e: Exception) {
                        Log.w(TAG, "output handle failed", e)
                    }
                    try {
                        c.releaseOutputBuffer(index, false)
                    } catch (e: Exception) {
                        // 이미 내려감
                    }
                }
            }
        }
    }

    private fun handleOutput(c: MediaCodec, index: Int, info: MediaCodec.BufferInfo) {
        if (info.size <= 0) return
        val buffer = c.getOutputBuffer(index) ?: return
        buffer.position(info.offset)
        buffer.limit(info.offset + info.size)
        val data = ByteArray(info.size)
        buffer.get(data)

        if ((info.flags and MediaCodec.BUFFER_FLAG_CODEC_CONFIG) != 0) {
            // SPS/PPS 를 별도 버퍼로 주는 인코더
            val normalized = Avc.normalizeConfig(data)
            config = normalized
            listener.onConfig(normalized)
            return
        }
        val key = (info.flags and MediaCodec.BUFFER_FLAG_KEY_FRAME) != 0 || Avc.isKeyFrame(data)
        listener.onAccessUnit(data, key, info.presentationTimeUs)
    }

    private fun publishFormatConfig(c: MediaCodec) {
        try {
            val format = c.outputFormat
            val csd0 = format.getByteBuffer("csd-0")?.let { bb ->
                ByteArray(bb.remaining()).also { bb.get(it) }
            } ?: return
            val csd1 = format.getByteBuffer("csd-1")?.let { bb ->
                ByteArray(bb.remaining()).also { bb.get(it) }
            }
            val merged = if (csd1 != null) csd0 + csd1 else csd0
            val normalized = Avc.normalizeConfig(merged)
            config = normalized
            listener.onConfig(normalized)
        } catch (e: Exception) {
            Log.w(TAG, "csd read failed", e)
        }
    }

    private fun releaseCodec() {
        val c = codec
        codec = null
        try {
            c?.stop()
        } catch (e: Exception) {
            // 이미 멈춤
        }
        try {
            c?.release()
        } catch (e: Exception) {
            // 무시
        }
        val s = inputSurface
        inputSurface = null
        try {
            s?.release()
        } catch (e: Exception) {
            // 무시
        }
    }

    private fun releaseAll() {
        releaseCodec()
        val ext = externalDisplay
        if (ext != null) {
            if (externalDisplayId > 0) {
                try {
                    ext.detach(externalDisplayId)
                } catch (e: Exception) {
                    Log.w(TAG, "external detach failed", e)
                }
            }
            displayId = 0
        } else {
            try {
                virtualDisplay?.release()
            } catch (e: Exception) {
                // 무시
            }
            virtualDisplay = null
        }
        config = null
        if (callbackRegistered) {
            try {
                projection?.unregisterCallback(projectionCallback)
            } catch (e: Exception) {
                // 무시
            }
            callbackRegistered = false
        }
    }
}
