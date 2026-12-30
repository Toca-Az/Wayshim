# Wayshim Overall Architecture & Engineering Baseline

## 1. System Overview

Wayshim separates the untrusted Android UI process (`com.wayshim.wayland`) from the privileged Wayland server (`WayshimRootHost` + `libwayland_core.so`) across a single Binder boundary:

```mermaid
flowchart TD
    Container["Linux Container (Wayland Compositor + wayshim-wayland-proxy)"] -- "AF_UNIX + SCM_RIGHTS (wl_shm / DMA-BUF)" --> Core

    subgraph RootHost["WayshimRootHost (su + app_process)"]
        Session["SessionEntry (nativeHandle + inFlight/closing)"]
        NativeJni["Native JNI Entry Points"]
        Core["libwayland_core.so (Wayland Server + Vulkan/AHB)"]
        Session --> NativeJni --> Core
    end

    subgraph AndroidApp["Wayshim App Process"]
        UI["MainActivity / DisplaySessionService"]
        Settings["AppSettingsStore (Single SharedPreferences Truth)"]
        NativeProxy["Native (App Binder Proxy)"]
        Client["WayshimHostClient"]
        Provider["WayshimHostProvider (uid == 0 check)"]
        UI --> NativeProxy --> Client
        UI --> Settings
    end

    Provider -. "Binder Handshake" .- RootHost
    Client -- "Binder (Surface, SurfaceControl, TouchBatch, Chunked Clipboard)" --> Session
    Core -- "ASurfaceControl / ANativeWindow (Zero-Copy Scanout)" --> SF["Android SurfaceFlinger"]
```

---

## 2. Test Coverage Baseline

| Test Suite | Scope | Status | Notes |
| :--- | :--- | :--- | :--- |
| **Kotlin JVM Unit Tests** (`testPlainDebugUnitTest`) | `WayshimRootHostLifecycleTest`, `WayshimHostBridgeTest`, `DisplayViewportTest`, `TouchLedgerTest`, `TabletInputTest`, `HudTouchEventAssemblerTest`, `HudDpadInputTest`, `HudButtonPressTest`, `ImmersiveInputControllerTest`, `AutomaticImmersiveEntryTest` | **Covered (10 classes / 61 tests)** | Verified passing via Gradle offline test runner |
| **Native JNI Host Tests** (`run_native_tests.sh`) | 9 test files / 11 suites (`socket_utils_test.c`, `clipboard_bridge_test.c`, `camera_protocol_test.c`, `consumer_state_lifecycle_test.c`, `input_decoder_test.c`, `input_router_test.c`, `input_pipeline_integration_test.c`, `binder_cb_queue_test.c`, `device_mgr_lifecycle_test.c`) | **Covered (11/11 suites PASS)** | `consumers/wayshim/android_consumer/app/src/test/native/` (ASan + UBSan) |
| **Wayland Core Lifecycle & Protocol Stress** (`ctest`) | `core_lifecycle_test.cpp`, `core_protocol_stress_test.cpp`, `core_input_reset_test.cpp`, `wc_contract_cpp_check` | **Covered (4/4 tests PASS)** | `wayland_core/src/tests/` |
| **Binder Cross-Process / JNI Real-Device** | `WayshimRootHost` + `SurfaceControl` + Vulkan/AHB + Camera2 | **Manual / Device-only** | Cannot be automated in plain JVM unit tests; requires `su` + Android device |

---

## 3. Architecture Constraints (For Any Future Abstraction)

Before adding any new interface, controller, helper, or adapter, the author must answer:
1. What concrete complexity does it isolate?
2. Why cannot it be implemented directly?
3. Does it introduce a new state source?
4. Does it add lifecycle ownership responsibilities?
5. Does it add cross-module dependencies?
6. Is there a test proving its value?

If these cannot be answered clearly, prefer direct implementation.

---

## 4. Refactoring Stop Criteria

Structural governance concludes when:
- Known critical lifecycle races are fixed (`WayshimRootHost` create/shutdown race fixed & tested).
- Key unit tests pass (`61/61` JVM unit tests passing, `11/11` native JNI host suites passing, `4/4` `wayland_core` ctest targets passing).
- Kotlin core module responsibilities and provenance are documented (`docs/architecture/`).
- Upstream vs self-written boundaries are explicit.
- Major confirmed duplicate state/forwarding mechanisms are removed (`AppSettingsStore` single entry point, unified `OplusRefreshRateLease` teardown, `TouchLedger.BatchBuffer`, `IModifierProvider` removed).
- Remaining complexity has clear justification (e.g., Vulkan/DMA-BUF sync, Android vendor driver compatibility, protocol state machines).

---

## 5. Global Portrait Architecture & Data-Flow Diagram

For the full end-to-end call chains (Startup, Graphics Output, Input Pipeline, and Teardown/Recovery) across Android App, Binder IPC, `WayshimRootHost`, JNI, `wayland_core`, and Linux Containers, see [wayshim_global_architecture_chain.md](wayshim_global_architecture_chain.md):

![Wayshim Global Architecture Portrait](wayshim_global_architecture_portrait.svg)
