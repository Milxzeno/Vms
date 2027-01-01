package com.localvm.app.core.storage

import com.localvm.app.core.model.LocalVmErrorCode
import com.localvm.app.core.model.SnapshotKind
import com.localvm.app.core.model.VmLifecycleState
import com.localvm.app.core.model.VmmBackendType
import com.localvm.app.data.db.SnapshotDao
import com.localvm.app.data.db.SnapshotEntity
import com.localvm.app.data.db.VMEventDao
import com.localvm.app.data.db.VMEventEntity
import com.localvm.app.data.db.VirtualMachineDao
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import java.util.UUID

/**
 * Backend-aware Snapshot Manager (Phase 7).
 * Enforces honest distinction between Disk-Only, Consistent VM State, and Full Memory snapshots.
 */
class SnapshotManager(
    private val storageManager: StorageManager,
    private val vmDao: VirtualMachineDao,
    private val snapshotDao: SnapshotDao,
    private val eventDao: VMEventDao
) {
    fun supportedKindForBackend(backend: VmmBackendType): SnapshotKind? = when (backend) {
        VmmBackendType.KVM_QEMU,
        VmmBackendType.QEMU_TCG_FALLBACK -> SnapshotKind.DISK_ONLY // Disk-only overlay snapshot via file copy; full QMP savevm requires qcow2 base
        VmmBackendType.KVM_CROSVM -> SnapshotKind.DISK_ONLY
        VmmBackendType.NONE -> null
    }

    suspend fun createSnapshot(
        vmId: String,
        name: String,
        requestedKind: SnapshotKind
    ): Result<SnapshotEntity> = withContext(Dispatchers.IO) {
        val record = vmDao.getVmWithConfig(vmId)
            ?: return@withContext Result.failure(IllegalArgumentException("VM $vmId not found"))
        val vm = record.vm

        if (vm.status == VmLifecycleState.RUNNING.name) {
            return@withContext Result.failure(
                IllegalStateException("Stop or pause ${vm.displayName} before taking a consistent disk snapshot.")
            )
        }

        val backend = runCatching { VmmBackendType.valueOf(vm.backendType) }.getOrDefault(VmmBackendType.NONE)
        val supported = supportedKindForBackend(backend)
        if (supported == null || (requestedKind == SnapshotKind.FULL_MEMORY_AND_DEVICE_STATE && supported != SnapshotKind.FULL_MEMORY_AND_DEVICE_STATE)) {
            return@withContext Result.failure(
                IllegalStateException(
                    "${LocalVmErrorCode.SNAPSHOT_UNSUPPORTED}: Backend $backend supports $supported snapshots only, not $requestedKind."
                )
            )
        }

        val overlayFile = File(vm.overlayDiskPath)
        if (!overlayFile.exists()) {
            return@withContext Result.failure(IllegalStateException("VM userdata overlay does not exist on disk."))
        }

        val snapId = "snap_${UUID.randomUUID().toString().take(8)}"
        val snapsDir = File(storageManager.prepareVmWorkspace(vmId), "snapshots")
        val snapFile = File(snapsDir, "$snapId.img")
        overlayFile.copyTo(snapFile, overwrite = true)
        snapFile.setReadOnly()

        val sha256 = storageManager.computeFileSha256(snapFile)
        val entity = SnapshotEntity(
            id = snapId,
            vmId = vmId,
            name = name.trim().ifEmpty { "Snapshot $snapId" },
            snapshotKind = supported.name,
            backendType = vm.backendType,
            snapshotFilePath = snapFile.absolutePath,
            parentSnapshotId = null,
            sha256Checksum = sha256,
            sizeBytes = snapFile.length(),
            isIntegrityVerified = true,
            createdAtEpochMs = System.currentTimeMillis()
        )
        snapshotDao.upsert(entity)
        logEvent(vmId, "SNAPSHOT_CREATED", "Created ${supported.name} snapshot '${entity.name}'", "sha256=${sha256.take(16)}")
        Result.success(entity)
    }

    suspend fun verifySnapshotIntegrity(snapshot: SnapshotEntity): Boolean = withContext(Dispatchers.IO) {
        val file = File(snapshot.snapshotFilePath)
        val valid = storageManager.verifyFileSha256(file, snapshot.sha256Checksum)
        if (valid != snapshot.isIntegrityVerified) {
            snapshotDao.upsert(snapshot.copy(isIntegrityVerified = valid))
        }
        valid
    }

    suspend fun restoreSnapshot(snapshot: SnapshotEntity): Result<Unit> = withContext(Dispatchers.IO) {
        val record = vmDao.getVmWithConfig(snapshot.vmId)
            ?: return@withContext Result.failure(IllegalArgumentException("Parent VM ${snapshot.vmId} not found"))
        if (record.vm.status == VmLifecycleState.RUNNING.name) {
            return@withContext Result.failure(IllegalStateException("Stop VM before restoring snapshot."))
        }

        val snapFile = File(snapshot.snapshotFilePath)
        if (!storageManager.verifyFileSha256(snapFile, snapshot.sha256Checksum)) {
            return@withContext Result.failure(IllegalStateException("Snapshot integrity check (SHA-256) failed."))
        }

        val overlayFile = File(record.vm.overlayDiskPath)
        snapFile.copyTo(overlayFile, overwrite = true)
        logEvent(snapshot.vmId, "SNAPSHOT_RESTORED", "Restored snapshot '${snapshot.name}'", "id=${snapshot.id}")
        Result.success(Unit)
    }

    suspend fun deleteSnapshot(snapshot: SnapshotEntity): Result<Unit> = withContext(Dispatchers.IO) {
        runCatching {
            File(snapshot.snapshotFilePath).delete()
            snapshotDao.delete(snapshot.id)
            logEvent(snapshot.vmId, "SNAPSHOT_DELETED", "Deleted snapshot '${snapshot.name}'", "id=${snapshot.id}")
        }
    }

    private suspend fun logEvent(vmId: String, type: String, summary: String, detail: String) {
        eventDao.insertEvent(
            VMEventEntity(
                vmId = vmId,
                eventType = type,
                severity = "INFO",
                errorCode = null,
                summary = summary,
                detail = detail,
                createdAtEpochMs = System.currentTimeMillis()
            )
        )
    }
}
