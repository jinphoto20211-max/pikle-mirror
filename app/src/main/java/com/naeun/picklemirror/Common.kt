package com.naeun.picklemirror

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.os.Build
import java.net.Inet4Address
import java.net.NetworkInterface

object Notifs {

    const val CHANNEL_VIEWER = "pickle_mirror_viewer"
    const val CHANNEL_SENDER = "pickle_mirror_sender"

    fun ensureChannel(ctx: Context, id: String, name: String) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) return
        val nm = ctx.getSystemService(NotificationManager::class.java) ?: return
        if (nm.getNotificationChannel(id) != null) return
        val ch = NotificationChannel(id, name, NotificationManager.IMPORTANCE_LOW)
        ch.setShowBadge(false)
        nm.createNotificationChannel(ch)
    }

    fun build(ctx: Context, channel: String, title: String, text: String, ongoing: Boolean): Notification {
        ensureChannel(ctx, channel, title)
        val open = PendingIntent.getActivity(
            ctx,
            0,
            Intent(ctx, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )
        val builder = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            Notification.Builder(ctx, channel)
        } else {
            @Suppress("DEPRECATION")
            Notification.Builder(ctx)
        }
        builder.setContentTitle(title)
            .setContentText(text)
            .setSmallIcon(android.R.drawable.ic_menu_view)
            .setContentIntent(open)
            .setOngoing(ongoing)
        return builder.build()
    }
}

object Net {

    /** 이 폰의 IPv4 주소들 (Tailscale 100.x 대역 포함). */
    fun localAddresses(): List<String> {
        val out = mutableListOf<String>()
        try {
            for (nif in java.util.Collections.list(NetworkInterface.getNetworkInterfaces())) {
                if (!nif.isUp || nif.isLoopback) continue
                for (addr in java.util.Collections.list(nif.inetAddresses)) {
                    if (addr is Inet4Address && !addr.isLoopbackAddress) {
                        out.add(addr.hostAddress ?: continue)
                    }
                }
            }
        } catch (e: Exception) {
            // 권한이나 네트워크 상태 문제는 무시
        }
        return out.distinct()
    }

    fun tailscaleFirst(): List<String> =
        localAddresses().sortedBy { if (it.startsWith("100.")) 0 else 1 }
}
