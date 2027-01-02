package com.hexadecinull.vineos.service

import android.annotation.SuppressLint
import android.app.Notification
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.graphics.Color
import android.graphics.PixelFormat
import android.graphics.drawable.GradientDrawable
import android.os.Build
import android.os.IBinder
import android.provider.Settings
import android.view.Gravity
import android.view.MotionEvent
import android.view.SurfaceHolder
import android.view.SurfaceView
import android.view.View
import android.view.WindowManager
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.TextView
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat
import com.hexadecinull.vineos.MainActivity
import com.hexadecinull.vineos.VineApplication.Companion.CHANNEL_VM_RUNNING
import com.hexadecinull.vineos.data.models.VMStatus
import com.hexadecinull.vineos.domain.VineVMManager
import com.hexadecinull.vineos.native.VineRuntime
import dagger.hilt.android.AndroidEntryPoint
import javax.inject.Inject
import kotlin.math.max
import kotlin.math.min
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

// 悬浮窗前台服务：把当前实例的画面附着到系统悬浮窗的 SurfaceView 上，支持拖动、缩放与触摸注入，真机与虚拟机可并行操作
@AndroidEntryPoint
class FloatingVmService : Service() {
    @Inject lateinit var vmManager: VineVMManager

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private var windowManager: WindowManager? = null
    private var rootView: FrameLayout? = null
    private var surfaceView: SurfaceView? = null
    private var layoutParams: WindowManager.LayoutParams? = null
    private var displayHandle = 0L
    private var attachJob: Job? = null
    private var activeInstanceId: String? = null

