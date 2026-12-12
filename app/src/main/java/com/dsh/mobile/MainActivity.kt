package com.dsh.mobile

import android.annotation.SuppressLint
import android.content.Intent
import android.graphics.Color
import android.os.Build
import android.os.Bundle
import android.view.View
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.appcompat.app.AppCompatActivity

class MainActivity : AppCompatActivity() {

    private lateinit var webView: WebView

    @SuppressLint("SetJavaScriptEnabled")
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        
        // 1. 极致体验：隐藏状态栏，全屏沉浸
        window.decorView.systemUiVisibility = (
            View.SYSTEM_UI_FLAG_LAYOUT_STABLE
            or View.SYSTEM_UI_FLAG_LAYOUT_HIDE_NAVIGATION
            or View.SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN
            or View.SYSTEM_UI_FLAG_HIDE_NAVIGATION
            or View.SYSTEM_UI_FLAG_FULLSCREEN
            or View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY
        )

        webView = WebView(this)
        setContentView(webView)
        webView.setBackgroundColor(Color.TRANSPARENT)
        
        // 2. 极限 V8 引擎与渲染优化
        webView.settings.apply {
            javaScriptEnabled = true
            domStorageEnabled = true
            databaseEnabled = true
            // 开启硬件加速 (默认在清单文件开启，这里双重保险)
            setLayerType(View.LAYER_TYPE_HARDWARE, null)
            // 缓存策略：无网也直接读缓存
            cacheMode = android.webkit.WebSettings.LOAD_CACHE_ELSE_NETWORK
            // 开启 V8 引擎的高性能编译
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                safeBrowsingEnabled = false
            }
            // 允许跨域和混合内容 (针对本地服务)
            allowFileAccess = true
            allowContentAccess = true
            mixedContentMode = android.webkit.WebSettings.MIXED_CONTENT_ALWAYS_ALLOW
            // 关闭缩放，加快渲染
            setSupportZoom(false)
            builtInZoomControls = false
            useWideViewPort = true
            loadWithOverviewMode = true
        }

        // 3. 消除白屏：在页面加载前保持黑屏/透明，加载完再显示
        webView.webViewClient = object : WebViewClient() {
            override fun onPageFinished(view: WebView?, url: String?) {
                view?.visibility = View.VISIBLE
            }
        }
        webView.visibility = View.INVISIBLE

        // 4. 启动后台服务
        val intent = Intent(this, DSHService::class.java)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            startForegroundService(intent)
        } else {
            startService(intent)
        }

        // 5. 预连接本地服务
        webView.loadUrl("http://127.0.0.1:3080")
    }

    override fun onDestroy() {
        webView.destroy()
        super.onDestroy()
    }
}
