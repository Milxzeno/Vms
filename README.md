# LocalVM — Root-Based Local Android Virtualization Platform

LocalVM is a native Android application and Rust/C++ virtualization stack designed to run independent **AOSP ARM64 Android Guest OS** instances locally on a rooted physical Android device using Linux KVM (when supported by device hardware, EL2, and kernel) with `crosvm` or `QEMU` VMM backends.

> **Important Platform & Verification Notice**
> - This repository implements **Phases 1–8** of the LocalVM native Android + Rust/C++ codebase (`HardwareCompatibilityChecker`, `RootPrivilegeService`, `VmmBinaryManager`, `PocCoordinator`, `GuestManager`, `NetworkManager`, `GuestDisplayClient`, `SnapshotManager`, `VmManager`, `StorageManager`, Room 6-entity DB, and Jetpack Compose UI).
> - **Root access alone does NOT guarantee KVM availability.** Many retail Android devices lock EL2 at bootloader/firmware level, run TrustZone/hypervisor configurations that block `/dev/kvm`, or omit `CONFIG_KVM` in the vendor kernel.
> - **AVF (`android.system.virtualizationservice`) is NOT used** because AVF system APIs are restricted to privileged platform-signed apps and Microdroid is a minimal payload VM rather than a full Android Guest OS.
> - **Hardware Verification**: Native execution and AOSP Guest boot must be compiled with Android NDK + `cargo-ndk` and verified on a physical rooted ARM64 Android device. No virtualization execution claims are fabricated.

## Download the APK

Every push to `main` builds a debug APK in GitHub Actions. Open **Actions → Build APK → latest successful run** and download `LocalVM-debug-apk` from **Artifacts** (GitHub sign-in required).

---

## 1. System Architecture

```
+-------------------------------------------------------------------------+
| A. Application Layer (Kotlin + Jetpack Compose + Material 3)            |
|    Dashboard | Compatibility Report | Phase 2 PoC | Guest Display (RFB) |
|    Virtual Phones | Images | Snapshots | Resource Monitor | Settings    |
+-----------------------------------+-------------------------------------+
                                    | StateFlow / ViewModels / Coroutines
+-----------------------------------v-------------------------------------+
| B. VM Manager, Scheduler & Display Client (Kotlin)                      |
|    - Lifecycle FSM: CREATED -> CONFIGURED -> STARTING -> RUNNING ->     |
|      PAUSED -> STOPPING -> STOPPED -> DELETED (+ ERROR / RECOVERY)      |
|    - ResourceScheduler: RAM, CPU (/proc/stat), Storage, Thermal         |
|    - GuestDisplayClient: 127.0.0.1 loopback RFB 3.8 + touch/key input   |
+--------+--------------------------+--------------------------+----------+
         |                          |                          |
         v                          v                          v
+-----------------+     +-----------------------+     +-------------------+
| C. Root Service |     | E. Guest, Net & Disk  |     | Room Database     |
| - su detection  |     | - GuestManager (AOSP) |     | - VirtualMachine  |
| - Strict Cmd    |     | - NetworkManager      |     | - Snapshot        |
|   Allowlist     |     |   (NAT/Host/Airgap)   |     | - GuestImage      |
| - Path Sandbox  |     | - StorageManager(CoW) |     | - VMResource      |
| - Audit Logger  |     | - SnapshotManager     |     | - VMEvent         |
+--------+--------+     +-----------+-----------+     | - VMConfiguration |
         |                          |                 +-------------------+
         +-------------+------------+
                       | JNI (localvm_jni.cpp)
+----------------------v--------------------------------------------------+
| D. Native Virtualization Engine (C++ JNI + Rust `localvm_vmm_ctl`)      |
|    Interface: VirtualizationBackend                                     |
|    - KvmBackend    (/dev/kvm ioctl probe & KVM capability inspection)   |
|    - CrosvmBackend (virtio-blk, virtio-net, detached daemon, stop sock) |
|    - QemuBackend   (KVM/TCG, virtio-gpu-pci, loopback RFB, QMP quit)    |
+-------------------------------------------------------------------------+
```

---

## 2. Development & Testing Instructions (Phases 1–8)

### Prerequisites
- Android Studio Ladybug / Meerkat or newer with **Android SDK 35** (minSdk 29 / Android 10+).
- **Android NDK r27+** and CMake 3.22.1+.
- **Rust toolchain** (`rustup target add aarch64-linux-android`) + `cargo-ndk` (`cargo install cargo-ndk`).
- A **physical rooted ARM64 Android device** (Magisk / KernelSU / APatch) connected via ADB.

### Step 1: Cross-Compile Rust Native Virtualization Crate
```bash
cd native/rust-vmm-ctl
cargo ndk -t arm64-v8a -o ../../app/src/main/jniLibs build --release
```

### Step 2: Build & Install the Android APK
```bash
# requires Gradle 8.9 (no wrapper committed)
gradle assembleDebug
adb install -r app/build/outputs/apk/debug/app-debug.apk
```

### Step 3: Phase-by-Phase On-Device Verification
1. **Phase 1 (Compatibility)**: Open **Compatibility Report** to verify `uname -m`, `/dev/kvm` `ioctl(KVM_GET_API_VERSION)`, EL2/hypervisor probes, Root allowlist, RAM, and storage.
2. **Phase 2 (VMM PoC)**: Open **Dashboard -> Phase 2 PoC**, import an ELF64 ARM64 `crosvm` or `qemu-system-aarch64` binary + ARM64 Linux kernel `Image` (+ optional `initramfs.cpio.gz`), start the PoC VM to inspect live PID, `VmRSS`, and serial console output, then click **Validate Shutdown**.
3. **Phase 3–4 (AOSP Guest & Display)**: Register an AOSP ARM64 `kernel` + `system.img` bundle under **Images**, create a VM via the 8-step wizard, start it, and open **Display** to attach to the `127.0.0.1` RFB framebuffer with touch and key forwarding.
4. **Phase 5–8 (Multi-Instance, Snapshots, Recovery)**: Monitor live `/proc/stat` CPU and per-VM RSS under **Monitor**, clone or snapshot stopped instances, test crash recovery (`Recover`), and export metadata backups under **Settings**.
