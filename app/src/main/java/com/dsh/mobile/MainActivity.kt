package com.dsh.mobile

import android.Manifest
import android.annotation.SuppressLint
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Color
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.speech.RecognizerIntent
import android.speech.SpeechRecognizer
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.webkit.PermissionRequest
import android.webkit.WebChromeClient
import android.webkit.WebSettings
import android.webkit.WebView
import android.widget.Button
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity
import androidx.core.app.ActivityCompat
import androidx.core.content.ContextCompat
import androidx.webkit.JavaScriptReplyProxy
import androidx.webkit.WebMessageCompat
import androidx.webkit.WebViewCompat
import androidx.webkit.WebViewFeature

class MainActivity : AppCompatActivity() {

    private var webView: WebView? = null
    private var speechRecognizer: SpeechRecognizer? = null
    private val REQ_AUDIO = 1001

    @SuppressLint("SetJavaScriptEnabled")
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        val wv = WebView(this).apply {
            setBackgroundColor(Color.parseColor("#0f172a"))
            
            // P1 核心加固：收紧 WebView 权限
            settings.apply {
                javaScriptEnabled = true
                domStorageEnabled = true
                databaseEnabled = true
                mediaPlaybackRequiresUserGesture = false
                cacheMode = WebSettings.LOAD_DEFAULT
                
                // 禁用不必要的文件访问，缩小攻击面
                allowFileAccess = false
                allowContentAccess = false
                
                // 严格禁止混合内容 (HTTP/HTTPS 混用)
                mixedContentMode = WebSettings.MIXED_CONTENT_NEVER_ALLOW
            }
        }

        wv.webChromeClient = object : WebChromeClient() {
            override fun onPermissionRequest(request: PermissionRequest?) {
                request?.let {
                    val granted = mutableListOf<String>()
                    for (resource in it.resources) {
                        if (resource == PermissionRequest.RESOURCE_AUDIO_CAPTURE) {
                            if (ContextCompat.checkSelfPermission(
                                    this@MainActivity, Manifest.permission.RECORD_AUDIO
                                ) == PackageManager.PERMISSION_GRANTED
                            ) {
                                granted.add(resource)
                            } else {
                                ActivityCompat.requestPermissions(
                                    this@MainActivity, arrayOf(Manifest.permission.RECORD_AUDIO), REQ_AUDIO
                                )
                            }
                        }
                    }
                    if (granted.isNotEmpty()) it.grant(granted.toTypedArray()) else it.deny()
                }
            }
        }

        // P1 核心安全替换：使用 addWebMessageListener 替代 addJavascriptInterface
        // 必须放在 loadUrl 之前执行
        if (WebViewFeature.isFeatureSupported(WebViewFeature.WEB_MESSAGE_LISTENER)) {
            WebViewCompat.addWebMessageListener(
                wv,
                "AndroidBridge",
                setOf("http://127.0.0.1:3080"), // 仅允许本地 Origin 访问桥接
                object : WebViewCompat.WebMessageListener {
                    override fun onPostMessage(
                        view: WebView,
                        message: WebMessageCompat,
                        sourceOrigin: Uri,
                        isMainFrame: Boolean,
                        replyProxy: JavaScriptReplyProxy
                    ) {
                        val data = message.data ?: return
                        if (data == "approval_required") {
                            runOnUiThread {
                                Toast.makeText(
                                    this@MainActivity,
                                    "收到来自网页的审批通知",
                                    Toast.LENGTH_LONG
                                ).show()
                            }
                            replyProxy.postMessage("ack")
                        }
                    }
                }
            )
        } else {
            runOnUiThread {
                Toast.makeText(this, "当前 WebView 版本不支持安全桥接", Toast.LENGTH_LONG).show()
            }
        }

        wv.webViewClient = object : android.webkit.WebViewClient() {
            override fun onPageFinished(view: WebView?, url: String?) {
                view?.visibility = View.VISIBLE
                injectMobileEnhancements(wv)
            }
        }

