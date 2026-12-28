package com.wayshim.consumer

import android.content.Context
import android.os.DeadObjectException
import android.os.IBinder
import android.os.Parcel
import android.os.RemoteException
import android.util.Log
import android.view.Surface
import android.view.SurfaceControl
import java.util.concurrent.atomic.AtomicLong

/**
 * Binder client for the display consumer running in [WayshimRootHost], plus
 * internal JNI entry points invoked directly by [WayshimRootHost].
 */
class Native {
    interface ActivityCallbacks {
        fun onClientDisconnected()
        fun onDisplayError(error: Int)
        fun onPointerConstraintChanged(active: Boolean)
    }

    interface ClipboardCallbacks {
        fun nativeClipListening(enable: Boolean)
        fun nativeSetClipboardUtf8(utf8: ByteArray?)
    }

    interface PipelineCallbacks {
        fun onHudTouch(
            action: Int,
            pointerId: Int,
            x: Float,
            y: Float,
            timeMsec: Int,
            layoutVersion: Long,
            pointerSeq: Int,
            streamGeneration: Long
        )

        fun onHudCancelAll(cancelGeneration: Long)
        fun onLocalShortcut(keycode: Int)
        fun onNativeInputState(state: Int, targetId: Long, surfaceEpoch: Long, layoutVersion: Long) {}
    }

    private val stateLock = Any()
    private val hostGeneration: Long
    private var hostBinder: IBinder?
    private var sessionId: Long

    init {
        val conn = appContext?.let { WayshimHostClient.getOrStartConnection(it) }
        val id = conn?.let { remoteCreate(it.binder) } ?: 0L
        if (conn == null || id <= 0L) {
            Log.e(TAG, "WayshimRootHost unavailable; creating inert Native handle")
            hostBinder = null
            hostGeneration = 0L
            sessionId = 0L
        } else {
            hostBinder = conn.binder
            hostGeneration = conn.generation
            sessionId = id
        }
    }

    private fun snapshotSessionId(): Long = synchronized(stateLock) {
        if (hostBinder != null && sessionId != 0L) sessionId else 0L
    }

    fun isSessionAlive(): Boolean = synchronized(stateLock) {
        val binder = hostBinder
        binder != null && sessionId != 0L && binder.isBinderAlive
    }

    private fun clearIfMatches(expectedBinder: IBinder, expectedId: Long) {
        val cleared = synchronized(stateLock) {
            if (hostBinder === expectedBinder && sessionId == expectedId && expectedId != 0L) {
                hostBinder = null
                sessionId = 0L
                true
            } else {
                false
            }
        }
        if (cleared) {
            WayshimHostClient.removeTargets(hostGeneration, expectedId)
        }
    }

    private inline fun transactVoid(
        code: Int,
        oneway: Boolean,
        writer: (Parcel) -> Unit = {}
    ): Boolean {
        val binder: IBinder?
        val id: Long
        synchronized(stateLock) {
            binder = hostBinder
            id = sessionId
        }
        if (binder == null || id == 0L) return false
        val data = Parcel.obtain()
        val reply = if (oneway) null else Parcel.obtain()
        return try {
            data.writeInterfaceToken(WayshimHostBridge.HOST_DESCRIPTOR)
            data.writeLong(id)
            writer(data)
            binder.transact(code, data, reply, if (oneway) IBinder.FLAG_ONEWAY else 0)
            reply?.readException()
            true
        } catch (e: DeadObjectException) {
            Log.w(TAG, "Remote host dead during code=$code", e)
            clearIfMatches(binder, id)
            false
        } catch (e: RemoteException) {
            Log.w(TAG, "Remote call failed code=$code", e)
            false
        } finally {
            data.recycle()
            reply?.recycle()
        }
    }

    private fun transactInt(code: Int, fallback: Int): Int {
        val binder: IBinder?
        val id: Long
        synchronized(stateLock) {
            binder = hostBinder
            id = sessionId
        }
        if (binder == null || id == 0L) return fallback
        val data = Parcel.obtain()
        val reply = Parcel.obtain()
        return try {
            data.writeInterfaceToken(WayshimHostBridge.HOST_DESCRIPTOR)
            data.writeLong(id)
            binder.transact(code, data, reply, 0)
            reply.readException()
            reply.readInt()
        } catch (e: DeadObjectException) {
            Log.w(TAG, "Remote host dead during int code=$code", e)
            clearIfMatches(binder, id)
            fallback
        } catch (e: RemoteException) {
            Log.w(TAG, "Remote int call failed code=$code", e)
            fallback
        } finally {
            data.recycle()
            reply.recycle()
        }
    }

