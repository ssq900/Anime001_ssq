package com.dsh.mobile

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.os.Build
import androidx.core.app.NotificationCompat
import androidx.core.app.RemoteInput

object NotificationHelper {
    const val CHANNEL_SERVICE = "dsh_service_channel"
    const val CHANNEL_ALERT = "dsh_alert_channel"
    const val ACTION_APPROVAL_REPLY = "com.dsh.mobile.APPROVAL_REPLY"
    const val KEY_APPROVAL_REPLY = "key_approval_reply"

    fun createChannels(context: Context) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val manager = context.getSystemService(NotificationManager::class.java)
            
            // 前台服务低优先级通知
            val serviceChannel = NotificationChannel(
                CHANNEL_SERVICE, "引擎服务状态", NotificationManager.IMPORTANCE_LOW
            ).apply { setShowBadge(false) }
            manager.createNotificationChannel(serviceChannel)

            // 审批与完成高优先级通知
            val alertChannel = NotificationChannel(
                CHANNEL_ALERT, "任务与审批通知", NotificationManager.IMPORTANCE_HIGH
            ).apply { enableVibration(true) }
            manager.createNotificationChannel(alertChannel)
        }
    }

    fun buildServiceNotification(context: Context, text: String): Notification {
        val intent = Intent(context, MainActivity::class.java)
        val pendingIntent = PendingIntent.getActivity(
            context, 0, intent, PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        return NotificationCompat.Builder(context, CHANNEL_SERVICE)
            .setContentTitle("DSH Mobile 运行中")
            .setContentText(text)
            .setSmallIcon(android.R.drawable.stat_sys_download)
            .setContentIntent(pendingIntent)
            .setOngoing(true)
            .build()
    }

    fun sendTaskComplete(context: Context, summary: String) {
        val intent = Intent(context, MainActivity::class.java)
        val pendingIntent = PendingIntent.getActivity(
            context, 1, intent, PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        val notification = NotificationCompat.Builder(context, CHANNEL_ALERT)
            .setContentTitle("AI 任务已完成")
            .setContentText(summary)
            .setSmallIcon(android.R.drawable.ic_dialog_info)
            .setContentIntent(pendingIntent)
            .setAutoCancel(true)
            .setPriority(NotificationCompat.PRIORITY_HIGH)
            .build()
        (context.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager).notify(2, notification)
    }

    fun sendApprovalRequest(context: Context, text: String) {
        // 1. 同意 Action
        val approveIntent = Intent(context, ApprovalReceiver::class.java).apply {
            action = ACTION_APPROVAL_REPLY
            putExtra("approved", true)
        }
        val approvePendingIntent = PendingIntent.getBroadcast(
            context, 3, approveIntent, PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        // 2. 拒绝 Action
        val denyIntent = Intent(context, ApprovalReceiver::class.java).apply {
            action = ACTION_APPROVAL_REPLY
            putExtra("approved", false)
        }
        val denyPendingIntent = PendingIntent.getBroadcast(
            context, 4, denyIntent, PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        // 3. 快捷文字回复 Action (RemoteInput)
        val remoteInput = RemoteInput.Builder(KEY_APPROVAL_REPLY).setLabel("输入补充回复...").build()
        val replyIntent = Intent(context, ApprovalReceiver::class.java).apply {
            action = ACTION_APPROVAL_REPLY
            putExtra("approved", true)
        }
        val replyPendingIntent = PendingIntent.getBroadcast(
            context, 5, replyIntent, PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_MUTABLE
        )
        val replyAction = NotificationCompat.Action.Builder(
            android.R.drawable.ic_menu_send, "文字回复", replyPendingIntent
        ).addRemoteInput(remoteInput).build()

        val notification = NotificationCompat.Builder(context, CHANNEL_ALERT)
            .setContentTitle("需要您的审批")
            .setContentText(text)
            .setSmallIcon(android.R.drawable.ic_dialog_alert)
            .setPriority(NotificationCompat.PRIORITY_HIGH)
            .setAutoCancel(true)
            .addAction(android.R.drawable.ic_menu_check, "同意", approvePendingIntent)
            .addAction(android.R.drawable.ic_menu_close_clear_cancel, "拒绝", denyPendingIntent)
            .addAction(replyAction)
            .build()

        (context.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager).notify(3, notification)
    }
}
