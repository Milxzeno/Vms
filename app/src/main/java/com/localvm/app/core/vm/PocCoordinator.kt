package com.localvm.app.core.vm

import com.localvm.app.core.compat.HardwareCompatibilityChecker
import com.localvm.app.core.model.VmConfigModel
import com.localvm.app.core.model.VmLifecycleState
import com.localvm.app.core.model.VmmBackendType
import com.localvm.app.core.root.RootOperationRequest
import com.localvm.app.core.root.RootPrivilegeService
import com.localvm.app.core.storage.StorageManager
import com.localvm.app.core.virt.CrosvmBackend
import com.localvm.app.core.virt.NativeVirtBridge
import com.localvm.app.core.virt.QemuBackend
import com.localvm.app.core.virt.VmProcessHandle
import com.localvm.app.core.virt.VmmLaunchOutcome
import com.localvm.app.data.db.VMEventDao
import com.localvm.app.data.db.VMEventEntity
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import java.io.File

data class PocSessionState(
    val lifecycleState: VmLifecycleState = VmLifecycleState.STOPPED,
    val activeBackend: VmmBackendType = VmmBackendType.NONE,
    val pid: Int? = null,
    val rssMemoryMb: Long? = null,
    val kernelBootDetected: Boolean = false,
    val consoleLines: List<String> = emptyList(),
    val lastError: String? = null,
    val startupValidated: Boolean = false,
    val shutdownValidated: Boolean = false
)

/**
 * Coordinates Phase 2 Virtualization Proof-of-Concept:
 * 1) Preflight compatibility + binary + ARM64 kernel Image verification
 * 2) Minimal Guest startup with live PID & /proc/<pid>/status RSS verification
 * 3) Live serial console (`serial_console.log`) streaming
 * 4) Graceful shutdown validation via crosvm stop / QMP quit + PID exit confirmation
 */
