package com.hexadecinull.vineos.ui.viewmodel

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.hexadecinull.vineos.data.models.AdbConfig
import com.hexadecinull.vineos.data.models.VMInstance
import com.hexadecinull.vineos.data.repository.InstanceFeatureRepository
import com.hexadecinull.vineos.data.repository.InstanceRepository
import dagger.hilt.android.lifecycle.HiltViewModel
import java.net.Inet4Address
import java.net.InetSocketAddress
import java.net.NetworkInterface
import java.net.Socket
import javax.inject.Inject
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

data class AdbDebugUiState(
    val instance: VMInstance? = null,
    val config: AdbConfig = AdbConfig(),
    val localIp: String = "127.0.0.1",
    val probeResult: String? = null,
    val message: String? = null,
)

@OptIn(ExperimentalCoroutinesApi::class)
@HiltViewModel
class AdbDebugViewModel @Inject constructor(
    private val instanceRepo: InstanceRepository,
    private val featureRepo: InstanceFeatureRepository,
) : ViewModel() {
    private val instanceIdFlow = MutableStateFlow("")
    private val probeFlow = MutableStateFlow<String?>(null)
    private val messageFlow = MutableStateFlow<String?>(null)
    private val ipFlow = MutableStateFlow("127.0.0.1")

    val uiState: StateFlow<AdbDebugUiState> = instanceIdFlow.flatMapLatest { id ->
        if (id.isBlank()) {
            flowOf(AdbDebugUiState())
        } else {
            combine(instanceRepo.observeAll(), featureRepo.adbConfig(id), ipFlow, probeFlow, messageFlow) { all, config, ip, probe, msg ->
                AdbDebugUiState(
                    instance = all.find { it.id == id },
                    config = config,
                    localIp = ip,
                    probeResult = probe,
                    message = msg,
                )
            }
        }
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), AdbDebugUiState())

    fun load(id: String) {
        instanceIdFlow.value = id
        viewModelScope.launch {
            ipFlow.value = withContext(Dispatchers.IO) { resolveLocalIp() }
        }
    }

    fun clearMessage() {
        messageFlow.value = null
    }

    fun setEnabled(enabled: Boolean) {
        val id = instanceIdFlow.value
        if (id.isBlank()) return
        viewModelScope.launch {
            val current = featureRepo.adbConfig(id).first()
            featureRepo.setAdbConfig(id, current.copy(enabled = enabled))
            messageFlow.value = if (enabled) "已启用网络 ADB 配置" else "已关闭网络 ADB 配置"
        }
    }

    fun setPort(text: String) {
        val id = instanceIdFlow.value
        if (id.isBlank()) return
        val port = text.filter { it.isDigit() }.take(5).toIntOrNull()
        if (port == null || port !in 1024..65535) {
            messageFlow.value = "端口需在 1024–65535 之间"
            return
        }
        viewModelScope.launch {
            val current = featureRepo.adbConfig(id).first()
            featureRepo.setAdbConfig(id, current.copy(port = port))
            probeFlow.value = null
            messageFlow.value = "已保存 ADB 端口：$port"
        }
    }

    fun probePort() {
        val id = instanceIdFlow.value
        if (id.isBlank()) return
        viewModelScope.launch {
            val config = featureRepo.adbConfig(id).first()
            probeFlow.value = "正在检测 127.0.0.1:${config.port}…"
            val reachable = withContext(Dispatchers.IO) {
                runCatching {
                    Socket().use { socket ->
                        socket.connect(InetSocketAddress("127.0.0.1", config.port), PROBE_TIMEOUT_MS)
                        true
                    }
                }.getOrDefault(false)
            }
            probeFlow.value = if (reachable) {
                "127.0.0.1:${config.port} 已监听，可执行 adb connect"
            } else {
                "127.0.0.1:${config.port} 未监听（请确认 Guest 内 adbd 已启动）"
            }
        }
    }

    private fun resolveLocalIp(): String = runCatching {
        NetworkInterface.getNetworkInterfaces().toList()
            .flatMap { it.inetAddresses.toList() }
            .filter { !it.isLoopbackAddress && it is Inet4Address }
            .mapNotNull { it.hostAddress }
            .firstOrNull()
    }.getOrNull() ?: "127.0.0.1"

    companion object {
        private const val PROBE_TIMEOUT_MS = 800
    }
}
