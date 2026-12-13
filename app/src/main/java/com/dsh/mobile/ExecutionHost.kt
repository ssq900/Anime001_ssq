package com.dsh.mobile

/**
 * Describes where work executes. UI and session layers should depend on this model,
 * not infer locality from a URL or a WebView instance.
 */
sealed class ExecutionHost {
    abstract val id: String
    abstract val displayName: String

    data class Local(
        override val id: String = "local",
        override val displayName: String = "本机"
    ) : ExecutionHost()

    data class Remote(
        override val id: String,
        override val displayName: String,
        val httpsEndpoint: String
    ) : ExecutionHost()
}

enum class HostMode { LOCAL, REMOTE, HYBRID }

data class HostCapabilities(
    val localRuntimeSupported: Boolean,
    val remoteWorkspaceSupported: Boolean = true
)

object HostCompatibility {
    /** Local PRoot runtime is an optional API 26+ capability; remote mode stays API 24+. */
    fun capabilities(sdkInt: Int): HostCapabilities =
        HostCapabilities(localRuntimeSupported = sdkInt >= 26)

    fun validateMode(mode: HostMode, capabilities: HostCapabilities): Boolean =
        when (mode) {
            HostMode.LOCAL -> capabilities.localRuntimeSupported
            HostMode.REMOTE -> capabilities.remoteWorkspaceSupported
            HostMode.HYBRID -> capabilities.localRuntimeSupported && capabilities.remoteWorkspaceSupported
        }
}
