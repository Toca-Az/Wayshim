package com.wayshim.consumer.hud

import android.annotation.SuppressLint
import android.app.AlertDialog
import android.content.Context
import android.content.SharedPreferences
import android.content.res.Configuration
import android.graphics.Canvas
import android.graphics.RectF
import android.view.Gravity
import android.view.LayoutInflater
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import android.view.ViewGroup
import android.view.WindowInsets
import android.widget.Button
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.TextView
import com.wayshim.consumer.EditorialUi
import com.wayshim.consumer.R
import org.json.JSONException
import kotlin.math.abs
import kotlin.math.hypot
import kotlin.math.roundToInt

/**
 * Root Overlay View managing Execution Mode and Fullscreen HUD Editor Mode.
 * Handles separate Portrait/Landscape layouts, dynamic collision snapping, guidelines, and property inspector.
 */
@SuppressLint("ViewConstructor")
class HudOverlayView(
    context: Context,
    private val mPrefs: SharedPreferences,
    private val mHost: HudHost?
) : FrameLayout(context) {

    interface HudHost {
        fun sendKey(action: Int, evdevCode: Int) // 0=down, 1=up
        fun sendTextInput(utf8: ByteArray)
        fun sendMouseMotion(dx: Float, dy: Float)
        fun sendMouseButton(button: Int, pressed: Boolean)
        fun sendMouseScroll(axis: Int, value: Float)
        fun toggleVirtualKeyboard()
        fun openSettings()
        fun pushClipboardToRemote() {}
        fun pullClipboardFromRemote() {}
        fun onLayoutSaved()
        fun isNativeReady(): Boolean
        fun onEditModeExited()
    }

    private lateinit var mProfile: HudLayoutProfile
    private var mLayer = LAYER_HUD
    internal var mIsEditMode = false
    internal var mHasUnsavedChanges = false
    private var mHudHidden = false
    internal var mSnapEnabled = true
    internal var mLayoutSlot = 0

    private lateinit var mFloatingContainer: FrameLayout
    private var mEditor: HudEditorController? = null

    private var mRebuildPosted = false
    private var mBuiltLayout: HudLayout? = null
    private val mDeferredRebuild = Runnable {
        mRebuildPosted = false
        rebuildActiveLayout()
    }

    internal var mInsetTop = getSystemStatusBarHeight(context)
    internal var mInsetBottom = getSystemNavigationBarHeight(context)
    internal var mInsetLeft = 0
    internal var mInsetRight = 0

    private val mActionDispatcher = HudActionDispatcher()

    internal fun onToolbarLayoutModified() {
        mHasUnsavedChanges = true
        mEditor?.selectButton(null, null)
        rebuildActiveLayout()
    }

    internal fun onToolbarWidgetAdded(b: HudButton) {
        mHasUnsavedChanges = true
        rebuildActiveLayout()
        mEditor?.selectButton(b, null)
    }

    internal fun hideInspector() {
        mEditor?.mInspectorView?.visibility = GONE
    }

    internal fun onButtonPress(btn: HudButton, isDown: Boolean) {
        if (mIsEditMode && isDown) return
        when (btn.action.type) {
            HudAction.TYPE_MODIFIER -> if (isDown) {
                mActionDispatcher.dispatch(
                    this, mHost, btn.action,
                    mIsEditMode, ::toggleHudHidden, ::switchLayoutSlot
                )
            }
            HudAction.TYPE_KEY -> if (btn.action.code > 0) {
                mHost?.sendKey(if (isDown) 0 else 1, btn.action.code)
            }
            else -> if (isDown) dispatchHudAction(btn.action)
        }
    }

    internal fun onPopupTrigger(btn: HudButton) {
        if (!mIsEditMode) btn.popupAction?.let(::dispatchHudAction)
    }

    internal fun onButtonLongPress(btn: HudButton) {
        if (!mIsEditMode) btn.longPressAction?.let(::dispatchHudAction)
    }

    internal fun onPointerMove(dx: Float, dy: Float) {
        if (!mIsEditMode) mHost?.sendMouseMotion(dx, dy)
    }

    internal fun onPointerClick(button: Int) {
        if (mIsEditMode || mHost == null) return
        val code = mouseButtonCode(button)
        mHost.sendMouseButton(code, true)
        postDelayed({ mHost.sendMouseButton(code, false) }, 50)
    }

    internal fun onPointerButton(button: Int, pressed: Boolean) {
        if (!mIsEditMode) mHost?.sendMouseButton(mouseButtonCode(button), pressed)
    }

    internal fun onPointerScroll(dx: Float, dy: Float) {
        if (mIsEditMode || mHost == null) return
        if (abs(dy) > 0.01f) mHost.sendMouseScroll(0, -dy)
        if (abs(dx) > 0.01f) mHost.sendMouseScroll(1, dx)
    }

    internal fun onSuperGestureTap(btn: HudButton) {
        if (!mIsEditMode) dispatchHudAction(btn.action)
    }

    internal fun onSuperGestureSwipe(btn: HudButton, direction: Int) {
        if (mIsEditMode) return
        val action = when (direction) {
            SuperGestureButtonView.DIR_LEFT -> btn.swipeLeftAction
            SuperGestureButtonView.DIR_RIGHT -> btn.swipeRightAction
            SuperGestureButtonView.DIR_UP -> btn.swipeUpAction
            SuperGestureButtonView.DIR_DOWN -> btn.swipeDownAction
            else -> null
        }
        action?.let(::dispatchHudAction)
    }

    private val mScrollBarDispatcher = HudScrollBarView.ScrollDispatcher { dx, dy ->
        if (!mIsEditMode && mHost != null) {
            if (abs(dy) > 0.01f) mHost.sendMouseScroll(0, dy)
            if (abs(dx) > 0.01f) mHost.sendMouseScroll(1, dx)
        }
    }

    init {
        visibility = if (mPrefs.getBoolean(PREF_KEY_USE_HUD, true)) VISIBLE else GONE
        setWillNotDraw(false)
        loadProfile()
        initViews()
    }

    fun loadProfile() {
        val json = mPrefs.getString(PREF_KEY_PROFILE, null)
        mProfile = HudLayoutProfile.fromJSON(json)
        mHudHidden = mPrefs.getBoolean(PREF_KEY_HUD_HIDDEN, false)
        mLayoutSlot = mPrefs.getInt(PREF_KEY_LAYOUT_SLOT, 0).coerceIn(0, 2)
        if (::mFloatingContainer.isInitialized) {
            rebuildActiveLayout()
        }
    }

    fun saveProfile(): Boolean = try {
        mPrefs.edit().putString(PREF_KEY_PROFILE, mProfile.toJSON().toString()).apply()
        mHasUnsavedChanges = false
        mHost?.onLayoutSaved()
        EditorialUi.showToast(context, R.string.hud_overlay_saved)
        true
    } catch (_: Exception) {
        EditorialUi.showToast(context, R.string.hud_overlay_save_error)
        false
    }

    private fun toggleHudHidden() {
        mHudHidden = !mHudHidden
        mPrefs.edit().putBoolean(PREF_KEY_HUD_HIDDEN, mHudHidden).apply()
        selectButton(null, null)
        rebuildActiveLayout()
        EditorialUi.showToast(
            context,
            if (mHudHidden) R.string.hud_overlay_hidden_on else R.string.hud_overlay_hidden_off
        )
    }

    fun isEditMode(): Boolean = mIsEditMode

    fun cancelEditMode() {
        if (!mIsEditMode) return
        mHasUnsavedChanges = false
        loadProfile()
        selectButton(null, null)
        setEditMode(false)
        EditorialUi.showToast(context, R.string.hud_overlay_changes_discarded)
    }

    fun requestExit() {
        if (!mIsEditMode) return
        if (!mHasUnsavedChanges) {
            selectButton(null, null)
            setEditMode(false)
            return
        }
        mEditor?.mInspectorView?.visibility = GONE
        val dialogView = LayoutInflater.from(context).inflate(R.layout.dialog_editorial_info, null)
        dialogView.findViewById<TextView>(R.id.txt_dialog_title).setText(R.string.hud_overlay_exit_title)
        dialogView.findViewById<TextView>(R.id.txt_dialog_message).setText(R.string.hud_overlay_exit_message)

        val saveBtn = dialogView.findViewById<Button>(R.id.btn_dialog_primary)
        val discardBtn = dialogView.findViewById<Button>(R.id.btn_dialog_secondary)
        saveBtn.setText(R.string.hud_overlay_save_and_exit)
        discardBtn.visibility = VISIBLE
        discardBtn.setText(R.string.hud_overlay_discard)

        val dialog: AlertDialog = EditorialUi.showDialog(context, dialogView, 440, 0)
        dialog.setOnDismissListener {
            val ed = mEditor
            if (mIsEditMode && ed?.mSelectedButton != null) {
                ed.mInspectorView.visibility = VISIBLE
            }
        }
        saveBtn.setOnClickListener {
            dialog.dismiss()
            if (!saveProfile()) return@setOnClickListener
            mEditor?.selectButton(null, null)
            setEditMode(false)
        }
        discardBtn.setOnClickListener {
            dialog.dismiss()
            cancelEditMode()
        }
    }

    fun setEditMode(editMode: Boolean) {
        mIsEditMode = editMode
        if (editMode) {
            mHasUnsavedChanges = false
            visibility = VISIBLE
            val ed = mEditor ?: HudEditorController(this).also { mEditor = it }
            ed.attachViews()
            ed.mTopToolbar.visibility = VISIBLE
        } else {
            mEditor?.detachViews()
            mEditor = null
            mHost?.onEditModeExited()
        }
        if (editMode && !mProfile.firstTimeNoticeShown) {
            HudDraftingRenderer.showFirstTimeNoticeDialog(context) {
                mProfile.firstTimeNoticeShown = true
                saveProfile()
            }
        }
        rebuildActiveLayout()
        invalidate()
    }

    fun setLayer(layer: Int) {
        if (mLayer == layer) return
        mLayer = layer
        mEditor?.selectButton(null, null)
        rebuildActiveLayout()
        invalidate()
    }

    private fun isKeyboardLayer(): Boolean = mLayer == LAYER_KEYBOARD

    fun getActiveLayout(): HudLayout {
        val wantLandscape = resources.configuration.orientation == Configuration.ORIENTATION_LANDSCAPE
        return mProfile.getLayout(mLayoutSlot, wantLandscape, isKeyboardLayer())
    }

    internal fun switchLayoutSlot(slot: Int) {
        if (slot !in 0..2 || slot == mLayoutSlot) return
        reset()
        mEditor?.selectButton(null, null)
        mLayoutSlot = slot
        mPrefs.edit().putInt(PREF_KEY_LAYOUT_SLOT, slot).apply()
        rebuildActiveLayout()
        invalidate()
    }

    fun applySystemInsets(insets: WindowInsets?) {
        if (insets == null) return
        val statusCutout = insets.getInsetsIgnoringVisibility(
            WindowInsets.Type.statusBars() or WindowInsets.Type.displayCutout()
        )
        val nav = insets.getInsetsIgnoringVisibility(WindowInsets.Type.navigationBars())
        val cutoutTop = insets.displayCutout?.safeInsetTop ?: 0

        mInsetTop = maxOf(getSystemStatusBarHeight(context), statusCutout.top, cutoutTop)
        mInsetLeft = statusCutout.left
        mInsetRight = statusCutout.right
        mInsetBottom = maxOf(getSystemNavigationBarHeight(context), nav.bottom)
        mEditor?.updateToolbarMargins()
        invalidate()
    }

    override fun onApplyWindowInsets(insets: WindowInsets): WindowInsets {
        applySystemInsets(insets)
        return super.onApplyWindowInsets(insets)
    }

    private fun initViews() {
        removeAllViews()
        clipChildren = false
        clipToPadding = false

        mFloatingContainer = FrameLayout(context).apply {
            clipChildren = false
            clipToPadding = false
        }
        addView(mFloatingContainer, LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))

        rebuildActiveLayout()
    }

    internal fun onInspectorModelChanged() {
        mHasUnsavedChanges = true
        rebuildActiveLayout()
    }

    internal fun onInspectorDeleteRequested(button: HudButton) {
        mHasUnsavedChanges = true
        getActiveLayout().floatingButtons.remove(button)
        mEditor?.selectButton(null, null)
        rebuildActiveLayout()
    }

    internal fun onInspectorDuplicateRequested(button: HudButton) {
        mHasUnsavedChanges = true
        getActiveLayout().floatingButtons.add(button.duplicate())
        rebuildActiveLayout()
    }

    internal fun onInspectorPickActionRequested(button: HudButton, targetSlot: Int) {
        mEditor?.onPickActionRequested(button, targetSlot)
    }

    internal fun selectButton(b: HudButton?, v: View?) {
        mEditor?.selectButton(b, v)
    }

    internal fun cancelInspectorChanges() {
        mEditor?.cancelInspectorChanges()
    }

    fun updateToolbarButtonIcon(buttonView: View?, newIconId: String, contentDescription: String) {
        HudToolbarController.updateToolbarButtonIcon(buttonView, newIconId, contentDescription)
    }

    fun addToolbarButton(label: CharSequence, iconId: String?, onClick: Runnable?): View? =
        mEditor?.addToolbarButton(label, iconId, onClick)

    fun isControlAt(x: Float, y: Float): Boolean =
        visibility == VISIBLE && findControlAt(this, x, y) != null

    private fun findControlAt(parent: ViewGroup, x: Float, y: Float): View? {
        for (i in parent.childCount - 1 downTo 0) {
            val child = parent.getChildAt(i)
            if (child.visibility != VISIBLE) continue
            val lx = x - child.x
            val ly = y - child.y
            if (lx < 0f || ly < 0f || lx >= child.width || ly >= child.height) continue
            if (child is ViewGroup) {
                val inner = findControlAt(child, lx, ly)
                if (inner != null) return inner
                continue
            }
            return child
        }
        return null
    }

    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        if (!mIsEditMode) scheduleRebuild()
        post {
            mEditor?.onConfigurationChanged()
        }
    }

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        super.onSizeChanged(w, h, oldw, oldh)
        if (w <= 0 || h <= 0 || (w == oldw && h == oldh)) return
        if (getActiveLayout() !== mBuiltLayout) {
            scheduleRebuild()
        } else {
            repositionExistingChildren()
        }
        invalidate()
    }

    private fun repositionExistingChildren() {
        val layout = mBuiltLayout ?: return
        val pw = width
        val ph = height
        if (pw <= 0 || ph <= 0) return
        val count = minOf(mFloatingContainer.childCount, layout.floatingButtons.size)
        val density = resources.displayMetrics.density
        for (i in 0 until count) {
            val child = mFloatingContainer.getChildAt(i) ?: continue
            val model = layout.floatingButtons[i]
            val w = (model.widthDp * density).roundToInt()
            val h = (model.heightDp * density).roundToInt()
            val lp = child.layoutParams
            if (lp != null && (lp.width != w || lp.height != h)) {
                lp.width = w
                lp.height = h
                child.layoutParams = lp
            }
            child.x = model.posXPercent * pw - w * 0.5f
            child.y = model.posYPercent * ph - h * 0.5f
        }
    }

    private fun scheduleRebuild() {
        if (mRebuildPosted) return
        mRebuildPosted = true
        postOnAnimation(mDeferredRebuild)
    }

    @SuppressLint("ClickableViewAccessibility")
    override fun onTouchEvent(event: MotionEvent): Boolean {
        val ed = mEditor
        if (!mIsEditMode || ed == null) return super.onTouchEvent(event)
        return ed.onTouchEvent(event)
    }

    fun reset() {
        mActionDispatcher.reset(mHost)
    }

    fun rebuildActiveLayout() {
        if (!::mFloatingContainer.isInitialized) return
        if (isInLayout) {
            scheduleRebuild()
            return
        }
        mFloatingContainer.removeAllViews()
        val layout = getActiveLayout()
        if (mHudHidden && !mIsEditMode && !isKeyboardLayer()) {
            val hasRestore = layout.floatingButtons.any { it.canToggleHudVisibility() }
            if (!hasRestore) {
                mHudHidden = false
                mPrefs.edit().putBoolean(PREF_KEY_HUD_HIDDEN, false).apply()
            }
        }
        mBuiltLayout = layout
        mRebuildPosted = false
        removeCallbacks(mDeferredRebuild)

        for (b in layout.floatingButtons) {
            val widgetView: View = when (b.widgetType) {
                HudButton.WIDGET_TRACKPOINT -> TrackpointNubView(context, b, this).apply {
                    setInEditMode(mIsEditMode)
                }
                HudButton.WIDGET_SUPER_GESTURE -> SuperGestureButtonView(context, b, this).apply {
                    setInEditMode(mIsEditMode)
                }
                HudButton.WIDGET_TOUCHPAD -> HudTouchpadView(context, b, this).apply {
                    setInEditMode(mIsEditMode)
                }
                HudButton.WIDGET_SCROLLBAR -> HudScrollBarView(context, b, mScrollBarDispatcher).apply {
                    setInEditMode(mIsEditMode)
                }
                HudButton.WIDGET_DPAD -> {
                    val input = HudDpadInput { keyAction, code -> mHost?.sendKey(keyAction, code) }
                    HudDpadView(context, b, HudDpadView.DpadDispatcher { direction, pressed ->
                        if (mIsEditMode && pressed) return@DpadDispatcher
                        val slot = when (direction) {
                            HudDpadView.DIR_UP -> 4
                            HudDpadView.DIR_DOWN -> 5
                            HudDpadView.DIR_LEFT -> 2
                            HudDpadView.DIR_RIGHT -> 3
                            else -> return@DpadDispatcher
                        }
                        val action = b.directionalAction(slot)
                        input.update(direction, action, pressed)
                        if (pressed && action != null && !HudDpadInput.isHeldAction(action)) {
                            dispatchHudAction(action)
                        }
                    }).apply { setInEditMode(mIsEditMode) }
                }
                HudButton.WIDGET_GROUP -> HudGroupView(context, b, this).apply {
                    setInEditMode(mIsEditMode)
                }
                else -> HudFreeformButtonView(context, b, this).apply {
                    setInEditMode(mIsEditMode)
                }
            }

            val ed = mEditor
            if (ed != null && b === ed.mSelectedButton) ed.mSelectedView = widgetView
            if (mHudHidden && !mIsEditMode && !isKeyboardLayer()) {
                if (b.canToggleHudVisibility()) widgetView.alpha = 0.6f
                else widgetView.visibility = GONE
            }
            attachTouchAndLayout(widgetView, b)
            mFloatingContainer.addView(widgetView)
        }
        invalidate()
    }

    private fun attachTouchAndLayout(view: View, model: HudButton) {
        val density = resources.displayMetrics.density
        val w = (model.widthDp * density).roundToInt()
        val h = (model.heightDp * density).roundToInt()

        view.layoutParams = LayoutParams(w, h)
        val curPw = width
        val curPh = height
        val isLandscape = resources.configuration.orientation == Configuration.ORIENTATION_LANDSCAPE
        val dimensionsMatchOrientation = (isLandscape && curPw >= curPh) || (!isLandscape && curPw <= curPh)

        if (curPw > 0 && curPh > 0 && dimensionsMatchOrientation) {
            view.x = model.posXPercent * curPw - w * 0.5f
            view.y = model.posYPercent * curPh - h * 0.5f
        } else {
            post {
                if (width > 0 && height > 0) {
                    view.x = model.posXPercent * width - w * 0.5f
                    view.y = model.posYPercent * height - h * 0.5f
                }
            }
        }

        if (mIsEditMode) {
            mEditor?.attachDragListener(view, model, mFloatingContainer)
        }
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        if (mIsEditMode) {
            mEditor?.onDraw(canvas)
        }
    }

    private fun dispatchHudAction(action: HudAction) {
        mActionDispatcher.dispatch(this, mHost, action, mIsEditMode, ::toggleHudHidden, ::switchLayoutSlot)
    }

    private fun dp(valDp: Int): Int = EditorialUi.dp(context, valDp.toFloat())

    companion object {
        private const val PREF_KEY_PROFILE = "hud_layout_profile_v2"
        private const val PREF_KEY_USE_HUD = "use_hud_overlay"
        private const val PREF_KEY_HUD_HIDDEN = "hud_hidden_mode"
        private const val PREF_KEY_LAYOUT_SLOT = "hud_layout_slot"

        const val LAYER_HUD = 0
        const val LAYER_KEYBOARD = 1

        private fun mouseButtonCode(button: Int): Int = when (button) {
            2 -> 0x111
            3 -> 0x112
            else -> 0x110
        }

        fun getSystemStatusBarHeight(ctx: Context): Int {
            val resId = ctx.resources.getIdentifier("status_bar_height", "dimen", "android")
            val res = if (resId > 0) ctx.resources.getDimensionPixelSize(resId) else 0
            return maxOf(res, (34 * ctx.resources.displayMetrics.density).roundToInt())
        }

        fun getSystemNavigationBarHeight(ctx: Context): Int {
            val resId = ctx.resources.getIdentifier("navigation_bar_height", "dimen", "android")
            val res = if (resId > 0) ctx.resources.getDimensionPixelSize(resId) else 0
            return maxOf(res, (20 * ctx.resources.displayMetrics.density).roundToInt())
        }
    }
}
