package com.wayshim.consumer.hud

import android.annotation.SuppressLint
import android.graphics.Canvas
import android.graphics.RectF
import android.view.Gravity
import android.view.HapticFeedbackConstants
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.LinearLayout
import com.wayshim.consumer.EditorialUi
import com.wayshim.consumer.R
import org.json.JSONException
import kotlin.math.hypot
import kotlin.math.roundToInt

/**
 * Lazily created editor session, toolbar, property inspector, snap engine,
 * and drafting-overlay controller for [HudOverlayView].
 */
internal class HudEditorController(private val overlay: HudOverlayView) {
    private val context = overlay.context
    private val mSnapEngine = SnapGeometryEngine(overlay.resources.displayMetrics.density)
    private val mDraftingRenderer = HudDraftingRenderer(context, overlay.resources.displayMetrics.density)
    private val mActiveVerticalGuides = ArrayList<Float>()
    private val mActiveHorizontalGuides = ArrayList<Float>()
    private val mEmptyGuides = emptyList<Float>()
    private var mWasSnapped = false

    internal var mSelectedButton: HudButton? = null
    internal var mSelectedView: View? = null
    private var mDropTargetGroup: HudGroupView? = null

    private val mToolbarController = HudToolbarController(overlay)
    val mTopToolbar: LinearLayout = mToolbarController.createTopToolbar()
    val mInspectorView: HudPropertyInspectorView = HudPropertyInspectorView(context, overlay).apply {
        visibility = View.GONE
    }

    private var mInspectorSessionButton: HudButton? = null
    private var mInspectorOriginalButton: HudButton? = null
    private var mInspectorSessionLayout: HudLayout? = null
    private val mInspectorDetachedChildren = ArrayList<HudButton>()
    private val mInspectorMovedButtons = ArrayList<HudButton>()
    private val mInspectorMovedIndices = ArrayList<Int>()
    private val mInspectorInitialFloatingIds = HashSet<String>()

    private var mTouchDownX = 0f
    private var mTouchDownY = 0f
    private var mInitialBtnLeft = 0f
    private var mInitialBtnTop = 0f

    private var mResizeMode = 0
    private var mResizeStartX = 0f
    private var mResizeStartY = 0f
    private var mInitialWidthDp = 0
    private var mInitialHeightDp = 0
    private var mInitialPosX = 0f
    private var mInitialPosY = 0f
    private var mTouchDownRawX = 0f
    private var mTouchDownRawY = 0f

