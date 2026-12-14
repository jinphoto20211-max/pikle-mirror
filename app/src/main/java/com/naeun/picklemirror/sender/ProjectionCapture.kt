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
import android.os.Looper
import android.os.SystemClock
import android.util.Log

/**
 * 예비 캡처 경로 (Android 10 이하이거나 접근성 캡처가 막혔을 때).
 *
 * 주의: 이 경로는 화면 "보기"만 된다. 터치 전달은 접근성 서비스가 필요하다.
 * 그리고 앱 재시작마다 사용자가 한 번씩 허용 팝업을 눌러야 한다.
 */
class ProjectionCapture(private val context: Context) {

    companion object {
        private const val TAG = "PickleMirrorProj"
    }

    private var projection: MediaProjection? = null
    private var virtualDisplay: VirtualDisplay? = null
    private var imageReader: ImageReader? = null

    @Volatile
    private var lastBitmap: Bitmap? = null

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
                    val plane = image.planes[0]
                    val pixelStride = plane.pixelStride
                    val rowStride = plane.rowStride
                    val rowPadding = rowStride - pixelStride * w
                    val paddedWidth = w + rowPadding / pixelStride
                    val padded = Bitmap.createBitmap(paddedWidth, h, Bitmap.Config.ARGB_8888)
                    plane.buffer.rewind()
                    padded.copyPixelsFromBuffer(plane.buffer)
                    val cropped = Bitmap.createBitmap(padded, 0, 0, w, h)
                    if (padded !== cropped) padded.recycle()
                    lastBitmap = cropped
                } catch (e: Exception) {
                    Log.w(TAG, "frame convert failed", e)
                } finally {
                    try {
                        image.close()
                    } catch (e: Exception) {
                        // 무시
                    }
                }
            }, Handler(Looper.getMainLooper()))

            projection = mp
            imageReader = reader
            virtualDisplay = display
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

    /** 가장 최근 프레임. 새 프레임이 없으면 null. */
    fun grab(): Bitmap? {
        val bmp = lastBitmap
        lastBitmap = null
        return bmp
    }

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
            projection?.stop()
        } catch (e: Exception) {
            // 무시
        }
        projection = null
        lastBitmap = null
    }

    fun ageMs(): Long = SystemClock.elapsedRealtime()
}
