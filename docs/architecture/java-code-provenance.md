# Java Code Provenance

Classification per `精简工程手册.txt`:
- **Category A (Self-written low-level / IPC / JNI / Vendor)**:
  - `Native.java`, `WayshimRootHost.java`, `WayshimHostClient.java`, `WayshimHostProvider.java`, `WayshimHostBridge.java`, `HostRecoveryPolicy.java`, `CameraServices.java`, `OplusRefreshRateLease.java`, `SuCommand.java` (9 files).
- **Category B (Unmodified upstream Java framework)**:
  - **0 files**. All legacy Anland Java classes have been replaced or rewritten.
- **Category C (Self-written Java adapters, controllers, input decoders, and UI)**:
  - All remaining **70 files** (`MainActivity*`, `DisplaySession*`, `Input*`, `Immersive*`, `Touchpad`, `CapturedPointerController`, `Key*`, `Tablet*`, `VirtualKeyboard*`, `Hud*`, `Settings*`, `EditorialUi`, `AppSettingsStore`, `ContainerSessionStore`, `Clipboard`, `LocaleHelper`, `SecondaryActivity`, `DisplayViewport`, `Gamepad*`).
- **Category D (Upstream modified by this project)**:
  - **0 files**. Conceptual references only (`Touchpad` references AOSP `libgestures`; `SnapGeometryEngine` / `HudOverlayView` reference Zalith Launcher / PojavLauncher).
- **Category E (Third-party source)**:
  - **0 Java library files** (`HudVectorIcons` embeds Lucide SVG path data).
