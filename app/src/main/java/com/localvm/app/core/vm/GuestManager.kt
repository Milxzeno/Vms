package com.localvm.app.core.vm

import android.content.Context
import android.net.Uri
import com.localvm.app.core.storage.StorageManager
import com.localvm.app.core.virt.NativeVirtBridge
import com.localvm.app.data.db.GuestImageDao
import com.localvm.app.data.db.GuestImageEntity
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import java.util.UUID

data class AospGuestBundleSpec(
    val name: String,
    val androidVersion: String,
    val apiLevel: Int,
    val kernelUri: Uri,
    val systemImageUri: Uri,
    val vendorImageUri: Uri? = null,
    val ramdiskUri: Uri? = null
)

data class GuestBootObservation(
    val kernelStarted: Boolean,
    val initStarted: Boolean,
    val androidFrameworkReady: Boolean,
    val latestStatusLine: String
)

/**
 * Phase 3 Android Guest Manager:
 * Registers AOSP ARM64 guest images, verifies read-only base artifacts,
 * generates Guest kernel bootargs, and parses Guest startup/shutdown markers.
 */
class GuestManager(
    private val context: Context,
    private val storageManager: StorageManager,
    private val nativeBridge: NativeVirtBridge,
    private val imageDao: GuestImageDao
) {
    suspend fun registerAospBundle(spec: AospGuestBundleSpec): Result<GuestImageEntity> =
        withContext(Dispatchers.IO) {
            runCatching {
                val imageId = "img_${UUID.randomUUID().toString().take(8)}"
                val bundleDir = File(storageManager.baseImagesDir, imageId).apply { mkdirs() }

                val kernelFile = File(bundleDir, "kernel")
                val systemFile = File(bundleDir, "system.img")
                val vendorFile = spec.vendorImageUri?.let { File(bundleDir, "vendor.img") }
                val ramdiskFile = spec.ramdiskUri?.let { File(bundleDir, "ramdisk.img") }

                copyUriToFile(spec.kernelUri, kernelFile)
                if (!nativeBridge.verifyArm64KernelImage(kernelFile.absolutePath)) {
                    bundleDir.deleteRecursively()
                    throw IllegalArgumentException("Kernel is not a valid ARM64 Linux Image or Image.gz.")
                }

                copyUriToFile(spec.systemImageUri, systemFile)
                if (systemFile.length() < 1024L * 1024L) {
                    bundleDir.deleteRecursively()
                    throw IllegalArgumentException("system.img appears too small (< 1 MB) to be an AOSP system image.")
                }

                spec.vendorImageUri?.let { uri -> copyUriToFile(uri, vendorFile!!) }
                spec.ramdiskUri?.let { uri -> copyUriToFile(uri, ramdiskFile!!) }

                kernelFile.setReadOnly()
                systemFile.setReadOnly()
                vendorFile?.setReadOnly()
                ramdiskFile?.setReadOnly()

                val systemSha = storageManager.computeFileSha256(systemFile)
                val totalBytes = kernelFile.length() + systemFile.length() +
                    (vendorFile?.length() ?: 0L) + (ramdiskFile?.length() ?: 0L)

                val entity = GuestImageEntity(
                    id = imageId,
                    name = spec.name.trim(),
                    androidVersion = spec.androidVersion.trim(),
                    apiLevel = spec.apiLevel,
                    architecture = "arm64",
                    kernelPath = kernelFile.absolutePath,
                    systemImagePath = systemFile.absolutePath,
                    vendorImagePath = vendorFile?.absolutePath,
                    ramdiskPath = ramdiskFile?.absolutePath,
                    sizeBytes = totalBytes,
                    sha256Checksum = systemSha,
                    isReadOnlyVerified = !systemFile.canWrite() && !kernelFile.canWrite(),
                    registeredAtEpochMs = System.currentTimeMillis()
                )
                imageDao.upsert(entity)
                entity
            }
        }

    suspend fun deleteGuestImage(imageId: String): Result<Unit> = withContext(Dispatchers.IO) {
        runCatching {
            File(storageManager.baseImagesDir, imageId).deleteRecursively()
            imageDao.delete(imageId)
        }
    }

    fun inspectBootConsole(lines: List<String>): GuestBootObservation {
        val kernelStarted = lines.any { it.contains("Linux version", ignoreCase = true) || it.contains("Booting Linux", ignoreCase = true) }
        val initStarted = lines.any { it.contains("init:", ignoreCase = true) || it.contains("Run /init", ignoreCase = true) }
        val frameworkReady = lines.any {
            it.contains("sys.boot_completed=1", ignoreCase = true) ||
                it.contains("Booting completed", ignoreCase = true) ||
                it.contains("ActivityManager: Displayed", ignoreCase = true)
        }
        return GuestBootObservation(
            kernelStarted = kernelStarted,
            initStarted = initStarted,
            androidFrameworkReady = frameworkReady,
            latestStatusLine = lines.lastOrNull() ?: "Awaiting guest serial output"
        )
    }

    private fun copyUriToFile(uri: Uri, dest: File) {
        context.contentResolver.openInputStream(uri)?.use { input ->
            dest.outputStream().use { output ->
                input.copyTo(output, bufferSize = 64 * 1024)
            }
        } ?: throw IllegalStateException("Unable to read selected image URI: $uri")
    }
}
