package com.wayshim.consumer

import android.Manifest
import android.app.Activity
import android.app.ActivityManager
import android.content.Context
import android.content.Intent
import android.content.SharedPreferences
import android.content.pm.PackageManager
import android.content.res.Configuration
import android.hardware.display.DisplayManager
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.util.Log
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.Surface
import android.view.SurfaceHolder
import android.view.SurfaceView
import android.view.WindowManager
import android.widget.FrameLayout
import android.widget.Toast

open class MainActivity : Activity(), SurfaceHolder.Callback, Native.ActivityCallbacks {

    private var surfaceView: SurfaceView? = null
    private var displayFailed = false
    private lateinit var settingsStore: AppSettingsStore
    private var sessionController: DisplaySessionController? = null
    private val viewport = DisplayViewport()
    private val mMediaHelper = MainActivityMediaHelper()

    private val mOverlayHelper = MainActivityOverlayHelper(object : MainActivityOverlayHelper.Host {
        override fun getActivity(): Activity = this@MainActivity
        override fun getNative(): Native? = this@MainActivity.getNative()
        override fun getClipboard(): Clipboard? = this@MainActivity.getClipboard()
        override fun getSettingsStore(): AppSettingsStore = settingsStore
        override fun getSessionController(): DisplaySessionController? = sessionController
        override fun getInputBridge(): InputBridgeController = inputBridge
        override fun getPointerController(): CapturedPointerController = pointerController
        override fun getKeyDispatcher(): KeyInputDispatcher = keyDispatcher
        override fun getViewport(): DisplayViewport = viewport
        override fun relayout() = this@MainActivity.relayout()
        override fun onActivityTouchEvent(event: MotionEvent): Boolean = this@MainActivity.onTouchEvent(event)
        override fun onActivityGenericMotionEvent(event: MotionEvent): Boolean =
            this@MainActivity.onGenericMotionEvent(event)
        override fun stopDisplaySession() = this@MainActivity.stopDisplaySession()
    })

    private var mWindowName = "wayshim"
    private var mRegisteredSocket: String? = null
    private var mRoot: FrameLayout? = null
    private lateinit var pointerController: CapturedPointerController
    private lateinit var inputBridge: InputBridgeController
    private lateinit var keyDispatcher: KeyInputDispatcher

    private var immersive: ImmersiveInputController? = null
    private var hudTouchAssembler: HudTouchEventAssembler? = null
    private var hudLayoutVersion = 1L
    private var immersiveActive = false
    private var mResumed = false
    private var displayRotation = Surface.ROTATION_0

    private val lifecycleHandler = Handler(Looper.getMainLooper())
    private val automaticImmersive = AutomaticImmersiveEntry()
    private val automaticImmersiveEntry = Runnable { tryAutomaticImmersiveEntry() }

    private fun getNative(): Native? = sessionController?.native
    private fun getClipboard(): Clipboard? = sessionController?.clipboard

    private val displayListener = object : DisplayManager.DisplayListener {
        override fun onDisplayAdded(displayId: Int) = Unit
        override fun onDisplayRemoved(displayId: Int) = Unit
        override fun onDisplayChanged(displayId: Int) {
            val d = display
            if (d != null && d.displayId == displayId) {
                sessionController?.pushRefreshRate()
                updateDisplayRotation()
            }
        }
    }

    private fun updateDisplayRotation() {
        display?.let { displayRotation = it.rotation }
    }

