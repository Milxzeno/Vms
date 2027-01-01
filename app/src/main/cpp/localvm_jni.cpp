#include <jni.h>
#include <fcntl.h>
#include <signal.h>
#include <sys/ioctl.h>
#include <sys/socket.h>
#include <sys/un.h>
#include <sys/utsname.h>
#include <unistd.h>
#include <cerrno>
#include <cstdint>
#include <cstdio>
#include <cstring>
#include <fstream>
#include <string>

#ifndef KVM_GET_API_VERSION
#define KVM_GET_API_VERSION 0xAE00
#endif

#ifdef LOCALVM_HAS_RUST_VMM
extern "C" {
    int32_t localvm_rust_probe_kvm_api_version();
    bool localvm_rust_is_pid_alive(int32_t pid);
    int64_t localvm_rust_read_pid_rss_kb(int32_t pid);
    bool localvm_rust_verify_arm64_elf(const char* path);
    bool localvm_rust_verify_arm64_kernel(const char* path);
}
#endif

extern "C" JNIEXPORT jstring JNICALL
Java_com_localvm_app_core_virt_NativeVirtBridge_nativeGetMachineArch(
    JNIEnv* env,
    jobject /* thiz */
) {
    struct utsname uts{};
    if (uname(&uts) == 0) {
        return env->NewStringUTF(uts.machine);
    }
    return env->NewStringUTF("unknown");
}

extern "C" JNIEXPORT jint JNICALL
Java_com_localvm_app_core_virt_NativeVirtBridge_nativeProbeKvmApiVersion(
    JNIEnv* /* env */,
    jobject /* thiz */
) {
#ifdef LOCALVM_HAS_RUST_VMM
    return static_cast<jint>(localvm_rust_probe_kvm_api_version());
#else
    if (access("/dev/kvm", F_OK) != 0) {
        return -1;
    }
    int fd = open("/dev/kvm", O_RDWR | O_CLOEXEC);
    if (fd < 0) {
        return -errno;
    }
    int api_version = ioctl(fd, KVM_GET_API_VERSION, 0);
    close(fd);
    return static_cast<jint>(api_version);
#endif
}

extern "C" JNIEXPORT jboolean JNICALL
Java_com_localvm_app_core_virt_NativeVirtBridge_nativeCanOpenKvm(
    JNIEnv* /* env */,
    jobject /* thiz */
) {
    if (access("/dev/kvm", R_OK | W_OK) != 0) {
        return JNI_FALSE;
    }
    int fd = open("/dev/kvm", O_RDWR | O_CLOEXEC);
    if (fd < 0) {
        return JNI_FALSE;
    }
    close(fd);
    return JNI_TRUE;
}

extern "C" JNIEXPORT jboolean JNICALL
Java_com_localvm_app_core_virt_NativeVirtBridge_nativeIsPidAlive(
    JNIEnv* /* env */,
    jobject /* thiz */,
    jint pid
) {
    if (pid <= 1) {
        return JNI_FALSE;
    }
#ifdef LOCALVM_HAS_RUST_VMM
    return localvm_rust_is_pid_alive(static_cast<int32_t>(pid)) ? JNI_TRUE : JNI_FALSE;
#else
    if (kill(static_cast<pid_t>(pid), 0) == 0) {
        return JNI_TRUE;
    }
    return (errno == EPERM) ? JNI_TRUE : JNI_FALSE;
#endif
}

extern "C" JNIEXPORT jlong JNICALL
Java_com_localvm_app_core_virt_NativeVirtBridge_nativeReadPidRssKb(
    JNIEnv* /* env */,
    jobject /* thiz */,
    jint pid
) {
    if (pid <= 1) {
        return -1;
    }
#ifdef LOCALVM_HAS_RUST_VMM
    return static_cast<jlong>(localvm_rust_read_pid_rss_kb(static_cast<int32_t>(pid)));
#else
    std::ifstream status_file("/proc/" + std::to_string(pid) + "/status");
    if (!status_file.is_open()) {
        return -1;
    }
    std::string line;
    while (std::getline(status_file, line)) {
        if (line.rfind("VmRSS:", 0) == 0) {
            long long kb = -1;
            if (std::sscanf(line.c_str(), "VmRSS: %lld kB", &kb) == 1) {
                return static_cast<jlong>(kb);
            }
        }
    }
    return -1;
#endif
}

