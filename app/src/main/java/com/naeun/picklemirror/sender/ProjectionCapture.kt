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
 * 0.1.5: 가상 디스플레이 크기를 `resources.displayMetrics`(상태바·내비바 제외)가 아니라
 * **전체 물리 화면([RealScreen])** 으로 만든다. 캡처 프레임과 `dispatchGesture` 좌표가
 * 1:1 로 맞아야 탭이 정확한 위치에 찍힌다.
 * 화면을 회전하면 물리 크기가 바뀌므로 [ensureSize] 로 ImageReader/VirtualDisplay 크기를 맞춘다.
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
    private var readerHandler: Handler? = null

    /** ImageReader/VirtualDisplay 크기 생성·교체를 직렬화한다 (회전 중 프레임 콜백과 경합 방지). */
    private val sizeLock = Any()

    /** 최신 프레임 1장. 소비자(grab)가 꺼내 가면 비워진다. */
    private val frame = AtomicReference<Bitmap?>(null)

    /**
     * 이보다 촘촘한 화면 프레임은 변환하지 않고 버린다.
     * SenderService 가 루프 주기(1000/fps)에 맞춰 갱신한다.
     */
    @Volatile
    var frameIntervalMs: Long = 70L

    private var lastConvertAt = 0L

    /** 현재 ImageReader/VirtualDisplay 크기 (= 전체 물리 화면 크기). */
    @Volatile
    var width: Int = 0
        private set

    @Volatile
    var height: Int = 0
        private set

    private var dpi: Int = 0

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
        return startWith(mp)
    }

    /** 0.2.0: 서비스가 이미 얻어 둔 MediaProjection 을 그대로 쓴다 (H.264 폴백 경로). */
    fun start(existing: MediaProjection): Boolean = startWith(existing)

    private fun startWith(mp: MediaProjection): Boolean {
        if (projection != null) return true

        // 0.1.5: 앱 영역(displayMetrics)이 아니라 상태바·내비바까지 포함한 전체 화면 크기.
        val (w, h) = RealScreen.size(context)
        val density = context.resources.displayMetrics.densityDpi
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
                density,
                DisplayManager.VIRTUAL_DISPLAY_FLAG_AUTO_MIRROR,
                reader.surface,
                null,
                null
            )

            projection = mp
            readerThread = thread
            readerHandler = handler
            dpi = density
            reader.setOnImageAvailableListener(imageListener, handler)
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

    /**
     * 화면 회전 등으로 전체 화면 크기가 바뀌면 ImageReader/VirtualDisplay 를 같은 크기로 맞춘다.
     * (가상 디스플레이를 만들 때의 토큰은 재사용할 수 없으므로 resize/setSurface 로 처리한다.)
     */
    fun ensureSize(w: Int, h: Int): Boolean {
        if (w <= 0 || h <= 0) return false
        synchronized(sizeLock) {
            val display = virtualDisplay ?: return false
            if (w == width && h == height) return true
            val handler = readerHandler ?: return false
            return try {
                val newReader = ImageReader.newInstance(w, h, PixelFormat.RGBA_8888, 2)
                newReader.setOnImageAvailableListener(imageListener, handler)
                display.resize(w, h, dpi)
                display.setSurface(newReader.surface)
                val old = imageReader
                imageReader = newReader
                width = w
                height = h
                try {
                    old?.setOnImageAvailableListener(null, null)
                    old?.close()
                } catch (e: Exception) {
                    // 무시
                }
                // 비율이 다른 이전 프레임은 뷰어 좌표가 어긋나므로 버린다.
                val stale = frame.getAndSet(null)
                if (stale != null) {
                    try {
                        stale.recycle()
                    } catch (ignored: Exception) {
                        // 무시
                    }
                }
                lastConvertAt = 0L
                Log.i(TAG, "projection resized to ${w}x$h")
                true
            } catch (e: Exception) {
                Log.w(TAG, "projection resize failed", e)
                false
            }
        }
    }

    /** 새 화면 프레임 처리 — 크기는 인자로 받은 Image 그대로 쓴다(회전 후에도 안전). */
    private val imageListener = ImageReader.OnImageAvailableListener { r ->
        val image = try {
            r.acquireLatestImage()
        } catch (e: Exception) {
            null
        } ?: return@OnImageAvailableListener

        try {
            // 보낼 주기보다 촘촘한 프레임은 변환 없이 버린다 (버퍼는 finally 에서 즉시 반환).
            val now = SystemClock.elapsedRealtime()
            if (now - lastConvertAt < frameIntervalMs) return@OnImageAvailableListener

            val iw = image.width
            val ih = image.height
            if (iw <= 0 || ih <= 0) return@OnImageAvailableListener
            val plane = image.planes[0]
            val pixelStride = plane.pixelStride
            val rowStride = plane.rowStride
            val rowPadding = rowStride - pixelStride * iw
            val paddedWidth = iw + rowPadding / pixelStride
            val padded = Bitmap.createBitmap(paddedWidth, ih, Bitmap.Config.ARGB_8888)
            plane.buffer.rewind()
            padded.copyPixelsFromBuffer(plane.buffer)
            val cropped = if (paddedWidth == iw) {
                padded
            } else {
                Bitmap.createBitmap(padded, 0, 0, iw, ih).also { padded.recycle() }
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
    }

    /** 가장 최근 프레임. 새 프레임이 없으면 null. 반환한 Bitmap 은 호출한 쪽이 재활용한다. */
    fun grab(): Bitmap? = frame.getAndSet(null)

    fun release() {
        val display: VirtualDisplay?
        val reader: ImageReader?
        synchronized(sizeLock) {
            display = virtualDisplay
            reader = imageReader
            virtualDisplay = null
            imageReader = null
            width = 0
            height = 0
        }
        try {
            display?.release()
        } catch (e: Exception) {
            // 무시
        }
        try {
            reader?.close()
        } catch (e: Exception) {
            // 무시
        }
        try {
            readerThread?.quitSafely()
        } catch (e: Exception) {
            // 무시
        }
        readerThread = null
        readerHandler = null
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