    fun destroy() {
        val binder: IBinder?
        val id: Long
        synchronized(stateLock) {
            binder = hostBinder
            id = sessionId
            hostBinder = null
            sessionId = 0L
        }
        if (id != 0L) {
            if (binder != null && binder.isBinderAlive) {
                val data = Parcel.obtain()
                val reply = Parcel.obtain()
                try {
                    data.writeInterfaceToken(WayshimHostBridge.HOST_DESCRIPTOR)
                    data.writeLong(id)
                    binder.transact(WayshimHostBridge.TX_DESTROY, data, reply, 0)
                    reply.readException()
                } catch (_: RemoteException) {
                } finally {
                    data.recycle()
                    reply.recycle()
                }
            }
            WayshimHostClient.removeTargets(hostGeneration, id)
        }
    }

    fun configure(
        socketPath: String?,
        topAppEnable: Boolean,
        topAppPath: String?,
        topAppStops: String?,
        hdrEnabled: Boolean
    ) {
        transactVoid(WayshimHostBridge.TX_CONFIGURE, false) { p ->
            p.writeString(socketPath)
            p.writeInt(if (topAppEnable) 1 else 0)
            p.writeString(topAppPath)
            p.writeString(topAppStops)
            p.writeInt(if (hdrEnabled) 1 else 0)
        }
    }

    fun start(
        surface: Surface?,
        surfaceControl: SurfaceControl?,
        clipboardTarget: Any?,
        activityTarget: Any?
    ) {
        val id = snapshotSessionId()
        if (id == 0L) return
        val targets = WayshimHostClient.getTargets(hostGeneration, id)
        targets.clipboardTarget = clipboardTarget as? ClipboardCallbacks
        targets.activityTarget = activityTarget as? ActivityCallbacks
        transactVoid(WayshimHostBridge.TX_START, false) { p ->
            WayshimHostBridge.writeSurface(p, surface)
            WayshimHostBridge.writeSurfaceControl(p, surfaceControl)
            p.writeInt(if (targets.clipboardTarget != null) 1 else 0)
            p.writeInt(if (targets.activityTarget != null) 1 else 0)
        }
    }

    fun stop() {
        transactVoid(WayshimHostBridge.TX_STOP, false)
    }

    fun detachSurface() {
        transactVoid(WayshimHostBridge.TX_DETACH_SURFACE, false)
    }

    fun setActivityTarget(activityTarget: Any?) {
        val id = snapshotSessionId()
        if (id == 0L) return
        val cb = activityTarget as? ActivityCallbacks
        WayshimHostClient.getTargets(hostGeneration, id).activityTarget = cb
        transactVoid(WayshimHostBridge.TX_HAS_ACTIVITY_TARGET, false) { p ->
            p.writeInt(if (cb != null) 1 else 0)
        }
    }

    fun setStateTarget(stateTarget: Runnable?) {
        val id = snapshotSessionId()
        if (id == 0L) return
        WayshimHostClient.getTargets(hostGeneration, id).stateTarget = stateTarget
    }

    fun setPipelineTarget(pipelineTarget: PipelineCallbacks?) {
        val id = snapshotSessionId()
        if (id == 0L) return
        WayshimHostClient.getTargets(hostGeneration, id).pipelineTarget = pipelineTarget
    }

    fun setInputTarget(bind: Boolean): Boolean =
        transactVoid(WayshimHostBridge.TX_SET_INPUT_TARGET, false) { p ->
            p.writeInt(if (bind) 1 else 0)
        }

    fun syncHudLayout(
        rotation: Int,
        physW: Float,
        physH: Float,
        vpX: Float,
        vpY: Float,
        vpW: Float,
        vpH: Float,
        coreW: Float,
        coreH: Float,
        autoStretch: Boolean,
        layoutVersion: Long,
        hudRectsFlat: FloatArray?
    ) {
        transactVoid(WayshimHostBridge.TX_SYNC_HUD_LAYOUT, true) { p ->
            p.writeInt(rotation)
            p.writeFloat(physW)
            p.writeFloat(physH)
            p.writeFloat(vpX)
            p.writeFloat(vpY)
            p.writeFloat(vpW)
            p.writeFloat(vpH)
            p.writeFloat(coreW)
            p.writeFloat(coreH)
            p.writeInt(if (autoStretch) 1 else 0)
            p.writeLong(layoutVersion)
            p.writeFloatArray(hudRectsFlat)
        }
    }

