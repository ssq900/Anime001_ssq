package com.dsh.mobile

import android.app.*
import android.content.Intent
import android.os.Build
import android.os.IBinder

class DSHService : Service() {
    override fun onCreate() {
        super.onCreate()
        startForeground(1, buildNotification())
        RuntimeManager.start(this)
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int = START_STICKY

    private fun buildNotification(): Notification {
        val ch = "dsh_ch"
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val channel = NotificationChannel(ch, "DSH", NotificationManager.IMPORTANCE_LOW)
            getSystemService(NotificationManager::class.java).createNotificationChannel(channel)
        }
        return Notification.Builder(this, ch)
            .setContentTitle("DSH Mobile").setContentText("引擎运行中")
            .setSmallIcon(android.R.drawable.stat_sys_download).build()
    }

    override fun onDestroy() {
        RuntimeManager.stop()
        super.onDestroy()
    }

    override fun onBind(intent: Intent?): IBinder? = null
}
