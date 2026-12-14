package com.naeun.picklemirror.sender

import android.content.Context
import android.os.Build
import android.util.DisplayMetrics
import android.view.WindowManager

/**
 * 기기 **전체(물리) 화면** 크기(px).
 *
 * `context.resources.displayMetrics` 의 `widthPixels`/`heightPixels` 는 상태바·내비게이션바를
 * 뺀 **앱 영역**이라, 이 값으로 정규화 좌표를 픽셀로 바꾸면
 * `AccessibilityService.dispatchGesture`(전체 물리 화면 기준)보다 항상 위쪽에 찍힌다.
 *
 * 그래서 캡처(ImageReader/VirtualDisplay)와 터치 좌표 변환이 **같은 값**을 쓰도록 여기서 구한다.
 * 값은 현재 화면 방향(세로/가로) 기준의 가로·세로다.
 */
object RealScreen {

    /** 전체 물리 화면 크기(px). 구하지 못하면 앱 영역 크기로 대체한다. */
    fun size(context: Context): Pair<Int, Int> {
        val (w, h) = rawSize(context)
        if (w > 0 && h > 0) return w to h
        val dm = context.resources.displayMetrics
        return dm.widthPixels to dm.heightPixels
    }

    private fun rawSize(context: Context): Pair<Int, Int> {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            val wm = context.getSystemService(WindowManager::class.java) ?: return 0 to 0
            // maximumWindowMetrics 는 액티비티가 아닌 컨텍스트(서비스)에서도 쓸 수 있고,
            // 창 상태와 무관하게 디스플레이 전체 bounds 를 준다.
            val bounds = wm.maximumWindowMetrics.bounds
            if (bounds.width() > 0 && bounds.height() > 0) {
                return bounds.width() to bounds.height()
            }
            val current = wm.currentWindowMetrics.bounds
            if (current.width() > 0 && current.height() > 0) {
                return current.width() to current.height()
            }
            return 0 to 0
        }
        val wm = context.getSystemService(WindowManager::class.java) ?: return 0 to 0
        val dm = DisplayMetrics()
        @Suppress("DEPRECATION")
        wm.defaultDisplay.getRealMetrics(dm)
        return dm.widthPixels to dm.heightPixels
    }
}