    fun updateInputPrefs(emaEnabled: Boolean, emaAlpha: Float, shortcutKeycodes: IntArray?) {
        transactVoid(WayshimHostBridge.TX_UPDATE_INPUT_PREFS, true) { p ->
            p.writeInt(if (emaEnabled) 1 else 0)
            p.writeFloat(emaAlpha)
            p.writeIntArray(shortcutKeycodes)
        }
    }

    fun startNativeInputPipeline(
        grabTouch: Boolean,
        grabPointer: Boolean,
        grabKeyboard: Boolean,
        emaEnabled: Boolean,
        emaAlpha: Float
    ): Boolean = transactVoid(WayshimHostBridge.TX_PIPELINE_START, false) { p ->
        p.writeInt(if (grabTouch) 1 else 0)
        p.writeInt(if (grabPointer) 1 else 0)
        p.writeInt(if (grabKeyboard) 1 else 0)
        p.writeInt(if (emaEnabled) 1 else 0)
        p.writeFloat(emaAlpha)
    }

    fun stopNativeInputPipeline() {
        transactVoid(WayshimHostBridge.TX_PIPELINE_STOP, false)
    }

    fun disconnectClient() {
        transactVoid(WayshimHostBridge.TX_DISCONNECT_CLIENT, false)
    }

    fun getClientPid(): Int = transactInt(WayshimHostBridge.TX_GET_CLIENT_PID, 0)

    fun setFocused(focused: Boolean) {
        transactVoid(WayshimHostBridge.TX_SET_FOCUSED, false) { p ->
            p.writeInt(if (focused) 1 else 0)
        }
    }

    fun resetInputState() {
        transactVoid(WayshimHostBridge.TX_RESET_INPUT_STATE, false)
    }

    fun setCustomResolution(width: Int, height: Int) {
        transactVoid(WayshimHostBridge.TX_SET_CUSTOM_RES, false) { p ->
            p.writeInt(width)
            p.writeInt(height)
        }
    }

    fun setDisplayScale(scale120: Int) {
        transactVoid(WayshimHostBridge.TX_SET_DISPLAY_SCALE, false) { p ->
            p.writeInt(scale120)
        }
    }

    fun setScreenSize(width: Int, height: Int) {
        transactVoid(WayshimHostBridge.TX_SET_SCREEN_SIZE, false) { p ->
            p.writeInt(width)
            p.writeInt(height)
        }
    }

    fun sendTouch(action: Int, x: Float, y: Float, pointerId: Int) {
        transactVoid(WayshimHostBridge.TX_SEND_TOUCH, true) { p ->
            p.writeInt(action)
            p.writeFloat(x)
            p.writeFloat(y)
            p.writeInt(pointerId)
        }
    }

    fun sendTouchFrame() {
        transactVoid(WayshimHostBridge.TX_SEND_TOUCH_FRAME, true)
    }

    fun sendTouchBatch(
        actions: IntArray?,
        xs: FloatArray?,
        ys: FloatArray?,
        pointerIds: IntArray?,
        count: Int,
        withFrame: Boolean
    ) {
        val safeCount = if (actions == null || xs == null || ys == null || pointerIds == null) {
            0
        } else {
            minOf(count, actions.size, xs.size, ys.size, pointerIds.size)
        }
        if (safeCount <= 0) {
            if (withFrame) sendTouchFrame()
            return
        }
        WayshimHostBridge.forEachTouchBatchChunk(safeCount, withFrame) { offset, chunkLen, chunkWithFrame ->
            transactVoid(WayshimHostBridge.TX_SEND_TOUCH_BATCH, true) { p ->
                p.writeInt(chunkLen)
                p.writeInt(if (chunkWithFrame) 1 else 0)
                for (i in 0 until chunkLen) {
                    val idx = offset + i
                    p.writeInt(actions!![idx])
                    p.writeFloat(xs!![idx])
                    p.writeFloat(ys!![idx])
                    p.writeInt(pointerIds!![idx])
                }
            }
        }
    }

    fun sendKey(action: Int, keycode: Int) {
        transactVoid(WayshimHostBridge.TX_SEND_KEY, true) { p ->
            p.writeInt(action)
            p.writeInt(keycode)
        }
    }

    fun sendMouseMotion(x: Float, y: Float, dx: Float, dy: Float) {
        transactVoid(WayshimHostBridge.TX_SEND_MOUSE_MOTION, true) { p ->
            p.writeFloat(x)
            p.writeFloat(y)
            p.writeFloat(dx)
            p.writeFloat(dy)
        }
    }

