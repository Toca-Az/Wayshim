# Wayshim

English | [简体中文](README.zh-CN.md)

## Overview

**Wayshim** is an Android Wayland display, input, audio, camera, and clipboard consumer backed by a standalone pure-C11 / C++20 `wayland_core` server (`libwayland_core.so`). It enables Linux desktop compositors (such as KDE Plasma, GNOME, Hyprland, niri, and other Wayland compositors running inside a Linux container) to render directly onto an Android `Surface` / `SurfaceControl` using Vulkan and `AHardwareBuffer` zero-copy scanout.

To work cleanly under Android **SELinux Enforcing** without installing extra Magisk/KernelSU SELinux modules or modifying third-party container daemons, Wayshim separates UI and privileged Wayland hosting across a single Binder boundary:

* **App Process (`Native` + `WayshimHostClient`)**: `Native` acts as the app-side Binder client proxy bound to a remote session ID, while `WayshimHostClient` spawns and manages the privileged host connection over `WayshimHostProvider`.
* **Root Host Process (`WayshimRootHost` + `SessionEntry`)**: Runs via `su` + `app_process` in the `su` SELinux domain, receives container `SCM_RIGHTS` file descriptors (`wl_shm` / `DMA-BUF` / pipes) directly, guards each `nativeHandle` lifetime in `SessionEntry` against concurrent RPCs and shutdown, and invokes package-private `Native` JNI entry points to drive `libwayland_core.so` onto the `Surface` / `SurfaceControl` passed over Binder.

---

## Features

* **Zero-Copy Wayland Display**: Vulkan / `AHardwareBuffer` / `ASurfaceControl` direct scanout with multi-window support (`SecondaryActivity`) and vendor VRR refresh-rate integration.
* **Multi-Mode Input & Stylus**: Direct touch, virtual touchpad, stylus pressure/tilt (`TabletInput`), hardware pointer capture, and Root Native Input Pipeline (`evdev` + `GamepadInputLease`) for exclusive keyboard, mouse, and gamepad passthrough.
* **HUD Overlay & Virtual Keyboard**: Customizable on-screen HUD buttons, D-pad, trackpoint, scrollbars, and super-gesture controls with a built-in visual layout editor, plus a floating / split-arc virtual keyboard.
* **Audio, Camera & Clipboard Bridges**: Bidirectional low-latency AAudio bridge, Camera2 NDK video bridge, and chunked `ClipboardManager` synchronization (>256 KiB).
* **SELinux-Clean Process Isolation**: Separates untrusted Android UI from the privileged `WayshimRootHost` (`su + app_process`) across a single Binder boundary with automatic host crash recovery.

---

## Architecture & Project Structure

* `wayland_core/` — Standalone pure-C11 ABI / C++20 Wayland compositor core (`libwayland_core.so`), Vulkan/AHB renderer, and CTest suite.
* `consumers/wayshim/android_consumer/` — Kotlin Android app, `WayshimRootHost`, JNI bridge (`libwayshim_consumer.so`), Root Native Input Pipeline, and JVM / native tests.
* `scripts/` — Cross-compilation helper scripts for Android native dependencies.
* `docs/architecture/` — Detailed architecture documentation: [Overall Architecture](docs/architecture/overall-architecture.md), [End-to-End Chains](docs/architecture/wayshim_global_architecture_chain.md), [Global Diagram (SVG)](docs/architecture/wayshim_global_architecture_portrait.svg), and [Kotlin Module Map](docs/architecture/kotlin-module-map.md).

```mermaid
flowchart TD
    subgraph Container["Linux Container"]
        App["Linux Apps / Steam / XWayland"]
        Compositor["Wayland Compositor (KDE / GNOME / Hyprland / niri)"]
        Proxy["wayshim-wayland-proxy"]
        App --> Compositor --> Proxy
    end

    Proxy -- "AF_UNIX + SCM_RIGHTS (wl_shm / AHB FD)" --> Core

    subgraph RootHost["WayshimRootHost (su + app_process)"]
        Session["SessionEntry (nativeHandle + inFlight guard)"]
        NativeJni["Native JNI Entry Points"]
        Core["libwayland_core.so (Wayland Server + Vulkan/AHB)"]
        Session --> NativeJni --> Core
    end

    subgraph AndroidApp["Wayshim App (com.wayshim.wayland, untrusted_app)"]
        UI["MainActivity / DisplaySessionService + Input / Clipboard"]
        NativeClient["Native (App Binder Proxy)"]
        Provider["WayshimHostProvider (uid == 0 check)"]
        Client["WayshimHostClient (Host Lifecycle & Death Recovery)"]
        UI --> NativeClient --> Client
    end

    Provider -. "Binder Handshake" .- RootHost
    Client -- "Binder (Surface, SurfaceControl, TouchBatch, >256KiB Chunked Clipboard)" --> Session
    Core -- "ASurfaceControl / ANativeWindow (Zero-Copy Scanout)" --> SF["Android SurfaceFlinger"]
```

---

## Prerequisites

