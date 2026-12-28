package com.wayshim.consumer

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Binder
import android.os.Build
import android.os.FileObserver
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.SystemClock
import android.util.Log
import java.io.File
import java.util.concurrent.atomic.AtomicLong

/**
 * ForegroundService holding the long-lived wayland_core instances, audio bridges,
 * camera bindings, and clipboard bridges across Activity lifecycle transitions.
 */
class DisplaySessionService : Service() {
    override fun attachBaseContext(newBase: Context) {
        super.attachBaseContext(LocaleHelper.wrap(newBase))
    }

    class SessionEntry(
        @JvmField val socketPath: String,
        @JvmField val nativeHandle: Native,
        @JvmField val clipboard: Clipboard
    ) {
        @Volatile @JvmField var started = false
        @Volatile @JvmField var hasWindow = false
        @Volatile @JvmField var connectedOrder = 0L
    }

    inner class LocalBinder : Binder() {
        fun getService(): DisplaySessionService = this@DisplaySessionService
    }

    private val binder: IBinder = LocalBinder()
    private val sessions = LinkedHashMap<String, SessionEntry>()
    private val mainHandler = Handler(Looper.getMainLooper())
    private var containersObserver: FileObserver? = null
    private val sessionStateListeners = LinkedHashSet<Runnable>()
    private val nextConnectSeq = AtomicLong(0)
    private var foregroundStarted = false
    private val hostRecoveryPolicy = HostRecoveryPolicy()
    @Volatile private var hostRecoveryPending = false
    @Volatile private var hostWarmingUp = false
    private var pendingHostRecovery: Runnable? = null
    private val hostDeathListener = WayshimHostClient.HostDeathListener {
        mainHandler.post { recoverFromHostDeath() }
    }

    override fun onCreate() {
        super.onCreate()
        WayshimHostClient.setHostDeathListener(hostDeathListener)
        if (!WayshimHostClient.isHostAlive() && !WayshimHostClient.isInCooldown()) {
            hostWarmingUp = true
            Native.initHostContext(applicationContext) {
                mainHandler.post { onHostPrewarmComplete() }
            }
        } else {
            Native.initHostContext(applicationContext)
        }
        startContainersObserver()
    }

    private fun onHostPrewarmComplete() {
        if (!hostWarmingUp) return
        hostWarmingUp = false
        if (!hostRecoveryPending) syncConfiguredSessions()
    }

    fun isHostRecoveryPending(): Boolean = hostRecoveryPending || hostWarmingUp

    private fun cancelPendingHostRecovery() {
        pendingHostRecovery?.let {
            mainHandler.removeCallbacks(it)
            pendingHostRecovery = null
        }
        hostRecoveryPending = false
    }

    private fun recoverFromHostDeath() {
        val snapshot = synchronized(sessions) {
            if (sessions.isEmpty()) return
            sessions.values.toList().also { sessions.clear() }
        }
        val delayMs = hostRecoveryPolicy.recordHostDeath(SystemClock.elapsedRealtime())
        val exceeded = hostRecoveryPolicy.hasExceededMaxDeaths()
        val deaths = hostRecoveryPolicy.consecutiveDeaths()
        Log.w(TAG, "Root host died (${deaths}x); tearing down ${snapshot.size} stale session(s), exceededMaxDeaths=$exceeded")
        for (entry in snapshot) {
            entry.clipboard.nativeClipListening(false)
            try {
                entry.nativeHandle.destroy()
            } catch (_: Throwable) {
            }
        }
        cancelPendingHostRecovery()
        if (exceeded) {
            Log.e(TAG, "WayshimRootHost died $deaths times in crash window; stopping auto-recovery (in-process fallback disabled)")
            notifySessionStateChanged()
            return
        }
        hostRecoveryPending = true
        val recovery = Runnable {
            pendingHostRecovery = null
            hostRecoveryPending = false
            Native.initHostContext(applicationContext)
            WayshimHostClient.resetRetryCooldown()
            Log.i(TAG, "Executing RootHost death recovery")
            syncConfiguredSessions()
        }
        pendingHostRecovery = recovery
        mainHandler.postDelayed(recovery, delayMs)
        notifySessionStateChanged()
    }