    override fun onCreate() {
        super.onCreate()
        windowManager = getSystemService(WindowManager::class.java)
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        startForeground(NOTIF_ID, buildNotification())
        val id = intent?.getStringExtra(EXTRA_INSTANCE_ID)
        if (id.isNullOrBlank()) {
            stopSelf()
            return START_NOT_STICKY
        }
        if (activeInstanceId != id) {
            activeInstanceId = id
            if (!Settings.canDrawOverlays(this)) {
                stopSelf()
                return START_NOT_STICKY
            }
            showOverlay(id)
            observeStatus(id)
        }
        return START_NOT_STICKY
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onDestroy() {
        attachJob?.cancel()
        val handle = displayHandle
        if (handle != 0L) {
            VineRuntime.stopRendering(handle)
            VineRuntime.detachSurface(handle)
            displayHandle = 0L
        }
        rootView?.let { view -> runCatching { windowManager?.removeView(view) } }
        rootView = null
        surfaceView = null
        layoutParams = null
        scope.cancel()
        stopForeground(STOP_FOREGROUND_REMOVE)
        super.onDestroy()
    }

    @SuppressLint("ClickableViewAccessibility")
    private fun showOverlay(id: String) {
        val wm = windowManager ?: return
        if (rootView != null) return
        val density = resources.displayMetrics.density
        fun dp(value: Int): Int = (value * density).toInt()
        val screenW = resources.displayMetrics.widthPixels
        val screenH = resources.displayMetrics.heightPixels
        val minW = dp(220)
        val minH = dp(320)
        val initialW = min(dp(320), screenW - dp(32)).coerceAtLeast(minW)
        val initialH = min(dp(520), screenH - dp(160)).coerceAtLeast(minH)

        val root = FrameLayout(this).apply {
            background = GradientDrawable().apply {
                setColor(Color.parseColor("#E6000000"))
                cornerRadius = dp(14).toFloat()
                setStroke(dp(1), Color.parseColor("#66FFFFFF"))
            }
        }

        val surface = SurfaceView(this)
        root.addView(
            surface,
            FrameLayout.LayoutParams(FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT),
        )

        val topBar = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setBackgroundColor(Color.parseColor("#99000000"))
            setPadding(dp(10), 0, dp(4), 0)
        }
        val title = TextView(this).apply {
            text = "VineOS 悬浮窗"
            setTextColor(Color.WHITE)
            textSize = 12f
            maxLines = 1
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
        }
        val close = TextView(this).apply {
            text = "✕"
            setTextColor(Color.WHITE)
            textSize = 16f
            gravity = Gravity.CENTER
            setPadding(dp(8), dp(4), dp(8), dp(4))
            setOnClickListener { stopSelf() }
        }
        topBar.addView(title)
        topBar.addView(close)
        root.addView(
            topBar,
            FrameLayout.LayoutParams(FrameLayout.LayoutParams.MATCH_PARENT, dp(34), Gravity.TOP),
        )

        // 拖动标题栏移动悬浮窗
        topBar.setOnTouchListener(object : View.OnTouchListener {
            private var downRawX = 0f
            private var downRawY = 0f
            private var startX = 0
            private var startY = 0

            override fun onTouch(v: View?, event: MotionEvent): Boolean {
                val p = layoutParams ?: return false
                val view = rootView ?: return false
                when (event.actionMasked) {
                    MotionEvent.ACTION_DOWN -> {
                        downRawX = event.rawX
                        downRawY = event.rawY
                        startX = p.x
                        startY = p.y
                    }
                    MotionEvent.ACTION_MOVE -> {
                        p.x = startX + (event.rawX - downRawX).toInt()
                        p.y = startY + (event.rawY - downRawY).toInt()
                        windowManager?.updateViewLayout(view, p)
                    }
                }
                return true
            }
        })

        // 右下角手柄拖动缩放悬浮窗
        val resizeHandle = TextView(this).apply {
            text = "◢"
            setTextColor(Color.parseColor("#CCFFFFFF"))
            textSize = 14f
            gravity = Gravity.CENTER
            setBackgroundColor(Color.parseColor("#66000000"))
            setOnTouchListener(object : View.OnTouchListener {
                private var downRawX = 0f
                private var downRawY = 0f
                private var startW = 0
                private var startH = 0

                override fun onTouch(v: View?, event: MotionEvent): Boolean {
                    val p = layoutParams ?: return false
                    val view = rootView ?: return false
                    when (event.actionMasked) {
                        MotionEvent.ACTION_DOWN -> {
                            downRawX = event.rawX
                            downRawY = event.rawY
                            startW = p.width
                            startH = p.height
                        }
                        MotionEvent.ACTION_MOVE -> {
                            p.width = max(minW, startW + (event.rawX - downRawX).toInt())
                            p.height = max(minH, startH + (event.rawY - downRawY).toInt())
                            windowManager?.updateViewLayout(view, p)
                        }
                    }
                    return true
                }
            })
        }
        root.addView(
            resizeHandle,
            FrameLayout.LayoutParams(dp(34), dp(34), Gravity.BOTTOM or Gravity.END),
        )

        surface.setOnTouchListener { v, event ->
            val handle = displayHandle
            if (handle == 0L) return@setOnTouchListener true
            val view = v as? SurfaceView ?: return@setOnTouchListener true
            val viewW = view.width.takeIf { it > 0 } ?: return@setOnTouchListener true
            val viewH = view.height.takeIf { it > 0 } ?: return@setOnTouchListener true
            val guestW = VineRuntime.getGuestWidth(handle).takeIf { it > 0 } ?: viewW
            val guestH = VineRuntime.getGuestHeight(handle).takeIf { it > 0 } ?: viewH
            val gx = event.x / viewW * guestW
            val gy = event.y / viewH * guestH
            when (event.actionMasked) {
                MotionEvent.ACTION_DOWN -> VineRuntime.sendTouchEvent(handle, 0, gx, gy)
                MotionEvent.ACTION_MOVE -> VineRuntime.sendTouchEvent(handle, 1, gx, gy)
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> VineRuntime.sendTouchEvent(handle, 2, gx, gy)
            }
            true
        }

        surface.holder.addCallback(object : SurfaceHolder.Callback {
            override fun surfaceCreated(holder: SurfaceHolder) {
                attachJob?.cancel()
                attachJob = scope.launch {
                    val handle = resolveHandle(id) ?: return@launch
                    displayHandle = handle
                    VineRuntime.attachSurface(handle, holder.surface)
                    VineRuntime.startRendering(handle)
                }
            }

            override fun surfaceChanged(holder: SurfaceHolder, format: Int, width: Int, height: Int) = Unit

            override fun surfaceDestroyed(holder: SurfaceHolder) {
                attachJob?.cancel()
                val handle = displayHandle
                if (handle != 0L) {
                    VineRuntime.stopRendering(handle)
                    VineRuntime.detachSurface(handle)
                }
            }
        })

        @Suppress("DEPRECATION")
        val overlayType = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY
        } else {
            WindowManager.LayoutParams.TYPE_PHONE
        }
        val params = WindowManager.LayoutParams(
            initialW,
            initialH,
            overlayType,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
            PixelFormat.TRANSLUCENT,
        ).apply {
            gravity = Gravity.TOP or Gravity.START
            x = dp(16)
            y = dp(96)
        }
        layoutParams = params
        rootView = root
        surfaceView = surface
        runCatching { wm.addView(root, params) }.onFailure { stopSelf() }
    }

    private suspend fun resolveHandle(id: String): Long? {
        repeat(HANDLE_RETRY_COUNT) {
            val handle = vmManager.prepareDisplayHandle(id)
            if (handle != null) return handle
            delay(HANDLE_RETRY_MS)
        }
        return null
    }

    private fun observeStatus(id: String) {
        scope.launch {
            vmManager.statusFlow(id).collect { status ->
                if (status == VMStatus.STOPPED || status == VMStatus.ERROR) stopSelf()
            }
        }
    }

    private fun buildNotification(): Notification {
        val openApp = PendingIntent.getActivity(
            this,
            0,
            Intent(this, MainActivity::class.java),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
        return NotificationCompat.Builder(this, CHANNEL_VM_RUNNING)
            .setContentTitle("VineOS 悬浮窗")
            .setContentText("虚拟机正在悬浮窗中运行")
            .setSmallIcon(android.R.drawable.ic_menu_info_details)
            .setContentIntent(openApp)
            .setOngoing(true)
            .setSilent(true)
            .build()
    }

    companion object {
        private const val EXTRA_INSTANCE_ID = "instance_id"
        private const val NOTIF_ID = 1002
        private const val HANDLE_RETRY_COUNT = 40
        private const val HANDLE_RETRY_MS = 500L

        fun start(context: Context, instanceId: String) {
            val intent = Intent(context, FloatingVmService::class.java).apply {
                putExtra(EXTRA_INSTANCE_ID, instanceId)
            }
            ContextCompat.startForegroundService(context, intent)
        }

        fun stop(context: Context) {
            context.stopService(Intent(context, FloatingVmService::class.java))
        }
    }
}
