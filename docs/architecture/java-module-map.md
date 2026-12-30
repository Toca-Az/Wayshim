# Android Module Map (`com.wayshim.consumer`)

Total active Kotlin files: **80** (migrated 1:1 from Java; 0 `.java` files remain, after retiring the legacy evdev / `InputGrab` path in Phase 2-C).

## 1. Application & Lifecycle (6 files)
- `MainActivity`: Thin Activity coordinator (`SurfaceHolder.Callback`, `Native.ActivityCallbacks`), unified `stopImmersiveAndReleaseInput()` & `syncOplusRefreshRatePolicy()`.
- `SecondaryActivity`: Manifest-distinct `MainActivity` subclass for multi-window (`documentLaunchMode="always"`).
- `MainActivityOverlayHelper`: View tree construction, HUD & VirtualKeyboard attachment, insets, `su` background whitelist check.
- `MainActivityMediaHelper`: `AudioManager` focus, mic/camera permissions, `CameraServices` / `Native` audio toggles.
- `DisplaySessionController`: Activity-side `DisplaySessionService` binding, session switching, Surface reconnect debounce, Oplus VRR policy, `stopDisplaySession()`.
- `DisplaySessionService`: ForegroundService owning `sessions` map, container `FileObserver`, host death recovery, and `sessionStateListeners`.

## 2. Native, Binder & JNI Integration (7 files)
- `WayshimHostBridge`: Binder transaction codes, `Surface`/`SurfaceControl` Parcel helpers, touch batching, `ChunkAssembler`.
- `WayshimHostClient`: Spawns `WayshimRootHost` via `su + app_process`, manages `hostGeneration` & `callbackMap` (`ClientBinder`).
- `WayshimHostProvider`: `ContentProvider` handshake verifying `callingUid == 0`.
- `HostRecoveryPolicy`: 60s rolling-window exponential backoff (`1s..16s`) for host deaths.
- `Native`: App-side Binder session proxy + package-private `static native` JNI declarations.
- `WayshimRootHost`: Privileged `app_process` host with `SessionEntry` (`inFlight`/`closing`/`hostShuttingDown`), `SessionOps` test seam, and `GamepadInputLease` lifecycle management.
- `CameraServices`: Loads `libwayshim_consumer.so` and exposes `Camera2` NDK JNI entry points.

## 3. Platform Bridge & Stores (6 files)
- `AppSettingsStore`: **Single source of truth** for `wayshim_settings` `SharedPreferences` (`prefs(Context)` + typed getters/setters).
- `ContainerSessionStore`: In-memory active/disabled container state and `<cacheDir>/containers/<id>/wayland-0` discovery.
- `Clipboard`: `ClipboardManager` <-> `Native.ClipboardCallbacks` bridge.
- `OplusRefreshRateLease`: Ref-counted vendor `oplus_vrr_service` Binder lease.
- `SuCommand`: Bounded-time/bytes `su -c` process runner.
- `LocaleHelper`: App UI language wrapper.

## 4. Input & Interaction (17 files)
- **Path B (Android Framework)**: `InputBridgeController`, `CapturedPointerController`, `Touchpad`, `TouchLedger` (`BatchBuffer`), `MotionEventFilter` (`effectiveButtonState`), `KeyInputDispatcher`, `KeyCodeMapper`, `KeyResolver`, `LocalShortcuts`, `TabletBridge`, `TabletInput`.
- **Path A (Root Native Pipeline & Companion)**: `ImmersiveInputController`, `ImmersiveInputSource`, `AutomaticImmersiveEntry`, `HudTouchEventAssembler`, `GamepadInputLease`, `GamepadDeviceIdentity`.

## 5. Virtual Keyboard (8 files)
- `VirtualKeyboardView`, `VirtualKeyboardLayoutHelper`, `VirtualKeyboardRenderer`, `VirtualKeyboardKey`, `VirtualKeyboardIcons`, `KeyboardKeySpecs`, `KeyboardKeyPolicy`, `KeyboardWingsDialog`.

## 6. HUD & Settings UI (36 files)
- `DisplayViewport` (fullscreen, cursor hiding, aspect-ratio `SurfaceView` scaling, coordinate conversion).
- `HudEditorActivity`, `hud/HudOverlayView`, `hud/HudEditorController`, `hud/HudLayoutProfile`, `hud/HudLayout`, `hud/HudButton`, `hud/HudAction`, `hud/HudActionDispatcher`, `hud/HudButtonPress`.
- `hud/HudToolbarController`, `hud/HudPropertyInspectorView`, `hud/HudInspectorUi`, `hud/Inspector{Transform,Label,Event,Style}Tab`, `hud/HudKeyPickerDialog`, `hud/ComboBuilderView`, `hud/HudCornerShapePickerView`, `hud/HudDraftingRenderer`, `hud/SnapGeometryEngine`, `hud/HudGroupHelper`.
- `hud/HudGroupView`, `hud/HudFreeformButtonView`, `hud/HudDpadView`, `hud/HudDpadInput`, `hud/HudScrollBarView`, `hud/HudTouchpadView`, `hud/SuperGestureButtonView`, `hud/TrackpointNubView`, `hud/HudVectorIcons`.
- `SettingsActivity`, `SettingsSessionGeneralPages`, `SettingsDisplayAudioTouchpadPages`, `EditorialUi`.
