package com.dsh.mobile

import org.junit.Assert.*
import org.junit.Test

class ExecutionHostRegistryTest {
    @Test fun api25IsRemoteOnly() {
        assertFalse(HostCompatibility.supportsLocal(25, "arm64-v8a"))
        assertEquals(setOf(HostMode.REMOTE), HostCompatibility.supportedModes(25, "arm64-v8a"))
        val registry = ExecutionHostRegistry(25, "arm64-v8a")
        try {
            registry.add(ExecutionHost.Local(runtimeVersion = "1.0.0", abi = "arm64-v8a"))
            fail("API 25 must reject local runtime")
        } catch (_: IllegalArgumentException) { }
        registry.add(ExecutionHost.Remote("remote-1", "Workstation", "https://example.com", "credential-1"))
        registry.requireMode(HostMode.REMOTE)
    }

    @Test fun hybridRequiresBothHostsAndNeverImplicitlySwitches() {
        val registry = ExecutionHostRegistry(34, "arm64-v8a")
        val local = ExecutionHost.Local(runtimeVersion = "1.0.0", abi = "arm64-v8a")
        registry.add(local)
        try {
            registry.requireMode(HostMode.HYBRID)
            fail("Hybrid requires a remote host too")
        } catch (_: IllegalArgumentException) { }
        val remote = ExecutionHost.Remote("remote-1", "Server", "https://example.com", "credential-1")
        registry.add(remote)
        registry.requireMode(HostMode.HYBRID)
        assertEquals(local, registry.select("local"))
        registry.remove("local")
        assertEquals(remote, registry.active())
    }

    @Test fun remoteEndpointMustBeHttpsAndCannotContainCredentials() {
        try {
            ExecutionHost.Remote("bad", "Bad", "http://example.com", "credential")
            fail("HTTP must be rejected")
        } catch (_: IllegalArgumentException) { }
        try {
            ExecutionHost.Remote("bad", "Bad", "https://user:pass@example.com", "credential")
            fail("Inline credentials must be rejected")
        } catch (_: IllegalArgumentException) { }
    }
}
