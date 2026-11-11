cmake_minimum_required(VERSION 3.22.1)
project(endoscope C CXX)

set(TP ${CMAKE_CURRENT_SOURCE_DIR}/third_party)

# ---------------------------------------------------------------------------
# libusb (LGPL-2.1) — built as a separate shared library so it can be replaced.
# ---------------------------------------------------------------------------
add_library(usb-1.0 SHARED
        ${TP}/libusb/libusb/core.c
        ${TP}/libusb/libusb/descriptor.c
        ${TP}/libusb/libusb/hotplug.c
        ${TP}/libusb/libusb/io.c
        ${TP}/libusb/libusb/sync.c
        ${TP}/libusb/libusb/strerror.c
        ${TP}/libusb/libusb/os/linux_usbfs.c
        ${TP}/libusb/libusb/os/events_posix.c
        ${TP}/libusb/libusb/os/threads_posix.c
        ${TP}/libusb/libusb/os/linux_netlink.c)
target_include_directories(usb-1.0
        PRIVATE ${TP}/libusb/android ${TP}/libusb/libusb/os
        PUBLIC ${TP}/libusb/libusb)
target_compile_options(usb-1.0 PRIVATE -fvisibility=hidden -pthread -w)
target_link_libraries(usb-1.0 log)

# ---------------------------------------------------------------------------
# libuvc (BSD) — static, we do our own MJPEG decoding.
# ---------------------------------------------------------------------------
add_library(uvc STATIC
        ${TP}/libuvc/src/ctrl.c
        ${TP}/libuvc/src/ctrl-gen.c
        ${TP}/libuvc/src/device.c
        ${TP}/libuvc/src/diag.c
        ${TP}/libuvc/src/frame.c
        ${TP}/libuvc/src/init.c
        ${TP}/libuvc/src/stream.c
        ${TP}/libuvc/src/misc.c)
target_include_directories(uvc PUBLIC
        ${CMAKE_CURRENT_SOURCE_DIR}/include
        ${TP}/libuvc/include)
target_compile_options(uvc PRIVATE -w)
# Android kernels (e.g. Xiaomi) fail large isochronous URBs with ENOMEM because usbfs needs one
# physically contiguous buffer per URB. Use small transfers (8 packets ≈ 24 KB, 1 ms each) and
# more of them in flight instead of libuvc's default 32 packets ≈ 96 KB.
target_compile_definitions(uvc PRIVATE
        LIBUVC_PACKETS_PER_TRANSFER_MAX=8
        LIBUVC_NUM_TRANSFER_BUFS=32)
# Uncomment for verbose libuvc logging in logcat (tag "libuvc"):
# target_compile_definitions(uvc PRIVATE UVC_DEBUGGING)
target_link_libraries(uvc PUBLIC usb-1.0)

# ---------------------------------------------------------------------------
# libjpeg-turbo (BSD/IJG) — upstream only supports ExternalProject.
# ---------------------------------------------------------------------------
include(ExternalProject)
set(JPEG_PREFIX ${CMAKE_CURRENT_BINARY_DIR}/libjpeg-turbo)
set(JPEG_LIB ${JPEG_PREFIX}/lib/libturbojpeg.a)
if(ANDROID_ABI STREQUAL "x86" OR ANDROID_ABI STREQUAL "x86_64")
    set(JPEG_SIMD OFF) # x86 SIMD needs NASM; emulator-only ABI, plain C is fine
else()
    set(JPEG_SIMD ON)
endif()
ExternalProject_Add(libjpeg_turbo_ext
        SOURCE_DIR ${TP}/libjpeg-turbo
        PREFIX ${JPEG_PREFIX}
        INSTALL_DIR ${JPEG_PREFIX}
        CMAKE_ARGS
            -DCMAKE_TOOLCHAIN_FILE=${CMAKE_TOOLCHAIN_FILE}
            -DCMAKE_MAKE_PROGRAM=${CMAKE_MAKE_PROGRAM}
            -DANDROID_ABI=${ANDROID_ABI}
            -DANDROID_PLATFORM=${ANDROID_PLATFORM}
            -DCMAKE_BUILD_TYPE=Release
            -DCMAKE_INSTALL_PREFIX=<INSTALL_DIR>
            -DCMAKE_INSTALL_LIBDIR=lib
            -DCMAKE_POSITION_INDEPENDENT_CODE=ON
            -DENABLE_SHARED=OFF
            -DENABLE_STATIC=ON
            -DWITH_TURBOJPEG=ON
            -DWITH_TOOLS=OFF
            -DWITH_TESTS=OFF
            -DWITH_SIMD=${JPEG_SIMD}
        CMAKE_GENERATOR ${CMAKE_GENERATOR}
        BUILD_BYPRODUCTS ${JPEG_LIB})
file(MAKE_DIRECTORY ${JPEG_PREFIX}/include)
add_library(turbojpeg STATIC IMPORTED)
set_target_properties(turbojpeg PROPERTIES
        IMPORTED_LOCATION ${JPEG_LIB}
        INTERFACE_INCLUDE_DIRECTORIES ${JPEG_PREFIX}/include)
add_dependencies(turbojpeg libjpeg_turbo_ext)

# ---------------------------------------------------------------------------
# Our JNI library
# ---------------------------------------------------------------------------
add_library(endoscope SHARED
        uvc_jni.cpp
        uvc_camera.cpp
        image_convert.cpp)
target_compile_options(endoscope PRIVATE -Wall -O2)
target_link_libraries(endoscope uvc turbojpeg android jnigraphics log)
