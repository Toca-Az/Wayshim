package com.wayshim.consumer

import android.os.IBinder
import android.os.Parcel
import android.view.Surface
import android.view.SurfaceControl

/**
 * Shared Binder transaction codes, Parcel helpers, and chunked payload
 * assembly between [WayshimHostClient] and [WayshimRootHost].
 */
internal object WayshimHostBridge {
    const val HOST_DESCRIPTOR = "com.wayshim.consumer.IWayshimHost"
    const val CLIENT_DESCRIPTOR = "com.wayshim.consumer.IWayshimClient"

    /** Inline Binder limit threshold; payloads above this use chunked transactions. */
    const val CLIP_CHUNK_THRESHOLD = 256 * 1024
    const val MAX_CLIPBOARD_BYTES = 4 * 1024 * 1024

    // Host -> Client (App) callbacks
    const val CB_STATE_RUN = IBinder.FIRST_CALL_TRANSACTION + 1
    const val CB_ON_CLIENT_DISCONNECTED = IBinder.FIRST_CALL_TRANSACTION + 2
    const val CB_ON_DISPLAY_ERROR = IBinder.FIRST_CALL_TRANSACTION + 3
    const val CB_POINTER_CONSTRAINT = IBinder.FIRST_CALL_TRANSACTION + 4
    const val CB_CLIP_LISTENING = IBinder.FIRST_CALL_TRANSACTION + 5
    const val CB_CLIP_UTF8 = IBinder.FIRST_CALL_TRANSACTION + 6
    const val CB_CLIP_UTF8_CHUNK = IBinder.FIRST_CALL_TRANSACTION + 7
    const val CB_HUD_TOUCH = IBinder.FIRST_CALL_TRANSACTION + 8
    const val CB_HUD_TOUCH_CANCEL = IBinder.FIRST_CALL_TRANSACTION + 9
    const val CB_LOCAL_SHORTCUT = IBinder.FIRST_CALL_TRANSACTION + 10
    const val CB_NATIVE_INPUT_STATE = IBinder.FIRST_CALL_TRANSACTION + 11

    // Client (App) -> Host calls
    const val TX_PING = IBinder.FIRST_CALL_TRANSACTION + 1
    const val TX_CREATE = IBinder.FIRST_CALL_TRANSACTION + 2
    const val TX_DESTROY = IBinder.FIRST_CALL_TRANSACTION + 3
    const val TX_CONFIGURE = IBinder.FIRST_CALL_TRANSACTION + 4
    const val TX_START = IBinder.FIRST_CALL_TRANSACTION + 5
    const val TX_STOP = IBinder.FIRST_CALL_TRANSACTION + 6
    const val TX_DETACH_SURFACE = IBinder.FIRST_CALL_TRANSACTION + 7
    const val TX_HAS_ACTIVITY_TARGET = IBinder.FIRST_CALL_TRANSACTION + 8
    const val TX_DISCONNECT_CLIENT = IBinder.FIRST_CALL_TRANSACTION + 9
    const val TX_GET_CLIENT_PID = IBinder.FIRST_CALL_TRANSACTION + 10
    const val TX_SET_FOCUSED = IBinder.FIRST_CALL_TRANSACTION + 11
    const val TX_SET_CUSTOM_RES = IBinder.FIRST_CALL_TRANSACTION + 12
    const val TX_SET_DISPLAY_SCALE = IBinder.FIRST_CALL_TRANSACTION + 13
    const val TX_SET_SCREEN_SIZE = IBinder.FIRST_CALL_TRANSACTION + 14
    const val TX_SEND_TOUCH = IBinder.FIRST_CALL_TRANSACTION + 15
    const val TX_SEND_TOUCH_FRAME = IBinder.FIRST_CALL_TRANSACTION + 16
    const val TX_SEND_KEY = IBinder.FIRST_CALL_TRANSACTION + 17
    const val TX_SEND_MOUSE_MOTION = IBinder.FIRST_CALL_TRANSACTION + 18
    const val TX_SEND_MOUSE_BUTTON = IBinder.FIRST_CALL_TRANSACTION + 19
    const val TX_SEND_MOUSE_SCROLL = IBinder.FIRST_CALL_TRANSACTION + 20
    const val TX_SEND_TABLET_SAMPLE = IBinder.FIRST_CALL_TRANSACTION + 21
    const val TX_SET_REFRESH_RATE = IBinder.FIRST_CALL_TRANSACTION + 22
    const val TX_SEND_CLIPBOARD = IBinder.FIRST_CALL_TRANSACTION + 23
    const val TX_SEND_TEXT_INPUT = IBinder.FIRST_CALL_TRANSACTION + 24
    const val TX_SET_MIC_ENABLED = IBinder.FIRST_CALL_TRANSACTION + 25
    const val TX_SET_AUDIO_LATENCY = IBinder.FIRST_CALL_TRANSACTION + 26
    const val TX_SET_AUDIO_KEEPALIVE = IBinder.FIRST_CALL_TRANSACTION + 27
    const val TX_SEND_CLIPBOARD_CHUNK = IBinder.FIRST_CALL_TRANSACTION + 28
    const val TX_SEND_TOUCH_BATCH = IBinder.FIRST_CALL_TRANSACTION + 29
    const val TX_RESET_INPUT_STATE = IBinder.FIRST_CALL_TRANSACTION + 30
    const val TX_SET_INPUT_TARGET = IBinder.FIRST_CALL_TRANSACTION + 31
    const val TX_SYNC_HUD_LAYOUT = IBinder.FIRST_CALL_TRANSACTION + 32
    const val TX_UPDATE_INPUT_PREFS = IBinder.FIRST_CALL_TRANSACTION + 33
    const val TX_PIPELINE_START = IBinder.FIRST_CALL_TRANSACTION + 34
    const val TX_PIPELINE_STOP = IBinder.FIRST_CALL_TRANSACTION + 35
    const val MAX_TOUCH_BATCH = 64

