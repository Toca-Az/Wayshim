# Wayland Core Architecture (`wayland_core`)

`wayland_core/` is a standalone C11 / C++20 subsystem (`-fno-exceptions -fno-rtti`) exposing a pure C11 ABI via `wayland_core/include/wayland_core.h` with zero reverse dependencies on `consumers/`.

## Directory Structure (`wayland_core/src/`)
- `core/`:
  - `core_state.hpp`: `wc_core` instance state, `lifecycle_state` single source of truth, lock-free command queue, `WakeupEventFd`.
  - `event_loop.cpp`: Single `wl_event_loop_dispatch(loop, -1)` zero-polling loop, FD watch lifecycle, stop/destroy transitions.
- `graphics/`:
  - `vk_renderer_internal.hpp`, `vk_renderer.cpp`: Vulkan swapchain/frame rendering, `vk_exec_mtx -> pool_mtx` lock order, fence recovery (`recover_unsignaled_fence()`).
  - `vk_dmabuf_ahb.cpp`: `AHardwareBuffer` and DMA-BUF import/export, `vkGetMemoryFdPropertiesKHR` + `memoryTypeBits` validation, `PREINITIALIZED` + `rowPitch` checks.
  - `vk_scanout.cpp`: `ASurfaceTransaction` zero-copy HWC scanout and `retire_scanout_layer()` on the Wayland event loop thread.
- `wayland/`:
  - `xdg_shell.cpp`: Main `surface_res` binding with ownership validation.
  - `dmabuf.cpp`: `zwp_linux_dmabuf_v1` v4 (`format_table` + `main_device`).
  - `explicit_sync.cpp`: `wp_linux_drm_syncobj_v1` / `zwp_linux_explicit_synchronization_v1` async `sync_file` FD watch.
  - `seat.cpp`, `tablet.cpp`, `data_device.cpp`, `text_input.cpp`, `viewport.cpp`, `keymap_evdev.h`: Input, clipboard, IME, and viewport protocol handlers.
- `util/`:
  - `raii_ipc.hpp`: `wc::UniqueFd` (`CLOEXEC` / `F_DUPFD_CLOEXEC`) and IPC RAII helpers.
- `tests/`:
  - `core_lifecycle_test.cpp`, `core_protocol_stress_test.cpp`, `core_input_reset_test.cpp`.
