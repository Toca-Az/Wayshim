package com.wayshim.consumer

import android.app.ActivityManager
import android.content.AttributionSource
import android.content.Context
import android.net.Uri
import android.os.Binder
import android.os.Build
import android.os.Bundle
import android.os.IBinder
import android.os.Looper
import android.os.Parcel
import android.os.RemoteException
import android.util.Log
import android.view.InputDevice
import java.io.OutputStream
import java.util.Locale
import java.util.concurrent.CompletableFuture
import java.util.concurrent.Executors
import java.util.concurrent.RejectedExecutionException
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicLong
import java.util.function.LongConsumer
import kotlin.system.exitProcess

/**
 * Root-privileged display host launched via `su` + `app_process`.
 *
 * Runs in the `su`/`ksu` SELinux domain so `libwayland_core.so` can receive
 * `SCM_RIGHTS` FDs (`wl_shm` and `DMA-BUF`) directly from container processes,
 * while rendering directly to the Surface handed over Binder from the app UI.
 */
class WayshimRootHost internal constructor(
    private val expectedClientUid: Int,
    private val sessionOps: SessionOps
) {
    /** Guards native handle lifetime against concurrent Binder RPCs and TX_DESTROY. */
    private class SessionEntry(val nativeHandle: Long) {
        val clipAssembler = WayshimHostBridge.ChunkAssembler()
        var inFlight = 0
        var closing = false
    }

    internal interface SessionOps {
        fun create(): Long
        fun setStateTarget(handle: Long, target: Runnable)
        fun destroy(handle: Long)
    }

    private val sessions = HashMap<Long, SessionEntry>()
    private var nextSessionId = 1L
    private var hostShuttingDown = false
    @Volatile
    private var clientBinder: IBinder? = null
    private val nextTransferId = AtomicLong(1L)
    private val clipCallbackExecutor = Executors.newSingleThreadExecutor { r ->
        Thread(r, "WayshimHostClipCb").apply { isDaemon = true }
    }
    private val gamepadLeaseLock = Any()
    private val gamepadLeaseProcesses = ArrayList<Process>()
    private val gamepadLeaseStreams = ArrayList<OutputStream>()
    private var gamepadHeartbeatThread: Thread? = null
    @Volatile
    private var gamepadLeasesRunning = false

    private constructor(expectedClientUid: Int) : this(expectedClientUid, NATIVE_OPS)

    private fun run(authority: String, token: String) {
        val hostBinder = HostBinder()
        val extras = Bundle().apply {
            putBinder(WayshimHostProvider.KEY_HOST_BINDER, hostBinder)
        }
        val reply = callHostProvider(authority, token, extras)
            ?: throw IllegalStateException("Null reply from WayshimHostProvider")
        val client = reply.getBinder(WayshimHostProvider.KEY_CLIENT_BINDER)
            ?: throw IllegalStateException("Missing client binder in provider reply")
        clientBinder = client
        client.linkToDeath({
            Log.i(TAG, "App client died; shutting down WayshimRootHost")
            handleClientDeath { exitProcess(0) }
        }, 0)

        Log.i(TAG, "WayshimRootHost ready (pid=${android.os.Process.myPid()})")
        Looper.loop()
    }

    private fun acquireSession(id: Long): SessionEntry? {
        val entry = synchronized(this) { sessions[id] } ?: return null
        synchronized(entry as Any) {
            if (entry.closing) return null
            entry.inFlight++
            return entry
        }
    }

    private fun releaseSession(entry: SessionEntry?) {
        if (entry == null) return
        synchronized(entry as Any) {
            entry.inFlight--
            if (entry.inFlight <= 0) {
                (entry as Object).notifyAll()
            }
        }
    }

    private fun destroySessionEntry(entry: SessionEntry?) {
        if (entry == null) return
        var interrupted = false
        synchronized(entry as Any) {
            entry.closing = true
            while (entry.inFlight > 0) {
                try {
                    (entry as Object).wait()
                } catch (_: InterruptedException) {
                    interrupted = true
                }
            }
        }
        if (interrupted) Thread.currentThread().interrupt()
        entry.clipAssembler.clear()
        if (entry.nativeHandle != 0L) {
            sessionOps.destroy(entry.nativeHandle)
        }
    }

    internal fun createSession(): Long {
        val id = synchronized(this) {
            if (hostShuttingDown) return 0L
            nextSessionId++
        }
        val handle = sessionOps.create()
        if (handle == 0L) return 0L
        var published = false
        try {
            sessionOps.setStateTarget(handle) {
                sendCallback(id, WayshimHostBridge.CB_STATE_RUN)
            }
            synchronized(this) {
                if (!hostShuttingDown) {
                    sessions[id] = SessionEntry(handle)
                    published = true
                }
            }
        } finally {
            if (!published) {
                sessionOps.destroy(handle)
            }
        }
        return if (published) id else 0L
    }

    internal fun destroySession(id: Long) {
        val removed: SessionEntry?
        val emptyAfter: Boolean
        synchronized(this) {
            removed = sessions.remove(id)
            emptyAfter = sessions.isEmpty()
        }
        destroySessionEntry(removed)
        if (emptyAfter && sessionOps === NATIVE_OPS) {
            stopGamepadLeases()
        }
    }

    internal fun runWithSession(id: Long, action: LongConsumer): Boolean {
        val entry = acquireSession(id)
        if (entry == null || entry.nativeHandle == 0L) {
            releaseSession(entry)
            return false
        }
        return try {
            action.accept(entry.nativeHandle)
            true
        } finally {
            releaseSession(entry)
        }
    }

    @Synchronized
    internal fun sessionCount(): Int = sessions.size

    internal fun handleClientDeath(exitAction: Runnable?) {
        shutdownAll()
        exitAction?.run()
    }

    internal fun shutdownAll() {
        stopGamepadLeases()
        if (sessionOps === NATIVE_OPS) {
            try {
                Native.nativePipelineStop()
            } catch (_: Throwable) {
            }
        }
        clipCallbackExecutor.shutdownNow()
        val snapshot = synchronized(this) {
            hostShuttingDown = true
            sessions.values.toList().also { sessions.clear() }
        }
        for (entry in snapshot) {
            try {
                destroySessionEntry(entry)
            } catch (_: Throwable) {
            }
        }
    }

    private inline fun sendCallback(sessionId: Long, code: Int, writer: (Parcel) -> Unit = {}) {
        val cb = clientBinder ?: return
        val data = Parcel.obtain()
        try {
            data.writeInterfaceToken(WayshimHostBridge.CLIENT_DESCRIPTOR)
            data.writeLong(sessionId)
            writer(data)
            cb.transact(code, data, null, IBinder.FLAG_ONEWAY)
        } catch (_: RemoteException) {
        } finally {
            data.recycle()
        }
    }

    private fun sendCallbackBytes(sessionId: Long, code: Int, bytes: ByteArray?) {
        if (bytes == null || bytes.size <= WayshimHostBridge.CLIP_CHUNK_THRESHOLD) {
            sendCallback(sessionId, code) { it.writeByteArray(bytes) }
            return
        }
        if (bytes.size > WayshimHostBridge.MAX_CLIPBOARD_BYTES) {
            Log.w(TAG, "Clipboard callback exceeds max size: ${bytes.size}")
            return
        }
        val transferId = nextTransferId.getAndIncrement()
        val totalLen = bytes.size
        try {
            clipCallbackExecutor.execute {
                val activeCb = clientBinder
                if (activeCb == null || !activeCb.isBinderAlive) return@execute
                var offset = 0
                while (offset < totalLen) {
                    val len = minOf(WayshimHostBridge.CLIP_CHUNK_THRESHOLD, totalLen - offset)
                    val data = Parcel.obtain()
                    try {
                        data.writeInterfaceToken(WayshimHostBridge.CLIENT_DESCRIPTOR)
                        data.writeLong(sessionId)
                        data.writeLong(transferId)
                        data.writeInt(totalLen)
                        data.writeInt(offset)
                        data.writeByteArray(bytes, offset, len)
                        activeCb.transact(WayshimHostBridge.CB_CLIP_UTF8_CHUNK, data, null, 0)
                    } catch (_: RemoteException) {
                        break
                    } finally {
                        data.recycle()
                    }
                    offset += WayshimHostBridge.CLIP_CHUNK_THRESHOLD
                }
            }
        } catch (_: RejectedExecutionException) {
        }
    }

    /** Callback proxy passed to `nativeStart` for clipboard events. */
    private inner class RemoteClipboardTarget(private val sessionId: Long) {
        @Suppress("unused")
        fun nativeClipListening(enable: Boolean) {
            sendCallback(sessionId, WayshimHostBridge.CB_CLIP_LISTENING) {
                it.writeInt(if (enable) 1 else 0)
            }
        }

        @Suppress("unused")
        fun nativeSetClipboardUtf8(utf8: ByteArray?) {
            sendCallbackBytes(sessionId, WayshimHostBridge.CB_CLIP_UTF8, utf8)
        }
    }

    /** Callback proxy passed to `nativeStart` / `nativeSetActivityTarget`. */
    private inner class RemoteActivityTarget(private val sessionId: Long) {
        @Suppress("unused")
        fun onClientDisconnected() {
            sendCallback(sessionId, WayshimHostBridge.CB_ON_CLIENT_DISCONNECTED)
        }

        @Suppress("unused")
        fun onDisplayError(error: Int) {
            sendCallback(sessionId, WayshimHostBridge.CB_ON_DISPLAY_ERROR) {
                it.writeInt(error)
            }
        }

        @Suppress("unused")
        fun onPointerConstraintChanged(active: Boolean) {
            sendCallback(sessionId, WayshimHostBridge.CB_POINTER_CONSTRAINT) {
                it.writeInt(if (active) 1 else 0)
            }
        }
    }

    /** Callback sink invoked by `input_pipeline_coord.c` on `binder_cb_thread`. */
    private inner class InputPipelineCallbackTarget {
        @Suppress("unused")
        fun onHudTouch(
            sessionId: Long,
            action: Int,
            pointerId: Int,
            x: Float,
            y: Float,
            timeMsec: Int,
            layoutVersion: Long,
            pointerSeq: Int,
            streamGeneration: Long
        ) {
            sendCallback(sessionId, WayshimHostBridge.CB_HUD_TOUCH) { p ->
                p.writeInt(action)
                p.writeInt(pointerId)
                p.writeFloat(x)
                p.writeFloat(y)
                p.writeInt(timeMsec)
                p.writeLong(layoutVersion)
                p.writeInt(pointerSeq)
                p.writeLong(streamGeneration)
            }
        }

        @Suppress("unused")
        fun onHudCancelAll(sessionId: Long, cancelGeneration: Long) {
            sendCallback(sessionId, WayshimHostBridge.CB_HUD_TOUCH_CANCEL) {
                it.writeLong(cancelGeneration)
            }
        }

        @Suppress("unused")
        fun onLocalShortcut(sessionId: Long, keycode: Int) {
            sendCallback(sessionId, WayshimHostBridge.CB_LOCAL_SHORTCUT) {
                it.writeInt(keycode)
            }
        }

        @Suppress("unused")
        fun onNativeInputState(
            sessionId: Long,
            state: Int,
            targetId: Long,
            surfaceEpoch: Long,
            layoutVersion: Long
        ) {
            sendCallback(sessionId, WayshimHostBridge.CB_NATIVE_INPUT_STATE) { p ->
                p.writeInt(state)
                p.writeLong(targetId)
                p.writeLong(surfaceEpoch)
                p.writeLong(layoutVersion)
            }
        }
    }

    private inner class HostBinder : Binder() {
        @Throws(RemoteException::class)
        override fun onTransact(code: Int, data: Parcel, reply: Parcel?, flags: Int): Boolean {
            if (code == INTERFACE_TRANSACTION) {
                reply?.writeString(WayshimHostBridge.HOST_DESCRIPTOR)
                return true
            }
            val callingUid = getCallingUid()
            if (callingUid != expectedClientUid && callingUid != 0) {
                Log.w(TAG, "Rejected unauthorized caller uid=$callingUid")
                throw SecurityException("Unauthorized caller uid=$callingUid")
            }
            data.enforceInterface(WayshimHostBridge.HOST_DESCRIPTOR)
            when (code) {
                WayshimHostBridge.TX_PING -> {
                    reply?.writeNoException()
                    return true
                }
                WayshimHostBridge.TX_CREATE -> {
                    val id = createSession()
                    reply?.writeNoException()
                    reply?.writeLong(id)
                    return true
                }
                WayshimHostBridge.TX_DESTROY -> {
                    val id = data.readLong()
                    destroySession(id)
                    reply?.writeNoException()
                    return true
                }
            }

            val id = data.readLong()
            val entry = acquireSession(id)
            try {
                val h = entry?.nativeHandle ?: 0L
                when (code) {
                    WayshimHostBridge.TX_CONFIGURE -> {
                        val socketPath = data.readString()
                        val topAppEnable = data.readInt() != 0
                        val topAppPath = data.readString()
                        val topAppStops = data.readString()
                        val hdrEnabled = data.readInt() != 0
                        if (h != 0L) {
                            Native.nativeConfigure(h, socketPath, topAppEnable, topAppPath, topAppStops, hdrEnabled)
                        }
                        reply?.writeNoException()
                        return true
                    }
                    WayshimHostBridge.TX_START -> {
                        val surface = WayshimHostBridge.readSurface(data)
                        val sc = WayshimHostBridge.readSurfaceControl(data)
                        try {
                            val hasClip = data.readInt() != 0
                            val hasAct = data.readInt() != 0
                            if (h != 0L) {
                                val clipTarget = if (hasClip) RemoteClipboardTarget(id) else null
                                val actTarget = if (hasAct) RemoteActivityTarget(id) else null
                                Native.nativeStart(h, surface, sc, clipTarget, actTarget)
                            }
                        } finally {
                            surface?.release()
                            sc?.release()
                        }
                        reply?.writeNoException()
                        return true
                    }
                    WayshimHostBridge.TX_STOP -> {
                        if (h != 0L) Native.nativeStop(h)
                        reply?.writeNoException()
                        return true
                    }
                    WayshimHostBridge.TX_DETACH_SURFACE -> {
                        if (h != 0L) Native.nativeDetachSurface(h)
                        reply?.writeNoException()
                        return true
                    }
                    WayshimHostBridge.TX_HAS_ACTIVITY_TARGET -> {
                        val hasAct = data.readInt() != 0
                        if (h != 0L) {
                            Native.nativeSetActivityTarget(h, if (hasAct) RemoteActivityTarget(id) else null)
                        }
                        reply?.writeNoException()
                        return true
                    }
                    WayshimHostBridge.TX_DISCONNECT_CLIENT -> {
                        if (h != 0L) Native.nativeDisconnectClient(h)
                        reply?.writeNoException()
                        return true
                    }
                    WayshimHostBridge.TX_GET_CLIENT_PID -> {
                        val pid = if (h != 0L) Native.nativeGetClientPid(h) else 0
                        reply?.writeNoException()
                        reply?.writeInt(pid)
                        return true
                    }
                    WayshimHostBridge.TX_SET_FOCUSED -> {
                        val focused = data.readInt() != 0
                        if (h != 0L) Native.nativeSetFocused(h, focused)
                        reply?.writeNoException()
                        return true
                    }
                    WayshimHostBridge.TX_RESET_INPUT_STATE -> {
                        if (h != 0L) Native.nativeResetInputState(h)
                        reply?.writeNoException()
                        return true
                    }
                    WayshimHostBridge.TX_SET_CUSTOM_RES -> {
                        val w = data.readInt()
                        val hRes = data.readInt()
                        if (h != 0L) Native.nativeSetCustomResolution(h, w, hRes)
                        reply?.writeNoException()
                        return true
                    }
                    WayshimHostBridge.TX_SET_DISPLAY_SCALE -> {
                        val scale = data.readInt()
                        if (h != 0L) Native.nativeSetDisplayScale(h, scale)
                        reply?.writeNoException()
                        return true
                    }
                    WayshimHostBridge.TX_SET_SCREEN_SIZE -> {
                        val w = data.readInt()
                        val hScreen = data.readInt()
                        if (h != 0L) Native.nativeSetScreenSize(h, w, hScreen)
                        reply?.writeNoException()
                        return true
                    }
                    WayshimHostBridge.TX_SEND_TOUCH -> {
                        val action = data.readInt()
                        val x = data.readFloat()
                        val y = data.readFloat()
                        val pointerId = data.readInt()
                        if (h != 0L) Native.nativeSendTouch(h, action, x, y, pointerId)
                        return true
                    }
                    WayshimHostBridge.TX_SEND_TOUCH_FRAME -> {
                        if (h != 0L) Native.nativeSendTouchFrame(h)
                        return true
                    }
                    WayshimHostBridge.TX_SEND_TOUCH_BATCH -> {
                        val count = data.readInt()
                        val withFrame = data.readInt() != 0
                        if (count in 1..WayshimHostBridge.MAX_TOUCH_BATCH) {
                            for (i in 0 until count) {
                                val action = data.readInt()
                                val x = data.readFloat()
                                val y = data.readFloat()
                                val pointerId = data.readInt()
                                if (h != 0L) Native.nativeSendTouch(h, action, x, y, pointerId)
                            }
                            if (withFrame && h != 0L) Native.nativeSendTouchFrame(h)
                        } else if (withFrame && h != 0L) {
                            Native.nativeSendTouchFrame(h)
                        }
                        return true
                    }
                    WayshimHostBridge.TX_SEND_KEY -> {
                        val action = data.readInt()
                        val keycode = data.readInt()
                        if (h != 0L) Native.nativeSendKey(h, action, keycode)
                        return true
                    }
                    WayshimHostBridge.TX_SEND_MOUSE_MOTION -> {
                        val x = data.readFloat()
                        val y = data.readFloat()
                        val dx = data.readFloat()
                        val dy = data.readFloat()
                        if (h != 0L) Native.nativeSendMouseMotion(h, x, y, dx, dy)
                        return true
                    }
                    WayshimHostBridge.TX_SEND_MOUSE_BUTTON -> {
                        val button = data.readInt()
                        val pressed = data.readInt() != 0
                        if (h != 0L) Native.nativeSendMouseButton(h, button, pressed)
                        return true
                    }
                    WayshimHostBridge.TX_SEND_MOUSE_SCROLL -> {
                        val axis = data.readInt()
                        val value = data.readFloat()
                        if (h != 0L) Native.nativeSendMouseScroll(h, axis, value)
                        return true
                    }
                    WayshimHostBridge.TX_SEND_TABLET_SAMPLE -> {
                        val toolId = data.readInt()
                        val toolType = data.readInt()
                        val capabilities = data.readInt()
                        val deviceId = data.readInt()
                        val x = data.readFloat()
                        val y = data.readFloat()
                        val pressure = data.readFloat()
                        val tiltX = data.readFloat()
                        val tiltY = data.readFloat()
                        val distance = data.readFloat()
                        val tflags = data.readInt()
                        val buttons = data.readInt()
                        val timeMsec = data.readLong()
                        if (h != 0L) {
                            Native.nativeSendTabletSample(
                                h, toolId, toolType, capabilities, deviceId,
                                x, y, pressure, tiltX, tiltY, distance, tflags, buttons, timeMsec
                            )
                        }
                        return true
                    }
                    WayshimHostBridge.TX_SET_REFRESH_RATE -> {
                        val hz = data.readFloat()
                        if (h != 0L) Native.nativeSetRefreshRate(h, hz)
                        reply?.writeNoException()
                        return true
                    }
                    WayshimHostBridge.TX_SEND_CLIPBOARD -> {
                        val bytes = data.createByteArray()
                        if (h != 0L) Native.nativeSendClipboard(h, bytes)
                        reply?.writeNoException()
                        return true
                    }
                    WayshimHostBridge.TX_SEND_CLIPBOARD_CHUNK -> {
                        val transferId = data.readLong()
                        val totalLen = data.readInt()
                        val offset = data.readInt()
                        val chunk = data.createByteArray()
                        if (entry != null && h != 0L) {
                            val full = entry.clipAssembler.accept(transferId, totalLen, offset, chunk)
                            if (full != null) Native.nativeSendClipboard(h, full)
                        }
                        reply?.writeNoException()
                        return true
                    }
                    WayshimHostBridge.TX_SEND_TEXT_INPUT -> {
                        val bytes = data.createByteArray()
                        if (h != 0L) Native.nativeSendTextInput(h, bytes)
                        reply?.writeNoException()
                        return true
                    }
                    WayshimHostBridge.TX_SET_MIC_ENABLED -> {
                        val enabled = data.readInt() != 0
                        if (h != 0L) Native.nativeSetMicEnabled(h, enabled)
                        reply?.writeNoException()
                        return true
                    }
                    WayshimHostBridge.TX_SET_AUDIO_LATENCY -> {
                        val spk = data.readInt()
                        val mic = data.readInt()
                        if (h != 0L) Native.nativeSetAudioLatency(h, spk, mic)
                        reply?.writeNoException()
                        return true
                    }
                    WayshimHostBridge.TX_SET_AUDIO_KEEPALIVE -> {
                        val enabled = data.readInt() != 0
                        if (h != 0L) Native.nativeSetAudioKeepalive(h, enabled)
                        reply?.writeNoException()
                        return true
                    }
                    WayshimHostBridge.TX_SET_INPUT_TARGET -> {
                        val bind = data.readInt() != 0
                        if (bind && h != 0L) {
                            Native.nativePipelineSetTarget(h, id)
                        } else {
                            Native.nativePipelineSetTarget(0L, 0L)
                        }
                        reply?.writeNoException()
                        return true
                    }
                    WayshimHostBridge.TX_SYNC_HUD_LAYOUT -> {
                        val rotation = data.readInt()
                        val physW = data.readFloat()
                        val physH = data.readFloat()
                        val vpX = data.readFloat()
                        val vpY = data.readFloat()
                        val vpW = data.readFloat()
                        val vpH = data.readFloat()
                        val coreW = data.readFloat()
                        val coreH = data.readFloat()
                        val autoStretch = data.readInt() != 0
                        val layoutVersion = data.readLong()
                        val hudRectsFlat = data.createFloatArray()
                        Native.nativePipelineUpdateViewport(
                            rotation, physW, physH,
                            vpX, vpY, vpW, vpH,
                            coreW, coreH, autoStretch,
                            layoutVersion, hudRectsFlat
                        )
                        return true
                    }
                    WayshimHostBridge.TX_UPDATE_INPUT_PREFS -> {
                        val emaEnabled = data.readInt() != 0
                        val emaAlpha = data.readFloat()
                        val shortcuts = data.createIntArray()
                        Native.nativePipelineUpdatePrefs(emaEnabled, emaAlpha, shortcuts)
                        return true
                    }
                    WayshimHostBridge.TX_PIPELINE_START -> {
                        val grabTouch = data.readInt() != 0
                        val grabPointer = data.readInt() != 0
                        val grabKeyboard = data.readInt() != 0
                        val emaEnabled = data.readInt() != 0
                        val emaAlpha = data.readFloat()
                        val started = Native.nativePipelineStart(
                            InputPipelineCallbackTarget(),
                            grabTouch, grabPointer, grabKeyboard,
                            emaEnabled, emaAlpha
                        )
                        if (started && grabTouch) startGamepadLeases()
                        reply?.writeNoException()
                        return true
                    }
                    WayshimHostBridge.TX_PIPELINE_STOP -> {
                        stopGamepadLeases()
                        Native.nativePipelineStop()
                        reply?.writeNoException()
                        return true
                    }
                    else -> return super.onTransact(code, data, reply, flags)
                }
            } finally {
                releaseSession(entry)
            }
        }
    }

    private fun startGamepadLeases() {
        if (sessionOps !== NATIVE_OPS) return
        stopGamepadLeases()
        val classpath = System.getenv("CLASSPATH")
        if (classpath.isNullOrEmpty()) {
            Log.e(TAG, "Cannot start GamepadInputLease: CLASSPATH is unset")
            return
        }
        try {
            val sm = Class.forName("android.os.ServiceManager")
            val inputBinder = sm.getDeclaredMethod("getService", String::class.java)
                .invoke(null, "input") as? IBinder
            if (inputBinder == null) {
                Log.e(TAG, "Cannot start GamepadInputLease: input service unavailable")
                return
            }
            val stub = Class.forName("android.hardware.input.IInputManager\$Stub")
            val im = stub.getDeclaredMethod("asInterface", IBinder::class.java).invoke(null, inputBinder)
            val api = Class.forName("android.hardware.input.IInputManager")
            val ids = api.getMethod("getInputDeviceIds").invoke(im) as? IntArray
            if (ids == null || ids.isEmpty()) return
            val getDevice = api.getMethod("getInputDevice", Int::class.javaPrimitiveType)
            val startedProcs = ArrayList<Process>()
            val startedStreams = ArrayList<OutputStream>()
            for (devId in ids) {
                val dev = getDevice.invoke(im, devId) as? InputDevice ?: continue
                if (dev.isVirtual) continue
                val name = dev.name
                val vid = dev.vendorId
                val pid = dev.productId
                if (!GamepadDeviceIdentity.matches(name, vid, pid, dev)) continue
                val vidHex = String.format(Locale.US, "%04x", vid and 0xffff)
                val pidHex = String.format(Locale.US, "%04x", pid and 0xffff)
                val pb = ProcessBuilder(
                    "/system/bin/app_process", "/system/bin",
                    GamepadInputLease::class.java.name,
                    "--device-id", devId.toString(),
                    name, vidHex, pidHex
                )
                pb.environment()["CLASSPATH"] = classpath
                val proc = pb.start()
                if (awaitLeaseAck(proc, devId)) {
                    startedProcs.add(proc)
                    startedStreams.add(proc.outputStream)
                    Log.i(TAG, "Started GamepadInputLease for deviceId=$devId name=$name")
                } else {
                    Log.e(TAG, "GamepadInputLease failed to ack for deviceId=$devId name=$name")
                    proc.destroyForcibly()
                }
            }
            if (startedProcs.isNotEmpty()) {
                synchronized(gamepadLeaseLock) {
                    gamepadLeaseProcesses.addAll(startedProcs)
                    gamepadLeaseStreams.addAll(startedStreams)
                    gamepadLeasesRunning = true
                    gamepadHeartbeatThread = Thread({ runGamepadLeaseHeartbeat() }, "WayshimGamepadBeat").apply {
                        isDaemon = true
                        start()
                    }
                }
            }
        } catch (t: Throwable) {
            Log.e(TAG, "Failed to enumerate/start GamepadInputLease", t)
        }
    }

    private fun runGamepadLeaseHeartbeat() {
        while (gamepadLeasesRunning) {
            try {
                Thread.sleep(1500L)
            } catch (_: InterruptedException) {
                if (!gamepadLeasesRunning) break
            }
            if (!gamepadLeasesRunning) break
            synchronized(gamepadLeaseLock) {
                for (i in gamepadLeaseStreams.size - 1 downTo 0) {
                    val out = gamepadLeaseStreams[i]
                    try {
                        out.write('H'.code)
                        out.flush()
                    } catch (t: Throwable) {
                        Log.w(TAG, "GamepadInputLease heartbeat failed; dropping stream", t)
                        gamepadLeaseStreams.removeAt(i)
                        gamepadLeaseProcesses.removeAt(i).destroyForcibly()
                    }
                }
                if (gamepadLeaseStreams.isEmpty()) {
                    gamepadLeasesRunning = false
                }
            }
        }
    }

    private fun stopGamepadLeases() {
        val procs: List<Process>
        val streams: List<OutputStream>
        val beat: Thread?
        synchronized(gamepadLeaseLock) {
            gamepadLeasesRunning = false
            beat = gamepadHeartbeatThread
            gamepadHeartbeatThread = null
            procs = gamepadLeaseProcesses.toList()
            streams = gamepadLeaseStreams.toList()
            gamepadLeaseProcesses.clear()
            gamepadLeaseStreams.clear()
        }
        beat?.interrupt()
        for (out in streams) {
            try {
                out.write('R'.code)
                out.flush()
                out.close()
            } catch (_: Throwable) {
            }
        }
        for (p in procs) {
            try {
                if (!p.waitFor(500L, TimeUnit.MILLISECONDS)) {
                    p.destroyForcibly()
                }
            } catch (_: InterruptedException) {
                Thread.currentThread().interrupt()
                p.destroyForcibly()
            }
        }
    }

    companion object {
        private const val TAG = "WayshimRootHost"

        private val NATIVE_OPS = object : SessionOps {
            override fun create(): Long = Native.nativeCreate()
            override fun setStateTarget(handle: Long, target: Runnable) {
                Native.nativeSetStateTarget(handle, target)
            }
            override fun destroy(handle: Long) {
                Native.nativeDestroy(handle)
            }
        }

        @JvmStatic
        fun main(args: Array<String>) {
            if (args.size < 4) {
                Log.e(TAG, "Usage: WayshimRootHost <authority> <token> <nativeLibDir> <clientUid>")
                exitProcess(2)
            }
            val authority = args[0]
            val token = args[1]
            val libDir = args[2]
            val clientUid = args[3].toInt()

            Looper.prepareMainLooper()
            try {
                System.load("$libDir/libwayshim_consumer.so")
                WayshimRootHost(clientUid).run(authority, token)
            } catch (t: Throwable) {
                Log.e(TAG, "Fatal error in WayshimRootHost", t)
                exitProcess(1)
            }
        }

        private fun callHostProvider(authority: String, token: String, extras: Bundle): Bundle? =
            try {
                callHostProviderDirect(authority, token, extras)
            } catch (e: ReflectiveOperationException) {
                Log.w(TAG, "Direct ContentProvider reflection failed; falling back to ContentResolver.call", e)
                callHostProviderViaResolver(authority, token, extras)
            }

        private fun callHostProviderViaResolver(authority: String, token: String, extras: Bundle): Bundle? {
            val at = Class.forName("android.app.ActivityThread")
            val thread = at.getMethod("systemMain").invoke(null)
            val sysCtx = at.getMethod("getSystemContext").invoke(thread) as Context
            return sysCtx.contentResolver.call(
                Uri.parse("content://$authority"),
                WayshimHostProvider.METHOD_REGISTER_HOST,
                token,
                extras
            )
        }

        private fun callHostProviderDirect(authority: String, token: String, extras: Bundle): Bundle? {
            val getService = ActivityManager::class.java.getMethod("getService")
            val am = getService.invoke(null)
            val amToken = Binder()
            val getCp = am.javaClass.getMethod(
                "getContentProviderExternal",
                String::class.java, Int::class.javaPrimitiveType, IBinder::class.java, String::class.java
            )
            val holder = getCp.invoke(am, authority, 0, amToken, TAG)
                ?: throw IllegalStateException("getContentProviderExternal returned null for $authority")
            val provider = holder.javaClass.getField("provider").get(holder)
                ?: throw IllegalStateException("ContentProviderHolder.provider is null")
            return try {
                if (Build.VERSION.SDK_INT >= 31) {
                    val attr = AttributionSource.Builder(0).setPackageName("android").build()
                    val call = provider.javaClass.getMethod(
                        "call", AttributionSource::class.java, String::class.java,
                        String::class.java, String::class.java, Bundle::class.java
                    )
                    call.invoke(provider, attr, authority, WayshimHostProvider.METHOD_REGISTER_HOST, token, extras) as? Bundle
                } else {
                    val call = provider.javaClass.getMethod(
                        "call", String::class.java, String::class.java,
                        String::class.java, String::class.java, Bundle::class.java
                    )
                    call.invoke(provider, "android", authority, WayshimHostProvider.METHOD_REGISTER_HOST, token, extras) as? Bundle
                }
            } finally {
                try {
                    val removeCp = am.javaClass.getMethod(
                        "removeContentProviderExternal", String::class.java, IBinder::class.java
                    )
                    removeCp.invoke(am, authority, amToken)
                } catch (_: Throwable) {
                }
            }
        }

        private fun awaitLeaseAck(proc: Process, devId: Int): Boolean {
            val ack = CompletableFuture.supplyAsync {
                try {
                    proc.inputStream.read()
                } catch (_: Throwable) {
                    -1
                }
            }
            return try {
                ack.get(3000L, TimeUnit.MILLISECONDS) == 1
            } catch (t: Throwable) {
                Log.e(TAG, "Timed out waiting for GamepadInputLease ack deviceId=$devId", t)
                false
            }
        }
    }
}