    fun sendMouseButton(button: Int, pressed: Boolean) {
        transactVoid(WayshimHostBridge.TX_SEND_MOUSE_BUTTON, true) { p ->
            p.writeInt(button)
            p.writeInt(if (pressed) 1 else 0)
        }
    }

    fun sendMouseScroll(axis: Int, value: Float) {
        transactVoid(WayshimHostBridge.TX_SEND_MOUSE_SCROLL, true) { p ->
            p.writeInt(axis)
            p.writeFloat(value)
        }
    }

    fun sendTabletSample(
        toolId: Int,
        toolType: Int,
        capabilities: Int,
        deviceId: Int,
        x: Float,
        y: Float,
        pressure: Float,
        tiltX: Float,
        tiltY: Float,
        distance: Float,
        flags: Int,
        buttons: Int,
        timeMsec: Long
    ) {
        transactVoid(WayshimHostBridge.TX_SEND_TABLET_SAMPLE, true) { p ->
            p.writeInt(toolId)
            p.writeInt(toolType)
            p.writeInt(capabilities)
            p.writeInt(deviceId)
            p.writeFloat(x)
            p.writeFloat(y)
            p.writeFloat(pressure)
            p.writeFloat(tiltX)
            p.writeFloat(tiltY)
            p.writeFloat(distance)
            p.writeInt(flags)
            p.writeInt(buttons)
            p.writeLong(timeMsec)
        }
    }

    fun setRefreshRate(hz: Float) {
        transactVoid(WayshimHostBridge.TX_SET_REFRESH_RATE, false) { p ->
            p.writeFloat(hz)
        }
    }

    fun sendClipboard(data: ByteArray?) {
        if (data == null || data.size <= WayshimHostBridge.CLIP_CHUNK_THRESHOLD) {
            transactVoid(WayshimHostBridge.TX_SEND_CLIPBOARD, false) { p ->
                p.writeByteArray(data)
            }
            return
        }
        if (data.size > WayshimHostBridge.MAX_CLIPBOARD_BYTES) {
            Log.w(TAG, "Clipboard payload exceeds max size: ${data.size}")
            return
        }
        val transferId = nextTransferId.getAndIncrement()
        val totalLen = data.size
        var offset = 0
        while (offset < totalLen) {
            val len = minOf(WayshimHostBridge.CLIP_CHUNK_THRESHOLD, totalLen - offset)
            val chunkOffset = offset
            val ok = transactVoid(WayshimHostBridge.TX_SEND_CLIPBOARD_CHUNK, false) { p ->
                p.writeLong(transferId)
                p.writeInt(totalLen)
                p.writeInt(chunkOffset)
                p.writeByteArray(data, chunkOffset, len)
            }
            if (!ok) break
            offset += WayshimHostBridge.CLIP_CHUNK_THRESHOLD
        }
    }

    fun sendTextInput(data: ByteArray?) {
        transactVoid(WayshimHostBridge.TX_SEND_TEXT_INPUT, false) { p ->
            p.writeByteArray(data)
        }
    }

    fun setMicEnabled(enabled: Boolean) {
        transactVoid(WayshimHostBridge.TX_SET_MIC_ENABLED, false) { p ->
            p.writeInt(if (enabled) 1 else 0)
        }
    }

    fun setAudioLatency(speakerMs: Int, micMs: Int) {
        transactVoid(WayshimHostBridge.TX_SET_AUDIO_LATENCY, false) { p ->
            p.writeInt(speakerMs)
            p.writeInt(micMs)
        }
    }

    fun setAudioKeepalive(enabled: Boolean) {
        transactVoid(WayshimHostBridge.TX_SET_AUDIO_KEEPALIVE, false) { p ->
            p.writeInt(if (enabled) 1 else 0)
        }
    }

