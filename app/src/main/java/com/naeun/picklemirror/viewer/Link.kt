package com.naeun.picklemirror.viewer

import android.graphics.Bitmap
import android.graphics.SurfaceTexture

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

    /**
     * 0.2.0: H.264 영상이 도착했을 때 알릴 대상을 등록한다. (OverlayService)
     * JPEG 만 쓰는 구현(McpLink)은 그대로 두면 된다.
     */
    fun setVideoSink(sink: VideoSink?) {}

    /** 0.2.0: H.264 를 그릴 TextureView 의 SurfaceTexture. null 이면 해제. */
    fun setVideoSurface(texture: SurfaceTexture?) {}

    fun close()
}

/**
 * 0.2.0 H.264 디코딩 결과를 화면(플로팅 창)에 반영하는 창구.
 * 모든 콜백은 백그라운드(수신) 스레드에서 올 수 있으므로 구현 쪽에서 메인 스레드로 넘긴다.
 */
interface VideoSink {

    /**
     * SPS/PPS 를 받았다. [width]/[height] 는 SPS 를 해석한 영상 크기(실패 시 0).
     * 이 시점에 TextureView 를 보여 주고 SurfaceTexture 를 [Link.setVideoSurface] 로 넘긴다.
     */
    fun onVideoConfig(width: Int, height: Int)

    /** 디코더가 실제 영상 크기를 알았다 (크기가 바뀌면 다시 온다). */
    fun onVideoSize(width: Int, height: Int) {}

    /** 새 영상 프레임이 디코딩됐다 (상태 표시 갱신용). */
    fun onVideoFrame() {}

    /** JPEG 프레임이 다시 왔다 → ImageView 모드로 돌아간다. */
    fun onJpegMode() {}
}
