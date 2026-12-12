package com.dsh.mobile

import android.net.Uri
import android.webkit.WebView
import androidx.webkit.JavaScriptReplyProxy
import androidx.webkit.WebMessageCompat
import androidx.webkit.WebViewCompat
import androidx.webkit.WebViewFeature
import timber.log.Timber

object SecurityBridge {
    private const val ALLOWED_ORIGIN = "http://127.0.0.1:3080"

    fun attach(webView: WebView, onApprovalRequired: () -> Unit) {
        if (WebViewFeature.isFeatureSupported(WebViewFeature.WEB_MESSAGE_LISTENER)) {
            WebViewCompat.addWebMessageListener(
                webView,
                "AndroidBridge",
                setOf(ALLOWED_ORIGIN),
                object : WebViewCompat.WebMessageListener {
                    override fun onPostMessage(
                        view: WebView,
                        message: WebMessageCompat,
                        sourceOrigin: Uri,
                        isMainFrame: Boolean,
                        replyProxy: JavaScriptReplyProxy
                    ) {
                        // 架构级安全：双重校验 Origin，作为第二道防线
                        if (sourceOrigin.toString() != ALLOWED_ORIGIN) {
                            Timber.w("Blocked unauthorized bridge access from: $sourceOrigin")
                            return
                        }

                        val data = message.data ?: return
                        Timber.d("Bridge received message: $data")

                        when (data) {
                            "approval_required" -> onApprovalRequired()
                            "log" -> Timber.i("JS Log received")
                            else -> Timber.w("Unknown message type: $data")
                        }
                        replyProxy.postMessage("ack")
                    }
                }
            )
        } else {
            Timber.e("WebMessageListener not supported on this WebView version")
        }
    }
}
