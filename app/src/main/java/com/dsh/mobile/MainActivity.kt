package com.dsh.mobile

import android.Manifest
import android.annotation.SuppressLint
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Color
import android.os.Build
import android.os.Bundle
import android.speech.RecognizerIntent
import android.speech.SpeechRecognizer
import android.view.Gravity
import android.view.View
import android.webkit.JavascriptInterface
import android.webkit.PermissionRequest
import android.webkit.WebChromeClient
import android.webkit.WebView
import android.widget.Button
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity
import androidx.core.app.ActivityCompat
import androidx.core.content.ContextCompat

class MainActivity : AppCompatActivity() {

    private lateinit var webView: WebView
    private var speechRecognizer: SpeechRecognizer? = null
    private val REQ_AUDIO = 1001

    @SuppressLint("SetJavaScriptEnabled")
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        webView = WebView(this)
        webView.setBackgroundColor(Color.parseColor("#0f172a"))

        webView.settings.apply {
            javaScriptEnabled = true
            domStorageEnabled = true
            databaseEnabled = true
            allowFileAccess = true
            mediaPlaybackRequiresUserGesture = false
            cacheMode = android.webkit.WebSettings.LOAD_DEFAULT
        }

        webView.webChromeClient = object : WebChromeClient() {
            override fun onPermissionRequest(request: PermissionRequest?) {
                request?.let {
                    val granted = mutableListOf<String>()
                    for (resource in it.resources) {
                        if (resource == PermissionRequest.RESOURCE_AUDIO_CAPTURE) {
                            if (ContextCompat.checkSelfPermission(
                                    this@MainActivity,
                                    Manifest.permission.RECORD_AUDIO
                                ) == PackageManager.PERMISSION_GRANTED
                            ) {
                                granted.add(resource)
                            } else {
                                ActivityCompat.requestPermissions(
                                    this@MainActivity,
                                    arrayOf(Manifest.permission.RECORD_AUDIO),
                                    REQ_AUDIO
                                )
                            }
                        }
                    }
                    if (granted.isNotEmpty()) it.grant(granted.toTypedArray()) else it.deny()
                }
            }
        }

        webView.addJavascriptInterface(object {
            @JavascriptInterface
            fun onApprovalRequired(text: String) {
                runOnUiThread {
                    Toast.makeText(this@MainActivity, "审批请求：$text", Toast.LENGTH_LONG).show()
                }
            }
        }, "AndroidBridge")

        webView.webViewClient = object : android.webkit.WebViewClient() {
            override fun onPageFinished(view: WebView?, url: String?) {
                view?.visibility = View.VISIBLE
                injectMobileEnhancements()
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

        addCtrl("终端") { webView.evaluateJavascript("window.__dshOpenTerminal && window.__dshOpenTerminal()", null) }
        addCtrl("文件") { webView.evaluateJavascript("window.__dshOpenFileManager && window.__dshOpenFileManager()", null) }
        addCtrl("Git") { webView.evaluateJavascript("window.__dshOpenGitPanel && window.__dshOpenGitPanel()", null) }
        addCtrl("语音") { startVoiceInput() }
        addCtrl("新建") { webView.evaluateJavascript("window.__dshNewSession && window.__dshNewSession()", null) }

        val root = FrameLayout(this)
        root.addView(webView, FrameLayout.LayoutParams(
            FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT
        ))
        root.addView(controlBar)
        setContentView(root)

        // 启动服务并连接
        val intent = Intent(this, DSHService::class.java)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) startForegroundService(intent)
        else startService(intent)

        webView.loadUrl("http://127.0.0.1:3080")
    }

    private fun injectMobileEnhancements() {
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

                // 流式渲染合并（如果页面有流式输出容器）
                let pending = [], scheduled = false;
                function flush() {
                    if (pending.length === 0) { scheduled = false; return; }
                    const el = document.querySelector('[data-dsh-streaming]');
                    if (el) el.appendChild(document.createTextNode(pending.join('')));
                    pending = []; scheduled = false;
                }
                window.__dshStreamChunk = function(c) {
                    pending.push(c);
                    if (!scheduled) { scheduled = true; requestAnimationFrame(flush); }
                };

                // 审批弹窗监听
                const observer = new MutationObserver(function(muts) {
                    muts.forEach(function(m) {
                        const d = document.querySelector('[data-dsh-approval-dialog]');
                        if (d && !d.dataset.notified) {
                            d.dataset.notified = '1';
                            if (window.AndroidBridge) {
                                AndroidBridge.onApprovalRequired(d.innerText.substring(0, 80));
                            }
                        }
                    });
                });
                observer.observe(document.body, { childList: true, subtree: true });
            })();
        """.trimIndent()
        webView.evaluateJavascript(js, null)
    }

    private fun startVoiceInput() {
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
                    webView.evaluateJavascript(
                        "document.activeElement && (document.activeElement.value = '$text')",
                        null
                    )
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
        speechRecognizer?.destroy()
        webView.destroy()
        super.onDestroy()
    }
}
