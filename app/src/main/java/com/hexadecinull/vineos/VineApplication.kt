package com.hexadecinull.vineos

import android.app.Application
import android.app.NotificationChannel
import android.app.NotificationManager
import android.os.Build
import dagger.hilt.android.HiltAndroidApp
import java.util.Locale

@HiltAndroidApp
class VineApplication : Application() {
    override fun onCreate() {
        super.onCreate()
        // 应用语言固定为简体中文，确保日期/数字格式化与系统组件保持一致
        Locale.setDefault(Locale.SIMPLIFIED_CHINESE)
        createNotificationChannels()
    }

    private fun createNotificationChannels() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val nm = getSystemService(NotificationManager::class.java)
            nm.createNotificationChannel(
                NotificationChannel(
                    CHANNEL_VM_RUNNING,
                    "运行中的虚拟机",
                    NotificationManager.IMPORTANCE_LOW,
                ).apply {
                    description = "VineOS 虚拟机运行时显示的常驻通知"
                    setShowBadge(false)
                },
            )
            nm.createNotificationChannel(
                NotificationChannel(
                    CHANNEL_ROM_DOWNLOAD,
                    "ROM 下载",
                    NotificationManager.IMPORTANCE_LOW,
                ).apply {
                    description = "ROM 镜像下载进度通知"
                    setShowBadge(false)
                },
            )
        }
    }

    companion object {
        const val CHANNEL_VM_RUNNING = "vine_vm_running"
        const val CHANNEL_ROM_DOWNLOAD = "vine_rom_download"
    }
}
