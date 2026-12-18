package com.dsh.mobile

import android.Manifest
import android.annotation.SuppressLint
import android.content.Intent
import android.graphics.Color
import android.net.Uri
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.view.View
import android.webkit.SslErrorHandler
import android.webkit.WebChromeClient
import android.webkit.WebResourceError
import android.webkit.WebResourceRequest
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.Button
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import okhttp3.Call
import okhttp3.Callback
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import java.io.IOException
import java.util.concurrent.TimeUnit

class MainActivity : AppCompatActivity() {
    private lateinit var addressInput: EditText
    private lateinit var statusText: TextView
    private lateinit var progressBar: ProgressBar
    private lateinit var webView: WebView
    private lateinit var endpointStore: SecureEndpointStore
    private lateinit var backButton: Button
    private lateinit var forwardButton: Button

    private val handler = Handler(Looper.getMainLooper())
    private val httpClient by lazy {
        OkHttpClient.Builder()
            .connectTimeout(10, TimeUnit.SECONDS)
            .readTimeout(12, TimeUnit.SECONDS)
            .callTimeout(15, TimeUnit.SECONDS)
            .followRedirects(false)
            .followSslRedirects(false)
            .build()
    }
    private data class PendingDownload(
        val url: String,
        val filename: String,
        val mimeType: String?,
        val userAgent: String?,
        val cookie: String?,
        val referer: String
    )