        // 底部控制栏
        val controlBar = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            setBackgroundColor(Color.parseColor("#1a1a2e"))
            layoutParams = FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT, dp(48)
            ).apply { gravity = Gravity.BOTTOM }
        }

        fun addCtrl(label: String, action: () -> Unit) {
            val btn = Button(this).apply {
                text = label; textSize = 11f; setTextColor(Color.WHITE)
                setBackgroundColor(Color.TRANSPARENT)
                setOnClickListener { action() }
            }
            controlBar.addView(btn, LinearLayout.LayoutParams(0, dp(48), 1f))
        }

        addCtrl("终端") { wv.evaluateJavascript("window.__dshOpenTerminal && window.__dshOpenTerminal()", null) }
        addCtrl("文件") { wv.evaluateJavascript("window.__dshOpenFileManager && window.__dshOpenFileManager()", null) }
        addCtrl("Git") { wv.evaluateJavascript("window.__dshOpenGitPanel && window.__dshOpenGitPanel()", null) }
        addCtrl("语音") { startVoiceInput(wv) }
        addCtrl("新建") { wv.evaluateJavascript("window.__dshNewSession && window.__dshNewSession()", null) }

        val root = FrameLayout(this)
        root.addView(wv, FrameLayout.LayoutParams(
            FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT
        ))
        root.addView(controlBar)
        setContentView(root)

        this.webView = wv

        val intent = Intent(this, DSHService::class.java)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) startForegroundService(intent)
        else startService(intent)

        // 加载本地页面
        wv.loadUrl("http://127.0.0.1:3080")
    }

    private fun injectMobileEnhancements(wv: WebView) {
        val js = """
            (function() {
                // 代码块复制按钮
                document.querySelectorAll('pre').forEach(function(pre) {
                    if (pre.dataset.enhanced) return;
                    pre.dataset.enhanced = '1';
                    var btn = document.createElement('button');
                    btn.innerText = '⧉';
                    btn.style.cssText = 'position:absolute;right:8px;top:8px;background:#2d2d3d;color:#fff;border:none;padding:4px 8px;border-radius:4px;font-size:14px;z-index:9999';
                    btn.onclick = function() {
                        var code = pre.querySelector('code') ? pre.querySelector('code').innerText : pre.innerText;
                        navigator.clipboard.writeText(code).then(function() {
                            btn.innerText = '✓'; setTimeout(function(){ btn.innerText='⧉'; }, 1500);
                        });
                    };
                    pre.style.position = 'relative';
                    pre.appendChild(btn);
                });

                // P1 适配：使用 postMessage 替代原有的直接方法调用
                const observer = new MutationObserver(function(muts) {
                    muts.forEach(function(m) {
                        const d = document.querySelector('[data-dsh-approval-dialog]');
                        if (d && !d.dataset.notified) {
                            d.dataset.notified = '1';
                            if (window.AndroidBridge) {
                                window.AndroidBridge.postMessage("approval_required");
                            }
                        }
                    });
                });
                observer.observe(document.body, { childList: true, subtree: true });
            })();
        """.trimIndent()
        wv.evaluateJavascript(js, null)
    }

    private fun startVoiceInput(wv: WebView) {
        if (ContextCompat.checkSelfPermission(this, Manifest.permission.RECORD_AUDIO)
            != PackageManager.PERMISSION_GRANTED
        ) {
            ActivityCompat.requestPermissions(this, arrayOf(Manifest.permission.RECORD_AUDIO), REQ_AUDIO)
            return
        }
        speechRecognizer = SpeechRecognizer.createSpeechRecognizer(this)
        val intent = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH).apply {
            putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
            putExtra(RecognizerIntent.EXTRA_LANGUAGE, "zh-CN")
        }
        speechRecognizer?.setRecognitionListener(object : android.speech.RecognitionListener {
            override fun onResults(results: Bundle?) {
                val text = results?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)?.firstOrNull()
                if (!text.isNullOrBlank()) {
                    wv.evaluateJavascript("document.activeElement && (document.activeElement.value = '$text')", null)
                }
            }
            override fun onError(error: Int) {
                runOnUiThread { Toast.makeText(this@MainActivity, "语音识别失败", Toast.LENGTH_SHORT).show() }
            }
            override fun onReadyForSpeech(params: Bundle?) {}
            override fun onBeginningOfSpeech() {}
            override fun onRmsChanged(rmsdB: Float) {}
            override fun onBufferReceived(buffer: ByteArray?) {}
            override fun onEndOfSpeech() {}
            override fun onPartialResults(partialResults: Bundle?) {}
            override fun onEvent(eventType: Int, params: Bundle?) {}
        })
        speechRecognizer?.startListening(intent)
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
        speechRecognizer?.destroy()
        speechRecognizer = null
        super.onDestroy()
    }
}
