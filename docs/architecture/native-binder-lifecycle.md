# Native & Binder Lifecycle (`WayshimRootHost` <-> `Native`)

## 1. Host Startup & Handshake
1. `DisplaySessionService` / `Native` calls `WayshimHostClient.getOrStartConnection(ctx)`.
2. `WayshimHostClient` registers a one-time token in `WayshimHostProvider.expectHost(token)` and launches `su -c ... app_process ... WayshimRootHost <authority> <token> <nativeLibDir> <clientUid>`.
3. `WayshimRootHost` prepares `Looper`, loads `libwayshim_consumer.so`, connects to `WayshimHostProvider` (direct `ActivityManager.getContentProviderExternal` reflection with `ContentResolver.call` fallback), exchanges `HostBinder` / `ClientBinder`, and calls `client.linkToDeath(...)`.

## 2. Session Creation & Shutdown Synchronization (`WayshimRootHost`)
- `WayshimRootHost` guards `sessions` (`Map<Long, SessionEntry>`) and `hostShuttingDown` under `synchronized (this)`.
- **`TX_CREATE` (`createSession()`)**:
  1. Under `synchronized (this)`: if `hostShuttingDown`, returns `0L`; otherwise reserves `id = nextSessionId++`.
  2. Outside lock: calls `Native.nativeCreate()`.
  3. Inside `try / finally`: calls `Native.nativeSetStateTarget(handle, ...)` **before** publishing `SessionEntry` into `sessions`.
  4. Under `synchronized (this)`: publishes `sessions.put(id, new SessionEntry(handle))` only if `!hostShuttingDown`.
  5. In `finally`: if `!published` (either `hostShuttingDown` became true or `setStateTarget` threw), destroys `handle` once.
- **`TX_DESTROY` (`destroySession(id)`)**: atomically removes `id` from `sessions` under `synchronized (this)`, then calls `destroySessionEntry(entry)`.
- **`shutdownAll()`**: sets `hostShuttingDown = true`, snapshots & clears `sessions` under `synchronized (this)`, then destroys each `SessionEntry` after draining `entry.inFlight == 0`.
- **Every `nativeHandle` is destroyed at most once.**

## 3. Generation Isolation (`WayshimHostClient`)
`WayshimHostClient` tags each host connection with a monotonic `hostGeneration` so callbacks from a dying host cannot collide with a restarted host's `sessionId` in `callbackMap`.
