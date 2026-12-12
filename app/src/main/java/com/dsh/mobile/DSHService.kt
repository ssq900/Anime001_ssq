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
            // 开启纯后台线程，绝不阻塞主线程一毫秒
            Thread {
                val node = TermuxInstaller.install(this)
                val home = File(filesDir, "home")
                
                // 内存级启动：直接在命令行内联 JS 代码，实现 0 磁盘 IO
                val jsCode = "const http=require('http');http.createServer((q,r)=>{r.writeHead(200,{'Content-Type':'text/html;charset=utf-8'});r.end('<body style=\"background:#0f172a;color:#fff;display:flex;justify-content:center;align-items:center;height:100vh;font-family:sans-serif\"><h1>⚡ DSH Turbo</h1></body>')}).listen(3080,'127.0.0.1')"
                
                // V8 引擎火力全开参数
                val pb = ProcessBuilder(
                    node.absolutePath,
                    "--max-semi-space-size=16", // 减少新生代 GC 频率
                    "--max-old-space-size=512", // 固定老生代大小
                    "--no-warnings",            // 禁止输出警告
                    "--no-deprecation",
                    "-e", jsCode                // 内存执行
                )
                pb.directory(home)
                
                // 抛弃所有输出流，防止 I/O 阻塞导致的卡顿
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
            val channel = NotificationChannel(channelId, "DSH Engine", NotificationManager.IMPORTANCE_MIN)
            getSystemService(NotificationManager::class.java).createNotificationChannel(channel)
        }
        return Notification.Builder(this, channelId)
            .setContentTitle("DSH Mobile")
            .setContentText("Turbo 引擎运行中")
            .setSmallIcon(android.R.drawable.stat_sys_download)
            .build()
    }

    override fun onDestroy() {
        process?.destroy()
        super.onDestroy()
    }

    override fun onBind(intent: Intent?): IBinder? = null
}
