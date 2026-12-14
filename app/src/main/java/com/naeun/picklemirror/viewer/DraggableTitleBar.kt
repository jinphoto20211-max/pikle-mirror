package com.naeun.picklemirror.viewer

import android.content.Context
import android.util.AttributeSet
import android.view.MotionEvent
import android.view.ViewConfiguration
import android.widget.LinearLayout
import kotlin.math.abs

/**
 * 타이틀 바 전체를 잡고 창을 끌 수 있게 해 주는 LinearLayout.
 *
 * 자식 버튼(크기·설정·닫기) 위에서 손가락을 대도, 살짝만 움직이면(터치 슬롭 초과)
 * 터치를 가로채서 창 이동으로 처리한다. 제자리에서 떼면 원래대로 버튼 클릭이 동작한다.
 */
class DraggableTitleBar @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
    defStyleAttr: Int = 0
) : LinearLayout(context, attrs, defStyleAttr) {

    /** (dx, dy) 만큼 이동 요청. 터치가 끝나면 (0, 0) 한 번. */
    var onDrag: ((dx: Int, dy: Int) -> Unit)? = null

    private val touchSlop = ViewConfiguration.get(context).scaledTouchSlop
    private var downRawX = 0f
    private var downRawY = 0f
    private var lastRawX = 0f
    private var lastRawY = 0f
    private var dragging = false

    override fun onInterceptTouchEvent(ev: MotionEvent): Boolean {
        when (ev.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                downRawX = ev.rawX
                downRawY = ev.rawY
                lastRawX = ev.rawX
                lastRawY = ev.rawY
                dragging = false
            }
            MotionEvent.ACTION_MOVE -> {
                if (!dragging &&
                    (abs(ev.rawX - downRawX) > touchSlop || abs(ev.rawY - downRawY) > touchSlop)
                ) {
                    dragging = true
                    // 자식이 DOWN 을 소비했어도 여기서부터는 부모가 끌고 간다.
                    parent?.requestDisallowInterceptTouchEvent(true)
                    return true
                }
            }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> dragging = false
        }
        return false
    }

    override fun onTouchEvent(ev: MotionEvent): Boolean {
        when (ev.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                downRawX = ev.rawX
                downRawY = ev.rawY
                lastRawX = ev.rawX
                lastRawY = ev.rawY
                dragging = false
                return true
            }
            MotionEvent.ACTION_MOVE -> {
                val dx = (ev.rawX - lastRawX).toInt()
                val dy = (ev.rawY - lastRawY).toInt()
                lastRawX = ev.rawX
                lastRawY = ev.rawY
                if (dx != 0 || dy != 0) onDrag?.invoke(dx, dy)
                return true
            }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                dragging = false
                return true
            }
        }
        return true
    }
}
