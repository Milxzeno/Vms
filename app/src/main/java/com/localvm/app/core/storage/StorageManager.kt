package com.localvm.app.core.storage

import android.content.Context
import android.os.Environment
import android.os.StatFs
import com.localvm.app.data.db.GuestImageDao
import com.localvm.app.data.db.GuestImageEntity
import com.localvm.app.data.db.SnapshotDao
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import java.io.RandomAccessFile
import java.security.MessageDigest

data class ImageIntegrityReport(
    val imageId: String,
    val kernelExists: Boolean,
    val systemExists: Boolean,
    val isReadOnlyLocked: Boolean,
    val sha256Matches: Boolean
)

/**
 * Isolated Storage Manager (Phases 1–7):
 * - Base Image Manager (read-only AOSP system/kernel images)
 * - VM Overlay Manager (independent sparse/qcow2 CoW userdata overlays)
 * - Snapshot & Integrity Checker (SHA-256 verification)
 * - Disk Space Monitor
 */
class StorageManager(
    private val context: Context,
    private val imageDao: GuestImageDao,
    private val snapshotDao: SnapshotDao
) {
    val baseImagesDir: File by lazy {
        File(context.filesDir, "images").apply { mkdirs() }
    }

    val vmInstancesDir: File by lazy {
        File(context.filesDir, "vms").apply { mkdirs() }
    }

    fun getAvailableStorageGb(): Double {
        val stat = StatFs(Environment.getDataDirectory().absolutePath)
        return stat.availableBytes / (1024.0 * 1024.0 * 1024.0)
    }

    fun getTotalStorageGb(): Double {
        val stat = StatFs(Environment.getDataDirectory().absolutePath)
        return stat.totalBytes / (1024.0 * 1024.0 * 1024.0)
    }

    fun prepareVmWorkspace(vmId: String): File {
        val dir = File(vmInstancesDir, vmId)
        if (!dir.exists()) dir.mkdirs()
        File(dir, "snapshots").mkdirs()
        return dir
    }

    /**
     * Provisions an isolated per-VM sparse userdata overlay image file without pre-allocating
     * full physical host blocks until the Guest OS writes to sectors.
     */
    suspend fun provisionSparseUserdataDisk(vmId: String, sizeGb: Int): Result<File> =
        withContext(Dispatchers.IO) {
            runCatching {
                val workspace = prepareVmWorkspace(vmId)
                val overlayFile = File(workspace, "userdata_overlay.img")
                if (!overlayFile.exists()) {
                    RandomAccessFile(overlayFile, "rw").use { raf ->
                        raf.setLength(sizeGb.toLong() * 1024L * 1024L * 1024L)
                    }
                }
                overlayFile
            }
        }

    suspend fun cloneUserdataDisk(sourceVmId: String, targetVmId: String): Result<File> =
        withContext(Dispatchers.IO) {
            runCatching {
                val sourceFile = File(prepareVmWorkspace(sourceVmId), "userdata_overlay.img")
                val targetFile = File(prepareVmWorkspace(targetVmId), "userdata_overlay.img")
                if (sourceFile.exists()) {
                    sourceFile.copyTo(targetFile, overwrite = true)
                } else {
                    RandomAccessFile(targetFile, "rw").use { raf ->
                        raf.setLength(4L * 1024L * 1024L * 1024L)
                    }
                }
                targetFile
            }
        }

    fun getVmDiskUsedMb(vmId: String): Long {
        val workspace = File(vmInstancesDir, vmId)
        if (!workspace.exists()) return 0L
        val overlay = File(workspace, "userdata_overlay.img")
        return if (overlay.exists()) overlay.length() / (1024L * 1024L) else 0L
    }

    fun deleteVmWorkspace(vmId: String): Boolean {
        val dir = File(vmInstancesDir, vmId)
        return if (dir.exists()) dir.deleteRecursively() else true
    }

    suspend fun computeFileSha256(file: File): String = withContext(Dispatchers.IO) {
        val digest = MessageDigest.getInstance("SHA-256")
        file.inputStream().use { input ->
            val buffer = ByteArray(64 * 1024)
            var read = input.read(buffer)
            while (read > 0) {
                digest.update(buffer, 0, read)
                read = input.read(buffer)
            }
        }
        digest.digest().joinToString("") { "%02x".format(it) }
    }

    suspend fun verifyFileSha256(file: File, expectedSha256: String): Boolean = withContext(Dispatchers.IO) {
        if (!file.exists() || !file.isFile) return@withContext false
        computeFileSha256(file).equals(expectedSha256, ignoreCase = true)
    }

    suspend fun verifyGuestImageIntegrity(image: GuestImageEntity): ImageIntegrityReport =
        withContext(Dispatchers.IO) {
            val kernel = File(image.kernelPath)
            val system = File(image.systemImagePath)
            val shaOk = system.exists() && verifyFileSha256(system, image.sha256Checksum)
            ImageIntegrityReport(
                imageId = image.id,
                kernelExists = kernel.exists(),
                systemExists = system.exists(),
                isReadOnlyLocked = system.exists() && !system.canWrite(),
                sha256Matches = shaOk
            )
        }

    suspend fun registerGuestImage(image: GuestImageEntity): Result<Unit> = withContext(Dispatchers.IO) {
        val kernel = File(image.kernelPath)
        val system = File(image.systemImagePath)
        if (!kernel.exists() || !system.exists()) {
            return@withContext Result.failure(IllegalArgumentException("Kernel or system image file missing on disk"))
        }
        system.setReadOnly()
        imageDao.upsert(image.copy(isReadOnlyVerified = !system.canWrite()))
        Result.success(Unit)
    }
}
