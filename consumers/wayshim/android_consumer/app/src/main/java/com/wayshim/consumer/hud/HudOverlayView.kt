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
    private var mIsEditMode = false
    private var mHasUnsavedChanges = false
    private var mHudHidden = false
    private var mSelectedButton: HudButton? = null
    private var mSelectedView: View? = null
    private var mDropTargetGroup: HudGroupView? = null

    private val mSnapEngine = SnapGeometryEngine(resources.displayMetrics.density)
    private var mSnapEnabled = true
    private var mLayoutSlot = 0
    private val mDraftingRenderer = HudDraftingRenderer(context, resources.displayMetrics.density)
    private val mActiveVerticalGuides = ArrayList<Float>()
    private val mActiveHorizontalGuides = ArrayList<Float>()
    private val mEmptyGuides = emptyList<Float>()
    private var mWasSnapped = false

    private lateinit var mFloatingContainer: FrameLayout
    private lateinit var mTopToolbar: LinearLayout
    private lateinit var mInspectorView: HudPropertyInspectorView
    private var mInspectorSessionButton: HudButton? = null
    private var mInspectorOriginalButton: HudButton? = null
    private var mInspectorSessionLayout: HudLayout? = null
    private val mInspectorDetachedChildren = ArrayList<HudButton>()
    private val mInspectorMovedButtons = ArrayList<HudButton>()
    private val mInspectorMovedIndices = ArrayList<Int>()
    private val mInspectorInitialFloatingIds = HashSet<String>()

    private var mRebuildPosted = false
    private var mBuiltLayout: HudLayout? = null
    private val mDeferredRebuild = Runnable {
        mRebuildPosted = false
        rebuildActiveLayout()
    }

    private var mInsetTop = getSystemStatusBarHeight(context)
    private var mInsetBottom = getSystemNavigationBarHeight(context)
    private var mInsetLeft = 0
    private var mInsetRight = 0

    private var mTouchDownX = 0f
    private var mTouchDownY = 0f
    private var mInitialBtnLeft = 0f
    private var mInitialBtnTop = 0f

    private var mResizeMode = 0 // 0=none, 1=top-left, 2=bottom-right
    private var mResizeStartX = 0f
    private var mResizeStartY = 0f
    private var mInitialWidthDp = 0
    private var mInitialHeightDp = 0
    private var mInitialPosX = 0f
    private var mInitialPosY = 0f
    private var mTouchDownRawX = 0f
    private var mTouchDownRawY = 0f

    private val mActionDispatcher = HudActionDispatcher()
    private val mToolbarController = HudToolbarController(object : HudToolbarController.Host {
        override fun getContext(): Context = this@HudOverlayView.context
        override fun getActiveLayout(): HudLayout = this@HudOverlayView.getActiveLayout()
        override fun getLayoutSlot(): Int = mLayoutSlot
        override fun isEditMode(): Boolean = mIsEditMode
        override fun isSnapEnabled(): Boolean = mSnapEnabled
        override fun setSnapEnabled(enabled: Boolean) { mSnapEnabled = enabled }
        override fun saveProfile() { this@HudOverlayView.saveProfile() }
        override fun requestExit() { this@HudOverlayView.requestExit() }
        override fun switchLayoutSlot(slot: Int) { this@HudOverlayView.switchLayoutSlot(slot) }
        override fun onLayoutModified(clearSelection: Boolean) {
            mHasUnsavedChanges = true
            if (clearSelection) selectButton(null, null)
            rebuildActiveLayout()
        }
        override fun onWidgetAdded(b: HudButton) {
            mHasUnsavedChanges = true
            rebuildActiveLayout()
            selectButton(b, null)
        }
        override fun hideInspector() {
            mInspectorView.visibility = GONE
        }
    })

    private val mKeyButtonListener = object : HudFreeformButtonView.ButtonActionListener {
        override fun onButtonPress(btn: HudButton, isDown: Boolean) {
            if (mIsEditMode && isDown) return
            when (btn.action.type) {
                HudAction.TYPE_MODIFIER -> if (isDown) {
                    mActionDispatcher.dispatch(
                        this@HudOverlayView, mHost, btn.action,
                        mIsEditMode, ::toggleHudHidden, ::switchLayoutSlot
                    )
                }
                HudAction.TYPE_KEY -> if (btn.action.code > 0) {
                    mHost?.sendKey(if (isDown) 0 else 1, btn.action.code)
                }
                else -> if (isDown) dispatchHudAction(btn.action)
            }
        }

        override fun onPopupTrigger(btn: HudButton) {
            if (!mIsEditMode) btn.popupAction?.let(::dispatchHudAction)
        }

        override fun onButtonLongPress(btn: HudButton) {
            if (!mIsEditMode) btn.longPressAction?.let(::dispatchHudAction)
        }
    }

    private fun sendMouseClick(button: Int) {
        if (mIsEditMode || mHost == null) return
        val code = mouseButtonCode(button)
        mHost.sendMouseButton(code, true)
        postDelayed({ mHost.sendMouseButton(code, false) }, 50)
    }

    private fun sendPointerScroll(dx: Float, dy: Float) {
        if (mIsEditMode || mHost == null) return
        if (abs(dy) > 0.01f) mHost.sendMouseScroll(0, -dy)
        if (abs(dx) > 0.01f) mHost.sendMouseScroll(1, dx)
    }

    private val mTrackpointDispatcher = object : TrackpointNubView.MotionDispatcher {
        override fun onPointerMove(dx: Float, dy: Float) {
            if (!mIsEditMode) mHost?.sendMouseMotion(dx, dy)
        }

        override fun onPointerClick(button: Int) = sendMouseClick(button)

        override fun onPointerScroll(dx: Float, dy: Float) = sendPointerScroll(dx, dy)
    }

    private val mSuperGestureListener = object : SuperGestureButtonView.GestureListener {
        override fun onSingleTap(btn: HudButton) {
            if (!mIsEditMode) dispatchHudAction(btn.action)
        }

        override fun onLongPress(btn: HudButton) {
            if (!mIsEditMode) dispatchHudAction(btn.action)
        }

        override fun onSwipe(btn: HudButton, direction: Int) {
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
    }

    private val mTouchpadDispatcher = object : HudTouchpadView.TouchpadDispatcher {
        override fun onPointerMove(dx: Float, dy: Float) {
            if (!mIsEditMode) mHost?.sendMouseMotion(dx, dy)
        }

        override fun onPointerClick(button: Int) = sendMouseClick(button)

        override fun onPointerButton(button: Int, pressed: Boolean) {
            if (!mIsEditMode) mHost?.sendMouseButton(mouseButtonCode(button), pressed)
        }

        override fun onPointerScroll(dx: Float, dy: Float) = sendPointerScroll(dx, dy)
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
        mInspectorView.visibility = GONE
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
            if (mIsEditMode && mSelectedButton != null) {
                mInspectorView.visibility = VISIBLE
            }
        }
        saveBtn.setOnClickListener {
            dialog.dismiss()
            if (!saveProfile()) return@setOnClickListener
            selectButton(null, null)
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
            updateToolbarMargins()
        }
        if (editMode && !mProfile.firstTimeNoticeShown) {
            HudDraftingRenderer.showFirstTimeNoticeDialog(context) {
                mProfile.firstTimeNoticeShown = true
                saveProfile()
            }
        }
        mTopToolbar.visibility = if (editMode) VISIBLE else GONE
        if (!editMode) {
            selectButton(null, null)
            mHost?.onEditModeExited()
        }
        rebuildActiveLayout()
        invalidate()
    }

    fun setLayer(layer: Int) {
        if (mLayer == layer) return
        mLayer = layer
        selectButton(null, null)
        rebuildActiveLayout()
        invalidate()
    }

    private fun isKeyboardLayer(): Boolean = mLayer == LAYER_KEYBOARD

    fun getActiveLayout(): HudLayout {
        val wantLandscape = resources.configuration.orientation == Configuration.ORIENTATION_LANDSCAPE
        return mProfile.getLayout(mLayoutSlot, wantLandscape, isKeyboardLayer())
    }

    private fun switchLayoutSlot(slot: Int) {
        if (slot !in 0..2 || slot == mLayoutSlot) return
        reset()
        selectButton(null, null)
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
        updateToolbarMargins()
        invalidate()
    }

    override fun onApplyWindowInsets(insets: WindowInsets): WindowInsets {
        applySystemInsets(insets)
        return super.onApplyWindowInsets(insets)
    }

    private fun updateToolbarMargins() {
        val lp = mTopToolbar.layoutParams as? FrameLayout.LayoutParams
        if (lp != null) {
            val isLandscape = resources.configuration.orientation == Configuration.ORIENTATION_LANDSCAPE
            lp.width = ViewGroup.LayoutParams.WRAP_CONTENT
            lp.gravity = Gravity.TOP or Gravity.CENTER_HORIZONTAL
            val topMargin = if (isLandscape) maxOf(dp(8), mInsetTop) else maxOf(dp(36), mInsetTop + dp(6))
            lp.setMargins(0, topMargin, 0, 0)
            mTopToolbar.layoutParams = lp
        }
        applyToolButtonLayoutParams()
    }

    private fun applyToolButtonLayoutParams() {
        for (i in 0 until mTopToolbar.childCount) {
            val child = mTopToolbar.getChildAt(i) ?: continue
            val current = child.layoutParams
            val next = mToolbarController.createToolButtonLayoutParams(i > 0)
            if (current is LinearLayout.LayoutParams &&
                current.width == next.width && current.height == next.height &&
                current.weight == next.weight && current.leftMargin == next.leftMargin &&
                current.gravity == next.gravity
            ) {
                continue
            }
            child.layoutParams = next
        }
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

        mTopToolbar = mToolbarController.createTopToolbar().apply { visibility = GONE }
        addView(
            mTopToolbar,
            FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.WRAP_CONTENT,
                Gravity.TOP or Gravity.CENTER_HORIZONTAL
            )
        )
        updateToolbarMargins()

        mInspectorView = HudPropertyInspectorView(context, object : HudPropertyInspectorView.InspectorCallback {
            override fun onModelChanged(button: HudButton) {
                mHasUnsavedChanges = true
                rebuildActiveLayout()
            }

            override fun onDeleteRequested(button: HudButton) {
                mHasUnsavedChanges = true
                getActiveLayout().floatingButtons.remove(button)
                selectButton(null, null)
                rebuildActiveLayout()
            }

            override fun onDuplicateRequested(button: HudButton) {
                mHasUnsavedChanges = true
                getActiveLayout().floatingButtons.add(button.duplicate())
                rebuildActiveLayout()
            }

            override fun onPickActionRequested(button: HudButton, targetSlot: Int) {
                mInspectorView.visibility = GONE
                HudKeyPickerDialog.show(
                    context,
                    object : HudKeyPickerDialog.OnActionSelectedListener {
                        override fun onActionSelected(action: HudAction, displayLabel: String) {
                            mHasUnsavedChanges = true
                            when (targetSlot) {
                                0 -> {
                                    button.action = action
                                    button.label = displayLabel
                                }
                                1 -> {
                                    button.popupAction = action
                                    if (!button.action.repeat) button.sendOnRelease = true
                                }
                                2, 3, 4, 5 -> button.setDirectionalAction(targetSlot, action)
                                6 -> {
                                    button.longPressAction = action
                                    if (!button.action.repeat) button.sendOnRelease = true
                                }
                            }
                            mInspectorView.bindButton(button)
                            rebuildActiveLayout()
                        }
                    },
                    Runnable {
                        if (mSelectedButton != null) mInspectorView.visibility = VISIBLE
                    }
                )
            }

            override fun onGroupAddKeyRequested(group: HudButton) {
                mInspectorView.visibility = GONE
                HudKeyPickerDialog.show(
                    context,
                    object : HudKeyPickerDialog.OnActionSelectedListener {
                        override fun onActionSelected(action: HudAction, displayLabel: String) {
                            val child = HudButton().apply {
                                widgetType = HudButton.WIDGET_STANDARD
                                this.action = action
                                label = displayLabel
                                widthDp = 44
                                heightDp = 36
                                cornerRadiusDp = 8
                            }
                            group.children.add(child)
                            HudGroupHelper.ensureGroupFits(group)
                            mHasUnsavedChanges = true
                            mInspectorView.visibility = VISIBLE
                            selectButton(group, null)
                            rebuildActiveLayout()
                            mInspectorView.bindButton(group)
                        }
                    }
                )
            }

            override fun onGroupAddExistingRequested(group: HudButton) {
                HudGroupHelper.showMoveIntoGroupChooser(context, getActiveLayout(), group) { picked ->
                    moveWidgetIntoGroup(group, picked)
                }
            }

            override fun onGroupChildDetachRequested(group: HudButton, child: HudButton) {
                if (!group.children.remove(child)) return
                if (group === mInspectorSessionButton) mInspectorDetachedChildren.add(child)
                child.posXPercent = minOf(0.95f, group.posXPercent + 0.08f)
                child.posYPercent = minOf(0.95f, group.posYPercent + 0.10f)
                getActiveLayout().floatingButtons.add(child)
                mHasUnsavedChanges = true
                selectButton(group, null)
                rebuildActiveLayout()
                mInspectorView.bindButton(group)
                EditorialUi.showToast(context, R.string.hud_group_detached)
            }

            override fun onGroupChildRebindRequested(group: HudButton, child: HudButton) {
                mInspectorView.visibility = GONE
                HudKeyPickerDialog.show(
                    context,
                    object : HudKeyPickerDialog.OnActionSelectedListener {
                        override fun onActionSelected(action: HudAction, displayLabel: String) {
                            child.action = action
                            child.label = displayLabel
                            mHasUnsavedChanges = true
                            mInspectorView.visibility = VISIBLE
                            bindGroupView(group)
                            mInspectorView.bindButton(group)
                        }
                    }
                )
            }

            override fun onGroupChildRemoveRequested(group: HudButton, child: HudButton) {
                group.children.remove(child)
                mHasUnsavedChanges = true
                bindGroupView(group)
                mInspectorView.bindButton(group)
            }

            override fun onCloseRequested() {
                selectButton(null, null)
            }

            override fun onCancelRequested() {
                cancelInspectorChanges()
            }
        }).apply { visibility = GONE }
        addView(mInspectorView, LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT))

        rebuildActiveLayout()
    }

    fun updateToolbarButtonIcon(buttonView: View?, newIconId: String, contentDescription: String) {
        HudToolbarController.updateToolbarButtonIcon(buttonView, newIconId, contentDescription)
    }

    fun addToolbarButton(label: CharSequence, iconId: String?, onClick: Runnable?): View =
        mToolbarController.addTool(mTopToolbar, label, iconId ?: HudVectorIcons.ICON_KEYBOARD, true, onClick)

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
            updateToolbarMargins()
            val selected = mSelectedButton
            if (selected != null) placeInspector(selected)
            else mInspectorView.adaptSize(width, height)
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
        if (!mIsEditMode) return super.onTouchEvent(event)

        if (mInspectorView.isPreviewing()) {
            if (event.action == MotionEvent.ACTION_UP) mInspectorView.exitPreview()
            return true
        }

        val x = event.x
        val y = event.y
        val density = resources.displayMetrics.density

        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                mTouchDownRawX = event.rawX
                mTouchDownRawY = event.rawY
                mResizeMode = 0
                val selView = mSelectedView
                val selBtn = mSelectedButton
                if (selView != null && selBtn != null) {
                    val bw = if (selView.width > 0) selView.width.toFloat() else selBtn.widthDp * density
                    val bh = if (selView.height > 0) selView.height.toFloat() else selBtn.heightDp * density
                    val pad = 3f * density
                    val left = selView.x - pad
                    val top = selView.y - pad
                    val right = selView.x + bw + pad
                    val bottom = selView.y + bh + pad
                    val hitR = 24f * density

                    val mode = when {
                        hypot((x - left).toDouble(), (y - top).toDouble()) <= hitR -> 1
                        hypot((x - right).toDouble(), (y - bottom).toDouble()) <= hitR -> 2
                        else -> 0
                    }
                    if (mode != 0) {
                        mResizeMode = mode
                        mResizeStartX = x
                        mResizeStartY = y
                        mInitialWidthDp = selBtn.widthDp
                        mInitialHeightDp = selBtn.heightDp
                        mInitialPosX = selBtn.posXPercent
                        mInitialPosY = selBtn.posYPercent
                        return true
                    }
                }
            }

            MotionEvent.ACTION_MOVE -> {
                val selBtn = mSelectedButton
                val selView = mSelectedView
                if (mResizeMode != 0 && selBtn != null && selView != null) {
                    val dx = (x - mResizeStartX) / density
                    val dy = (y - mResizeStartY) / density
                    val sign = if (mResizeMode == 2) 1f else -1f
                    selBtn.widthDp = (mInitialWidthDp + sign * dx).roundToInt().coerceIn(25, 400)
                    selBtn.heightDp = (mInitialHeightDp + sign * dy).roundToInt().coerceIn(25, 400)
                    selBtn.posXPercent = mInitialPosX + (dx * density * 0.5f) / width
                    selBtn.posYPercent = mInitialPosY + (dy * density * 0.5f) / height

                    selView.layoutParams.width = (selBtn.widthDp * density).roundToInt()
                    selView.layoutParams.height = (selBtn.heightDp * density).roundToInt()
                    selView.requestLayout()
                    if (mInspectorView.visibility == VISIBLE) {
                        mInspectorView.bindButton(selBtn)
                    }
                    invalidate()
                    return true
                }
            }

            MotionEvent.ACTION_UP -> {
                if (mResizeMode != 0) {
                    mResizeMode = 0
                    mHasUnsavedChanges = true
                    rebuildActiveLayout()
                    return true
                }
                if (handleQuickActionClick(x, y)) return true

                val upDx = event.rawX - mTouchDownRawX
                val upDy = event.rawY - mTouchDownRawY
                val touchSlop = ViewConfiguration.get(context).scaledTouchSlop
                if (upDx * upDx + upDy * upDy <= touchSlop * touchSlop && mInspectorView.visibility != VISIBLE) {
                    selectButton(null, null)
                    return true
                }
            }
        }
        return true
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
                HudButton.WIDGET_TRACKPOINT -> TrackpointNubView(context, b, mTrackpointDispatcher).apply {
                    setInEditMode(mIsEditMode)
                }
                HudButton.WIDGET_SUPER_GESTURE -> SuperGestureButtonView(context, b, mSuperGestureListener).apply {
                    setInEditMode(mIsEditMode)
                }
                HudButton.WIDGET_TOUCHPAD -> HudTouchpadView(context, b, mTouchpadDispatcher).apply {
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
                HudButton.WIDGET_GROUP -> HudGroupView(context, b, mKeyButtonListener).apply {
                    setInEditMode(mIsEditMode)
                }
                else -> HudFreeformButtonView(context, b, mKeyButtonListener).apply {
                    setInEditMode(mIsEditMode)
                }
            }

            if (b === mSelectedButton) mSelectedView = widgetView
            if (mHudHidden && !mIsEditMode && !isKeyboardLayer()) {
                if (b.canToggleHudVisibility()) widgetView.alpha = 0.6f
                else widgetView.visibility = GONE
            }
            attachTouchAndLayout(widgetView, b)
            mFloatingContainer.addView(widgetView)
        }
        invalidate()
    }

    private fun bindGroupView(group: HudButton) {
        for (i in 0 until mFloatingContainer.childCount) {
            val child = mFloatingContainer.getChildAt(i)
            if (child is HudGroupView && child.model === group) {
                child.rebuildChildren()
                return
            }
        }
        rebuildActiveLayout()
    }

    @SuppressLint("ClickableViewAccessibility")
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

        var dragging = false
        val touchSlop = ViewConfiguration.get(context).scaledTouchSlop
        view.setOnTouchListener { _, event ->
            if (!mIsEditMode) return@setOnTouchListener false
            val rawX = event.rawX
            val rawY = event.rawY

            when (event.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    dragging = false
                    view.translationZ = dp(12).toFloat()
                    mTouchDownX = rawX
                    mTouchDownY = rawY
                    if (width > 0 && height > 0) {
                        mInitialBtnLeft = model.posXPercent * width - view.width * 0.5f
                        mInitialBtnTop = model.posYPercent * height - view.height * 0.5f
                        view.x = mInitialBtnLeft
                        view.y = mInitialBtnTop
                    } else {
                        mInitialBtnLeft = view.x
                        mInitialBtnTop = view.y
                    }
                    clearGuides()
                    mWasSnapped = false
                    invalidate()
                    true
                }

                MotionEvent.ACTION_MOVE -> {
                    if (!dragging) {
                        val dx = rawX - mTouchDownX
                        val dy = rawY - mTouchDownY
                        if (dx * dx + dy * dy <= touchSlop * touchSlop) return@setOnTouchListener true
                        dragging = true
                    }
                    mHasUnsavedChanges = true
                    val targetX = mInitialBtnLeft + (rawX - mTouchDownX)
                    val targetY = mInitialBtnTop + (rawY - mTouchDownY)
                    var snappedX = targetX
                    var snappedY = targetY

                    clearGuides()
                    if (HudGroupHelper.canJoinGroup(model)) {
                        setDropTargetGroup(
                            HudGroupHelper.findGroupUnder(mFloatingContainer, targetX, targetY, view.width, view.height)
                        )
                    }

                    if (mDropTargetGroup == null && mSnapEnabled) {
                        val candidate = RectF(targetX, targetY, targetX + view.width, targetY + view.height)
                        val siblings = HudGroupHelper.getSiblingBounds(mFloatingContainer, getActiveLayout(), model)
                        val snap = mSnapEngine.computeSnap(candidate, siblings, width.toFloat(), height.toFloat(), height.toFloat())
                        snappedX = snap.snappedX
                        snappedY = snap.snappedY
                        mActiveVerticalGuides.addAll(snap.verticalGuidelines)
                        mActiveHorizontalGuides.addAll(snap.horizontalGuidelines)

                        val isSnapped = snap.hasSnapX || snap.hasSnapY
                        if (isSnapped && !mWasSnapped) {
                            view.performHapticFeedback(android.view.HapticFeedbackConstants.CLOCK_TICK)
                        }
                        mWasSnapped = isSnapped
                    }

                    view.x = snappedX
                    view.y = snappedY
                    model.posXPercent = (snappedX + view.width * 0.5f) / width
                    model.posYPercent = (snappedY + view.height * 0.5f) / height
                    invalidate()
                    true
                }

                MotionEvent.ACTION_UP -> {
                    view.translationZ = 0f
                    val target = mDropTargetGroup
                    setDropTargetGroup(null)
                    clearGuides()
                    mWasSnapped = false
                    invalidate()
                    if (target != null) {
                        view.performHapticFeedback(android.view.HapticFeedbackConstants.CONFIRM)
                        moveWidgetIntoGroup(target.model, model)
                    } else if (!dragging) {
                        val dx = rawX - mTouchDownX
                        val dy = rawY - mTouchDownY
                        if (dx * dx + dy * dy <= touchSlop * touchSlop) selectButton(model, view)
                    }
                    true
                }

                MotionEvent.ACTION_CANCEL -> {
                    view.translationZ = 0f
                    setDropTargetGroup(null)
                    clearGuides()
                    mWasSnapped = false
                    invalidate()
                    true
                }

                else -> false
            }
        }
    }

    private fun clearGuides() {
        mActiveVerticalGuides.clear()
        mActiveHorizontalGuides.clear()
    }

    private fun setDropTargetGroup(target: HudGroupView?) {
        if (mDropTargetGroup === target) return
        mDropTargetGroup?.setDropTarget(false)
        mDropTargetGroup = target
        target?.setDropTarget(true)
    }

    private fun moveWidgetIntoGroup(group: HudButton, widget: HudButton) {
        if (group === widget) return
        if (group.widgetType != HudButton.WIDGET_GROUP || widget.widgetType != HudButton.WIDGET_STANDARD) return
        val layout = getActiveLayout()
        if (group === mInspectorSessionButton && layout === mInspectorSessionLayout &&
            mInspectorInitialFloatingIds.remove(widget.id)
        ) {
            val index = layout.floatingButtons.indexOf(widget)
            if (index >= 0) {
                copyForInspector(widget)?.let { original ->
                    mInspectorMovedButtons.add(original)
                    mInspectorMovedIndices.add(index)
                }
            }
        }
        if (!layout.floatingButtons.remove(widget)) return
        group.children.add(widget)
        HudGroupHelper.ensureGroupFits(group)
        mHasUnsavedChanges = true
        if (mSelectedButton === widget) selectButton(null, null)
        else if (mSelectedButton === group) mInspectorView.bindButton(group)
        rebuildActiveLayout()
        EditorialUi.showToast(context, R.string.hud_group_moved_in)
    }

    private fun selectButton(b: HudButton?, v: View?) {
        if (mInspectorView.visibility == VISIBLE && b !== mInspectorSessionButton) {
            beginInspectorSession(b)
        }
        mSelectedButton = b
        mSelectedView = v
        if (mInspectorView.visibility == VISIBLE) {
            mInspectorView.bindButton(b)
            if (b != null) post { placeInspector(b) }
        }
        invalidate()
    }

    private fun beginInspectorSession(button: HudButton?) {
        mInspectorSessionButton = button
        mInspectorOriginalButton = copyForInspector(button)
        mInspectorSessionLayout = if (button != null) getActiveLayout() else null
        mInspectorDetachedChildren.clear()
        mInspectorMovedButtons.clear()
        mInspectorMovedIndices.clear()
        mInspectorInitialFloatingIds.clear()
        mInspectorSessionLayout?.floatingButtons?.forEach { mInspectorInitialFloatingIds.add(it.id) }
    }

    private fun cancelInspectorChanges() {
        val layout = mInspectorSessionLayout
        val originalButton = mInspectorOriginalButton
        if (layout != null && originalButton != null) {
            val index = layout.floatingButtons.indexOf(mInspectorSessionButton)
            if (index >= 0) {
                var changed = mInspectorDetachedChildren.isNotEmpty() || mInspectorMovedButtons.isNotEmpty()
                if (!changed) {
                    changed = try {
                        mInspectorSessionButton?.toJSON()?.toString() != originalButton.toJSON().toString()
                    } catch (_: JSONException) {
                        true
                    }
                }
                layout.floatingButtons[index] = originalButton
                layout.floatingButtons.removeAll(mInspectorDetachedChildren)
                for (i in mInspectorMovedButtons.indices.reversed()) {
                    val original = mInspectorMovedButtons[i]
                    layout.floatingButtons.removeAll { it.id == original.id }
                    val originalIndex = minOf(mInspectorMovedIndices[i], layout.floatingButtons.size)
                    layout.floatingButtons.add(originalIndex, original)
                }
                if (changed) mHasUnsavedChanges = true
            }
        }
        selectButton(null, null)
        beginInspectorSession(null)
        rebuildActiveLayout()
    }

    private fun placeInspector(b: HudButton?) {
        if (b == null || mInspectorView.visibility != VISIBLE) return
        val pw = width
        val ph = height
        if (pw <= 0 || ph <= 0) return
        mInspectorView.adaptSize(pw, ph)
        val iw = if (mInspectorView.width > 0) mInspectorView.width else dp(if (pw > ph) 460 else 340)
        val ih = if (mInspectorView.height > 0) mInspectorView.height else dp(if (pw > ph) 280 else 380)
        val targetX = ((pw - iw) * 0.5f).coerceIn(
            (dp(8) + mInsetLeft).toFloat(),
            (pw - iw - dp(8) - mInsetRight).toFloat()
        )
        val targetY = ((ph - ih) * 0.5f).coerceIn(
            (dp(44) + mInsetTop).toFloat(),
            (ph - ih - dp(8) - mInsetBottom).toFloat()
        )
        mInspectorView.translationX = maxOf(0f, targetX)
        mInspectorView.translationY = maxOf(0f, targetY)
    }

    private fun handleQuickActionClick(x: Float, y: Float): Boolean {
        val selView = mSelectedView ?: return false
        val selBtn = mSelectedButton ?: return false
        val density = resources.displayMetrics.density
        val bw = if (selView.width > 0) selView.width.toFloat() else selBtn.widthDp * density
        val bh = if (selView.height > 0) selView.height.toFloat() else selBtn.heightDp * density
        val pad = 3f * density
        val left = selView.x - pad
        val right = selView.x + bw + pad
        val bottom = selView.y + bh + pad
        val pillH = 22f * density
        val pillW = 46f * density
        val pillY = bottom + 8f * density
        val gap = 8f * density
        val centerX = (left + right) * 0.5f
        val p2 = centerX - pillW * 0.5f
        val p1 = p2 - gap - pillW
        val p3 = p2 + pillW + gap

        if (y < pillY - 6f * density || y > pillY + pillH + 6f * density) return false
        return when {
            x in p1..(p1 + pillW) -> {
                performHapticFeedback(android.view.HapticFeedbackConstants.VIRTUAL_KEY)
                if (mInspectorSessionButton !== selBtn) beginInspectorSession(selBtn)
                mInspectorView.bindButton(selBtn)
                mInspectorView.visibility = VISIBLE
                placeInspector(selBtn)
                true
            }
            x in p2..(p2 + pillW) -> {
                performHapticFeedback(android.view.HapticFeedbackConstants.CONFIRM)
                val duplicate = selBtn.duplicate().apply {
                    posXPercent = minOf(0.95f, posXPercent + 0.05f)
                    posYPercent = minOf(0.95f, posYPercent + 0.05f)
                }
                getActiveLayout().floatingButtons.add(duplicate)
                mHasUnsavedChanges = true
                rebuildActiveLayout()
                selectButton(duplicate, null)
                EditorialUi.showToast(context, R.string.hud_editor_duplicated)
                true
            }
            x in p3..(p3 + pillW) -> {
                performHapticFeedback(android.view.HapticFeedbackConstants.REJECT)
                getActiveLayout().floatingButtons.remove(selBtn)
                mHasUnsavedChanges = true
                selectButton(null, null)
                rebuildActiveLayout()
                EditorialUi.showToast(context, R.string.hud_editor_deleted)
                true
            }
            else -> false
        }
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        if (mIsEditMode) {
            mDraftingRenderer.drawEditOverlay(
                canvas, width.toFloat(), height.toFloat(), resources.displayMetrics.density,
                mActiveVerticalGuides, mActiveHorizontalGuides,
                mEmptyGuides, mEmptyGuides,
                mSelectedView, mSelectedButton
            )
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

        private fun copyForInspector(button: HudButton?): HudButton? {
            if (button == null) return null
            return try {
                HudButton.fromJSON(button.toJSON())
            } catch (_: JSONException) {
                null
            }
        }

        @JvmStatic
        fun getSystemStatusBarHeight(ctx: Context): Int {
            val resId = ctx.resources.getIdentifier("status_bar_height", "dimen", "android")
            val res = if (resId > 0) ctx.resources.getDimensionPixelSize(resId) else 0
            return maxOf(res, (34 * ctx.resources.displayMetrics.density).roundToInt())
        }

        @JvmStatic
        fun getSystemNavigationBarHeight(ctx: Context): Int {
            val resId = ctx.resources.getIdentifier("navigation_bar_height", "dimen", "android")
            val res = if (resId > 0) ctx.resources.getDimensionPixelSize(resId) else 0
            return maxOf(res, (20 * ctx.resources.displayMetrics.density).roundToInt())
        }
    }
}
