package com.localvm.app.core.virt

import com.localvm.app.core.model.LocalVmError
import com.localvm.app.core.model.LocalVmErrorCode
import com.localvm.app.core.model.SnapshotKind
import com.localvm.app.core.model.VmConfigModel
import com.localvm.app.core.model.VmmBackendType
import com.localvm.app.core.root.RootOperationRequest
import com.localvm.app.core.root.RootPrivilegeService
import kotlinx.coroutines.delay
import java.io.File

/**
 * CrosvmBackend targets hardware-assisted KVM via crosvm with virtio-blk, virtio-net, and virtio-gpu.
 * Supports both full guest disk execution and Phase 2 minimal kernel + initramfs PoC boot.
 */
class CrosvmBackend(
    private val nativeBridge: NativeVirtBridge,
    private val rootService: RootPrivilegeService,
    private val vmsBaseDir: File
) : VirtualizationBackend {

    override val capabilities = BackendCapabilities(
        backendType = VmmBackendType.KVM_CROSVM,
        supportsHardwareKvm = true,
        supportsCopyOnWriteDisk = true,
        supportedSnapshotKind = SnapshotKind.CONSISTENT_VM_STATE,
        supportsVirtioGpu = true,
        supportsPauseResume = true
    )

    private val binaryCandidates = listOf(
        "/data/user/0/com.localvm.app/files/vmm/bin/crosvm",
        "/data/data/com.localvm.app/files/vmm/bin/crosvm",
        "/data/local/tmp/localvm/bin/crosvm"
    )

    fun resolveBinary(): String? = binaryCandidates.firstOrNull { File(it).exists() }

    override fun isAvailableOnHost(): Boolean =
        resolveBinary() != null && nativeBridge.probeKvmApiVersion() == 12

    override suspend fun startVm(
        config: VmConfigModel,
        kernelPath: String,
        systemImgPath: String
    ): VmmLaunchOutcome = startVmInternal(config, kernelPath, systemImgPath, initramfsPath = null)

    suspend fun startMinimalPoc(
        config: VmConfigModel,
        kernelPath: String,
        initramfsPath: String?
    ): VmmLaunchOutcome = startVmInternal(config, kernelPath, systemImgPath = null, initramfsPath = initramfsPath)

    private suspend fun startVmInternal(
        config: VmConfigModel,
        kernelPath: String,
        systemImgPath: String?,
        initramfsPath: String?
    ): VmmLaunchOutcome {
        val bin = resolveBinary() ?: return VmmLaunchOutcome.Failed(
            LocalVmError(
                code = LocalVmErrorCode.KVM_UNAVAILABLE,
                message = "crosvm binary not provisioned on host.",
                technicalDetail = "Checked ${binaryCandidates.joinToString()}",
                recoveryGuidance = "Import an ARM64 ELF crosvm binary via VMM Binary Provisioner."
            )
        )

        if (nativeBridge.probeKvmApiVersion() != 12) {
            return VmmLaunchOutcome.Failed(
                LocalVmError(
                    code = LocalVmErrorCode.KVM_UNAVAILABLE,
                    message = "KVM is unavailable for crosvm.",
                    technicalDetail = "/dev/kvm ioctl(KVM_GET_API_VERSION) did not return 12.",
                    recoveryGuidance = "Verify device Compatibility Report before launching hardware VMs."
                )
            )
        }

        val vmDir = File(vmsBaseDir, config.id).apply { mkdirs() }
        val socketPath = File(vmDir, "crosvm.sock").absolutePath
        val pidFilePath = File(vmDir, "vmm.pid").absolutePath
        val consoleLogPath = File(vmDir, "serial_console.log").absolutePath
        File(socketPath).delete()

        val args = mutableListOf(
            "run",
            "--disable-sandbox",
            "--cpus", config.cpuCores.toString(),
            "--mem", config.ramMb.toString(),
            "--socket", socketPath,
            "--serial", "type=stdout,hardware=serial,earlycon=true"
        )

        if (!systemImgPath.isNullOrBlank()) {
            args += listOf("--rwdisk", config.userdataOverlayPath)
            args += listOf("--disk", "$systemImgPath,ro=true")
            args += listOf("--params", "console=ttyS0 earlycon=uart8250,mmio,0x3f8 androidboot.hardware=ranchu")
        } else {
            args += listOf("--params", "console=ttyS0 earlycon=uart8250,mmio,0x3f8 rdinit=/init")
        }

        if (!initramfsPath.isNullOrBlank()) {
            args += listOf("--initrd", initramfsPath)
        }

        args += kernelPath

        val exec = rootService.executeAllowlisted(
            RootOperationRequest.StartVmmDaemon(
                vmId = config.id,
                binaryPath = bin,
                args = args,
                pidFilePath = pidFilePath,
                consoleLogPath = consoleLogPath
            )
        )

        return exec.fold(
            onSuccess = { result ->
                val pid = result.stdout.trim().lineSequence().lastOrNull()?.toIntOrNull() ?: -1
                delay(250)
                if (result.exitCode == 0 && pid > 1 && nativeBridge.checkPidAlive(pid)) {
                    VmmLaunchOutcome.Started(
                        VmProcessHandle(
                            vmId = config.id,
                            pid = pid,
                            backendType = VmmBackendType.KVM_CROSVM,
                            controlSocketPath = socketPath
                        )
                    )
                } else {
                    val logTail = rootService.executeAllowlisted(
                        RootOperationRequest.ReadVmConsoleLog(config.id, consoleLogPath, 30)
                    ).getOrNull()?.stdout.orEmpty()
                    VmmLaunchOutcome.Failed(
                        LocalVmError(
                            code = LocalVmErrorCode.VM_BOOT_FAILED,
                            message = "crosvm exited before confirming live VM PID.",
                            technicalDetail = logTail.ifBlank { result.stderr.ifBlank { "exit=${result.exitCode}" } },
                            recoveryGuidance = "Inspect serial console output and /dev/kvm permissions."
                        )
                    )
                }
            },
            onFailure = { err ->
                VmmLaunchOutcome.Failed(
                    LocalVmError(
                        code = LocalVmErrorCode.ROOT_PERMISSION_DENIED,
                        message = "Privileged crosvm launch rejected.",
                        technicalDetail = err.message ?: "Unknown root error",
                        recoveryGuidance = "Verify Root authorization and allowlisted VMM path."
                    )
                )
            }
        )
    }

    override suspend fun stopVm(handle: VmProcessHandle): Result<Unit> {
        val bin = resolveBinary()
        if (bin != null && File(handle.controlSocketPath).exists()) {
            rootService.executeAllowlisted(
                RootOperationRequest.StopCrosvmBySocket(handle.vmId, bin, handle.controlSocketPath)
            )
            repeat(10) {
                delay(150)
                if (!nativeBridge.checkPidAlive(handle.pid)) {
                    return Result.success(Unit)
                }
            }
        }
        // Fallback to SIGTERM then SIGKILL if crosvm stop socket didn't exit cleanly
        rootService.executeAllowlisted(RootOperationRequest.SignalVmmProcess(handle.vmId, handle.pid, 15))
        repeat(8) {
            delay(150)
            if (!nativeBridge.checkPidAlive(handle.pid)) {
                return Result.success(Unit)
            }
        }
        return rootService.executeAllowlisted(
            RootOperationRequest.SignalVmmProcess(handle.vmId, handle.pid, 9)
        ).map { Unit }
    }

    override suspend fun pauseVm(handle: VmProcessHandle): Result<Unit> =
        rootService.executeAllowlisted(
            RootOperationRequest.SignalVmmProcess(handle.vmId, handle.pid, 19)
        ).map { Unit }

    override suspend fun resumeVm(handle: VmProcessHandle): Result<Unit> =
        rootService.executeAllowlisted(
            RootOperationRequest.SignalVmmProcess(handle.vmId, handle.pid, 18)
        ).map { Unit }

    override suspend fun isProcessAlive(pid: Int): Boolean =
        nativeBridge.checkPidAlive(pid)
}
