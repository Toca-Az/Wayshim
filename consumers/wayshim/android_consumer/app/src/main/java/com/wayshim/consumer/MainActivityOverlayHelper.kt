package com.wayshim.consumer

import android.app.Activity
import android.content.Intent
import android.os.Handler
import android.util.Log
import android.view.Gravity
import android.view.LayoutInflater
import android.view.MotionEvent
import android.view.SurfaceView
import android.view.View
import android.view.ViewGroup
import android.view.inputmethod.InputMethodManager
import android.widget.Button
import android.widget.FrameLayout
import android.widget.TextView
import com.wayshim.consumer.hud.HudOverlayView
import java.nio.charset.StandardCharsets

/**
 * Root view, SurfaceView container, HUD overlay, virtual keyboard, layout/insets
 * callbacks, display error dialog, and background-whitelist helper for [MainActivity].
 */
internal class MainActivityOverlayHelper(private val host: Host) {

    interface Host {
        fun getActivity(): Activity
        fun getNative(): Native?
        fun getClipboard(): Clipboard?
        fun getSettingsStore(): AppSettingsStore
        fun getSessionController(): DisplaySessionController?
        fun getInputBridge(): InputBridgeController
        fun getPointerController(): CapturedPointerController
        fun getKeyDispatcher(): KeyInputDispatcher
        fun getViewport(): DisplayViewport
        fun relayout()
        fun onActivityTouchEvent(event: MotionEvent): Boolean
        fun onActivityGenericMotionEvent(event: MotionEvent): Boolean
        fun stopDisplaySession()
    }

    private var mRoot: FrameLayout? = null
    private var mSurfaceView: SurfaceView? = null
    private var mHudOverlay: HudOverlayView? = null
    private var mVirtualKeyboardView: VirtualKeyboardView? = null
    private var mDensity = 1f

    fun getRoot(): FrameLayout? = mRoot
    fun getSurfaceView(): SurfaceView? = mSurfaceView
    val hudOverlay: HudOverlayView? get() = mHudOverlay

    fun buildContentView() {
        val act = host.getActivity()
        val sv = SurfaceView(act).apply {
            isFocusable = true
            isFocusableInTouchMode = true
        }
        mSurfaceView = sv

        val root = object : FrameLayout(act) {
            private inline fun dispatchWithoutTabletPointers(
                event: MotionEvent,
                superDispatch: (MotionEvent) -> Boolean,
                fallback: (MotionEvent) -> Boolean
            ): Boolean {
                if (!TabletBridge.containsTabletPointer(event)) {
                    return superDispatch(event)
                }
                host.getInputBridge().tabletBridge.handleTabletMotionEvent(event)
                val fingers = TabletBridge.filterTabletPointers(event, false) ?: return true
                return try {
                    if (!superDispatch(fingers)) fallback(fingers)
                    true
                } finally {
                    fingers.recycle()
                }
            }

            override fun dispatchTouchEvent(event: MotionEvent): Boolean =
                dispatchWithoutTabletPointers(
                    event,
                    { super.dispatchTouchEvent(it) },
                    { host.onActivityTouchEvent(it) }
                )

            override fun dispatchGenericMotionEvent(event: MotionEvent): Boolean =
                dispatchWithoutTabletPointers(
                    event,
                    { super.dispatchGenericMotionEvent(it) },
                    { host.onActivityGenericMotionEvent(it) }
                )

            override fun dispatchCapturedPointerEvent(event: MotionEvent): Boolean {
                if (host.getPointerController().handleCapturedPointerEvent(event)) return true
                return super.dispatchCapturedPointerEvent(event)
            }

            override fun dispatchPointerCaptureChanged(hasCapture: Boolean) {
                super.dispatchPointerCaptureChanged(hasCapture)
                host.getInputBridge().onPointerCaptureChanged(hasCapture)
            }
        }

        root.addView(
            sv,
            FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT,
                FrameLayout.LayoutParams.MATCH_PARENT
            )
        )

        mRoot = root
        mDensity = act.resources.displayMetrics.density
        host.getViewport().attach(root, sv)

