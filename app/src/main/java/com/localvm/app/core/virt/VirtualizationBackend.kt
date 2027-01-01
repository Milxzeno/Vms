package com.localvm.app.core.virt

import com.localvm.app.core.model.LocalVmError
import com.localvm.app.core.model.SnapshotKind
import com.localvm.app.core.model.VmConfigModel
import com.localvm.app.core.model.VmmBackendType

data class BackendCapabilities(
    val backendType: VmmBackendType,
    val supportsHardwareKvm: Boolean,
    val supportsCopyOnWriteDisk: Boolean,
    val supportedSnapshotKind: SnapshotKind?,
    val supportsVirtioGpu: Boolean,
    val supportsPauseResume: Boolean
)

data class VmProcessHandle(
    val vmId: String,
    val pid: Int,
    val backendType: VmmBackendType,
    val controlSocketPath: String,
    val consoleLogPath: String = "",
    val vncLoopbackPort: Int? = null
)

sealed interface VmmLaunchOutcome {
    data class Started(val handle: VmProcessHandle) : VmmLaunchOutcome
    data class Failed(val error: LocalVmError) : VmmLaunchOutcome
}

/**
 * Abstraction interface for Virtualization Backends.
 * Backends are NOT assumed interchangeable — each declares explicit supported capabilities.
 */
interface VirtualizationBackend {
    val capabilities: BackendCapabilities
    fun isAvailableOnHost(): Boolean
    suspend fun startVm(config: VmConfigModel, kernelPath: String, systemImgPath: String): VmmLaunchOutcome
    suspend fun stopVm(handle: VmProcessHandle): Result<Unit>
    suspend fun pauseVm(handle: VmProcessHandle): Result<Unit>
    suspend fun resumeVm(handle: VmProcessHandle): Result<Unit>
    suspend fun isProcessAlive(pid: Int): Boolean
}
