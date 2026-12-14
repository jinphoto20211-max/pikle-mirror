package com.naeun.picklemirror.sender

import android.accessibilityservice.AccessibilityService
import android.accessibilityservice.GestureDescription
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Path
import android.os.Build
import android.os.Bundle
import android.util.Log
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityNodeInfo
import androidx.annotation.RequiresApi

/**
 * 공기계 쪽 접근성 서비스.
 *
 * 루트도, PC 연결도, Shizuku도 없이 아래 세 가지를 한 번에 해 준다.
 *  - takeScreenshot()      : Android 11+ 에서 승인 팝업 없이 연속 캡처
 *  - dispatchGesture()     : 탭 / 스와이프 전달
 *  - performGlobalAction() : 뒤로 / 홈 / 최근앱 / 알림창
 *
 * 메인폰(뷰어)에서 오는 명령은 SenderService 가 이 객체로 넘긴다.
 */
class MirrorAccessibilityService : AccessibilityService() {

    companion object {
        private const val TAG = "PickleMirrorAcc"

        @Volatile
        var instance: MirrorAccessibilityService? = null
            private set

        /** 캡처 실패 코드 (AccessibilityService 의 ERROR_TAKE_SCREENSHOT_* 값) */
        const val CAP_OK = 0
        const val CAP_TOO_SOON = 3

        /** 스레드 핸드오프 없이 준 스레드 위에서 바로 콜백을 실행한다 (매 프레임 할당 없음). */
        private val inlineExecutor = java.util.concurrent.Executor { it.run() }
    }

    override fun onServiceConnected() {
        super.onServiceConnected()
        instance = this
        Log.i(TAG, "accessibility connected")
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent?) = Unit

    override fun onInterrupt() = Unit

    override fun onUnbind(intent: Intent?): Boolean {
        instance = null
        return super.onUnbind(intent)
    }

    override fun onDestroy() {
        instance = null
        super.onDestroy()
    }

    // ---------------------------------------------------------------- 캡처

    /**
     * 화면 한 장을 Bitmap 으로. 콜백은 메인 스레드에서 불린다.
     * errorCode 0 = 성공, 3 = 너무 빨리 요청함(잠시 후 재시도), 그 외 = 실패.
     */
    @RequiresApi(Build.VERSION_CODES.R)
    fun screenshot(callback: (Bitmap?, Int) -> Unit) {
        try {
            takeScreenshot(
                android.view.Display.DEFAULT_DISPLAY,
                inlineExecutor,
                object : AccessibilityService.TakeScreenshotCallback {
                    override fun onSuccess(screenshot: AccessibilityService.ScreenshotResult) {
                        var bitmap: Bitmap? = null
                        var buffer: android.hardware.HardwareBuffer? = null
                        try {
                            val hb = screenshot.hardwareBuffer
                            buffer = hb
                            // 하드웨어 비트맵은 JPEG 압축을 못 하므로 ARGB_8888 로 한 번 복사한다.
                            val wrapped = Bitmap.wrapHardwareBuffer(hb, screenshot.colorSpace)
                            if (wrapped != null) {
                                bitmap = wrapped.copy(Bitmap.Config.ARGB_8888, false)
                            }
                        } catch (e: Exception) {
                            Log.w(TAG, "screenshot wrap failed", e)
                            bitmap = null
                        } finally {
                            // 실패해도 버퍼는 반드시 닫는다 (안 닫으면 다음 캡처가 밀린다).
                            try {
                                buffer?.close()
                            } catch (e: Exception) {
                                // 무시
                            }
                        }
                        callback(bitmap, CAP_OK)
                    }

                    override fun onFailure(errorCode: Int) {
                        callback(null, errorCode)
                    }
                }
            )
        } catch (e: Exception) {
            Log.w(TAG, "takeScreenshot threw", e)
            callback(null, -1)
        }
    }

    // ---------------------------------------------------------------- 터치

    /** 화면 픽셀 좌표로 탭. */
    fun tap(x: Int, y: Int): Boolean {
        val path = Path()
        path.moveTo(x.toFloat(), y.toFloat())
        return dispatch(path, 0L, 60L)
    }

    /** 화면 픽셀 좌표로 스와이프. */
    fun swipe(x1: Int, y1: Int, x2: Int, y2: Int, durationMs: Int): Boolean {
        val path = Path()
        path.moveTo(x1.toFloat(), y1.toFloat())
        path.lineTo(x2.toFloat(), y2.toFloat())
        return dispatch(path, 0L, durationMs.toLong().coerceIn(60L, 5000L))
    }

    private fun dispatch(path: Path, startMs: Long, durationMs: Long): Boolean {
        return try {
            val stroke = GestureDescription.StrokeDescription(path, startMs, durationMs)
            val gesture = GestureDescription.Builder().addStroke(stroke).build()
            dispatchGesture(gesture, null, null)
        } catch (e: Exception) {
            Log.w(TAG, "dispatchGesture failed", e)
            false
        }
    }

    // ---------------------------------------------------------------- 시스템 키

    fun key(name: String): Boolean {
        val action = when (name) {
            "back" -> GLOBAL_ACTION_BACK
            "home" -> GLOBAL_ACTION_HOME
            "recents" -> GLOBAL_ACTION_RECENTS
            "notifications" -> GLOBAL_ACTION_NOTIFICATIONS
            else -> return false
        }
        return performGlobalAction(action)
    }

    // ---------------------------------------------------------------- 텍스트

    /** 포커스된 입력창에 글자를 덧붙인다. 실패하면 클립보드에 복사만 해 둔다. */
    fun typeText(text: String): Boolean {
        if (text.isEmpty()) return false
        val root = rootInActiveWindow ?: return copyOnly(text)
        val focused = findEditableFocus(root) ?: return copyOnly(text)
        val current = focused.text?.toString().orEmpty()
        val args = Bundle()
        args.putCharSequence(
            AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE,
            current + text
        )
        val ok = try {
            focused.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, args)
        } catch (e: Exception) {
            false
        }
        return if (ok) true else copyOnly(text)
    }

    private fun findEditableFocus(root: AccessibilityNodeInfo): AccessibilityNodeInfo? {
        try {
            root.findFocus(AccessibilityNodeInfo.FOCUS_INPUT)?.let { return it }
            val queue = ArrayDeque<AccessibilityNodeInfo>()
            queue.add(root)
            var guard = 0
            while (queue.isNotEmpty() && guard++ < 2000) {
                val node = queue.removeFirst()
                if (node.isEditable && node.isFocused) return node
                for (i in 0 until node.childCount) {
                    val child = node.getChild(i) ?: continue
                    queue.add(child)
                }
            }
        } catch (e: Exception) {
            Log.w(TAG, "findEditableFocus failed", e)
        }
        return null
    }

    private fun copyOnly(text: String): Boolean {
        return try {
            val cm = getSystemService(ClipboardManager::class.java)
            cm?.setPrimaryClip(ClipData.newPlainText("pickle-mirror", text))
            false
        } catch (e: Exception) {
            false
        }
    }
}