    fun attachViews() {
        if (mTopToolbar.parent == null) {
            overlay.addView(
                mTopToolbar,
                FrameLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT,
                    Gravity.TOP or Gravity.CENTER_HORIZONTAL
                )
            )
        }
        if (mInspectorView.parent == null) {
            overlay.addView(
                mInspectorView,
                FrameLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT
                )
            )
        }
        updateToolbarMargins()
    }

    fun addToolbarButton(label: CharSequence, iconId: String?, onClick: Runnable?): View =
        mToolbarController.addTool(mTopToolbar, label, iconId ?: HudVectorIcons.ICON_KEYBOARD, true, onClick)

    fun onConfigurationChanged() {
        updateToolbarMargins()
        val selected = mSelectedButton
        if (selected != null) placeInspector(selected)
        else mInspectorView.adaptSize(overlay.width, overlay.height)
    }

    fun detachViews() {
        selectButton(null, null)
        overlay.removeView(mTopToolbar)
        overlay.removeView(mInspectorView)
    }

    fun updateToolbarMargins() {
        val lp = mTopToolbar.layoutParams as? FrameLayout.LayoutParams
        if (lp != null) {
            val isLandscape = overlay.resources.configuration.orientation == android.content.res.Configuration.ORIENTATION_LANDSCAPE
            lp.width = ViewGroup.LayoutParams.WRAP_CONTENT
            lp.gravity = Gravity.TOP or Gravity.CENTER_HORIZONTAL
            val topMargin = if (isLandscape) maxOf(dp(8), overlay.mInsetTop) else maxOf(dp(36), overlay.mInsetTop + dp(6))
            lp.setMargins(0, topMargin, 0, 0)
            mTopToolbar.layoutParams = lp
        }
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

    @SuppressLint("ClickableViewAccessibility")
    fun attachDragListener(view: View, model: HudButton, container: FrameLayout) {
        var dragging = false
        val touchSlop = ViewConfiguration.get(context).scaledTouchSlop
        view.setOnTouchListener { _, event ->
            if (!overlay.mIsEditMode) return@setOnTouchListener false
            val rawX = event.rawX
            val rawY = event.rawY

            when (event.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    dragging = false
                    view.translationZ = dp(12).toFloat()
                    mTouchDownX = rawX
                    mTouchDownY = rawY
                    if (overlay.width > 0 && overlay.height > 0) {
                        mInitialBtnLeft = model.posXPercent * overlay.width - view.width * 0.5f
                        mInitialBtnTop = model.posYPercent * overlay.height - view.height * 0.5f
                        view.x = mInitialBtnLeft
                        view.y = mInitialBtnTop
                    } else {
                        mInitialBtnLeft = view.x
                        mInitialBtnTop = view.y
                    }
                    clearGuides()
                    mWasSnapped = false
                    overlay.invalidate()
                    true
                }

                MotionEvent.ACTION_MOVE -> {
                    if (!dragging) {
                        val dx = rawX - mTouchDownX
                        val dy = rawY - mTouchDownY
                        if (dx * dx + dy * dy <= touchSlop * touchSlop) return@setOnTouchListener true
                        dragging = true
                    }
                    overlay.mHasUnsavedChanges = true
                    val targetX = mInitialBtnLeft + (rawX - mTouchDownX)
                    val targetY = mInitialBtnTop + (rawY - mTouchDownY)
                    var snappedX = targetX
                    var snappedY = targetY

                    clearGuides()
                    if (HudGroupHelper.canJoinGroup(model)) {
                        setDropTargetGroup(
                            HudGroupHelper.findGroupUnder(container, targetX, targetY, view.width, view.height)
                        )
                    }

                    if (mDropTargetGroup == null && overlay.mSnapEnabled) {
                        val candidate = RectF(targetX, targetY, targetX + view.width, targetY + view.height)
                        val siblings = HudGroupHelper.getSiblingBounds(container, overlay.getActiveLayout(), model)
                        val snap = mSnapEngine.computeSnap(
                            candidate, siblings, overlay.width.toFloat(), overlay.height.toFloat(), overlay.height.toFloat()
                        )
                        snappedX = snap.snappedX
                        snappedY = snap.snappedY
                        mActiveVerticalGuides.addAll(snap.verticalGuidelines)
                        mActiveHorizontalGuides.addAll(snap.horizontalGuidelines)

                        val isSnapped = snap.hasSnapX || snap.hasSnapY
                        if (isSnapped && !mWasSnapped) {
                            view.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
                        }
                        mWasSnapped = isSnapped
                    }

                    view.x = snappedX
                    view.y = snappedY
                    model.posXPercent = (snappedX + view.width * 0.5f) / overlay.width
                    model.posYPercent = (snappedY + view.height * 0.5f) / overlay.height
                    overlay.invalidate()
                    true
                }

                MotionEvent.ACTION_UP -> {
                    view.translationZ = 0f
                    val target = mDropTargetGroup
                    setDropTargetGroup(null)
                    clearGuides()
                    mWasSnapped = false
                    overlay.invalidate()
                    if (target != null) {
                        view.performHapticFeedback(HapticFeedbackConstants.CONFIRM)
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
                    overlay.invalidate()
                    true
                }

                else -> false
            }
        }
    }

    fun onTouchEvent(event: MotionEvent): Boolean {
        if (mInspectorView.isPreviewing()) {
            if (event.action == MotionEvent.ACTION_UP) mInspectorView.exitPreview()
            return true
        }

        val x = event.x
        val y = event.y
        val density = overlay.resources.displayMetrics.density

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
                    selBtn.posXPercent = mInitialPosX + (dx * density * 0.5f) / overlay.width
                    selBtn.posYPercent = mInitialPosY + (dy * density * 0.5f) / overlay.height

                    selView.layoutParams.width = (selBtn.widthDp * density).roundToInt()
                    selView.layoutParams.height = (selBtn.heightDp * density).roundToInt()
                    selView.requestLayout()
                    if (mInspectorView.visibility == View.VISIBLE) {
                        mInspectorView.bindButton(selBtn)
                    }
                    overlay.invalidate()
                    return true
                }
            }

            MotionEvent.ACTION_UP -> {
                if (mResizeMode != 0) {
                    mResizeMode = 0
                    overlay.mHasUnsavedChanges = true
                    overlay.rebuildActiveLayout()
                    return true
                }
                if (handleQuickActionClick(x, y)) return true

                val upDx = event.rawX - mTouchDownRawX
                val upDy = event.rawY - mTouchDownRawY
                val touchSlop = ViewConfiguration.get(context).scaledTouchSlop
                if (upDx * upDx + upDy * upDy <= touchSlop * touchSlop && mInspectorView.visibility != View.VISIBLE) {
                    selectButton(null, null)
                    return true
                }
            }
        }
        return true
    }

    fun onDraw(canvas: Canvas) {
        mDraftingRenderer.drawEditOverlay(
            canvas, overlay.width.toFloat(), overlay.height.toFloat(), overlay.resources.displayMetrics.density,
            mActiveVerticalGuides, mActiveHorizontalGuides,
            mEmptyGuides, mEmptyGuides,
            mSelectedView, mSelectedButton
        )
    }

    fun selectButton(b: HudButton?, v: View?) {
        if (mInspectorView.visibility == View.VISIBLE && b !== mInspectorSessionButton) {
            beginInspectorSession(b)
        }
        mSelectedButton = b
        mSelectedView = v
        if (mInspectorView.visibility == View.VISIBLE) {
            mInspectorView.bindButton(b)
            if (b != null) overlay.post { placeInspector(b) }
        }
        overlay.invalidate()
    }

    fun cancelInspectorChanges() {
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
                if (changed) overlay.mHasUnsavedChanges = true
            }
        }
        selectButton(null, null)
        beginInspectorSession(null)
        overlay.rebuildActiveLayout()
    }

    fun onPickActionRequested(button: HudButton, targetSlot: Int) {
        mInspectorView.visibility = View.GONE
        HudKeyPickerDialog.show(
            context,
            { action, displayLabel ->
                overlay.mHasUnsavedChanges = true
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
                overlay.rebuildActiveLayout()
            },
            Runnable {
                if (mSelectedButton != null) mInspectorView.visibility = View.VISIBLE
            }
        )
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
        val layout = overlay.getActiveLayout()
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
        overlay.mHasUnsavedChanges = true
        if (mSelectedButton === widget) selectButton(null, null)
        else if (mSelectedButton === group) mInspectorView.bindButton(group)
        overlay.rebuildActiveLayout()
        EditorialUi.showToast(context, R.string.hud_group_moved_in)
    }

    private fun beginInspectorSession(button: HudButton?) {
        mInspectorSessionButton = button
        mInspectorOriginalButton = copyForInspector(button)
        mInspectorSessionLayout = if (button != null) overlay.getActiveLayout() else null
        mInspectorDetachedChildren.clear()
        mInspectorMovedButtons.clear()
        mInspectorMovedIndices.clear()
        mInspectorInitialFloatingIds.clear()
        mInspectorSessionLayout?.floatingButtons?.forEach { mInspectorInitialFloatingIds.add(it.id) }
    }

    private fun placeInspector(b: HudButton?) {
        if (b == null || mInspectorView.visibility != View.VISIBLE) return
        val pw = overlay.width
        val ph = overlay.height
        if (pw <= 0 || ph <= 0) return
        mInspectorView.adaptSize(pw, ph)
        val iw = if (mInspectorView.width > 0) mInspectorView.width else dp(if (pw > ph) 460 else 340)
        val ih = if (mInspectorView.height > 0) mInspectorView.height else dp(if (pw > ph) 280 else 380)
        val targetX = ((pw - iw) * 0.5f).coerceIn(
            (dp(8) + overlay.mInsetLeft).toFloat(),
            (pw - iw - dp(8) - overlay.mInsetRight).toFloat()
        )
        val targetY = ((ph - ih) * 0.5f).coerceIn(
            (dp(44) + overlay.mInsetTop).toFloat(),
            (ph - ih - dp(8) - overlay.mInsetBottom).toFloat()
        )
        mInspectorView.translationX = maxOf(0f, targetX)
        mInspectorView.translationY = maxOf(0f, targetY)
    }

    private fun handleQuickActionClick(x: Float, y: Float): Boolean {
        val selView = mSelectedView ?: return false
        val selBtn = mSelectedButton ?: return false
        val density = overlay.resources.displayMetrics.density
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
                overlay.performHapticFeedback(HapticFeedbackConstants.VIRTUAL_KEY)
                if (mInspectorSessionButton !== selBtn) beginInspectorSession(selBtn)
                mInspectorView.bindButton(selBtn)
                mInspectorView.visibility = View.VISIBLE
                placeInspector(selBtn)
                true
            }
            x in p2..(p2 + pillW) -> {
                overlay.performHapticFeedback(HapticFeedbackConstants.CONFIRM)
                val duplicate = selBtn.duplicate().apply {
                    posXPercent = minOf(0.95f, posXPercent + 0.05f)
                    posYPercent = minOf(0.95f, posYPercent + 0.05f)
                }
                overlay.getActiveLayout().floatingButtons.add(duplicate)
                overlay.mHasUnsavedChanges = true
                overlay.rebuildActiveLayout()
                selectButton(duplicate, null)
                EditorialUi.showToast(context, R.string.hud_editor_duplicated)
                true
            }
            x in p3..(p3 + pillW) -> {
                overlay.performHapticFeedback(HapticFeedbackConstants.REJECT)
                overlay.getActiveLayout().floatingButtons.remove(selBtn)
                overlay.mHasUnsavedChanges = true
                selectButton(null, null)
                overlay.rebuildActiveLayout()
                EditorialUi.showToast(context, R.string.hud_editor_deleted)
                true
            }
            else -> false
        }
    }

    private fun dp(valDp: Int): Int = EditorialUi.dp(context, valDp.toFloat())

    companion object {
        private fun copyForInspector(button: HudButton?): HudButton? {
            if (button == null) return null
            return try {
                HudButton.fromJSON(button.toJSON())
            } catch (_: JSONException) {
                null
            }
        }
    }
}
