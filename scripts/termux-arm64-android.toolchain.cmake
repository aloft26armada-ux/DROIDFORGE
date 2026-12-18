# CMake toolchain file for compiling Android arm64-v8a native libraries on ARM64 Linux / Termux.
# Uses native ARM64 host compilers (clang/clang++/lld/llvm-*) with the Android NDK target sysroot.

# Use Linux platform module so CMake does not require a host-matched x86_64 Android NDK directory,
# while still targeting aarch64-linux-android24 via Clang --target and NDK sysroot.
set(CMAKE_SYSTEM_NAME Linux)
set(CMAKE_SYSTEM_PROCESSOR aarch64)
set(CMAKE_ANDROID_ARCH_ABI arm64-v8a)
set(ANDROID_ABI arm64-v8a)
set(ANDROID_PLATFORM android-24)
set(ANDROID_PLATFORM_LEVEL 24)
set(ANDROID TRUE)

set(_TERMUX_BIN_HINTS
    "/data/data/com.termux/files/usr/bin"
    "/usr/bin"
)

find_program(TERMUX_CLANG NAMES clang PATHS ${_TERMUX_BIN_HINTS} NO_CMAKE_FIND_ROOT_PATH REQUIRED)
find_program(TERMUX_CLANGXX NAMES clang++ PATHS ${_TERMUX_BIN_HINTS} NO_CMAKE_FIND_ROOT_PATH REQUIRED)
find_program(TERMUX_AR NAMES llvm-ar ar PATHS ${_TERMUX_BIN_HINTS} NO_CMAKE_FIND_ROOT_PATH REQUIRED)
find_program(TERMUX_RANLIB NAMES llvm-ranlib ranlib PATHS ${_TERMUX_BIN_HINTS} NO_CMAKE_FIND_ROOT_PATH REQUIRED)
find_program(TERMUX_NM NAMES llvm-nm nm PATHS ${_TERMUX_BIN_HINTS} NO_CMAKE_FIND_ROOT_PATH REQUIRED)
find_program(TERMUX_OBJCOPY NAMES llvm-objcopy objcopy PATHS ${_TERMUX_BIN_HINTS} NO_CMAKE_FIND_ROOT_PATH REQUIRED)
find_program(TERMUX_STRIP NAMES llvm-strip strip PATHS ${_TERMUX_BIN_HINTS} NO_CMAKE_FIND_ROOT_PATH REQUIRED)

set(CMAKE_C_COMPILER "${TERMUX_CLANG}" CACHE FILEPATH "" FORCE)
set(CMAKE_CXX_COMPILER "${TERMUX_CLANGXX}" CACHE FILEPATH "" FORCE)
set(CMAKE_ASM_COMPILER "${TERMUX_CLANG}" CACHE FILEPATH "" FORCE)
set(CMAKE_AR "${TERMUX_AR}" CACHE FILEPATH "" FORCE)
set(CMAKE_RANLIB "${TERMUX_RANLIB}" CACHE FILEPATH "" FORCE)
set(CMAKE_NM "${TERMUX_NM}" CACHE FILEPATH "" FORCE)
set(CMAKE_OBJCOPY "${TERMUX_OBJCOPY}" CACHE FILEPATH "" FORCE)
set(CMAKE_STRIP "${TERMUX_STRIP}" CACHE FILEPATH "" FORCE)

set(CMAKE_C_COMPILER_TARGET aarch64-linux-android24)
set(CMAKE_CXX_COMPILER_TARGET aarch64-linux-android24)
set(CMAKE_ASM_COMPILER_TARGET aarch64-linux-android24)

if(DEFINED TERMUX_NDK_SYSROOT AND EXISTS "${TERMUX_NDK_SYSROOT}/usr/include")
    set(CMAKE_SYSROOT "${TERMUX_NDK_SYSROOT}")
    set(CMAKE_FIND_ROOT_PATH "${TERMUX_NDK_SYSROOT}")
endif()

# Match official Android NDK android.toolchain.cmake section splitting & GC flags so unreferenced
# client-side libX11 functions inside libxkbcomp.a are garbage-collected before --no-undefined checks.
set(_COMMON_FLAGS "-DANDROID -fPIC -fdata-sections -ffunction-sections -funwind-tables -Qunused-arguments")
# -nostdlib++ matches libXlorie's runtime-free C++ build and prevents CMake's C++ compiler check
# from failing on missing -lc++ (NDK ships libc++_static.a / libc++_shared.so, not libc++.so).
set(_LINK_FLAGS "-fuse-ld=lld -nostdlib++ -Qunused-arguments -Wl,--gc-sections -Wl,--build-id=sha1")

if(DEFINED TERMUX_NDK_SYSROOT AND EXISTS "${TERMUX_NDK_SYSROOT}/usr/lib/aarch64-linux-android/24")
    set(_LINK_FLAGS "${_LINK_FLAGS} -L${TERMUX_NDK_SYSROOT}/usr/lib/aarch64-linux-android/24 -L${TERMUX_NDK_SYSROOT}/usr/lib/aarch64-linux-android")
endif()

if(DEFINED TERMUX_NDK_RUNTIME_LIB_DIRS)
    foreach(_rt_dir ${TERMUX_NDK_RUNTIME_LIB_DIRS})
        if(EXISTS "${_rt_dir}")
            set(_LINK_FLAGS "${_LINK_FLAGS} -L${_rt_dir}")
        endif()
    endforeach()
endif()

set(_CXX_FLAGS "${_COMMON_FLAGS}")
if(DEFINED TERMUX_NDK_SYSROOT AND EXISTS "${TERMUX_NDK_SYSROOT}/usr/include/c++/v1")
    set(_CXX_FLAGS "${_CXX_FLAGS} -nostdinc++ -isystem ${TERMUX_NDK_SYSROOT}/usr/include/c++/v1")
endif()

set(CMAKE_C_FLAGS_INIT "${_COMMON_FLAGS}")
set(CMAKE_CXX_FLAGS_INIT "${_CXX_FLAGS}")
set(CMAKE_ASM_FLAGS_INIT "-DANDROID -fPIC -Qunused-arguments")
set(CMAKE_SHARED_LINKER_FLAGS_INIT "${_LINK_FLAGS}")
set(CMAKE_EXE_LINKER_FLAGS_INIT "${_LINK_FLAGS}")
set(CMAKE_MODULE_LINKER_FLAGS_INIT "${_LINK_FLAGS}")

# Host programs and find_package(Python3/BISON) must search the host environment, not NDK sysroot
set(CMAKE_FIND_ROOT_PATH_MODE_PROGRAM NEVER)
set(CMAKE_FIND_ROOT_PATH_MODE_LIBRARY ONLY)
set(CMAKE_FIND_ROOT_PATH_MODE_INCLUDE ONLY)
set(CMAKE_FIND_ROOT_PATH_MODE_PACKAGE NEVER)
