package com.wayshim.consumer

import android.app.Activity
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.ServiceConnection
import android.os.Handler
import android.os.IBinder
import android.os.SystemClock
import android.view.Display
import android.view.Surface
import android.view.SurfaceHolder
import java.io.File

/**
 * Non-UI controller owning [DisplaySessionService] binding, [Native]
 * transport lifecycle, [SurfaceHolder]/SurfaceControl attachment,
 * and resolution/DPI/refresh-rate synchronization.
 */
class DisplaySessionController(
    private val host: Host,
    private val viewport: DisplayViewport,
    private val store: AppSettingsStore,
    private val handler: Handler
) {
    interface Host {
        fun getActivity(): Activity
        fun isSecondaryWindow(): Boolean
        fun isDisplayFailed(): Boolean
        fun onDisplayRotationNeeded()
        fun onBeforeReconnect()
        fun onAfterReconnect()
        fun onTouchpadBoundsUpdate()
        fun onWindowRegistrationNeeded()
        fun onNativeSessionStarted(nativeHandle: Native) {}
        fun onNativeSessionStopped(nativeHandle: Native) {}
    }

    private var sessionService: DisplaySessionService? = null
    private var sessionBound = false
    var native: Native? = null
        private set
    var clipboard: Clipboard? = null
        private set
    private var boundSocketPath: String? = null
    var socketOverride: String? = null

    private var pendingReconnect: Runnable? = null
    private var lastReconnectTimeMs = 0L
    var connectedWidth: Int = 0
        private set
    var connectedHeight: Int = 0
        private set

    private var customScreenWidth = 0
    private var customScreenHeight = 0
    private var displayScale120 = 120
    private var autoStretch = true

    private val sessionStateListener = Runnable {
        val svc = sessionService ?: return@Runnable
        if (svc.isHostRecoveryPending()) {
            cancelPendingReconnect()
            clearBoundSession()
            return@Runnable
        }
        val handle = native
        if (!host.isSecondaryWindow() || handle == null || !svc.isSessionCurrent(boundSocketPath, handle)) {
            switchSessionIfNeeded()
        }
    }

    private val serviceConnection = object : ServiceConnection {
        override fun onServiceConnected(name: ComponentName?, service: IBinder?) {
            val act = host.getActivity()
            if (act.isFinishing || act.isDestroyed) return
            val svc = (service as DisplaySessionService.LocalBinder).getService().also {
                sessionService = it
            }
            svc.addSessionStateListener(sessionStateListener)
            if (svc.isHostRecoveryPending()) return
            switchSessionIfNeeded()
            val sv = viewport.surfaceView
            if (viewport.isSurfaceReady && sv != null) {
                scheduleReconnect(sv.holder)
            }
        }

        override fun onServiceDisconnected(name: ComponentName?) {
            sessionService?.removeSessionStateListener(sessionStateListener)
            sessionService = null
        }
    }

    fun bind() {
        val act = host.getActivity()
        val sessionIntent = Intent(act, DisplaySessionService::class.java)
        act.startForegroundService(sessionIntent)
        sessionBound = act.bindService(sessionIntent, serviceConnection, Context.BIND_AUTO_CREATE)
    }

    private fun clearBoundSession() {
        native = null
        clipboard = null
        boundSocketPath = null
        connectedWidth = 0
        connectedHeight = 0
    }

    fun unbind() {
        cancelPendingReconnect()
        native?.setActivityTarget(null)
        clearBoundSession()
        sessionService?.removeSessionStateListener(sessionStateListener)
        if (sessionBound) {
            host.getActivity().unbindService(serviceConnection)
            sessionBound = false
        }
        sessionService = null
    }

    fun applyConnectionConfig() {
        val handle = native ?: return
        DisplaySessionService.applySessionConfig(host.getActivity(), store, handle, resolveSocketPath())
        customScreenWidth = store.getCustomWidth()
        customScreenHeight = store.getCustomHeight()
        autoStretch = store.isAutoStretch()
        displayScale120 = store.getDisplayScale120()
        viewport.updateDisplayConfig(customScreenWidth, customScreenHeight, autoStretch)
    }

    fun syncDisplayPreferences() {
        autoStretch = store.isAutoStretch()
        val newCustomW = store.getCustomWidth()
        val newCustomH = store.getCustomHeight()
        val newScale120 = store.getDisplayScale120()
        val handle = native
        if (handle != null) {
            if (newCustomW != customScreenWidth || newCustomH != customScreenHeight) {
                customScreenWidth = newCustomW
                customScreenHeight = newCustomH
                handle.setCustomResolution(customScreenWidth, customScreenHeight)
            }
            if (newScale120 != displayScale120) {
                displayScale120 = newScale120
                handle.setDisplayScale(displayScale120)
            }
        } else {
            customScreenWidth = newCustomW
            customScreenHeight = newCustomH
            displayScale120 = newScale120
        }
        viewport.updateDisplayConfig(customScreenWidth, customScreenHeight, autoStretch)
    }

    fun resolveSocketPath(): String {
        val sock = socketOverride?.trim()
        if (!sock.isNullOrEmpty()) return sock
        val act = host.getActivity()
        if (host.isSecondaryWindow()) {
            return File(act.cacheDir, "wayland-wayshim-1").absolutePath
        }
        sessionService?.getLatestConnectedSocketPath()?.let { return it }
        return ContainerSessionStore.resolveSocketPath(act, ContainerSessionStore.getActiveContainerId(act))
    }

    fun applyContainerIntent(intent: Intent?): Boolean {
        if (intent == null || host.isSecondaryWindow()) return false
        val sock = intent.getStringExtra(MainActivity.EXTRA_SOCKET_PATH)
        if (!sock.isNullOrBlank()) return false
        val cid = intent.getStringExtra(MainActivity.EXTRA_CONTAINER_ID)?.trim()
        if (cid.isNullOrEmpty()) return false
        socketOverride = null
        val act = host.getActivity()
        ContainerSessionStore.setActiveContainerId(act, cid)
        sessionService?.promoteSession(ContainerSessionStore.resolveSocketPath(act, cid))
        return true
    }

    fun switchSessionIfNeeded() {
        val svc = sessionService ?: return
        if (svc.isHostRecoveryPending()) return
        val currentHandle = native
        val currentSock = boundSocketPath
        val staleHandle = currentHandle == null || currentSock == null || !svc.isSessionCurrent(currentSock, currentHandle)
        if (!staleHandle && host.isSecondaryWindow()) return
        if (!staleHandle && !socketOverride.isNullOrBlank()) return
        val desiredSocket = resolveSocketPath()
        if (!staleHandle && currentSock == desiredSocket) return

        cancelPendingReconnect()
        if (!staleHandle) {
            currentHandle.setFocused(false)
            svc.detachSurface(currentSock)
            svc.unbindActivity(currentSock)
        } else {
            connectedWidth = 0
            connectedHeight = 0
            boundSocketPath = null
        }
        val newEntry = svc.acquireSession(desiredSocket)
        boundSocketPath = newEntry.socketPath
        native = newEntry.nativeHandle
        clipboard = newEntry.clipboard
        applyConnectionConfig()
        svc.syncConfiguredSessions()

        val sv = viewport.surfaceView
        val surface = sv?.holder?.surface
        if (viewport.isSurfaceReady && surface != null && surface.isValid) {
            val vw = viewport.viewWidth
            val vh = viewport.viewHeight
            if (vw > 0 && vh > 0) newEntry.nativeHandle.setScreenSize(vw, vh)
            startNative(surface)
            if (host.getActivity().hasWindowFocus()) {
                newEntry.nativeHandle.setFocused(true)
                newEntry.clipboard.pushClipboard()
            }
        }
        host.onWindowRegistrationNeeded()
    }

    fun startNative(surface: Surface?) {
        val handle = native ?: return
        if (host.isDisplayFailed()) return
        val vw = viewport.viewWidth
        val vh = viewport.viewHeight
        if (vw > 0 && vh > 0) handle.setScreenSize(vw, vh)
        val sv = viewport.surfaceView
        val sc = sv?.surfaceControl?.takeIf { it.isValid }
        val act = host.getActivity()
        val activityTarget = (act as? Native.ActivityCallbacks)?.let { target ->
            object : Native.ActivityCallbacks {
                override fun onClientDisconnected() {
                    handler.post {
                        if (native === handle && handle.isSessionAlive()) {
                            target.onClientDisconnected()
                        }
                    }
                }

                override fun onDisplayError(error: Int) {
                    target.onDisplayError(error)
                }

                override fun onPointerConstraintChanged(active: Boolean) {
                    handler.post {
                        if (native === handle && handle.isSessionAlive()) {
                            target.onPointerConstraintChanged(active)
                        }
                    }
                }
            }
        }
        handle.start(surface, sc, clipboard, activityTarget)
        boundSocketPath?.let { sessionService?.markSessionStarted(it) }
        if (act.hasWindowFocus()) handle.setFocused(true)
        connectedWidth = vw
        connectedHeight = vh
        lastReconnectTimeMs = SystemClock.uptimeMillis()
        host.onNativeSessionStarted(handle)
    }

    fun cancelPendingReconnect() {
        pendingReconnect?.let {
            handler.removeCallbacks(it)
            pendingReconnect = null
        }
    }

    fun detachNativeSurface() {
        cancelPendingReconnect()
        native?.detachSurface()
        connectedWidth = 0
        connectedHeight = 0
    }

    fun stopDisplaySession() {
        cancelPendingReconnect()
        native?.let {
            host.onNativeSessionStopped(it)
            it.stop()
        }
        connectedWidth = 0
        connectedHeight = 0
    }

    fun scheduleReconnect(holder: SurfaceHolder) {
        if (host.isDisplayFailed() || native == null) return
        val surface = holder.surface
        if (surface == null || !surface.isValid) return
        cancelPendingReconnect()
        val task = Runnable {
            pendingReconnect = null
            reconnectNow(surface)
        }
        pendingReconnect = task
        if (connectedWidth == 0 && connectedHeight == 0) {
            handler.post(task)
        } else {
            handler.postDelayed(task, RECONNECT_DEBOUNCE_MS)
        }
    }

    fun reconnectNow(surface: Surface?) {
        if (host.isDisplayFailed() || !viewport.isSurfaceReady ||
            native == null || surface == null || !surface.isValid
        ) return
        val now = SystemClock.uptimeMillis()
        if (viewport.viewWidth == connectedWidth && viewport.viewHeight == connectedHeight &&
            now - lastReconnectTimeMs < RECONNECT_COOLDOWN_MS
        ) return

        host.onDisplayRotationNeeded()
        host.onBeforeReconnect()
        connectedWidth = 0
        connectedHeight = 0
        applyConnectionConfig()
        startNative(surface)
        pushRefreshRate()
        host.onAfterReconnect()
    }

    fun syncScreenSizeToSurface() {
        val sv = viewport.surfaceView ?: return
        if (!viewport.isSurfaceReady || native == null) return
        val width = sv.width
        val height = sv.height
        if (width <= 0 || height <= 0 ||
            (width == viewport.viewWidth && height == viewport.viewHeight)
        ) return
        viewport.setViewSize(width, height)
        native?.setScreenSize(width, height)
        host.onDisplayRotationNeeded()
        host.onTouchpadBoundsUpdate()
        scheduleReconnect(sv.holder)
    }

    fun pushRefreshRate() {
        val d = host.getActivity().display ?: return
        native?.setRefreshRate(d.refreshRate)
    }

    fun syncOplusRefreshRatePolicy(immersiveActive: Boolean, resumed: Boolean, hasFocus: Boolean) {
        val act = host.getActivity()
        val want = immersiveActive && resumed && hasFocus && store.isOplusRefreshRateLockEnabled()
        if (want) {
            OplusRefreshRateLease.acquire(act)
            setPreferredMaxRefreshRate(true)
        } else {
            OplusRefreshRateLease.release(act)
            setPreferredMaxRefreshRate(false)
        }
    }

    private fun setPreferredMaxRefreshRate(enable: Boolean) {
        val act = host.getActivity()
        val window = act.window ?: return
        val lp = window.attributes
        var targetModeId = 0
        if (enable) {
            val display = act.display
            if (display != null) {
                val current = display.mode
                var bestRate = current?.refreshRate ?: 0f
                var bestId = 0
                for (m in display.supportedModes) {
                    if (current != null &&
                        (m.physicalWidth != current.physicalWidth || m.physicalHeight != current.physicalHeight)
                    ) continue
                    if (m.refreshRate > bestRate) {
                        bestRate = m.refreshRate
                        bestId = m.modeId
                    }
                }
                targetModeId = if (bestId != 0) bestId else (current?.modeId ?: 0)
            }
        }
        if (lp.preferredDisplayModeId != targetModeId) {
            lp.preferredDisplayModeId = targetModeId
            window.attributes = lp
        }
    }

    companion object {
        private const val RECONNECT_DEBOUNCE_MS = 350L
        private const val RECONNECT_COOLDOWN_MS = 1200L
    }
}
