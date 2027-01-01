cmake_minimum_required(VERSION 3.22.1)
project(localvm_jni LANGUAGES CXX)

add_library(
    localvm_jni
    SHARED
    localvm_jni.cpp
)

find_library(log-lib log)

# Optional prebuilt Rust staticlib from cargo-ndk output if present
set(RUST_LIB_PATH "${CMAKE_CURRENT_SOURCE_DIR}/../jniLibs/${ANDROID_ABI}/liblocalvm_vmm_ctl.so")
if(EXISTS "${RUST_LIB_PATH}")
    add_library(localvm_vmm_ctl SHARED IMPORTED)
    set_target_properties(localvm_vmm_ctl PROPERTIES IMPORTED_LOCATION "${RUST_LIB_PATH}"
        IMPORTED_NO_SONAME TRUE)
    target_compile_definitions(localvm_jni PRIVATE LOCALVM_HAS_RUST_VMM=1)
    target_link_libraries(localvm_jni localvm_vmm_ctl ${log-lib})
else()
    target_link_libraries(localvm_jni ${log-lib})
endif()
