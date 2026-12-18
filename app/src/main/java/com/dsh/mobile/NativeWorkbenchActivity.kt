package com.dsh.mobile

import android.graphics.Color
import android.graphics.Typeface
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.view.Gravity
import android.view.View
import android.view.inputmethod.EditorInfo
import android.widget.Button
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import java.io.Closeable
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

/** Native chat and approval surface backed by the real DSH ACP transport. */
class NativeWorkbenchActivity : AppCompatActivity() {
    private val worker = Executors.newSingleThreadExecutor()
    private val main = Handler(Looper.getMainLooper())
    private lateinit var content: LinearLayout
    private lateinit var status: TextView
    private lateinit var messages: LinearLayout
    private lateinit var scroll: ScrollView
    private lateinit var composer: EditText
    private var session: AcpStdioClient.Session? = null
    private var updateSubscription: Closeable? = null
    private var assistantMessage: TextView? = null
    private var approvalCount = 0
    private var activeTab = TAB_CHAT

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.statusBarColor = COLOR_BG
        window.navigationBarColor = COLOR_BG
        buildInterface()
        connectIfAvailable()
    }

    private fun buildInterface() {
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(16), dp(12), dp(16), dp(8))
            setBackgroundColor(COLOR_BG)
        }
        val header = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        header.addView(TextView(this).apply {
            text = "DSH Mobile"
            textSize = 21f
            setTextColor(COLOR_TEXT)
            setTypeface(null, Typeface.BOLD)
        }, LinearLayout.LayoutParams(0, -2, 1f))
        header.addView(Button(this).apply {
            text = "返回"
            setOnClickListener { finish() }
        })
        root.addView(header)

        status = TextView(this).apply {
            text = "正在检查本机 Agent 运行时…"
            textSize = 12f
            setTextColor(COLOR_MUTED)
            setPadding(dp(10), dp(9), dp(10), dp(9))
            background = rounded(COLOR_PANEL, 12)
        }
        root.addView(status, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(10); bottomMargin = dp(8) })

        val tabs = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            background = rounded(COLOR_PANEL, 12)
            setPadding(dp(3), dp(3), dp(3), dp(3))
        }
        listOf("聊天", "终端", "文件", "Git", "审批").forEachIndexed { index, label ->
            tabs.addView(Button(this).apply {
                text = label
                textSize = 11f
                isAllCaps = false
                setTextColor(COLOR_TEXT)
                setBackgroundColor(Color.TRANSPARENT)
                setOnClickListener { showTab(index) }
            }, LinearLayout.LayoutParams(0, dp(42), 1f))
        }
        root.addView(tabs)

        content = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
        }
        root.addView(content, LinearLayout.LayoutParams(-1, 0, 1f).apply { topMargin = dp(10) })
        setContentView(root)
        showTab(TAB_CHAT)
    }

    private fun showTab(tab: Int) {
        activeTab = tab
        content.removeAllViews()
        when (tab) {
            TAB_CHAT -> buildChat()
            TAB_TERMINAL -> showUnavailable(
                "终端",
                "ACP 是会话自动化协议，不提供终端执行接口。终端需要独立的工作区执行器、命令白名单和逐次审批；当前版本不会通过 WebView 或任意 Shell 命令伪装终端功能。"
            )
            TAB_FILES -> showUnavailable(
                "文件",
                "原生文件工作台正在接入受限工作区文件服务。ACP 本身不提供客户端文件系统读写；接入后将采用用户授权的工作区范围、路径校验和写入确认。"
            )
            TAB_GIT -> showUnavailable(
                "Git",
                "Git 工作台需要绑定真实工作区仓库，并提供状态、diff、暂存、提交和回滚操作。当前尚未接入仓库执行器，因此不会显示模拟的分支或变更。"
            )
            TAB_APPROVALS -> buildApprovals()
        }
    }

    private fun buildChat() {
        scroll = ScrollView(this).apply { isFillViewport = true }
        messages = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(2), dp(4), dp(2), dp(8))
        }
        scroll.addView(messages)
        content.addView(scroll, LinearLayout.LayoutParams(-1, 0, 1f))

        val row = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        composer = EditText(this).apply {
            hint = "向 DSH Agent 发送消息…"
            setTextColor(COLOR_TEXT)
            setHintTextColor(COLOR_MUTED)
            textSize = 14f
            minLines = 1
            maxLines = 4
            imeOptions = EditorInfo.IME_ACTION_SEND
            setPadding(dp(12), dp(8), dp(12), dp(8))
            background = rounded(COLOR_PANEL, 14)
            setOnEditorActionListener { _, actionId, _ ->
                if (actionId == EditorInfo.IME_ACTION_SEND) {
                    sendMessage()
                    true
                } else false
            }
        }
        row.addView(composer, LinearLayout.LayoutParams(0, -2, 1f))
        row.addView(Button(this).apply {
            text = "发送"
            isAllCaps = false
            setOnClickListener { sendMessage() }
        }, LinearLayout.LayoutParams(-2, dp(48)).apply { marginStart = dp(6) })
        content.addView(row, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(8) })

        if (session == null) {
            addMessage("系统", "本机 DSH 会话尚未连接。请先安装并验证本机运行时，然后启动前台运行服务。", false)
        }
    }

    private fun buildApprovals() {
        val panel = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(14), dp(14), dp(14), dp(14))
            background = rounded(COLOR_PANEL, 16)
        }
        panel.addView(TextView(this).apply {
            text = "工具权限审批"
            textSize = 18f
            setTextColor(COLOR_TEXT)
            setTypeface(null, Typeface.BOLD)
        })
        panel.addView(TextView(this).apply {
            text = "DSH ACP 的 session/request_permission 请求会在这里弹出逐次授权对话框。每次授权只对当前调用生效，不会创建永久授权。"
            textSize = 13f
            setTextColor(COLOR_MUTED)
            setPadding(0, dp(8), 0, dp(12))
        })
        panel.addView(TextView(this).apply {
            text = "本次运行期间处理的审批请求：$approvalCount"
            textSize = 13f
            setTextColor(COLOR_TEXT)
        })
        content.addView(panel)
    }

    private fun showUnavailable(title: String, description: String) {
        val panel = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(16), dp(16), dp(16), dp(16))
            background = rounded(COLOR_PANEL, 16)
        }
        panel.addView(TextView(this).apply {
            text = title
            textSize = 18f
            setTextColor(COLOR_TEXT)
            setTypeface(null, Typeface.BOLD)
        })
        panel.addView(TextView(this).apply {
            text = description
            textSize = 13f
            setTextColor(COLOR_MUTED)
            setPadding(0, dp(10), 0, 0)
        })
        content.addView(panel)
    }

    private fun connectIfAvailable() {
        val client = RuntimeServiceRegistry.activeClient
        val workspace = RuntimeServiceRegistry.activeWorkspace
        if (client == null || workspace == null) {
            status.text = "本机运行时未连接 · 当前设备仍可使用远程工作台"
            return
        }
        status.text = "正在连接 DSH ACP · ${workspace.name}"
        client.setPermissionRequestHandler(::requestPermission)
        worker.execute {
            try {
                val created = client.createSession(workspace.canonicalPath)
                session = created
                updateSubscription = client.addSessionUpdateListener { params ->
                    if (params.optString("sessionId") == created.id) handleSessionUpdate(params)
                }
                main.post {
                    if (isFinishing || isDestroyed) return@post
                    status.text = "● 本机 DSH 已连接 · 会话 ${created.id.take(8)}"
                    if (activeTab == TAB_CHAT) {
                        messages.removeAllViews()
                        addMessage("系统", "本机 DSH 会话已就绪。模型和推理强度由 DSH 的 ACP 配置目录提供。", false)
                    }
                }
            } catch (failure: Exception) {
                main.post {
                    status.text = "连接失败：${failure.message ?: "ACP 初始化错误"}"
                    addMessage("系统", "无法创建 DSH 会话。请检查运行时安装和工作区权限。", false)
                }
            }
        }
    }

    private fun sendMessage() {
        val text = composer.text.toString().trim()
        if (text.isEmpty()) return
        val client = RuntimeServiceRegistry.activeClient
        val current = session
        if (client == null || current == null) {
            addMessage("系统", "本机 Agent 尚未连接。请先安装并启动受验证的本机运行时。", false)
            return
        }
        composer.setText("")
        addMessage("你", text, true)
        assistantMessage = addMessage("DSH", "正在思考…", false)
        worker.execute {
            try {
                val result = client.prompt(current.id, text)
                main.post {
                    status.text = "本机 Agent · ${result.optString("stopReason", "已完成")}"
                    if (assistantMessage?.text?.toString() == "DSH\\n正在思考…") assistantMessage?.text = "DSH\\n（Agent 未返回文本消息）"
                }
            } catch (failure: Exception) {
                main.post {
                    assistantMessage?.text = "请求失败：${failure.message ?: "未知错误"}"
                    status.text = "会话请求失败"
                }
            }
        }
    }

    private fun handleSessionUpdate(params: org.json.JSONObject) {
        val update = params.optJSONObject("update") ?: return
        when (update.optString("sessionUpdate")) {
            "agent_message_chunk" -> {
                val block = update.optJSONObject("content") ?: return
                if (block.optString("type") != "text") return
                val text = block.optString("text")
                main.post {
                    if (assistantMessage == null) assistantMessage = addMessage("DSH", "", false)
                    if (assistantMessage?.text?.toString() == "DSH\\n正在思考…") assistantMessage?.text = "DSH\\n"
                    assistantMessage?.append(text)
                    scroll.post { scroll.fullScroll(View.FOCUS_DOWN) }
                }
            }
            "tool_call" -> {
                val title = update.optString("title", "工具调用")
                main.post { addMessage("工具", "正在执行：$title", false) }
            }
            "tool_call_update" -> {
                val state = update.optString("status", "updated")
                main.post { status.text = "工具状态：$state" }
            }
            else -> Unit
        }
    }

    private fun requestPermission(params: org.json.JSONObject): String {
        val latch = CountDownLatch(1)
        val selected = arrayOf("reject-once")
        val callId = params.optJSONObject("toolCall")?.optString("toolCallId").orEmpty()
        main.post {
            if (isFinishing || isDestroyed) {
                latch.countDown()
                return@post
            }
            approvalCount += 1
            AlertDialog.Builder(this)
                .setTitle("需要工具权限")
                .setMessage("DSH 请求执行一项需要授权的操作。\n调用 ID：${callId.take(48)}\n\n仅允许本次调用，拒绝不会授予后续权限。")
                .setPositiveButton("允许一次") { _, _ ->
                    selected[0] = "allow-once"
                    latch.countDown()
                }
                .setNegativeButton("拒绝") { _, _ ->
                    selected[0] = "reject-once"
                    latch.countDown()
                }
                .setOnCancelListener { latch.countDown() }
                .show()
        }
        return try {
            if (latch.await(5, TimeUnit.MINUTES)) selected[0] else "reject-once"
        } catch (_: InterruptedException) {
            Thread.currentThread().interrupt()
            "reject-once"
        }
    }

    private fun addMessage(author: String, body: String, user: Boolean): TextView {
        val bubble = TextView(this).apply {
            text = "$author\n$body"
            textSize = 13f
            setTextColor(COLOR_TEXT)
            setPadding(dp(12), dp(10), dp(12), dp(10))
            background = rounded(if (user) 0xff263b55.toInt() else COLOR_PANEL, 14)
        }
        messages.addView(bubble, LinearLayout.LayoutParams(-1, -2).apply {
            bottomMargin = dp(8)
        })
        scroll.post { scroll.fullScroll(View.FOCUS_DOWN) }
        return bubble
    }

    private fun rounded(color: Int, radiusDp: Int) =
        android.graphics.drawable.GradientDrawable().apply {
            setColor(color)
            cornerRadius = dp(radiusDp).toFloat()
        }

    private fun dp(value: Int): Int = (value * resources.displayMetrics.density).toInt()

    override fun onDestroy() {
        updateSubscription?.close()
        RuntimeServiceRegistry.activeClient?.setPermissionRequestHandler { "reject-once" }
        val active = session
        val client = RuntimeServiceRegistry.activeClient
        if (active != null && client != null) {
            worker.execute { runCatching { client.closeSession(active.id) } }
        }
        worker.shutdown()
        super.onDestroy()
    }

    companion object {
        private const val TAB_CHAT = 0
        private const val TAB_TERMINAL = 1
        private const val TAB_FILES = 2
        private const val TAB_GIT = 3
        private const val TAB_APPROVALS = 4
        private const val COLOR_BG = 0xff0b1020.toInt()
        private const val COLOR_PANEL = 0xff151e30.toInt()
        private const val COLOR_TEXT = 0xfff3f6ff.toInt()
        private const val COLOR_MUTED = 0xff9aa8bd.toInt()
    }
}
