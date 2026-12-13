package com.dsh.mobile

/** Pure lifecycle model for the on-device DSH runtime. */
sealed class LocalRuntimeState {
    object NotInstalled : LocalRuntimeState()
    data class Downloading(val progressPercent: Int) : LocalRuntimeState()
    object Verifying : LocalRuntimeState()
    object Extracting : LocalRuntimeState()
    data class Ready(val version: String, val abi: String) : LocalRuntimeState()
    data class Starting(val version: String, val abi: String) : LocalRuntimeState()
    data class Running(val processId: Int, val loopbackPort: Int, val version: String, val abi: String) : LocalRuntimeState()
    data class Stopping(val version: String, val abi: String) : LocalRuntimeState()
    data class Failed(val stage: Stage, val code: String, val recoverable: Boolean) : LocalRuntimeState()
    enum class Stage { DOWNLOAD, VERIFY, EXTRACT, START, STOP, HEALTH_CHECK }
}

sealed class LocalRuntimeEvent {
    object InstallRequested : LocalRuntimeEvent()
    data class DownloadProgress(val percent: Int) : LocalRuntimeEvent()
    object DownloadCompleted : LocalRuntimeEvent()
    object VerificationPassed : LocalRuntimeEvent()
    data class ExtractionCompleted(val version: String, val abi: String) : LocalRuntimeEvent()
    object StartRequested : LocalRuntimeEvent()
    data class ProcessStarted(val pid: Int, val port: Int) : LocalRuntimeEvent()
    object StopRequested : LocalRuntimeEvent()
    object ProcessStopped : LocalRuntimeEvent()
    data class Failed(val stage: LocalRuntimeState.Stage, val code: String, val recoverable: Boolean) : LocalRuntimeEvent()
    object ResetRequested : LocalRuntimeEvent()
}

/** Illegal transitions fail loudly instead of faking runtime state. */
object LocalRuntimeStateMachine {
    fun reduce(current: LocalRuntimeState, event: LocalRuntimeEvent): LocalRuntimeState =
        when (event) {
            LocalRuntimeEvent.InstallRequested -> {
                require(current is LocalRuntimeState.NotInstalled || current is LocalRuntimeState.Failed)
                LocalRuntimeState.Downloading(0)
            }
            is LocalRuntimeEvent.DownloadProgress -> {
                require(current is LocalRuntimeState.Downloading)
                require(event.percent in 0..100)
                require(event.percent >= current.progressPercent)
                current.copy(progressPercent = event.percent)
            }
            LocalRuntimeEvent.DownloadCompleted -> {
                require(current is LocalRuntimeState.Downloading && current.progressPercent == 100)
                LocalRuntimeState.Verifying
            }
            LocalRuntimeEvent.VerificationPassed -> {
                require(current is LocalRuntimeState.Verifying)
                LocalRuntimeState.Extracting
            }
            is LocalRuntimeEvent.ExtractionCompleted -> {
                require(current is LocalRuntimeState.Extracting)
                require(event.version.isNotBlank() && event.abi.isNotBlank())
                LocalRuntimeState.Ready(event.version, event.abi)
            }
            LocalRuntimeEvent.StartRequested -> {
                require(current is LocalRuntimeState.Ready)
                LocalRuntimeState.Starting(current.version, current.abi)
            }
            is LocalRuntimeEvent.ProcessStarted -> {
                require(current is LocalRuntimeState.Starting)
                require(event.pid > 0 && event.port in 1..65535)
                LocalRuntimeState.Running(event.pid, event.port, current.version, current.abi)
            }
            LocalRuntimeEvent.StopRequested -> {
                require(current is LocalRuntimeState.Running)
                LocalRuntimeState.Stopping(current.version, current.abi)
            }
            LocalRuntimeEvent.ProcessStopped -> {
                require(current is LocalRuntimeState.Stopping)
                LocalRuntimeState.Ready(current.version, current.abi)
            }
            is LocalRuntimeEvent.Failed -> {
                require(event.code.isNotBlank())
                LocalRuntimeState.Failed(event.stage, event.code, event.recoverable)
            }
            LocalRuntimeEvent.ResetRequested -> {
                require(current !is LocalRuntimeState.Running && current !is LocalRuntimeState.Starting &&
                    current !is LocalRuntimeState.Stopping)
                LocalRuntimeState.NotInstalled
            }
        }
}
