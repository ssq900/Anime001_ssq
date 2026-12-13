package com.dsh.mobile

import org.junit.Assert.*
import org.junit.Test

class HostCompatibilityTest {
    @Test fun androidSevenKeepsRemoteButNotLocalRuntime() {
        val capabilities = HostCompatibility.capabilities(25)
        assertFalse(capabilities.localRuntimeSupported)
        assertTrue(HostCompatibility.validateMode(HostMode.REMOTE, capabilities))
        assertFalse(HostCompatibility.validateMode(HostMode.LOCAL, capabilities))
        assertFalse(HostCompatibility.validateMode(HostMode.HYBRID, capabilities))
    }

    @Test fun androidEightAndNewerCanOfferLocalMode() {
        val capabilities = HostCompatibility.capabilities(26)
        assertTrue(HostCompatibility.validateMode(HostMode.LOCAL, capabilities))
        assertTrue(HostCompatibility.validateMode(HostMode.HYBRID, capabilities))
    }
}
