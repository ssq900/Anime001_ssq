package com.dsh.mobile

import android.graphics.Color
import android.graphics.Typeface
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.view.Gravity
import android.text.InputType
import android.view.View
import android.view.inputmethod.EditorInfo
import android.widget.Button
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import kotlinx.coroutines.launch
import java.io.Closeable
import java.io.File
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

/** Native chat and approval surface backed by the real DSH ACP transport. */
class NativeWorkbenchActivity : AppCompatActivity() {
    private lateinit var chatViewModel: ChatViewModel
    private val messageRenderer by lazy {
        ChatMessageRenderer(this, COLOR_TEXT, COLOR_PANEL, 0xff263b55.toInt())
    }
    private val worker = Executors.newSingleThreadExecutor()
    private val agentWorker = Executors.newSingleThreadExecutor()
    private val main = Handler(Looper.getMainLooper())
    private val resourceSettings by lazy { AgentResourceSettings(applicationContext) }
    private val chatSessions by lazy { ChatSessionManager(applicationContext) }
    private val chatSessionCoordinator by lazy { ChatSessionCoordinator(chatSessions) }
    private val navigationButtons = mutableMapOf<Int, Button>()
    private lateinit var content: LinearLayout
    private lateinit var status: TextView
    private lateinit var messages: LinearLayout
    private lateinit var scroll: ScrollView
    private lateinit var composer: EditText
    @Volatile private var session: AcpStdioClient.Session? = null
    @Volatile private var connectingClient: AcpStdioClient? = null
    private var updateSubscription: Closeable? = null
    private var assistantMessage: TextView? = null
    private val activeChatSessionId: String? get() = chatViewModel.uiState.value.activeSessionId
    private val activeWorkspacePath: String? get() = chatViewModel.uiState.value.workspacePath
    private var pendingTranscriptPersist: Runnable? = null
    private val conversation: List<ChatMessageUi> get() = chatViewModel.uiState.value.messages
    private var assistantMessageIndex: Int
        get() = chatViewModel.uiState.value.assistantMessageIndex
        set(value) = chatViewModel.setAssistantMessageIndex(value)
    private val conversationGeneration = WorkbenchGeneration()
    private var approvalCount = 0
    private var modelSettings: List<ModelSetting> = emptyList()
    private var modelButton: Button? = null
    private var activeTab = TAB_CHAT
    private val permissionHandlerToken = Any()
    @Volatile private var activeTaskScheduler: AcpAgentScheduler? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        chatViewModel = ViewModelProvider(this)[ChatViewModel::class.java]
        restoreConversation(savedInstanceState)
        window.statusBarColor = COLOR_BG
        window.navigationBarColor = COLOR_BG
        buildInterface()
        lifecycleScope.launch {
            repeatOnLifecycle(Lifecycle.State.STARTED) {
                chatViewModel.uiState.collect { state ->
                    status.text = state.statusText
                }
            }
        }
        RuntimeServiceRegistry.setClientLifecycleListener(permissionHandlerToken) { handleRuntimeClientLifecycleChanged() }
        connectIfAvailable()
    }

    private fun buildInterface() {
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(COLOR_BG)
        }
        val header = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(18), dp(12), dp(18), dp(8))
        }
        header.addView(TextView(this).apply {
            text = "DSH"
            textSize = 22f
            setTextColor(COLOR_TEXT)
            setTypeface(null, Typeface.BOLD)
        })
        header.addView(TextView(this).apply {
            text = "  ·  AI 工作空间"
            textSize = 13f
            setTextColor(COLOR_MUTED)
        }, LinearLayout.LayoutParams(0, -2, 1f))
        header.addView(TextView(this).apply {
            text = "●"
            textSize = 12f
            setTextColor(0xff38c995.toInt())
            setPadding(dp(8), 0, dp(4), 0)
        })
        root.addView(header)

        status = TextView(this).apply {
            text = "正在连接 Agent…"
            textSize = 11f
            setTextColor(COLOR_MUTED)
            setPadding(dp(18), dp(2), dp(18), dp(9))
        }
        root.addView(status)

        content = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(14), dp(4), dp(14), dp(8))
        }
        root.addView(content, LinearLayout.LayoutParams(-1, 0, 1f))

        val navigation = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER
            setPadding(dp(8), dp(7), dp(8), dp(7))
            background = rounded(COLOR_PANEL, 18)
        }
        navigationButtons.clear()
        listOf("聊天" to TAB_CHAT, "任务" to TAB_TASKS, "工作区" to TAB_TOOLS, "设置" to TAB_SETTINGS).forEach { (label, target) ->
            val button = Button(this).apply {
                text = label
                textSize = 12f
                isAllCaps = false
                setTextColor(COLOR_TEXT)
                minHeight = dp(42)
                setOnClickListener { showTab(target) }
            }
            navigationButtons[target] = button
            navigation.addView(button, LinearLayout.LayoutParams(0, dp(44), 1f).apply {
                marginStart = dp(3)
                marginEnd = dp(3)
            })
        }
        root.addView(navigation, LinearLayout.LayoutParams(-1, -2).apply {
            setMargins(dp(12), dp(4), dp(12), dp(8))
        })
        setContentView(root)
        showTab(TAB_CHAT)
    }

    private fun showTab(tab: Int) {
        activeTab = tab
        val selectedNavigation = if (tab in TAB_TERMINAL..TAB_APPROVALS) TAB_TOOLS else tab
        navigationButtons.forEach { (target, button) ->
            button.background = rounded(if (target == selectedNavigation) COLOR_ACCENT else Color.TRANSPARENT, 12)
        }
        content.removeAllViews()
        when (tab) {
            TAB_CHAT -> buildChat()
            TAB_TASKS -> buildTasks()
            TAB_TOOLS -> buildTools()
            TAB_TERMINAL -> buildTerminal()
            TAB_FILES -> buildFiles()
            TAB_GIT -> buildGit()
            TAB_APPROVALS -> buildApprovals()
            TAB_SETTINGS -> buildSettings()
        }
    }

    private fun buildChat() {
        val top = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(2), dp(2), dp(2), dp(10))
        }
        top.addView(TextView(this).apply {
            text = "新对话  ＋"
            textSize = 19f
            setTextColor(COLOR_TEXT)
            setTypeface(null, Typeface.BOLD)
            isClickable = true
            isFocusable = true
            setOnClickListener { startNewConversation() }
        }, LinearLayout.LayoutParams(0, -2, 1f))
        modelButton = Button(this).apply {
            text = "模型与推理  ▾"
            textSize = 11f
            isAllCaps = false
            isEnabled = modelSettings.isNotEmpty()
            setTextColor(COLOR_TEXT)
            background = rounded(COLOR_PANEL, 18)
            setOnClickListener { showModelSettings() }
        }
        top.addView(Button(this).apply {
            text = "历史"
            textSize = 11f
            isAllCaps = false
            setTextColor(COLOR_TEXT)
            background = rounded(COLOR_PANEL, 18)
            setOnClickListener { showConversationHistory() }
        }, LinearLayout.LayoutParams(-2, dp(38)).apply { marginEnd = dp(6) })
        top.addView(modelButton, LinearLayout.LayoutParams(-2, dp(38)))
        content.addView(top)

        scroll = ScrollView(this).apply {
            isFillViewport = true
            clipToPadding = false
        }
        messages = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(2), dp(8), dp(2), dp(14))
        }
        scroll.addView(messages)
        content.addView(scroll, LinearLayout.LayoutParams(-1, 0, 1f))

        if (conversation.isEmpty()) {
            if (session == null) {
                addMessage("DSH", "你好，我是 DSH Agent。连接本机运行时后，可以在这里对话、分析代码并执行经过授权的工作流。", false)
            } else {
                addMessage("DSH", "你好！今天想完成什么？描述目标，我会协助你逐步处理。", false)
            }
        } else {
            conversation.forEachIndexed { index, message ->
                val bubble = messageRenderer.createMessageView(message)
                messages.addView(bubble, messageRenderer.layoutParams(message))
                if (index == assistantMessageIndex) assistantMessage = bubble
            }
            scroll.post { scroll.fullScroll(View.FOCUS_DOWN) }
        }

        val composerCard = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(12), dp(9), dp(9), dp(8))
            background = rounded(COLOR_PANEL, 20)
        }
        composer = EditText(this).apply {
            hint = "向 DSH 发送消息…"
            setTextColor(COLOR_TEXT)
            setHintTextColor(COLOR_MUTED)
            textSize = 14f
            minLines = 1
            maxLines = 5
            imeOptions = EditorInfo.IME_ACTION_SEND
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_MULTI_LINE or InputType.TYPE_TEXT_FLAG_CAP_SENTENCES
            setPadding(dp(4), dp(5), dp(4), dp(7))
            background = android.graphics.drawable.ColorDrawable(Color.TRANSPARENT)
            setOnEditorActionListener { _, actionId, _ ->
                if (actionId == EditorInfo.IME_ACTION_SEND) { sendMessage(); true } else false
            }
        }
        composerCard.addView(composer, LinearLayout.LayoutParams(-1, -2))
        val actions = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        actions.addView(TextView(this).apply {
            text = "Agent 可调用工具 · 操作前请求授权"
            textSize = 10f
            setTextColor(COLOR_MUTED)
        }, LinearLayout.LayoutParams(0, -2, 1f))
        actions.addView(Button(this).apply {
            text = "↑"
            textSize = 18f
            isAllCaps = false
            setTextColor(Color.WHITE)
            background = rounded(COLOR_ACCENT, 24)
            minWidth = dp(44)
            minHeight = dp(42)
            setOnClickListener { sendMessage() }
        }, LinearLayout.LayoutParams(dp(46), dp(42)))
        composerCard.addView(actions)
        content.addView(composerCard, LinearLayout.LayoutParams(-1, -2).apply {
            topMargin = dp(8)
            bottomMargin = dp(3)
        })
    }

    private fun buildTools() {
        addSectionHeading("工作区工具", "在聊天之外管理运行环境与项目资源")
        listOf(
            Triple("终端", "运行命令并查看实时输出", TAB_TERMINAL),
            Triple("文件", "浏览、编辑和管理工作区文件", TAB_FILES),
            Triple("Git", "查看变更、差异并执行版本控制", TAB_GIT),
            Triple("权限审批", "查看工具授权与本次会话审批", TAB_APPROVALS)
        ).forEach { (title, description, target) ->
            val card = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                setPadding(dp(16), dp(14), dp(16), dp(14))
                background = rounded(COLOR_PANEL, 16)
                isClickable = true
                isFocusable = true
                setOnClickListener { showTab(target) }
            }
            card.addView(TextView(this).apply {
                text = title
                textSize = 16f
                setTextColor(COLOR_TEXT)
                setTypeface(null, Typeface.BOLD)
            })
            card.addView(TextView(this).apply {
                text = description
                textSize = 12f
                setTextColor(COLOR_MUTED)
                setPadding(0, dp(5), 0, 0)
            })
            content.addView(card, LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = dp(9) })
        }
    }

    private fun addSectionHeading(title: String, subtitle: String) {
        content.addView(TextView(this).apply {
            text = title
            textSize = 20f
            setTextColor(COLOR_TEXT)
            setTypeface(null, Typeface.BOLD)
        })
        content.addView(TextView(this).apply {
            text = subtitle
            textSize = 12f
            setTextColor(COLOR_MUTED)
            setPadding(0, dp(5), 0, dp(16))
        })
    }

    private fun buildTasks() {
        val create = Button(this).apply {
            text = "＋ 规划并执行多 Agent 任务"
            isAllCaps = false
            setOnClickListener {
                val goalInput = EditText(this@NativeWorkbenchActivity).apply {
                    hint = "描述你希望 Agent 完成的目标…"
                    minLines = 3
                    maxLines = 6
                    setPadding(dp(12), dp(10), dp(12), dp(10))
                }
                AlertDialog.Builder(this@NativeWorkbenchActivity)
                    .setTitle("新建 Agent 任务")
                    .setMessage("DSH 将先生成依赖任务图，再由不同角色的 Agent 按依赖顺序执行。")
                    .setView(goalInput)
                    .setNegativeButton("取消", null)
                    .setPositiveButton("规划并执行") { _, _ ->
                        startAgentTask(goalInput.text.toString().trim())
                    }
                    .show()
            }
        }
        content.addView(create, LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = dp(10) })
        activeTaskScheduler?.let { scheduler ->
            content.addView(Button(this).apply {
                text = "取消当前 Agent 任务"
                isAllCaps = false
                setOnClickListener {
                    scheduler.cancel()
                    chatViewModel.setStatus("已请求取消当前 Agent 任务…")
                }
            }, LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = dp(10) })
        }
        val store = AgentTaskStore(applicationContext)
        val tasks = try {
            store.recent(50)
        } catch (_: Exception) {
            emptyList()
        } finally {
            store.close()
        }
        if (tasks.isEmpty()) {
            showUnavailable("暂无 Agent 任务", "创建任务后，DSH 会先规划多角色依赖图，再逐步执行并保存进度。")
            return
        }
        tasks.forEach { task ->
            val card = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                setPadding(dp(14), dp(12), dp(14), dp(12))
                background = rounded(COLOR_PANEL, 14)
            }
            card.addView(TextView(this).apply {
                text = task.goal
                textSize = 14f
                setTextColor(COLOR_TEXT)
                setTypeface(null, Typeface.BOLD)
            })
            card.addView(TextView(this).apply {
                text = "${task.status} · ${task.steps.count { it.status == AgentStepStatus.SUCCEEDED }}/${task.steps.size} 步已完成"
                textSize = 12f
                setTextColor(COLOR_MUTED)
                setPadding(0, dp(6), 0, dp(6))
            })
            task.steps.forEach { step ->
                card.addView(TextView(this).apply {
                    text = "• ${step.role}  ${step.title}  —  ${step.status}"
                    textSize = 12f
                    setTextColor(COLOR_TEXT)
                    setPadding(dp(4), dp(3), 0, dp(3))
                })
                if (step.status == AgentStepStatus.OUTCOME_UNKNOWN) {
                    card.addView(TextView(this).apply {
                        text = "执行中断，外部操作可能已经生效。请先检查工作区或远端状态，再决定如何处理。"
                        textSize = 11f
                        setTextColor(COLOR_MUTED)
                        setPadding(dp(4), dp(2), 0, dp(4))
                    })
                    card.addView(Button(this).apply {
                        text = "我已核实完成，不再重跑"
                        isAllCaps = false
                        setOnClickListener {
                            val evidence = EditText(this@NativeWorkbenchActivity).apply {
                                hint = "填写核实依据，例如文件内容、提交记录或测试结果"
                                minLines = 2
                            }
                            AlertDialog.Builder(this@NativeWorkbenchActivity)
                                .setTitle("确认步骤已完成")
                                .setMessage("只有在独立核实外部效果已完成后才确认。")
                                .setView(evidence)
                                .setNegativeButton("取消", null)
                                .setPositiveButton("确认完成") { _, _ ->
                                    resolveUnknownAgentStep(task.id, step.id, evidence.text.toString().trim(), false)
                                }.show()
                        }
                    }, LinearLayout.LayoutParams(-1, dp(42)).apply { topMargin = dp(5) })
                    card.addView(Button(this).apply {
                        text = "确认重复副作用风险后重试"
                        isAllCaps = false
                        setOnClickListener {
                            AlertDialog.Builder(this@NativeWorkbenchActivity)
                                .setTitle("可能重复执行")
                                .setMessage("上一次执行结果无法确认。重试可能重复写文件、提交或触发其他外部操作。请先检查状态；只有确认接受该风险后才继续。")
                                .setNegativeButton("取消", null)
                                .setPositiveButton("我接受风险，重试") { _, _ ->
                                    resolveUnknownAgentStep(task.id, step.id, null, true)
                                }.show()
                        }
                    }, LinearLayout.LayoutParams(-1, dp(42)).apply { topMargin = dp(5) })
                }
            }
            val selectedWorkspace = RuntimeServiceRegistry.activeWorkspace
            if (selectedWorkspace != null && AgentTaskRecoveryPolicy.canResume(task, selectedWorkspace)) {
                card.addView(Button(this).apply {
                    text = "恢复此任务"; isAllCaps = false
                    setOnClickListener { resumeAgentTask(task.id) }
                }, LinearLayout.LayoutParams(-1, dp(42)).apply { topMargin = dp(8) })
            } else if (task.status == AgentTaskStatus.RUNNING || task.status == AgentTaskStatus.PLANNED) {
                card.addView(TextView(this).apply {
                    text = "此任务无法在当前工作区自动恢复（旧记录或工作区不匹配）"
                    textSize = 11f; setTextColor(COLOR_MUTED); setPadding(0, dp(6), 0, 0)
                })
            }
            content.addView(card, LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = dp(8) })
        }
    }


    private fun resolveUnknownAgentStep(taskId: String, stepId: String, verifiedOutput: String?, retry: Boolean) {
        if (activeTaskScheduler != null) {
            chatViewModel.setStatus("当前仍有 Agent 任务执行，请先等待或取消")
            return
        }
        agentWorker.execute {
            val store = AgentTaskStore(applicationContext)
            try {
                val task = store.find(taskId) ?: error("任务记录不存在")
                val updated = if (retry) {
                    AgentTaskReducer.retryUnknown(task, stepId, acknowledgePossibleDuplicateEffects = true)
                } else {
                    val evidence = verifiedOutput?.takeIf { it.isNotBlank() } ?: error("请填写核实依据")
                    AgentTaskReducer.resolveUnknownAsSucceeded(task, stepId, evidence)
                }
                store.save(updated)
                main.post {
                    if (!isFinishing && !isDestroyed) {
                        chatViewModel.setStatus(if (retry) "已授权重试；请继续恢复任务" else "已记录人工核实结果")
                        if (activeTab == TAB_TASKS) showTab(TAB_TASKS)
                    }
                }
            } catch (failure: Exception) {
                main.post {
                    if (!isFinishing && !isDestroyed) chatViewModel.setStatus("处理未知执行结果失败：${failure.message ?: "未知错误"}")
                }
            } finally { store.close() }
        }
    }

    private fun startAgentTask(goal: String) {
        if (goal.isBlank() || goal.length > 4_000) {
            chatViewModel.setStatus("任务描述不能为空，且不能超过 4000 个字符")
            return
        }
        if (activeTaskScheduler != null) {
            chatViewModel.setStatus("当前已有 Agent 任务运行，请先等待或取消")
            return
        }
        val client = RuntimeServiceRegistry.activeClient
        val workspace = RuntimeServiceRegistry.activeWorkspace
        if (client == null || workspace == null) {
            chatViewModel.setStatus("本机 DSH 未连接，无法规划或执行 Agent 任务")
            return
        }
        chatViewModel.setStatus("DSH 正在规划多 Agent 任务…")
        agentWorker.execute {
            val store = AgentTaskStore(applicationContext)
            try {
                val task = AcpTaskPlanner(client, RuntimeServiceRegistry.activeGuestWorkspace).plan(goal, workspace).copy(workspacePath = workspace.canonicalPath)
                store.save(task)
                main.post {
                    if (!isFinishing && !isDestroyed) {
                        chatViewModel.setStatus("任务已规划 · 共 ${task.steps.size} 个 Agent 步骤")
                        if (activeTab == TAB_TASKS) showTab(TAB_TASKS)
                    }
                }
                val scheduler = AcpAgentScheduler(
                    client = client,
                    store = store,
                    maxStepOutputChars = resourceSettings.snapshot().maxStepOutputChars,
                    guestWorkspacePath = RuntimeServiceRegistry.activeGuestWorkspace,
                    onTaskChanged = { changed ->
                        main.post {
                            if (!isFinishing && !isDestroyed) {
                                chatViewModel.setStatus("Agent 任务 · ${changed.status} · ${changed.steps.count { it.status == AgentStepStatus.SUCCEEDED }}/${changed.steps.size}")
                                if (activeTab == TAB_TASKS) showTab(TAB_TASKS)
                            }
                        }
                    }
                )
                activeTaskScheduler = scheduler
                main.post {
                    if (!isFinishing && !isDestroyed && activeTab == TAB_TASKS) showTab(TAB_TASKS)
                }
                val result = scheduler.execute(task, workspace)
                activeTaskScheduler = null
                main.post {
                    if (!isFinishing && !isDestroyed) {
                        chatViewModel.setStatus("Agent 任务结束 · ${result.status}")
                        if (activeTab == TAB_TASKS) showTab(TAB_TASKS)
                    }
                }
            } catch (failure: Exception) {
                activeTaskScheduler = null
                main.post {
                    if (!isFinishing && !isDestroyed) {
                        chatViewModel.setStatus("Agent 任务失败：${failure.message ?: "未知错误"}")
                        if (activeTab == TAB_TASKS) showTab(TAB_TASKS)
                    }
                }
            } finally {
                store.close()
            }
        }
    }

    private fun resumeAgentTask(taskId: String) {
        if (activeTaskScheduler != null) { chatViewModel.setStatus("已有 Agent 任务正在运行"); return }
        val client = RuntimeServiceRegistry.activeClient
        val workspace = RuntimeServiceRegistry.activeWorkspace
        if (client == null || workspace == null) {
            showMessage("无法恢复任务", "请先启动本机 DSH 运行时并选择原工作区。")
            return
        }
        chatViewModel.setStatus("正在恢复 Agent 任务…")
        agentWorker.execute {
            val store = AgentTaskStore(applicationContext)
            try {
                val saved = store.find(taskId) ?: error("任务记录不存在")
                check(AgentTaskRecoveryPolicy.canResume(saved, workspace)) { "工作区不匹配或任务已不可恢复" }
                val scheduler = AcpAgentScheduler(client = client, store = store,
                    maxStepOutputChars = resourceSettings.snapshot().maxStepOutputChars,
                    guestWorkspacePath = RuntimeServiceRegistry.activeGuestWorkspace,
                    onTaskChanged = { changed ->
                        main.post {
                            if (!isFinishing && !isDestroyed) {
                                chatViewModel.setStatus("恢复任务 · ${changed.status} · ${changed.steps.count { it.status == AgentStepStatus.SUCCEEDED }}/${changed.steps.size}")
                                if (activeTab == TAB_TASKS) showTab(TAB_TASKS)
                            }
                        }
                    })
                activeTaskScheduler = scheduler
                val result = scheduler.execute(saved, workspace)
                activeTaskScheduler = null
                main.post {
                    if (!isFinishing && !isDestroyed) {
                        chatViewModel.setStatus("任务恢复结束 · ${result.status}")
                        if (activeTab == TAB_TASKS) showTab(TAB_TASKS)
                    }
                }
            } catch (failure: Exception) {
                activeTaskScheduler = null
                main.post {
                    if (!isFinishing && !isDestroyed) {
                        chatViewModel.setStatus("恢复失败：${failure.message ?: "未知错误"}")
                        if (activeTab == TAB_TASKS) showTab(TAB_TASKS)
                    }
                }
            } finally { store.close() }
        }
    }

    private fun workspaceDirectory(): File? = runCatching {
        RuntimeServiceRegistry.activeWorkspace?.canonicalFile?.also {
            require(it.isDirectory && it.canRead())
        }
    }.getOrNull()

    private fun workspaceCommandContext(): Pair<File, WorkspaceCommandRunner>? {
        val workspace = workspaceDirectory() ?: return null
        val runtimeRoot = RuntimeServiceRegistry.activeRuntimeRoot ?: return null
        return runCatching {
            val canonicalRoot = runtimeRoot.canonicalFile
            require(canonicalRoot.isDirectory && canonicalRoot.canRead())
            val legacyManifest = RuntimeServiceRegistry.activeManifest
            val runner: WorkspaceCommandRunner = if (legacyManifest != null) {
                WorkspaceCommandExecutor(canonicalRoot, legacyManifest, workspace)
            } else {
                val official = OfficialRuntimeRootfsInstaller(applicationContext).active()
                    ?: throw IllegalStateException("Verified official Runtime is not active")
                require(official.rootfs.canonicalFile == canonicalRoot) {
                    "Active Runtime changed; reconnect before using workspace tools"
                }
                OfficialRuntimeCommandExecutor(applicationContext, official, workspace)
            }
            workspace to runner
        }.getOrNull()
    }

    private fun buildTerminal() {
        val context = workspaceCommandContext()
        if (context == null) {
            showUnavailable("受限终端", "本机官方 Runtime 或工作区尚未启动。终端通过 PRoot 执行受限工具，不提供 Shell、管道或重定向。")
            return
        }
        val (workspace, commandRunner) = context
        val panel = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        panel.addView(TextView(this).apply {
            text = "命令直接执行，不经过 Shell；每条命令都需要单独确认。PRoot 不是安全沙箱，请只在可信工作区执行代码。"
            setTextColor(COLOR_MUTED)
            textSize = 12f
        })
        val output = TextView(this).apply {
            text = "工作目录：" + workspace.name + "\n"
            setTextColor(COLOR_TEXT)
            textSize = 12f
            setPadding(dp(10), dp(10), dp(10), dp(10))
            background = rounded(COLOR_PANEL, 12)
        }
        val outputScroll = ScrollView(this).apply { addView(output) }
        panel.addView(outputScroll, LinearLayout.LayoutParams(-1, 0, 1f).apply { topMargin = dp(8) })
        val command = EditText(this).apply {
            hint = "例如：git status --short"
            setTextColor(COLOR_TEXT)
            setHintTextColor(COLOR_MUTED)
            isSingleLine = true
            background = rounded(COLOR_PANEL, 12)
            setPadding(dp(10), dp(8), dp(10), dp(8))
        }
        panel.addView(command, LinearLayout.LayoutParams(-1, dp(48)).apply { topMargin = dp(8) })
        panel.addView(Button(this).apply {
            text = "确认并执行"
            isAllCaps = false
            setOnClickListener {
                val line = command.text.toString().trim()
                if (line.isEmpty()) return@setOnClickListener
                AlertDialog.Builder(this@NativeWorkbenchActivity)
                    .setTitle("确认执行命令")
                    .setMessage("将在 " + workspace.name + " 中通过官方 PRoot 直接启动以下受限工具：\n\n" + line + "\n\n不启用 Shell 语法。命令仍可能修改工作区或访问运行时可见文件。")
                    .setPositiveButton("批准并执行") { _, _ ->
                        output.append("\n$ $line\n")
                        worker.execute {
                            val result = runCatching { commandRunner.execute(line) }
                            main.post {
                                output.append(result.fold(
                                    { it.output + "\n退出码：" + it.exitCode +
                                        (if (it.timedOut) "（超时）" else "") +
                                        (if (it.outputTruncated) "（输出已截断）" else "") + "\n" },
                                    { "执行失败：" + it.message + "\n" }
                                ))
                                outputScroll.post { outputScroll.fullScroll(View.FOCUS_DOWN) }
                            }
                        }
                    }
                    .setNegativeButton("取消", null)
                    .show()
            }
        }, LinearLayout.LayoutParams(-1, dp(46)).apply { topMargin = dp(8) })
        content.addView(panel, LinearLayout.LayoutParams(-1, -1))
    }

    private fun buildFiles() {
        val workspace = workspaceDirectory()
        if (workspace == null) {
            showUnavailable("文件", "本机运行时或工作区尚未启动。文件访问只允许当前工作区目录，不跟随符号链接。")
            return
        }
        val files = runCatching { WorkspaceFileService(workspace) }.getOrElse {
            showUnavailable("文件", it.message ?: "工作区不可用")
            return
        }
        var directory = ""
        var refreshFiles: () -> Unit = {}
        val panel = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        val heading = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        val path = TextView(this).apply {
            setTextColor(COLOR_MUTED)
            textSize = 11f
        }
        heading.addView(path, LinearLayout.LayoutParams(0, -2, 1f))
        heading.addView(Button(this).apply {
            text = "上级"
            isAllCaps = false
            setOnClickListener {
                directory = directory.substringBeforeLast('/', "")
                refreshFiles()
            }
        })
        heading.addView(Button(this).apply {
            text = "新建"
            isAllCaps = false
            setOnClickListener {
                val name = EditText(this@NativeWorkbenchActivity).apply { hint = "相对文件路径" }
                AlertDialog.Builder(this@NativeWorkbenchActivity)
                    .setTitle("新建文本文件")
                    .setView(name)
                    .setPositiveButton("继续") { _, _ ->
                        val relative = listOf(directory, name.text.toString().trim()).filter { it.isNotEmpty() }.joinToString("/")
                        showFileEditor(files, relative, "", null, createNew = true)
                    }
                    .setNegativeButton("取消", null)
                    .show()
            }
        })
        panel.addView(heading)
        val list = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        val listScroll = ScrollView(this).apply { addView(list) }
        panel.addView(listScroll, LinearLayout.LayoutParams(-1, 0, 1f).apply { topMargin = dp(8) })
        refreshFiles = refresh@{
            path.text = if (directory.isEmpty()) workspace.name else workspace.name + "/" + directory
            list.removeAllViews()
            val entries = runCatching { files.list(directory) }.getOrElse {
                list.addView(TextView(this).apply { text = it.message; setTextColor(COLOR_MUTED) })
                return@refresh
            }
            if (entries.isEmpty()) {
                list.addView(TextView(this).apply {
                    text = "此目录为空"
                    setTextColor(COLOR_MUTED)
                    setPadding(dp(8), dp(12), dp(8), dp(12))
                })
            }
            entries.forEach { entry ->
                list.addView(Button(this).apply {
                    text = (if (entry.isDirectory) "📁 " else "📄 ") + entry.name +
                        (if (entry.isDirectory) "" else "  ·  " + entry.sizeBytes + " B")
                    gravity = Gravity.START or Gravity.CENTER_VERTICAL
                    isAllCaps = false
                    setOnClickListener {
                        if (entry.isDirectory) {
                            directory = entry.relativePath
                            refreshFiles()
                        } else {
                            worker.execute {
                                val result = runCatching { files.read(entry.relativePath) }
                                val hash = runCatching { files.sha256(entry.relativePath) }.getOrNull()
                                main.post {
                                    result.fold(
                                        { showFileEditor(files, entry.relativePath, it, hash) },
                                        { showMessage("无法打开文件", it.message ?: "文件不可读取") }
                                    )
                                }
                            }
                        }
                    }
                }, LinearLayout.LayoutParams(-1, dp(44)).apply { bottomMargin = dp(4) })
            }
        }
        content.addView(panel, LinearLayout.LayoutParams(-1, -1))
        refreshFiles()
    }

    private fun showFileEditor(
        files: WorkspaceFileService,
        relativePath: String,
        initialText: String,
        expectedHash: String?,
        createNew: Boolean = false
    ) {
        val editor = EditText(this).apply {
            setText(initialText)
            setTextColor(COLOR_TEXT)
            setHintTextColor(COLOR_MUTED)
            textSize = 13f
            gravity = Gravity.TOP or Gravity.START
            minLines = 10
            maxLines = 24
            setPadding(dp(10), dp(10), dp(10), dp(10))
            background = rounded(COLOR_PANEL, 10)
        }
        val scrollView = ScrollView(this).apply { addView(editor) }
        AlertDialog.Builder(this)
            .setTitle(relativePath)
            .setView(scrollView)
            .setPositiveButton("保存") { _, _ ->
                val changed = editor.text.toString()
                AlertDialog.Builder(this)
                    .setTitle("确认写入文件")
                    .setMessage("将覆盖工作区文件：" + relativePath + "\n写入前会检查文件哈希，防止覆盖外部更新。")
                    .setPositiveButton("批准写入") { _, _ ->
                        worker.execute {
                            val saved = runCatching { files.write(relativePath, changed, expectedHash, createOnly = createNew) }
                            main.post {
                                showMessage(if (saved.isSuccess) "保存成功" else "保存失败",
                                    saved.exceptionOrNull()?.message ?: relativePath)
                            }
                        }
                    }
                    .setNegativeButton("取消", null)
                    .show()
            }
            .setNegativeButton("关闭", null)
            .show()
    }

    private fun buildGit() {
        val context = workspaceCommandContext()
        if (context == null) {
            showUnavailable("Git", "本机官方 Runtime 或工作区尚未启动。Git 通过官方 PRoot Runtime 执行。")
            return
        }
        val commandRunner = context.second
        val git = WorkspaceGitService(commandRunner)
        val panel = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        val output = TextView(this).apply {
            text = "点击刷新读取真实 Git 状态。"
            setTextColor(COLOR_TEXT)
            textSize = 12f
            setPadding(dp(10), dp(10), dp(10), dp(10))
            background = rounded(COLOR_PANEL, 12)
        }
        val scrollView = ScrollView(this).apply { addView(output) }
        panel.addView(scrollView, LinearLayout.LayoutParams(-1, 0, 1f))
        fun runGit(action: String, operation: () -> WorkspaceCommandResult) {
            worker.execute {
                val result = runCatching(operation)
                main.post {
                    output.text = result.fold(
                        { action + "\n" + it.output + "\n退出码：" + it.exitCode },
                        { action + "\n失败：" + it.message }
                    )
                }
            }
        }
        val buttons = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        buttons.addView(Button(this).apply {
            text = "状态"
            isAllCaps = false
            setOnClickListener { runGit("Git 状态") { git.status() } }
        }, LinearLayout.LayoutParams(0, dp(44), 1f))
        buttons.addView(Button(this).apply {
            text = "Diff"
            isAllCaps = false
            setOnClickListener { runGit("工作区 Diff") { git.diff() } }
        }, LinearLayout.LayoutParams(0, dp(44), 1f))
        buttons.addView(Button(this).apply {
            text = "暂存全部"; isAllCaps = false
            setOnClickListener {
                confirmLocalAction("暂存所有变更", "执行 git add -A，将工作区全部变更加入暂存区。") {
                    runGit("暂存结果") { git.stageAll(approved = true) }
                }
            }
        }, LinearLayout.LayoutParams(0, dp(44), 1f))
        buttons.addView(Button(this).apply {
            text = "暂存 Diff"; isAllCaps = false
            setOnClickListener { runGit("已暂存 Diff") { git.stagedDiff() } }
        }, LinearLayout.LayoutParams(0, dp(44), 1f))
        panel.addView(buttons)
        val historyButtons = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }
        historyButtons.addView(Button(this).apply {
            text = "取消暂存"; isAllCaps = false
            setOnClickListener {
                confirmLocalAction("取消全部暂存", "执行 git reset HEAD -- .，只取消暂存，不删除工作区文件。") {
                    runGit("取消暂存结果") { git.unstageAll(approved = true) }
                }
            }
        }, LinearLayout.LayoutParams(0, dp(44), 1f))
        historyButtons.addView(Button(this).apply {
            text = "分支与提交"; isAllCaps = false
            setOnClickListener {
                runGit("当前分支与最近提交") {
                    val branchResult = git.currentBranch()
                    val commits = git.recentCommits()
                    WorkspaceCommandResult(branchResult.command + commits.command,
                        if (branchResult.exitCode == 0) commits.exitCode else branchResult.exitCode,
                        "当前分支：${branchResult.output.trim()}\n\n最近提交：\n${commits.output}",
                        branchResult.timedOut || commits.timedOut,
                        branchResult.outputTruncated || commits.outputTruncated)
                }
            }
        }, LinearLayout.LayoutParams(0, dp(44), 1f))
        panel.addView(historyButtons)
        panel.addView(Button(this).apply {
            text = "提交暂存变更"
            isAllCaps = false
            setOnClickListener {
                val message = EditText(this@NativeWorkbenchActivity).apply { hint = "提交说明" }
                AlertDialog.Builder(this@NativeWorkbenchActivity)
                    .setTitle("Git Commit")
                    .setView(message)
                    .setPositiveButton("继续") { _, _ ->
                        val commitMessage = message.text.toString().trim()
                        confirmLocalAction("确认创建提交", "将在当前仓库执行 git commit：\n" + commitMessage) {
                            runGit("Commit 结果") { git.commit(commitMessage, approved = true) }
                        }
                    }
                    .setNegativeButton("取消", null)
                    .show()
            }
        }, LinearLayout.LayoutParams(-1, dp(44)).apply { topMargin = dp(6) })
        content.addView(panel, LinearLayout.LayoutParams(-1, -1))
    }

    private fun confirmLocalAction(title: String, description: String, approved: () -> Unit) {
        AlertDialog.Builder(this)
            .setTitle(title)
            .setMessage(description)
            .setPositiveButton("批准本次操作") { _, _ -> approved() }
            .setNegativeButton("拒绝", null)
            .show()
    }

    private fun showMessage(title: String, message: String) {
        if (isFinishing || isDestroyed) return
        AlertDialog.Builder(this).setTitle(title).setMessage(message).setPositiveButton("确定", null).show()
    }

    private fun buildSettings() {
        val limits = resourceSettings.snapshot()
        val panel = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL; setPadding(dp(16), dp(16), dp(16), dp(16))
            background = rounded(COLOR_PANEL, 16)
        }
        panel.addView(TextView(this).apply {
            text = "Agent 资源管理"; textSize = 18f; setTextColor(COLOR_TEXT); setTypeface(null, Typeface.BOLD)
        })
        panel.addView(TextView(this).apply {
            text = "限制用于保护设备内存和存储。运行中的任务保持启动时配置，新任务使用保存后的数值。"
            textSize = 12f; setTextColor(COLOR_MUTED); setPadding(0, dp(8), 0, dp(14))
        })
        panel.addView(TextView(this).apply { text = "单步骤输出上限"; textSize = 14f; setTextColor(COLOR_TEXT); setTypeface(null, Typeface.BOLD) })
        panel.addView(TextView(this).apply {
            text = "${limits.maxStepOutputChars} 字符 · 范围 4,096–1,048,576"
            textSize = 12f; setTextColor(COLOR_MUTED); setPadding(0, dp(4), 0, dp(6))
        })
        panel.addView(Button(this).apply {
            text = "调整输出上限"; isAllCaps = false
            setOnClickListener {
                showResourceLimitEditor("单步骤输出上限", resourceSettings.snapshot().maxStepOutputChars,
                    AgentResourceLimits.MIN_STEP_OUTPUT_CHARS, AgentResourceLimits.MAX_STEP_OUTPUT_CHARS, "字符"
                ) { value -> resourceSettings.update(maxStepOutputChars = value) }
            }
        }, LinearLayout.LayoutParams(-1, dp(44)))
        panel.addView(View(this).apply { setBackgroundColor(0xff2a3548.toInt()) },
            LinearLayout.LayoutParams(-1, dp(1)).apply { topMargin = dp(14); bottomMargin = dp(14) })
        panel.addView(TextView(this).apply { text = "AES-GCM 任务正文上限"; textSize = 14f; setTextColor(COLOR_TEXT); setTypeface(null, Typeface.BOLD) })
        panel.addView(TextView(this).apply {
            text = "${limits.maxTaskPayloadBytes / (1024 * 1024)} MiB · 范围 1–16 MiB"
            textSize = 12f; setTextColor(COLOR_MUTED); setPadding(0, dp(4), 0, dp(6))
        })
        panel.addView(Button(this).apply {
            text = "调整任务正文上限"; isAllCaps = false
            setOnClickListener {
                showResourceLimitEditor("AES-GCM 任务正文上限",
                    resourceSettings.snapshot().maxTaskPayloadBytes / (1024 * 1024), 1, 16, "MiB"
                ) { value -> resourceSettings.update(maxTaskPayloadBytes = value * 1024 * 1024) }
            }
        }, LinearLayout.LayoutParams(-1, dp(44)))
        panel.addView(TextView(this).apply {
            text = "降低上限不会删除历史任务；已保存的较大记录仍可在 16 MiB 支持范围内读取。"
            textSize = 11f; setTextColor(COLOR_MUTED); setPadding(0, dp(14), 0, 0)
        })

        panel.addView(View(this).apply { setBackgroundColor(0xff2a3548.toInt()) },
            LinearLayout.LayoutParams(-1, dp(1)).apply { topMargin = dp(18); bottomMargin = dp(14) })
        panel.addView(TextView(this).apply {
            text = "官方本机 DSH Runtime"
            textSize = 18f; setTextColor(COLOR_TEXT); setTypeface(null, Typeface.BOLD)
        })
        val runtimeInfo = runCatching { OfficialRuntimeRootfsInstaller(applicationContext).active() }.getOrNull()
        panel.addView(TextView(this).apply {
            text = when {
                android.os.Build.VERSION.SDK_INT < 26 -> "当前 Android 版本低于 API 26，本机 PRoot Runtime 不可用。远程工作台仍可使用。"
                runtimeInfo != null -> "已安装：${runtimeInfo.releaseId} · ${runtimeInfo.abi} · DSH ${runtimeInfo.manifest.harnessVersion}"
                else -> "尚未安装。安装包内的 PRoot 原生库由 CI 从官方签名清单下载并校验。"
            }
            textSize = 12f; setTextColor(COLOR_MUTED); setPadding(0, dp(8), 0, dp(10))
        })
        panel.addView(Button(this).apply {
            text = "下载并安装 / 更新官方 Runtime"; isAllCaps = false
            setOnClickListener { installOfficialRuntime() }
        }, LinearLayout.LayoutParams(-1, dp(46)))
        panel.addView(Button(this).apply {
            text = "启动本机 DSH ACP"; isAllCaps = false
            setOnClickListener { startOfficialRuntime() }
        }, LinearLayout.LayoutParams(-1, dp(46)))
        panel.addView(Button(this).apply {
            text = "停止本机运行时"; isAllCaps = false
            setOnClickListener {
                LocalRuntimeService.stop(this@NativeWorkbenchActivity)
                chatViewModel.setStatus("正在停止本机 DSH Runtime")
            }
        }, LinearLayout.LayoutParams(-1, dp(46)))
        panel.addView(Button(this).apply {
            text = "回滚到上一版 Runtime"; isAllCaps = false
            setOnClickListener { rollbackOfficialRuntime() }
        }, LinearLayout.LayoutParams(-1, dp(46)))
        panel.addView(TextView(this).apply {
            text = "本机模式默认使用 ask-before-commands。/root 用户数据独立保存在版本目录之外，更新 rootfs 不会覆盖它。"
            textSize = 11f; setTextColor(COLOR_MUTED); setPadding(0, dp(8), 0, 0)
        })
        content.addView(ScrollView(this).apply { addView(panel) }, LinearLayout.LayoutParams(-1, -1))
    }


    private fun installOfficialRuntime() {
        if (android.os.Build.VERSION.SDK_INT < 26) {
            showMessage("设备不支持", "官方本机 Runtime 需要 Android 8.0（API 26）或更高版本。")
            return
        }
        val abi = android.os.Build.SUPPORTED_64_BIT_ABIS.firstOrNull {
            it == "arm64-v8a" || it == "x86_64"
        }
        if (abi == null || !android.os.Process.is64Bit()) {
            showMessage("设备 ABI 不支持", "官方 Runtime 目前只提供 arm64-v8a 和 x86_64 的 64 位 PRoot。此设备当前应用进程没有匹配的 64 位 ABI。")
            return
        }
        chatViewModel.setStatus("正在检查官方 Runtime 清单…")
        worker.execute {
            try {
                val installer = OfficialRuntimeRootfsInstaller(applicationContext)
                val downloaded = OfficialRuntimeAssetDownloader(applicationContext).download(
                    abi = abi,
                    appVersion = BuildConfig.VERSION_NAME,
                    installedSequence = installer.installedSequence(),
                    onProgress = { asset, done, total ->
                        main.post { if (!isFinishing && !isDestroyed) chatViewModel.setStatus("下载 $asset · $done / $total 字节") }
                    }
                )
                val installed = installer.install(downloaded) { layer, entries, total, bytes ->
                    main.post {
                        if (!isFinishing && !isDestroyed) chatViewModel.setStatus("解压 $layer · $entries / $total 项 · $bytes 字节")
                    }
                }
                main.post {
                    if (!isFinishing && !isDestroyed) {
                        chatViewModel.setStatus("Runtime 已安装：${installed.releaseId} · ${installed.abi}")
                        showTab(TAB_SETTINGS)
                    }
                }
            } catch (failure: Throwable) {
                main.post {
                    if (!isFinishing && !isDestroyed) {
                        chatViewModel.setStatus("Runtime 安装失败：${failure.message ?: "未知错误"}")
                        showMessage("Runtime 安装失败", failure.message ?: "请检查网络、存储空间和官方签名。")
                    }
                }
            }
        }
    }

    private fun startOfficialRuntime() {
        if (android.os.Build.VERSION.SDK_INT < 26) {
            showMessage("设备不支持", "官方本机 Runtime 需要 Android 8.0（API 26）或更高版本。")
            return
        }
        val installer = OfficialRuntimeRootfsInstaller(applicationContext)
        val installed = runCatching { installer.active() }.getOrNull()
        if (installed == null) {
            showMessage("尚未安装 Runtime", "请先在设置中下载并安装官方 Runtime。")
            return
        }
        val workspace = File(installed.workspaces, "default")
        if (!workspace.exists() && !workspace.mkdirs()) {
            showMessage("工作区不可用", "无法创建默认工作区目录。")
            return
        }
        try {
            OfficialRuntimeAcpLauncher(applicationContext, installed, installed.manifest)
                .registerForegroundRuntime(workspace)
            RuntimeServiceRegistry.setPermissionRequestHandler(permissionHandlerToken, ::requestPermission)
            LocalRuntimeService.start(this)
            chatViewModel.setStatus("正在启动 DSH ACP · ${installed.releaseId}")
            awaitOfficialAcp(45)
        } catch (failure: Throwable) {
            chatViewModel.setStatus("Runtime 启动失败：${failure.message ?: "未知错误"}")
            showMessage("Runtime 启动失败", failure.message ?: "无法启动本机 DSH。")
        }
    }

    private fun awaitOfficialAcp(attemptsRemaining: Int) {
        main.postDelayed({
            if (isFinishing || isDestroyed) return@postDelayed
            val client = RuntimeServiceRegistry.activeClient
            if (client != null) {
                connectIfAvailable()
            } else if (attemptsRemaining > 0) {
                awaitOfficialAcp(attemptsRemaining - 1)
            } else {
                chatViewModel.setStatus("Runtime 未能在限定时间内建立 ACP 会话，请查看前台服务通知。")
            }
        }, 1_000)
    }

    private fun rollbackOfficialRuntime() {
        if (android.os.Build.VERSION.SDK_INT < 26) return
        LocalRuntimeService.stop(this)
        worker.execute {
            try {
                val restored = OfficialRuntimeRootfsInstaller(applicationContext).rollback()
                val workspace = File(restored.workspaces, "default")
                if (!workspace.exists()) workspace.mkdirs()
                OfficialRuntimeAcpLauncher(applicationContext, restored, restored.manifest)
                    .registerForegroundRuntime(workspace)
                RuntimeServiceRegistry.setPermissionRequestHandler(permissionHandlerToken, ::requestPermission)
                main.post {
                    if (!isFinishing && !isDestroyed) {
                        chatViewModel.setStatus("已回滚至 ${restored.releaseId}，正在启动…")
                        LocalRuntimeService.start(this)
                        awaitOfficialAcp(45)
                    }
                }
            } catch (failure: Throwable) {
                main.post {
                    if (!isFinishing && !isDestroyed) {
                        chatViewModel.setStatus("Runtime 回滚失败：${failure.message ?: "未知错误"}")
                        showMessage("Runtime 回滚失败", failure.message ?: "没有可用的上一版本。")
                    }
                }
            }
        }
    }

    private fun showResourceLimitEditor(title: String, currentValue: Int, minimum: Int, maximum: Int,
        suffix: String, onSave: (Int) -> AgentResourceLimits) {
        val input = EditText(this).apply {
            inputType = InputType.TYPE_CLASS_NUMBER
            setText(currentValue.toString()); setSelection(text.length); hint = "$minimum–$maximum"
        }
        AlertDialog.Builder(this).setTitle(title).setMessage("请输入 $minimum–$maximum $suffix").setView(input)
            .setNegativeButton("取消", null)
            .setPositiveButton("保存") { _, _ ->
                val value = input.text.toString().toIntOrNull()
                if (value == null || value !in minimum..maximum) showMessage("数值无效", "请输入 $minimum–$maximum 之间的整数。")
                else runCatching { onSave(value) }.onSuccess {
                    chatViewModel.setStatus("资源限制已保存"); showTab(TAB_SETTINGS)
                }.onFailure { showMessage("保存失败", it.message ?: "无法保存设置") }
            }.show()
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

    private fun handleRuntimeClientLifecycleChanged() {
        main.post {
            if (isFinishing || isDestroyed) return@post
            val current = RuntimeServiceRegistry.activeClient
            if (current == null) {
                runCatching { updateSubscription?.close() }
                updateSubscription = null
                session = null
                chatViewModel.setSession(null, activeWorkspacePath)
                connectingClient = null
                modelSettings = emptyList()
                chatViewModel.setStatus("DSH Runtime 进程已退出，正在由服务尝试恢复…")
            } else if (session == null) {
                connectIfAvailable()
            }
        }
    }

    private fun connectIfAvailable() {
        if (session != null) return
        val client = RuntimeServiceRegistry.activeClient
        val workspace = RuntimeServiceRegistry.activeWorkspace
        if (client == null || workspace == null) {
            chatViewModel.setStatus("本机运行时未连接 · 当前设备仍可使用远程工作台")
            return
        }
        if (connectingClient === client) return
        connectingClient = client
        val generation = conversationGeneration.current()
        val workspacePath = RuntimeServiceRegistry.activeGuestWorkspace ?: workspace.canonicalPath
        chatViewModel.setSession(activeChatSessionId, workspacePath)
        chatViewModel.setStatus("正在连接 DSH ACP · ${workspace.name}")
        client.setPermissionRequestHandler(::requestPermission)
        RuntimeServiceRegistry.setPermissionRequestHandler(permissionHandlerToken, ::requestPermission)
        worker.execute {
            var listener: Closeable? = null
            var acquiredConversation: ChatSessionManager.Conversation? = null
            try {
                val active = chatSessionCoordinator.connectOrRestore(client, workspacePath) { params ->
                    handleSessionUpdate(params, generation)
                }
                val opened = active.conversation
                acquiredConversation = opened
                val created = opened.session
                listener = active.updates
                check(RuntimeServiceRegistry.activeClient === client && client.isAlive) {
                    "DSH Runtime restarted while the ACP session was being connected"
                }
                val restoredMessages = opened.messages
                val settings = opened.modelSettings
                main.post {
                    if (!conversationGeneration.isCurrent(generation) || isFinishing || isDestroyed) {
                        runCatching { listener?.close() }
                        if (!opened.resumed) closeSessionAsync(client, created.id)
                        return@post
                    }
                    session = created
                    chatViewModel.setSession(created.id, workspacePath)
                    updateSubscription = listener
                    modelSettings = settings
                    if (restoredMessages.isNotEmpty()) {
                        chatViewModel.clearMessages()
                        chatViewModel.replaceMessages(restoredMessages.map { ChatMessageUi(it.author, it.body, it.user) })
                        assistantMessageIndex = -1
                        messages.removeAllViews()
                        conversation.forEach { message ->
                            messages.addView(messageRenderer.createMessageView(message), messageRenderer.layoutParams(message))
                        }
                    } else if (conversation.isEmpty()) {
                        addMessage("系统", "本机 DSH 会话已就绪。模型和推理强度由 DSH 的 ACP 配置目录提供。", false)
                    } else {
                        val snapshot = conversation.toList()
                        snapshot.forEach { message ->
                            worker.execute {
                                runCatching { chatSessions.saveMessage(created.id, message.author, message.body, message.user) }
                            }
                        }
                    }
                    chatViewModel.setStatus("● 本机 DSH 已连接 · 会话 ${created.id.take(8)}")
                    modelButton?.isEnabled = modelSettings.isNotEmpty()
                    refreshModelButton()
                }
            } catch (failure: Exception) {
                runCatching { listener?.close() }
                acquiredConversation?.takeIf { !it.resumed }?.let { opened ->
                    runCatching { client.closeSession(opened.session.id) }
                }
                main.post {
                    if (!conversationGeneration.isCurrent(generation) || isFinishing || isDestroyed) return@post
                    chatViewModel.setStatus("连接失败：${failure.message ?: "ACP 初始化错误"}")
                    addMessage("系统", "无法恢复或创建 DSH 会话。请检查运行时安装和工作区权限。", false)
                }
            } finally {
                if (connectingClient === client) connectingClient = null
            }
        }
    }

    private fun refreshModelButton() {
        val model = AcpModelAdapter(RuntimeServiceRegistry.activeClient ?: return).selectedModel(modelSettings) ?: "DSH 默认模型"
        val effort = AcpModelAdapter(RuntimeServiceRegistry.activeClient ?: return).selectedReasoningEffort(modelSettings) ?: "默认推理"
        modelButton?.text = "模型设置 · $model · $effort"
    }

    private fun showModelSettings() {
        val client = RuntimeServiceRegistry.activeClient
        val currentSession = session
        if (client == null || currentSession == null) {
            showMessage("模型设置", "本机 DSH 会话尚未连接。")
            return
        }
        val available = modelSettings.filter { it.choices.isNotEmpty() }
        if (available.isEmpty()) {
            showMessage("模型设置", "当前 DSH ACP 服务没有提供可切换的模型配置。")
            return
        }
        val settingLabels = available.map { setting ->
            val current = setting.choices.firstOrNull { it.selected }?.label
                ?: setting.currentValue?.takeIf { it.isNotEmpty() }
                ?: "未设置"
            "${setting.label} · $current"
        }.toTypedArray()
        AlertDialog.Builder(this)
            .setTitle("模型与推理配置")
            .setItems(settingLabels) { _, settingIndex ->
                val setting = available[settingIndex]
                val choiceLabels = setting.choices.map { choice ->
                    buildString {
                        choice.groupLabel?.let { append(it).append(" · ") }
                        append(choice.label)
                        if (choice.selected) append("  ✓")
                    }
                }.toTypedArray()
                AlertDialog.Builder(this)
                    .setTitle(setting.label)
                    .setItems(choiceLabels) { _, choiceIndex ->
                        val choice = setting.choices[choiceIndex]
                        chatViewModel.setStatus("正在更新 ${setting.label}…")
                        worker.execute {
                            try {
                                val updated = AcpModelAdapter(client).select(currentSession.id, setting, choice.value)
                                main.post {
                                    if (!isFinishing && !isDestroyed) {
                                        modelSettings = updated
                                        refreshModelButton()
                                        chatViewModel.setStatus("已更新 ${setting.label}")
                                    }
                                }
                            } catch (failure: Exception) {
                                main.post {
                                    if (!isFinishing && !isDestroyed) {
                                        chatViewModel.setStatus("模型配置失败：${failure.message ?: "未知错误"}")
                                    }
                                }
                            }
                        }
                    }
                    .setNegativeButton("返回", null)
                    .show()
            }
            .setNegativeButton("关闭", null)
            .show()
    }

    private fun startNewConversation() {
        val client = RuntimeServiceRegistry.activeClient
        val workspace = RuntimeServiceRegistry.activeWorkspace
        if (client == null || workspace == null) {
            conversationGeneration.advance()
            chatViewModel.setSession(null, activeWorkspacePath)
            chatViewModel.clearMessages()
            assistantMessage = null
            assistantMessageIndex = -1
            if (::messages.isInitialized) messages.removeAllViews()
            addMessage("DSH", "新对话已创建。连接本机运行时后即可开始。", false)
            return
        }
        if (conversation.isEmpty()) return
        AlertDialog.Builder(this)
            .setTitle("开始新对话？")
            .setMessage("新对话会创建独立的 ACP 会话上下文，不会沿用当前聊天的模型对话历史。")
            .setNegativeButton("取消", null)
            .setPositiveButton("新建") { _, _ ->
                val oldSubscription = updateSubscription
                val generation = conversationGeneration.advance()
                session = null
                chatViewModel.setSession(null, activeWorkspacePath)
                updateSubscription = null
                connectingClient = client
                chatViewModel.clearMessages()
                assistantMessage = null
                assistantMessageIndex = -1
                messages.removeAllViews()
                addMessage("DSH", "正在创建新会话…", false)
                chatViewModel.setStatus("正在创建独立的 DSH 会话…")
                worker.execute {
                    var listener: Closeable? = null
                    var acquiredConversation: ChatSessionManager.Conversation? = null
                    try {
                        runCatching { oldSubscription?.close() }
                        // Keep the previous ACP session open; local history can resume it later.
                        val workspacePath = RuntimeServiceRegistry.activeGuestWorkspace ?: workspace.canonicalPath
                        val active = chatSessionCoordinator.create(client, workspacePath) { params ->
                            handleSessionUpdate(params, generation)
                        }
                        val opened = active.conversation
                        acquiredConversation = opened
                        val created = opened.session
                        listener = active.updates
                        check(RuntimeServiceRegistry.activeClient === client && client.isAlive) {
                            "DSH Runtime restarted while the new ACP session was being created"
                        }
                        val settings = opened.modelSettings
                        val createdListener = listener ?: error("ACP update subscription was not created")
                        main.post {
                            if (!conversationGeneration.isCurrent(generation) || isFinishing || isDestroyed) {
                                runCatching { createdListener.close() }
                                closeSessionAsync(client, created.id)
                                return@post
                            }
                            session = created
                            chatViewModel.setSession(created.id, workspacePath)
                            modelSettings = settings
                            updateSubscription = createdListener
                            connectingClient = null
                            messages.removeAllViews()
                            addMessage("DSH", "新会话已就绪。你可以开始新的对话。", false)
                            chatViewModel.setStatus("● 本机 DSH 已连接 · 新会话 ${created.id.take(8)}")
                            modelButton?.isEnabled = modelSettings.isNotEmpty()
                            refreshModelButton()
                        }
                    } catch (failure: Exception) {
                        runCatching { listener?.close() }
                        acquiredConversation?.let { opened ->
                            runCatching { client.closeSession(opened.session.id) }
                        }
                        main.post {
                            if (!conversationGeneration.isCurrent(generation) || isFinishing || isDestroyed) return@post
                            connectingClient = null
                            addMessage("系统", "新建会话失败：${failure.message ?: "未知错误"}", false)
                            chatViewModel.setStatus("新会话创建失败，正在尝试重新连接…")
                            connectIfAvailable()
                        }
                    }
                }
            }
            .show()
    }

    private fun sendMessage() {
        val text = composer.text.toString().trim()
        if (text.isEmpty()) return
        val client = RuntimeServiceRegistry.activeClient
        val current = session
        val requestGeneration = conversationGeneration.current()
        if (client == null || current == null) {
            addMessage("系统", "本机 Agent 尚未连接。请先安装并启动受验证的本机运行时。", false)
            return
        }
        composer.setText("")
        addMessage("你", text, true)
        assistantMessage = addMessage("DSH", "正在思考…", false)
        assistantMessageIndex = conversation.lastIndex
        chatViewModel.setSending(true)
        worker.execute {
            try {
                val result = client.prompt(current.id, text)
                main.post {
                    if (!conversationGeneration.isCurrent(requestGeneration)) return@post
                    chatViewModel.setSending(false)
                    chatViewModel.setStatus("本机 Agent · ${result.optString("stopReason", "已完成")}")
                    if (assistantMessageIndex in conversation.indices && conversation[assistantMessageIndex].body == "正在思考…") {
                        chatViewModel.updateMessage(assistantMessageIndex) { it.copy(body = "（Agent 未返回文本消息）") }
                        assistantMessage?.text = "DSH\n（Agent 未返回文本消息）"
                        scheduleTranscriptPersist()
                    }
                }
            } catch (failure: Exception) {
                main.post {
                    if (!conversationGeneration.isCurrent(requestGeneration)) return@post
                    if (assistantMessageIndex in conversation.indices) {
                        chatViewModel.updateMessage(assistantMessageIndex) { it.copy(body = "请求失败：${failure.message ?: "未知错误"}") }
                        assistantMessage?.text = "DSH\n${conversation[assistantMessageIndex].body}"
                        scheduleTranscriptPersist()
                    }
                    chatViewModel.setSending(false)
                    chatViewModel.setStatus("会话请求失败")
                }
            }
        }
    }

    private fun handleSessionUpdate(params: org.json.JSONObject, generation: Int) {
        val update = params.optJSONObject("update") ?: return
        when (update.optString("sessionUpdate")) {
            "agent_message_chunk" -> {
                val block = update.optJSONObject("content") ?: return
                if (block.optString("type") != "text") return
                val text = block.optString("text")
                main.post {
                    if (!conversationGeneration.isCurrent(generation)) return@post
                    if (assistantMessageIndex !in conversation.indices) {
                        assistantMessage = addMessage("DSH", "", false)
                        assistantMessageIndex = conversation.lastIndex
                    }
                    val message = conversation[assistantMessageIndex]
                    chatViewModel.updateMessage(assistantMessageIndex) {
                        it.copy(body = (if (it.body == "正在思考…") "" else it.body) + text)
                    }
                    val updatedMessage = conversation[assistantMessageIndex]
                    assistantMessage?.text = "${updatedMessage.author}\n${updatedMessage.body}"
                    scheduleTranscriptPersist()
                    if (activeTab == TAB_CHAT) scroll.post { scroll.fullScroll(View.FOCUS_DOWN) }
                }
            }
            "tool_call" -> {
                val title = update.optString("title", "工具调用")
                main.post {
                    if (!conversationGeneration.isCurrent(generation)) return@post
                    addMessage("工具", "正在执行：$title", false)
                }
            }
            "tool_call_update" -> {
                val state = update.optString("status", "updated")
                main.post {
                    if (!conversationGeneration.isCurrent(generation)) return@post
                    chatViewModel.setStatus("工具状态：$state")
                }
            }
            else -> Unit
        }
    }

    private fun scheduleTranscriptPersist() {
        val sessionId = activeChatSessionId ?: return
        val message = conversation.getOrNull(assistantMessageIndex) ?: return
        val body = message.body
        pendingTranscriptPersist?.let(main::removeCallbacks)
        val pending = Runnable {
            worker.execute { runCatching { chatSessions.updateLatestAssistantMessage(sessionId, body) } }
        }
        pendingTranscriptPersist = pending
        main.postDelayed(pending, 700)
    }

    private fun showConversationHistory() {
        val workspacePath = activeWorkspacePath
            ?: RuntimeServiceRegistry.activeGuestWorkspace
            ?: RuntimeServiceRegistry.activeWorkspace?.canonicalPath
        if (workspacePath == null) {
            showMessage("聊天历史", "连接本机工作区后即可查看本地历史会话。")
            return
        }
        worker.execute {
            val history = runCatching { chatSessions.history(workspacePath) }.getOrDefault(emptyList())
            main.post {
                if (isFinishing || isDestroyed) return@post
                if (history.isEmpty()) {
                    showMessage("聊天历史", "当前工作区还没有保存的历史会话。")
                    return@post
                }
                val labels = history.map { item ->
                    "${item.title.ifBlank { "新对话" }}  ·  ${item.messageCount} 条消息"
                }.toTypedArray()
                AlertDialog.Builder(this)
                    .setTitle("历史会话")
                    .setItems(labels) { _, index ->
                        val selected = history[index]
                        AlertDialog.Builder(this)
                            .setTitle(selected.title.ifBlank { "新对话" })
                            .setItems(arrayOf("继续此对话", "重命名", "删除此会话")) { _, action ->
                                when (action) {
                                    0 -> resumeConversation(selected)
                                    1 -> {
                                        val titleInput = EditText(this).apply {
                                            setText(selected.title)
                                            hint = "输入会话标题"
                                            filters = arrayOf(android.text.InputFilter.LengthFilter(80))
                                        }
                                        AlertDialog.Builder(this)
                                            .setTitle("重命名会话")
                                            .setView(titleInput)
                                            .setNegativeButton("取消", null)
                                            .setPositiveButton("保存") { _, _ ->
                                                val title = titleInput.text.toString().trim()
                                                if (title.isNotEmpty()) {
                                                    worker.execute {
                                                        runCatching { chatSessions.rename(selected.sessionId, title) }
                                                        main.post {
                                                            if (!isFinishing && !isDestroyed) showConversationHistory()
                                                        }
                                                    }
                                                }
                                            }
                                            .show()
                                    }
                                    2 -> {
                                        if (selected.sessionId == activeChatSessionId) {
                                            showMessage("无法删除", "当前正在使用的会话不能从历史记录中删除。请先切换到其他会话。")
                                        } else {
                                            AlertDialog.Builder(this)
                                                .setTitle("删除历史会话？")
                                                .setMessage("将删除本机保存的聊天记录。此操作不会删除 ACP 服务端的会话。")
                                                .setNegativeButton("取消", null)
                                                .setPositiveButton("删除") { _, _ ->
                                                    worker.execute {
                                                        runCatching { chatSessions.delete(selected.sessionId) }
                                                        main.post {
                                                            if (!isFinishing && !isDestroyed) showConversationHistory()
                                                        }
                                                    }
                                                }
                                                .show()
                                        }
                                    }
                                }
                            }
                            .setNegativeButton("返回", null)
                            .show()
                    }
                    .setNegativeButton("关闭", null)
                    .show()
            }
        }
    }

    private fun resumeConversation(target: ChatSessionManager.HistoryItem) {
        val client = RuntimeServiceRegistry.activeClient
        if (client == null || !client.isAlive) {
            showMessage("无法恢复会话", "本机 DSH Runtime 当前未连接。")
            return
        }
        val generation = conversationGeneration.advance()
        val oldSubscription = updateSubscription
        updateSubscription = null
        session = null
        chatViewModel.setSession(null, activeWorkspacePath)
        connectingClient = client
        chatViewModel.setStatus("正在恢复历史会话…")
        worker.execute {
            var listener: Closeable? = null
            try {
                val active = chatSessionCoordinator.resume(client, target) { params ->
                    handleSessionUpdate(params, generation)
                }
                val opened = active.conversation
                val resumed = opened.session
                listener = active.updates
                val settings = opened.modelSettings
                val history = opened.messages
                runCatching { oldSubscription?.close() }
                main.post {
                    if (!conversationGeneration.isCurrent(generation) || isFinishing || isDestroyed) {
                        runCatching { listener?.close() }
                        return@post
                    }
                    session = resumed
                    chatViewModel.setSession(resumed.id, target.workspacePath)
                    updateSubscription = listener
                    modelSettings = settings
                    chatViewModel.clearMessages()
                    chatViewModel.replaceMessages(history.map { ChatMessageUi(it.author, it.body, it.user) })
                    assistantMessageIndex = -1
                    messages.removeAllViews()
                    conversation.forEach { message ->
                        messages.addView(messageRenderer.createMessageView(message), messageRenderer.layoutParams(message))
                    }
                    if (history.isEmpty()) addMessage("DSH", "已恢复此会话，可以继续之前的工作。", false)
                    chatViewModel.setStatus("● 已恢复历史会话 · ${resumed.id.take(8)}")
                    modelButton?.isEnabled = modelSettings.isNotEmpty()
                    refreshModelButton()
                    connectingClient = null
                }
            } catch (failure: Exception) {
                runCatching { listener?.close() }
                main.post {
                    if (!conversationGeneration.isCurrent(generation) || isFinishing || isDestroyed) return@post
                    runCatching { oldSubscription?.close() }
                    connectingClient = null
                    chatViewModel.setStatus("历史会话恢复失败")
                    showMessage("无法恢复会话", failure.message ?: "ACP 服务无法恢复该会话。")
                    connectIfAvailable()
                }
            }
        }
    }

    private fun closeSessionAsync(client: AcpGateway, sessionId: String) {
        val closeTask = Runnable { runCatching { client.closeSession(sessionId) } }
        runCatching { worker.execute(closeTask) }
            .onFailure {
                Thread(closeTask, "dsh-session-cleanup").apply {
                    isDaemon = true
                    start()
                }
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
        val message = ChatMessageUi(author, body, user)
        chatViewModel.appendMessage(message)
        activeChatSessionId?.let { sessionId ->
            worker.execute { runCatching { chatSessions.saveMessage(sessionId, author, body, user) } }
        }
        val bubble = messageRenderer.createMessageView(message)
        if (activeTab == TAB_CHAT && ::messages.isInitialized) {
            messages.addView(bubble, messageRenderer.layoutParams(message))
            if (::scroll.isInitialized) scroll.post { scroll.fullScroll(View.FOCUS_DOWN) }
        }
        return bubble
    }

    private fun rounded(color: Int, radiusDp: Int) =
        android.graphics.drawable.GradientDrawable().apply {
            setColor(color)
            cornerRadius = dp(radiusDp).toFloat()
        }

    private fun dp(value: Int): Int = (value * resources.displayMetrics.density).toInt()

    private fun restoreConversation(state: Bundle?) {
        val encoded = state?.getString(STATE_CONVERSATION) ?: return
        runCatching {
            val saved = org.json.JSONArray(encoded)
            for (index in 0 until saved.length()) {
                val item = saved.getJSONObject(index)
                chatViewModel.appendMessage(ChatMessageUi(
                    item.getString("author"),
                    item.getString("body"),
                    item.getBoolean("user")
                ))
            }
            assistantMessageIndex = state.getInt(STATE_ASSISTANT_INDEX, -1)
                .takeIf { it in conversation.indices } ?: -1
        }.onFailure {
            chatViewModel.clearMessages()
            assistantMessageIndex = -1
        }
    }

    override fun onSaveInstanceState(outState: Bundle) {
        val start = (conversation.size - MAX_SAVED_MESSAGES).coerceAtLeast(0)
        val saved = org.json.JSONArray()
        conversation.drop(start).forEach { message ->
            saved.put(org.json.JSONObject()
                .put("author", message.author)
                .put("body", message.body.take(MAX_SAVED_MESSAGE_CHARS))
                .put("user", message.user))
        }
        outState.putString(STATE_CONVERSATION, saved.toString())
        outState.putInt(STATE_ASSISTANT_INDEX,
            (assistantMessageIndex - start).takeIf { assistantMessageIndex in conversation.indices } ?: -1)
        super.onSaveInstanceState(outState)
    }

    override fun onDestroy() {
        pendingTranscriptPersist?.let { pending ->
            main.removeCallbacks(pending)
            pending.run()
        }
        // Invalidate any in-flight acquisition before releasing Activity-owned resources.
        conversationGeneration.advance()
        runCatching { updateSubscription?.close() }
        updateSubscription = null
        RuntimeServiceRegistry.clearClientLifecycleListener(permissionHandlerToken)
        RuntimeServiceRegistry.clearPermissionRequestHandler(permissionHandlerToken)
        RuntimeServiceRegistry.activeClient?.setPermissionRequestHandler { "reject-once" }
        // Keep ACP sessions alive so their IDs can be resumed from local history.
        worker.execute { runCatching { chatSessions.close() } }
        worker.shutdown()
        agentWorker.shutdown()
        super.onDestroy()
    }

    companion object {
        private const val STATE_CONVERSATION = "native_workbench_conversation"
        private const val STATE_ASSISTANT_INDEX = "native_workbench_assistant_index"
        private const val MAX_SAVED_MESSAGES = 40
        private const val MAX_SAVED_MESSAGE_CHARS = 4_000
        private const val TAB_CHAT = 0
        private const val TAB_TASKS = 1
        private const val TAB_TERMINAL = 2
        private const val TAB_FILES = 3
        private const val TAB_GIT = 4
        private const val TAB_APPROVALS = 5
        private const val TAB_SETTINGS = 6
        private const val TAB_TOOLS = 7
        private const val COLOR_BG = 0xff0b1020.toInt()
        private const val COLOR_PANEL = 0xff151e30.toInt()
        private const val COLOR_TEXT = 0xfff3f6ff.toInt()
        private const val COLOR_MUTED = 0xff9aa8bd.toInt()
        private const val COLOR_ACCENT = 0xff3978f6.toInt()
    }
}
