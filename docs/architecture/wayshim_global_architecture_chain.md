# Wayshim Global Architecture & End-to-End Data Flow

> **Portrait Diagram**: [wayshim_global_architecture_portrait.svg](wayshim_global_architecture_portrait.svg)  
> **Status Legend**: `VERIFIED` (complete path verified directly in source), `PARTIAL` (partial implementation, reserved path, or cross-hardware validation pending), `UNVERIFIED` (cannot be confirmed directly from repository source).

---

## 1. Process & Language Boundaries

| Process Boundary | Identity / Language | Core Responsibilities |
| :--- | :--- | :--- |
| **Process 1: Android App** (`com.wayshim.wayland`) | Unprivileged `u0_a*` / **Kotlin** (plus C11 NDK camera thread loaded by `CameraServices`) | Activity/Surface host, HUD / virtual keyboard / touchpad UI, Settings (`AppSettingsStore`), Path B input forwarding, Camera2 NDK capture, `ClipboardManager` bridge. |
| **Process 2: Privileged Root Host** (`WayshimRootHost`) | `su + app_process` (`uid=0`) / **Kotlin + JNI + C11 + C++20** | Cross-process Binder server (`HostBinder`), receives container `SCM_RIGHTS` FDs, hosts `libwayland_core.so`, Vulkan/AHB/ASurfaceControl rendering, Root Native Input Pipeline (`evdev`), `native_audio`, `clipboard_bridge`. |
| **Process 3: Linux Container** | Container `root` / userspace | Runs `wayshim-wayland-proxy`, Wayland/Xwayland apps, PipeWire, `wayshim-clipboard-bridge`, and Camera client; communicates with host over `AF_UNIX` and `/dev/input/*`. |

> **Key Design Constraints**: `wayland_core/` (`libwayland_core.so`) uses a pure C11 ABI ([wayland_core.h](../../wayland_core/include/wayland_core.h)) + C++20 implementation and must never depend on `consumers/` or include `EGL/` headers. In RootHost mode, `CameraServices` runs on an **independent `epoll` thread in the App process** and does not cross the `WayshimRootHost` Binder.

---

## 2. Four Core End-to-End Chains

### A. Startup Chain (`VERIFIED`)

1. **Android UI & Service Binding**:
   - `MainActivity.onCreate()` initializes `AppSettingsStore`, `DisplaySessionController`, `InputBridgeController`, `CapturedPointerController`, `KeyInputDispatcher`, `ImmersiveInputController`, `HudTouchEventAssembler`, and `MainActivityOverlayHelper`.
   - `DisplaySessionController.bind()` starts and binds the foreground `DisplaySessionService` (`START_STICKY`, `FOREGROUND_SERVICE_TYPE_SPECIAL_USE`).
2. **Root Host Spawn & Binder Handshake**:
   - `DisplaySessionService.onCreate()` calls `Native.initHostContext()` → `WayshimHostClient.prewarmAsync()`.
   - `WayshimHostClient.startLocked()` generates a one-time `token`, registers it with `WayshimHostProvider.expectHost(token, ClientBinder(generation))`, and launches the privileged process via `su -c "exec /system/bin/app_process ... WayshimRootHost ..."`.
   - `WayshimRootHost.main()` loads `libwayshim_consumer.so`, exchanges `HostBinder` and `ClientBinder` through `WayshimHostProvider.call()` (verifying `Binder.getCallingUid() == 0`), and registers `client.linkToDeath()`.
3. **Session Creation, Configuration & Start**:
   - `DisplaySessionService.acquireSession(socketPath)` → `Native()` → `TX_CREATE` → `WayshimRootHost.createSession()` → `Native.nativeCreate()` allocates `consumer_state` (`refcnt = 1`, `cfg_socket_path = ""`).
   - `DisplaySessionController.applyConnectionConfig()` / `DisplaySessionService.configureForHeadlessStart()` calls `DisplaySessionService.applySessionConfig()` → `Native.configure(socketPath, topAppEnable, topAppPath, topAppStops, false)` → `TX_CONFIGURE` → `Native.nativeConfigure()` (validates absolute path, `strlen < sizeof(sun_path)`, no `..` traversal, fixed `hdrEnabled = false` SDR).
   - `MainActivity.surfaceChanged()` → `DisplaySessionController.scheduleReconnect()` → `startNative()` constructs an `ActivityCallbacks` proxy bound to the current `boundNative` reference and calls `Native.start(surface, surfaceControl, clipboard, activityTarget)` → `TX_START` → `Native.nativeStart()`.
   - `native_consumer.c` calls `wc_resolve_socket_path()` (aborts with `call_display_error(2)` on failure) → `ANativeWindow_fromSurface()` / `ASurfaceControl_fromJava()` → `wc_create()` → `wc_start()` (single-threaded `wl_event_loop_dispatch(loop, -1)`) → `wc_compute_aux_sockets()` (aborts and destroys on failure) → `audio_start()` + `clipboard_bridge_start()`.

