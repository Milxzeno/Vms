package com.localvm.app.core.vm

import android.content.Context
import android.net.Uri
import com.localvm.app.core.virt.NativeVirtBridge
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import java.security.MessageDigest

data class PocGuestArtifacts(
    val kernelPath: String?,
    val kernelValidArm64: Boolean,
    val kernelSizeMb: Double,
    val kernelSha256Prefix: String?,
    val initramfsPath: String?,
    val initramfsSizeMb: Double
) {
    val isReadyForBootTest: Boolean
        get() = kernelPath != null && kernelValidArm64
}

/**
 * Manages minimal Linux ARM64 Guest artifacts (`Image`/`Image.gz` + optional `initramfs.cpio.gz`)
 * for Phase 2 Virtualization Proof-of-Concept validation.
 */
class PocGuestManager(
    private val context: Context,
    private val nativeBridge: NativeVirtBridge
) {
    val pocImagesDir: File by lazy {
        File(context.filesDir, "images/poc").apply { mkdirs() }
    }

    suspend fun inspectArtifacts(): PocGuestArtifacts = withContext(Dispatchers.IO) {
        val kernelFile = File(pocImagesDir, "Image")
        val initrdFile = File(pocImagesDir, "initramfs.cpio.gz")

        val kernelExists = kernelFile.exists() && kernelFile.length() > 0
        val kernelValid = kernelExists && nativeBridge.verifyArm64KernelImage(kernelFile.absolutePath)

        PocGuestArtifacts(
            kernelPath = if (kernelExists) kernelFile.absolutePath else null,
            kernelValidArm64 = kernelValid,
            kernelSizeMb = if (kernelExists) kernelFile.length() / (1024.0 * 1024.0) else 0.0,
            kernelSha256Prefix = if (kernelExists) sha256Prefix(kernelFile) else null,
            initramfsPath = if (initrdFile.exists() && initrdFile.length() > 0) initrdFile.absolutePath else null,
            initramfsSizeMb = if (initrdFile.exists()) initrdFile.length() / (1024.0 * 1024.0) else 0.0
        )
    }

    suspend fun importKernelFromUri(uri: Uri): Result<PocGuestArtifacts> = withContext(Dispatchers.IO) {
        runCatching {
            val dest = File(pocImagesDir, "Image")
            val temp = File(pocImagesDir, "Image.tmp")
            context.contentResolver.openInputStream(uri)?.use { input ->
                temp.outputStream().use { output -> input.copyTo(output, bufferSize = 64 * 1024) }
            } ?: throw IllegalStateException("Cannot open kernel URI")

            if (!nativeBridge.verifyArm64KernelImage(temp.absolutePath)) {
                temp.delete()
                throw IllegalArgumentException(
                    "Invalid ARM64 Linux kernel Image (missing ARM\\x64 header at 0x38 or gzip magic)."
                )
            }

            if (dest.exists()) dest.delete()
            if (!temp.renameTo(dest)) {
                temp.copyTo(dest, overwrite = true)
                temp.delete()
            }
            dest.setReadOnly()
            inspectArtifacts()
        }
    }

    suspend fun importInitramfsFromUri(uri: Uri): Result<PocGuestArtifacts> = withContext(Dispatchers.IO) {
        runCatching {
            val dest = File(pocImagesDir, "initramfs.cpio.gz")
            context.contentResolver.openInputStream(uri)?.use { input ->
                dest.outputStream().use { output -> input.copyTo(output, bufferSize = 64 * 1024) }
            } ?: throw IllegalStateException("Cannot open initramfs URI")
            dest.setReadOnly()
            inspectArtifacts()
        }
    }

    private fun sha256Prefix(file: File): String? = runCatching {
        val digest = MessageDigest.getInstance("SHA-256")
        file.inputStream().use { input ->
            val buf = ByteArray(64 * 1024)
            var n = input.read(buf)
            while (n > 0) {
                digest.update(buf, 0, n)
                n = input.read(buf)
            }
        }
        digest.digest().joinToString("") { "%02x".format(it) }.take(16)
    }.getOrNull()
}
