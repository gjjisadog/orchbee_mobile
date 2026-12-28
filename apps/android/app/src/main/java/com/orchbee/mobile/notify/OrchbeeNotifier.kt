package com.orchbee.mobile.notify

import android.Manifest
import android.app.*
import android.content.*
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import com.orchbee.mobile.ui.MainActivity

const val EXTRA_TERMINAL_ID = "terminalId"
const val EXTRA_SESSION_ID = "sessionId"
private const val WATCH = "watch"
private const val ALERT = "agent"
private const val QUIET = "summary"
private const val FLAGS = PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT

class OrchbeeNotifier(private val app: Context) {
    private val manager = app.getSystemService(NotificationManager::class.java)
    init {
        manager.createNotificationChannels(listOf(
            NotificationChannel(WATCH, "持续监看", NotificationManager.IMPORTANCE_LOW),
            NotificationChannel(ALERT, "阻塞和错误", NotificationManager.IMPORTANCE_HIGH),
            NotificationChannel(QUIET, "静默摘要", NotificationManager.IMPORTANCE_LOW)
        ))
    }

    fun allowed() = (Build.VERSION.SDK_INT < 33 ||
        app.checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) == PackageManager.PERMISSION_GRANTED) &&
        manager.areNotificationsEnabled() && manager.getNotificationChannel(WATCH)?.importance != NotificationManager.IMPORTANCE_NONE

    private fun builder(channel: String) = Notification.Builder(app, channel)
        .setSmallIcon(android.R.drawable.stat_notify_sync)
        .setVisibility(Notification.VISIBILITY_PRIVATE)
        .setPublicVersion(Notification.Builder(app, channel).setSmallIcon(android.R.drawable.stat_notify_sync)
            .setContentTitle("Orchbee").build())

    fun ongoing(): Notification {
        val stop = PendingIntent.getService(app, 0, Intent(app, WatchForegroundService::class.java)
            .setAction("stop"), FLAGS)
        return builder(WATCH).setContentTitle("Orchbee 正在监看").setOngoing(true)
            .addAction(Notification.Action.Builder(null, "停止监看", stop).build()).build()
    }

    fun post(session: String, n: Notice) {
        if (n.target == null) return manager.cancel(n.tag, 2)
        if (!allowed()) return
        val intent = Intent(app, MainActivity::class.java).setAction("review")
            .setData(Uri.Builder().scheme("orchbee").appendPath(session).appendPath(n.target).build())
            .putExtra(EXTRA_TERMINAL_ID, n.target).putExtra(EXTRA_SESSION_ID, session)
            .addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP)
        val notification = builder(if (n.silent) QUIET else ALERT).setOnlyAlertOnce(n.silent)
            .setContentTitle(n.title).setContentText(n.target).setAutoCancel(true)
            .setContentIntent(PendingIntent.getActivity(app, 0, intent, FLAGS)).build()
        try { manager.notify(n.tag, 2, notification) } catch (_: SecurityException) { /* Permission revoked */ }
    }
}
