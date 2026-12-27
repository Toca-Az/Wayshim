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
| **Java JVM Unit Tests** (`testPlainDebugUnitTest`) | `WayshimRootHost` create/shutdown/death races, `WayshimHostBridge` chunking & backoff, `TouchLedger`, `TabletInput`, `EvdevTabletState`, `HudDpadInput`, `HudButtonPress`, `AutomaticImmersiveEntry` | **Covered (8 classes / 52 tests)** | Verified passing via Gradle offline test runner |
| **Native JNI Host Tests** (`run_native_tests.sh`) | `input_grab`, `socket_utils`, `clipboard_bridge` | **Covered (in repo, not run in this session)** | `consumers/wayshim_v5/android_consumer/app/src/test/native/` |
| **Wayland Core Lifecycle & Protocol Stress** (`ctest`) | `core_lifecycle_test.cpp`, `core_protocol_stress_test.cpp` | **Covered (in repo, not run in this session)** | `wayland_core/src/tests/` |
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
- Key unit tests pass (`52/52` JVM unit tests passing).
- Java core module responsibilities and provenance are documented (`docs/architecture/`).
- Upstream vs self-written boundaries are explicit.
- Major confirmed duplicate state/forwarding mechanisms are removed (`AppSettingsStore` single entry point, unified `OplusRefreshRateLease` teardown, `TouchLedger.BatchBuffer`, `IModifierProvider` removed).
- Remaining complexity has clear justification (e.g., Vulkan/DMA-BUF sync, Android vendor driver compatibility, protocol state machines).