    fun interface TouchBatchChunkConsumer {
        fun accept(offset: Int, count: Int, withFrame: Boolean)
    }

    @JvmStatic
    fun forEachTouchBatchChunk(count: Int, withFrame: Boolean, consumer: TouchBatchChunkConsumer) {
        if (count <= 0) return
        var offset = 0
        while (offset < count) {
            val len = minOf(MAX_TOUCH_BATCH, count - offset)
            val last = (offset + len) >= count
            consumer.accept(offset, len, withFrame && last)
            offset += MAX_TOUCH_BATCH
        }
    }

    internal class ChunkAssembler {
        private class Range(val start: Int, val end: Int)

        private class Partial(totalLen: Int, val createdAtNs: Long) {
            val data = ByteArray(totalLen)
            val ranges = ArrayList<Range>()
            var received = 0

            fun overlaps(start: Int, end: Int): Boolean =
                ranges.any { start < it.end && end > it.start }
        }

        private val pending = HashMap<Long, Partial>()

        private fun evictExpiredLocked(nowNs: Long) {
            val it = pending.entries.iterator()
            while (it.hasNext()) {
                if (nowNs - it.next().value.createdAtNs > TRANSFER_TTL_NS) {
                    it.remove()
                }
            }
        }

        private fun evictOldestIfFullLocked() {
            while (pending.size >= MAX_PENDING_TRANSFERS) {
                val oldestKey = pending.entries.minByOrNull { it.value.createdAtNs }?.key ?: break
                pending.remove(oldestKey)
            }
        }

        @Synchronized
        fun accept(transferId: Long, totalLen: Int, offset: Int, chunk: ByteArray?): ByteArray? {
            if (chunk == null || totalLen < 0 || totalLen > MAX_CLIPBOARD_BYTES ||
                offset < 0 || chunk.size > totalLen || offset > totalLen - chunk.size ||
                (totalLen > 0 && chunk.isEmpty())
            ) {
                pending.remove(transferId)
                return null
            }
            if (totalLen == 0) {
                pending.remove(transferId)
                return ByteArray(0)
            }
            val nowNs = System.nanoTime()
            evictExpiredLocked(nowNs)
            var p = pending[transferId]
            if (p == null || p.data.size != totalLen) {
                if (p == null) evictOldestIfFullLocked()
                p = Partial(totalLen, nowNs)
                pending[transferId] = p
            }
            val end = offset + chunk.size
            if (p.overlaps(offset, end)) {
                pending.remove(transferId)
                return null
            }
            System.arraycopy(chunk, 0, p.data, offset, chunk.size)
            p.ranges.add(Range(offset, end))
            p.received += chunk.size
            if (p.received == totalLen) {
                pending.remove(transferId)
                return p.data
            }
            return null
        }

        @Synchronized
        fun pendingCount(): Int = pending.size

        @Synchronized
        fun clear() {
            pending.clear()
        }

        companion object {
            const val MAX_PENDING_TRANSFERS = 4
            private const val TRANSFER_TTL_NS = 10_000_000_000L
        }
    }

    @JvmStatic
    fun writeSurface(data: Parcel, surface: Surface?) {
        if (surface != null) {
            data.writeInt(1)
            surface.writeToParcel(data, 0)
        } else {
            data.writeInt(0)
        }
    }

    @JvmStatic
    fun readSurface(data: Parcel): Surface? =
        if (data.readInt() == 0) null else Surface.CREATOR.createFromParcel(data)

    @JvmStatic
    fun writeSurfaceControl(data: Parcel, sc: SurfaceControl?) {
        if (sc != null) {
            data.writeInt(1)
            sc.writeToParcel(data, 0)
        } else {
            data.writeInt(0)
        }
    }

    @JvmStatic
    fun readSurfaceControl(data: Parcel): SurfaceControl? =
        if (data.readInt() == 0) null else SurfaceControl.CREATOR.createFromParcel(data)
}
