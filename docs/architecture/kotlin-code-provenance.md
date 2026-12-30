# Kotlin Code Provenance

- **Category A (Self-written low-level / IPC / JNI / Vendor)**:
  - `Native.kt`, `WayshimRootHost.kt`, `WayshimHostClient.kt`, `WayshimHostProvider.kt`, `WayshimHostBridge.kt`, `HostRecoveryPolicy.kt`, `CameraServices.kt`, `OplusRefreshRateLease.kt`, `SuCommand.kt` (9 files).
- **Category B (Unmodified upstream framework)**:
  - **0 files**. All legacy upstream classes have been replaced or rewritten.
- **Category C (Self-written Kotlin adapters, controllers, input decoders, and UI)**:
  - All remaining **71 files** (`MainActivity*`, `DisplaySession*`, `Input*`, `Immersive*`, `Touchpad`, `CapturedPointerController`, `Key*`, `Tablet*`, `VirtualKeyboard*`, `Hud*`, `Settings*`, `EditorialUi`, `AppSettingsStore`, `ContainerSessionStore`, `Clipboard`, `LocaleHelper`, `SecondaryActivity`, `DisplayViewport`, `Gamepad*`).
- **Category D (Upstream modified by this project)**:
  - **0 files**. Conceptual references only (`Touchpad` references AOSP `libgestures`; `SnapGeometryEngine` / `HudOverlayView` reference Zalith Launcher / PojavLauncher).
- **Category E (Third-party source)**:
  - **0 external library files** (`HudVectorIcons` embeds Lucide SVG path data).
