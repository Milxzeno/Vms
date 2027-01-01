use std::fs::File;
use std::io::{BufRead, BufReader, Read, Seek, SeekFrom};

/// Checks whether a VMM process PID is alive via `kill(pid, 0)`.
pub fn is_pid_alive(pid: i32) -> bool {
    if pid <= 1 {
        return false;
    }
    unsafe {
        let rc = libc::kill(pid as libc::pid_t, 0);
        if rc == 0 {
            true
        } else {
            *libc::__errno() == libc::EPERM
        }
    }
}

/// Reads VmRSS in KiB from `/proc/<pid>/status`. Returns -1 if process exited or unreadable.
pub fn read_pid_rss_kb(pid: i32) -> i64 {
    if pid <= 1 {
        return -1;
    }
    let path = format!("/proc/{pid}/status");
    let Ok(file) = File::open(path) else {
        return -1;
    };
    let reader = BufReader::new(file);
    for line in reader.lines().map_while(Result::ok) {
        if let Some(rest) = line.strip_prefix("VmRSS:") {
            let num = rest
                .split_whitespace()
                .next()
                .and_then(|s| s.parse::<i64>().ok());
            if let Some(kb) = num {
                return kb;
            }
        }
    }
    -1
}

/// Validates ELF64 little-endian AArch64 (e_machine == 183 / 0xB7) executable/shared header.
pub fn verify_arm64_elf_header(path: &str) -> bool {
    let Ok(mut file) = File::open(path) else {
        return false;
    };
    let mut header = [0u8; 20];
    if file.read_exact(&mut header).is_err() {
        return false;
    }
    // ELF magic: 0x7F 'E' 'L' 'F', EI_CLASS=2 (64-bit), EI_DATA=1 (LE)
    if header[0..4] != [0x7F, b'E', b'L', b'F'] || header[4] != 2 || header[5] != 1 {
        return false;
    }
    let e_machine = u16::from_le_bytes([header[18], header[19]]);
    e_machine == 183
}

/// Validates uncompressed ARM64 Linux kernel `Image` magic ("ARM\x64" == 0x644d5241 at offset 0x38)
/// or gzip-compressed `Image.gz` header (0x1f 0x8b).
pub fn verify_arm64_kernel_image(path: &str) -> bool {
    let Ok(mut file) = File::open(path) else {
        return false;
    };
    let mut magic2 = [0u8; 2];
    if file.read_exact(&mut magic2).is_err() {
        return false;
    }
    // Gzip header (Image.gz)
    if magic2 == [0x1F, 0x8B] {
        return true;
    }
    if file.seek(SeekFrom::Start(0x38)).is_err() {
        return false;
    }
    let mut arm64_magic = [0u8; 4];
    if file.read_exact(&mut arm64_magic).is_err() {
        return false;
    }
    arm64_magic == [0x41, 0x52, 0x4D, 0x64]
}
