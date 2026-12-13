package com.dsh.mobile

import android.graphics.Color
import android.net.Uri
import android.os.Bundle
import android.webkit.WebResourceError
import android.webkit.WebResourceRequest
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.Button
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.TextView
import androidx.appcompat.app.AppCompatActivity

class MainActivity : AppCompatActivity() {
    private lateinit var addressInput: EditText
    private lateinit var statusText: TextView
    private lateinit var webView: WebView

    private val preferences by lazy {
        getSharedPreferences("dsh_mobile", MODE_PRIVATE)
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(Color.rgb(15, 23, 42))
            setPadding(dp(16), dp(12), dp(16), dp(8))
        }

        root.addView(TextView(this).apply {
            text = "DSH Mobile"
            textSize = 24f
            setTextColor(Color.WHITE)
        })
        root.addView(TextView(this).apply {
            text = "连接你的 DSH Web 工作台"
            textSize = 14f
            setTextColor(Color.rgb(148, 163, 184))
            setPadding(0, dp(4), 0, dp(12))
        })

        addressInput = EditText(this).apply {
            setSingleLine(true)
            inputType = android.text.InputType.TYPE_CLASS_TEXT or
                android.text.InputType.TYPE_TEXT_VARIATION_URI
            imeOptions = android.view.inputmethod.EditorInfo.IME_ACTION_GO
            textSize = 14f
            setTextColor(Color.WHITE)
            setHintTextColor(Color.GRAY)
            hint = "https://your-dsh-host/"
            setText(preferences.getString(KEY_ENDPOINT, "").orEmpty())
            setPadding(dp(12), dp(8), dp(12), dp(8))
            setBackgroundColor(Color.rgb(30, 41, 59))
        }
        root.addView(addressInput)

        root.addView(Button(this).apply {
            text = "连接工作台"
            setOnClickListener { connectToWorkspace() }
        })

        statusText = TextView(this).apply {
            text = "尚未连接"
            textSize = 12f
            setTextColor(Color.rgb(148, 163, 184))
            setPadding(0, dp(6), 0, dp(8))
        }
        root.addView(statusText)

        webView = WebView(this).apply {
            setBackgroundColor(Color.rgb(15, 23, 42))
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
            }
            webViewClient = object : WebViewClient() {
                override fun shouldOverrideUrlLoading(
                    view: WebView,
                    request: WebResourceRequest
                ): Boolean {
                    val configured = parseEndpoint(preferences.getString(KEY_ENDPOINT, "").orEmpty())
                        ?: return true
                    return !sameOrigin(configured, request.url)
                }

                override fun onPageStarted(view: WebView?, url: String?, favicon: android.graphics.Bitmap?) {
                    statusText.text = "正在加载工作台…"
                }

                override fun onPageFinished(view: WebView?, url: String?) {
                    statusText.text = "工作台页面已加载"
                }

                override fun onReceivedError(
                    view: WebView?,
                    request: WebResourceRequest?,
                    error: WebResourceError?
                ) {
                    if (request?.isForMainFrame == true) {
                        statusText.text = "连接失败：请检查地址、网络和服务状态"
                    }
                }
            }
        }
        root.addView(
            webView,
            LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                0,
                1f
            )
        )

        setContentView(root)
        showWelcomePage()
    }

    private fun connectToWorkspace() {
        val endpoint = parseEndpoint(addressInput.text.toString().trim())
        if (endpoint == null) {
            addressInput.error = "请输入有效的 HTTPS 工作台地址"
            return
        }
        val normalized = endpoint.toString()
        preferences.edit().putString(KEY_ENDPOINT, normalized).apply()
        statusText.text = "正在连接…"
        webView.loadUrl(normalized)
    }

    private fun showWelcomePage() {
        val saved = preferences.getString(KEY_ENDPOINT, "").orEmpty()
        if (saved.isNotBlank()) {
            addressInput.setText(saved)
            statusText.text = "已保存工作台地址，点击“连接工作台”继续"
        }
        webView.loadDataWithBaseURL(
            "https://dsh-mobile.invalid/",
            """
            <!doctype html><html lang="zh-CN"><meta charset="utf-8">
            <meta name="viewport" content="width=device-width,initial-scale=1">
            <body style="margin:0;background:#0f172a;color:#e2e8f0;font:16px system-ui;padding:28px">
            <h2>欢迎使用 DSH Mobile</h2>
            <p>在上方填写已部署的 DSH Web 工作台 HTTPS 地址，然后点击“连接工作台”。</p>
            <p style="color:#94a3b8">为保护连接安全，当前版本不允许明文 HTTP 地址。</p>
            </body></html>
            """.trimIndent(),
            "text/html",
            "UTF-8",
            null
        )
    }

    private fun parseEndpoint(raw: String): Uri? {
        if (raw.isBlank()) return null
        return try {
            val uri = Uri.parse(raw)
            if (!uri.scheme.equals("https", true)) return null
            if (uri.host.isNullOrBlank() || uri.userInfo != null) return null
            if (uri.port !in -1..65535 || uri.port == 0) return null
            uri
        } catch (_: Exception) {
            null
        }
    }

    private fun sameOrigin(first: Uri, second: Uri): Boolean {
        val firstPort = if (first.port == -1) 443 else first.port
        val secondPort = if (second.port == -1) 443 else second.port
        return first.scheme.equals(second.scheme, true) &&
            first.host.equals(second.host, true) &&
            firstPort == secondPort
    }

    private fun dp(value: Int): Int = (value * resources.displayMetrics.density).toInt()

    override fun onDestroy() {
        if (::webView.isInitialized) {
            webView.stopLoading()
            (webView.parent as? android.view.ViewGroup)?.removeView(webView)
            webView.destroy()
        }
        super.onDestroy()
    }

    companion object {
        private const val KEY_ENDPOINT = "workspace_endpoint"
    }
}