class PocCoordinator(
    private val compatibilityChecker: HardwareCompatibilityChecker,
    private val pocGuestManager: PocGuestManager,
    private val storageManager: StorageManager,
    private val rootService: RootPrivilegeService,
    private val nativeBridge: NativeVirtBridge,
    private val crosvmBackend: CrosvmBackend,
    private val qemuBackend: QemuBackend,
    private val eventDao: VMEventDao
) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private var monitorJob: Job? = null
    private var activeHandle: VmProcessHandle? = null

    private val _session = MutableStateFlow(PocSessionState())
    val session: StateFlow<PocSessionState> = _session.asStateFlow()

    companion object {
        const val POC_VM_ID = "poc_guest_01"
    }

    suspend fun startPocVm(preferQemu: Boolean = false): Result<Unit> {
        if (activeHandle != null) {
            return Result.failure(IllegalStateException("Phase 2 PoC VM is already active."))
        }

        val compat = compatibilityChecker.runFullAssessment()
        if (!compat.canCreateHardwareVm && !compat.canRunSoftwareFallback) {
            val msg = "Device lacks Root + KVM or provisioned QEMU fallback."
            _session.value = _session.value.copy(lifecycleState = VmLifecycleState.ERROR, lastError = msg)
            return Result.failure(IllegalStateException(msg))
        }

        val artifacts = pocGuestManager.inspectArtifacts()
        if (!artifacts.isReadyForBootTest || artifacts.kernelPath == null) {
            val msg = "Missing or invalid ARM64 Linux kernel Image for Phase 2 PoC."
            _session.value = _session.value.copy(lifecycleState = VmLifecycleState.ERROR, lastError = msg)
            return Result.failure(IllegalStateException(msg))
        }

        val useCrosvm = !preferQemu && crosvmBackend.isAvailableOnHost()
        val useQemu = qemuBackend.isAvailableOnHost()
        if (!useCrosvm && !useQemu) {
            val msg = "No ELF64 ARM64 VMM binary (crosvm or qemu-system-aarch64) is provisioned."
            _session.value = _session.value.copy(lifecycleState = VmLifecycleState.ERROR, lastError = msg)
            return Result.failure(IllegalStateException(msg))
        }

        storageManager.prepareVmWorkspace(POC_VM_ID)
        _session.value = PocSessionState(
            lifecycleState = VmLifecycleState.STARTING,
            activeBackend = if (useCrosvm) VmmBackendType.KVM_CROSVM else qemuBackend.capabilities.backendType
        )

        val pocConfig = VmConfigModel(
            id = POC_VM_ID,
            name = "Phase 2 Minimal Linux PoC",
            cpuCores = 1,
            ramMb = 512,
            storageGb = 1,
            displayWidth = 720,
            displayHeight = 1280,
            bootImageId = "poc_kernel",
            userdataOverlayPath = ""
        )

        val outcome = if (useCrosvm) {
            crosvmBackend.startMinimalPoc(pocConfig, artifacts.kernelPath, artifacts.initramfsPath)
        } else {
            qemuBackend.startMinimalPoc(pocConfig, artifacts.kernelPath, artifacts.initramfsPath)
        }

        return when (outcome) {
            is VmmLaunchOutcome.Started -> {
                activeHandle = outcome.handle
                val rssKb = nativeBridge.readPidRssKb(outcome.handle.pid)
                _session.value = _session.value.copy(
                    lifecycleState = VmLifecycleState.RUNNING,
                    activeBackend = outcome.handle.backendType,
                    pid = outcome.handle.pid,
                    rssMemoryMb = if (rssKb > 0) rssKb / 1024 else null,
                    startupValidated = true,
                    lastError = null
                )
                logEvent("VM_POC_STARTUP_VERIFIED", "INFO", "Phase 2 PoC started pid=${outcome.handle.pid}", "backend=${outcome.handle.backendType}")
                startConsoleMonitor(outcome.handle)
                Result.success(Unit)
            }
            is VmmLaunchOutcome.Failed -> {
                _session.value = _session.value.copy(
                    lifecycleState = VmLifecycleState.ERROR,
                    lastError = "${outcome.error.code}: ${outcome.error.message}\n${outcome.error.technicalDetail}"
                )
                logEvent("VM_POC_BOOT_FAILED", "ERROR", outcome.error.message, outcome.error.technicalDetail)
                Result.failure(IllegalStateException(outcome.error.message))
            }
        }
    }

    suspend fun stopPocVm(): Result<Unit> {
        val handle = activeHandle ?: return Result.success(Unit)
        _session.value = _session.value.copy(lifecycleState = VmLifecycleState.STOPPING)
        monitorJob?.cancel()
        monitorJob = null

        val backend = if (handle.backendType == VmmBackendType.KVM_CROSVM) crosvmBackend else qemuBackend
        backend.stopVm(handle)
        delay(200)

        val stillAlive = nativeBridge.checkPidAlive(handle.pid)
        activeHandle = null
        val cleanExit = !stillAlive

        _session.value = _session.value.copy(
            lifecycleState = if (cleanExit) VmLifecycleState.STOPPED else VmLifecycleState.ERROR,
            pid = if (cleanExit) null else handle.pid,
            shutdownValidated = cleanExit,
            lastError = if (cleanExit) null else "Process pid=${handle.pid} survived shutdown signals."
        )

        if (cleanExit) {
            logEvent("VM_POC_SHUTDOWN_VERIFIED", "INFO", "Phase 2 PoC shutdown confirmed", "pid=${handle.pid} exited")
        } else {
            logEvent("VM_POC_SHUTDOWN_FAILED", "ERROR", "Phase 2 PoC process lingered", "pid=${handle.pid}")
        }
        return Result.success(Unit)
    }

    private fun startConsoleMonitor(handle: VmProcessHandle) {
        monitorJob?.cancel()
        val consoleLogPath = File(storageManager.vmInstancesDir, "${handle.vmId}/serial_console.log").absolutePath
        monitorJob = scope.launch {
            while (isActive) {
                val alive = nativeBridge.checkPidAlive(handle.pid)
                val rssKb = if (alive) nativeBridge.readPidRssKb(handle.pid) else -1L
                val logOutput = rootService.executeAllowlisted(
                    RootOperationRequest.ReadVmConsoleLog(handle.vmId, consoleLogPath, 100)
                ).getOrNull()?.stdout.orEmpty()

                val lines = logOutput.lines().filter { it.isNotBlank() }
                val bootSeen = lines.any {
                    it.contains("Linux version", ignoreCase = true) ||
                        it.contains("Booting Linux", ignoreCase = true) ||
                        it.contains("Run /init", ignoreCase = true)
                }

                _session.value = _session.value.copy(
                    lifecycleState = if (alive) VmLifecycleState.RUNNING else VmLifecycleState.STOPPED,
                    pid = if (alive) handle.pid else null,
                    rssMemoryMb = if (rssKb > 0) rssKb / 1024 else null,
                    kernelBootDetected = _session.value.kernelBootDetected || bootSeen,
                    consoleLines = lines
                )

                if (!alive) {
                    activeHandle = null
                    break
                }
                delay(1_000L)
            }
        }
    }

    private suspend fun logEvent(type: String, severity: String, summary: String, detail: String) {
        eventDao.insertEvent(
            VMEventEntity(
                vmId = POC_VM_ID,
                eventType = type,
                severity = severity,
                errorCode = null,
                summary = summary,
                detail = detail,
                createdAtEpochMs = System.currentTimeMillis()
            )
        )
    }
}
