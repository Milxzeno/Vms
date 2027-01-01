package com.localvm.app.core.virt

import com.localvm.app.core.model.LocalVmError
import com.localvm.app.core.model.LocalVmErrorCode
import com.localvm.app.core.model.SnapshotKind
import com.localvm.app.core.model.VmConfigModel
import com.localvm.app.core.model.VmmBackendType
import com.localvm.app.core.net.NetworkManager
import com.localvm.app.core.root.RootOperationRequest
import com.localvm.app.core.root.RootPrivilegeService
import kotlinx.coroutines.delay
import java.io.File
import java.util.concurrent.atomic.AtomicInteger

/**
 * QemuBackend supports KVM acceleration (-accel kvm) or explicit TCG software emulation fallback
 * (-accel tcg) when hardware virtualization is unavailable.
 * Implements loopback RFB display (-vnc 127.0.0.1:<portOffset>), isolated virtio-net, and QMP quit shutdown.
 */
class QemuBackend(
    private val nativeBridge: NativeVirtBridge,
    private val rootService: RootPrivilegeService,
    private val vmsBaseDir: File,
    private val networkManager: NetworkManager = NetworkManager()
) : VirtualizationBackend {

    private val nextDisplayOffset = AtomicInteger(1)

    override val capabilities: BackendCapabilities
        get() {
            val kvmReady = nativeBridge.probeKvmApiVersion() == 12
            return BackendCapabilities(
                backendType = if (kvmReady) VmmBackendType.KVM_QEMU else VmmBackendType.QEMU_TCG_FALLBACK,
                supportsHardwareKvm = kvmReady,
                supportsCopyOnWriteDisk = true,
                supportedSnapshotKind = SnapshotKind.DISK_ONLY,
                supportsVirtioGpu = true,
                supportsPauseResume = true
            )
        }

    private val binaryCandidates = listOf(
        "/data/user/0/com.localvm.app/files/vmm/bin/qemu-system-aarch64",
        "/data/data/com.localvm.app/files/vmm/bin/qemu-system-aarch64",
        "/data/local/tmp/localvm/bin/qemu-system-aarch64"
    )

    fun resolveBinary(): String? = binaryCandidates.firstOrNull { File(it).exists() }

    override fun isAvailableOnHost(): Boolean = resolveBinary() != null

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
                message = "qemu-system-aarch64 binary not provisioned.",
                technicalDetail = "Checked ${binaryCandidates.joinToString()}",
                recoveryGuidance = "Import an ARM64 ELF qemu-system-aarch64 binary via VMM Binary Provisioner."
            )
        )

        val kvmReady = nativeBridge.probeKvmApiVersion() == 12
        val accelArg = if (kvmReady) "kvm" else "tcg,thread=multi"
        val cpuArg = if (kvmReady) "host" else "cortex-a72"

        val vmDir = File(vmsBaseDir, config.id).apply { mkdirs() }
        val qmpSocket = File(vmDir, "qmp.sock").absolutePath
        val pidFilePath = File(vmDir, "vmm.pid").absolutePath
        val consoleLogPath = File(vmDir, "serial_console.log").absolutePath
        File(qmpSocket).delete()

        val displayOffset = if (!systemImgPath.isNullOrBlank()) nextDisplayOffset.getAndIncrement() else null
        val vncPort = displayOffset?.let { 5900 + it }

        val args = mutableListOf(
            "-machine", "virt,accel=$accelArg",
            "-cpu", cpuArg,
            "-smp", config.cpuCores.toString(),
            "-m", config.ramMb.toString(),
            "-kernel", kernelPath,
            "-serial", "stdio",
            "-qmp", "unix:$qmpSocket,server,nowait"
        )

        if (!initramfsPath.isNullOrBlank()) {
            args += listOf("-initrd", initramfsPath)
        }

        if (!systemImgPath.isNullOrBlank() && displayOffset != null) {
            val netPolicy = networkManager.buildPolicyForVm(config.id, config.networkMode)
            args += networkManager.buildQemuNetworkArgs(netPolicy)
            args += listOf(
                "-device", "virtio-gpu-pci,xres=${config.displayWidth},yres=${config.displayHeight}",
                "-vnc", "127.0.0.1:$displayOffset",
                "-drive", "file=$systemImgPath,if=virtio,format=raw,readonly=on",
                "-drive", "file=${config.userdataOverlayPath},if=virtio,format=raw",
                "-append", "console=ttyAMA0 earlycon=pl011,0x09000000 androidboot.hardware=ranchu"
            )
        } else {
            args += listOf(
                "-nographic",
                "-append", "console=ttyAMA0 earlycon=pl011,0x09000000 rdinit=/init"
            )
        }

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
            onSuccess = { res ->
                val pid = res.stdout.trim().lineSequence().lastOrNull()?.toIntOrNull() ?: -1
                delay(300)
                if (res.exitCode == 0 && pid > 1 && nativeBridge.checkPidAlive(pid)) {
                    VmmLaunchOutcome.Started(
                        VmProcessHandle(
                            vmId = config.id,
                            pid = pid,
                            backendType = capabilities.backendType,
                            controlSocketPath = qmpSocket,
                            consoleLogPath = consoleLogPath,
                            vncLoopbackPort = vncPort
                        )
                    )
                } else {
                    val logTail = rootService.executeAllowlisted(
                        RootOperationRequest.ReadVmConsoleLog(config.id, consoleLogPath, 30)
                    ).getOrNull()?.stdout.orEmpty()
                    VmmLaunchOutcome.Failed(
                        LocalVmError(
                            code = LocalVmErrorCode.VM_BOOT_FAILED,
                            message = "QEMU exited before confirming an active VM PID.",
                            technicalDetail = logTail.ifBlank { res.stderr.ifBlank { "exit=${res.exitCode}" } },
                            recoveryGuidance = "Check ARM64 kernel Image, QEMU shared libraries, and RAM headroom."
                        )
                    )
                }
            },
            onFailure = { err ->
                VmmLaunchOutcome.Failed(
                    LocalVmError(
                        code = LocalVmErrorCode.ROOT_PERMISSION_DENIED,
                        message = "Failed to start QEMU via RootPrivilegeService.",
                        technicalDetail = err.message ?: "Root error",
                        recoveryGuidance = "Verify Root authorization."
                    )
                )
            }
        )
    }

    override suspend fun stopVm(handle: VmProcessHandle): Result<Unit> {
        if (nativeBridge.sendQmpQuit(handle.controlSocketPath)) {
            repeat(10) {
                delay(150)
                if (!nativeBridge.checkPidAlive(handle.pid)) {
                    return Result.success(Unit)
                }
            }
        }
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
