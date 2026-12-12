package com.dsh.mobile

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.Service
import android.content.Intent
import android.os.Build
import android.os.IBinder
import java.io.File

class DSHService : Service() {

    private var process: Process? = null

    override fun onCreate() {
        super.onCreate()
        startForeground(1, buildNotification())
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (process == null || !process!!.isAlive) {
            // 异步执行解压，避免 ANR
            Thread {
                val node = TermuxInstaller.install(this)
                val home = File(filesDir, "home")
                
                // 提速核心：注入 Node V8 引擎的极致优化参数
                val pb = ProcessBuilder(
                    node.absolutePath,
                    "--max-old-space-size=512", // 限制内存，避免 GC 抖动
                    "--jitless",                // 关闭 JIT，加快冷启动速度（视版本而定）
                    "--v8-pool-size=4",         // 限制线程池
                    "server.js"
                )
                pb.directory(home)
                pb.redirectErrorStream(true)
                
                // 将 Node 的 stdout/stderr 丢弃，避免管道阻塞导致卡顿
                pb.redirectOutput(ProcessBuilder.Redirect.DISCARD)
                pb.redirectError(ProcessBuilder.Redirect.DISCARD)

                process = pb.start()
            }.start()
        }
        return START_STICKY
    }

    private fun buildNotification(): Notification {
        val channelId = "dsh_channel"
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val channel = NotificationChannel(
                channelId, "DSH Service", NotificationManager.IMPORTANCE_MIN // 降低优先级
            )
            getSystemService(NotificationManager::class.java).createNotificationChannel(channel)
        }
        return Notification.Builder(this, channelId)
            .setContentTitle("DSH Mobile")
            .setContentText("引擎运行中")
            .setSmallIcon(android.R.drawable.stat_sys_download)
            .build()
    }

    override fun onDestroy() {
        process?.destroy()
        super.onDestroy()
    }

    override fun onBind(intent: Intent?): IBinder? = null
}
