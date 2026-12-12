package com.dsh.mobile

import android.annotation.SuppressLint
import android.content.Intent
import android.graphics.Color
import android.os.Build
import android.os.Bundle
import android.view.View
import android.webkit.WebView
import androidx.appcompat.app.AppCompatActivity

class MainActivity : AppCompatActivity() {

    private lateinit var webView: WebView

    @SuppressLint("SetJavaScriptEnabled")
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        
        // 极致渲染：直接创建 WebView 作为根视图，省去 XML 解析与布局嵌套
        webView = WebView(this).apply {
            setBackgroundColor(Color.parseColor("#0f172a")) // 无缝过渡色
            visibility = View.INVISIBLE
        }
        setContentView(webView)

        webView.settings.apply {
            javaScriptEnabled = true
            domStorageEnabled = true
            cacheMode = android.webkit.WebSettings.LOAD_NO_CACHE
            allowFileAccess = true
            // 禁用缩放相关模块，释放 CPU
            setSupportZoom(false)
            builtInZoomControls = false
            displayZoomControls = false
        }

        // 强制 WebView 渲染进程优先分配 CPU
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            webView.setRendererPriorityPolicy(WebView.RENDERER_PRIORITY_IMPORTANT, false)
        }

        // 监听全局请求，检测到 127.0.0.1 通了立刻显示，不等 DOM 完整解析
        webView.webViewClient = object : android.webkit.WebViewClient() {
            override fun onPageStarted(view: WebView?, url: String?, favicon: android.graphics.Bitmap?) {
                super.onPageStarted(view, url, favicon)
                view?.visibility = View.VISIBLE // 只要开始读取就显示
            }
        }

        val intent = Intent(this, DSHService::class.java)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            startForegroundService(intent)
        } else {
            startService(intent)
        }

        // 微秒级轮询重试加载，网络栈一就绪立刻连上
        Thread {
            var success = false
            val startTime = System.currentTimeMillis()
            while (!success && System.currentTimeMillis() - startTime < 5000) {
                try {
                    val socket = java.net.Socket("127.0.0.1", 3080)
                    socket.close()
                    success = true
                } catch (e: Exception) {
                    Thread.sleep(10) // 10ms 极速重试
                }
            }
            runOnUiThread {
                webView.loadUrl("http://127.0.0.1:3080")
            }
        }.start()
    }

    override fun onDestroy() {
        webView.destroy()
        super.onDestroy()
    }
}
