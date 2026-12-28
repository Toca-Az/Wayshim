package com.wayshim.consumer

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.os.Handler
import android.os.Looper
import java.nio.charset.StandardCharsets

/**
 * Bridges the Android system clipboard with the remote compositor.
 */
class Clipboard internal constructor(
    private val context: Context,
    private val mNative: Native
) : Native.ClipboardCallbacks {
    private val mainHandler = Handler(Looper.getMainLooper())
    private val lock = Any()
    private var mLastSentClip: String? = null
    private var mLastRemoteClip: String? = null
    private var mClipListening = false

    private val clipListener = ClipboardManager.OnPrimaryClipChangedListener { pushClipboard() }

    override fun nativeSetClipboardUtf8(utf8: ByteArray?) {
        if (utf8 == null) return
        nativeSetClipboardText(String(utf8, StandardCharsets.UTF_8))
    }

    fun nativeSetClipboardText(text: String?) {
        if (text == null) return
        synchronized(lock) {
            mLastRemoteClip = text
            if (text == mLastSentClip) return
            mLastSentClip = text
        }
        mainHandler.post {
            context.getSystemService(ClipboardManager::class.java)
                ?.setPrimaryClip(ClipData.newPlainText("wayshim", text))
        }
    }

    override fun nativeClipListening(enable: Boolean) {
        mainHandler.post {
            val cm = context.getSystemService(ClipboardManager::class.java) ?: return@post
            if (enable) {
                if (mClipListening) return@post
                cm.addPrimaryClipChangedListener(clipListener)
                mClipListening = true
            } else {
                if (!mClipListening) return@post
                cm.removePrimaryClipChangedListener(clipListener)
                mClipListening = false
            }
        }
    }

    fun pushClipboard() {
        val clipText = readClipText() ?: return
        synchronized(lock) {
            if (clipText == mLastSentClip) return
            mLastSentClip = clipText
        }
        mNative.sendClipboard(clipText.toByteArray(StandardCharsets.UTF_8))
    }

    /** Manually push current Android clipboard text to Wayland, bypassing dedup. */
    fun forcePushClipboard(): Boolean {
        val clipText = readClipText()
        if (clipText.isNullOrEmpty()) return false
        synchronized(lock) { mLastSentClip = clipText }
        mNative.sendClipboard(clipText.toByteArray(StandardCharsets.UTF_8))
        return true
    }

    private fun readClipText(): String? {
        val cm = context.getSystemService(ClipboardManager::class.java) ?: return null
        val clip = cm.primaryClip ?: return null
        if (clip.itemCount <= 0) return null
        val item = clip.getItemAt(0)
        val text = item.text ?: item.coerceToText(context) ?: return null
        return text.toString()
    }

    /** Manually apply the latest Wayland clipboard text onto Android's clipboard. */
    fun applyRemoteClipboard(): Boolean {
        val remote = synchronized(lock) {
            val r = mLastRemoteClip ?: return false
            mLastSentClip = r
            r
        }
        val cm = context.getSystemService(ClipboardManager::class.java) ?: return false
        cm.setPrimaryClip(ClipData.newPlainText("wayshim", remote))
        return true
    }

    companion object {
        @JvmStatic
        fun pushWithFeedback(uiContext: Context, clipboard: Clipboard?) {
            if (clipboard != null && clipboard.forcePushClipboard()) {
                EditorialUi.showToast(uiContext, R.string.hud_clip_pushed)
            } else {
                EditorialUi.showToast(uiContext, R.string.hud_clip_empty)
            }
        }

        @JvmStatic
        fun pullWithFeedback(uiContext: Context, clipboard: Clipboard?) {
            if (clipboard != null && clipboard.applyRemoteClipboard()) {
                EditorialUi.showToast(uiContext, R.string.hud_clip_pulled)
            } else {
                EditorialUi.showToast(uiContext, R.string.hud_clip_remote_empty)
            }
        }
    }
}
