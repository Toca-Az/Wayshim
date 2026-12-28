package com.wayshim.consumer

import android.os.IBinder
import android.os.Parcel
import android.util.Log
import java.util.IdentityHashMap

/**
 * Process-wide lease for the Oplus refresh-rate policy used by immersive mode.
 *
 * Identity semantics are intentional: Activity instances, not their `equals()`
 * implementations, own leases.
 */
internal object OplusRefreshRateLease {
    private const val TAG = "Wayshim"
    const val KEY_ENABLED = "oplus_refresh_rate_lock"
    const val DEFAULT_ENABLED = false
    private const val SERVICE_NAME = "oplus_vrr_service"
    private const val DESCRIPTOR = "com.oplus.vrr.IOPlusRefreshRate"
    private const val TRANSACTION_SET_EXTERNAL_REFRESH_RATE_STATUS = 1

    private val LOCK = Any()
    private val OWNERS = IdentityHashMap<Any, Boolean>()
    private var policyEnabled = false
    private var failureLogged = false

    @JvmStatic
    fun acquire(owner: Any?): Boolean {
        if (owner == null) return false
        synchronized(LOCK) {
            if (OWNERS.containsKey(owner)) return policyEnabled
            if (OWNERS.isEmpty()) {
                if (!setPolicyLocked(true)) return false
                policyEnabled = true
            }
            OWNERS[owner] = true
            return true
        }
    }

    @JvmStatic
    fun release(owner: Any?) {
        if (owner == null) return
        synchronized(LOCK) {
            if (OWNERS.remove(owner) == null) return
            if (OWNERS.isEmpty() && policyEnabled) {
                setPolicyLocked(false)
                policyEnabled = false
            }
        }
    }

    private fun setPolicyLocked(enabled: Boolean): Boolean {
        val data = Parcel.obtain()
        val reply = Parcel.obtain()
        return try {
            val service = getService() ?: throw IllegalStateException("oplus_vrr_service is unavailable")
            data.writeInterfaceToken(DESCRIPTOR)
            data.writeInt(if (enabled) 1 else 0)
            if (!service.transact(TRANSACTION_SET_EXTERNAL_REFRESH_RATE_STATUS, data, reply, 0)) {
                throw IllegalStateException("setExternalRefreshRateStatus transact failed")
            }
            reply.readException()
            Log.i(TAG, "oplus refresh-rate policy ${if (enabled) "enabled" else "released"}")
            true
        } catch (error: Throwable) {
            if (!failureLogged) {
                failureLogged = true
                Log.w(TAG, "oplus refresh-rate policy unavailable; continuing without lock", error)
            } else {
                Log.w(TAG, "oplus refresh-rate policy change failed", error)
            }
            false
        } finally {
            reply.recycle()
            data.recycle()
        }
    }

    private fun getService(): IBinder? {
        val serviceManager = Class.forName("android.os.ServiceManager")
        val getService = serviceManager.getDeclaredMethod("getService", String::class.java)
        getService.isAccessible = true
        return getService.invoke(null, SERVICE_NAME) as? IBinder
    }
}
