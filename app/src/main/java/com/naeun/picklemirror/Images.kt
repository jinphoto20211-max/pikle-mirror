package com.naeun.picklemirror

import android.graphics.Bitmap
import android.graphics.BitmapFactory

object Images {

    /**
     * JPEG 바이트를 화면에 그릴 크기에 맞춰 디코딩한다.
     * 8fps 로 오는 프레임을 매번 원본 크기(수 MB)로 디코딩하면 GC 부담이 커지므로
     * inSampleSize 로 줄이고 RGB_565 로 절반만 쓴다 (JPEG 에 투명도가 없다).
     */
    fun decodeJpeg(bytes: ByteArray, targetWidthPx: Int): Bitmap? {
        if (bytes.isEmpty()) return null
        return try {
            val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds)
            val width = bounds.outWidth
            var sample = 1
            if (width > 0 && targetWidthPx > 0) {
                while (width / (sample * 2) >= targetWidthPx) {
                    sample *= 2
                }
            }
            val options = BitmapFactory.Options().apply {
                inSampleSize = sample
                inPreferredConfig = Bitmap.Config.RGB_565
            }
            BitmapFactory.decodeByteArray(bytes, 0, bytes.size, options)
        } catch (e: Exception) {
            null
        }
    }
}
