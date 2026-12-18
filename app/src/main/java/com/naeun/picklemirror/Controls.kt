package com.naeun.picklemirror

import com.naeun.picklemirror.sender.SenderService
import com.naeun.picklemirror.shizuku.VirtualDisplayService
import com.naeun.picklemirror.viewer.OverlayService

/**
 * v0.2.3: 종료(끄기) 버튼 · 알림 액션 · 빠른 상태 표시의 공용 규칙 (순수 Kotlin — 단위 테스트 대상).
 *
 * 메인 화면의 빠른 켜기/끄기 버튼, 알림창 액션 버튼, 상태 요약 문구가 같은 라벨을 쓰도록 한곳에 모은다.
 */
object Controls {

    /** 빠른 토글 버튼 한 개의 모양 */
    data class QuickButton(val label: String, val isStop: Boolean, val danger: Boolean)

    /** 알림 액션 버튼 한 개의 명세 (PendingIntent 요청 코드 · 제목 · 보낼 서비스 액션) */
    data class NotifActionSpec(val requestCode: Int, val title: String, val action: String)

    const val REQ_STOP_OVERLAY_NOTIF = 101
    const val REQ_STOP_SENDER_NOTIF = 102
    const val REQ_STOP_VD_NOTIF = 103

    /** 미니창이 떠 있으면 빨간 '■ 미니창 끄기', 아니면 '▶ 미니창 띄우기' */
    fun viewerToggle(running: Boolean): QuickButton =
        if (running) QuickButton("■ 미니창 끄기", isStop = true, danger = true)
        else QuickButton("▶ 미니창 띄우기", isStop = false, danger = false)

    /** 송신 중이면 빨간 '■ 송신 중지', 아니면 '▶ 송신 시작' */
    fun senderToggle(running: Boolean): QuickButton =
        if (running) QuickButton("■ 송신 중지", isStop = true, danger = true)
        else QuickButton("▶ 송신 시작", isStop = false, danger = false)

    /** 미니창(OverlayService) 포그라운드 알림에 붙는 액션 — 알림창에서 원터치 종료 */
    fun viewerNotificationActions(): List<NotifActionSpec> = listOf(
        NotifActionSpec(REQ_STOP_OVERLAY_NOTIF, "미니창 끄기", OverlayService.ACTION_STOP)
    )

    /** 화면 송신(SenderService) 포그라운드 알림에 붙는 액션 — 알림창에서 원터치 중지 */
    fun senderNotificationActions(): List<NotifActionSpec> = listOf(
        NotifActionSpec(REQ_STOP_SENDER_NOTIF, "송신 중지", SenderService.ACTION_STOP)
    )

    /** v0.3.0-poc: 가상화면 서비스(VirtualDisplayService) 알림 액션 — 가상화면 모두 해제 후 종료 */
    fun virtualNotificationActions(): List<NotifActionSpec> = listOf(
        NotifActionSpec(REQ_STOP_VD_NOTIF, "가상화면 끄기", VirtualDisplayService.ACTION_STOP)
    )

    /** 첫 화면 한 줄 상태 요약: 미니창 · 송신 · 주소 프로필 · 투명도 */
    fun quickStatus(
        viewerRunning: Boolean,
        senderRunning: Boolean,
        profile: String,
        alphaPercent: Int
    ): String = buildString {
        append(if (viewerRunning) "미니창 ● 떠 있음" else "미니창 ○ 닫힘")
        append(" · ")
        append(if (senderRunning) "송신 ● 송신 중" else "송신 ○ 중지됨")
        append(" · ")
        append(profileIcon(profile)).append(" ").append(profileName(profile))
        append(" · 투명도 ").append(alphaPercent).append("%")
    }

    fun profileIcon(profile: String): String = when (profile) {
        Prefs.PROFILE_EXT -> "🌍"
        Prefs.PROFILE_AUTO -> "🔄"
        else -> "🏠"
    }

    fun profileName(profile: String): String = when (profile) {
        Prefs.PROFILE_EXT -> "외부"
        Prefs.PROFILE_AUTO -> "자동"
        else -> "집"
    }
}