    override fun onBind(intent: Intent?): IBinder {
        promoteToForeground()
        if (hostRecoveryPolicy.hasExceededMaxDeaths() && !WayshimHostClient.isHostAlive()) {
            hostRecoveryPolicy.reset()
            WayshimHostClient.resetRetryCooldown()
            Native.initHostContext(applicationContext)
        }
        if (!isHostRecoveryPending()) syncConfiguredSessions()
        return binder
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        promoteToForeground()
        when (intent?.action) {
            ACTION_HOT_RELOAD -> {
                hotReloadDesktop(intent.getStringExtra(EXTRA_SOCKET_PATH))
                return START_STICKY
            }
            ACTION_STOP_SESSION -> {
                stopAllSessionsAndSelf()
                return START_NOT_STICKY
            }
        }
        if (!isHostRecoveryPending()) syncConfiguredSessions()
        return START_STICKY
    }

    override fun onTaskRemoved(rootIntent: Intent?) {
        Log.i(TAG, "onTaskRemoved: preserving active Wayland session")
    }

    override fun onDestroy() {
        cancelPendingHostRecovery()
        WayshimHostClient.clearHostDeathListener(hostDeathListener)
        stopContainersObserver()
        val snapshot = synchronized(sessions) {
            sessions.values.toList().also { sessions.clear() }
        }
        for (entry in snapshot) {
            entry.clipboard.nativeClipListening(false)
            entry.nativeHandle.stop()
            entry.nativeHandle.destroy()
        }
        CameraServices.shutdown()
        foregroundStarted = false
        super.onDestroy()
    }

    private fun startContainersObserver() {
        ContainerSessionStore.ensureContainersRoot(this)
        val root = ContainerSessionStore.getContainersRoot(this)
        containersObserver = object : FileObserver(root, CREATE or MOVED_TO) {
            override fun onEvent(event: Int, path: String?) {
                if (path.isNullOrEmpty()) return
                mainHandler.post {
                    ContainerSessionStore.discoverContainers(this@DisplaySessionService)
                    syncConfiguredSessions()
                }
            }
        }.also { it.startWatching() }
    }

    private fun stopContainersObserver() {
        containersObserver?.stopWatching()
        containersObserver = null
    }

    fun syncConfiguredSessions() {
        val enabledPaths = ContainerSessionStore.getEnabledSocketPaths(this)
        val enabledSet = LinkedHashSet(enabledPaths)
        for (path in enabledPaths) {
            val entry = acquireSession(path)
            if (!entry.started) {
                configureForHeadlessStart(entry)
                entry.nativeHandle.start(null, null, entry.clipboard, null)
                entry.started = true
                Log.i(TAG, "Started background headless session on $path")
            }
        }

        val activeMainPath = ContainerSessionStore.resolveSocketPath(
            this, ContainerSessionStore.getActiveContainerId(this)
        )
        val toStop = synchronized(sessions) {
            sessions.entries.filter { (existingPath, entry) ->
                !enabledSet.contains(existingPath) &&
                    existingPath != activeMainPath &&
                    !entry.hasWindow &&
                    existingPath.contains("/containers/")
            }.map { it.key }
        }
        for (path in toStop) {
            val removed = synchronized(sessions) { sessions.remove(path) } ?: continue
            removed.nativeHandle.stop()
            removed.nativeHandle.destroy()
            Log.i(TAG, "Stopped disabled container session on $path")
        }
        notifySessionStateChanged()
    }

    fun addSessionStateListener(listener: Runnable?) {
        if (listener == null) return
        synchronized(sessionStateListeners) { sessionStateListeners.add(listener) }
    }

    fun removeSessionStateListener(listener: Runnable?) {
        if (listener == null) return
        synchronized(sessionStateListeners) { sessionStateListeners.remove(listener) }
    }

    fun promoteSession(socketPath: String?) {
        val entry = getSession(socketPath)
        if (entry != null && entry.started && entry.nativeHandle.getClientPid() > 0) {
            entry.connectedOrder = nextConnectSeq.incrementAndGet()
            notifySessionStateChanged()
        }
    }

