package com.localvm.app.core.vm

import com.localvm.app.core.compat.HardwareCompatibilityChecker
import com.localvm.app.core.model.LocalVmError
import com.localvm.app.core.model.LocalVmErrorCode
import com.localvm.app.core.model.NetworkIsolationMode
import com.localvm.app.core.model.VmConfigModel
import com.localvm.app.core.model.VmLifecycleState
import com.localvm.app.core.model.VmmBackendType
import com.localvm.app.core.storage.StorageManager
import com.localvm.app.core.virt.CrosvmBackend
import com.localvm.app.core.virt.NativeVirtBridge
import com.localvm.app.core.virt.QemuBackend
import com.localvm.app.core.virt.VirtualizationBackend
import com.localvm.app.core.virt.VmProcessHandle
import com.localvm.app.core.virt.VmmLaunchOutcome
import com.localvm.app.data.db.GuestImageDao
import com.localvm.app.data.db.VMConfigurationEntity
import com.localvm.app.data.db.VMEventDao
import com.localvm.app.data.db.VMEventEntity
import com.localvm.app.data.db.VMResourceDao
import com.localvm.app.data.db.VMResourceEntity
import com.localvm.app.data.db.VirtualMachineDao
import com.localvm.app.data.db.VirtualMachineEntity
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.io.File
import java.util.UUID

/**
 * Coordinates full VM lifecycle (Phases 3–7):
 * - Multi-instance creation with sparse CoW userdata overlay & GuestImage SHA-256 verification
 * - Clone, Pause/Resume, Stop, Crash Watchdog + Recovery
 * - Per-VM live RSS & Disk telemetry stored in VMResourceEntity
 */
