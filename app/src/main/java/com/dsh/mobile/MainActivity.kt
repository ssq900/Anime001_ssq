package com.dsh.mobile

import android.annotation.SuppressLint
import android.content.Intent
import android.graphics.Color
import android.os.Build
import android.os.Bundle
import android.view.View
import android.view.ViewGroup
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.Toast
import androidx.activity.viewModels
import androidx.appcompat.app.AppCompatActivity
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import kotlinx.coroutines.launch
import timber.log.Timber

class MainActivity : AppCompatActivity() {

    private var webView: WebView? = null
    private val viewModel: DSHViewModel by viewModels()

    @SuppressLint("SetJavaScriptEnabled")
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        Timber.plant(Timber.DebugTree())

        // 极致沉浸：隐藏状态栏与导航栏
        window.decorView.systemUiVisibility = (
            View.SYSTEM_UI_FLAG_LAYOUT_STABLE
            or View.SYSTEM_UI_FLAG_LAYOUT_HIDE_NAVIGATION
            or View.SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN
            or View.SYSTEM_UI_FLAG_HIDE_NAVIGATION
            or View.SYSTEM_UI_FLAG_FULLSCREEN
            or View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY
        )

        val wv = WebView(this).apply {
            setBackgroundColor(Color.parseColor("#0f172a"))
            settings.apply {
                javaScriptEnabled = true
                domStorageEnabled = true
                databaseEnabled = true
                allowFileAccess = false
                allowContentAccess = false
                // 关闭缩放，降低渲染负担
                setSupportZoom(false)
                builtInZoomControls = false
                displayZoomControls = false
            }
        }

        wv.webViewClient = object : WebViewClient() {
            override fun onPageFinished(view: WebView?, url: String?) {
                view?.visibility = View.VISIBLE
            }
        }

        CapabilityBridge.attach(wv, this) {
            runOnUiThread { Toast.makeText(this, "原生能力被调用", Toast.LENGTH_SHORT).show() }
        }

        setContentView(wv)
        this.webView = wv

        val intent = Intent(this, DSHService::class.java)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) startForegroundService(intent)
        else startService(intent)

        lifecycleScope.launch {
            repeatOnLifecycle(Lifecycle.State.STARTED) {
                viewModel.uiState.collect { state ->
                    when (state) {
                        RuntimeManager.State.STARTING -> wv.visibility = View.INVISIBLE
                        RuntimeManager.State.RUNNING -> {
                            wv.visibility = View.VISIBLE
                            if (wv.url != "http://127.0.0.1:3080/") wv.loadUrl("http://127.0.0.1:3080")
                        }
                        RuntimeManager.State.ERROR -> wv.loadData("<h1>引擎异常</h1>", "text/html", "UTF-8")
                        RuntimeManager.State.STOPPED -> wv.loadData("<h1>引擎停止</h1>", "text/html", "UTF-8")
                    }
                }
            }
        }
    }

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
