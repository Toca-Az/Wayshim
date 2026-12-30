# Wayshim

[English](README.md) | 简体中文

## 简介

**Wayshim** 是一个面向 Android 平台的 Wayland 显示、输入、音频、相机与剪贴板消费端项目，底层由独立封装的纯 C11 / C++20 服务端核心库 `wayland_core`（`libwayland_core.so`）驱动。它能够让运行在 Linux 容器中的桌面环境（如 KDE Plasma、GNOME、Hyprland、niri 等各类 Wayland 合成器），通过 Vulkan 与 `AHardwareBuffer` 零拷贝直出（Scanout）到 Android `Surface` / `SurfaceControl`。

为了在 **Android SELinux `Enforcing` 模式**下**不引入额外的 Magisk/KernelSU SELinux 策略模块、也不修改第三方容器二进制**即可稳定运行，项目采用单一 Root 宿主进程架构隔离 UI 与特权 Wayland 服务：

* **App 进程侧（`Native` + `WayshimHostClient`）**：`Native` 作为 App 侧的 Binder 会话代理，通过 `WayshimHostClient` 与 `WayshimHostProvider` 完成握手、拉起并维护与特权宿主的 Binder 连接及断连恢复。
* **Root 宿主侧（`WayshimRootHost` + `SessionEntry`）**：通过 `su` + `app_process` 在 `su` 域内运行，直接接收容器跨进程 `SCM_RIGHTS` FD（`wl_shm` / `DMA-BUF` / 管道），由 `SessionEntry` 保护 `nativeHandle` 生命周期免受并发 RPC 与关闭竞态影响，并调用 `Native` JNI 入口驱动 `libwayland_core.so` 将画面零拷贝渲染到 App 传入的 `Surface` / `SurfaceControl`。

---

## 核心特性

* **零拷贝 Wayland 显示**：基于 Vulkan / `AHardwareBuffer` / `ASurfaceControl` 实现零拷贝直出，支持多窗口（`SecondaryActivity`）与厂商 VRR 刷新率自适应。
* **多模式输入与手写笔**：支持屏幕直触、虚拟触控板、手写笔压感与倾角（`TabletInput`）、硬件鼠标指针捕获，以及面向物理键鼠/手柄的 Root 原生输入管线（`evdev` + `GamepadInputLease`）。
* **HUD 悬浮控制与虚拟键盘**：内置可视化 HUD 布局编辑器（支持自由按键、十字方向键、指点杆、滚轮条与超级手势按钮），并提供浮动 / 分体弧形虚拟键盘。
* **音视频与剪贴板桥接**：低延迟 AAudio 双向音频桥、Camera2 NDK 相机桥接，以及支持大文本分块（>256 KiB）的 `ClipboardManager` 双向剪贴板同步。
* **SELinux 兼容的进程隔离**：仅通过单一 Binder 边界隔离非特权 App UI 与特权 `WayshimRootHost`（`su + app_process`），支持宿主异常退出自动指数退避恢复。

---

## 架构与目录结构

* `wayland_core/` — 独立封装的纯 C11 ABI / C++20 Wayland 服务端核心库（`libwayland_core.so`）、Vulkan/AHB 渲染器与 CTest 测试套件。
* `consumers/wayshim/android_consumer/` — Kotlin Android 客户端、`WayshimRootHost`、JNI 桥接层（`libwayshim_consumer.so`）、Root 原生输入管线及 JVM / 原生测试。
* `scripts/` — Android 原生依赖的交叉编译辅助脚本。
* `docs/architecture/` — 详细架构文档：[总体架构基线](docs/architecture/overall-architecture.md)、[全链路说明](docs/architecture/wayshim_global_architecture_chain.md)、[全局架构图 (SVG)](docs/architecture/wayshim_global_architecture_portrait.svg) 与 [Kotlin 模块索引](docs/architecture/kotlin-module-map.md)。

```mermaid
flowchart TD
    subgraph Container["Linux 容器"]
        App["Linux 应用 / Steam / XWayland"]
        Compositor["Wayland 合成器 (KDE / GNOME / Hyprland / niri)"]
        Proxy["wayshim-wayland-proxy"]
        App --> Compositor --> Proxy
    end

    Proxy -- "AF_UNIX + SCM_RIGHTS (wl_shm / AHB FD)" --> Core

    subgraph RootHost["WayshimRootHost (su + app_process)"]
        Session["SessionEntry (nativeHandle + 并发销毁保护)"]
        NativeJni["Native JNI 入口"]
        Core["libwayland_core.so (Wayland 服务端 + Vulkan/AHB)"]
        Session --> NativeJni --> Core
    end

    subgraph AndroidApp["Wayshim App (com.wayshim.wayland, untrusted_app)"]
        UI["MainActivity / DisplaySessionService + 输入 / 剪贴板"]
        NativeClient["Native (App 侧 Binder 代理)"]
        Provider["WayshimHostProvider (uid == 0 鉴权)"]
        Client["WayshimHostClient (宿主生命周期与断连恢复)"]
        UI --> NativeClient --> Client
    end

    Provider -. "Binder 握手" .- RootHost
    Client -- "Binder (Surface, SurfaceControl, 批量触控, >256KiB 分块剪贴板)" --> Session
    Core -- "ASurfaceControl / ANativeWindow (零拷贝 Scanout)" --> SF["Android SurfaceFlinger"]
```

---

## 前置要求