    fun getLatestConnectedSocketPath(): String? {
        val snapshot = synchronized(sessions) { sessions.values.toList() }
        var best: SessionEntry? = null
        for (e in snapshot) {
            if (e.started && e.nativeHandle.getClientPid() > 0) {
                if (e.connectedOrder == 0L) e.connectedOrder = nextConnectSeq.incrementAndGet()
                if (best == null || e.connectedOrder > best.connectedOrder) best = e
            }
        }
        return best?.socketPath
    }

    fun getConnectedContainerIdsByPriority(ctx: Context): List<String> {
        val snapshot = synchronized(sessions) { sessions.values.toList() }
        val live = snapshot.filter { e ->
            (e.started && e.nativeHandle.getClientPid() > 0).also { alive ->
                if (alive && e.connectedOrder == 0L) e.connectedOrder = nextConnectSeq.incrementAndGet()
            }
        }.sortedByDescending { it.connectedOrder }
        val ids = LinkedHashSet<String>()
        for (e in live) {
            val cid = ContainerSessionStore.extractContainerId(ctx, e.socketPath)
            if (cid != ContainerSessionStore.DEFAULT_CONTAINER_ID) ids.add(cid)
        }
        return ids.toList()
    }

    private fun notifySessionStateChanged() {
        val snapshot = synchronized(sessions) { sessions.values.toList() }
        for (e in snapshot) {
            if (e.started && e.nativeHandle.getClientPid() > 0) {
                if (e.connectedOrder == 0L) e.connectedOrder = nextConnectSeq.incrementAndGet()
            } else {
                e.connectedOrder = 0L
            }
        }
        val extra = synchronized(sessionStateListeners) {
            if (sessionStateListeners.isEmpty()) return
            sessionStateListeners.toList()
        }
        extra.forEach { mainHandler.post(it) }
    }

    private fun configureForHeadlessStart(entry: SessionEntry) {
        val store = AppSettingsStore.from(this)
        applySessionConfig(this, store, entry.nativeHandle, entry.socketPath)
        entry.nativeHandle.setMicEnabled(store.isMicEnabled())
        entry.nativeHandle.setAudioLatency(store.getSpeakerLatencyMs(), store.getMicLatencyMs())
        entry.nativeHandle.setAudioKeepalive(store.isAudioKeepalive())
    }

    /** Returns 0 if not started, 1 if listening with no client, or client PID (>1) if connected. */
    fun getSessionClientStatus(socketPath: String?): Int {
        val entry = getSession(socketPath)
        if (entry == null || !entry.started) return 0
        val pid = entry.nativeHandle.getClientPid()
        return if (pid > 0) pid else 1
    }

    fun markSessionStarted(socketPath: String?) {
        getSession(socketPath)?.let {
            it.started = true
            it.hasWindow = true
        }
    }

    fun isSessionCurrent(socketPath: String?, handle: Native?): Boolean =
        getSession(socketPath)?.nativeHandle === handle

    fun acquireSession(socketPath: String?): SessionEntry {
        val resolved = socketPath?.trim()?.ifEmpty { null }
            ?: File(cacheDir, "wayland-0").absolutePath
        synchronized(sessions) {
            sessions[resolved]?.let { return it }
            val n = Native()
            n.setStateTarget { mainHandler.post { notifySessionStateChanged() } }
            val cb = Clipboard(applicationContext, n)
            return SessionEntry(resolved, n, cb).also { sessions[resolved] = it }
        }
    }

    fun detachSurface(socketPath: String?) {
        getSession(socketPath)?.let {
            it.hasWindow = false
            it.nativeHandle.detachSurface()
        }
    }

    fun unbindActivity(socketPath: String?) {
        getSession(socketPath)?.nativeHandle?.setActivityTarget(null)
    }

    fun hotReloadDesktop(socketPath: String?) {
        val targets = synchronized(sessions) {
            val trimmed = socketPath?.trim()
            if (!trimmed.isNullOrEmpty()) {
                listOfNotNull(sessions[trimmed])
            } else {
                sessions.values.toList()
            }
        }
        for (entry in targets) {
            Log.i(TAG, "hotReloadDesktop: disconnecting client on ${entry.socketPath}")
            entry.nativeHandle.disconnectClient()
        }
    }