### Runtime Environment
* **Android**: Android 11+ (`minSdk 30`, `targetSdk 37`), `arm64-v8a` device.
* **Root (`su`)**: KernelSU or Magisk (required to launch `WayshimRootHost` under `SELinux = Enforcing`).
* **Linux Container**: A running Linux rootfs/container with a Wayland compositor (KDE Plasma, GNOME, Hyprland, niri, etc.) and the Wayshim container runtime bridge.

### Build Environment (From Source)
* **JDK**: 17+
* **Android SDK**: `platforms;android-37`
* **Android NDK**: `29.0.13113456` (Gradle) / `r27c` (`scripts/build_wayland_android.sh`)
* **Linux Host Tools**: `cmake`, `gcc`/`g++` (C++20 / C11), `wayland-scanner`

---

## Usage

### 1. Running on Device
1. Download and install the Release APK from Releases (or your own release build) on your Android device.
2. Launch **Wayshim** and **grant permanent Root (`su`) permission** when KernelSU/Magisk prompts.
3. Start your Linux container and Wayland desktop session (via `wayshim-session-start.sh`).
4. Wayshim automatically connects `WayshimRootHost` over Binder and presents frames to `SurfaceControl`.

### 2. Building & Testing from Source

* **Host `wayland_core` CTest (Linux)**:
  ```bash
  cmake -S wayland_core -B /tmp/build_wc_check -DCMAKE_BUILD_TYPE=Release
  cmake --build /tmp/build_wc_check -j8
  ctest --test-dir /tmp/build_wc_check --output-on-failure
  ```

* **Native JNI Host Tests (ASan + UBSan)**:
  ```bash
  bash consumers/wayshim/android_consumer/app/src/test/native/run_native_tests.sh
  ```

* **Build Android `libwayland_core.so`**:
  ```bash
  bash scripts/build_wayland_android.sh
  ```

* **Run JVM Unit Tests & Build APK**:
  ```bash
  cd consumers/wayshim/android_consumer
  ./gradlew testPlainDebugUnitTest assemblePlainDebug
  ```

---

## Recommendations

* **Grant `su` Permanently & Disable Battery Optimization**: Grant permanent Root permission for smooth session startup, and allow Wayshim to ignore battery optimizations so Android does not kill the foreground display service or background desktop apps while multitasking.
* **Tune Resolution, Scaling & Refresh Rate**: Adjust custom resolution and display scaling (`120` = 1.0x) in Settings to fit your screen or external monitor cleanly, and match the compositor's refresh rate to your panel capabilities.
* **Choose the Right Input Mode**: Use Touchpad mode for fine cursor control on tablets, Direct Touch / Stylus for touch-friendly or drawing workloads, and Root Native Input Pipeline (immersive exclusive peripheral mode) when using a physical mouse, keyboard, or gamepad so shortcuts (`Alt+Tab`, `Super`, etc.) pass straight through to the desktop.
* **Balance Audio Latency & Keepalive**: Configure speaker/microphone latency presets in Settings according to your workload (low-latency for interactive apps/gaming vs. default for battery efficiency).
* **Keep Container Runtime Components in Sync**: Ensure the container-side runtime (`wayshim-wayland-proxy`, `wayshim-clipboard-bridge`, etc.) stays aligned with the Wayshim app version for full protocol and peripheral compatibility.

---

## Compatibility & Troubleshooting

* **Root & Architecture**: Requires an `arm64-v8a` device with Root (`su`). Without Root permission, `WayshimRootHost` cannot start under `SELinux = Enforcing`.
* **GPU Direct Scanout**: `AHardwareBuffer` direct scanout (`vk_scanout.cpp`) is verified on Adreno GPUs; Mali and Exynos devices remain under cross-hardware validation.
* **Session Fails to Connect / Black Screen**: Verify permanent `su` access is granted, confirm the container Wayland compositor is running, and ensure the `wayland-0` socket exists under the container runtime directory.

---

## Acknowledgements

* **[SuperTurtleDev/anland](https://github.com/SuperTurtleDev/anland)** — Original Anland project ("Protocol For Wayland run on android") that laid the foundation for this work.
* **[Wayland](https://wayland.freedesktop.org/)** — Core display protocol and ecosystem.
* **[DroidSpaces](https://github.com/ravindu644/Droidspaces-OSS)** — Lightweight, LXC-like Linux container runtime environment on Android.
* **[libffi](https://sourceware.org/libffi/)** — Foreign function interface used by Wayland dependencies.
* **[Android NDK](https://github.com/android/ndk)** (`Vulkan`, `AHardwareBuffer`, `ASurfaceControl`, `AAudio`, `Camera2`) — Low-latency graphics, audio, and camera primitives.
* **[scrcpy](https://github.com/Genymobile/scrcpy) / [Termux:X11](https://github.com/termux/termux-x11) / [Shizuku](https://github.com/RikkaApps/Shizuku)** — Architectural inspiration for `app_process` hosting, Binder `Surface` transfer, and `ContentProvider` rendezvous patterns.

---

## License

This project is licensed under the **GNU General Public License v3.0** — see the [LICENSE](LICENSE) file for details.
