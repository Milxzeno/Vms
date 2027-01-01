package com.localvm.app.core.compat

import android.app.ActivityManager
import android.content.Context
import android.os.Build
import android.os.Environment
import android.os.StatFs
import com.localvm.app.core.model.CompatibilityCheckItem
import com.localvm.app.core.model.CompatibilityReport
import com.localvm.app.core.model.CompatibilityStatus
import com.localvm.app.core.model.VmmBackendType
import com.localvm.app.core.root.RootOperationRequest
import com.localvm.app.core.root.RootPrivilegeService
import com.localvm.app.core.virt.KvmBackend
import com.localvm.app.core.virt.NativeVirtBridge
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import java.io.FileInputStream
import java.util.zip.GZIPInputStream

/**
 * Hardware Compatibility Checker (Phase 1 Core Deliverable).
 * Strictly verifies CPU arch, ARM64 ABI, EL2/hypervisor indicators, kernel KVM config,
 * /dev/kvm node + ioctl(KVM_GET_API_VERSION), permissions, RAM, storage, and virtual GPU nodes.
 * Never assumes Root == KVM.
 */
class HardwareCompatibilityChecker(
    private val context: Context,
    private val rootService: RootPrivilegeService,
    private val nativeBridge: NativeVirtBridge,
    private val kvmBackend: KvmBackend
) {
    suspend fun runFullAssessment(): CompatibilityReport = withContext(Dispatchers.IO) {
        val checks = mutableListOf<CompatibilityCheckItem>()

        // 1. CPU Architecture & ARM64 support
        val supportedAbis = Build.SUPPORTED_ABIS.toList()
        val nativeArch = nativeBridge.probeMachineArch().ifBlank { System.getProperty("os.arch") ?: "unknown" }
        val isArm64 = supportedAbis.contains("arm64-v8a") || nativeArch.contains("aarch64", ignoreCase = true)
        checks += CompatibilityCheckItem(
            id = "cpu_arm64",
            title = "CPU Architecture & ARM64 Support",
            status = if (isArm64) CompatibilityStatus.SUPPORTED else CompatibilityStatus.UNSUPPORTED,
            observedValue = "$nativeArch (${supportedAbis.joinToString(", ")})",
            detail = if (isArm64) "64-bit ARMv8/ARMv9 host detected; matches AOSP ARM64 guest target."
            else "Host is not ARM64. Hardware-assisted ARM64 KVM guests require an aarch64 host.",
            remediation = if (isArm64) null else "Use an ARM64 physical Android device."
        )

        // 2. Root Availability (never equated to KVM)
        val rootStatus = rootService.verifyRootAvailability()
        checks += CompatibilityCheckItem(
            id = "root_access",
            title = "Root Privileged Access",
            status = when {
                rootStatus.isRootGranted -> CompatibilityStatus.SUPPORTED
                rootStatus.suBinaryFound -> CompatibilityStatus.REQUIRES_CONFIGURATION
                else -> CompatibilityStatus.UNSUPPORTED
            },
            observedValue = if (rootStatus.isRootGranted) "Granted (${rootStatus.suBinaryPath})" else (rootStatus.suBinaryPath ?: "No su binary"),
            detail = if (rootStatus.isRootGranted) "Authorized uid=0 via allowlisted RootPrivilegeService. SELinux=${rootStatus.selinuxMode}."
            else (rootStatus.error?.message ?: "Root privilege unavailable."),
            remediation = rootStatus.error?.recoveryGuidance
        )

        // 3. KVM Device Node & ioctl(KVM_GET_API_VERSION)
        val kvmProbe = kvmBackend.probeKvmDevice()
        val kvmStatViaRoot = if (rootStatus.isRootGranted) {
            rootService.executeAllowlisted(RootOperationRequest.InspectKvmDeviceNode).getOrNull()
        } else null

        val kvmStatus = when {
            kvmProbe.deviceExists && kvmProbe.ioctlAccessible && kvmProbe.apiVersion == 12 -> CompatibilityStatus.SUPPORTED
            kvmProbe.deviceExists && !kvmProbe.ioctlAccessible && rootStatus.isRootGranted -> CompatibilityStatus.REQUIRES_CONFIGURATION
            kvmProbe.deviceExists -> CompatibilityStatus.PARTIALLY_SUPPORTED
            else -> CompatibilityStatus.UNSUPPORTED
        }
        checks += CompatibilityCheckItem(
            id = "kvm_device",
            title = "/dev/kvm Device & Kernel IOCTL",
            status = kvmStatus,
            observedValue = buildString {
                append(if (kvmProbe.deviceExists) "Present" else "Absent")
                if (kvmProbe.apiVersion != null) append(" · API v${kvmProbe.apiVersion}")
                if (kvmStatViaRoot != null && kvmStatViaRoot.exitCode == 0) append(" · mode ${kvmStatViaRoot.stdout.trim()}")
            },
            detail = kvmProbe.detail,
            remediation = when (kvmStatus) {
                CompatibilityStatus.SUPPORTED -> null
                CompatibilityStatus.REQUIRES_CONFIGURATION -> "Verify SELinux policy / permissions on /dev/kvm for the privileged VMM process."
                else -> "Kernel does not expose /dev/kvm. Boot a kernel compiled with CONFIG_KVM=y and EL2 unlocked."
            }
        )

        // 4. Kernel Config (/proc/config.gz) & EL2 / Hypervisor Probes
        val kernelConfigResult = inspectProcConfigGz()
        val hypLogs = if (rootStatus.isRootGranted) {
            rootService.executeAllowlisted(RootOperationRequest.InspectKernelHypLogs).getOrNull()?.stdout?.trim()
        } else null
        val dtHypPresent = File("/sys/firmware/devicetree/base/hypervisor").exists() ||
            File("/sys/hypervisor").exists()

        val el2Label = when {
            kvmProbe.ioctlAccessible -> "EL2 / KVM Hyp Active"
            dtHypPresent -> "Hypervisor node present in sysfs"
            !hypLogs.isNullOrBlank() -> "Kernel hyp log indicators found"
            else -> "Not exposed / EL2 locked by firmware"
        }
        val el2Status = when {
            kvmProbe.ioctlAccessible -> CompatibilityStatus.SUPPORTED
            kernelConfigResult == true || dtHypPresent -> CompatibilityStatus.PARTIALLY_SUPPORTED
            kernelConfigResult == null && !rootStatus.isRootGranted -> CompatibilityStatus.UNKNOWN
            else -> CompatibilityStatus.UNSUPPORTED
        }
        checks += CompatibilityCheckItem(
            id = "el2_hypervisor",
            title = "EL2 / Hypervisor & Kernel KVM Config",
            status = el2Status,
            observedValue = el2Label,
            detail = buildString {
                append("CONFIG_KVM=")
                append(when (kernelConfigResult) {
                    true -> "y"
                    false -> "not enabled"
                    null -> "unreadable (/proc/config.gz absent)"
                })
                if (!hypLogs.isNullOrBlank()) append(" · dmesg matched hyp/kvm entries")
            },
            remediation = if (el2Status == CompatibilityStatus.SUPPORTED) null else
                "Stock vendor bootloaders often drop out of EL2 into EL1 before Linux boots, preventing KVM initialization even with Root."
        )

        // 5. Available RAM
        val memInfo = ActivityManager.MemoryInfo()
        val am = context.getSystemService(Context.ACTIVITY_SERVICE) as ActivityManager
        am.getMemoryInfo(memInfo)
        val totalRamMb = memInfo.totalMem / (1024L * 1024L)
        val availRamMb = memInfo.availMem / (1024L * 1024L)
        val ramStatus = when {
            totalRamMb >= 6144 && availRamMb >= 2048 -> CompatibilityStatus.SUPPORTED
            totalRamMb >= 4096 && availRamMb >= 1024 -> CompatibilityStatus.PARTIALLY_SUPPORTED
            else -> CompatibilityStatus.UNSUPPORTED
        }
        checks += CompatibilityCheckItem(
            id = "host_ram",
            title = "Host Memory (RAM)",
            status = ramStatus,
            observedValue = "${availRamMb} MB free / ${totalRamMb} MB total",
            detail = "AOSP ARM64 guest instances typically require at least 1536–2048 MB RAM plus host headroom.",
            remediation = if (ramStatus == CompatibilityStatus.SUPPORTED) null else "Close background host applications or reduce guest RAM allocation."
        )

        // 6. Available Storage
        val statFs = StatFs(Environment.getDataDirectory().absolutePath)
        val availStorageGb = statFs.availableBytes / (1024.0 * 1024.0 * 1024.0)
        val storageStatus = when {
            availStorageGb >= 12.0 -> CompatibilityStatus.SUPPORTED
            availStorageGb >= 5.0 -> CompatibilityStatus.PARTIALLY_SUPPORTED
            else -> CompatibilityStatus.UNSUPPORTED
        }
        checks += CompatibilityCheckItem(
            id = "host_storage",
            title = "Internal Storage Capacity",
            status = storageStatus,
            observedValue = String.format("%.2f GB free", availStorageGb),
            detail = "Base read-only AOSP system image + per-VM CoW userdata overlay requires >= 8–12 GB free.",
            remediation = if (storageStatus == CompatibilityStatus.SUPPORTED) null else "Free internal storage before registering guest images."
        )

        // 7. Virtual GPU / DRM Render Node
        val hasRenderNode = File("/dev/dri/renderD128").exists() || File("/dev/kgsl-3d0").exists()
        checks += CompatibilityCheckItem(
            id = "virtual_gpu",
            title = "Graphics Acceleration / Render Node",
            status = if (File("/dev/dri/renderD128").exists()) CompatibilityStatus.SUPPORTED
            else if (hasRenderNode) CompatibilityStatus.PARTIALLY_SUPPORTED
            else CompatibilityStatus.REQUIRES_CONFIGURATION,
            observedValue = when {
                File("/dev/dri/renderD128").exists() -> "/dev/dri/renderD128 present"
                File("/dev/kgsl-3d0").exists() -> "Adreno KGSL present (software SwiftShader/llvmpipe fallback)"
                else -> "No DRM render node"
            },
            detail = "Hardware virtio-gpu (virgl) requires DRM/GBM support; otherwise Guest Display falls back to software rendering.",
            remediation = "Software virtio-gpu rendering remains available if DRM render nodes are absent."
        )

        // 8. VMM Binary Availability (crosvm / qemu-system-aarch64)
        val crosvmPresent = listOf(
            "/data/local/tmp/localvm/bin/crosvm",
            "${context.filesDir.absolutePath}/vmm/bin/crosvm"
        ).any { File(it).exists() }
        val qemuPresent = listOf(
            "/data/local/tmp/localvm/bin/qemu-system-aarch64",
            "${context.filesDir.absolutePath}/vmm/bin/qemu-system-aarch64"
        ).any { File(it).exists() }

        val vmmStatus = when {
            crosvmPresent || qemuPresent -> CompatibilityStatus.SUPPORTED
            else -> CompatibilityStatus.REQUIRES_CONFIGURATION
        }
        checks += CompatibilityCheckItem(
            id = "vmm_binary",
            title = "Virtual Machine Monitor Binary",
            status = vmmStatus,
            observedValue = when {
                crosvmPresent && qemuPresent -> "crosvm + qemu-system-aarch64"
                crosvmPresent -> "crosvm"
                qemuPresent -> "qemu-system-aarch64"
                else -> "Not provisioned yet (Phase 2)"
            },
            detail = "LocalVM invokes an isolated, checksum-verified crosvm or QEMU VMM binary for guest execution.",
            remediation = if (vmmStatus == CompatibilityStatus.SUPPORTED) null else "Provision verified crosvm or qemu-system-aarch64 binary into app VMM bin directory."
        )

        val canHardwareVm = isArm64 && rootStatus.isRootGranted && kvmProbe.deviceExists && kvmProbe.ioctlAccessible
        val canSoftwareFallback = isArm64 && rootStatus.isRootGranted && qemuPresent

        val selectedBackend = when {
            canHardwareVm && crosvmPresent -> VmmBackendType.KVM_CROSVM
            canHardwareVm -> VmmBackendType.KVM_QEMU
            canSoftwareFallback -> VmmBackendType.QEMU_TCG_FALLBACK
            else -> VmmBackendType.NONE
        }

        val overall = when {
            canHardwareVm && vmmStatus == CompatibilityStatus.SUPPORTED && ramStatus != CompatibilityStatus.UNSUPPORTED && storageStatus != CompatibilityStatus.UNSUPPORTED ->
                CompatibilityStatus.SUPPORTED
            canHardwareVm -> CompatibilityStatus.REQUIRES_CONFIGURATION
            isArm64 && rootStatus.isRootGranted && (kvmProbe.deviceExists || qemuPresent) ->
                CompatibilityStatus.PARTIALLY_SUPPORTED
            else -> CompatibilityStatus.UNSUPPORTED
        }

        CompatibilityReport(
            generatedAtEpochMs = System.currentTimeMillis(),
            overallStatus = overall,
            selectedBackend = selectedBackend,
            canCreateHardwareVm = canHardwareVm,
            canRunSoftwareFallback = canSoftwareFallback,
            cpuArchitecture = nativeArch,
            isArm64 = isArm64,
            hasRootAccess = rootStatus.isRootGranted,
            el2Status = el2Label,
            kvmDevicePresent = kvmProbe.deviceExists,
            kvmApiVersion = kvmProbe.apiVersion,
            totalRamMb = totalRamMb,
            availableRamMb = availRamMb,
            availableStorageGb = availStorageGb,
            checks = checks
        )
    }

    private fun inspectProcConfigGz(): Boolean? {
        val file = File("/proc/config.gz")
        if (!file.exists() || !file.canRead()) return null
        return runCatching {
            GZIPInputStream(FileInputStream(file)).bufferedReader().useLines { lines ->
                lines.any { it.trim() == "CONFIG_KVM=y" }
            }
        }.getOrNull()
    }
}
