# Wayshim 全局架构与数据流总链路说明

> **基线版本**：`71cdb7b`（Phase 3-C `ACCEPTED / FROZEN`）  
> **配套竖版总图**：[wayshim_global_architecture_portrait.svg](wayshim_global_architecture_portrait.svg) / [wayshim_global_architecture_portrait.png](wayshim_global_architecture_portrait.png)  
> **状态标注约定**：`VERIFIED`（源码已直接核实完整链路）、`PARTIAL`（部分实现、预留路径或特定硬件待验）、`UNVERIFIED`（无法从当前仓库源码直接确认）。

---

## 一、进程与语言边界总览

| 进程边界 | 运行身份 / 语言 | 核心职责 |
| :--- | :--- | :--- |
| **进程 1：Android App 进程** (`com.wayshim.wayland`) | 非特权 `u0_a*` / **Java**（及 `CameraServices` 加载的 C11 NDK 相机线程） | Activity/Surface 宿主、HUD/虚拟键盘/触控板 UI、Settings (`AppSettingsStore`)、Path B 输入转发、Camera2 NDK 采集、`ClipboardManager` 桥接。 |
| **进程 2：特权 Root Host** (`WayshimRootHost`) | `su + app_process` (`uid=0`) / **Java + JNI + C11 + C++20** | 跨进程 Binder 服务端 (`HostBinder`)、接收容器 `SCM_RIGHTS` FD、运行 `libwayland_core.so`、Vulkan/AHB/ASurfaceControl 渲染输出、Root Native Input Pipeline (`evdev`)、`native_audio`、`clipboard_bridge`。 |
| **进程 3：Linux 容器** (`Debian13Base` 等) | 容器内 `root` / 用户态 | 运行 `wayshim-wayland-proxy`、Wayland/Xwayland 应用、PipeWire、`wayshim-clipboard-bridge`、Camera 客户端，通过 `AF_UNIX` 与 `/dev/input/*` 与宿主交互。 |

> **关键设计约束**：`wayland_core/`（`libwayland_core.so`）为纯 C11 ABI（[wayland_core.h](../../wayland_core/include/wayland_core.h)）+ C++20 实现，严禁反向依赖 `consumers/` 或引入 `EGL/` 头文件；`CameraServices` 在 RootHost 模式下运行于 **App 进程独立 `epoll` 线程**，不跨 `WayshimRootHost` Binder。

---

## 二、四条核心链路详解

### A. 启动链路 (`VERIFIED`)

1. **Android UI 与服务绑定**：
   - `MainActivity.onCreate()` 初始化 `AppSettingsStore`、`DisplaySessionController`、`InputBridgeController`、`CapturedPointerController`、`KeyInputDispatcher`、`ImmersiveInputController`、`HudTouchEventAssembler` 与 `MainActivityOverlayHelper`。
   - `DisplaySessionController.bind()` 启动并绑定前台服务 `DisplaySessionService`（`START_STICKY`，`FOREGROUND_SERVICE_TYPE_SPECIAL_USE`）。
2. **Root Host 拉起与 Binder 握手**：
   - `DisplaySessionService.onCreate()` 调用 `Native.initHostContext()` → `WayshimHostClient.prewarmAsync()`。
   - `WayshimHostClient.startLocked()` 生成一次性 `token` 并注册到 `WayshimHostProvider.expectHost(token, ClientBinder(generation))`，通过 `su -c "exec /system/bin/app_process ... WayshimRootHost ..."` 拉起特权进程。
   - `WayshimRootHost.main()` 加载 `libwayshim_consumer.so`，经 `WayshimHostProvider.call()`（校验 `Binder.getCallingUid() == 0`）交换 `HostBinder` 与 `ClientBinder`，并注册 `client.linkToDeath()`。
