package com.localvm.app.core.virt

import android.content.Context
import android.net.Uri
import com.localvm.app.core.root.RootOperationRequest
import com.localvm.app.core.root.RootPrivilegeService
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import java.security.MessageDigest

enum class SupportedVmmBinary(val fileName: String, val displayName: String) {
    CROSVM("crosvm", "crosvm (KVM)"),
    QEMU_AARCH64("qemu-system-aarch64", "QEMU ARM64 (KVM / TCG)")
}

data class ProvisionedVmmBinary(
    val type: SupportedVmmBinary,
    val path: String?,
    val exists: Boolean,
    val isArm64Elf: Boolean,
    val versionLine: String?,
    val sha256Prefix: String?
)

/**
 * Provisions, verifies (ELF64 EM_AARCH64 + SHA-256), and queries VMM binaries
 * inside the app-private allowlisted bin directory.
 */
class VmmBinaryManager(
    private val context: Context,
    private val nativeBridge: NativeVirtBridge,
    private val rootService: RootPrivilegeService
) {
    val binDir: File by lazy {
        File(context.filesDir, "vmm/bin").apply { mkdirs() }
    }

    private fun candidatePathsFor(type: SupportedVmmBinary): List<String> = listOf(
        File(binDir, type.fileName).absolutePath,
        "/data/local/tmp/localvm/bin/${type.fileName}"
    )

    suspend fun inspectAllBinaries(): List<ProvisionedVmmBinary> = withContext(Dispatchers.IO) {
        SupportedVmmBinary.entries.map { type ->
            val foundPath = candidatePathsFor(type).firstOrNull { File(it).exists() }
            if (foundPath == null) {
                ProvisionedVmmBinary(
                    type = type,
                    path = null,
                    exists = false,
                    isArm64Elf = false,
                    versionLine = null,
                    sha256Prefix = null
                )
            } else {
                val isArm64 = nativeBridge.verifyArm64ElfBinary(foundPath)
                val sha = computeSha256Prefix(File(foundPath))
                val version = if (isArm64) {
                    rootService.executeAllowlisted(RootOperationRequest.QueryVmmVersion(foundPath))
                        .getOrNull()?.stdout?.lineSequence()?.firstOrNull()?.trim()
                } else null

                ProvisionedVmmBinary(
                    type = type,
                    path = foundPath,
                    exists = true,
                    isArm64Elf = isArm64,
                    versionLine = version,
                    sha256Prefix = sha
                )
            }
        }
    }

    suspend fun importBinaryFromUri(type: SupportedVmmBinary, uri: Uri): Result<ProvisionedVmmBinary> =
        withContext(Dispatchers.IO) {
            runCatching {
                val dest = File(binDir, type.fileName)
                val temp = File(binDir, "${type.fileName}.tmp")
                context.contentResolver.openInputStream(uri)?.use { input ->
                    temp.outputStream().use { output ->
                        input.copyTo(output, bufferSize = 64 * 1024)
                    }
                } ?: throw IllegalStateException("Cannot open selected VMM binary URI")

                if (!nativeBridge.verifyArm64ElfBinary(temp.absolutePath)) {
                    temp.delete()
                    throw IllegalArgumentException(
                        "Selected file is not a valid 64-bit ARM64 ELF executable (e_machine != EM_AARCH64)."
                    )
                }

                if (dest.exists()) dest.delete()
                if (!temp.renameTo(dest)) {
                    temp.copyTo(dest, overwrite = true)
                    temp.delete()
                }
                dest.setExecutable(true, true)

                val sha = computeSha256Prefix(dest)
                val version = rootService.executeAllowlisted(RootOperationRequest.QueryVmmVersion(dest.absolutePath))
                    .getOrNull()?.stdout?.lineSequence()?.firstOrNull()?.trim()

                ProvisionedVmmBinary(
                    type = type,
                    path = dest.absolutePath,
                    exists = true,
                    isArm64Elf = true,
                    versionLine = version,
                    sha256Prefix = sha
                )
            }
        }

    private fun computeSha256Prefix(file: File): String? = runCatching {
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
