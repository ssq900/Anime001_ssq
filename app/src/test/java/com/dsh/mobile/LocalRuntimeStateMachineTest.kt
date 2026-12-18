package com.dsh.mobile

import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Test

class LocalRuntimeStateMachineTest {
    private fun installed(): LocalRuntimeState {
        var state: LocalRuntimeState = LocalRuntimeState.NotInstalled
        state = LocalRuntimeStateMachine.reduce(state, LocalRuntimeEvent.InstallRequested)
        state = LocalRuntimeStateMachine.reduce(state, LocalRuntimeEvent.DownloadProgress(100))
        state = LocalRuntimeStateMachine.reduce(state, LocalRuntimeEvent.DownloadCompleted)
        state = LocalRuntimeStateMachine.reduce(state, LocalRuntimeEvent.VerificationPassed)
        return LocalRuntimeStateMachine.reduce(
            state, LocalRuntimeEvent.ExtractionCompleted("1.0.0", "arm64-v8a")
        )
    }

    @Test fun installAndStartFollowVerifiedLifecycle() {
        val starting = LocalRuntimeStateMachine.reduce(installed(), LocalRuntimeEvent.StartRequested)
        assertEquals(
            LocalRuntimeState.Running(123, 43127, "1.0.0", "arm64-v8a"),
            LocalRuntimeStateMachine.reduce(starting, LocalRuntimeEvent.ProcessStarted(123, 43127))
        )
    }

    @Test fun stopReturnsToReadyWithoutDeletingRuntime() {
        val running = LocalRuntimeStateMachine.reduce(
            LocalRuntimeStateMachine.reduce(installed(), LocalRuntimeEvent.StartRequested),
            LocalRuntimeEvent.ProcessStarted(123, 43127)
        )
        val stopping = LocalRuntimeStateMachine.reduce(running, LocalRuntimeEvent.StopRequested)
        assertEquals(
            LocalRuntimeState.Ready("1.0.0", "arm64-v8a"),
            LocalRuntimeStateMachine.reduce(stopping, LocalRuntimeEvent.ProcessStopped)
        )
    }

    @Test fun verificationCannotStartBeforeCompleteDownload() {
        val downloading = LocalRuntimeStateMachine.reduce(
            LocalRuntimeState.NotInstalled, LocalRuntimeEvent.InstallRequested
        )
        assertThrows(IllegalArgumentException::class.java) {
            LocalRuntimeStateMachine.reduce(downloading, LocalRuntimeEvent.DownloadCompleted)
        }
    }

    @Test fun progressCannotMoveBackwardsOrExceedRange() {
        val downloading = LocalRuntimeStateMachine.reduce(
            LocalRuntimeState.NotInstalled, LocalRuntimeEvent.InstallRequested
        )
        val halfway = LocalRuntimeStateMachine.reduce(downloading, LocalRuntimeEvent.DownloadProgress(50))
        assertThrows(IllegalArgumentException::class.java) {
            LocalRuntimeStateMachine.reduce(halfway, LocalRuntimeEvent.DownloadProgress(49))
        }
        assertThrows(IllegalArgumentException::class.java) {
            LocalRuntimeStateMachine.reduce(downloading, LocalRuntimeEvent.DownloadProgress(101))
        }
    }

    @Test fun processMustReportValidPidAndPort() {
        val starting = LocalRuntimeStateMachine.reduce(installed(), LocalRuntimeEvent.StartRequested)
        assertThrows(IllegalArgumentException::class.java) {
            LocalRuntimeStateMachine.reduce(starting, LocalRuntimeEvent.ProcessStarted(0, 43127))
        }
        assertThrows(IllegalArgumentException::class.java) {
            LocalRuntimeStateMachine.reduce(starting, LocalRuntimeEvent.ProcessStarted(123, 65536))
        }
    }

    @Test fun runningRuntimeCannotBeResetWithoutStopping() {
        val running = LocalRuntimeStateMachine.reduce(
            LocalRuntimeStateMachine.reduce(installed(), LocalRuntimeEvent.StartRequested),
            LocalRuntimeEvent.ProcessStarted(123, 43127)
        )
        assertThrows(IllegalArgumentException::class.java) {
            LocalRuntimeStateMachine.reduce(running, LocalRuntimeEvent.ResetRequested)
        }
    }
}
