package com.localvm.app.core.model

import kotlinx.serialization.Serializable

/**
 * Complete VM lifecycle state machine (Section 5).
 */
enum class VmLifecycleState {
    CREATED,
    CONFIGURED,
    STARTING,
    RUNNING,
    PAUSED,
    STOPPING,
    STOPPED,
    DELETED,
    ERROR,
    RECOVERY
}

enum class VmmBackendType {
    KVM_CROSVM,
    KVM_QEMU,
    QEMU_TCG_FALLBACK,
    NONE
}

enum class CompatibilityStatus {
    SUPPORTED,
    UNSUPPORTED,
    PARTIALLY_SUPPORTED,
    REQUIRES_CONFIGURATION,
    UNKNOWN
}

enum class SnapshotKind {
    DISK_ONLY,
    CONSISTENT_VM_STATE,
    FULL_MEMORY_AND_DEVICE_STATE
}

enum class NetworkIsolationMode {
    ISOLATED_NAT,
    HOST_ONLY_RESTRICTED,
    AIRGAPPED
}

/**
 * Structured error codes (Section 13).
 */
enum class LocalVmErrorCode {
    ROOT_PERMISSION_DENIED,
    ROOT_COMMAND_REJECTED,
    KVM_UNAVAILABLE,
    HARDWARE_VIRTUALIZATION_UNSUPPORTED,
    GUEST_IMAGE_INVALID,
    INSUFFICIENT_RAM,
    INSUFFICIENT_STORAGE,
    THERMAL_THROTTLING_BLOCK,
    VM_BOOT_FAILED,
    VM_PROCESS_CRASHED,
    DISPLAY_UNAVAILABLE,
    NETWORK_INITIALIZATION_FAILED,
    SNAPSHOT_UNSUPPORTED
}

data class LocalVmError(
    val code: LocalVmErrorCode,
    val message: String,
    val technicalDetail: String,
    val recoveryGuidance: String
)

@Serializable
data class VmConfigModel(
    val id: String,
    val name: String,
    val architecture: String = "arm64",
    val androidVersion: String = "AOSP 14",
    val cpuCores: Int,
    val ramMb: Int,
    val storageGb: Int,
    val displayWidth: Int,
    val displayHeight: Int,
    val displayDpi: Int = 320,
    val bootImageId: String,
    val userdataOverlayPath: String,
    val networkMode: NetworkIsolationMode = NetworkIsolationMode.ISOLATED_NAT,
    val preferredBackend: VmmBackendType = VmmBackendType.KVM_CROSVM,
    val status: VmLifecycleState = VmLifecycleState.CONFIGURED
)

data class CompatibilityCheckItem(
    val id: String,
    val title: String,
    val status: CompatibilityStatus,
    val observedValue: String,
    val detail: String,
    val remediation: String? = null
)

data class CompatibilityReport(
    val generatedAtEpochMs: Long,
    val overallStatus: CompatibilityStatus,
    val selectedBackend: VmmBackendType,
    val canCreateHardwareVm: Boolean,
    val canRunSoftwareFallback: Boolean,
    val cpuArchitecture: String,
    val isArm64: Boolean,
    val hasRootAccess: Boolean,
    val el2Status: String,
    val kvmDevicePresent: Boolean,
    val kvmApiVersion: Int?,
    val totalRamMb: Long,
    val availableRamMb: Long,
    val availableStorageGb: Double,
    val checks: List<CompatibilityCheckItem>
)

data class HostTelemetrySnapshot(
    val timestampEpochMs: Long,
    val cpuUtilizationPercent: Float?,
    val totalRamMb: Long,
    val availableRamMb: Long,
    val freeStorageGb: Double,
    val totalStorageGb: Double,
    val thermalCelsius: Float?,
    val thermalStatusLabel: String,
    val activeVmProcessCount: Int
)