class VmManager(
    private val vmDao: VirtualMachineDao,
    private val imageDao: GuestImageDao,
    private val resourceDao: VMResourceDao,
    private val eventDao: VMEventDao,
    private val storageManager: StorageManager,
    private val resourceScheduler: ResourceScheduler,
    private val compatibilityChecker: HardwareCompatibilityChecker,
    private val nativeBridge: NativeVirtBridge,
    private val crosvmBackend: CrosvmBackend,
    private val qemuBackend: QemuBackend
) {
    private val mutex = Mutex()
    private val activeHandles = mutableMapOf<String, VmProcessHandle>()

    fun getActiveHandle(vmId: String): VmProcessHandle? = activeHandles[vmId]

    suspend fun createVmConfiguration(
        name: String,
        guestImageId: String,
        androidVersion: String,
        kernelPath: String,
        systemImagePath: String,
        cpuCores: Int,
        ramMb: Int,
        storageGb: Int,
        displayWidth: Int,
        displayHeight: Int,
        networkMode: NetworkIsolationMode = NetworkIsolationMode.ISOLATED_NAT
    ): Result<String> = mutex.withLock {
        val resourceError = resourceScheduler.validateAllocationForCreation(cpuCores, ramMb, storageGb)
        if (resourceError != null) {
            logEvent(null, "VM_CREATE_REJECTED", "WARN", resourceError.code.name, resourceError.message, resourceError.technicalDetail)
            return Result.failure(IllegalStateException("${resourceError.code}: ${resourceError.message}"))
        }

        val vmId = "vm_${UUID.randomUUID().toString().take(8)}"
        val overlayFile = storageManager.provisionSparseUserdataDisk(vmId, storageGb).getOrElse {
            return Result.failure(it)
        }
        val now = System.currentTimeMillis()

        val vmEntity = VirtualMachineEntity(
            id = vmId,
            displayName = name.trim(),
            architecture = "arm64",
            androidVersion = androidVersion,
            guestImageId = guestImageId,
            bootImagePath = kernelPath,
            userdataImagePath = systemImagePath,
            overlayDiskPath = overlayFile.absolutePath,
            status = VmLifecycleState.CONFIGURED.name,
            backendType = if (qemuBackend.isAvailableOnHost()) qemuBackend.capabilities.backendType.name else VmmBackendType.KVM_CROSVM.name,
            lastErrorCode = null,
            lastErrorMessage = null,
            createdAtEpochMs = now,
            lastStartedAtEpochMs = null,
            updatedAtEpochMs = now
        )

        val configEntity = VMConfigurationEntity(
            vmId = vmId,
            cpuCores = cpuCores,
            ramMb = ramMb,
            storageGb = storageGb,
            displayWidth = displayWidth,
            displayHeight = displayHeight,
            displayDpi = 320,
            hardwareAccelerationEnabled = true,
            networkMode = networkMode.name,
            configVersion = 1,
            updatedAtEpochMs = now
        )

        vmDao.upsertVm(vmEntity)
        vmDao.upsertConfig(configEntity)
        logEvent(vmId, "VM_CONFIGURED", "INFO", null, "Configured VM '$name'", "vCPU=$cpuCores, RAM=${ramMb}MB, Disk=${storageGb}GB")
        Result.success(vmId)
    }

    suspend fun cloneVmConfiguration(sourceVmId: String, newName: String): Result<String> = mutex.withLock {
        val source = vmDao.getVmWithConfig(sourceVmId)
            ?: return Result.failure(IllegalArgumentException("Source VM $sourceVmId not found"))
        val srcConfig = source.config
            ?: return Result.failure(IllegalStateException("Missing configuration for $sourceVmId"))

        if (source.vm.status == VmLifecycleState.RUNNING.name) {
            return Result.failure(IllegalStateException("Stop ${source.vm.displayName} before cloning its userdata disk."))
        }

        val resourceError = resourceScheduler.validateAllocationForCreation(
            srcConfig.cpuCores,
            srcConfig.ramMb,
            srcConfig.storageGb
        )
        if (resourceError != null) {
            return Result.failure(IllegalStateException("${resourceError.code}: ${resourceError.message}"))
        }

        val newId = "vm_${UUID.randomUUID().toString().take(8)}"
        val newOverlay = storageManager.cloneUserdataDisk(sourceVmId, newId).getOrElse {
            return Result.failure(it)
        }
        val now = System.currentTimeMillis()

        vmDao.upsertVm(
            source.vm.copy(
                id = newId,
                displayName = newName.trim().ifEmpty { "${source.vm.displayName} Clone" },
                overlayDiskPath = newOverlay.absolutePath,
                status = VmLifecycleState.CONFIGURED.name,
                lastErrorCode = null,
                lastErrorMessage = null,
                createdAtEpochMs = now,
                lastStartedAtEpochMs = null,
                updatedAtEpochMs = now
            )
        )
        vmDao.upsertConfig(
            srcConfig.copy(
                vmId = newId,
                updatedAtEpochMs = now
            )
        )
        logEvent(newId, "VM_CLONED", "INFO", null, "Cloned from ${source.vm.displayName}", "source=$sourceVmId")
        Result.success(newId)
    }

    suspend fun startVm(vmId: String): Result<Unit> = mutex.withLock {
        val record = vmDao.getVmWithConfig(vmId)
            ?: return Result.failure(IllegalArgumentException("VM $vmId not found"))
        val config = record.config
            ?: return Result.failure(IllegalStateException("Missing VMConfigurationEntity for $vmId"))

        val guestImage = imageDao.getById(record.vm.guestImageId)
        if (guestImage != null) {
            val integrity = storageManager.verifyGuestImageIntegrity(guestImage)
            if (!integrity.kernelExists || !integrity.systemExists || !integrity.sha256Matches) {
                val msg = "Guest image failed integrity verification (SHA-256 mismatch or missing artifact)."
                vmDao.updateLifecycleStatus(vmId, VmLifecycleState.ERROR.name, LocalVmErrorCode.GUEST_IMAGE_INVALID.name, msg, System.currentTimeMillis())
                logEvent(vmId, "VM_IMAGE_INVALID", "ERROR", LocalVmErrorCode.GUEST_IMAGE_INVALID.name, msg, "image=${guestImage.id}")
                return Result.failure(IllegalStateException(msg))
            }
        }

        val compat = compatibilityChecker.runFullAssessment()
        if (!compat.canCreateHardwareVm && !compat.canRunSoftwareFallback) {
            val err = LocalVmError(
                code = LocalVmErrorCode.KVM_UNAVAILABLE,
                message = "Cannot start VM: neither KVM nor a provisioned VMM fallback is available on this device.",
                technicalDetail = "arch=${compat.cpuArchitecture}, root=${compat.hasRootAccess}, kvm=${compat.kvmDevicePresent}",
                recoveryGuidance = "Open Compatibility Report for detailed hardware diagnostics."
            )
            vmDao.updateLifecycleStatus(vmId, VmLifecycleState.ERROR.name, err.code.name, err.message, System.currentTimeMillis())
            logEvent(vmId, "VM_START_BLOCKED", "ERROR", err.code.name, err.message, err.technicalDetail)
            return Result.failure(IllegalStateException(err.message))
        }

        val netMode = runCatching { NetworkIsolationMode.valueOf(config.networkMode) }
            .getOrDefault(NetworkIsolationMode.ISOLATED_NAT)

        val vmConfig = VmConfigModel(
            id = vmId,
            name = record.vm.displayName,
            cpuCores = config.cpuCores,
            ramMb = config.ramMb,
            storageGb = config.storageGb,
            displayWidth = config.displayWidth,
            displayHeight = config.displayHeight,
            bootImageId = record.vm.guestImageId,
            userdataOverlayPath = record.vm.overlayDiskPath,
            networkMode = netMode
        )

        val startupError = resourceScheduler.validateStartupResources(vmConfig, runningVmCount = activeHandles.size)
        if (startupError != null) {
            logEvent(vmId, "VM_START_BLOCKED", "WARN", startupError.code.name, startupError.message, startupError.technicalDetail)
            return Result.failure(IllegalStateException(startupError.message))
        }

        // Prefer QEMU when display/networking transport is provisioned, or crosvm when KVM is active
        val backend: VirtualizationBackend = when {
            qemuBackend.isAvailableOnHost() -> qemuBackend
            crosvmBackend.isAvailableOnHost() -> crosvmBackend
            else -> {
                val msg = "No VMM binary (crosvm or qemu-system-aarch64) is provisioned."
                vmDao.updateLifecycleStatus(vmId, VmLifecycleState.ERROR.name, LocalVmErrorCode.VM_BOOT_FAILED.name, msg, System.currentTimeMillis())
                return Result.failure(IllegalStateException(msg))
            }
        }

        vmDao.updateLifecycleStatus(vmId, VmLifecycleState.STARTING.name, null, null, System.currentTimeMillis())

        val launch = backend.startVm(
            config = vmConfig,
            kernelPath = record.vm.bootImagePath,
            systemImgPath = record.vm.userdataImagePath
        )

        return when (launch) {
            is VmmLaunchOutcome.Started -> {
                activeHandles[vmId] = launch.handle
                val now = System.currentTimeMillis()
                vmDao.updateLifecycleStatus(vmId, VmLifecycleState.RUNNING.name, null, null, now)
                vmDao.markStarted(vmId, now)
                logEvent(vmId, "VM_STARTED", "INFO", null, "Started VM pid=${launch.handle.pid}", "backend=${launch.handle.backendType}")
                Result.success(Unit)
            }
            is VmmLaunchOutcome.Failed -> {
                vmDao.updateLifecycleStatus(vmId, VmLifecycleState.ERROR.name, launch.error.code.name, launch.error.message, System.currentTimeMillis())
                logEvent(vmId, "VM_BOOT_FAILED", "ERROR", launch.error.code.name, launch.error.message, launch.error.technicalDetail)
                Result.failure(IllegalStateException(launch.error.message))
            }
        }
    }

    suspend fun pauseVm(vmId: String): Result<Unit> = mutex.withLock {
        val handle = activeHandles[vmId]
            ?: return Result.failure(IllegalStateException("VM $vmId has no active process handle"))
        val backend = if (handle.backendType == VmmBackendType.KVM_CROSVM) crosvmBackend else qemuBackend
        backend.pauseVm(handle).onSuccess {
            vmDao.updateLifecycleStatus(vmId, VmLifecycleState.PAUSED.name, null, null, System.currentTimeMillis())
            logEvent(vmId, "VM_PAUSED", "INFO", null, "Paused VM pid=${handle.pid}", "")
        }
    }

    suspend fun resumeVm(vmId: String): Result<Unit> = mutex.withLock {
        val handle = activeHandles[vmId]
            ?: return Result.failure(IllegalStateException("VM $vmId has no active process handle"))
        val backend = if (handle.backendType == VmmBackendType.KVM_CROSVM) crosvmBackend else qemuBackend
        backend.resumeVm(handle).onSuccess {
            vmDao.updateLifecycleStatus(vmId, VmLifecycleState.RUNNING.name, null, null, System.currentTimeMillis())
            logEvent(vmId, "VM_RESUMED", "INFO", null, "Resumed VM pid=${handle.pid}", "")
        }
    }

    suspend fun stopVm(vmId: String): Result<Unit> = mutex.withLock {
        val handle = activeHandles[vmId]
        vmDao.updateLifecycleStatus(vmId, VmLifecycleState.STOPPING.name, null, null, System.currentTimeMillis())
        if (handle != null) {
            val backend = if (handle.backendType == VmmBackendType.KVM_CROSVM) crosvmBackend else qemuBackend
            backend.stopVm(handle)
            activeHandles.remove(vmId)
        }
        vmDao.updateLifecycleStatus(vmId, VmLifecycleState.STOPPED.name, null, null, System.currentTimeMillis())
        logEvent(vmId, "VM_STOPPED", "INFO", null, "Stopped VM $vmId", "")
        Result.success(Unit)
    }

    suspend fun recoverVm(vmId: String): Result<Unit> = mutex.withLock {
        val record = vmDao.getVmWithConfig(vmId)
            ?: return Result.failure(IllegalArgumentException("VM $vmId not found"))
        vmDao.updateLifecycleStatus(vmId, VmLifecycleState.RECOVERY.name, null, null, System.currentTimeMillis())

        activeHandles.remove(vmId)?.let { handle ->
            val backend = if (handle.backendType == VmmBackendType.KVM_CROSVM) crosvmBackend else qemuBackend
            if (nativeBridge.checkPidAlive(handle.pid)) {
                backend.stopVm(handle)
            }
        }

        val workspace = storageManager.prepareVmWorkspace(vmId)
        File(workspace, "vmm.pid").delete()
        File(workspace, "crosvm.sock").delete()
        File(workspace, "qmp.sock").delete()

        val overlay = File(record.vm.overlayDiskPath)
        if (!overlay.exists()) {
            val gb = record.config?.storageGb ?: 8
            storageManager.provisionSparseUserdataDisk(vmId, gb)
        }

        vmDao.updateLifecycleStatus(vmId, VmLifecycleState.STOPPED.name, null, null, System.currentTimeMillis())
        logEvent(vmId, "VM_RECOVERED", "INFO", null, "Recovered VM '${record.vm.displayName}'", "Cleaned stale sockets/PIDs")
        Result.success(Unit)
    }

    suspend fun sampleRunningVmsTelemetry(): Map<String, VMResourceEntity> = mutex.withLock {
        val now = System.currentTimeMillis()
        val sampled = mutableMapOf<String, VMResourceEntity>()
        val crashed = mutableListOf<String>()

        for ((vmId, handle) in activeHandles) {
            if (!nativeBridge.checkPidAlive(handle.pid)) {
                crashed += vmId
                continue
            }
            val rssKb = nativeBridge.readPidRssKb(handle.pid)
            val entity = VMResourceEntity(
                vmId = vmId,
                pid = handle.pid,
                cpuPercent = 0f,
                rssMemoryMb = if (rssKb > 0) rssKb / 1024L else 0L,
                diskUsedMb = storageManager.getVmDiskUsedMb(vmId),
                netRxBytes = 0L,
                netTxBytes = 0L,
                recordedAtEpochMs = now
            )
            resourceDao.insertSample(entity)
            sampled[vmId] = entity
        }

        for (vmId in crashed) {
            activeHandles.remove(vmId)
            val msg = "VMM process exited unexpectedly."
            vmDao.updateLifecycleStatus(vmId, VmLifecycleState.ERROR.name, LocalVmErrorCode.VM_PROCESS_CRASHED.name, msg, now)
            logEvent(vmId, "VM_PROCESS_CRASHED", "ERROR", LocalVmErrorCode.VM_PROCESS_CRASHED.name, msg, "Watchdog detected missing PID")
        }

        sampled
    }

    suspend fun deleteVm(vmId: String): Result<Unit> = mutex.withLock {
        activeHandles[vmId]?.let { handle ->
            val backend = if (handle.backendType == VmmBackendType.KVM_CROSVM) crosvmBackend else qemuBackend
            backend.stopVm(handle)
            activeHandles.remove(vmId)
        }
        storageManager.deleteVmWorkspace(vmId)
        vmDao.updateLifecycleStatus(vmId, VmLifecycleState.DELETED.name, null, null, System.currentTimeMillis())
        vmDao.hardDeleteVm(vmId)
        logEvent(vmId, "VM_DELETED", "INFO", null, "Deleted VM $vmId", "Isolated storage wiped")
        Result.success(Unit)
    }

    private suspend fun logEvent(
        vmId: String?,
        type: String,
        severity: String,
        errorCode: String?,
        summary: String,
        detail: String
    ) {
        eventDao.insertEvent(
            VMEventEntity(
                vmId = vmId,
                eventType = type,
                severity = severity,
                errorCode = errorCode,
                summary = summary,
                detail = detail,
                createdAtEpochMs = System.currentTimeMillis()
            )
        )
    }
}
