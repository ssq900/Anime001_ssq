package com.dsh.mobile

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.os.Build
import android.os.IBinder
import androidx.core.app.NotificationCompat

/**
 * Foreground owner for user-started local DSH work.
 *
 * The runtime factory is registered only after signature/hash verification and install
 * activation. This service never accepts executable paths or shell commands from Intents.
 */
class LocalRuntimeService : Service() {
    private var supervisor: RuntimeLifecycleSupervisor? = null

    override fun onCreate() {
        super.onCreate()
        createNotificationChannel()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_STOP -> {
                supervisor?.close()
                supervisor = null
                RuntimeServiceRegistry.unregisterDnsMonitor()
                stopForeground(STOP_FOREGROUND_REMOVE)
                stopSelf(startId)
            }
            ACTION_START -> startRuntime(startId)
            else -> stopSelf(startId)
        }
        return START_NOT_STICKY
    }

    private fun startRuntime(startId: Int) {
        val factory = RuntimeServiceRegistry.processFactory
        if (factory == null) {
            stopSelf(startId)
            return
        }
        startForeground(NOTIFICATION_ID, buildNotification("正在启动本机运行时"))
        if (supervisor != null) return

        supervisor = RuntimeLifecycleSupervisor(
            processFactory = factory,
            onStateChanged = { state, detail ->
                val title = when (state) {
                    RuntimeLifecycleState.STARTING -> "正在启动本机运行时"
                    RuntimeLifecycleState.RUNNING -> "DSH 本机运行时运行中"
                    RuntimeLifecycleState.RESTARTING -> "DSH 本机运行时正在恢复"
                    RuntimeLifecycleState.STOPPING -> "正在停止 DSH"
                    RuntimeLifecycleState.STOPPED -> "DSH 本机运行时已停止"
                    RuntimeLifecycleState.FAILED -> "DSH 本机运行时启动失败"
                }
                val manager = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
                manager.notify(NOTIFICATION_ID, buildNotification(detail?.let { "$title：$it" } ?: title))
                if (state == RuntimeLifecycleState.FAILED || state == RuntimeLifecycleState.STOPPED) {
                    stopForeground(STOP_FOREGROUND_REMOVE)
                    stopSelf()
                }
            }
        ).also { it.start() }
    }

    private fun buildNotification(message: String): Notification {
        val openApp = PendingIntent.getActivity(
            this,
            0,
            Intent(this, MainActivity::class.java),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        return NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(android.R.drawable.stat_notify_sync)
            .setContentTitle("DSH Mobile")
            .setContentText(message.take(160))
            .setContentIntent(openApp)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setCategory(NotificationCompat.CATEGORY_SERVICE)
            .build()
    }

    private fun createNotificationChannel() {
        if (Build.VERSION.SDK_INT >= 26) {
            val channel = NotificationChannel(
                CHANNEL_ID,
                "本机 Agent 运行时",
                NotificationManager.IMPORTANCE_LOW
            ).apply { description = "显示用户启动的 DSH 本机任务运行状态" }
            (getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager)
                .createNotificationChannel(channel)
        }
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onDestroy() {
        supervisor?.close()
        supervisor = null
        RuntimeServiceRegistry.unregisterDnsMonitor()
        super.onDestroy()
    }

    companion object {
        fun start(context: Context) {
            check(Build.VERSION.SDK_INT >= 26) { "Local runtime requires Android 8.0 or newer" }
            val intent = Intent(context, LocalRuntimeService::class.java).setAction(ACTION_START)
            androidx.core.content.ContextCompat.startForegroundService(context, intent)
        }

        fun stop(context: Context) {
            context.startService(Intent(context, LocalRuntimeService::class.java).setAction(ACTION_STOP))
        }

        const val ACTION_START = "com.dsh.mobile.action.START_LOCAL_RUNTIME"
        const val ACTION_STOP = "com.dsh.mobile.action.STOP_LOCAL_RUNTIME"
        private const val CHANNEL_ID = "dsh_local_runtime"
        private const val NOTIFICATION_ID = 4107
    }
}

/** In-process capability installed by the verified runtime bootstrapper. */
object RuntimeServiceRegistry {
    @Volatile var processFactory: (() -> ManagedRuntimeProcess)? = null
    @Volatile var activeClient: AcpStdioClient? = null
    @Volatile var activeWorkspace: java.io.File? = null
    @Volatile var activeGuestWorkspace: String? = null
    @Volatile var activeRuntimeRoot: java.io.File? = null
    @Volatile var activeManifest: LocalRuntimeManifest? = null
    @Volatile private var clientLifecycleOwner: Any? = null
    @Volatile private var clientLifecycleListener: (() -> Unit)? = null
    @Volatile private var permissionRequestOwner: Any? = null
    @Volatile var permissionRequestHandler: ((org.json.JSONObject) -> String)? = null
        private set
    @Volatile private var dnsManager: android.net.ConnectivityManager? = null
    @Volatile private var dnsCallback: android.net.ConnectivityManager.NetworkCallback? = null

    @Synchronized
    fun registerDnsMonitor(
        manager: android.net.ConnectivityManager,
        callback: android.net.ConnectivityManager.NetworkCallback
    ) {
        dnsManager = manager
        dnsCallback = callback
    }

    @Synchronized
    fun unregisterDnsMonitor() {
        val manager = dnsManager
        val callback = dnsCallback
        dnsManager = null
        dnsCallback = null
        if (manager != null && callback != null) runCatching { manager.unregisterNetworkCallback(callback) }
    }

    @Synchronized
    fun setClientLifecycleListener(owner: Any, listener: () -> Unit) {
        clientLifecycleOwner = owner
        clientLifecycleListener = listener
    }

    @Synchronized
    fun notifyClientLifecycleChanged() {
        runCatching { clientLifecycleListener?.invoke() }
    }

    @Synchronized
    fun clearClientLifecycleListener(owner: Any) {
        if (clientLifecycleOwner === owner) {
            clientLifecycleOwner = null
            clientLifecycleListener = null
        }
    }

    @Synchronized
    fun setPermissionRequestHandler(owner: Any, handler: (org.json.JSONObject) -> String) {
        permissionRequestOwner = owner
        permissionRequestHandler = handler
    }

    @Synchronized
    fun clearPermissionRequestHandler(owner: Any) {
        if (permissionRequestOwner === owner) {
            permissionRequestOwner = null
            permissionRequestHandler = null
        }
    }
}
