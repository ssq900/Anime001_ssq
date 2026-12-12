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
    private var watchdog: Thread? = null
    @Volatile private var running = true

    override fun onCreate() {
        super.onCreate()
        startForeground(1, buildNotification())
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (process == null || !process!!.isAlive) {
            val node = TermuxInstaller.install(this)
            val home = File(filesDir, "home")
            startNode(node, home)
            startWatchdog(node.absolutePath, home)
        }
        // 返回 START_STICKY，但在超时被杀后要防止系统死循环重启
        return START_STICKY
    }

    // Android 15+ 专用回调：前台服务超时（如 dataSync 超过 6 小时）
    override fun onTimeout(startId: Int, fgsType: Int) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.VANILLA_ICE_CREAM) {
            super.onTimeout(startId, fgsType)
        }
        // 超时后必须自行停止服务，否则系统会抛出 RemoteServiceException 导致应用崩溃
        stopSelf()
        
        // 通知用户引擎已被系统回收
        val nm = getSystemService(NotificationManager::class.java)
        val timeoutNotification = Notification.Builder(this, "dsh_ch")
            .setContentTitle("DSH 引擎已休眠")
            .setContentText("由于系统后台时长限制，引擎已停止。请重新打开 App 恢复运行。")
            .setSmallIcon(android.R.drawable.stat_notify_error)
            .build()
        nm.notify(2, timeoutNotification)
    }

    private fun startNode(node: File, home: File) {
        val js = "require('http').createServer((q,r)=>{r.writeHead(200,{'Content-Type':'text/html;charset=utf-8'});r.end('<h1>DSH Mobile</h1>')}).listen(3080,'127.0.0.1')"
        val pb = ProcessBuilder(
            node.absolutePath,
            "--max-old-space-size=512", "--no-warnings", "-e", js
        ).directory(home)
        pb.redirectOutput(ProcessBuilder.Redirect.DISCARD)
        pb.redirectError(ProcessBuilder.Redirect.DISCARD)
        process = pb.start()
    }

    private fun startWatchdog(nodePath: String, home: File) {
        watchdog = Thread {
            while (running) {
                if (process == null || !process!!.isAlive) {
                    Thread.sleep(1000)
                    if (!running) break
                    try { startNode(File(nodePath), home) } catch (_: Exception) { Thread.sleep(2000) }
                }
                Thread.sleep(3000)
            }
        }.also { it.isDaemon = true; it.start() }
    }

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
        running = false
        watchdog?.interrupt()
        process?.destroy()
        super.onDestroy()
    }

    override fun onBind(intent: Intent?): IBinder? = null
}
