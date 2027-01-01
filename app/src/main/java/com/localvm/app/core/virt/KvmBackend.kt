package com.localvm.app.core.virt

import java.io.File

data class KvmProbeResult(
    val deviceExists: Boolean,
    val ioctlAccessible: Boolean,
    val apiVersion: Int?,
    val detail: String
)

/**
 * KvmBackend inspects /dev/kvm capability via JNI ioctl(KVM_GET_API_VERSION).
 */
class KvmBackend(
    private val nativeBridge: NativeVirtBridge
) {
    fun probeKvmDevice(): KvmProbeResult {
        val devKvm = File("/dev/kvm")
        if (!devKvm.exists()) {
            return KvmProbeResult(
                deviceExists = false,
                ioctlAccessible = false,
                apiVersion = null,
                detail = "/dev/kvm does not exist in devtmpfs."
            )
        }

        val apiVersion = nativeBridge.probeKvmApiVersion()
        return if (apiVersion == 12) {
            KvmProbeResult(
                deviceExists = true,
                ioctlAccessible = true,
                apiVersion = apiVersion,
                detail = "/dev/kvm responded to KVM_GET_API_VERSION with version 12."
            )
        } else {
            KvmProbeResult(
                deviceExists = true,
                ioctlAccessible = false,
                apiVersion = if (apiVersion > 0) apiVersion else null,
                detail = "/dev/kvm exists, but unprivileged open/ioctl failed (code=$apiVersion). Root or SELinux policy adjustment may be required."
            )
        }
    }
}