        attachHudOverlay(act, root)
        attachVirtualKeyboard(act, root)

        root.addOnLayoutChangeListener { v, left, top, right, bottom, oldLeft, oldTop, oldRight, oldBottom ->
            val newW = right - left
            val newH = bottom - top
            val oldW = oldRight - oldLeft
            val oldH = oldBottom - oldTop
            Log.d("VirtualKeyboard", "root layout changed: ${newW}x$newH (was ${oldW}x$oldH)")
            if (newW != oldW || newH != oldH) {
                host.relayout()
                val sessionController = host.getSessionController()
                if (host.getViewport().isSurfaceReady && host.getNative() != null && sessionController != null) {
                    v.post { sessionController.syncScreenSizeToSurface() }
                }
                if (mVirtualKeyboardView?.visibility == View.VISIBLE) {
                    positionVirtualKeyboard()
                }
            }
        }

        act.setContentView(root)
        sv.requestFocus()

        root.setOnApplyWindowInsetsListener { v, insets ->
            mHudOverlay?.applySystemInsets(insets)
            host.relayout()
            v.onApplyWindowInsets(insets)
        }
    }

    private fun attachHudOverlay(act: Activity, root: FrameLayout) {
        val hudPrefs = host.getSettingsStore().raw()
        val overlay = HudOverlayView(act, hudPrefs, object : HudOverlayView.HudHost {
            override fun sendKey(action: Int, evdevCode: Int) {
                host.getNative()?.sendKey(action, evdevCode)
            }
            override fun sendTextInput(utf8: ByteArray) {
                host.getNative()?.sendTextInput(utf8)
            }
            override fun sendMouseMotion(dx: Float, dy: Float) {
                host.getPointerController().sendCapturedTouchpadMotion(dx, dy)
            }
            override fun sendMouseButton(button: Int, pressed: Boolean) {
                host.getNative()?.sendMouseButton(button, pressed)
            }
            override fun sendMouseScroll(axis: Int, value: Float) {
                host.getNative()?.sendMouseScroll(axis, value)
            }
            override fun toggleVirtualKeyboard() {
                this@MainActivityOverlayHelper.toggleVirtualKeyboard()
            }
            override fun openSettings() {
                act.startActivity(Intent(act, SettingsActivity::class.java))
            }
            override fun pushClipboardToRemote() {
                host.getKeyDispatcher().pushClipboardToRemote()
            }
            override fun pullClipboardFromRemote() {
                host.getKeyDispatcher().pullClipboardFromRemote()
            }
            override fun onLayoutSaved() {
                if (mRoot != null) host.relayout()
            }
            override fun isNativeReady(): Boolean =
                host.getNative() != null && host.getViewport().isSurfaceReady
            override fun onEditModeExited() = Unit
        })
        mHudOverlay = overlay
        root.addView(
            overlay,
            FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT,
                FrameLayout.LayoutParams.MATCH_PARENT
            )
        )
        overlay.post { overlay.rebuildActiveLayout() }
    }

    private fun attachVirtualKeyboard(act: Activity, root: FrameLayout) {
        val vk = VirtualKeyboardView(act).apply {
            visibility = View.GONE
            setOnDismissListener { applyHudVisibility() }
            setOnKeyEventListener(object : VirtualKeyboardView.OnKeyEventListener {
                override fun onKeyDown(scanCode: Int) {
                    host.getNative()?.sendKey(0, scanCode)
                }
                override fun onKeyUp(scanCode: Int) {
                    host.getNative()?.sendKey(1, scanCode)
                }
                override fun onTextInput(text: String) {
                    if (text.isNotEmpty()) {
                        host.getNative()?.sendTextInput(text.toByteArray(StandardCharsets.UTF_8))
                    }
                }
                override fun onScroll(dy: Float) {
                    host.getNative()?.sendMouseScroll(0, -dy * 0.5f)
                }
                override fun onClipboardPush() {
                    Clipboard.pushWithFeedback(act, host.getClipboard())
                }
                override fun onClipboardPull() {
                    Clipboard.pullWithFeedback(act, host.getClipboard())
                }
            })
        }
        mVirtualKeyboardView = vk
        root.addView(
            vk,
            FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.WRAP_CONTENT,
                FrameLayout.LayoutParams.WRAP_CONTENT,
                Gravity.NO_GRAVITY
            )
        )
    }

    fun positionVirtualKeyboard() {
        val vk = mVirtualKeyboardView ?: return
        val root = mRoot ?: return
        if (!vk.applyContainerLayoutParams()) {
            if (!vk.isSplitArcMode && vk.visibility == View.VISIBLE) {
                vk.post { positionVirtualKeyboard() }
            }
            return
        }
        val w = vk.measuredWidth
        val h = vk.measuredHeight
        val parentW = root.width
        val parentH = root.height
        if (w <= 0 || h <= 0 || parentW <= 0 || parentH <= 0) {
            if (vk.visibility == View.VISIBLE) {
                vk.post { positionVirtualKeyboard() }
            }
            return
        }
        vk.translationX = ((parentW - w) / 2f).coerceIn(0f, (parentW - w).toFloat())
        vk.translationY = (parentH - h - Math.round(50 * mDensity)).toFloat()
            .coerceIn(0f, (parentH - h).toFloat())
    }

    fun refreshHudOverlay() {
        val hud = mHudOverlay ?: return
        hud.loadProfile()
        hud.rebuildActiveLayout()
        applyHudVisibility()
    }

    fun applyHudVisibility() {
        val hud = mHudOverlay ?: return
        val keyboardUp = mVirtualKeyboardView?.visibility == View.VISIBLE
        val wantHud = host.getSettingsStore().isUseHudOverlay()
        hud.setLayer(if (keyboardUp) HudOverlayView.LAYER_KEYBOARD else HudOverlayView.LAYER_HUD)
        hud.visibility = if (wantHud) View.VISIBLE else View.GONE
    }

    fun toggleVirtualKeyboard() {
        val vk = mVirtualKeyboardView ?: return
        if (vk.visibility == View.VISIBLE) {
            vk.hideWithAnimation(null)
            return
        }
        vk.updateScreenSize()
        vk.bringToFront()
        positionVirtualKeyboard()
        vk.showWithAnimation()
        applyHudVisibility()

        val act = host.getActivity()
        val imm = act.getSystemService(InputMethodManager::class.java)
        val focus = act.currentFocus
        if (imm != null && focus != null) {
            imm.hideSoftInputFromWindow(focus.windowToken, 0)
        }
    }

    fun isOverlayControlAt(x: Float, y: Float): Boolean {
        if (mHudOverlay?.isControlAt(x, y) == true) return true
        val kb = mVirtualKeyboardView ?: return false
        return kb.visibility == View.VISIBLE &&
            x >= kb.x && y >= kb.y && x < kb.x + kb.width && y < kb.y + kb.height
    }

    fun exportHudRectsFlat(): FloatArray {
        val rects = ArrayList<Float>()
        mHudOverlay?.let { hud ->
            if (hud.visibility == View.VISIBLE) {
                collectViewGroupRects(hud, hud.x, hud.y, rects)
            }
        }
        mVirtualKeyboardView?.let { kb ->
            if (kb.visibility == View.VISIBLE && kb.width > 0 && kb.height > 0 &&
                (rects.size / 4) < MAX_HUD_RECTS
            ) {
                val left = kb.x
                val top = kb.y
                rects.add(left)
                rects.add(top)
                rects.add(left + kb.width)
                rects.add(top + kb.height)
            }
        }
        return rects.toFloatArray()
    }

    fun onResumeVirtualKeyboard() {
        val vk = mVirtualKeyboardView ?: return
        vk.refreshKeyboardPreferences()
        if (vk.visibility == View.VISIBLE) {
            vk.post { positionVirtualKeyboard() }
        }
    }

    fun handleConfigurationChanged() {
        val root = mRoot
        val sessionController = host.getSessionController()
        if (root != null) {
            root.post {
                root.rootWindowInsets?.let { insets -> mHudOverlay?.applySystemInsets(insets) }
                host.relayout()
                host.getInputBridge().updateTouchpadBounds(null)
                mHudOverlay?.rebuildActiveLayout()
                mVirtualKeyboardView?.let { vk ->
                    vk.updateScreenSize()
                    if (vk.visibility == View.VISIBLE) positionVirtualKeyboard()
                }
            }
            if (sessionController != null) {
                root.postDelayed({ sessionController.syncScreenSizeToSurface() }, 400L)
            }
        } else {
            host.relayout()
        }
    }

    fun handleMultiWindowModeChanged() {
        val root = mRoot
        val sessionController = host.getSessionController()
        if (root != null) {
            root.post {
                root.rootWindowInsets?.let { insets -> mHudOverlay?.applySystemInsets(insets) }
                host.relayout()
            }
            if (sessionController != null) {
                root.postDelayed({ sessionController.syncScreenSizeToSurface() }, 200L)
            }
        } else {
            host.relayout()
        }
    }

    fun showDisplayErrorDialog(error: Int) {
        val act = host.getActivity()
        Log.e(TAG, "HDR display connection rejected: $error")
        host.stopDisplaySession()
        val dialogView = LayoutInflater.from(act).inflate(R.layout.dialog_editorial_info, null)
        dialogView.findViewById<TextView>(R.id.txt_dialog_title).setText(R.string.hdr_error_title)
        dialogView.findViewById<TextView>(R.id.txt_dialog_message).setText(
            if (error == 1) R.string.hdr_error_unsupported else R.string.hdr_error_surface
        )
        val ok = dialogView.findViewById<Button>(R.id.btn_dialog_primary).apply {
            setText(android.R.string.ok)
        }
        val dialog = EditorialUi.showDialog(act, dialogView, 440, 0)
        dialog.setCancelable(false)
        ok.setOnClickListener {
            dialog.dismiss()
            act.finish()
        }
    }

    fun ensureBackgroundWhitelistAndGuide(lifecycleHandler: Handler) {
        val act = host.getActivity()
        val pkg = act.packageName
        Thread({
            val quotedPkg = SuCommand.shellQuote(pkg)
            val cmd = "dumpsys deviceidle whitelist +$quotedPkg" +
                "; cmd appops set $quotedPkg RUN_ANY_IN_BACKGROUND allow" +
                "; cmd appops set $quotedPkg RUN_IN_BACKGROUND allow"
            val res = SuCommand.SuRunner().run(cmd, 4000L)
            if (res.unavailable || res.timedOut || res.exitCode != 0) {
                Log.w(TAG, "su background whitelist failed: exit=${res.exitCode} unavail=${res.unavailable} err=${res.stderr}")
            } else {
                Log.i(TAG, "su background whitelist applied for $pkg")
            }
            lifecycleHandler.post { maybeShowKeepaliveGuide() }
        }, "wayshim-su-whitelist").apply {
            isDaemon = true
            start()
        }
    }

    private fun maybeShowKeepaliveGuide() {
        val act = host.getActivity()
        if (act.isFinishing || act.isDestroyed) return
        val settingsStore = host.getSettingsStore()
        if (settingsStore.isKeepaliveGuideShown()) return
        SettingsActivity.showKeepaliveGuideDialog(act) {
            settingsStore.setKeepaliveGuideShown(true)
        }
    }

    companion object {
        private const val TAG = "Wayshim"
        const val MAX_HUD_RECTS = 64

        private fun collectViewGroupRects(
            parent: ViewGroup,
            offsetX: Float,
            offsetY: Float,
            out: ArrayList<Float>
        ) {
            for (i in 0 until parent.childCount) {
                if ((out.size / 4) >= MAX_HUD_RECTS) return
                val child = parent.getChildAt(i)
                if (child.visibility != View.VISIBLE || child.width <= 0 || child.height <= 0) continue
                val left = offsetX + child.x
                val top = offsetY + child.y
                if (child is ViewGroup) {
                    collectViewGroupRects(child, left, top, out)
                } else {
                    out.add(left)
                    out.add(top)
                    out.add(left + child.width)
                    out.add(top + child.height)
                }
            }
        }
    }
}
