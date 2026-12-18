package com.dsh.mobile

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger

class RuntimeLifecycleSupervisorTest {
    private class FakeProcess : ManagedRuntimeProcess {
        @Volatile var alive = true
        override val isAlive: Boolean get() = alive
        override fun close() { alive = false }
    }

    @Test
    fun restartsUnexpectedExitWithFreshProcess() {
        val launches = AtomicInteger()
        val processes = CopyOnWriteArrayList<FakeProcess>()
        val states = CopyOnWriteArrayList<RuntimeLifecycleState>()
        val supervisor = RuntimeLifecycleSupervisor(
            processFactory = {
                launches.incrementAndGet()
                FakeProcess().also(processes::add)
            },
            onStateChanged = { state, _ -> states += state },
            healthIntervalMillis = 250,
            maxRestartAttempts = 1
        )
        try {
            supervisor.start()
            assertEquals(RuntimeLifecycleState.RUNNING, supervisor.currentState())
            processes.first().alive = false
            val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(5)
            while (launches.get() < 2 && System.nanoTime() < deadline) Thread.sleep(25)
            assertEquals(2, launches.get())
            assertEquals(RuntimeLifecycleState.RUNNING, supervisor.currentState())
            assertTrue(states.contains(RuntimeLifecycleState.RESTARTING))
        } finally {
            supervisor.close()
        }
    }

    @Test
    fun explicitStopDoesNotRestartProcess() {
        val launches = AtomicInteger()
        val supervisor = RuntimeLifecycleSupervisor(
            processFactory = {
                launches.incrementAndGet()
                FakeProcess()
            },
            healthIntervalMillis = 250,
            maxRestartAttempts = 3
        )
        supervisor.start()
        supervisor.stop()
        Thread.sleep(600)
        assertEquals(1, launches.get())
        assertEquals(RuntimeLifecycleState.STOPPED, supervisor.currentState())
        supervisor.close()
    }

    @Test
    fun closedSupervisorCannotBeStartedAgain() {
        val launches = AtomicInteger()
        val supervisor = RuntimeLifecycleSupervisor(
            processFactory = {
                launches.incrementAndGet()
                FakeProcess()
            },
            healthIntervalMillis = 250
        )
        supervisor.start()
        supervisor.close()
        try {
            supervisor.start()
            throw AssertionError("closed supervisor unexpectedly restarted")
        } catch (expected: IllegalStateException) {
            assertEquals(1, launches.get())
        }
    }

    @Test
    fun exhaustedRestartBudgetTransitionsToFailed() {
        val process = FakeProcess()
        val supervisor = RuntimeLifecycleSupervisor(
            processFactory = { process },
            healthIntervalMillis = 250,
            maxRestartAttempts = 0
        )
        try {
            supervisor.start()
            process.alive = false
            val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(3)
            while (supervisor.currentState() != RuntimeLifecycleState.FAILED && System.nanoTime() < deadline) {
                Thread.sleep(25)
            }
            assertEquals(RuntimeLifecycleState.FAILED, supervisor.currentState())
        } finally {
            supervisor.close()
        }
    }
}