**Failure Propagation**:
- `su` unavailable/timeout → `WayshimHostClient` returns `null`, and `Native` creates an inert handle (in-process JNI fallback is disabled).
- Invalid `socketPath` or `wc_start()` failure → `nativeStart()` triggers `CB_ON_DISPLAY_ERROR(2)` → `MainActivity.onDisplayError()` shows an error dialog.

---

### B. Graphics Output Chain (`VERIFIED` / Cross-Hardware Scanout `PARTIAL`)

1. **Container Buffer Submission**: `wayshim-wayland-proxy` / Wayland clients inside the container connect to `<cacheDir>/containers/<id>/wayland-0` and submit `wl_shm` buffers or `zwp_linux_dmabuf_v1` (v4 `format_table` + `main_device`) DMA-BUF FDs plus `explicit_sync` (`sync_file` FDs) via `AF_UNIX + SCM_RIGHTS`.
2. **Wayland Core Dispatch**: `event_loop.cpp` wakes `wl_event_loop_dispatch`, `xdg_shell.cpp` binds the primary `surface_res`, and `explicit_sync.cpp` asynchronously monitors `sync_file` readability via `wl_event_loop_add_fd` (zero polling).
3. **Buffer Import & Render Path Selection**:
   - `vk_dmabuf_ahb.cpp` validates modifiers, `vkGetMemoryFdPropertiesKHR` ∩ `memoryTypeBits`, and imports as `AHardwareBuffer` / `VkDeviceMemory` across Tiers 2A / 2B / 3 (Tier 2B uses `VK_IMAGE_LAYOUT_PREINITIALIZED` with `rowPitch` validation).
   - **Path 1 (Direct Scanout)**: `vk_scanout.cpp` submits eligible buffers zero-copy to `ASurfaceControl` via Android NDK `ASurfaceTransaction` (`retire_scanout_layer()` runs strictly on the Wayland event-loop thread).
   - **Path 2 (Vulkan Swapchain Fallback & SHM)**: Non-eligible buffers and `wl_shm` frames are rendered by `vk_renderer.cpp` via `VkSwapchainKHR` to `ANativeWindow` (`render_shm_frame()` acquires via `vkAcquireNextImageKHR` before uploading `staging_buf`; submission failure triggers `recover_unsignaled_fence()` to recreate `img_avail_sems`).
   - **Key Fact**: The project **does not use EGL** (`WC_ERR_EGL` in `wayland_core.h` is a legacy enum name only).
   - **Partial Note (`PARTIAL`)**: `vk_scanout.cpp` AHB Direct Scanout is verified on Adreno GPUs; Mali and Exynos devices remain pending cross-hardware validation.

---

### C. Input Processing Chain (`VERIFIED`)

#### 1. Path A: Root Native Input Pipeline (Exclusive Peripherals)
- **Startup**: `ImmersiveInputController` → `Native.startNativeInputPipeline()` → `TX_PIPELINE_START` → `native_input_jni.c` → `ip_coord_start()` (`input_pipeline_coord.c`). When `grabTouch=true`, `WayshimRootHost` launches `GamepadInputLease` (`--device-id` disables Android `InputReader`; kept alive via blocking `Os.poll` on a control pipe with zero polling) so the container reads `/dev/input/event*` directly without double-firing.
- **Capture & Decoding**: `evdev_device_mgr.c` (`inotify` hotplug + `epoll` zero-polling, up to 32 devices, `EVIOCGRAB`) → `evdev_decoder.c` (Protocol A/B 16-slot touch, full key & MT slot recovery on `SYN_DROPPED`, EMA pointer acceleration).
- **Routing & Epoch Isolation**: `input_router.c` (`IP_TARGET_NONE / READY / DRAINING` state machine) routes based on `ip_viewport` and HUD rects:
  - **To Container (`IP_OWN_CORE`)**: `wayland_input_adapter.c` → `consumer_state_post_input_if_epoch()` (verifies `s->wc_core && s->window_attached && s->surface_epoch == expected_epoch` under `s->input_lock`) → `wc_post_input()` → `wayland_core/src/wayland/seat.cpp` / `tablet.cpp`.
  - **Back to App HUD / Shortcuts (`IP_OWN_APP`)**: `binder_cb_queue.c` (MOVE coalescing + `cancel_all` generation barrier) → `binder_cb_thread` → `InputPipelineCallbackTarget` → `CB_HUD_TOUCH` / `CB_LOCAL_SHORTCUT` → `HudTouchEventAssembler` reconstructs Android `MotionEvent`s for `HudOverlayView`.

#### 2. Path B: Android Framework Compatible Input
- `MainActivityOverlayHelper` root `FrameLayout` and `MainActivity` intercept `MotionEvent` / `KeyEvent` → `InputBridgeController` (`Touchpad`, `TouchLedger.BatchBuffer`, `TabletBridge` + `TabletInput`), `CapturedPointerController` (`PointerCapture` + `captureMouseForced`), `KeyInputDispatcher` (`LocalShortcuts`, `KeyboardKeyPolicy`, `KeyCodeMapper`) → `Native.sendTouchBatch` (64-event chunks) / `sendKey` / `sendMouse*` / `sendTabletSample` → Binder `TX_SEND_*` → `native_input_jni.c` → `wc_post_input_locked()` → `seat.cpp` / `tablet.cpp`.

