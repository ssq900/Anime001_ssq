package com.dsh.mobile

import android.annotation.SuppressLint
import android.content.Intent
import android.graphics.Color
import android.os.Build
import android.os.Bundle
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.webkit.WebChromeClient
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.Button
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import androidx.webkit.WebViewCompat
import androidx.webkit.WebViewFeature
import kotlinx.coroutines.launch

class MainActivity : AppCompatActivity() {

    private var webView: WebView? = null

    @SuppressLint("SetJavaScriptEnabled")
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        val wv = WebView(this).apply {
            setBackgroundColor(Color.parseColor("#0f172a"))
            settings.javaScriptEnabled = true
            settings.domStorageEnabled = true
            settings.allowFileAccess = false // 安全加固：禁用 file:// 访问
            settings.allowContentAccess = false
        }

        wv.webViewClient = object : WebViewClient() {
            override fun onPageFinished(view: WebView?, url: String?) {
                view?.visibility = View.VISIBLE
            }
        }

        // 严格白名单机制，仅允许 127.0.0.1:3080
        if (WebViewFeature.isFeatureSupported(WebViewFeature.WEB_MESSAGE_LISTENER)) {
            WebViewCompat.addWebMessageListener(
                wv, "AndroidBridge", setOf("http://127.0.0.1:3080"),
                object : WebViewCompat.WebMessageListener {
                    override fun onPostMessage(
                        view: WebView, message: androidx.webkit.WebMessageCompat,
                        sourceOrigin: android.net.Uri, isMainFrame: Boolean,
                        replyProxy: androidx.webkit.JavaScriptReplyProxy
                    ) {
                        runOnUiThread {
                            Toast.makeText(this@MainActivity, "审批请求", Toast.LENGTH_SHORT).show()
                        }
                        replyProxy.postMessage("ack")
                    }
                }
            )
        }

        // 底部控制栏 (保持原有体验)
        val controlBar = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            setBackgroundColor(Color.parseColor("#1a1a2e"))
            layoutParams = FrameLayout.LayoutParams(FrameLayout.LayoutParams.MATCH_PARENT, dp(48)).apply { gravity = Gravity.BOTTOM }
        }

        fun addCtrl(label: String, action: () -> Unit) {
            val btn = Button(this).apply {
                text = label; textSize = 11f; setTextColor(Color.WHITE)
                setBackgroundColor(Color.TRANSPARENT)
                setOnClickListener { action() }
            }
            controlBar.addView(btn, LinearLayout.LayoutParams(0, dp(48), 1f))
        }

        addCtrl("刷新") { wv.reload() }
        addCtrl("停止") { RuntimeManager.stop(); wv.loadUrl("about:blank") }
        addCtrl("重启引擎") { RuntimeManager.stop(); RuntimeManager.start(this) }

        val root = FrameLayout(this)
        root.addView(wv, FrameLayout.LayoutParams(FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT))
        root.addView(controlBar)
        setContentView(root)
        this.webView = wv

        // 启动 Service 保活
        val intent = Intent(this, DSHService::class.java)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) startForegroundService(intent)
        else startService(intent)

        // 现代化状态流观察
        lifecycleScope.launch {
            repeatOnLifecycle(Lifecycle.State.STARTED) {
                RuntimeManager.state.collect { state ->
                    when (state) {
                        RuntimeManager.State.STARTING -> wv.visibility = View.INVISIBLE
                        RuntimeManager.State.RUNNING -> {
                            wv.visibility = View.VISIBLE
                            if (wv.url != "http://127.0.0.1:3080/") {
                                wv.loadUrl("http://127.0.0.1:3080")
                            }
                        }
                        RuntimeManager.State.ERROR -> {
                            wv.loadData("<h1>引擎崩溃，正在尝试自动恢复...</h1>", "text/html", "UTF-8")
                        }
                        RuntimeManager.State.STOPPED -> {
                            wv.loadData("<h1>引擎已停止</h1>", "text/html", "UTF-8")
                        }
                    }
                }
            }
        }
    }

    private fun dp(v: Int): Int = (v * resources.displayMetrics.density).toInt()

    override fun onDestroy() {
        webView?.let { wv ->
            (wv.parent as? ViewGroup)?.removeView(wv)
            wv.stopLoading()
            wv.clearHistory()
            wv.removeAllViews()
            wv.destroy()
        }
        webView = null
        super.onDestroy()
    }
}
