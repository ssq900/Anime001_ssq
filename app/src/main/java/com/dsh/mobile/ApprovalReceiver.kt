package com.dsh.mobile

import android.app.NotificationManager
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import androidx.core.app.RemoteInput

class ApprovalReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context?, intent: Intent?) {
        if (intent?.action == NotificationHelper.ACTION_APPROVAL_REPLY) {
            val approved = intent.getBooleanExtra("approved", false)
            val remoteInput = RemoteInput.getResultsFromIntent(intent)
            val text = remoteInput?.getCharSequence(NotificationHelper.KEY_APPROVAL_REPLY)?.toString()

            // 发送广播给 MainActivity 处理
            val replyIntent = Intent("com.dsh.mobile.APPROVAL_REPLY_UI").apply {
                putExtra("approved", approved)
                if (!text.isNullOrBlank()) putExtra("text", text)
            }
            context?.sendBroadcast(replyIntent)
            
            // 清除通知
            (context?.getSystemService(Context.NOTIFICATION_SERVICE) as? NotificationManager)?.cancel(3)
        }
    }
}
