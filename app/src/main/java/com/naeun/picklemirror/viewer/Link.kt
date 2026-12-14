package com.naeun.picklemirror.viewer

import android.graphics.Bitmap

/**
 * 메인폰(뷰어)이 공기계와 이야기하는 창구.
 * 구현은 두 가지: WebSocket 실시간(WsLink) / HTTP MCP 폴링(McpLink).
 */
interface Link {

    /** 연결 시작. onFrame 은 (프레임, 원본폭, 원본높이), onStatus 는 상태 문자열. */
    fun connect(onFrame: (Bitmap, Int, Int) -> Unit, onStatus: (String) -> Unit)

    /** 정규화 좌표(0..1) 탭 */
    fun tap(nx: Float, ny: Float)

    /** 정규화 좌표 스와이프 */
    fun swipe(x1: Float, y1: Float, x2: Float, y2: Float, durationMs: Int)

    /** back / home / recents / notifications */
    fun key(name: String)

    /** 포커스된 입력창에 글자 보내기 */
    fun text(value: String)

    /** 공기계 화면 깨우기 + 잠금 해제 시도 */
    fun wake()

    /** 화면 표시 크기(px)에 맞춰 디코딩 크기를 조절한다 */
    fun setTargetWidth(px: Int)

    fun close()
}
