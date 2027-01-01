package com.localvm.app.core.root

import com.localvm.app.core.model.LocalVmError
import com.localvm.app.core.model.LocalVmErrorCode
import com.localvm.app.data.db.VMEventDao
import com.localvm.app.data.db.VMEventEntity
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.withContext
import java.io.File
import java.util.concurrent.TimeUnit

data class RootStatus(
    val checked: Boolean = false,
    val suBinaryFound: Boolean = false,
    val suBinaryPath: String? = null,
    val isRootGranted: Boolean = false,
    val uidOutput: String? = null,
    val selinuxMode: String = "Unknown",
    val error: LocalVmError? = null
)

data class RootExecResult(
    val exitCode: Int,
    val stdout: String,
    val stderr: String
)

/**
 * Dedicated privileged service isolating su invocation from presentation layers.
 * Enforces RootCommandAllowlist, validates paths/arguments, and persists audit logs.
 */
class RootPrivilegeService(
    private val eventDao: VMEventDao
) {
    private val _status = MutableStateFlow(RootStatus())
    val status: StateFlow<RootStatus> = _status.asStateFlow()

    private val candidateSuPaths = listOf(
        "/system/bin/su",
        "/system/xbin/su",
        "/sbin/su",
        "/su/bin/su",
        "/data/adb/ksu/bin/su",
        "/data/adb/magisk/su"
    )

    suspend fun verifyRootAvailability(): RootStatus = withContext(Dispatchers.IO) {
        val detectedSu = candidateSuPaths.firstOrNull { File(it).exists() }
        if (detectedSu == null) {
            val status = RootStatus(
                checked = true,
                suBinaryFound = false,
                suBinaryPath = null,
                isRootGranted = false,
                error = LocalVmError(
                    code = LocalVmErrorCode.ROOT_PERMISSION_DENIED,
                    message = "No su binary detected on device.",
                    technicalDetail = "Checked standard Magisk, KernelSU, and /system/xbin paths.",
                    recoveryGuidance = "Root the physical device with Magisk or KernelSU and grant superuser access to LocalVM."
                )
            )
            _status.value = status
            auditEvent(null, "ROOT_CHECK", "WARN", LocalVmErrorCode.ROOT_PERMISSION_DENIED.name, "Root binary not found", status.error?.technicalDetail ?: "")
            return@withContext status
        }

        val idResult = executeAllowlisted(RootOperationRequest.VerifyRootIdentity)
        val granted = idResult.isSuccess && (idResult.getOrNull()?.stdout?.contains("uid=0(root)") == true)
        val selinux = if (granted) {
            executeAllowlisted(RootOperationRequest.QuerySelinuxMode).getOrNull()?.stdout?.trim().orEmpty().ifEmpty { "Unknown" }
        } else {
            "Unknown"
        }

        val status = if (granted) {
            auditEvent(null, "ROOT_VERIFIED", "INFO", null, "Root access verified via $detectedSu", idResult.getOrNull()?.stdout?.trim() ?: "uid=0")
            RootStatus(
                checked = true,
                suBinaryFound = true,
                suBinaryPath = detectedSu,
                isRootGranted = true,
                uidOutput = idResult.getOrNull()?.stdout?.trim(),
                selinuxMode = selinux,
                error = null
            )
        } else {
            val detail = idResult.exceptionOrNull()?.message ?: idResult.getOrNull()?.stderr ?: "su exited without uid=0"
            auditEvent(null, "ROOT_DENIED", "ERROR", LocalVmErrorCode.ROOT_PERMISSION_DENIED.name, "Root permission denied", detail)
            RootStatus(
                checked = true,
                suBinaryFound = true,
                suBinaryPath = detectedSu,
                isRootGranted = false,
                uidOutput = idResult.getOrNull()?.stdout?.trim(),
                selinuxMode = selinux,
                error = LocalVmError(
                    code = LocalVmErrorCode.ROOT_PERMISSION_DENIED,
                    message = "Superuser authorization was denied or failed.",
                    technicalDetail = detail,
                    recoveryGuidance = "Open your root manager (Magisk / KernelSU) and authorize LocalVM."
                )
            )
        }
        _status.value = status
        status
    }

    suspend fun executeAllowlisted(request: RootOperationRequest): Result<RootExecResult> = withContext(Dispatchers.IO) {
        val shellCommand: String = when (request) {
            RootOperationRequest.VerifyRootIdentity -> "/system/bin/id"
            RootOperationRequest.InspectKvmDeviceNode -> "stat -c '%a:%u:%g' /dev/kvm"
            RootOperationRequest.QuerySelinuxMode -> "getenforce"
            RootOperationRequest.InspectKernelHypLogs -> "dmesg | grep -iE 'kvm|hyp|el2' | tail -n 12"

            is RootOperationRequest.QueryVmmVersion -> {
                val validBin = RootPathValidator.validateVmmBinaryPath(request.binaryPath).getOrElse {
                    return@withContext Result.failure(it)
                }
                "${shellQuote(validBin)} --version"
            }

            is RootOperationRequest.StartVmmDaemon -> {
                if (!RootPathValidator.isSafeId(request.vmId)) {
                    auditEvent(request.vmId, "ROOT_SECURITY_REJECT", "ERROR", LocalVmErrorCode.ROOT_COMMAND_REJECTED.name, "Rejected unsafe VM ID", request.vmId)
                    return@withContext Result.failure(SecurityException("Invalid VM ID"))
                }
                val validBin = RootPathValidator.validateVmmBinaryPath(request.binaryPath).getOrElse {
                    auditEvent(request.vmId, "ROOT_SECURITY_REJECT", "ERROR", LocalVmErrorCode.ROOT_COMMAND_REJECTED.name, "Rejected VMM binary path", it.message ?: "")
                    return@withContext Result.failure(it)
                }
                val validPidFile = RootPathValidator.validateVmStoragePath(request.pidFilePath).getOrElse {
                    auditEvent(request.vmId, "ROOT_SECURITY_REJECT", "ERROR", LocalVmErrorCode.ROOT_COMMAND_REJECTED.name, "Rejected PID file path", it.message ?: "")
                    return@withContext Result.failure(it)
                }
                val validLogFile = RootPathValidator.validateVmStoragePath(request.consoleLogPath).getOrElse {
                    auditEvent(request.vmId, "ROOT_SECURITY_REJECT", "ERROR", LocalVmErrorCode.ROOT_COMMAND_REJECTED.name, "Rejected console log path", it.message ?: "")
                    return@withContext Result.failure(it)
                }
                if (request.args.any { !RootPathValidator.validateSafeArg(it) }) {
                    auditEvent(request.vmId, "ROOT_SECURITY_REJECT", "ERROR", LocalVmErrorCode.ROOT_COMMAND_REJECTED.name, "Rejected unsafe VMM arguments", "Shell metacharacters detected")
                    return@withContext Result.failure(SecurityException("Unsafe VMM argument rejected"))
                }
                val quotedArgs = request.args.joinToString(" ") { shellQuote(it) }
                // Detach VMM process with stdio routed to consoleLogPath, record PID, and echo PID back immediately
                "${shellQuote(validBin)} $quotedArgs > ${shellQuote(validLogFile)} 2>&1 < /dev/null & " +
                    "VMM_PID=\$!; echo \$VMM_PID > ${shellQuote(validPidFile)}; echo \$VMM_PID"
            }

            is RootOperationRequest.StopCrosvmBySocket -> {
                if (!RootPathValidator.isSafeId(request.vmId)) {
                    return@withContext Result.failure(SecurityException("Invalid VM ID"))
                }
                val validBin = RootPathValidator.validateVmmBinaryPath(request.crosvmBinaryPath).getOrElse {
                    return@withContext Result.failure(it)
                }
                val validSocket = RootPathValidator.validateVmStoragePath(request.socketPath).getOrElse {
                    return@withContext Result.failure(it)
                }
                "${shellQuote(validBin)} stop ${shellQuote(validSocket)}"
            }

            is RootOperationRequest.ReadVmConsoleLog -> {
                if (!RootPathValidator.isSafeId(request.vmId)) {
                    return@withContext Result.failure(SecurityException("Invalid VM ID"))
                }
                val validLog = RootPathValidator.validateVmStoragePath(request.logPath).getOrElse {
                    return@withContext Result.failure(it)
                }
                val lines = request.maxLines.coerceIn(10, 500)
                "if [ -f ${shellQuote(validLog)} ]; then tail -n $lines ${shellQuote(validLog)}; fi"
            }

            is RootOperationRequest.SignalVmmProcess -> {
                if (!RootPathValidator.isSafeId(request.vmId) || request.pid <= 1) {
                    return@withContext Result.failure(SecurityException("Invalid PID or VM ID"))
                }
                val allowedSignals = setOf(15, 9, 19, 18) // SIGTERM, SIGKILL, SIGSTOP, SIGCONT
                if (request.signal !in allowedSignals) {
                    return@withContext Result.failure(SecurityException("Signal ${request.signal} not in allowlist"))
                }
                "kill -${request.signal} ${request.pid}"
            }
        }

        val suPath = candidateSuPaths.firstOrNull { File(it).exists() } ?: "su"

        return@withContext runCatching {
            val process = ProcessBuilder(suPath, "-c", shellCommand)
                .redirectErrorStream(false)
                .start()

            val finished = process.waitFor(8, TimeUnit.SECONDS)
            if (!finished) {
                process.destroyForcibly()
                throw IllegalStateException("Privileged command timed out")
            }

            val stdout = process.inputStream.bufferedReader().readText()
            val stderr = process.errorStream.bufferedReader().readText()
            val result = RootExecResult(process.exitValue(), stdout, stderr)
            if (request is RootOperationRequest.StartVmmDaemon ||
                request is RootOperationRequest.StopCrosvmBySocket ||
                request is RootOperationRequest.SignalVmmProcess
            ) {
                val vmId = when (request) {
                    is RootOperationRequest.StartVmmDaemon -> request.vmId
                    is RootOperationRequest.StopCrosvmBySocket -> request.vmId
                    is RootOperationRequest.SignalVmmProcess -> request.vmId
                    else -> null
                }
                auditEvent(vmId, "ROOT_EXEC", "INFO", null, "Executed allowlisted op ${request::class.simpleName}", "exit=${result.exitCode}")
            }
            result
        }
    }

    private fun shellQuote(token: String): String =
        "'" + token.replace("'", "'\"'\"'") + "'"

    private suspend fun auditEvent(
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
