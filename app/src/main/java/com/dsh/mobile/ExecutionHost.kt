package com.dsh.mobile

import android.os.Build
import java.net.URI

enum class HostMode { LOCAL, REMOTE, HYBRID }

sealed class ExecutionHost {
    abstract val id: String
    abstract val displayName: String

    data class Local(
        override val id: String = "local",
        override val displayName: String = "This device",
        val runtimeVersion: String,
        val abi: String
    ) : ExecutionHost()

    data class Remote(
        override val id: String,
        override val displayName: String,
        val endpoint: String,
        val credentialAlias: String
    ) : ExecutionHost() {
        init {
            val uri = URI(endpoint)
            require(uri.scheme.equals("https", true) && !uri.host.isNullOrBlank())
            require(uri.userInfo == null && uri.fragment == null)
            require(credentialAlias.isNotBlank())
        }
    }
}

/** API 25 remains a remote-only device; local PRoot is gated to API 26+. */
object HostCompatibility {
    fun supportsLocal(apiLevel: Int = Build.VERSION.SDK_INT, abi: String = Build.SUPPORTED_ABIS.firstOrNull().orEmpty()): Boolean =
        apiLevel >= 26 && (abi == "arm64-v8a" || abi == "x86_64")

    fun supportedModes(apiLevel: Int = Build.VERSION.SDK_INT, abi: String = Build.SUPPORTED_ABIS.firstOrNull().orEmpty()): Set<HostMode> =
        if (supportsLocal(apiLevel, abi)) setOf(HostMode.LOCAL, HostMode.REMOTE, HostMode.HYBRID)
        else setOf(HostMode.REMOTE)
}

/**
 * Keeps host identity explicit. A failed local host is never silently redirected to a
 * remote host because that could expose workspace contents or credentials unexpectedly.
 */
class ExecutionHostRegistry(\n    private val apiLevel: Int = Build.VERSION.SDK_INT,\n    private val abi: String = Build.SUPPORTED_ABIS.firstOrNull().orEmpty()\n) {
    private val hosts = LinkedHashMap<String, ExecutionHost>()
    private var activeHostId: String? = null

    @Synchronized fun add(host: ExecutionHost) {
        require(host.id.isNotBlank() && host.displayName.isNotBlank())
        if (host is ExecutionHost.Local) {
            require(HostCompatibility.supportsLocal(apiLevel, abi)) { "Local runtime is not supported on this device" }\n            require(host.abi == abi) { "Local runtime ABI does not match this device" }
        }
        hosts[host.id] = host
        if (activeHostId == null) activeHostId = host.id
    }

    @Synchronized fun remove(id: String) {
        hosts.remove(id)
        if (activeHostId == id) activeHostId = hosts.keys.firstOrNull()
    }

    @Synchronized fun select(id: String): ExecutionHost {
        val host = hosts[id] ?: throw IllegalArgumentException("Unknown execution host")
        activeHostId = id
        return host
    }

    @Synchronized fun active(): ExecutionHost? = activeHostId?.let { hosts[it] }

    @Synchronized fun all(): List<ExecutionHost> = hosts.values.toList()

    @Synchronized fun requireMode(mode: HostMode, apiLevel: Int = Build.VERSION.SDK_INT, abi: String = Build.SUPPORTED_ABIS.firstOrNull().orEmpty()) {
        require(mode in HostCompatibility.supportedModes(apiLevel, abi)) { "Execution mode is not supported on this device" }
        when (mode) {
            HostMode.LOCAL -> require(hosts.values.any { it is ExecutionHost.Local }) { "No local runtime is installed" }
            HostMode.REMOTE -> require(hosts.values.any { it is ExecutionHost.Remote }) { "No remote host is configured" }
            HostMode.HYBRID -> require(hosts.values.any { it is ExecutionHost.Local } && hosts.values.any { it is ExecutionHost.Remote }) {
                "Hybrid mode requires both local and remote hosts"
            }
        }
    }
}