3. **会话创建、配置与启动**：
   - `DisplaySessionService.acquireSession(socketPath)` → `new Native()` → `TX_CREATE` → `WayshimRootHost.createSession()` → `Native.nativeCreate()` 分配 `consumer_state`（`refcnt = 1`，`cfg_socket_path = ""`）。
   - `DisplaySessionController.applyConnectionConfig()` / `DisplaySessionService.configureForHeadlessStart()` 调用 `DisplaySessionService.applySessionConfig()` → `Native.configure(socketPath, topAppEnable, topAppPath, topAppStops, false)` → `TX_CONFIGURE` → `Native.nativeConfigure()`（严格校验绝对路径、`strlen < sizeof(sun_path)`、无 `..` 穿越，且固定 `hdrEnabled = false` SDR）。
   - `MainActivity.surfaceChanged()` → `DisplaySessionController.scheduleReconnect()` → `startNative()` 构造绑定当前 `boundNative` 引用的 `ActivityCallbacks` 代理并调用 `Native.start(surface, surfaceControl, clipboard, activityTarget)` → `TX_START` → `Native.nativeStart()`。
   - `native_consumer.c` 调用 `wc_resolve_socket_path()`（失败则报错 `call_display_error(2)` 并中止）→ `ANativeWindow_fromSurface()` / `ASurfaceControl_fromJava()` → `wc_create()` → `wc_start()` 启动单线程 `wl_event_loop_dispatch(loop, -1)` → `wc_compute_aux_sockets()`（失败中止并销毁）→ `audio_start()` + `clipboard_bridge_start()`。

**失败传播路径**：
- `su` 不可用/超时 → `WayshimHostClient` 返回 `null`，`Native` 生成惰性句柄（已禁用进程内 JNI 回退）。
- `socketPath` 非法或 `wc_start()` 失败 → `nativeStart()` 触发 `CB_ON_DISPLAY_ERROR(2)` → `MainActivity.onDisplayError()` 弹窗提示。

---

### B. 图形输出链路 (`VERIFIED` / Scanout 跨硬件 `PARTIAL`)

1. **容器提交 Buffer**：容器内 `wayshim-wayland-proxy` / Wayland 客户端连接 `<cacheDir>/containers/<id>/wayland-0`，通过 `AF_UNIX + SCM_RIGHTS` 提交 `wl_shm` 内存或 `zwp_linux_dmabuf_v1`（v4 `format_table` + `main_device`）DMA-BUF FD 及 `explicit_sync`（`sync_file` FD）。
2. **Wayland Core 调度**：`event_loop.cpp` 唤醒 `wl_event_loop_dispatch`，`xdg_shell.cpp` 绑定主 `surface_res`，`explicit_sync.cpp` 通过 `wl_event_loop_add_fd` 异步监听 `sync_file` 可读事件（零轮询）。
3. **Buffer 导入与渲染选择**：
   - `vk_dmabuf_ahb.cpp` 按 Tier 2A / 2B / 3 校验 modifier、`vkGetMemoryFdPropertiesKHR` 与 `memoryTypeBits` 交集（Tier 2B 使用 `VK_IMAGE_LAYOUT_PREINITIALIZED` 与 `rowPitch` 校验），导入为 `AHardwareBuffer` / `VkDeviceMemory`。
   - **路径 1（Direct Scanout）**：`vk_scanout.cpp` 通过 Android NDK `ASurfaceTransaction` 将满足条件的 Buffer 零拷贝直通提交至 `ASurfaceControl`（`retire_scanout_layer()` 严格在 Wayland 事件循环线程执行）。
   - **路径 2（Vulkan Swapchain 回退与 SHM）**：不满足直通条件或 `wl_shm` 帧由 `vk_renderer.cpp` 经 `VkSwapchainKHR` 渲染至 `ANativeWindow`（`render_shm_frame()` 先 `vkAcquireNextImageKHR` 再上传 `staging_buf`；提交失败走 `recover_unsignaled_fence()` 重建 `img_avail_sems`）。
   - **重要事实**：项目**不使用 EGL**（`wayland_core.h` 中的 `WC_ERR_EGL` 仅为历史状态码命名）。
   - **部分实现标注 (`PARTIAL`)**：`vk_scanout.cpp` 的 AHB Direct Scanout 已在 Adreno 830 (`OPD2413`) 验证，天玑 Mali / Exynos 设备仍标记为待跨硬件验证。

---

