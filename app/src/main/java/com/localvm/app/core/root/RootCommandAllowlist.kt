package com.localvm.app.core.root

import java.io.File

/**
 * Strict allowlist of privileged operations permitted via RootPrivilegeService.
 * UI layers NEVER pass raw shell strings. Every operation is enum-typed and
 * path-validated against canonicalized directories.
 */
enum class AllowlistedRootOp(val binaryName: String) {
    CHECK_ID("id"),
    STAT_KVM_NODE("stat"),
    GETENFORCE("getenforce"),
    READ_DMESG_HYP("dmesg"),
    QUERY_VMM_VERSION("vmm_version"),
    START_VMM_DAEMON("start_vmm_daemon"),
    STOP_CROSVM_SOCKET("crosvm_stop"),
    READ_VM_LOG("tail"),
    SIGNAL_VMM_PROCESS("kill")
}

sealed interface RootOperationRequest {
    data object VerifyRootIdentity : RootOperationRequest
    data object InspectKvmDeviceNode : RootOperationRequest
    data object QuerySelinuxMode : RootOperationRequest
    data object InspectKernelHypLogs : RootOperationRequest

    data class QueryVmmVersion(
        val binaryPath: String
    ) : RootOperationRequest

    data class StartVmmDaemon(
        val vmId: String,
        val binaryPath: String,
        val args: List<String>,
        val pidFilePath: String,
        val consoleLogPath: String
    ) : RootOperationRequest

    data class StopCrosvmBySocket(
        val vmId: String,
        val crosvmBinaryPath: String,
        val socketPath: String
    ) : RootOperationRequest

    data class ReadVmConsoleLog(
        val vmId: String,
        val logPath: String,
        val maxLines: Int = 120
    ) : RootOperationRequest

    data class SignalVmmProcess(
        val vmId: String,
        val pid: Int,
        val signal: Int
    ) : RootOperationRequest
}

object RootPathValidator {
    private val allowedBinaryPrefixes = listOf(
        "/data/local/tmp/localvm/bin/",
        "/data/user/0/com.localvm.app/files/vmm/bin/",
        "/data/data/com.localvm.app/files/vmm/bin/"
    )

    private val allowedWorkspacePrefixes = listOf(
        "/data/user/0/com.localvm.app/files/vms/",
        "/data/data/com.localvm.app/files/vms/",
        "/data/user/0/com.localvm.app/files/images/",
        "/data/data/com.localvm.app/files/images/"
    )

    fun isSafeId(value: String): Boolean =
        value.matches(Regex("^[a-zA-Z0-9_-]{3,48}$"))

    fun validateVmmBinaryPath(path: String): Result<String> {
        return runCatching {
            val canonical = File(path).canonicalPath
            require(allowedBinaryPrefixes.any { canonical.startsWith(it) }) {
                "Rejected VMM binary outside allowlisted directory: $canonical"
            }
            require(!canonical.contains("..")) { "Path traversal forbidden" }
            canonical
        }
    }

    fun validateVmStoragePath(path: String): Result<String> {
        return runCatching {
            val canonical = File(path).canonicalPath
            require(allowedWorkspacePrefixes.any { canonical.startsWith(it) }) {
                "Rejected VM storage path outside isolated sandbox: $canonical"
            }
            require(!canonical.contains("..")) { "Path traversal forbidden" }
            canonical
        }
    }

    fun validateSafeArg(arg: String): Boolean {
        val forbiddenShellMeta = listOf(";", "|", "&", "`", "$(", ">", "<", "\n", "\r")
        return forbiddenShellMeta.none { arg.contains(it) }
    }
}
