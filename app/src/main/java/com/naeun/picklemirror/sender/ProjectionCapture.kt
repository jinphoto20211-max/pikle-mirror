package com.naeun.picklemirror.sender

import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.PixelFormat
import android.hardware.display.DisplayManager
import android.hardware.display.VirtualDisplay
import android.media.ImageReader
import android.media.projection.MediaProjection
import android.media.projection.MediaProjectionManager
import android.os.Handler
import android.os.HandlerThread
import android.os.Looper
import android.os.SystemClock
import android.util.Log
import java.util.concurrent.atomic.AtomicReference

/**
 * MediaProjection 캡처 경로.
 *
 * 0.1.4 에서 이 경로가 **1순위 캡처**가 됐다 (접근성 캡처는 폴백).
 *  - 화면 프레임 변환을 메인 스레드가 아니라 전용 HandlerThread 에서 한다 (메인 스레드 렉 방지).
 *  - 뷰어가 12fps 로 보는데 원본이 60Hz 로 올라오면 그대로 다 변환하지 않고, 보낼 주기에 맞는
 *    프레임만 변환하고 나머지는 즉시 버린다(버퍼는 바로 반환).
 *  - 프레임은 항상 **최신 1장**만 보관한다. 인코딩이 밀리면 예전 프레임은 재활용해 버린다.
 *
 * 주의: 이 경로는 화면 "보기"만 된다. 터치 전달은 접근성 서비스가 필요하다.
 */
class ProjectionCapture(private val context: Context) {

    companion object {
        private const val TAG = "PickleMirrorProj"
    }

    private var projection: MediaProjection? = null
    private var virtualDisplay: VirtualDisplay? = null
    private var imageReader: ImageReader? = null
    private var readerThread: HandlerThread? = null

    /** 최신 프레임 1장. 소비자(grab)가 꺼내 가면 비워진다. */
    private val frame = AtomicReference<Bitmap?>(null)

    /**
     * 이보다 촘촘한 화면 프레임은 변환하지 않고 버린다.
     * SenderService 가 루프 주기(1000/fps)에 맞춰 갱신한다.
     */
    @Volatile
    var frameIntervalMs: Long = 70L

    private var lastConvertAt = 0L

    @Volatile
    var width: Int = 0
        private set

    @Volatile
    var height: Int = 0
        private set

    val isRunning: Boolean
        get() = projection != null

    fun start(resultCode: Int, data: Intent): Boolean {
        if (projection != null) return true
        val manager = context.getSystemService(MediaProjectionManager::class.java) ?: return false
        val mp = try {
            manager.getMediaProjection(resultCode, data)
        } catch (e: Exception) {
            Log.e(TAG, "getMediaProjection failed", e)
            null
        } ?: return false

        val metrics = context.resources.displayMetrics
        val w = metrics.widthPixels
        val h = metrics.heightPixels
        val dpi = metrics.densityDpi
        if (w <= 0 || h <= 0) return false

        try {
            // Android 14 부터는 콜백 등록이 필수다 (없으면 SecurityException).
            mp.registerCallback(object : MediaProjection.Callback() {
                override fun onStop() {
                    release()
                }
            }, Handler(Looper.getMainLooper()))

            val thread = HandlerThread("pickle-projection").also { it.start() }
            val handler = Handler(thread.looper)

            val reader = ImageReader.newInstance(w, h, PixelFormat.RGBA_8888, 2)
            val display = mp.createVirtualDisplay(
                "pickle-mirror",
                w,
                h,
                dpi,
                DisplayManager.VIRTUAL_DISPLAY_FLAG_AUTO_MIRROR,
                reader.surface,
                null,
                null
            )
            reader.setOnImageAvailableListener({ r ->
                val image = try {
                    r.acquireLatestImage()
                } catch (e: Exception) {
                    null
                } ?: return@setOnImageAvailableListener

                try {
                    // 보낼 주기보다 촘촘한 프레임은 변환 없이 버린다 (버퍼는 finally 에서 즉시 반환).
                    val now = SystemClock.elapsedRealtime()
                    if (now - lastConvertAt < frameIntervalMs) return@setOnImageAvailableListener

                    val plane = image.planes[0]
                    val pixelStride = plane.pixelStride
                    val rowStride = plane.rowStride
                    val rowPadding = rowStride - pixelStride * w
                    val paddedWidth = w + rowPadding / pixelStride
                    val padded = Bitmap.createBitmap(paddedWidth, h, Bitmap.Config.ARGB_8888)
                    plane.buffer.rewind()
                    padded.copyPixelsFromBuffer(plane.buffer)
                    val cropped = if (paddedWidth == w) {
                        padded
                    } else {
                        Bitmap.createBitmap(padded, 0, 0, w, h).also { padded.recycle() }
                    }
                    lastConvertAt = SystemClock.elapsedRealtime()
                    val old = frame.getAndSet(cropped)
                    if (old != null && old !== cropped) {
                        try {
                            old.recycle()
                        } catch (ignored: Exception) {
                            // 무시
                        }
                    }
                } catch (e: Exception) {
                    Log.w(TAG, "frame convert failed", e)
                } finally {
                    try {
                        image.close()
                    } catch (e: Exception) {
                        // 무시
                    }
                }
            }, handler)

            projection = mp
            imageReader = reader
            virtualDisplay = display
            readerThread = thread
            width = w
            height = h
            Log.i(TAG, "projection started ${w}x$h")
            return true
        } catch (e: Exception) {
            Log.e(TAG, "createVirtualDisplay failed", e)
            release()
            return false
        }
    }

    /** 가장 최근 프레임. 새 프레임이 없으면 null. 반환한 Bitmap 은 호출한 쪽이 재활용한다. */
    fun grab(): Bitmap? = frame.getAndSet(null)

    fun release() {
        try {
            virtualDisplay?.release()
        } catch (e: Exception) {
            // 무시
        }
        virtualDisplay = null
        try {
            imageReader?.close()
        } catch (e: Exception) {
            // 무시
        }
        imageReader = null
        try {
            readerThread?.quitSafely()
        } catch (e: Exception) {
            // 무시
        }
        readerThread = null
        try {
            projection?.stop()
        } catch (e: Exception) {
            // 무시
        }
        projection = null
        val old = frame.getAndSet(null)
        if (old != null) {
            try {
                old.recycle()
            } catch (ignored: Exception) {
                // 무시
            }
        }
    }

    fun ageMs(): Long = SystemClock.elapsedRealtime()
}
