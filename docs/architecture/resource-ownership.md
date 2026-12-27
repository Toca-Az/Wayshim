# Resource Ownership

| Resource | Owner | Synchronization / Teardown |
| :--- | :--- | :--- |
| `SharedPreferences` (`wayshim_settings`) | `AppSettingsStore` (single entry point) | `AppSettingsStore.prefs(Context)` / typed wrappers |
| `Native` & `Clipboard` session instances | `DisplaySessionService.sessions` | `synchronized (sessions)`; cleaned up on `stopSession` / `recoverFromHostDeath` / `onDestroy` |
| Remote `consumer_state*` (`nativeHandle`) | `WayshimRootHost.sessions` (`SessionEntry`) | `synchronized (this)` + `SessionEntry.inFlight`/`closing`; destroyed once by `createSession` (`!published`), `destroySession`, or `shutdownAll` |
| `CameraServices` NDK singleton | App process (`CameraServices` loads `.so`) | `MainActivityMediaHelper` (`nativeInitCameraService` / `nativeDestroyCameraService`) |
| `OplusRefreshRateLease` | `OplusRefreshRateLease.OWNERS` (`IdentityHashMap`) | Ref-counted under `LOCK`; `MainActivity` releases via unified `syncOplusRefreshRatePolicy()` |
| `wc_core` / `wl_event_loop` | `wayland_core` (`wc_core` instance) | Single `lifecycle_state` in `core_state.hpp`; `wl_resource` destroy callbacks |
| `Vulkan` / `AHardwareBuffer` / `DMA-BUF` | `vk_renderer` / `vk_dmabuf_ahb` / `vk_scanout` | `vk_exec_mtx -> pool_mtx`; `retire_scanout_layer()` on event loop thread |
| File descriptors (`socket`, `eventfd`, `sync_file`) | `wc::UniqueFd` (`raii_ipc.hpp`) | `CLOEXEC` + `O_NONBLOCK`; closed on RAII destruction |