    override fun onClientDisconnected() {
        Log.w(TAG, "Wayland client disconnected")
        lifecycleHandler.post {
            keyDispatcher.releaseAllForwardedKeys()
            inputBridge.releaseAllMouseButtons()
            inputBridge.releaseScreenTouches()
            hudTouchAssembler?.cancelAllLocal()
            inputBridge.tabletBridge.resetIdentitySession()
            pointerController.resetCaptureMouseForced()
            mRoot?.post { pointerController.syncPointerCapture() }
        }
    }

    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        if (hasFocus) {
            lifecycleHandler.removeCallbacks(delayedFocusStop)
            scheduleAutomaticImmersiveEntry()
            getNative()?.let { n ->
                n.setFocused(true)
                if (immersive?.isNativePipelineActive == true) {
                    n.setInputTarget(true)
                    syncNativeHudAndViewport()
                }
            }
            syncOplusRefreshRatePolicy()
        } else {
            val imm = immersive
            if (imm != null && mResumed && !imm.source().isLightweightDirect()) {
                Log.i(TAG, "window focus lost; delaying immersive stop")
                lifecycleHandler.removeCallbacks(delayedFocusStop)
                lifecycleHandler.postDelayed(delayedFocusStop, FOCUS_STOP_DELAY_MS)
            }
            getNative()?.let { n ->
                if (immersive?.isNativePipelineActive == true) {
                    n.setInputTarget(false)
                }
                n.setFocused(false)
            }
            cancelLocalTouchAndTablet()
            inputBridge.releaseAllMouseButtons()
        }
        if (hasFocus) {
            getClipboard()?.pushClipboard()
            mRoot?.post { pointerController.syncPointerCapture() }
        } else {
            pointerController.releasePointerCapture(false)
        }
    }

    override fun onDisplayError(error: Int) {
        lifecycleHandler.post {
            if (displayFailed || isFinishing || isDestroyed) return@post
            displayFailed = true
            mOverlayHelper.showDisplayErrorDialog(error)
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        sessionController?.let { sc ->
            if (sc.applyContainerIntent(intent)) sc.switchSessionIfNeeded()
        }
    }

    private fun cancelLocalTouchAndTablet() {
        hudTouchAssembler?.cancelAllLocal()
        inputBridge.tabletBridge.cancelAll(SystemClock.uptimeMillis())
    }

    private fun detachNativeSurface() {
        cancelLocalTouchAndTablet()
        sessionController?.detachNativeSurface()
        inputBridge.tabletBridge.resetIdentitySession()
    }

    private fun stopDisplaySession() {
        cancelLocalTouchAndTablet()
        sessionController?.stopDisplaySession()
        inputBridge.tabletBridge.resetIdentitySession()
    }

    private fun armAutomaticImmersiveEntry() {
        automaticImmersive.arm(SystemClock.uptimeMillis())
        scheduleAutomaticImmersiveEntry()
    }

    private fun scheduleAutomaticImmersiveEntry() {
        lifecycleHandler.removeCallbacks(automaticImmersiveEntry)
        if (automaticImmersive.canAttempt(mResumed, viewport.isSurfaceReady, hasWindowFocus())) {
            lifecycleHandler.post(automaticImmersiveEntry)
        }
    }

    private fun tryAutomaticImmersiveEntry() {
        val imm = immersive ?: return
        if (!automaticImmersive.canAttempt(mResumed, viewport.isSurfaceReady, hasWindowFocus())) return
        val completed = imm.enterAutomatically()
        if (automaticImmersive.retry(completed, SystemClock.uptimeMillis())) {
            lifecycleHandler.postDelayed(automaticImmersiveEntry, 500L)
        } else if (!completed) {
            Log.w(TAG, "automatic immersive entry: input did not become ready")
        }
    }

    private val delayedFocusStop = Runnable {
        val imm = immersive ?: return@Runnable
        if (!hasWindowFocus() && mResumed) {
            Log.i(TAG, "focus remained lost; stopping immersive input")
            if (imm.isActive()) armAutomaticImmersiveEntry()
            stopImmersiveAndReleaseInput()
        }
    }

    private val delayedSurfaceStop = Runnable {
        val imm = immersive ?: return@Runnable
        if (!viewport.isSurfaceReady && mResumed) {
            Log.i(TAG, "surface remained unavailable; stopping immersive input")
            if (imm.isActive()) armAutomaticImmersiveEntry()
            stopImmersiveAndReleaseInput()
        }
    }

    private fun registerWindow() {
        val sc = sessionController ?: return
        val sock = sc.resolveSocketPath()
        if (sock == mRegisteredSocket) return
        mRegisteredSocket?.let { sWindowsBySocket.remove(it, this) }
        sWindowsBySocket[sock] = this
        mRegisteredSocket = sock
    }

    override fun attachBaseContext(newBase: Context) {
        super.attachBaseContext(LocaleHelper.wrap(newBase))
    }

    @Suppress("DEPRECATION")
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        settingsStore = AppSettingsStore.from(this)
        val sc = DisplaySessionController(object : DisplaySessionController.Host {
            override fun getActivity(): Activity = this@MainActivity
            override fun isSecondaryWindow(): Boolean = this@MainActivity is SecondaryActivity
            override fun isDisplayFailed(): Boolean = displayFailed
            override fun onDisplayRotationNeeded() = updateDisplayRotation()
            override fun onBeforeReconnect() {
                pointerController.ensurePointerPosition()
                applyCameraState()
                releaseScreenTouches()
                inputBridge.tabletBridge.resetIdentitySession()
            }
            override fun onAfterReconnect() {
                applyMicState()
                applyAudioLatency()
                applyAudioKeepalive()
            }
            override fun onTouchpadBoundsUpdate() {
                inputBridge.updateTouchpadBounds(null)
            }
            override fun onWindowRegistrationNeeded() = registerWindow()
            override fun onNativeSessionStarted(nativeHandle: Native) {
                val imm = immersive ?: return
                imm.syncNativePipelineHandle(nativeHandle)
                if (imm.isNativePipelineActive) {
                    nativeHandle.setPipelineTarget(pipelineCallbacks)
                    if (hasWindowFocus()) {
                        nativeHandle.setInputTarget(true)
                        syncNativeHudAndViewport()
                        syncNativeInputPrefs()
                    }
                } else {
                    scheduleAutomaticImmersiveEntry()
                }
            }
            override fun onNativeSessionStopped(nativeHandle: Native) {
                if (immersive?.isNativePipelineActive == true) {
                    nativeHandle.setInputTarget(false)
                }
                hudTouchAssembler?.cancelAllLocal()
            }
        }, viewport, settingsStore, lifecycleHandler)
        sessionController = sc

        pointerController = CapturedPointerController(this, viewport, sc, lifecycleHandler)
        inputBridge = InputBridgeController(viewport, sc, pointerController)
        keyDispatcher = KeyInputDispatcher(
            this, viewport, sc, inputBridge, pointerController, mOverlayHelper, lifecycleHandler
        ).apply {
            setSettingsStore(settingsStore)
        }
        pointerController.attachDependencies(inputBridge, null)

        mMediaHelper.setupMediaAudio(this)

        intent?.let { launch ->
            launch.getStringExtra(EXTRA_SOCKET_PATH)?.trim()?.takeIf { it.isNotEmpty() }?.let { sock ->
                sc.socketOverride = sock
            }
            launch.getStringExtra(EXTRA_WINDOW_NAME)?.trim()?.takeIf { it.isNotEmpty() }?.let {
                mWindowName = it
            }
            sc.applyContainerIntent(launch)
        }

        val existing = sWindowsBySocket[sc.resolveSocketPath()]
        if (existing != null && existing !== this && !existing.isFinishing) {
            getSystemService(ActivityManager::class.java)?.moveTaskToFront(existing.taskId, 0)
            finishAndRemoveTask()
            return
        }

        sc.bind()
        setTaskDescription(ActivityManager.TaskDescription(mWindowName))

        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        window.setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_STATE_ALWAYS_HIDDEN)
        window.setDecorFitsSystemWindows(false)

        mOverlayHelper.buildContentView()
        mRoot = mOverlayHelper.getRoot()
        surfaceView = mOverlayHelper.getSurfaceView()?.also { sv ->
            sv.holder.addCallback(this)
        }

        setupFullscreen()
        DisplayViewport.setupCursorHiding(this, surfaceView)

        sc.switchSessionIfNeeded()
        inputBridge.initTouchpads(this, settingsStore.raw())
        updateDisplayRotation()

        val imm = ImmersiveInputController(this, immersiveListener)
        immersive = imm
        hudTouchAssembler = HudTouchEventAssembler(viewport)
        imm.bindNativePipeline(pipelineCallbacks) {
            syncNativeHudAndViewport()
            syncNativeInputPrefs()
        }
        imm.syncNativePipelineHandle(getNative())
        settingsStore.registerListener(nativePrefsListener)
        pointerController.setImmersive(imm)
        keyDispatcher.setImmersive(imm)

        mRoot?.post { pointerController.syncPointerCapture() }

        registerWindow()
        mOverlayHelper.ensureBackgroundWhitelistAndGuide(lifecycleHandler)
    }

    private fun setupFullscreen() = DisplayViewport.setupFullscreen(this)

    override fun onPointerConstraintChanged(active: Boolean) {
        pointerController.onPointerConstraintChanged(active)
    }

    override fun onResume() {
        super.onResume()
        mResumed = true

        inputBridge.tabletBridge.registerDeviceListener(this, lifecycleHandler)
        mMediaHelper.requestMediaAudioFocus()

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
            checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
        ) {
            requestPermissions(arrayOf(Manifest.permission.POST_NOTIFICATIONS), 1003)
        }

        refreshHudOverlay()
        mOverlayHelper.onResumeVirtualKeyboard()
        val sc = sessionController
        sc?.switchSessionIfNeeded()
        sc?.syncDisplayPreferences()
        relayout()

        setupFullscreen()
        getSystemService(DisplayManager::class.java)?.registerDisplayListener(displayListener, null)
        updateDisplayRotation()
        applyCameraState()

        val sv = surfaceView
        if (viewport.isSurfaceReady && sv != null && sc != null) {
            val width = sv.width
            val height = sv.height
            val n = getNative()
            if (width > 0 && height > 0 && n != null) {
                viewport.setViewSize(width, height)
                n.setScreenSize(width, height)
            }
            if (sc.connectedWidth != viewport.viewWidth ||
                sc.connectedHeight != viewport.viewHeight
            ) {
                sc.cancelPendingReconnect()
                sc.reconnectNow(sv.holder.surface)
            }
            sc.pushRefreshRate()
            applyMicState()
            applyAudioLatency()
            applyAudioKeepalive()
        }

        inputBridge.setTouchpadMode(settingsStore.isTouchpadMode())
        inputBridge.applyTouchpadPrefs(settingsStore.raw())
        syncNativeInputPrefs()
        pointerController.clearSuppressed()
        mRoot?.post { pointerController.syncPointerCapture() }

        if (immersive != null) armAutomaticImmersiveEntry()
        registerWindow()
    }

    override fun onPause() {
        super.onPause()
        Log.i(TAG, "onPause: releasing immersive input")
        mResumed = false
        automaticImmersive.cancel()
        lifecycleHandler.removeCallbacks(automaticImmersiveEntry)
        inputBridge.tabletBridge.cancelAll(SystemClock.uptimeMillis())
        inputBridge.tabletBridge.unregisterDeviceListener()
        lifecycleHandler.removeCallbacks(delayedFocusStop)
        lifecycleHandler.removeCallbacks(delayedSurfaceStop)
        stopImmersiveAndReleaseInput()
        pointerController.releasePointerCapture(false)
    }

    override fun onTopResumedActivityChanged(isTopResumedActivity: Boolean) {
        super.onTopResumedActivityChanged(isTopResumedActivity)
        if (isTopResumedActivity) {
            if (immersive?.isActive() == false) armAutomaticImmersiveEntry()
            return
        }
        Log.i(TAG, "lost top resumed activity; releasing immersive input")
        automaticImmersive.cancel()
        lifecycleHandler.removeCallbacks(automaticImmersiveEntry)
        lifecycleHandler.removeCallbacks(delayedFocusStop)
        stopImmersiveAndReleaseInput()
        pointerController.releasePointerCapture(false)
    }

    override fun onStop() {
        super.onStop()
        getSystemService(DisplayManager::class.java)?.unregisterDisplayListener(displayListener)
        detachNativeSurface()
        mMediaHelper.abandonMediaAudioFocus()
    }

    override fun onDestroy() {
        Log.i(TAG, "onDestroy: releasing native and immersive input")
        if (::settingsStore.isInitialized) settingsStore.unregisterListener(nativePrefsListener)
        sessionController?.cancelPendingReconnect()
        lifecycleHandler.removeCallbacks(delayedFocusStop)
        lifecycleHandler.removeCallbacks(delayedSurfaceStop)
        mResumed = false
        automaticImmersive.cancel()
        lifecycleHandler.removeCallbacks(automaticImmersiveEntry)
        mMediaHelper.abandonMediaAudioFocus()
        if (::inputBridge.isInitialized) {
            inputBridge.tabletBridge.cancelAll(SystemClock.uptimeMillis())
            inputBridge.tabletBridge.unregisterDeviceListener()
            stopImmersiveAndReleaseInput()
        }
        if (::pointerController.isInitialized) {
            pointerController.releasePointerCapture(false)
        }
        mRegisteredSocket?.let {
            sWindowsBySocket.remove(it, this)
            mRegisteredSocket = null
        }
        sessionController?.unbind()
        super.onDestroy()
    }

    private fun applyCameraState() {
        mMediaHelper.applyCameraState(this, settingsStore, sessionController?.resolveSocketPath())
    }

    private fun applyAudioLatency() = mMediaHelper.applyAudioLatency(settingsStore, getNative())
    private fun applyAudioKeepalive() = mMediaHelper.applyAudioKeepalive(settingsStore, getNative())
    private fun applyMicState() = mMediaHelper.applyMicState(this, settingsStore, getNative())

    override fun onRequestPermissionsResult(requestCode: Int, permissions: Array<String>, grantResults: IntArray) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        mMediaHelper.onRequestPermissionsResult(this, settingsStore, getNative(), requestCode, grantResults)
    }

    override fun surfaceCreated(holder: SurfaceHolder) = Unit

    override fun surfaceChanged(holder: SurfaceHolder, format: Int, width: Int, height: Int) {
        Log.i(TAG, "surfaceChanged: ${width}x$height")
        lifecycleHandler.removeCallbacks(delayedSurfaceStop)
        viewport.setViewSize(width, height)
        val n = getNative()
        if (width > 0 && height > 0 && n != null) n.setScreenSize(width, height)
        updateDisplayRotation()
        pointerController.ensurePointerPosition()
        viewport.isSurfaceReady = true
        sessionController?.scheduleReconnect(holder)
        scheduleAutomaticImmersiveEntry()

        inputBridge.updateTouchpadBounds(null)
        mRoot?.let { root ->
            root.post { pointerController.syncPointerCapture() }
            sessionController?.let { sc ->
                root.postDelayed({ sc.syncScreenSizeToSurface() }, 500L)
            }
        }
    }

    override fun surfaceDestroyed(holder: SurfaceHolder) {
        Log.i(TAG, "surfaceDestroyed: delaying immersive teardown")
        viewport.isSurfaceReady = false
        if (mResumed && immersive != null) {
            lifecycleHandler.removeCallbacks(delayedSurfaceStop)
            lifecycleHandler.postDelayed(delayedSurfaceStop, SURFACE_STOP_DELAY_MS)
        } else {
            stopImmersiveAndReleaseInput()
        }
        pointerController.releasePointerCapture(false)
        detachNativeSurface()
    }

    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        updateDisplayRotation()
        setupFullscreen()
        mOverlayHelper.handleConfigurationChanged()
    }

    override fun onMultiWindowModeChanged(isInMultiWindowMode: Boolean, newConfig: Configuration) {
        super.onMultiWindowModeChanged(isInMultiWindowMode, newConfig)
        if (!isInMultiWindowMode) setupFullscreen()
        mOverlayHelper.handleMultiWindowModeChanged()
    }

    private fun refreshHudOverlay() {
        mOverlayHelper.refreshHudOverlay()
        syncNativeHudAndViewport()
    }

    private fun relayout() {
        viewport.relayout()
        syncNativeHudAndViewport()
    }

    private val pipelineCallbacks = object : Native.PipelineCallbacks {
        override fun onHudTouch(
            action: Int,
            pointerId: Int,
            x: Float,
            y: Float,
            timeMsec: Int,
            layoutVersion: Long,
            pointerSeq: Int,
            streamGeneration: Long
        ) {
            lifecycleHandler.post {
                hudTouchAssembler?.onHudTouch(action, pointerId, x, y, pointerSeq, streamGeneration)
            }
        }

        override fun onHudCancelAll(cancelGeneration: Long) {
            lifecycleHandler.post { hudTouchAssembler?.onHudCancelAll(cancelGeneration) }
        }

        override fun onLocalShortcut(keycode: Int) {
            val action = LocalShortcuts.actionForEvdevCode(settingsStore.raw(), keycode)
            if (action != LocalShortcuts.ACTION_NONE) {
                keyDispatcher.onLocalShortcut(action)
            }
        }
    }

    private val nativePrefsListener = SharedPreferences.OnSharedPreferenceChangeListener { _, key ->
        when (key) {
            AppSettingsStore.KEY_POINTER_ACCEL,
            AppSettingsStore.KEY_IMMERSIVE_ENABLED,
            AppSettingsStore.KEY_IMMERSIVE_KEYCODE,
            AppSettingsStore.KEY_IMMERSIVE_SCANCODE,
            LocalShortcuts.KEY_HUD_TOGGLE_KEYCODE,
            LocalShortcuts.KEY_HUD_TOGGLE_SCANCODE,
            LocalShortcuts.KEY_CLIP_UP_KEYCODE,
            LocalShortcuts.KEY_CLIP_UP_SCANCODE,
            LocalShortcuts.KEY_CLIP_DOWN_KEYCODE,
            LocalShortcuts.KEY_CLIP_DOWN_SCANCODE -> syncNativeInputPrefs()
            AppSettingsStore.KEY_IMMERSIVE_HUD_TOUCH -> syncNativeHudAndViewport()
        }
    }

    private fun syncNativeInputPrefs() {
        if (immersive?.isNativePipelineActive != true) return
        val n = getNative() ?: return
        val prefs = settingsStore.raw()
        val emaEnabled = prefs.getBoolean(AppSettingsStore.KEY_POINTER_ACCEL, false)
        val shortcuts = LocalShortcuts.collectShortcutEvdevCodes(prefs)
        n.updateInputPrefs(emaEnabled, 0.5f, shortcuts)
    }

    private fun syncNativeHudAndViewport() {
        if (immersive?.isNativePipelineActive != true) return
        val n = getNative() ?: return
        val rotDeg = when (displayRotation) {
            Surface.ROTATION_90 -> 90
            Surface.ROTATION_180 -> 180
            Surface.ROTATION_270 -> 270
            else -> 0
        }
        val physW = viewport.pointerViewWidth().toFloat()
        val physH = viewport.pointerViewHeight().toFloat()
        val vpX = viewport.pointerOriginX().toFloat()
        val vpY = viewport.pointerOriginY().toFloat()
        var vpW = physW
        var vpH = physH
        if (!viewport.isAutoStretch && viewport.customWidth > 0 && viewport.surfaceScale > 0f) {
            vpW = viewport.customWidth * viewport.surfaceScale
            vpH = viewport.customHeight * viewport.surfaceScale
        }
        val coreW = if (viewport.customWidth > 0) viewport.customWidth.toFloat() else physW
        val coreH = if (viewport.customHeight > 0) viewport.customHeight.toFloat() else physH
        val rects = if (settingsStore.isImmersiveHudTouch()) mOverlayHelper.exportHudRectsFlat() else FloatArray(0)
        n.syncHudLayout(
            rotDeg, physW, physH, vpX, vpY, vpW, vpH,
            coreW, coreH, viewport.isAutoStretch, ++hudLayoutVersion, rects
        )
    }

    private val immersiveListener = object : ImmersiveInputController.Listener {
        override fun onImmersiveStateChanged(active: Boolean) {
            inputBridge.tabletBridge.cancelAll(SystemClock.uptimeMillis())
            immersiveActive = active
            if (active) {
                automaticImmersive.cancel()
                lifecycleHandler.removeCallbacks(automaticImmersiveEntry)
                pointerController.releasePointerCapture(false)
                syncOplusRefreshRatePolicy()
            } else {
                hudTouchAssembler?.cancelAllLocal()
                syncOplusRefreshRatePolicy()
                mRoot?.post { pointerController.syncPointerCapture() }
            }
        }

        override fun onNativePipelineStartFailed(source: ImmersiveInputSource) {
            Log.e(TAG, "Native input pipeline failed to start for source=$source")
            Toast.makeText(this@MainActivity, "Native input pipeline failed to start", Toast.LENGTH_SHORT).show()
        }
    }

    private fun releaseScreenTouches() {
        hudTouchAssembler?.cancelAllLocal()
        inputBridge.releaseScreenTouches()
    }

    private fun stopImmersiveAndReleaseInput() {
        immersive?.stop()
        keyDispatcher.releaseAllForwardedKeys()
        releaseScreenTouches()
        syncOplusRefreshRatePolicy()
    }

    private fun syncOplusRefreshRatePolicy() {
        val sc = sessionController
        if (sc != null) {
            sc.syncOplusRefreshRatePolicy(immersiveActive, mResumed, hasWindowFocus())
        } else {
            OplusRefreshRateLease.release(this)
        }
    }

    override fun onTouchEvent(event: MotionEvent): Boolean =
        inputBridge.handleTouchEventFromActivity(event)

    override fun onGenericMotionEvent(event: MotionEvent): Boolean =
        inputBridge.handleGenericMotionEventFromActivity(event) || super.onGenericMotionEvent(event)

    override fun onKeyDown(keyCode: Int, event: KeyEvent): Boolean =
        keyDispatcher.onKeyDown(keyCode, event) || super.onKeyDown(keyCode, event)

    @Deprecated("Deprecated in Java")
    override fun onBackPressed() {
        keyDispatcher.onBackPressed()
    }

    override fun onKeyUp(keyCode: Int, event: KeyEvent): Boolean =
        keyDispatcher.onKeyUp(keyCode, event) || super.onKeyUp(keyCode, event)

    companion object {
        private const val TAG = "Wayshim"
        const val EXTRA_SOCKET_PATH = "socket_path"
        const val EXTRA_WINDOW_NAME = "window_name"
        const val EXTRA_CONTAINER_ID = "container_id"
        private const val FOCUS_STOP_DELAY_MS = 750L
        private const val SURFACE_STOP_DELAY_MS = 750L
        private val sWindowsBySocket = HashMap<String, MainActivity>()
    }
}
