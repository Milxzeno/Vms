package com.localvm.app.core.virt

/**
 * JNI gateway to C++ (`localvm_jni.cpp`) and Rust (`localvm_vmm_ctl`).
 * All calls guard against UnsatisfiedLinkError if native library is missing on unsupported ABIs.
 */
class NativeVirtBridge {

    companion object {
        @Volatile
        private var libraryLoaded = false

        init {
            runCatching {
                System.loadLibrary("localvm_jni")
                libraryLoaded = true
            }
        }
    }

    fun isNativeLibraryLoaded(): Boolean = libraryLoaded

    fun probeMachineArch(): String =
        if (libraryLoaded) runCatching { nativeGetMachineArch() }.getOrElse { System.getProperty("os.arch") ?: "unknown" }
        else System.getProperty("os.arch") ?: "unknown"

    fun probeKvmApiVersion(): Int =
        if (libraryLoaded) runCatching { nativeProbeKvmApiVersion() }.getOrDefault(-1) else -1

    fun probeKvmNodeReadableWritable(): Boolean =
        if (libraryLoaded) runCatching { nativeCanOpenKvm() }.getOrDefault(false) else false

    fun checkPidAlive(pid: Int): Boolean =
        if (libraryLoaded && pid > 0) runCatching { nativeIsPidAlive(pid) }.getOrDefault(false) else false

    fun readPidRssKb(pid: Int): Long =
        if (libraryLoaded && pid > 0) runCatching { nativeReadPidRssKb(pid) }.getOrDefault(-1L) else -1L

    fun verifyArm64ElfBinary(path: String): Boolean =
        if (libraryLoaded) runCatching { nativeVerifyArm64ElfBinary(path) }.getOrDefault(false) else false

    fun verifyArm64KernelImage(path: String): Boolean =
        if (libraryLoaded) runCatching { nativeVerifyArm64KernelImage(path) }.getOrDefault(false) else false

    fun sendQmpQuit(socketPath: String): Boolean =
        if (libraryLoaded) runCatching { nativeSendQmpQuit(socketPath) }.getOrDefault(false) else false

    private external fun nativeGetMachineArch(): String
    private external fun nativeProbeKvmApiVersion(): Int
    private external fun nativeCanOpenKvm(): Boolean
    private external fun nativeIsPidAlive(pid: Int): Boolean
    private external fun nativeReadPidRssKb(pid: Int): Long
    private external fun nativeVerifyArm64ElfBinary(path: String): Boolean
    private external fun nativeVerifyArm64KernelImage(path: String): Boolean
    private external fun nativeSendQmpQuit(socketPath: String): Boolean
}
