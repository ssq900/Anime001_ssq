package com.dsh.mobile

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.graphics.drawable.GradientDrawable
import android.view.Gravity
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast

/** Owns chat transcript bubble construction and placement, independent of Activity state. */
internal class ChatMessageRenderer(
    private val context: Context,
    private val textColor: Int,
    private val assistantBubbleColor: Int,
    private val userBubbleColor: Int
) {
    fun createMessageView(message: ChatMessageUi): TextView = TextView(context).apply {
        text = "${message.author}\n${message.body}"
        textSize = 13f
        setTextColor(textColor)
        maxWidth = dp(300)
        setPadding(dp(12), dp(10), dp(12), dp(10))
        background = GradientDrawable().apply {
            setColor(if (message.user) userBubbleColor else assistantBubbleColor)
            cornerRadius = dp(14).toFloat()
        }
        setTextIsSelectable(true)
        setOnLongClickListener {
            val clipboard = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
            clipboard.setPrimaryClip(ClipData.newPlainText(message.author, message.body))
            Toast.makeText(context, "已复制消息", Toast.LENGTH_SHORT).show()
            true
        }
    }

    fun layoutParams(message: ChatMessageUi? = null) =
        LinearLayout.LayoutParams(-2, -2).apply {
            gravity = if (message?.user == true) Gravity.END else Gravity.START
            bottomMargin = dp(8)
        }

    private fun dp(value: Int): Int =
        (value * context.resources.displayMetrics.density).toInt()
}
