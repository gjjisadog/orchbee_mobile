package com.orchbee.mobile.notify

import android.app.Service
import android.content.Intent

class WatchForegroundService : Service() {
    // Main thread only. Monitoring belongs to the current workbench and never restarts unattended.
    companion object {
        var listener: ((Boolean, String?) -> Unit)? = null
    }

    override fun onBind(intent: Intent?) = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == "stop" || listener == null) finish(null)
        else try {
            val notifier = OrchbeeNotifier(this)
            if (!notifier.allowed()) finish("通知权限或监看渠道已关闭")
            else {
                startForeground(1, notifier.ongoing())
                listener?.invoke(true, null)
            }
        } catch (_: RuntimeException) {
            finish("系统限制前台服务")
        }
        return START_NOT_STICKY
    }

    private fun finish(reason: String?) {
        listener?.invoke(false, reason)
        stopForeground(STOP_FOREGROUND_REMOVE)
        stopSelf()
    }

    override fun onTimeout(startId: Int, fgsType: Int) = finish("后台同步时长已达系统上限")
    override fun onDestroy() {
        listener?.invoke(false, "监看服务已停止")
        super.onDestroy()
    }
}