    companion object {
        private const val TAG = "WayshimNative"
        @Volatile
        private var appContext: Context? = null
        private val nextTransferId = AtomicLong(1L)

        @JvmStatic
        @JvmOverloads
        fun initHostContext(context: Context?, onHostReady: Runnable? = null) {
            val app = context?.applicationContext
            appContext = app
            if (app != null) {
                WayshimHostClient.prewarmAsync(app, onHostReady)
            } else {
                onHostReady?.run()
            }
        }

        private fun remoteCreate(binder: IBinder): Long {
            val data = Parcel.obtain()
            val reply = Parcel.obtain()
            return try {
                data.writeInterfaceToken(WayshimHostBridge.HOST_DESCRIPTOR)
                binder.transact(WayshimHostBridge.TX_CREATE, data, reply, 0)
                reply.readException()
                reply.readLong()
            } catch (e: RemoteException) {
                Log.w(TAG, "remoteCreate failed", e)
                0L
            } finally {
                data.recycle()
                reply.recycle()
            }
        }

        // ---- Internal JNI entry points (invoked directly by WayshimRootHost) ----

        @JvmStatic external fun nativeCreate(): Long
        @JvmStatic external fun nativeDestroy(handle: Long)
        @JvmStatic external fun nativeSetFocused(handle: Long, focused: Boolean)
        @JvmStatic external fun nativeResetInputState(handle: Long)
        @JvmStatic external fun nativeConfigure(
            handle: Long,
            socketPath: String?,
            topAppEnable: Boolean,
            topAppPath: String?,
            topAppStops: String?,
            hdrEnabled: Boolean
        )
        @JvmStatic external fun nativeStart(
            handle: Long,
            surface: Surface?,
            surfaceControl: SurfaceControl?,
            clipboardTarget: Any?,
            activityTarget: Any?
        )
        @JvmStatic external fun nativeStop(handle: Long)
        @JvmStatic external fun nativeDetachSurface(handle: Long)
        @JvmStatic external fun nativeSetActivityTarget(handle: Long, activityTarget: Any?)
        @JvmStatic external fun nativeSetStateTarget(handle: Long, stateTarget: Runnable?)
        @JvmStatic external fun nativeDisconnectClient(handle: Long)
        @JvmStatic external fun nativeGetClientPid(handle: Long): Int
        @JvmStatic external fun nativeSetCustomResolution(handle: Long, width: Int, height: Int)
        @JvmStatic external fun nativeSetDisplayScale(handle: Long, scale120: Int)
        @JvmStatic external fun nativeSetScreenSize(handle: Long, width: Int, height: Int)
        @JvmStatic external fun nativeSendTouch(handle: Long, action: Int, x: Float, y: Float, pointerId: Int)
        @JvmStatic external fun nativeSendTouchFrame(handle: Long)
        @JvmStatic external fun nativeSendKey(handle: Long, action: Int, keycode: Int)
        @JvmStatic external fun nativeSendMouseMotion(handle: Long, x: Float, y: Float, dx: Float, dy: Float)
        @JvmStatic external fun nativeSendMouseButton(handle: Long, button: Int, pressed: Boolean)
        @JvmStatic external fun nativeSendMouseScroll(handle: Long, axis: Int, value: Float)
        @JvmStatic external fun nativeSendTabletSample(
            handle: Long,
            toolId: Int,
            toolType: Int,
            capabilities: Int,
            deviceId: Int,
            x: Float,
            y: Float,
            pressure: Float,
            tiltX: Float,
            tiltY: Float,
            distance: Float,
            flags: Int,
            buttons: Int,
            timeMsec: Long
        )
        @JvmStatic external fun nativeSetRefreshRate(handle: Long, hz: Float)
        @JvmStatic external fun nativeSendClipboard(handle: Long, data: ByteArray?)
        @JvmStatic external fun nativeSendTextInput(handle: Long, data: ByteArray?)
        @JvmStatic external fun nativeSetMicEnabled(handle: Long, enabled: Boolean)
        @JvmStatic external fun nativeSetAudioLatency(handle: Long, speakerMs: Int, micMs: Int)
        @JvmStatic external fun nativeSetAudioKeepalive(handle: Long, enabled: Boolean)
        @JvmStatic external fun nativePipelineStart(
            cbTarget: Any?,
            grabTouch: Boolean,
            grabPointer: Boolean,
            grabKeyboard: Boolean,
            emaEnabled: Boolean,
            emaAlpha: Float
        ): Boolean
        @JvmStatic external fun nativePipelineStop()
        @JvmStatic external fun nativePipelineSetTarget(handle: Long, sessionId: Long): Boolean
        @JvmStatic external fun nativePipelineUpdateViewport(
            rotation: Int,
            physW: Float,
            physH: Float,
            vpX: Float,
            vpY: Float,
            vpW: Float,
            vpH: Float,
            coreW: Float,
            coreH: Float,
            autoStretch: Boolean,
            layoutVersion: Long,
            hudRectsFlat: FloatArray?
        )
        @JvmStatic external fun nativePipelineUpdatePrefs(
            emaEnabled: Boolean,
            emaAlpha: Float,
            shortcutKeycodes: IntArray?
        )
    }
}
