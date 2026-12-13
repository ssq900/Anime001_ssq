package com.dsh.mobile

import android.content.Intent
import android.net.VpnService
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.view.Gravity
import android.widget.Button
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import java.util.concurrent.Executors

/**
 * Optional Tailscale transport controls. This activity exists only in the
 * API-26+ tailscale flavor; the API-24 standard flavor has no VPN dependency.
 */
class TunnelControlActivity : AppCompatActivity() {
    private lateinit var status: TextView
    private val main = Handler(Looper.getMainLooper())
    private val worker = Executors.newSingleThreadExecutor()
    private var polling = false
    private var openedAuthUrl = ""

    private val poll = object : Runnable {
        override fun run() {
            if (!polling || isFinishing) return
            val snapshot = Tunnel.get(this@TunnelControlActivity).status()
            val state = snapshot.optString("BackendState", "正在读取状态…")
            val self = snapshot.optJSONObject("Self")
            val login = self?.optString("UserID", "").orEmpty().let { it.isNotBlank() && it != "0" }
            val authUrl = Tunnel.get(this@TunnelControlActivity).browseURL()
            if (authUrl.startsWith("https://") && authUrl != openedAuthUrl) {
                openedAuthUrl = authUrl
                runCatching { startActivity(Intent(Intent.ACTION_VIEW, android.net.Uri.parse(authUrl))) }
            }
            status.text = buildString {
                append("Tailscale：").append(if (Tunnel.get(this@TunnelControlActivity).isEngineUp()) "引擎已启动" else "引擎未启动")
                append("\n状态：").append(state)
                append("\n账号：").append(if (login) "已登录" else if (state == "NeedsLogin") "需要登录" else "未确认")
                append("\n设备：").append(snapshot.optJSONObject("Self")?.optString("DNSName", "—") ?: "—")
                append("\n说明：隧道仅路由本应用流量，不接管其他应用。")
            }
            main.postDelayed(this, 2500)
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        title = "Tailscale 隧道"
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(36, 28, 36, 24)
            setBackgroundColor(0xFF0F172A.toInt())
        }
        root.addView(TextView(this).apply {
            text = "DSH Mobile · 安全隧道"
            textSize = 22f
            setTextColor(0xFFFFFFFF.toInt())
            setPadding(0, 0, 0, 16)
        })
        status = TextView(this).apply {
            text = "正在启动 Tailscale 引擎…"
            textSize = 14f
            setTextColor(0xFFE2E8F0.toInt())
            setPadding(0, 0, 0, 18)
        }
        root.addView(status)
        addAction(root, "登录 / 重新认证") { login() }
        addAction(root, "连接隧道") { requestVpn() }
        addAction(root, "断开隧道") { stopTunnel() }
        addAction(root, "退出 Tailscale 账号") { logout() }
        addAction(root, "自动发现 DSH 工作台") { discover() }
        addAction(root, "返回工作台") { finish() }
        setContentView(ScrollView(this).apply { addView(root) })
        worker.execute {
            runCatching { Tunnel.get(this).ensureEngine(); Tunnel.get(this).refreshStatus() }
            main.post { status.text = "引擎已初始化，正在读取 LocalAPI 状态…" }
        }
    }

    private fun addAction(root: LinearLayout, label: String, action: () -> Unit) {
        root.addView(Button(this).apply {
            text = label
            isAllCaps = false
            setOnClickListener { action() }
        }, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, 52).apply {
            bottomMargin = 8
        })
    }

    private fun login() {
        status.text = "正在请求 Tailscale 登录…"
        worker.execute {
            val url = runCatching { Tunnel.get(this).startLogin() }.getOrDefault("")
            main.post {
                if (url.startsWith("https://")) {
                    openedAuthUrl = url
                    runCatching { startActivity(Intent(Intent.ACTION_VIEW, android.net.Uri.parse(url))) }
                        .onFailure { status.text = "无法打开登录页面：${it.message}" }
                } else {
                    status.text = "登录请求已发送；等待 Tailscale 返回认证链接。"
                }
                Tunnel.get(this).refreshStatus()
            }
        }
    }

    private fun requestVpn() {
        val consent = VpnService.prepare(this)
        if (consent != null) {
            @Suppress("DEPRECATION")
            startActivityForResult(consent, REQUEST_VPN)
        } else startTunnel()
    }

    private fun startTunnel() {
        val intent = Intent(this, TailscaleVpnService::class.java).setAction(TailscaleVpnService.ACTION_START)
        runCatching { ContextCompat.startForegroundService(this, intent) }
            .onFailure { status.text = "无法启动 VPN 服务：${it.message}" }
    }

    private fun stopTunnel() {
        val intent = Intent(this, TailscaleVpnService::class.java).setAction(TailscaleVpnService.ACTION_STOP)
        runCatching { startService(intent) }.onFailure { status.text = "断开失败：${it.message}" }
    }

    private fun logout() {
        status.text = "正在退出账号并断开隧道…"
        worker.execute {
            runCatching { Tunnel.get(this).setWantRunning(false); Tunnel.get(this).logout() }
            main.post { stopTunnel(); status.text = "已提交退出请求；等待 LocalAPI 确认状态。" }
        }
    }

    private fun discover() {
        status.text = "正在读取在线 MagicDNS 设备并验证 DSH 工作台身份…"
        Discovery.find(Tunnel.get(this), object : Discovery.Callback {
            override fun onFound(url: String) {
                getSharedPreferences("dsh_mobile", MODE_PRIVATE).edit()
                    .putString("discovered_endpoint", url).apply()
                runOnUiThread {
                    status.text = "已验证工作台：$url\n正在返回连接页面…"
                    startActivity(Intent(this@TunnelControlActivity, MainActivity::class.java)
                        .addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP))
                    finish()
                }
            }
            override fun onFailed(reason: String) {
                runOnUiThread { status.text = "未发现可验证的 DSH 工作台：$reason" }
            }
        })
    }

    @Deprecated("Use Activity Result API when migrating the legacy request flow.")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        if (requestCode == REQUEST_VPN) {
            if (resultCode == RESULT_OK) startTunnel()
            else status.text = "VPN 授权未通过，隧道未启动。"
        }
    }

    override fun onResume() {
        super.onResume()
        polling = true
        main.post(poll)
    }

    override fun onPause() {
        polling = false
        main.removeCallbacks(poll)
        super.onPause()
    }

    override fun onDestroy() {
        worker.shutdownNow()
        main.removeCallbacksAndMessages(null)
        super.onDestroy()
    }

    companion object { private const val REQUEST_VPN = 7101 }
}
