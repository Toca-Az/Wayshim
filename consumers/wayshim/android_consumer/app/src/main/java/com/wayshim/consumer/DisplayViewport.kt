package com.wayshim.consumer

import android.app.Activity
import android.view.Gravity
import android.view.PointerIcon
import android.view.SurfaceView
import android.view.WindowInsets
import android.view.WindowInsetsController
import android.view.WindowManager
import android.widget.FrameLayout

/**
 * Single owner of the display SurfaceView geometry, aspect-ratio letterboxing,
 * and view-to-desktop coordinate conversion.
 */
class DisplayViewport {
    var surfaceView: SurfaceView? = null
        private set
    var root: FrameLayout? = null
        private set

    var isSurfaceReady: Boolean = false
    var viewWidth: Int = 0
        private set
    var viewHeight: Int = 0
        private set
    var customWidth: Int = 0
        private set
    var customHeight: Int = 0
        private set
    var isAutoStretch: Boolean = true
        private set

    var surfaceOffsetX: Float = 0f
        private set
    var surfaceOffsetY: Float = 0f
        private set
    var surfaceScale: Float = 1f
        private set

    fun attach(root: FrameLayout?, surfaceView: SurfaceView?) {
        this.root = root
        this.surfaceView = surfaceView
    }

    fun setViewSize(width: Int, height: Int) {
        viewWidth = width
        viewHeight = height
    }

    fun updateDisplayConfig(customWidth: Int, customHeight: Int, autoStretch: Boolean) {
        this.customWidth = customWidth
        this.customHeight = customHeight
        this.isAutoStretch = autoStretch
    }

    fun pointerViewWidth(): Int {
        if (viewWidth > 0) return viewWidth
        val sv = surfaceView
        if (sv != null && sv.width > 0) return sv.width
        return root?.width ?: 0
    }

    fun pointerViewHeight(): Int {
        if (viewHeight > 0) return viewHeight
        val sv = surfaceView
        if (sv != null && sv.height > 0) return sv.height
        return root?.height ?: 0
    }

    fun pointerOriginX(): Float = if (isAutoStretch) 0f else surfaceOffsetX

    fun pointerOriginY(): Float = if (isAutoStretch) 0f else surfaceOffsetY

    fun pointerScaleX(): Float {
        val vw = pointerViewWidth()
        return if (customWidth > 0 && vw > 0) customWidth.toFloat() / vw else 1.0f
    }

    fun pointerScaleY(): Float {
        val vh = pointerViewHeight()
        return if (customHeight > 0 && vh > 0) customHeight.toFloat() / vh else 1.0f
    }

    fun nativeScaleX(): Float {
        if (!isAutoStretch) return 1.0f / surfaceScale
        return if (customWidth > 0 && viewWidth > 0) customWidth.toFloat() / viewWidth else 1.0f
    }

    fun nativeScaleY(): Float {
        if (!isAutoStretch) return 1.0f / surfaceScale
        return if (customHeight > 0 && viewHeight > 0) customHeight.toFloat() / viewHeight else 1.0f
    }

    fun convertToNativeCoords(x: Float, y: Float): FloatArray {
        val r = root
        if (!isAutoStretch && customWidth > 0 && surfaceScale == 1f &&
            r != null && r.width > 0 && r.width != customWidth
        ) {
            relayout()
        }
        val sx = nativeScaleX()
        val sy = nativeScaleY()
        return if (isAutoStretch) {
            floatArrayOf(x * sx, y * sy)
        } else {
            floatArrayOf((x - surfaceOffsetX) * sx, (y - surfaceOffsetY) * sy)
        }
    }

    fun relayout() {
        val sv = surfaceView ?: return
        val lp = sv.layoutParams as? FrameLayout.LayoutParams ?: return
        if (isAutoStretch) {
            resetSurfaceLayout(sv, lp)
        } else {
            adjustSurfaceViewLayout(sv, lp)
        }
    }

    private fun resetSurfaceLayout(sv: SurfaceView, lp: FrameLayout.LayoutParams) {
        val changed = lp.width != FrameLayout.LayoutParams.MATCH_PARENT ||
            lp.height != FrameLayout.LayoutParams.MATCH_PARENT ||
            lp.gravity != Gravity.NO_GRAVITY ||
            lp.leftMargin != 0 ||
            lp.topMargin != 0 ||
            lp.bottomMargin != 0
        lp.width = FrameLayout.LayoutParams.MATCH_PARENT
        lp.height = FrameLayout.LayoutParams.MATCH_PARENT
        lp.gravity = Gravity.NO_GRAVITY
        lp.leftMargin = 0
        lp.topMargin = 0
        lp.bottomMargin = 0
        surfaceOffsetX = 0f
        surfaceOffsetY = 0f
        surfaceScale = 1f
        if (changed) sv.layoutParams = lp
    }

    private fun adjustSurfaceViewLayout(sv: SurfaceView, lp: FrameLayout.LayoutParams) {
        val r = root
        if (customWidth <= 0 || customHeight <= 0 || r == null) {
            resetSurfaceLayout(sv, lp)
            return
        }
        val parentW = r.width
        val parentH = r.height
        if (parentW <= 0 || parentH <= 0) {
            r.post { relayout() }
            return
        }
        val availH = maxOf(1, parentH)
        val customRatio = customWidth.toFloat() / customHeight
        val screenRatio = parentW.toFloat() / availH

        val surfaceW: Int
        val surfaceH: Int
        if (customRatio > screenRatio) {
            surfaceW = parentW
            surfaceH = maxOf(1, (parentW / customRatio).toInt())
        } else {
            surfaceH = availH
            surfaceW = maxOf(1, (availH * customRatio).toInt())
        }

        val changed = lp.width != surfaceW ||
            lp.height != surfaceH ||
            lp.gravity != Gravity.CENTER ||
            lp.leftMargin != 0 ||
            lp.topMargin != 0 ||
            lp.bottomMargin != 0
        lp.width = surfaceW
        lp.height = surfaceH
        lp.gravity = Gravity.CENTER
        lp.leftMargin = 0
        lp.topMargin = 0
        lp.bottomMargin = 0
        if (changed) sv.layoutParams = lp

        surfaceOffsetX = (parentW - surfaceW) / 2f
        surfaceOffsetY = (availH - surfaceH) / 2f
        surfaceScale = surfaceW.toFloat() / customWidth
    }

    companion object {
        @JvmStatic
        fun setupFullscreen(act: Activity) {
            act.window.insetsController?.let { ctrl ->
                ctrl.hide(WindowInsets.Type.statusBars() or WindowInsets.Type.navigationBars())
                ctrl.systemBarsBehavior =
                    WindowInsetsController.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
            }
            act.window.attributes.layoutInDisplayCutoutMode =
                WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_ALWAYS
        }

        @JvmStatic
        fun setupCursorHiding(act: Activity, surfaceView: SurfaceView?) {
            surfaceView?.pointerIcon = PointerIcon.getSystemIcon(act, PointerIcon.TYPE_NULL)
        }
    }
}
