package com.dsh.mobile

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.net.Uri
import android.os.Build
import android.os.VibrationEffect
import android.os.Vibrator
import android.os.VibratorManager
import android.webkit.WebView
import androidx.webkit.JavaScriptReplyProxy
import androidx.webkit.WebMessageCompat
import androidx.webkit.WebViewCompat
import androidx.webkit.WebViewFeature
import org.json.JSONObject
import timber.log.Timber

object CapabilityBridge {
    private const val ALLOWED_ORIGIN = "http://127.0.0.1:3080"

    fun attach(webView: WebView, context: Context, onApprovalRequired: () -> Unit) {
        if (!WebViewFeature.isFeatureSupported(WebViewFeature.WEB_MESSAGE_LISTENER)) return

        WebViewCompat.addWebMessageListener(
            webView, "AndroidBridge", setOf(ALLOWED_ORIGIN),
            object : WebViewCompat.WebMessageListener {
                override fun onPostMessage(
                    view: WebView, message: WebMessageCompat,
                    sourceOrigin: Uri, isMainFrame: Boolean, replyProxy: JavaScriptReplyProxy
                ) {
                    if (sourceOrigin.toString() != ALLOWED_ORIGIN) return

                    val data = message.data ?: return
                    try {
                        val json = JSONObject(data)
                        val action = json.optString("action")

                        when (action) {
                            "approval_required" -> onApprovalRequired()
                            
                            "copy" -> {
                                val text = json.optString("text")
                                val clipboard = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
                                clipboard.setPrimaryClip(ClipData.newPlainText("DSH", text))
                                replyProxy.postMessage("{\"status\":\"success\"}")
                            }
                            
                            "vibrate" -> {
                                val duration = json.optLong("duration", 50L)
                                val vibrator = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                                    val vibratorManager = context.getSystemService(Context.VIBRATOR_MANAGER_SERVICE) as VibratorManager
                                    vibratorManager.defaultVibrator
                                } else {
                                    context.getSystemService(Context.VIBRATOR_SERVICE) as Vibrator
                                }
                                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                                    vibrator.vibrate(VibrationEffect.createOneShot(duration, VibrationEffect.DEFAULT_AMPLITUDE))
                                } else {
                                    vibrator.vibrate(duration)
                                }
                                replyProxy.postMessage("{\"status\":\"success\"}")
                            }
                            
                            "log" -> {
                                Timber.i("JS Log: ${json.optString("text")}")
                            }
                        }
                    } catch (e: Exception) {
                        Timber.e(e, "Bridge error")
                    }
                }
            }
        )
    }
}
