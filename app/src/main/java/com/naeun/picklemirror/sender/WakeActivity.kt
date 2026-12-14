package com.naeun.picklemirror.sender

import android.app.Activity
import android.app.KeyguardManager
import android.os.Build
import android.os.Bundle
import android.util.Log
import android.view.WindowManager
import com.naeun.picklemirror.R

/**
 * 공기계 화면을 켜고 잠금 화면을 걷어 내기 위한 투명 액티비티.
 *
 * 백그라운드 액티비티 시작이 막히는 기기(Android 10+)에서는 실행되지 않을 수 있어
 * SenderService 는 WakeLock + 접근성 스와이프를 기본으로 쓰고, 이 액티비티는 보조 수단이다.
 */
class WakeActivity : Activity() {

    companion object {
        private const val TAG = "PickleMirrorWake"
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_wake)

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O_MR1) {
            setShowWhenLocked(true)
            setTurnScreenOn(true)
        } else {
            @Suppress("DEPRECATION")
            window.addFlags(
                WindowManager.LayoutParams.FLAG_SHOW_WHEN_LOCKED or
                    WindowManager.LayoutParams.FLAG_TURN_SCREEN_ON
            )
        }
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)

        try {
            val km = getSystemService(KeyguardManager::class.java)
            if (km != null && km.isKeyguardLocked) {
                km.requestDismissKeyguard(this, null)
            }
        } catch (e: Exception) {
            Log.w(TAG, "requestDismissKeyguard failed", e)
        }

        // 화면만 잠깐 깨우고 바로 사라진다.
        window.decorView.postDelayed({ finish() }, 1500)
    }
}
