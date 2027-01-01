package com.localvm.app.data.db

import androidx.room.Entity
import androidx.room.ForeignKey
import androidx.room.Index
import androidx.room.PrimaryKey

/**
 * 1. VirtualMachineEntity — Core registered VM instance metadata.
 */
@Entity(
    tableName = "virtual_machines",
    indices = [Index("status"), Index("guestImageId")]
)
data class VirtualMachineEntity(
    @PrimaryKey val id: String,
    val displayName: String,
    val architecture: String,
    val androidVersion: String,
    val guestImageId: String,
    val bootImagePath: String,
    val userdataImagePath: String,
    val overlayDiskPath: String,
    val status: String,
    val backendType: String,
    val lastErrorCode: String?,
    val lastErrorMessage: String?,
    val createdAtEpochMs: Long,
    val lastStartedAtEpochMs: Long?,
    val updatedAtEpochMs: Long
)

/**
 * 2. SnapshotEntity — Disk and/or VM state snapshot records.
 */
@Entity(
    tableName = "snapshots",
    foreignKeys = [
        ForeignKey(
            entity = VirtualMachineEntity::class,
            parentColumns = ["id"],
            childColumns = ["vmId"],
            onDelete = ForeignKey.CASCADE
        )
    ],
    indices = [Index("vmId")]
)
data class SnapshotEntity(
    @PrimaryKey val id: String,
    val vmId: String,
    val name: String,
    val snapshotKind: String,
    val backendType: String,
    val snapshotFilePath: String,
    val parentSnapshotId: String?,
    val sha256Checksum: String,
    val sizeBytes: Long,
    val isIntegrityVerified: Boolean,
    val createdAtEpochMs: Long
)

/**
 * 3. GuestImageEntity — Read-only AOSP ARM64 base system & kernel images.
 */
@Entity(tableName = "guest_images")
data class GuestImageEntity(
    @PrimaryKey val id: String,
    val name: String,
    val androidVersion: String,
    val apiLevel: Int,
    val architecture: String,
    val kernelPath: String,
    val systemImagePath: String,
    val vendorImagePath: String?,
    val ramdiskPath: String?,
    val sizeBytes: Long,
    val sha256Checksum: String,
    val isReadOnlyVerified: Boolean,
    val registeredAtEpochMs: Long
)

/**
 * 4. VMResourceEntity — Live/recent per-VM runtime resource metrics.
 */
@Entity(
    tableName = "vm_resources",
    foreignKeys = [
        ForeignKey(
            entity = VirtualMachineEntity::class,
            parentColumns = ["id"],
            childColumns = ["vmId"],
            onDelete = ForeignKey.CASCADE
        )
    ],
    indices = [Index("vmId"), Index("recordedAtEpochMs")]
)
data class VMResourceEntity(
    @PrimaryKey(autoGenerate = true) val rowId: Long = 0,
    val vmId: String,
    val pid: Int?,
    val cpuPercent: Float,
    val rssMemoryMb: Long,
    val diskUsedMb: Long,
    val netRxBytes: Long,
    val netTxBytes: Long,
    val recordedAtEpochMs: Long
)

/**
 * 5. VMEventEntity — Security audit, root authorization, and VM lifecycle events.
 */
@Entity(
    tableName = "vm_events",
    indices = [Index("vmId"), Index("createdAtEpochMs"), Index("eventType")]
)
data class VMEventEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val vmId: String?,
    val eventType: String,
    val severity: String,
    val errorCode: String?,
    val summary: String,
    val detail: String,
    val createdAtEpochMs: Long
)

/**
 * 6. VMConfigurationEntity — Hardware, display, and network configuration per VM.
 */
@Entity(
    tableName = "vm_configurations",
    foreignKeys = [
        ForeignKey(
            entity = VirtualMachineEntity::class,
            parentColumns = ["id"],
            childColumns = ["vmId"],
            onDelete = ForeignKey.CASCADE
        )
    ]
)
data class VMConfigurationEntity(
    @PrimaryKey val vmId: String,
    val cpuCores: Int,
    val ramMb: Int,
    val storageGb: Int,
    val displayWidth: Int,
    val displayHeight: Int,
    val displayDpi: Int,
    val hardwareAccelerationEnabled: Boolean,
    val networkMode: String,
    val configVersion: Int,
    val updatedAtEpochMs: Long
)
