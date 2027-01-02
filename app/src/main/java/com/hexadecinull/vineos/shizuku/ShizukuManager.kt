package com.hexadecinull.vineos.shizuku

import android.content.ComponentName
import android.content.Context
import android.content.ServiceConnection
import android.content.pm.PackageManager
import android.os.IBinder
import com.hexadecinull.vineos.BuildConfig
import dagger.hilt.android.qualifiers.ApplicationContext
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.callbackFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import rikka.shizuku.Shizuku

data class ShizukuStatus(val isInstalled: Boolean, val isRunning: Boolean, val isGranted: Boolean, val serverUid: Int)

data class NamespaceProbeResult(val unshareOk: Boolean, val unshareErrno: Int, val mountOk: Boolean, val mountErrno: Int, val uid: Int)

@Singleton
class ShizukuManager @Inject constructor(@ApplicationContext private val context: Context) {
    private val _status = MutableStateFlow(currentStatus())
    val status: Flow<ShizukuStatus> = _status.asStateFlow()

    // Emitted when Shizuku's server binder dies so VineVMManager can fail active instances instead of leaving stale RUNNING rows
    private val _serviceLost = MutableSharedFlow<Unit>(extraBufferCapacity = 1)
    val serviceLost: SharedFlow<Unit> = _serviceLost

    private val runtimeMutex = Mutex()
    private var runtimeService: IVineShizukuService? = null
    private var runtimeConnection: ServiceConnection? = null
    private var runtimeArgs: Shizuku.UserServiceArgs? = null
    private var pendingRuntimeConnect: CompletableDeferred<Result<IVineShizukuService>>? = null

    private val binderListener = Shizuku.OnBinderReceivedListener { refresh() }
    private val binderDeadListener = Shizuku.OnBinderDeadListener {
        invalidateRuntimeService()
        _serviceLost.tryEmit(Unit)
        refresh()
    }
    private val permissionListener = Shizuku.OnRequestPermissionResultListener { _, _ -> refresh() }

    init {
        Shizuku.addBinderReceivedListenerSticky(binderListener)
        Shizuku.addBinderDeadListener(binderDeadListener)
        Shizuku.addRequestPermissionResultListener(permissionListener)
    }

    fun refresh() {
        _status.value = currentStatus()
    }

    fun requestPermission(requestCode: Int = REQUEST_CODE) {
        if (Shizuku.isPreV11()) return
        Shizuku.requestPermission(requestCode)
    }

    fun isRuntimeAvailable(): Boolean {
        val current = _status.value
        if (!current.isRunning || !current.isGranted) return false
        return runCatching { !Shizuku.isPreV11() }.getOrDefault(false)
    }

    // Binds the long-lived shell user service used by container lifecycle calls; keeps the binding alive until releaseRuntimeService()
    suspend fun <T> withRuntimeService(block: (IVineShizukuService) -> T): Result<T> = runtimeMutex.withLock {
        runCatching {
            val service = ensureRuntimeService()
            withContext(Dispatchers.IO) { block(service) }
        }
    }

    fun releaseRuntimeService() {
        val connection = runtimeConnection
        val args = runtimeArgs
        val pending = pendingRuntimeConnect
        if (pending != null && !pending.isCompleted) {
            pending.complete(Result.failure(IllegalStateException("Shizuku runtime binding released")))
        }
        pendingRuntimeConnect = null
        runtimeConnection = null
        runtimeArgs = null
        runtimeService = null
        if (connection != null && args != null) {
            runCatching { Shizuku.unbindUserService(args, connection, true) }
        }
    }

    private fun invalidateRuntimeService() {
        val pending = pendingRuntimeConnect
        if (pending != null && !pending.isCompleted) {
            pending.complete(Result.failure(IllegalStateException("Shizuku service disconnected")))
        }
        pendingRuntimeConnect = null
        runtimeConnection = null
        runtimeArgs = null
        runtimeService = null
    }

    private suspend fun ensureRuntimeService(): IVineShizukuService {
        val existing = runtimeService
        if (existing != null) {
            val alive = runCatching { existing.asBinder().pingBinder() }.getOrDefault(false)
            if (alive) return existing
            invalidateRuntimeService()
        }
        if (!isRuntimeAvailable()) {
            throw IllegalStateException("Shizuku is not connected or not granted")
        }

        val args = runtimeServiceArgs("shizuku_runtime")
        val deferred = CompletableDeferred<Result<IVineShizukuService>>()
        val connection = object : ServiceConnection {
            override fun onServiceConnected(name: ComponentName, binder: IBinder) {
                val service = IVineShizukuService.Stub.asInterface(binder)
                runtimeService = service
                deferred.complete(Result.success(service))
            }

            override fun onServiceDisconnected(name: ComponentName) {
                runtimeService = null
                if (!deferred.isCompleted) {
                    deferred.complete(Result.failure(IllegalStateException("Shizuku runtime service disconnected")))
                }
            }
        }
        runtimeArgs = args
        runtimeConnection = connection
        pendingRuntimeConnect = deferred
        val bindResult = runCatching { Shizuku.bindUserService(args, connection) }
        if (bindResult.isFailure) {
            invalidateRuntimeService()
            throw bindResult.exceptionOrNull() ?: IllegalStateException("bindUserService failed")
        }

        val result = withTimeoutOrNull(SERVICE_BIND_TIMEOUT_MS) { deferred.await() }
            ?: Result.failure(IllegalStateException("Timed out binding Shizuku runtime service"))
        if (pendingRuntimeConnect === deferred) pendingRuntimeConnect = null
        return result.getOrThrow()
    }