    fun stopSession(socketPath: String?) {
        val removed = synchronized(sessions) { sessions.remove(socketPath) }
        if (removed != null) {
            removed.clipboard.nativeClipListening(false)
            removed.nativeHandle.stop()
            removed.nativeHandle.destroy()
        }
        val empty = synchronized(sessions) { sessions.isEmpty() }
        if (empty) {
            stopForeground(STOP_FOREGROUND_REMOVE)
            foregroundStarted = false
            stopSelf()
        }
    }

    fun stopAllSessionsAndSelf() {
        cancelPendingHostRecovery()
        val snapshot = synchronized(sessions) {
            sessions.values.toList().also { sessions.clear() }
        }
        for (entry in snapshot) {
            entry.clipboard.nativeClipListening(false)
            entry.nativeHandle.stop()
            entry.nativeHandle.destroy()
        }
        CameraServices.shutdown()
        stopForeground(STOP_FOREGROUND_REMOVE)
        foregroundStarted = false
        stopSelf()
    }

    private fun getSession(socketPath: String?): SessionEntry? =
        if (socketPath == null) null else synchronized(sessions) { sessions[socketPath] }

    private fun promoteToForeground() {
        if (foregroundStarted) return
        getSystemService(NotificationManager::class.java)?.let { nm ->
            val channel = NotificationChannel(
                FG_CHANNEL_ID,
                getString(R.string.session_notification_channel_name),
                NotificationManager.IMPORTANCE_LOW
            ).apply {
                description = getString(R.string.session_notification_channel_desc)
                lockscreenVisibility = Notification.VISIBILITY_PUBLIC
            }
            nm.createNotificationChannel(channel)
        }

        val openIntent = Intent(this, MainActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP
        }
        val openPi = PendingIntent.getActivity(
            this, 0, openIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        val reloadPi = PendingIntent.getService(
            this, 1, Intent(this, DisplaySessionService::class.java).setAction(ACTION_HOT_RELOAD),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        val stopPi = PendingIntent.getService(
            this, 2, Intent(this, DisplaySessionService::class.java).setAction(ACTION_STOP_SESSION),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        val notification = Notification.Builder(this, FG_CHANNEL_ID)
            .setContentTitle(getString(R.string.session_notification_title))
            .setContentText(getString(R.string.session_notification_text))
            .setSmallIcon(R.mipmap.ic_launcher)
            .setContentIntent(openPi)
            .addAction(Notification.Action.Builder(null, getString(R.string.session_action_hot_reload), reloadPi).build())
            .addAction(Notification.Action.Builder(null, getString(R.string.session_action_stop), stopPi).build())
            .setOngoing(true)
            .setShowWhen(false)
            .build()

        if (Build.VERSION.SDK_INT >= 34) {
            startForeground(FG_NOTIFICATION_ID, notification, ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE)
        } else {
            startForeground(FG_NOTIFICATION_ID, notification)
        }
        foregroundStarted = true
    }

    companion object {
        private const val TAG = "WayshimSessionService"
        const val ACTION_HOT_RELOAD = "com.wayshim.consumer.action.HOT_RELOAD"
        const val ACTION_STOP_SESSION = "com.wayshim.consumer.action.STOP_SESSION"
        const val EXTRA_SOCKET_PATH = "socket_path"
        private const val FG_CHANNEL_ID = "wayshim_session_channel"
        private const val FG_NOTIFICATION_ID = 1001

        @JvmStatic
        fun applySessionConfig(ctx: Context?, store: AppSettingsStore?, handle: Native?, socketPath: String?) {
            if (ctx == null || store == null || handle == null) return
            val topApp = store.isTopAppScheduling()
            val topAppStops = store.getTopAppStops()
            val topAppPath = "${ctx.applicationInfo.nativeLibraryDir}/libsettopapp.so"
            handle.configure(socketPath, topApp, topAppPath, topAppStops, false)
            handle.setCustomResolution(store.getCustomWidth(), store.getCustomHeight())
            handle.setDisplayScale(store.getDisplayScale120())
        }
    }
}
