cmake_minimum_required(VERSION 3.18)
project(wayshim_consumer C CXX)

set(WAYSHIM_ROOT ${CMAKE_CURRENT_SOURCE_DIR}/../../../../../../..)

# ---------- Tracy profiler (https://github.com/wolfpld/tracy) ----------
# Client is fetched at configure time and linked in as a static C++ library;
# zones in C code use the TracyC API (tracy/TracyC.h), which is a no-op unless
# TRACY_ENABLE is defined. TRACY_ON_DEMAND keeps the runtime cost near zero
# until a profiler actually connects (adb forward tcp:8086 tcp:8086).
option(WAYSHIM_TRACY "Build with Tracy profiling support" OFF)
find_program(_wc_git_exe git)
if(WAYSHIM_TRACY AND _wc_git_exe)
    include(FetchContent)
    FetchContent_Declare(tracy
        GIT_REPOSITORY https://github.com/wolfpld/tracy.git
        GIT_TAG v0.14.0
        GIT_SHALLOW TRUE
    )
    FetchContent_MakeAvailable(tracy)

    add_library(tracy_client STATIC ${tracy_SOURCE_DIR}/public/TracyClient.cpp)
    target_include_directories(tracy_client PUBLIC ${tracy_SOURCE_DIR}/public)
    target_compile_definitions(tracy_client PUBLIC
        TRACY_ENABLE=1
        TRACY_ON_DEMAND=1
    )
endif()

add_library(wayshim_input_pipeline STATIC
    input_pipeline/evdev_decoder.c
    input_pipeline/input_router.c
    input_pipeline/wayland_input_adapter.c
    input_pipeline/binder_cb_queue.c
    input_pipeline/evdev_device_mgr.c
)

target_include_directories(wayshim_input_pipeline PRIVATE
    ${CMAKE_CURRENT_SOURCE_DIR}
    ${CMAKE_CURRENT_SOURCE_DIR}/input_pipeline
    ${WAYSHIM_ROOT}/wayland_core/include
)

target_compile_options(wayshim_input_pipeline PRIVATE -O3 -flto -Wall -Wextra -Werror -fvisibility=hidden)

add_library(wayshim_consumer SHARED
    native_consumer.c
    native_callbacks.c
    native_topapp.c
    native_input_jni.c
    input_pipeline_coord.c
    native_audio.c
    camera_service.c
    camera_capture.c
    camera_transport.c
    clipboard_bridge.c
    socket_utils.c
)

target_include_directories(wayshim_consumer PRIVATE
    ${CMAKE_CURRENT_SOURCE_DIR}
    ${WAYSHIM_ROOT}/wayland_core/include
)

target_compile_options(wayshim_consumer PRIVATE -O3 -flto -Wall -Wextra -Werror -fvisibility=hidden)
target_link_options(wayshim_consumer PRIVATE
    -flto
    -fuse-ld=lld
    -Wl,--version-script=${CMAKE_CURRENT_SOURCE_DIR}/wayshim_consumer.map
    -Wl,--exclude-libs,ALL
)
set_target_properties(wayshim_consumer PROPERTIES
    LINK_DEPENDS "${CMAKE_CURRENT_SOURCE_DIR}/wayshim_consumer.map"
)

target_link_libraries(wayshim_consumer
    wayshim_input_pipeline
    android
    nativewindow
    log
    dl
    aaudio
    camera2ndk
    mediandk
)

set(WAYLAND_CORE_SO "" CACHE FILEPATH "Optional path to prebuilt libwayland_core.so")
if(NOT WAYLAND_CORE_SO)
    set(_wc_candidate "${WAYSHIM_ROOT}/build_wayland_android/wayland_core/libwayland_core.so")
    if(EXISTS "${_wc_candidate}")
        set(WAYLAND_CORE_SO "${_wc_candidate}")
    endif()
endif()

if(WAYLAND_CORE_SO AND EXISTS "${WAYLAND_CORE_SO}")
    add_library(wayland_core_prebuilt SHARED IMPORTED)
    set_target_properties(wayland_core_prebuilt PROPERTIES
        IMPORTED_LOCATION "${WAYLAND_CORE_SO}"
    )
    target_link_libraries(wayshim_consumer wayland_core_prebuilt)
else()
    find_program(_wc_wayland_scanner wayland-scanner)
    if(_wc_wayland_scanner AND EXISTS "${WAYSHIM_ROOT}/third_party/prebuilt/android-arm64/lib/libwayland-server.a")
        set(WAYLAND_ROOT "${WAYSHIM_ROOT}/third_party/prebuilt/android-arm64" CACHE PATH "" FORCE)
        set(BUILD_TESTING OFF CACHE BOOL "" FORCE)
        add_subdirectory(${WAYSHIM_ROOT}/wayland_core wayland_core_build)
        target_link_libraries(wayshim_consumer wayland_core)
    else()
        message(FATAL_ERROR
            "Prebuilt libwayland_core.so not found at ${WAYSHIM_ROOT}/build_wayland_android/wayland_core/libwayland_core.so "
            "and host wayland-scanner is unavailable. Run scripts/build_wayland_android.sh first.")
    endif()
endif()

if(WAYSHIM_TRACY AND _wc_git_exe)
    target_link_libraries(wayshim_consumer tracy_client)
endif()

# Root helper bundled as libfdhelper.so for legacy socket stat probes.
add_executable(fdhelper
    fd_helper.c
)

target_compile_options(fdhelper PRIVATE -Wall -Wextra -Werror)

set_target_properties(fdhelper PROPERTIES
    PREFIX "lib"
    OUTPUT_NAME "fdhelper"
    SUFFIX ".so"
)

target_link_libraries(fdhelper log)

# Persistent root helper for foreground scheduling.
# Same lib*.so packaging trick so it lands in nativeLibraryDir executable.
add_executable(settopapp
    settopapp.c
)

set_target_properties(settopapp PROPERTIES
    PREFIX "lib"
    OUTPUT_NAME "settopapp"
    SUFFIX ".so"
)

target_compile_options(settopapp PRIVATE -Wall -Wextra -Werror)
target_link_libraries(settopapp log)
