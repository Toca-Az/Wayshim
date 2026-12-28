package com.wayshim.consumer

import android.content.Context
import android.os.Binder
import android.os.IBinder
import android.os.Parcel
import android.os.RemoteException
import android.os.SystemClock
import android.util.Log
import java.util.UUID
import java.util.concurrent.TimeUnit

/**
 * App-side Binder client for [WayshimRootHost].
 *
 * Lazily (or asynchronously via [prewarmAsync]) spawns [WayshimRootHost] via
 * `su` + `app_process` and waits for the [WayshimHostProvider] Binder rendezvous.
 * If `su` is unavailable or times out, [Native] creates an inert handle rather
 * than falling back to in-process JNI.
 */
internal object WayshimHostClient {
    private const val TAG = "WayshimHostClient"
    private const val CONNECT_TIMEOUT_MS = 3000L
    private const val RETRY_COOLDOWN_MS = 5000L

    fun interface HostDeathListener {
        fun onHostDied()
    }

    class HostConnection(
        @JvmField val binder: IBinder,
        @JvmField val generation: Long
    )

    private data class SessionKey(val generation: Long, val sessionId: Long)

    class CallbackTargets {
        @Volatile @JvmField var stateTarget: Runnable? = null
        @Volatile @JvmField var activityTarget: Native.ActivityCallbacks? = null
        @Volatile @JvmField var clipboardTarget: Native.ClipboardCallbacks? = null
        @Volatile @JvmField var pipelineTarget: Native.PipelineCallbacks? = null
        internal val clipAssembler = WayshimHostBridge.ChunkAssembler()
    }

    private val lock = Object()
    private var hostBinder: IBinder? = null
    private var currentHostGeneration = 0L
    private var hostProcess: Process? = null
    private var lastFailureElapsedMs = 0L
    private var prewarming = false
    @Volatile
    private var deathListener: HostDeathListener? = null
    private val callbackMap = HashMap<SessionKey, CallbackTargets>()

    @JvmStatic
    fun setHostDeathListener(listener: HostDeathListener?) {
        deathListener = listener
    }

    @JvmStatic
    fun clearHostDeathListener(expected: HostDeathListener?) {
        if (deathListener === expected) {
            deathListener = null
        }
    }

    @JvmStatic
    fun resetRetryCooldown() {
        synchronized(lock) {
            lastFailureElapsedMs = 0L
        }
    }

    @JvmStatic
    fun isHostAlive(): Boolean = synchronized(lock) {
        hostBinder?.isBinderAlive == true
    }

    @JvmStatic
    fun isInCooldown(): Boolean = synchronized(lock) {
        lastFailureElapsedMs != 0L && (SystemClock.elapsedRealtime() - lastFailureElapsedMs) < RETRY_COOLDOWN_MS
    }

    @JvmStatic
    @JvmOverloads
    fun prewarmAsync(context: Context?, onFinished: Runnable? = null) {
        if (context == null) {
            onFinished?.run()
            return
        }
        val appCtx = context.applicationContext
        synchronized(lock) {
            val alive = hostBinder?.isBinderAlive == true
            if (alive || prewarming) {
                if (alive) onFinished?.run()
                return
            }
            prewarming = true
        }
        Thread({
            try {
                getOrStart(appCtx)
            } finally {
                synchronized(lock) {
                    prewarming = false
                }
                onFinished?.run()
            }
        }, "WayshimHostPrewarm").apply {
            isDaemon = true
            start()
        }
    }

    @JvmStatic
    fun getOrStartConnection(context: Context?): HostConnection? {
        if (context == null) return null
        synchronized(lock) {
            val active = hostBinder
            if (active != null && active.isBinderAlive) {
                return HostConnection(active, currentHostGeneration)
            }
            val now = SystemClock.elapsedRealtime()
            if (lastFailureElapsedMs != 0L && (now - lastFailureElapsedMs) < RETRY_COOLDOWN_MS) {
                return null
            }
            val connected = startLocked(context.applicationContext)
            lastFailureElapsedMs = if (connected == null) SystemClock.elapsedRealtime() else 0L
            return connected
        }
    }

    @JvmStatic
    fun getOrStart(context: Context?): IBinder? = getOrStartConnection(context)?.binder

    @JvmStatic
    fun getTargets(generation: Long, sessionId: Long): CallbackTargets =
        synchronized(callbackMap) {
            callbackMap.getOrPut(SessionKey(generation, sessionId)) { CallbackTargets() }
        }

    @JvmStatic
    fun findTargets(generation: Long, sessionId: Long): CallbackTargets? =
        synchronized(callbackMap) {
            callbackMap[SessionKey(generation, sessionId)]
        }

    @JvmStatic
    fun removeTargets(generation: Long, sessionId: Long) {
        val removed = synchronized(callbackMap) {
            callbackMap.remove(SessionKey(generation, sessionId))
        }
        removed?.clipAssembler?.clear()
    }

    @JvmStatic
    fun clearGenerationTargets(generation: Long) {
        val removed = ArrayList<CallbackTargets>()
        synchronized(callbackMap) {
            val it = callbackMap.entries.iterator()
            while (it.hasNext()) {
                val e = it.next()
                if (e.key.generation == generation) {
                    removed.add(e.value)
                    it.remove()
                }
            }
        }
        removed.forEach { it.clipAssembler.clear() }
    }

