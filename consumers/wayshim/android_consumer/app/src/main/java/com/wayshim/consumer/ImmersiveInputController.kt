package com.wayshim.consumer

import android.content.Context
import android.content.SharedPreferences
import android.os.SystemClock
import android.view.KeyEvent
import android.widget.Toast
import java.util.function.BooleanSupplier

/**
 * Owns immersive input: which source is configured, which one is running, and
 * driving the Root Native Input Pipeline as the sole Path A implementation.
 */
internal class ImmersiveInputController {
    interface Listener {
        fun onImmersiveStateChanged(active: Boolean)
        fun onNativePipelineStartFailed(source: ImmersiveInputSource)
    }

    fun interface Clock {
        fun uptimeMillis(): Long
    }

    private val ctx: Context?
    private val listener: Listener?
    private val clock: Clock
    private val testPrefs: SharedPreferences?
    private val testNativeStarter: BooleanSupplier?

    private var runningSource = ImmersiveInputSource.DIRECT_EVENT_NODES
    var isNativePipelineActive: Boolean = false
        private set
    var isPendingNativeStart: Boolean = false
        private set
    private var testNativeBound = false
    private var boundNative: Native? = null
    private var pipelineCallbacks: Native.PipelineCallbacks? = null
    private var onNativePipelineSynced: Runnable? = null

    private var suppressedEvdevCode = -1
    private var suppressedDeadlineMs = 0L

    constructor(context: Context, listener: Listener?) {
        this.ctx = context
        this.listener = listener
        this.clock = Clock { SystemClock.uptimeMillis() }
        this.testPrefs = null
        this.testNativeStarter = null
    }

    @JvmOverloads
    constructor(
        testPrefs: SharedPreferences,
        testNativeStarter: BooleanSupplier,
        listener: Listener? = null,
        clock: Clock? = null
    ) {
        this.ctx = null
        this.listener = listener
        this.clock = clock ?: Clock { SystemClock.uptimeMillis() }
        this.testPrefs = testPrefs
        this.testNativeStarter = testNativeStarter
    }

    fun bindNativePipeline(callbacks: Native.PipelineCallbacks?, onSynced: Runnable?) {
        pipelineCallbacks = callbacks
        onNativePipelineSynced = onSynced
    }

    fun syncNativePipelineHandle(n: Native?) {
        boundNative = n
        if (n != null && isPendingNativeStart && !isNativePipelineActive) {
            isPendingNativeStart = false
            startNativePipeline(source())
        }
    }

    fun syncNativeBoundForTest(bound: Boolean) {
        testNativeBound = bound
        if (bound && isPendingNativeStart && !isNativePipelineActive) {
            isPendingNativeStart = false
            startNativePipeline(source())
        }
    }

    private fun isNativeHandleReady(): Boolean =
        boundNative != null || (ctx == null && testNativeBound)

    fun enterAutomatically(): Boolean {
        val prefs = prefs()
        val current = ImmersiveInputSource.read(prefs)
        val autoDefault = current.isLightweightDirect()
        if (!AutomaticImmersiveEntry.enabledFor(
                prefs.getBoolean(AppSettingsStore.KEY_IMMERSIVE_ENABLED, false),
                prefs.getBoolean(KEY_AUTO_ENTER, autoDefault),
                current
            )
        ) {
            return true
        }
        if (!isNativeHandleReady()) {
            isPendingNativeStart = true
            return false
        }
        isPendingNativeStart = false
        if (isNativePipelineActive) return true
        startNativePipeline(current)
        return true
    }

    fun source(): ImmersiveInputSource = ImmersiveInputSource.read(prefs())

    fun isActive(): Boolean = isNativePipelineActive

    /** Controllers in physical modes are already visible through desktop evdev. */
    fun usesDirectControllers(): Boolean = isActive() && runningSource.takesDevices()

    /** Pointers in physical or keyboard+pointer modes are grabbed at evdev level. */
    fun usesDirectPointers(): Boolean = isActive() && runningSource.takesPointers()

    fun boundKeyName(): String {
        val context = ctx ?: return ""
        val p = prefs()
        return KeyCodeMapper.keyName(
            context,
            p.getInt(AppSettingsStore.KEY_IMMERSIVE_KEYCODE, -1),
            boundScanCode()
        )
    }

    fun boundScanCode(): Int = LocalShortcuts.resolveImmersiveToggleEvdevCode(prefs())

    fun isBoundToggle(event: KeyEvent?): Boolean {
        if (event == null) return false
        val p = prefs()
        if (!p.getBoolean(AppSettingsStore.KEY_IMMERSIVE_ENABLED, false) &&
            !ImmersiveInputSource.read(p).isLightweightDirect()
        ) {
            return false
        }
        val boundEvdev = boundScanCode()
        if (boundEvdev <= 0) return false
        val scan = p.getInt(AppSettingsStore.KEY_IMMERSIVE_SCANCODE, -1)
        val keycode = p.getInt(AppSettingsStore.KEY_IMMERSIVE_KEYCODE, -1)
        if (scan > 0 && event.scanCode == scan) return true
        if (keycode > 0 && event.keyCode == keycode) return true
        return resolveEventEvdevCode(event.keyCode, event.scanCode) == boundEvdev
    }