extern "C" JNIEXPORT jboolean JNICALL
Java_com_localvm_app_core_virt_NativeVirtBridge_nativeVerifyArm64ElfBinary(
    JNIEnv* env,
    jobject /* thiz */,
    jstring path
) {
    if (path == nullptr) {
        return JNI_FALSE;
    }
    const char* c_path = env->GetStringUTFChars(path, nullptr);
    if (c_path == nullptr) {
        return JNI_FALSE;
    }
#ifdef LOCALVM_HAS_RUST_VMM
    bool ok = localvm_rust_verify_arm64_elf(c_path);
#else
    bool ok = false;
    int fd = open(c_path, O_RDONLY | O_CLOEXEC);
    if (fd >= 0) {
        uint8_t hdr[20]{};
        if (read(fd, hdr, sizeof(hdr)) == sizeof(hdr)) {
            uint16_t e_machine = static_cast<uint16_t>(hdr[18]) | (static_cast<uint16_t>(hdr[19]) << 8);
            ok = (hdr[0] == 0x7F && hdr[1] == 'E' && hdr[2] == 'L' && hdr[3] == 'F' &&
                  hdr[4] == 2 && hdr[5] == 1 && e_machine == 183);
        }
        close(fd);
    }
#endif
    env->ReleaseStringUTFChars(path, c_path);
    return ok ? JNI_TRUE : JNI_FALSE;
}

extern "C" JNIEXPORT jboolean JNICALL
Java_com_localvm_app_core_virt_NativeVirtBridge_nativeVerifyArm64KernelImage(
    JNIEnv* env,
    jobject /* thiz */,
    jstring path
) {
    if (path == nullptr) {
        return JNI_FALSE;
    }
    const char* c_path = env->GetStringUTFChars(path, nullptr);
    if (c_path == nullptr) {
        return JNI_FALSE;
    }
#ifdef LOCALVM_HAS_RUST_VMM
    bool ok = localvm_rust_verify_arm64_kernel(c_path);
#else
    bool ok = false;
    int fd = open(c_path, O_RDONLY | O_CLOEXEC);
    if (fd >= 0) {
        uint8_t gzip[2]{};
        if (read(fd, gzip, 2) == 2 && gzip[0] == 0x1F && gzip[1] == 0x8B) {
            ok = true;
        } else if (lseek(fd, 0x38, SEEK_SET) == 0x38) {
            uint8_t magic[4]{};
            if (read(fd, magic, 4) == 4) {
                ok = (magic[0] == 0x41 && magic[1] == 0x52 && magic[2] == 0x4D && magic[3] == 0x64);
            }
        }
        close(fd);
    }
#endif
    env->ReleaseStringUTFChars(path, c_path);
    return ok ? JNI_TRUE : JNI_FALSE;
}

extern "C" JNIEXPORT jboolean JNICALL
Java_com_localvm_app_core_virt_NativeVirtBridge_nativeSendQmpQuit(
    JNIEnv* env,
    jobject /* thiz */,
    jstring socket_path
) {
    if (socket_path == nullptr) {
        return JNI_FALSE;
    }
    const char* c_path = env->GetStringUTFChars(socket_path, nullptr);
    if (c_path == nullptr) {
        return JNI_FALSE;
    }

    bool sent = false;
    int sock = socket(AF_UNIX, SOCK_STREAM | SOCK_CLOEXEC, 0);
    if (sock >= 0) {
        struct sockaddr_un addr{};
        addr.sun_family = AF_UNIX;
        if (std::strlen(c_path) < sizeof(addr.sun_path)) {
            std::strncpy(addr.sun_path, c_path, sizeof(addr.sun_path) - 1);
            if (connect(sock, reinterpret_cast<struct sockaddr*>(&addr), sizeof(addr)) == 0) {
                const char* qmp_caps = "{\"execute\":\"qmp_capabilities\"}\n";
                const char* qmp_quit = "{\"execute\":\"quit\"}\n";
                ssize_t w1 = write(sock, qmp_caps, std::strlen(qmp_caps));
                usleep(50000);
                ssize_t w2 = write(sock, qmp_quit, std::strlen(qmp_quit));
                sent = (w1 > 0 && w2 > 0);
            }
        }
        close(sock);
    }

    env->ReleaseStringUTFChars(socket_path, c_path);
    return sent ? JNI_TRUE : JNI_FALSE;
}