---

### D. Teardown & Recovery Chain (`VERIFIED`)

1. **Four Independent Kotlin Input / Session Lifecycles**:
   - **Transient Focus Loss** (`onWindowFocusChanged(false)` / `onPause()` / `onTopResumedActivityChanged(false)`): cancels local touch/stylus gestures, releases mouse buttons, releases `PointerCapture(false)`, and **preserves `captureMouseForced`**.
   - **Surface Destroyed** (`surfaceDestroyed()` / `onStop()` → `detachNativeSurface()`): cancels local gestures and stylus session, invokes `TX_DETACH_SURFACE` → `nativeDetachSurface()` (`lock -> input_lock`, increments `surface_epoch`, triggers `wc_notify_invalidate_target()`), and calls `wc_set_surface_control(NULL, NULL)` to release Swapchain/Scanout resources while **keeping `wc_core` and `captureMouseForced` alive in the background**.
   - **Client Disconnected** (`wc_cb_client_disconnected()` → `CB_ON_CLIENT_DISCONNECTED`): `DisplaySessionController` verifies `nativeHandle == boundNative && boundNative.isSessionAlive()` on the main thread, then triggers `MainActivity.onClientDisconnected()` to clear forwarded keys, mouse buttons, screen touches, HUD touches, stylus state, and `captureMouseForced`.
   - **Session Termination** (`stopDisplaySession()` / `DisplaySessionService.stopSession()` / `onDestroy()`): `MainActivity.onDestroy()` only calls `unbind()` and `stopImmersiveAndReleaseInput()`, keeping the background `DisplaySessionService` session alive. Full stop executes `TX_STOP` + `TX_DESTROY` → `WayshimRootHost.destroySessionEntry()` waits for `inFlight == 0` and invokes `nativeDestroy()` → `audio_stop/destroy`, `clipboard_bridge_stop/destroy` (`wc_unwatch_fd` strictly in `listen_watch -> client_watch -> wake_watch` order), `wc_stop()`, `wc_destroy()`, `consumer_state_release()`.
2. **Host Death & Recovery**:
   - App dies → `WayshimRootHost` `client.linkToDeath()` → `shutdownAll()` stops Input Pipeline, `GamepadInputLease`, and destroys all `SessionEntry` instances.
   - `WayshimRootHost` dies → `WayshimHostClient` `linkToDeath()` → `notifyAllHostDied(deadGen)` clears `callbackMap` and notifies `onClientDisconnected()`; `DisplaySessionService.recoverFromHostDeath()` uses `HostRecoveryPolicy` for exponential backoff restarts (`1s -> 2s -> 4s -> 8s -> 16s`) within a 60s window and stops auto-recovery after 3 consecutive crashes (in-process JNI fallback is disabled).

---

## 3. Capability Status Summary

| Capability / Chain | Status | Evidence |
| :--- | :--- | :--- |
| Binder process isolation, handshake, `SessionEntry` destroy barrier, `hostGeneration` + `boundNative` checks | `VERIFIED` | `WayshimHostClient.kt`, `WayshimHostProvider.kt`, `WayshimRootHost.kt`, `DisplaySessionController.kt` |
| Strict `Native.configure` socket validation & fixed SDR output | `VERIFIED` | `DisplaySessionService.kt`, `native_consumer.c`, `socket_utils.h` |
| `wayland_core` single `wl_event_loop`, SPSC `cmd_ring`, `UniqueFd`, Vulkan/SHM/DMA-BUF import | `VERIFIED` | `event_loop.cpp`, `core_state.hpp`, `vk_renderer.cpp`, `vk_dmabuf_ahb.cpp` |
| Root Native Input Pipeline (`evdev` + `SYN_DROPPED` + `Epoch` + `HUD` callback) & Path B | `VERIFIED` | `input_pipeline_coord.c`, `input_pipeline/*`, `InputBridgeController.kt` |
| `Audio` / `Clipboard` / in-App `Camera2` NDK bridge | `VERIFIED` | `native_audio.c`, `clipboard_bridge.c`, `CameraServices.kt`, `camera_*.c` |
| Non-Adreno GPU (Mali / Exynos) AHB Direct Scanout | `PARTIAL` | Implemented in `vk_scanout.cpp`; pending cross-hardware device validation |
| `camera_service.c` `LocalTransport` `wc_watch_fd` path | `PARTIAL` | `g_cam.core` reserved in `camera_service.c`; RootHost mode always uses App-process `epoll` thread |
| EGL rendering backend | **None** | No EGL backend in repo; `WC_ERR_EGL` is a legacy enum name in `wayland_core.h` |