### C. 输入处理链路 (`VERIFIED` / `CB_NATIVE_INPUT_STATE` 为 `PARTIAL`)

#### 1. Path A：Root Native Input Pipeline（独占外设）
- **启动**：`ImmersiveInputController` → `Native.startNativeInputPipeline()` → `TX_PIPELINE_START` → `native_input_jni.c` → `ip_coord_start()`（`input_pipeline_coord.c`）。当 `grabTouch=true` 时，`WayshimRootHost` 同步拉起 `GamepadInputLease`（`--device-id` 禁用 Android `InputReader`，1.5s `'H'` 心跳保活），容器直接读取 `/dev/input/event*` 防双发。
- **采集与解码**：`evdev_device_mgr.c`（`inotify` 热插拔 + `epoll` 零轮询，最多 32 设备，`EVIOCGRAB`）→ `evdev_decoder.c`（`Protocol A/B` 16 槽位触控、`SYN_DROPPED` 全量按键与 MT 槽位状态恢复、EMA 指针加速）。
- **路由与 Epoch 隔离**：`input_router.c`（状态机 `IP_TARGET_NONE / READY / DRAINING`）根据 `ip_viewport` 与 HUD 矩形分流：
  - **投递容器（`IP_OWN_CORE`）**：经 `wayland_input_adapter.c` → `consumer_state_post_input_if_epoch()`（在 `s->input_lock` 下核对 `s->wc_core && s->window_attached && s->surface_epoch == expected_epoch`）→ `wc_post_input()` → `wayland_core/src/wayland/seat.cpp` / `tablet.cpp`。
  - **回传 App HUD / 快捷键（`IP_OWN_APP`）**：经 `binder_cb_queue.c`（MOVE 合并与 `cancel_all` 代际屏障）→ `binder_cb_thread` → `InputPipelineCallbackTarget` → `CB_HUD_TOUCH` / `CB_LOCAL_SHORTCUT` → `HudTouchEventAssembler` 重组为 Android `MotionEvent` 分发至 `HudOverlayView`。
  - **部分实现标注 (`PARTIAL`)**：`CB_NATIVE_INPUT_STATE` 由 `input_pipeline_coord.c` 发送，但 `MainActivity.pipelineCallbacks` 未覆写，仅落入 `Native.PipelineCallbacks` 的空 `default` 方法。

#### 2. Path B：Android Framework 兼容输入
- `MainActivityOverlayHelper` 根 `FrameLayout` 与 `MainActivity` 拦截 `MotionEvent` / `KeyEvent` → `InputBridgeController`（`Touchpad`、`TouchLedger.BatchBuffer`、`TabletBridge` + `TabletInput`）、`CapturedPointerController`（`PointerCapture` 与 `captureMouseForced`）、`KeyInputDispatcher`（`LocalShortcuts`、`KeyboardKeyPolicy`、`KeyCodeMapper`）→ `Native.sendTouchBatch`（64 分片）/ `sendKey` / `sendMouse*` / `sendTabletSample` → Binder `TX_SEND_*` → `native_input_jni.c` → `wc_post_input_locked()` → `seat.cpp` / `tablet.cpp`。

---

### D. 销毁与恢复链路 (`VERIFIED`)