    private var probeCall: Call? = null
    private var fileChooserCallback: android.webkit.ValueCallback<Array<Uri>>? = null
    private var pendingDownload: PendingDownload? = null
    @Volatile private var activeDownloadCall: Call? = null
    @Volatile private var downloadInProgress = false
    private val downloadExecutor = java.util.concurrent.Executors.newSingleThreadExecutor()
    private val downloadClient by lazy {
        OkHttpClient.Builder()
            .connectTimeout(20, TimeUnit.SECONDS)
            .readTimeout(0, TimeUnit.MILLISECONDS)
            .callTimeout(0, TimeUnit.MILLISECONDS)
            .followRedirects(false)
            .followSslRedirects(false)
            .build()
    }
    private var pendingAudioPermission: android.webkit.PermissionRequest? = null
    private var retryRunnable: Runnable? = null
    private var retryAttempt = 0
    private var activeEndpoint: String? = null
    private var resumed = false
    private var destroyed = false

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.statusBarColor = BG
        window.navigationBarColor = SURFACE
        endpointStore = SecureEndpointStore(this)
        buildInterface()
        if (savedInstanceState == null || webView.restoreState(savedInstanceState) == null) {
            showWelcomePage()
        }
    }

    @SuppressLint("SetJavaScriptEnabled")
    private fun buildInterface() {
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(BG)
            setPadding(dp(18), dp(14), dp(18), dp(8))
        }

        val header = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = android.view.Gravity.CENTER_VERTICAL
        }
        header.addView(TextView(this).apply {
            text = "›_"
            textSize = 21f
            gravity = android.view.Gravity.CENTER
            setTextColor(Color.WHITE)
            setTypeface(null, android.graphics.Typeface.BOLD)
            background = android.graphics.drawable.GradientDrawable(android.graphics.drawable.GradientDrawable.Orientation.TL_BR, intArrayOf(ACCENT, PURPLE)).apply { cornerRadius = dp(14).toFloat() }
        }, LinearLayout.LayoutParams(dp(44), dp(44)).apply { marginEnd = dp(10) })
        header.addView(TextView(this).apply {
            text = "DSH Mobile"
            textSize = 22f
            setTextColor(TEXT)
            setTypeface(null, android.graphics.Typeface.BOLD)
        }, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
        if (BuildConfig.FLAVOR == "tailscale") {
            header.addView(Button(this).apply {
                text = "◉ 隧道"
                styleButton(this, SURFACE_ALT, CYAN)
                setOnClickListener {
                    runCatching {
                        startActivity(Intent().setClassName(packageName, "com.dsh.mobile.TunnelControlActivity"))
                    }.onFailure { Toast.makeText(this@MainActivity, "隧道模块启动失败：${it.message}", Toast.LENGTH_LONG).show() }
                }
            })
        }
        header.addView(Button(this).apply {
            text = "工作台 ▾"
            styleButton(this, SURFACE_ALT, TEXT)
            setOnClickListener { showSavedEndpoints() }
        })
        header.addView(Button(this).apply {
            text = "原生工作台"
            styleButton(this, ACCENT, Color.WHITE)
            setOnClickListener {
                startActivity(Intent(this@MainActivity, NativeWorkbenchActivity::class.java))
            }
        })
        root.addView(header)

        root.addView(TextView(this).apply {
            text = "REMOTE WORKSPACE  ·  把开发环境装进口袋"
            textSize = 10f
            letterSpacing = 0.08f
            setTextColor(DIM)
            setPadding(dp(2), dp(7), 0, dp(13))
        })

        val connectionCard = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(14), dp(13), dp(14), dp(13))
            background = roundedBackground(SURFACE, 17f, CARD_STROKE)
        }
        val connectionHeading = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = android.view.Gravity.CENTER_VERTICAL
        }
        connectionHeading.addView(TextView(this).apply {
            text = "连接到工作台"
            textSize = 15f
            setTextColor(TEXT)
            setTypeface(null, android.graphics.Typeface.BOLD)
        }, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
        connectionHeading.addView(TextView(this).apply {
            text = "● HTTPS 加密"
            textSize = 10f
            setTextColor(CYAN)
            background = roundedBackground(0x2238D9F5, 18f)
            setPadding(dp(8), dp(5), dp(8), dp(5))
        })
        connectionCard.addView(connectionHeading)

        addressInput = EditText(this).apply {
            setSingleLine(true)
            inputType = android.text.InputType.TYPE_CLASS_TEXT or
                android.text.InputType.TYPE_TEXT_VARIATION_URI
            imeOptions = android.view.inputmethod.EditorInfo.IME_ACTION_GO
            textSize = 14f
            setTextColor(Color.WHITE)
            setHintTextColor(DIM)
            hint = "https://your-dsh-host/"
            setPadding(dp(12), dp(8), dp(12), dp(8))
            background = roundedBackground(INPUT_BG, 12f, CARD_STROKE)
        }
        connectionCard.addView(addressInput, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, dp(48)).apply { topMargin = dp(11) })

        val actions = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = android.view.Gravity.CENTER_VERTICAL
            setPadding(0, dp(8), 0, dp(5))
        }
        actions.addView(Button(this).apply {
            text = "连接工作台  →"
            styleButton(this, ACCENT, Color.WHITE)
            setOnClickListener { connectToWorkspace() }
        }, LinearLayout.LayoutParams(0, dp(48), 1f).apply { marginEnd = dp(4) })
        actions.addView(Button(this).apply {
            text = "＋ 保存"
            styleButton(this, SURFACE_ALT, TEXT)
            setOnClickListener { saveCurrentEndpoint() }
        }, LinearLayout.LayoutParams(0, dp(48), 1f).apply { marginStart = dp(4); marginEnd = dp(4) })
        actions.addView(Button(this).apply {
            text = "↻ 重连"
            styleButton(this, SURFACE_ALT, TEXT)
            setOnClickListener { reconnectNow() }
        }, LinearLayout.LayoutParams(0, dp(48), 1f).apply { marginStart = dp(4) })
        connectionCard.addView(actions)
        root.addView(connectionCard, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT))

        statusText = TextView(this).apply {
            text = "●  尚未连接 · 输入 HTTPS 地址开始"
            textSize = 11f
            setTextColor(DIM)
            setPadding(dp(12), dp(10), dp(12), dp(10))
            background = roundedBackground(STATUS_BG, 12f)
        }
        root.addView(statusText, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply { topMargin = dp(9); bottomMargin = dp(5) })

        progressBar = ProgressBar(this, null, android.R.attr.progressBarStyleHorizontal).apply {
            max = 100
            progress = 0
            visibility = View.GONE
        }
        root.addView(progressBar, LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT, dp(3)
        ))

        val browserBar = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = android.view.Gravity.CENTER_VERTICAL
            setPadding(dp(4), dp(4), dp(4), dp(4))
            background = roundedBackground(SURFACE, 14f, CARD_STROKE)
        }
        backButton = Button(this).apply {
            text = "‹\n返回"
            textSize = 11f
            contentDescription = "后退"
            styleButton(this, SURFACE, TEXT)
            isEnabled = false
            setOnClickListener { if (::webView.isInitialized && webView.canGoBack()) webView.goBack() }
        }
        forwardButton = Button(this).apply {
            text = "›\n前进"
            textSize = 11f
            contentDescription = "前进"
            styleButton(this, SURFACE, TEXT)
            isEnabled = false
            setOnClickListener { if (::webView.isInitialized && webView.canGoForward()) webView.goForward() }
        }
        browserBar.addView(backButton, LinearLayout.LayoutParams(0, dp(44), 1f))
        browserBar.addView(forwardButton, LinearLayout.LayoutParams(0, dp(44), 1f))
        browserBar.addView(Button(this).apply {
            text = "↻\n刷新"
            textSize = 11f
            styleButton(this, SURFACE, TEXT)
            setOnClickListener { reconnectNow() }
        }, LinearLayout.LayoutParams(0, dp(44), 1f))
        browserBar.addView(Button(this).apply {
            text = "⌂\n首页"
            textSize = 11f
            styleButton(this, SURFACE, TEXT)
            setOnClickListener { activeEndpoint?.let(webView::loadUrl) ?: showWelcomePage() }
        }, LinearLayout.LayoutParams(0, dp(44), 1f))
        browserBar.addView(Button(this).apply {
            text = "⌁\n诊断"
            textSize = 11f
            styleButton(this, SURFACE, CYAN)
            setOnClickListener { runConnectionDiagnostics() }
        }, LinearLayout.LayoutParams(0, dp(44), 1f))

        webView = WebView(this).apply {
            setBackgroundColor(BG)
            settings.apply {
                javaScriptEnabled = true
                domStorageEnabled = true
                databaseEnabled = false
                allowFileAccess = false
                allowContentAccess = false
                allowFileAccessFromFileURLs = false
                allowUniversalAccessFromFileURLs = false
                javaScriptCanOpenWindowsAutomatically = false
                setSupportMultipleWindows(false)
                mixedContentMode = android.webkit.WebSettings.MIXED_CONTENT_NEVER_ALLOW
                setSupportZoom(false)
                builtInZoomControls = false
                displayZoomControls = false
                if (android.os.Build.VERSION.SDK_INT >= 26) safeBrowsingEnabled = true
            }
            android.webkit.CookieManager.getInstance().setAcceptCookie(true)
            android.webkit.CookieManager.getInstance().setAcceptThirdPartyCookies(this, false)
            webChromeClient = object : WebChromeClient() {
                override fun onShowFileChooser(
                    view: WebView?,
                    filePathCallback: android.webkit.ValueCallback<Array<Uri>>?,
                    fileChooserParams: WebChromeClient.FileChooserParams?
                ): Boolean {
                    if (filePathCallback == null || fileChooserParams == null) return false
                    fileChooserCallback?.onReceiveValue(null)
                    fileChooserCallback = filePathCallback
                    return try {
                        startActivityForResult(fileChooserParams.createIntent(), REQUEST_FILE_CHOOSER)
                        true
                    } catch (_: Exception) {
                        fileChooserCallback = null
                        filePathCallback.onReceiveValue(null)
                        false
                    }
                }

                override fun onPermissionRequest(request: android.webkit.PermissionRequest) {
                    runOnUiThread {
                        val expected = activeEndpoint?.let(Uri::parse)
                        val origin = Uri.parse(request.origin.toString())
                        val resources = request.resources
                        val audioOnly = resources.isNotEmpty() &&
                            resources.all { it == android.webkit.PermissionRequest.RESOURCE_AUDIO_CAPTURE }
                        if (expected == null || !sameOrigin(expected, origin) || !audioOnly) {
                            request.deny()
                            return@runOnUiThread
                        }
                        if (checkSelfPermission(Manifest.permission.RECORD_AUDIO) ==
                            android.content.pm.PackageManager.PERMISSION_GRANTED) {
                            request.grant(arrayOf(android.webkit.PermissionRequest.RESOURCE_AUDIO_CAPTURE))
                        } else {
                            pendingAudioPermission?.deny()
                            pendingAudioPermission = request
                            requestPermissions(arrayOf(Manifest.permission.RECORD_AUDIO), REQUEST_MIC_PERMISSION)
                        }
                    }
                }

                override fun onPermissionRequestCanceled(request: android.webkit.PermissionRequest) {
                    if (pendingAudioPermission === request) pendingAudioPermission = null
                }

                override fun onProgressChanged(view: WebView?, newProgress: Int) {
                    progressBar.progress = newProgress
                    progressBar.visibility = if (newProgress in 1..99) View.VISIBLE else View.GONE
                }

                override fun onReceivedTitle(view: WebView?, title: String?) {
                    if (!title.isNullOrBlank() && title.length < 120) {
                        statusText.text = "已加载：$title"
                    }
                }
            }
            webViewClient = object : WebViewClient() {
                override fun shouldOverrideUrlLoading(
                    view: WebView,
                    request: WebResourceRequest
                ): Boolean {
                    if (!request.isForMainFrame) return false
                    val configured = activeEndpoint?.let(SecureEndpointStore::normalizeEndpoint)
                        ?: return true
                    val target = request.url
                    if (sameOrigin(Uri.parse(configured), target)) return false
                    if (request.hasGesture() && target.scheme.equals("https", true) && !target.host.isNullOrBlank()) {
                        return try {
                            startActivity(Intent(Intent.ACTION_VIEW, target))
                            true
                        } catch (_: Exception) {
                            true
                        }
                    }
                    return true
                }

                override fun onPageStarted(view: WebView?, url: String?, favicon: android.graphics.Bitmap?) {
                    statusText.text = "正在加载工作台…"
                    progressBar.visibility = View.VISIBLE
                    updateNavigationControls()
                    cancelScheduledRetry()
                }

                override fun onPageFinished(view: WebView?, url: String?) {
                    retryAttempt = 0
                    progressBar.visibility = View.GONE
                    statusText.text = "工作台页面已加载"
                    updateNavigationControls()
                }

                override fun onReceivedError(
                    view: WebView?,
                    request: WebResourceRequest?,
                    error: WebResourceError?
                ) {
                    if (request?.isForMainFrame == true) {
                        statusText.text = "连接中断：正在准备恢复连接"
                        scheduleRetry()
                    }
                }

                override fun onReceivedHttpError(
                    view: WebView?,
                    request: WebResourceRequest?,
                    errorResponse: android.webkit.WebResourceResponse?
                ) {
                    if (request?.isForMainFrame == true && (errorResponse?.statusCode ?: 0) >= 500) {
                        statusText.text = "工作台服务异常（HTTP ${errorResponse?.statusCode}）"
                        scheduleRetry()
                    }
                }

                override fun onReceivedSslError(
                    view: WebView?,
                    handler: SslErrorHandler?,
                    error: android.net.http.SslError?
                ) {
                    handler?.cancel()
                    statusText.text = "TLS 证书验证失败，已阻止不安全连接"
                }
            }
        }
        webView.setDownloadListener { url, userAgent, contentDisposition, mimeType, _ ->
            prepareDownload(url, userAgent, contentDisposition, mimeType)
        }
        root.addView(webView, LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT, 0, 1f
        ))

        root.addView(browserBar, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, dp(54)).apply { topMargin = dp(7) })

        setContentView(root)
        updateNavigationControls()
    }


    private fun styleButton(button: Button, backgroundColor: Int, textColor: Int) {
        button.isAllCaps = false
        button.textSize = 12f
        button.setTextColor(textColor)
        button.setTypeface(null, android.graphics.Typeface.BOLD)
        button.background = roundedBackground(backgroundColor, 11f)
        button.elevation = 0f
    }

    private fun roundedBackground(color: Int, radiusDp: Float, strokeColor: Int? = null): android.graphics.drawable.GradientDrawable {
        return android.graphics.drawable.GradientDrawable().apply {
            setColor(color)
            cornerRadius = dp(radiusDp.toInt()).toFloat()
            if (strokeColor != null) setStroke(dp(1), strokeColor)
        }
    }

    private fun updateNavigationControls() {
        if (!::webView.isInitialized || !::backButton.isInitialized || !::forwardButton.isInitialized) return
        backButton.isEnabled = webView.canGoBack()
        forwardButton.isEnabled = webView.canGoForward()
    }

    private fun runConnectionDiagnostics() {
        val endpoint = activeEndpoint ?: SecureEndpointStore.normalizeEndpoint(addressInput.text.toString())
        if (endpoint == null) {
            AlertDialog.Builder(this).setTitle("连接诊断")
                .setMessage("请先配置并连接一个 HTTPS 工作台。")
                .setPositiveButton("知道了", null).show()
            return
        }
        statusText.text = "正在执行连接诊断…"
        val startedAt = android.os.SystemClock.elapsedRealtime()
        val call = httpClient.newCall(Request.Builder().url(endpoint)
            .header("Cache-Control", "no-cache").get().build())
        probeCall?.cancel()
        probeCall = call
        call.enqueue(object : Callback {
            override fun onFailure(call: Call, error: IOException) {
                runOnUiThread {
                    if (destroyed || call.isCanceled()) return@runOnUiThread
                    statusText.text = "连接诊断失败"
                    AlertDialog.Builder(this@MainActivity).setTitle("连接诊断")
                        .setMessage("目标：${Uri.parse(endpoint).host}\n结果：连接失败\n原因：${error.localizedMessage ?: "网络错误"}\n\n请检查 VPN 状态、网络连接、MagicDNS 和服务器状态。")
                        .setPositiveButton("确定", null).show()
                }
            }
            override fun onResponse(call: Call, response: Response) {
                response.use {
                    val elapsed = android.os.SystemClock.elapsedRealtime() - startedAt
                    val tls = response.handshake?.tlsVersion?.javaName ?: "TLS 信息不可用"
                    val cipher = response.handshake?.cipherSuite?.javaName ?: "—"
                    val code = response.code
                    runOnUiThread {
                        if (destroyed || call.isCanceled()) return@runOnUiThread
                        statusText.text = "诊断完成 · HTTP $code · ${elapsed}ms"
                        val conclusion = if (code in 200..399 || code == 401 || code == 403) {
                            "网络和 TLS 握手正常；401/403 表示服务可达但可能需要登录或授权。"
                        } else {
                            "服务已响应，但状态码异常，请检查远程工作台。"
                        }
                        AlertDialog.Builder(this@MainActivity).setTitle("连接诊断")
                            .setMessage("目标：${Uri.parse(endpoint).host}\nHTTP：$code\n往返耗时：${elapsed} ms\n加密协议：$tls\n密码套件：$cipher\n\n$conclusion")
                            .setPositiveButton("确定", null).show()
                    }
                }
            }
        })
    }

    private fun connectToWorkspace() {
        val endpoint = SecureEndpointStore.normalizeEndpoint(addressInput.text.toString().trim())
        if (endpoint == null) {
            addressInput.error = "请输入有效的 HTTPS 地址，不要在地址中放置账号或 Token"
            return
        }
        cancelScheduledRetry()
        probeCall?.cancel()
        activeEndpoint = endpoint
        retryAttempt = 0
        statusText.text = "正在检查远程工作台…"
        progressBar.visibility = View.VISIBLE
        val request = Request.Builder().url(endpoint).header("Cache-Control", "no-cache").get().build()
        val call = httpClient.newCall(request)
        probeCall = call
        call.enqueue(object : Callback {
            override fun onFailure(call: Call, e: IOException) {
                runOnUiThread {
                    if (destroyed || call.isCanceled()) return@runOnUiThread
                    progressBar.visibility = View.GONE
                    statusText.text = "无法连接：${e.localizedMessage ?: "网络错误"}"
                    scheduleRetry()
                }
            }

            override fun onResponse(call: Call, response: Response) {
                response.use {
                    val code = response.code
                    runOnUiThread {
                        if (destroyed || call.isCanceled() || activeEndpoint != endpoint) return@runOnUiThread
                        if (code in 200..399 || code == 401 || code == 403) {
                            statusText.text = if (code == 401 || code == 403) {
                                "服务可达，正在打开登录/授权页面…"
                            } else {
                                "服务可达，正在载入工作台…"
                            }
                            val profile = endpointStore.findByEndpoint(endpoint)
                                ?: endpointStore.save(Uri.parse(endpoint).host.orEmpty(), endpoint)
                            endpointStore.markUsed(profile.id)
                            webView.loadUrl(endpoint)
                        } else {
                            progressBar.visibility = View.GONE
                            statusText.text = "服务返回 HTTP $code，请检查地址或服务状态"
                        }
                    }
                }
            }
        })
    }

    private fun saveCurrentEndpoint() {
        val endpoint = SecureEndpointStore.normalizeEndpoint(addressInput.text.toString().trim())
        if (endpoint == null) {
            addressInput.error = "请输入有效的 HTTPS 工作台地址"
            return
        }
        val nameInput = EditText(this).apply {
            setSingleLine(true)
            setText(Uri.parse(endpoint).host.orEmpty())
            hint = "连接名称"
            selectAll()
        }
        AlertDialog.Builder(this)
            .setTitle("保存工作台")
            .setMessage("连接地址将使用 Android Keystore 加密保存在本机。")
            .setView(nameInput)
            .setPositiveButton("保存") { _, _ ->
                try {
                    endpointStore.save(nameInput.text.toString(), endpoint)
                    Toast.makeText(this, "连接已安全保存", Toast.LENGTH_SHORT).show()
                } catch (e: Exception) {
                    Toast.makeText(this, "保存失败：${e.localizedMessage}", Toast.LENGTH_LONG).show()
                }
            }
            .setNegativeButton("取消", null)
            .show()
    }

    private fun showSavedEndpoints() {
        val profiles = try {
            endpointStore.list().sortedWith(
                compareByDescending<WorkspaceProfile> { it.lastUsedAt > 0L }
                    .thenByDescending { it.lastUsedAt }
            )
        } catch (e: Exception) {
            Toast.makeText(this, "连接数据无法解密：请检查设备安全存储状态", Toast.LENGTH_LONG).show()
            return
        }
        if (profiles.isEmpty()) {
            Toast.makeText(this, "还没有保存的工作台地址", Toast.LENGTH_SHORT).show()
            return
        }
        val labels = profiles.map { "${it.name}\n${it.endpoint}" }.toTypedArray()
        AlertDialog.Builder(this)
            .setTitle("已保存的工作台")
            .setItems(labels) { _, which ->
                addressInput.setText(profiles[which].endpoint)
                connectToWorkspace()
            }
            .setNeutralButton("删除连接") { _, _ -> showDeleteEndpoints(profiles) }
            .setNegativeButton("关闭", null)
            .show()
    }

    private fun showDeleteEndpoints(profiles: List<WorkspaceProfile>) {
        AlertDialog.Builder(this)
            .setTitle("选择要删除的连接")
            .setItems(profiles.map { "${it.name} · ${it.endpoint}" }.toTypedArray()) { _, which ->
                val profile = profiles[which]
                AlertDialog.Builder(this)
                    .setMessage("删除“${profile.name}”？不会影响远程服务器。")
                    .setPositiveButton("删除") { _, _ ->
                        endpointStore.delete(profile.id)
                        Toast.makeText(this, "已删除连接", Toast.LENGTH_SHORT).show()
                    }
                    .setNegativeButton("取消", null)
                    .show()
            }
            .setNegativeButton("取消", null)
            .show()
    }

    private fun reconnectNow() {
        val endpoint = activeEndpoint ?: addressInput.text.toString()
        if (SecureEndpointStore.normalizeEndpoint(endpoint) == null) {
            connectToWorkspace()
            return
        }
        cancelScheduledRetry()
        retryAttempt = 0
        probeCall?.cancel()
        webView.stopLoading()
        connectToWorkspace()
    }

    private fun scheduleRetry() {
        if (!resumed || destroyed || activeEndpoint == null || retryAttempt >= RETRY_DELAYS.size) return
        cancelScheduledRetry()
        val delay = RETRY_DELAYS[retryAttempt++]
        statusText.text = "网络暂时不可用，${delay / 1000} 秒后自动重连…"
        val retry = Runnable {
            if (resumed && !destroyed && activeEndpoint != null) {
                addressInput.setText(activeEndpoint)
                connectToWorkspace()
            }
        }
        retryRunnable = retry
        handler.postDelayed(retry, delay)
    }

    private fun cancelScheduledRetry() {
        retryRunnable?.let(handler::removeCallbacks)
        retryRunnable = null
    }

    private fun showWelcomePage() {
        statusText.text = "●  尚未连接 · 添加 HTTPS 地址即可开始"
        webView.loadDataWithBaseURL(
            "https://dsh-mobile.invalid/",
            """
            <!doctype html><html lang="zh-CN"><meta charset="utf-8">
            <meta name="viewport" content="width=device-width,initial-scale=1">
            <style>
            *{box-sizing:border-box}body{margin:0;background:#080d1b;color:#e8f1ff;font:14px -apple-system,BlinkMacSystemFont,"Segoe UI",sans-serif;padding:24px 18px 30px}
            .eyebrow{color:#4bdcf2;font-size:10px;letter-spacing:2px;font-weight:700}h2{font-size:23px;line-height:1.25;margin:10px 0 8px}.lead{color:#91a3bd;line-height:1.7;margin:0 0 22px}
            .step{display:flex;gap:13px;padding:14px 0;border-top:1px solid #26364f}.num{width:27px;height:27px;border-radius:9px;background:#15344b;color:#51dff5;display:flex;align-items:center;justify-content:center;font-weight:700;flex-shrink:0}
            .step b{display:block;font-size:13px;margin-bottom:5px}.step span{color:#91a3bd;line-height:1.6}.tip{margin-top:17px;padding:13px;border:1px solid #24425a;border-radius:13px;background:#101d30;color:#a9bfd4;line-height:1.7;font-size:12px}.tip b{color:#55d9ef}
            </style>
            <div class="eyebrow">YOUR WORKSPACE, ANYWHERE</div><h2>欢迎来到 DSH Mobile</h2>
            <p class="lead">安全连接你的远程开发工作台，在手机上继续查看会话、任务与工作进度。</p>
            <div class="step"><div class="num">1</div><div><b>填写工作台地址</b><span>输入电脑端 DSH 工作台提供的 HTTPS 地址。不要把密码或访问 Token 写进 URL。</span></div></div>
            <div class="step"><div class="num">2</div><div><b>连接并完成登录</b><span>点击“连接工作台”。如果服务要求身份验证，会在工作台页面中继续完成。</span></div></div>
            <div class="step"><div class="num">3</div><div><b>保存常用工作台</b><span>使用“保存”记录常用服务器；之后可从“连接列表”快速切换。</span></div></div>
            <div class="tip"><b>连接不上？</b><br>确认电脑端服务正在运行、手机与服务器网络可达、HTTPS 证书有效。若使用 Tailscale，请先连接隧道，再点击“诊断”检查网络与 TLS 状态。</div>
            """.trimIndent(),
            "text/html",
            "UTF-8",
            null
        )
    }
    private fun sameOrigin(first: Uri, second: Uri): Boolean {
        val firstPort = if (first.port == -1) 443 else first.port
        val secondPort = if (second.port == -1) 443 else second.port
        return first.scheme.equals(second.scheme, true) &&
            first.host.equals(second.host, true) &&
            firstPort == secondPort
    }

    private fun prepareDownload(
        url: String,
        userAgent: String?,
        contentDisposition: String?,
        mimeType: String?
    ) {
        val endpoint = activeEndpoint?.let(Uri::parse)
        val target = Uri.parse(url)
        if (endpoint == null || !target.scheme.equals("https", true) ||
            target.host.isNullOrBlank() || target.userInfo != null || !sameOrigin(endpoint, target)) {
            Toast.makeText(this, "为保护登录凭据，只允许下载当前工作台同源 HTTPS 文件", Toast.LENGTH_LONG).show()
            return
        }
        if (downloadInProgress || pendingDownload != null) {
            Toast.makeText(this, "当前已有下载任务，请稍后再试", Toast.LENGTH_SHORT).show()
            return
        }
        val filename = android.webkit.URLUtil.guessFileName(url, contentDisposition, mimeType)
        val cookie = android.webkit.CookieManager.getInstance().getCookie(url)
        pendingDownload = PendingDownload(
            url = url,
            filename = filename,
            mimeType = mimeType,
            userAgent = userAgent,
            cookie = cookie,
            referer = activeEndpoint.orEmpty()
        )
        val intent = Intent(Intent.ACTION_CREATE_DOCUMENT).apply {
            addCategory(Intent.CATEGORY_OPENABLE)
            type = mimeType?.takeIf { it.isNotBlank() } ?: "application/octet-stream"
            putExtra(Intent.EXTRA_TITLE, filename)
        }
        try {
            startActivityForResult(intent, REQUEST_SAVE_DOWNLOAD)
            statusText.text = "请选择下载文件的保存位置"
        } catch (_: Exception) {
            pendingDownload = null
            Toast.makeText(this, "无法打开系统文件保存窗口", Toast.LENGTH_LONG).show()
        }
    }

    private fun startDownload(download: PendingDownload, destination: Uri) {
        downloadInProgress = true
        statusText.text = "正在下载：${download.filename}"
        downloadExecutor.execute {
            val builder = Request.Builder().url(download.url).get()
                .header("Referer", download.referer)
            download.userAgent?.takeIf { it.isNotBlank() }?.let { builder.header("User-Agent", it) }
            download.cookie?.takeIf { it.isNotBlank() }?.let { builder.header("Cookie", it) }
            val call = downloadClient.newCall(builder.build())
            activeDownloadCall = call
            try {
                call.execute().use { response ->
                    if (!response.isSuccessful) {
                        throw IOException("下载请求失败（HTTP ${response.code}），请检查登录状态")
                    }
                    val body = response.body ?: throw IOException("服务器没有返回文件内容")
                    val total = body.contentLength()
                    val output = contentResolver.openOutputStream(destination, "wt")
                        ?: throw IOException("无法写入所选文件")
                    output.use { sink ->
                        body.byteStream().use { source ->
                            val buffer = ByteArray(64 * 1024)
                            var copied = 0L
                            var lastUpdate = 0L
                            while (true) {
                                val count = source.read(buffer)
                                if (count < 0) break
                                sink.write(buffer, 0, count)
                                copied += count
                                val now = android.os.SystemClock.elapsedRealtime()
                                if (now - lastUpdate >= 500) {
                                    lastUpdate = now
                                    val progress = if (total > 0) "（${(copied * 100 / total).toInt()}%）" else ""
                                    runOnUiThread {
                                        if (!destroyed) statusText.text = "正在下载：${download.filename} $progress"
                                    }
                                }
                            }
                            sink.flush()
                        }
                    }
                }
                runOnUiThread {
                    if (!destroyed) {
                        statusText.text = "下载完成：${download.filename}"
                        Toast.makeText(this, "文件已保存", Toast.LENGTH_SHORT).show()
                    }
                }
            } catch (error: Exception) {
                if (!call.isCanceled()) {
                    runOnUiThread {
                        if (!destroyed) statusText.text = "下载失败：${error.localizedMessage ?: "未知错误"}"
                    }
                }
            } finally {
                activeDownloadCall = null
                downloadInProgress = false
            }
        }
    }

    private fun dp(value: Int): Int = (value * resources.displayMetrics.density).toInt()

    @Deprecated("Use Activity Result APIs when the app's activity contract is migrated.")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        if (requestCode == REQUEST_SAVE_DOWNLOAD) {
            val download = pendingDownload
            pendingDownload = null
            val destination = if (resultCode == RESULT_OK) data?.data else null
            if (download != null && destination != null) {
                startDownload(download, destination)
            } else if (!destroyed) {
                statusText.text = "已取消下载"
            }
            super.onActivityResult(requestCode, resultCode, data)
            return
        }
        if (requestCode == REQUEST_FILE_CHOOSER) {
            val callback = fileChooserCallback
            fileChooserCallback = null
            val results = if (resultCode == RESULT_OK) {
                WebChromeClient.FileChooserParams.parseResult(resultCode, data)
            } else {
                null
            }
            callback?.onReceiveValue(results)
            super.onActivityResult(requestCode, resultCode, data)
            return
        }
        super.onActivityResult(requestCode, resultCode, data)
    }

    override fun onRequestPermissionsResult(
        requestCode: Int,
        permissions: Array<out String>,
        grantResults: IntArray
    ) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        if (requestCode != REQUEST_MIC_PERMISSION) return
        val request = pendingAudioPermission
        pendingAudioPermission = null
        val granted = grantResults.firstOrNull() == android.content.pm.PackageManager.PERMISSION_GRANTED
        val expected = activeEndpoint?.let(Uri::parse)
        val origin = request?.origin?.toString()?.let(Uri::parse)
        val audioOnly = request?.resources?.let { resources ->
            resources.isNotEmpty() && resources.all {
                it == android.webkit.PermissionRequest.RESOURCE_AUDIO_CAPTURE
            }
        } == true
        if (granted && request != null && expected != null && origin != null &&
            sameOrigin(expected, origin) && audioOnly) {
            request.grant(arrayOf(android.webkit.PermissionRequest.RESOURCE_AUDIO_CAPTURE))
            statusText.text = "麦克风已授权，语音输入可用"
        } else {
            request?.deny()
            if (request != null) statusText.text = "麦克风未授权，语音输入不可用"
        }
    }

    override fun onResume() {
        super.onResume()
        resumed = true
        if (::webView.isInitialized) webView.onResume()
        val discovered = getSharedPreferences("dsh_mobile", MODE_PRIVATE)
            .getString("discovered_endpoint", null)
        if (!discovered.isNullOrBlank()) {
            getSharedPreferences("dsh_mobile", MODE_PRIVATE).edit()
                .remove("discovered_endpoint").apply()
            addressInput.setText(discovered)
            connectToWorkspace()
        }
    }

    override fun onPause() {
        resumed = false
        cancelScheduledRetry()
        probeCall?.cancel()
        if (::webView.isInitialized) webView.onPause()
        super.onPause()
    }

    override fun onSaveInstanceState(outState: Bundle) {
        if (::webView.isInitialized) webView.saveState(outState)
        super.onSaveInstanceState(outState)
    }

    @Deprecated("Use the platform back dispatcher when navigation is migrated.")
    override fun onBackPressed() {
        if (::webView.isInitialized && webView.canGoBack()) {
            webView.goBack()
        } else {
            super.onBackPressed()
        }
    }

    override fun onDestroy() {
        destroyed = true
        cancelScheduledRetry()
        probeCall?.cancel()
        activeDownloadCall?.cancel()
        downloadExecutor.shutdownNow()
        pendingDownload = null
        fileChooserCallback?.onReceiveValue(null)
        fileChooserCallback = null
        pendingAudioPermission?.deny()
        pendingAudioPermission = null
        handler.removeCallbacksAndMessages(null)
        if (::webView.isInitialized) {
            webView.stopLoading()
            webView.loadUrl("about:blank")
            (webView.parent as? android.view.ViewGroup)?.removeView(webView)
            webView.destroy()
        }
        super.onDestroy()
    }

    companion object {
        private const val BG = 0xFF080D1B.toInt()
        private const val SURFACE = 0xFF111B2E.toInt()
        private const val SURFACE_ALT = 0xFF1A2940.toInt()
        private const val INPUT_BG = 0xFF0B1425.toInt()
        private const val STATUS_BG = 0xFF0E1A2B.toInt()
        private const val CARD_STROKE = 0xFF26364F.toInt()
        private const val TEXT = 0xFFE8F1FF.toInt()
        private const val DIM = 0xFF91A3BD.toInt()
        private const val ACCENT = 0xFF1678E8.toInt()
        private const val CYAN = 0xFF4BDCF2.toInt()
        private const val PURPLE = 0xFF7658F5.toInt()
        private const val REQUEST_FILE_CHOOSER = 2001
        private const val REQUEST_MIC_PERMISSION = 2002
        private const val REQUEST_SAVE_DOWNLOAD = 2003
        private val RETRY_DELAYS = longArrayOf(2_000, 4_000, 8_000, 16_000, 30_000)
    }
}
