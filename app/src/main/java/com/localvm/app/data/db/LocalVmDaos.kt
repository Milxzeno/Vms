package com.localvm.app.data.db

import androidx.room.Dao
import androidx.room.Embedded
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import androidx.room.Relation
import androidx.room.Transaction
import androidx.room.Update
import kotlinx.coroutines.flow.Flow

data class VmWithConfig(
    @Embedded val vm: VirtualMachineEntity,
    @Relation(
        parentColumn = "id",
        entityColumn = "vmId"
    )
    val config: VMConfigurationEntity?
)

@Dao
interface VirtualMachineDao {
    @Transaction
    @Query("SELECT * FROM virtual_machines WHERE status != 'DELETED' ORDER BY createdAtEpochMs DESC")
    fun observeActiveVms(): Flow<List<VmWithConfig>>

    @Transaction
    @Query("SELECT * FROM virtual_machines WHERE id = :vmId")
    suspend fun getVmWithConfig(vmId: String): VmWithConfig?

    @Query("SELECT * FROM virtual_machines WHERE status = 'RUNNING'")
    suspend fun getRunningVms(): List<VirtualMachineEntity>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertVm(vm: VirtualMachineEntity)

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertConfig(config: VMConfigurationEntity)

    @Query(
        "UPDATE virtual_machines SET status = :status, lastErrorCode = :errorCode, " +
            "lastErrorMessage = :errorMessage, updatedAtEpochMs = :updatedAt WHERE id = :vmId"
    )
    suspend fun updateLifecycleStatus(
        vmId: String,
        status: String,
        errorCode: String?,
        errorMessage: String?,
        updatedAt: Long
    )

    @Query("UPDATE virtual_machines SET lastStartedAtEpochMs = :startedAt, updatedAtEpochMs = :startedAt WHERE id = :vmId")
    suspend fun markStarted(vmId: String, startedAt: Long)

    @Query("DELETE FROM virtual_machines WHERE id = :vmId")
    suspend fun hardDeleteVm(vmId: String)
}

@Dao
interface GuestImageDao {
    @Query("SELECT * FROM guest_images ORDER BY registeredAtEpochMs DESC")
    fun observeImages(): Flow<List<GuestImageEntity>>

    @Query("SELECT * FROM guest_images WHERE id = :imageId")
    suspend fun getById(imageId: String): GuestImageEntity?

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsert(image: GuestImageEntity)

    @Query("DELETE FROM guest_images WHERE id = :imageId")
    suspend fun delete(imageId: String)
}

@Dao
interface SnapshotDao {
    @Query("SELECT * FROM snapshots ORDER BY createdAtEpochMs DESC")
    fun observeAllSnapshots(): Flow<List<SnapshotEntity>>

    @Query("SELECT * FROM snapshots WHERE vmId = :vmId ORDER BY createdAtEpochMs DESC")
    fun observeSnapshotsForVm(vmId: String): Flow<List<SnapshotEntity>>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsert(snapshot: SnapshotEntity)

    @Query("DELETE FROM snapshots WHERE id = :snapshotId")
    suspend fun delete(snapshotId: String)
}

@Dao
interface VMResourceDao {
    @Query("SELECT * FROM vm_resources WHERE vmId = :vmId ORDER BY recordedAtEpochMs DESC LIMIT 60")
    fun observeRecentForVm(vmId: String): Flow<List<VMResourceEntity>>

    @Insert
    suspend fun insertSample(sample: VMResourceEntity)

    @Query("DELETE FROM vm_resources WHERE recordedAtEpochMs < :olderThanEpochMs")
    suspend fun pruneOlderThan(olderThanEpochMs: Long)
}

@Dao
interface VMEventDao {
    @Query("SELECT * FROM vm_events ORDER BY createdAtEpochMs DESC LIMIT 100")
    fun observeRecentEvents(): Flow<List<VMEventEntity>>

    @Insert
    suspend fun insertEvent(event: VMEventEntity)

    @Update
    suspend fun updateEvent(event: VMEventEntity)
}
