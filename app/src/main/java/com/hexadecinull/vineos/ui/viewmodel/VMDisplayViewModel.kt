package com.hexadecinull.vineos.ui.viewmodel

import android.view.KeyEvent
import android.view.Surface
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.hexadecinull.vineos.data.models.VMStatus
import com.hexadecinull.vineos.data.repository.InstanceRepository
import com.hexadecinull.vineos.domain.VineVMManager
import com.hexadecinull.vineos.native.VineRuntime
import dagger.hilt.android.lifecycle.HiltViewModel
import javax.inject.Inject
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull

@HiltViewModel
class VMDisplayViewModel @Inject constructor(private val vmManager: VineVMManager, private val instanceRepo: InstanceRepository) :
    ViewModel() {

    var isBooting by mutableStateOf(false)
        private set

    var status by mutableStateOf(VMStatus.STOPPED)
        private set

    var errorMessage by mutableStateOf<String?>(null)
        private set

    private var instanceId: String? = null
    private var instanceHandle by mutableLongStateOf(0L)
    private var statusJob: Job? = null

    fun attach(id: String) {
        instanceId = id
        statusJob = viewModelScope.launch {
            vmManager.statusFlow(id).collect { newStatus ->
                status = newStatus
                isBooting = newStatus == VMStatus.BOOTING
                errorMessage = if (newStatus == VMStatus.ERROR) {
                    vmManager.errorFor(id) ?: "实例启动或运行失败"
                } else {
                    null
                }
            }
        }
    }

    fun detach() {
        statusJob?.cancel()
        statusJob = null
        instanceId = null
        instanceHandle = 0L
    }

    fun onSurfaceReady(surface: Surface) {
        val id = instanceId ?: return
        viewModelScope.launch {
            // Guest init may still be bringing up /dev/graphics/fb0 when the SurfaceView is first created
            val handle = withTimeoutOrNull(DISPLAY_ATTACH_TIMEOUT_MS) {
                var resolved = vmManager.prepareDisplayHandle(id)
                while (resolved == null) {
                    delay(DISPLAY_RETRY_MS)
                    resolved = vmManager.prepareDisplayHandle(id)
                }
                resolved
            } ?: return@launch
            instanceHandle = handle
            VineRuntime.attachSurface(handle, surface)
            VineRuntime.startRendering(handle)
        }
    }

    fun onSurfaceDestroyed() {
        val handle = instanceHandle
        if (handle == 0L) return
        VineRuntime.stopRendering(handle)
        VineRuntime.detachSurface(handle)
    }

    // 切换到悬浮窗运行前先释放当前页面持有的 Surface，避免两个 Surface 同时抢占渲染循环
    fun detachSurfaceForFloating() {
        onSurfaceDestroyed()
        instanceHandle = 0L
    }

    fun sendTouch(action: Int, x: Float, y: Float) {
        val id = instanceId ?: return
        vmManager.sendTouch(id, action, x, y)
    }

    fun sendBack() = sendAndroidKey(KeyEvent.KEYCODE_BACK)

    fun sendHome() = sendAndroidKey(KeyEvent.KEYCODE_HOME)

    fun sendRecents() = sendAndroidKey(KeyEvent.KEYCODE_APP_SWITCH)

    private fun sendAndroidKey(keycode: Int) {
        val id = instanceId ?: return
        vmManager.sendKey(id, keycode, true)
        vmManager.sendKey(id, keycode, false)
    }

    companion object {
        private const val DISPLAY_RETRY_MS = 500L
        private const val DISPLAY_ATTACH_TIMEOUT_MS = 30_000L
    }
}
