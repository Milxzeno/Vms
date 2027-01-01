use std::ffi::CStr;
use std::os::raw::c_char;

use crate::kvm_probe::probe_kvm;
use crate::vmm_process::{
    is_pid_alive, read_pid_rss_kb, verify_arm64_elf_header, verify_arm64_kernel_image,
};

#[no_mangle]
pub extern "C" fn localvm_rust_probe_kvm_api_version() -> i32 {
    probe_kvm().api_version
}

#[no_mangle]
pub extern "C" fn localvm_rust_kvm_node_exists() -> bool {
    probe_kvm().node_exists
}

#[no_mangle]
pub extern "C" fn localvm_rust_is_pid_alive(pid: i32) -> bool {
    is_pid_alive(pid)
}

#[no_mangle]
pub extern "C" fn localvm_rust_read_pid_rss_kb(pid: i32) -> i64 {
    read_pid_rss_kb(pid)
}

#[no_mangle]
pub extern "C" fn localvm_rust_verify_arm64_elf(path_ptr: *const c_char) -> bool {
    if path_ptr.is_null() {
        return false;
    }
    let c_str = unsafe { CStr::from_ptr(path_ptr) };
    c_str
        .to_str()
        .map(verify_arm64_elf_header)
        .unwrap_or(false)
}

#[no_mangle]
pub extern "C" fn localvm_rust_verify_arm64_kernel(path_ptr: *const c_char) -> bool {
    if path_ptr.is_null() {
        return false;
    }
    let c_str = unsafe { CStr::from_ptr(path_ptr) };
    c_str
        .to_str()
        .map(verify_arm64_kernel_image)
        .unwrap_or(false)
}