    // Runs the native namespace probe in the shell/root process Shizuku hosts, to answer directly whether this device's ADB-shell privilege level can do what the container engine needs, see docs/NOROOT_RESEARCH.md
    fun probeNamespaceSupport(): Flow<Result<NamespaceProbeResult>> = callbackFlow {
        if (!_status.value.isRunning || !_status.value.isGranted) {
            trySend(Result.failure(IllegalStateException("Shizuku is not connected or not granted")))
            close()
            return@callbackFlow
        }

        val args = runtimeServiceArgs("shizuku_probe")
        val connection = object : ServiceConnection {
            override fun onServiceConnected(name: ComponentName, binder: IBinder) {
                val result = runCatching {
                    val service = IVineShizukuService.Stub.asInterface(binder)
                    parseProbeResult(service.probeNamespaces())
                }
                trySend(result)
                Shizuku.unbindUserService(args, this, true)
                close()
            }

            override fun onServiceDisconnected(name: ComponentName) {}
        }

        runCatching { Shizuku.bindUserService(args, connection) }
            .onFailure {
                trySend(Result.failure(it))
                close()
            }

        awaitClose { }
    }

    fun probeCapabilities(): Flow<Result<CapabilityMatrix>> = callbackFlow {
        if (!_status.value.isRunning || !_status.value.isGranted) {
            trySend(Result.failure(IllegalStateException("Shizuku is not connected or not granted")))
            close()
            return@callbackFlow
        }

        val args = runtimeServiceArgs("shizuku_probe")
        val connection = object : ServiceConnection {
            override fun onServiceConnected(name: ComponentName, binder: IBinder) {
                val result = runCatching {
                    val service = IVineShizukuService.Stub.asInterface(binder)
                    CapabilityMatrix.parse(service.probeCapabilities())
                }
                trySend(result)
                Shizuku.unbindUserService(args, this, true)
                close()
            }

            override fun onServiceDisconnected(name: ComponentName) {}
        }

        runCatching { Shizuku.bindUserService(args, connection) }
            .onFailure {
                trySend(Result.failure(it))
                close()
            }

        awaitClose { }
    }

    private fun runtimeServiceArgs(processSuffix: String) = Shizuku.UserServiceArgs(
        ComponentName(BuildConfig.APPLICATION_ID, VineShizukuService::class.java.name),
    )
        .daemon(false)
        .processNameSuffix(processSuffix)
        .debuggable(BuildConfig.DEBUG)
        .version(BuildConfig.VERSION_CODE)

    private fun parseProbeResult(raw: String): NamespaceProbeResult {
        val fields = raw.split(";").associate {
            val (k, v) = it.split("=")
            k to v
        }
        return NamespaceProbeResult(
            unshareOk = fields["unshare_ok"] == "1",
            unshareErrno = fields["unshare_errno"]?.toIntOrNull() ?: 0,
            mountOk = fields["mount_ok"] == "1",
            mountErrno = fields["mount_errno"]?.toIntOrNull() ?: 0,
            uid = fields["uid"]?.toIntOrNull() ?: -1,
        )
    }

    private fun currentStatus(): ShizukuStatus {
        val isInstalled = isShizukuAppInstalled()
        val isRunning = runCatching { Shizuku.pingBinder() }.getOrDefault(false)
        val isGranted = isRunning &&
            runCatching { Shizuku.checkSelfPermission() }
                .getOrDefault(PackageManager.PERMISSION_DENIED) == PackageManager.PERMISSION_GRANTED
        val uid = if (isRunning) runCatching { Shizuku.getUid() }.getOrDefault(-1) else -1
        return ShizukuStatus(isInstalled, isRunning, isGranted, uid)
    }

    private fun isShizukuAppInstalled(): Boolean = runCatching {
        context.packageManager.getPackageInfo("moe.shizuku.privileged.api", 0)
        true
    }.getOrDefault(false)

    companion object {
        const val REQUEST_CODE = 9000
        private const val SERVICE_BIND_TIMEOUT_MS = 10_000L
    }
}
