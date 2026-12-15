package com.naeun.picklemirror.viewer

import android.media.MediaCodec
import android.media.MediaFormat
import android.util.Log
import android.view.Surface
import com.naeun.picklemirror.proto.Avc
import java.nio.ByteBuffer
import java.util.ArrayDeque
import java.util.concurrent.TimeUnit
import java.util.concurrent.locks.ReentrantLock

/**
 * 0.2.0 H.264 하드웨어 디코더 (수신부).
 *
 * - `MediaCodec(video/avc)` 를 **TextureView 의 Surface 에 직접** 연결해 GPU 로 그린다.
 *   → 창의 투명도(WindowManager alpha)·둥근 모서리(clipToOutline)가 그대로 유지된다.
 * - 입력 피드는 수신 스레드에서 큐에 넣기만 하고, 실제 dequeue/queue 는 전용 스레드에서 한다.
 * - 출력 버퍼는 **즉시 releaseOutputBuffer(idx, true)** 로 렌더해 지연이 쌓이지 않게 한다.
 * - 큐가 밀리면(느린 기기) 다음 키프레임까지 프레임을 버려 화면이 점점 늦어지는 것을 막는다.
 */
class H264Decoder(
    private val surface: Surface,
    private val config: ByteArray,
    width: Int,
    height: Int,
    private val listener: Listener
) {

    companion object {
        private const val TAG = "PickleMirrorDec"
        private const val MIME = "video/avc"

        /** 대기 큐 상한 — 60fps 에서 약 130ms. 넘으면 키프레임까지 버린다. */
        private const val MAX_QUEUE = 8
    }

    interface Listener {
        fun onSizeChanged(width: Int, height: Int)
        fun onFrame()
        fun onError(message: String)
    }

    private data class Sample(val data: ByteArray, val ptsUs: Long, val keyFrame: Boolean)

    private val lock = ReentrantLock()
    private val hasData = lock.newCondition()
    private val queue = ArrayDeque<Sample>()

    private var codec: MediaCodec? = null
    private var thread: Thread? = null

    @Volatile
    private var running = false

    /** 첫 프레임/밀린 뒤에는 키프레임부터 다시 시작한다 (P 프레임만으로는 화면이 깨진다). */
    private var needKeyFrame = true

    private var wantedWidth = width
    private var wantedHeight = height

    /** 디코더를 연다. 실패하면 false — 호출한 쪽이 다음 설정에서 다시 시도한다. */
    fun start(): Boolean {
        if (running) return true
        val sps = Avc.spsWithStartCode(config)
        if (sps == null) {
            listener.onError("SPS 가 없어 H.264 화면을 열 수 없어요")
            return false
        }
        val pps = Avc.ppsWithStartCode(config)
        val w = if (wantedWidth > 0) wantedWidth else 640
        val h = if (wantedHeight > 0) wantedHeight else 480
        val format = MediaFormat.createVideoFormat(MIME, w, h).apply {
            setByteBuffer("csd-0", ByteBuffer.wrap(sps))
            if (pps != null) setByteBuffer("csd-1", ByteBuffer.wrap(pps))
        }
        val c = try {
            MediaCodec.createDecoderByType(MIME)
        } catch (e: Exception) {
            Log.e(TAG, "decoder create failed", e)
            listener.onError("이 기기에서 H.264 디코더를 열 수 없어요")
            return false
        }
        try {
            c.configure(format, surface, null, 0)
            c.start()
        } catch (e: Exception) {
            Log.e(TAG, "decoder configure failed ${w}x$h", e)
            try {
                c.release()
            } catch (ignored: Exception) {
                // 무시
            }
            listener.onError("H.264 디코더 설정 실패")
            return false
        }
        codec = c
        needKeyFrame = true
        running = true
        thread = Thread({ loop() }, "pickle-decoder").apply {
            isDaemon = true
            start()
        }
        Log.i(TAG, "decoder started ${w}x$h")
        return true
    }

    /** 수신 스레드에서 호출 — 큐에 넣기만 한다(논블로킹). */
    fun feed(data: ByteArray, keyFrame: Boolean, ptsUs: Long) {
        if (!running) return
        lock.lock()
        try {
            if (needKeyFrame) {
                if (!keyFrame) return
                needKeyFrame = false
            }
            if (queue.size >= MAX_QUEUE) {
                // 밀렸다 → 큐를 비우고 다음 키프레임부터 다시 맞춘다
                queue.clear()
                needKeyFrame = true
                Log.w(TAG, "decoder queue overflow · waiting for next keyframe")
                return
            }
            queue.addLast(Sample(data, ptsUs, keyFrame))
            hasData.signalAll()
        } finally {
            lock.unlock()
        }
    }

    fun release() {
        running = false
        lock.lock()
        try {
            queue.clear()
            hasData.signalAll()
        } finally {
            lock.unlock()
        }
        val t = thread
        thread = null
        if (t != null) {
            try {
                t.join(400)
            } catch (e: InterruptedException) {
                Thread.currentThread().interrupt()
            }
        }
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
    }

    fun getConfig(): ByteArray = config

    // ------------------------------------------------------------ 내부

    private fun pollSample(): Sample? {
        lock.lock()
        return try {
            queue.pollFirst()
        } finally {
            lock.unlock()
        }
    }

    private fun hasQueuedSample(): Boolean {
        lock.lock()
        return try {
            queue.isNotEmpty()
        } finally {
            lock.unlock()
        }
    }

    private fun markNeedKeyFrame() {
        lock.lock()
        try {
            queue.clear()
            needKeyFrame = true
        } finally {
            lock.unlock()
        }
    }

    private fun loop() {
        val info = MediaCodec.BufferInfo()
        while (running) {
            val c = codec ?: break
            var work = false

            // ---- 입력 버퍼 채우기 (넣을 프레임이 있을 때만 버퍼를 꺼낸다)
            while (running && hasQueuedSample()) {
                val index = try {
                    c.dequeueInputBuffer(0)
                } catch (e: Exception) {
                    -1
                }
                if (index < 0) break
                val sample = pollSample()
                if (sample == null) {
                    // 경합 — 버퍼를 비워 돌려준다
                    try {
                        c.queueInputBuffer(index, 0, 0, 0, 0)
                    } catch (e: Exception) {
                        // 무시
                    }
                    break
                }
                val input: ByteBuffer? = try {
                    c.getInputBuffer(index)
                } catch (e: Exception) {
                    null
                }
                if (input == null || input.capacity() < sample.data.size) {
                    Log.w(TAG, "AU too large (${sample.data.size}) · skip to keyframe")
                    try {
                        c.queueInputBuffer(index, 0, 0, 0, 0)
                    } catch (e: Exception) {
                        // 무시
                    }
                    markNeedKeyFrame()
                    continue
                }
                input.clear()
                input.put(sample.data)
                try {
                    c.queueInputBuffer(index, 0, sample.data.size, sample.ptsUs, 0)
                    work = true
                } catch (e: Exception) {
                    Log.w(TAG, "queueInputBuffer failed", e)
                    markNeedKeyFrame()
                    break
                }
            }

            // ---- 출력 버퍼 즉시 렌더 (지연 누적 방지)
            while (running) {
                val out = try {
                    c.dequeueOutputBuffer(info, 0)
                } catch (e: Exception) {
                    break
                }
                when {
                    out == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED -> {
                        notifySize(c)
                        work = true
                    }
                    out == MediaCodec.INFO_TRY_AGAIN_LATER ||
                        out == MediaCodec.INFO_OUTPUT_BUFFERS_CHANGED -> break
                    out >= 0 -> {
                        try {
                            c.releaseOutputBuffer(out, true)
                        } catch (e: Exception) {
                            // 이미 내려감
                        }
                        listener.onFrame()
                        work = true
                    }
                    else -> break
                }
            }

            if (!work) {
                lock.lock()
                try {
                    if (queue.isEmpty() && running) {
                        hasData.await(5, TimeUnit.MILLISECONDS)
                    }
                } catch (e: InterruptedException) {
                    Thread.currentThread().interrupt()
                    break
                } finally {
                    lock.unlock()
                }
            }
        }
        Log.i(TAG, "decoder loop ended")
    }

    private fun notifySize(c: MediaCodec) {
        try {
            val format = c.outputFormat
            val w = if (format.containsKey(MediaFormat.KEY_WIDTH)) format.getInteger(MediaFormat.KEY_WIDTH) else 0
            val h = if (format.containsKey(MediaFormat.KEY_HEIGHT)) format.getInteger(MediaFormat.KEY_HEIGHT) else 0
            if (w <= 0 || h <= 0) return
            if (w == wantedWidth && h == wantedHeight) return
            wantedWidth = w
            wantedHeight = h
            listener.onSizeChanged(w, h)
        } catch (e: Exception) {
            Log.w(TAG, "output format read failed", e)
        }
    }
}