    private fun startLocked(appContext: Context): HostConnection? {
        val ai = appContext.applicationInfo
        val apkPath = ai.sourceDir
        val libDir = ai.nativeLibraryDir
        val authority = "${appContext.packageName}.host_bridge"
        val token = UUID.randomUUID().toString()

        val generation = currentHostGeneration + 1L
        val future = WayshimHostProvider.expectHost(token, ClientBinder(generation))
        val cmd = "export LD_LIBRARY_PATH='${shellEscape(libDir)}'; " +
            "export CLASSPATH='${shellEscape(apkPath)}'; " +
            "exec /system/bin/app_process /system/bin " +
            "${WayshimRootHost::class.java.name} '${shellEscape(authority)}' " +
            "'${shellEscape(token)}' '${shellEscape(libDir)}' " +
            "'${android.os.Process.myUid()}' </dev/null >/dev/null 2>&1"
        return try {
            val proc = ProcessBuilder("su", "-c", cmd).start()
            hostProcess = proc
            val binder = future.get(CONNECT_TIMEOUT_MS, TimeUnit.MILLISECONDS)
            binder.linkToDeath({
                Log.w(TAG, "WayshimRootHost died (gen=$generation)")
                synchronized(lock) {
                    if (hostBinder === binder) {
                        hostBinder = null
                        hostProcess = null
                    }
                }
                notifyAllHostDied(generation)
            }, 0)
            hostBinder = binder
            currentHostGeneration = generation
            Log.i(TAG, "Connected to WayshimRootHost via su Binder (gen=$generation)")
            HostConnection(binder, generation)
        } catch (t: Throwable) {
            Log.w(TAG, "Unable to start WayshimRootHost via su; falling back to in-process", t)
            WayshimHostProvider.cancelExpectation(token)
            hostProcess?.destroy()
            hostProcess = null
            null
        }
    }

    private fun notifyAllHostDied(deadGeneration: Long) {
        val targets = ArrayList<Native.ActivityCallbacks>()
        val removed = ArrayList<CallbackTargets>()
        synchronized(callbackMap) {
            val it = callbackMap.entries.iterator()
            while (it.hasNext()) {
                val e = it.next()
                if (e.key.generation == deadGeneration) {
                    val t = e.value
                    removed.add(t)
                    t.activityTarget?.let { targets.add(it) }
                    it.remove()
                }
            }
        }
        removed.forEach { it.clipAssembler.clear() }
        targets.forEach { it.onClientDisconnected() }
        deathListener?.onHostDied()
    }

    private fun shellEscape(s: String): String = s.replace("'", "'\\''")

    private class ClientBinder(private val generation: Long) : Binder() {
        @Throws(RemoteException::class)
        override fun onTransact(code: Int, data: Parcel, reply: Parcel?, flags: Int): Boolean {
            if (code == INTERFACE_TRANSACTION) {
                reply?.writeString(WayshimHostBridge.CLIENT_DESCRIPTOR)
                return true
            }
            data.enforceInterface(WayshimHostBridge.CLIENT_DESCRIPTOR)
            val sessionId = data.readLong()
            val targets = synchronized(callbackMap) {
                callbackMap[SessionKey(generation, sessionId)]
            } ?: return true

            when (code) {
                WayshimHostBridge.CB_STATE_RUN -> {
                    targets.stateTarget?.run()
                    return true
                }
                WayshimHostBridge.CB_ON_CLIENT_DISCONNECTED -> {
                    targets.activityTarget?.onClientDisconnected()
                    return true
                }
                WayshimHostBridge.CB_ON_DISPLAY_ERROR -> {
                    val err = data.readInt()
                    targets.activityTarget?.onDisplayError(err)
                    return true
                }
                WayshimHostBridge.CB_POINTER_CONSTRAINT -> {
                    val active = data.readInt() != 0
                    targets.activityTarget?.onPointerConstraintChanged(active)
                    return true
                }
                WayshimHostBridge.CB_CLIP_LISTENING -> {
                    val enable = data.readInt() != 0
                    targets.clipboardTarget?.nativeClipListening(enable)
                    return true
                }
                WayshimHostBridge.CB_CLIP_UTF8 -> {
                    val utf8 = data.createByteArray()
                    targets.clipboardTarget?.nativeSetClipboardUtf8(utf8)
                    return true
                }
                WayshimHostBridge.CB_CLIP_UTF8_CHUNK -> {
                    val transferId = data.readLong()
                    val totalLen = data.readInt()
                    val offset = data.readInt()
                    val chunk = data.createByteArray()
                    val full = targets.clipAssembler.accept(transferId, totalLen, offset, chunk)
                    if (full != null) {
                        targets.clipboardTarget?.nativeSetClipboardUtf8(full)
                    }
                    return true
                }
                WayshimHostBridge.CB_HUD_TOUCH -> {
                    val action = data.readInt()
                    val pointerId = data.readInt()
                    val x = data.readFloat()
                    val y = data.readFloat()
                    val timeMsec = data.readInt()
                    val layoutVersion = data.readLong()
                    val pointerSeq = data.readInt()
                    val streamGeneration = data.readLong()
                    targets.pipelineTarget?.onHudTouch(
                        action, pointerId, x, y, timeMsec,
                        layoutVersion, pointerSeq, streamGeneration
                    )
                    return true
                }
                WayshimHostBridge.CB_HUD_TOUCH_CANCEL -> {
                    val cancelGen = data.readLong()
                    targets.pipelineTarget?.onHudCancelAll(cancelGen)
                    return true
                }
                WayshimHostBridge.CB_LOCAL_SHORTCUT -> {
                    val keycode = data.readInt()
                    targets.pipelineTarget?.onLocalShortcut(keycode)
                    return true
                }
                WayshimHostBridge.CB_NATIVE_INPUT_STATE -> {
                    val state = data.readInt()
                    val targetId = data.readLong()
                    val surfaceEpoch = data.readLong()
                    val layoutVersion = data.readLong()
                    targets.pipelineTarget?.onNativeInputState(state, targetId, surfaceEpoch, layoutVersion)
                    return true
                }
                else -> return super.onTransact(code, data, reply, flags)
            }
        }
    }
}
