package com.github.shirorikka.takanashi.data.cast

import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.Service
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.IBinder
import androidx.core.app.NotificationCompat
import com.github.shirorikka.takanashi.R

/**
 * 中转投屏期间的前台服务：仅用于让系统保持进程存活，并常驻通知提醒用户
 * "手机须留在局域网且保持前台"。代理服务器本身由 [LocalRelayProxy] 持有；
 * 本服务随中转开始启动、停止投屏时停止。
 */
class RelayCastService : Service() {

    override fun onCreate() {
        super.onCreate()
        ensureChannel()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val notification = NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_launcher_monochrome)
            .setContentTitle(getString(R.string.relay_service_title))
            .setContentText(getString(R.string.relay_service_text))
            .setPriority(NotificationCompat.PRIORITY_LOW)
            .setOngoing(true)
            .build()
        startForeground(
            NOTIFICATION_ID,
            notification,
            ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC,
        )
        return START_NOT_STICKY
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onTimeout(startId: Int, fgsType: Int) {
        // 单次中转超过系统 dataSync 前台服务时限（6 小时）：主动停止本服务
        stopSelf(startId)
    }

    private fun ensureChannel() {
        val manager = getSystemService(NotificationManager::class.java) ?: return
        val channel = NotificationChannel(
            CHANNEL_ID,
            getString(R.string.relay_channel_name),
            NotificationManager.IMPORTANCE_LOW,
        ).apply {
            description = getString(R.string.relay_channel_desc)
        }
        manager.createNotificationChannel(channel)
    }

    private companion object {
        const val CHANNEL_ID = "relay_cast"
        const val NOTIFICATION_ID = 1001
    }
}