    fun suppressToggleTail(evdevCode: Int) {
        if (evdevCode <= 0) {
            suppressedEvdevCode = -1
            suppressedDeadlineMs = 0L
            return
        }
        suppressedEvdevCode = evdevCode
        suppressedDeadlineMs = clock.uptimeMillis() + TOGGLE_SUPPRESS_MS
    }

    fun consumeSuppressedToggle(event: KeyEvent?): Boolean {
        if (event == null) return false
        return consumeSuppressedToggle(event.action, event.keyCode, event.scanCode, event.repeatCount)
    }

    fun consumeSuppressedToggle(action: Int, keyCode: Int, scanCode: Int, repeatCount: Int): Boolean {
        if (suppressedEvdevCode <= 0) return false
        if (clock.uptimeMillis() > suppressedDeadlineMs) {
            suppressedEvdevCode = -1
            suppressedDeadlineMs = 0L
            return false
        }
        if (resolveEventEvdevCode(keyCode, scanCode) != suppressedEvdevCode) return false
        if (action == KeyEvent.ACTION_UP) {
            suppressedEvdevCode = -1
            suppressedDeadlineMs = 0L
            return true
        }
        if (action == KeyEvent.ACTION_DOWN) {
            if (repeatCount > 0) return true
            suppressedEvdevCode = -1
            suppressedDeadlineMs = 0L
            return false
        }
        return false
    }

    fun handleKey(event: KeyEvent): Boolean {
        val current = source()
        if (current != runningSource) {
            stop()
            runningSource = current
        }
        if (!isBoundToggle(event)) return false
        if (consumeSuppressedToggle(event)) return true
        if (event.action == KeyEvent.ACTION_DOWN && event.repeatCount == 0) {
            if (isActive()) {
                val evdev = resolveEventEvdevCode(event.keyCode, event.scanCode)
                suppressToggleTail(if (evdev > 0) evdev else boundScanCode())
                stopNativePipeline()
            } else {
                startSession(current)
            }
        }
        return true
    }

    private fun startSession(source: ImmersiveInputSource) {
        if (!isNativeHandleReady()) {
            isPendingNativeStart = true
            return
        }
        isPendingNativeStart = false
        val context = ctx
        if (startNativePipeline(source) && context != null) {
            Toast.makeText(
                context,
                context.getString(R.string.immersive_entering_mode, sourceLabel(context, source)),
                Toast.LENGTH_SHORT
            ).show()
        }
    }

    private fun startNativePipeline(source: ImmersiveInputSource): Boolean {
        if (isNativePipelineActive) return true
        val n = boundNative
        if (n == null && !(ctx == null && testNativeBound)) {
            listener?.onNativePipelineStartFailed(source)
            return false
        }
        val grabTouch = source.takesDevices()
        val grabPointer = source.takesPointers()
        val grabKeyboard = source.takesPointers()
        val p = prefs()
        val emaEnabled = p.getBoolean(AppSettingsStore.KEY_POINTER_ACCEL, false)
        val emaAlpha = 0.5f

        if (n != null && pipelineCallbacks != null) {
            n.setPipelineTarget(pipelineCallbacks)
        }
        val started = testNativeStarter?.asBoolean
            ?: n!!.startNativeInputPipeline(grabTouch, grabPointer, grabKeyboard, emaEnabled, emaAlpha)
        if (!started) {
            isPendingNativeStart = false
            isNativePipelineActive = false
            n?.setPipelineTarget(null)
            listener?.onNativePipelineStartFailed(source)
            return false
        }
        runningSource = source
        isNativePipelineActive = true
        n?.setInputTarget(true)
        onNativePipelineSynced?.run()
        listener?.onImmersiveStateChanged(true)
        return true
    }

    fun stopNativePipeline() {
        isPendingNativeStart = false
        if (!isNativePipelineActive) return
        isNativePipelineActive = false
        boundNative?.let { n ->
            n.setInputTarget(false)
            n.stopNativeInputPipeline()
            n.setPipelineTarget(null)
        }
        listener?.onImmersiveStateChanged(false)
    }

    private fun sourceLabel(context: Context, source: ImmersiveInputSource): String {
        val names = context.resources.getStringArray(R.array.immersive_source_options)
        val index = source.menuIndex()
        return if (index < names.size) names[index] else source.preferenceValue
    }

    fun stop() {
        stopNativePipeline()
    }

    private fun prefs(): SharedPreferences =
        testPrefs ?: AppSettingsStore.prefs(ctx!!)

    companion object {
        const val KEY_AUTO_ENTER = AppSettingsStore.KEY_IMMERSIVE_AUTO_ENTER
        private const val KEY_CODE_LIMIT = 0x300
        private const val TOGGLE_SUPPRESS_MS = 2000L

        @JvmStatic
        fun resolveEventEvdevCode(keyCode: Int, scanCode: Int): Int {
            if (keyCode > 0 && KeyResolver.shouldPreferMappedKey(keyCode)) {
                val mapped = KeyCodeMapper.getScanCode(keyCode)
                if (mapped > 0) return mapped
            }
            if (scanCode in 1 until KEY_CODE_LIMIT) return scanCode
            return if (keyCode > 0) KeyCodeMapper.getScanCode(keyCode) else -1
        }
    }
}