1. **四类独立 Java 输入/会话生命周期**：
   - **暂态失焦**（`onWindowFocusChanged(false)` / `onPause()` / `onTopResumedActivityChanged(false)`）：取消局部触控/笔手势、释放鼠标按键、释放 `PointerCapture(false)`，**保留 `captureMouseForced`**。
   - **Surface 销毁**（`surfaceDestroyed()` / `onStop()` → `detachNativeSurface()`）：取消局部手势与笔会话，调用 `TX_DETACH_SURFACE` → `nativeDetachSurface()`（`lock -> input_lock` 递增 `surface_epoch` 并触发 `wc_notify_invalidate_target()`），`wc_set_surface_control(NULL, NULL)` 释放 Swapchain/Scanout 资源，**后台 `wc_core` 与 `captureMouseForced` 保持存活**。
   - **Client 断连**（`wc_cb_client_disconnected()` → `CB_ON_CLIENT_DISCONNECTED`）：`DisplaySessionController` 在主线程校验 `nativeHandle == boundNative && boundNative.isSessionAlive()` 后触发 `MainActivity.onClientDisconnected()`，全量清理转发按键、鼠标按键、屏幕触控、HUD 触控、笔会话并清零 `captureMouseForced`。
   - **Session 终止**（`stopDisplaySession()` / `DisplaySessionService.stopSession()` / `onDestroy()`）：`MainActivity.onDestroy()` 仅 `unbind()` 并 `stopImmersiveAndReleaseInput()`，不销毁后台 `DisplaySessionService` 会话；彻底停止时 `TX_STOP` + `TX_DESTROY` → `WayshimRootHost.destroySessionEntry()` 等待 `inFlight == 0` 后调用 `nativeDestroy()` → `audio_stop/destroy`、`clipboard_bridge_stop/destroy`（严格按 `listen_watch -> client_watch -> wake_watch` 顺序 `wc_unwatch_fd`）、`wc_stop()`、`wc_destroy()`、`consumer_state_release()`。
2. **Host 死亡与恢复**：
   - App 死亡 → `WayshimRootHost` `client.linkToDeath()` → `shutdownAll()` 停止 Input Pipeline、GamepadLease 并销毁全部 `SessionEntry`。
   - `WayshimRootHost` 死亡 → `WayshimHostClient` `linkToDeath()` → `notifyAllHostDied(deadGen)` 清除 `callbackMap` 并通知 `onClientDisconnected()`；`DisplaySessionService.recoverFromHostDeath()` 经 `HostRecoveryPolicy` 在 60s 窗口内执行指数退避重启（`1s -> 2s -> 4s -> 8s -> 16s`），连续崩溃 3 次后停止自动恢复（进程内 JNI 回退已禁用）。

---

## 三、能力状态总表

| 能力 / 链路 | 状态 | 依据 |
| :--- | :--- | :--- |
| Binder 进程隔离、握手、`SessionEntry` 销毁屏障、`hostGeneration` + `boundNative` 校验 | `VERIFIED` | `WayshimHostClient.java`, `WayshimHostProvider.java`, `WayshimRootHost.java`, `DisplaySessionController.java` |
| `Native.configure` 严格 Socket 校验与固定 SDR 输出 | `VERIFIED` | `DisplaySessionService.java`, `native_consumer.c`, `socket_utils.h` |
| `wayland_core` 单 `wl_event_loop`、SPSC `cmd_ring`、`UniqueFd`、Vulkan/SHM/DMA-BUF 导入 | `VERIFIED` | `event_loop.cpp`, `core_state.hpp`, `vk_renderer.cpp`, `vk_dmabuf_ahb.cpp` |
| Root Native Input Pipeline (`evdev` + `SYN_DROPPED` + `Epoch` + `HUD` 回传) & Path B | `VERIFIED` | `input_pipeline_coord.c`, `input_pipeline/*`, `InputBridgeController.java` |
| `Audio` / `Clipboard` / App 进程内 `Camera2` NDK 桥接 | `VERIFIED` | `native_audio.c`, `clipboard_bridge.c`, `CameraServices.java`, `camera_*.c` |
| `CB_NATIVE_INPUT_STATE` 状态回调消费 | `PARTIAL` | `input_pipeline_coord.c` 发送，`Native.PipelineCallbacks.onNativeInputState()` 为空 `default` 实现 |
| 非 Adreno GPU（Mali / Exynos）AHB Direct Scanout | `PARTIAL` | `vk_scanout.cpp` 已实现，`AGENTS.md` 标注待跨硬件真机验证 |
| `camera_service.c` `LocalTransport` 挂载 `wc_watch_fd` 路径 | `PARTIAL` | `camera_service.c` 预留 `g_cam.core`，RootHost 模式下固定使用 App 进程独立 `epoll` 线程 |
| EGL 渲染后端 | **不存在** | 全仓无 EGL 后端，`WC_ERR_EGL` 仅为 `wayland_core.h` 历史枚举名 |
