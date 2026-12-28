package com.wayshim.consumer

import android.content.ContentProvider
import android.content.ContentValues
import android.database.Cursor
import android.net.Uri
import android.os.Binder
import android.os.Bundle
import android.os.IBinder
import android.util.Log
import java.util.concurrent.CompletableFuture
import java.util.concurrent.ConcurrentHashMap

/**
 * Lightweight Binder rendezvous provider allowing the `su`-launched
 * [WayshimRootHost] process to deliver its `IWayshimHost`
 * [IBinder] directly to the app process without registering a global
 * system service.
 */
class WayshimHostProvider : ContentProvider() {
    override fun onCreate(): Boolean = true

    override fun call(method: String, arg: String?, extras: Bundle?): Bundle? {
        if (Binder.getCallingUid() != 0) {
            Log.w(TAG, "Rejected non-root caller uid=${Binder.getCallingUid()}")
            throw SecurityException("Root UID required")
        }
        if (METHOD_REGISTER_HOST != method || arg == null || extras == null) return null
        val hostBinder = extras.getBinder(KEY_HOST_BINDER) ?: return null
        val clientBinder = pendingClients.remove(arg)
        val future = pendingHosts.remove(arg)
        if (future == null || clientBinder == null) {
            Log.w(TAG, "Unexpected or expired host token=$arg")
            return null
        }
        if (!future.complete(hostBinder)) {
            Log.w(TAG, "Host registration arrived after timeout/cancellation for token=$arg")
            return null
        }
        return Bundle().apply { putBinder(KEY_CLIENT_BINDER, clientBinder) }
    }

    override fun query(
        uri: Uri,
        projection: Array<out String>?,
        selection: String?,
        selectionArgs: Array<out String>?,
        sortOrder: String?
    ): Cursor? = null

    override fun getType(uri: Uri): String? = null
    override fun insert(uri: Uri, values: ContentValues?): Uri? = null
    override fun delete(uri: Uri, selection: String?, selectionArgs: Array<out String>?): Int = 0
    override fun update(
        uri: Uri,
        values: ContentValues?,
        selection: String?,
        selectionArgs: Array<out String>?
    ): Int = 0

    companion object {
        private const val TAG = "WayshimHostProvider"
        const val METHOD_REGISTER_HOST = "register_host"
        const val KEY_HOST_BINDER = "host"
        const val KEY_CLIENT_BINDER = "client"

        private val pendingHosts = ConcurrentHashMap<String, CompletableFuture<IBinder>>()
        private val pendingClients = ConcurrentHashMap<String, IBinder>()

        @JvmStatic
        fun expectHost(token: String, clientBinder: IBinder): CompletableFuture<IBinder> {
            val future = CompletableFuture<IBinder>()
            pendingClients[token] = clientBinder
            pendingHosts[token] = future
            return future
        }

        @JvmStatic
        fun cancelExpectation(token: String) {
            pendingClients.remove(token)
            pendingHosts.remove(token)?.cancel(false)
        }
    }
}