### 运行环境
* **Android 系统**：Android 11 及以上（`minSdk 30`、`targetSdk 37`），`arm64-v8a` 架构设备。
* **Root 环境（`su`）**：KernelSU 或 Magisk（用于在 `SELinux = Enforcing` 下拉起 `WayshimRootHost`）。
* **Linux 容器**：已部署 Wayland 合成器（KDE Plasma、GNOME、Hyprland、niri 等）与 Wayshim 容器侧运行时桥接组件。

### 编译环境（源码构建）
* **JDK**：17 及以上
* **Android SDK**：`platforms;android-37`
* **Android NDK**：`29.0.13113456`（Gradle 构建） / `r27c`（`scripts/build_wayland_android.sh`）
* **Linux 宿主机编译工具**：`cmake`、`gcc`/`g++`（支持 C++20 / C11）、`wayland-scanner`

---

## 使用方法

### 1. 设备端使用
1. 在设备下载并安装 Release 正式版 APK（如从 Releases 获取或自行构建的 Release 包）。
2. 打开 **Wayshim**，在 KernelSU / Magisk 弹出 Root 授权提示时**永久授予 `su` 权限**。
3. 启动你的 Linux 容器与 Wayland 桌面会话（例如通过 `wayshim-session-start.sh` 拉起）。
4. Wayshim 会自动完成 `WayshimRootHost` Binder 握手并将容器桌面零拷贝呈现到屏幕上。

### 2. 源码编译与测试

* **宿主机 `wayland_core` CTest（Linux）**：
  ```bash
  cmake -S wayland_core -B /tmp/build_wc_check -DCMAKE_BUILD_TYPE=Release
  cmake --build /tmp/build_wc_check -j8
  ctest --test-dir /tmp/build_wc_check --output-on-failure
  ```

* **原生 JNI 宿主单测（ASan + UBSan）**：
  ```bash
  bash consumers/wayshim/android_consumer/app/src/test/native/run_native_tests.sh
  ```

* **编译 Android 端 `libwayland_core.so`**：
  ```bash
  bash scripts/build_wayland_android.sh
  ```

* **运行 Android 单元测试并打包 APK**：
  ```bash
  cd consumers/wayshim/android_consumer
  ./gradlew testPlainDebugUnitTest assemblePlainDebug
  ```

---

## 使用建议

* **永久授予 Root 并关闭电池优化**：建议首次启动时永久授予 `su` 权限以保证会话拉起流畅，并将 Wayshim 加入系统电池优化白名单，避免切后台或多任务时前台显示服务被系统回收。
* **合理配置分辨率、缩放与刷新率**：可在设置中根据平板屏幕或外接显示器比例调整自定义分辨率与缩放倍率，并按硬件能力匹配刷新率。
* **按场景切换输入模式**：日常桌面精细操作推荐使用触控板模式；绘画或触屏应用可切换直触/手写笔模式；外接物理键鼠或手柄时开启 Root 原生输入管线（沉浸式独占外设模式），让快捷键与相对指针直通桌面而不触发系统手势冲突。
* **按需调节音频延迟与保活**：根据使用场景（游戏/实时音视频或日常办公续航）在设置中调整扬声器与麦克风延迟预设及音频保活策略。
* **保持容器侧运行时组件同步**：建议容器内的 `wayshim-wayland-proxy`、`wayshim-clipboard-bridge` 等组件与 App 版本保持同步，以获得完整的协议与外设支持。

---

## 兼容性与常见问题排查

* **Root 与设备架构要求**：仅支持 `arm64-v8a` 且需 Root（`su`）权限；在 `SELinux = Enforcing` 环境下无 Root 权限将无法拉起 `WayshimRootHost`。
* **GPU 直出兼容性**：`AHardwareBuffer` Direct Scanout（`vk_scanout.cpp`）已在 Adreno 平台验证，Mali / Exynos 设备仍在跨硬件验证阶段。
* **黑屏或无法连接会话**：请确认已授予永久 `su` 权限、容器内 Wayland 合成器已正常启动，且容器运行目录下存在对应的 `wayland-0` Socket。

---

## 鸣谢

* **[SuperTurtleDev/anland](https://github.com/SuperTurtleDev/anland)** — 感谢原 Anland 项目（Protocol For Wayland run on android）奠定的基础。
* **[Wayland](https://wayland.freedesktop.org/)** — 提供现代 Wayland 显示协议体系与生态。
* **[DroidSpaces](https://github.com/ravindu644/Droidspaces-OSS)** — 提供 Android 下轻量级、类 LXC 的 Linux 容器运行环境。
* **[libffi](https://sourceware.org/libffi/)** — Wayland 依赖所使用的底层 FFI 库。
* **[Android NDK](https://github.com/android/ndk)**（`Vulkan`、`AHardwareBuffer`、`ASurfaceControl`、`AAudio`、`Camera2`） — 提供低延迟图形、音频与相机原生接口。
* **[scrcpy](https://github.com/Genymobile/scrcpy) / [Termux:X11](https://github.com/termux/termux-x11) / [Shizuku](https://github.com/RikkaApps/Shizuku)** — 为 `app_process` 独立宿主、跨进程 Binder `Surface` 传递与 `ContentProvider` 握手方案提供了重要的架构灵感。

---

## 开源协议

本项目采用 **GNU General Public License v3.0 (GPL-3.0)** 开源协议，详情请参阅 [LICENSE](LICENSE)。
