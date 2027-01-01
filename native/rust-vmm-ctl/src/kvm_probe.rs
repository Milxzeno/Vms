use std::ffi::CString;

/// KVM_GET_API_VERSION ioctl constant on Linux aarch64/x86_64: _IO(0xAE, 0x00) == 0xAE00
const KVM_GET_API_VERSION: libc::c_int = 0xAE00;

#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub struct KvmHardwareProbe {
    pub node_exists: bool,
    pub api_version: i32,
    pub last_errno: i32,
}

/// Probes `/dev/kvm` directly via POSIX `open` + `ioctl(KVM_GET_API_VERSION)`.
/// Never fabricates KVM support; returns exact errno if denied or absent.
pub fn probe_kvm() -> KvmHardwareProbe {
    let path = CString::new("/dev/kvm").expect("static path");
    unsafe {
        if libc::access(path.as_ptr(), libc::F_OK) != 0 {
            return KvmHardwareProbe {
                node_exists: false,
                api_version: -1,
                last_errno: *libc::__errno(),
            };
        }

        let fd = libc::open(path.as_ptr(), libc::O_RDWR | libc::O_CLOEXEC);
        if fd < 0 {
            return KvmHardwareProbe {
                node_exists: true,
                api_version: -1,
                last_errno: *libc::__errno(),
            };
        }

        let api_ver = libc::ioctl(fd, KVM_GET_API_VERSION as libc::c_int, 0);
        let err = if api_ver < 0 { *libc::__errno() } else { 0 };
        libc::close(fd);

        KvmHardwareProbe {
            node_exists: true,
            api_version: api_ver,
            last_errno: err,
        }
    }
}
