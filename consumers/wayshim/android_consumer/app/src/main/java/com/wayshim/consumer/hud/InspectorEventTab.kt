package com.wayshim.consumer.hud

import android.content.Context
import android.content.res.ColorStateList
import android.content.res.Configuration
import android.view.View
import android.widget.Button
import android.widget.LinearLayout
import android.widget.RadioButton
import android.widget.RadioGroup
import android.widget.ScrollView
import android.widget.SeekBar
import android.widget.Switch
import android.widget.TextView
import com.wayshim.consumer.EditorialUi
import com.wayshim.consumer.R

/** Event tab (Primary/Popup/Long-press bindings, Super Gesture / D-Pad directions, Pointer settings). */
internal class InspectorEventTab(
    private val mCtx: Context,
    private val mHost: HudPropertyInspectorView
) {
    val view: ScrollView

    private val mSectionPrimaryAction: View
    private val mSectionPopupAction: View
    private val mSectionLongPressAction: View
    private val mSendModeGroup: RadioGroup
    private val mBtnPickMainAction: Button
    private val mBtnPickPopupAction: Button
    private val mBtnPickLongPressAction: Button
    private val mSendImmediately: RadioButton
    private val mSendOnRelease: RadioButton
    private val mRepeatSwitch: Switch
    private val mLongPressDelayRow: View
    private val mSuperGestureOptions: LinearLayout
    private val mBtnPickSwipeLeft: Button
    private val mBtnPickSwipeRight: Button
    private val mBtnPickSwipeUp: Button
    private val mBtnPickSwipeDown: Button
    private val mTrackPointOptions: LinearLayout
    private val mBtnTrackPointMode: Button

    init {
        val content = HudInspectorUi.createTabContent(mCtx)

        mSectionPrimaryAction = HudInspectorUi.createSectionHeader(mCtx, mCtx.getString(R.string.hud_editor_primary_action))
        content.addView(mSectionPrimaryAction)
        mBtnPickMainAction = HudInspectorUi.createBadgeButton(mCtx, mCtx.getString(R.string.hud_unassigned)).apply {
            setOnClickListener { mHost.onPickAction(0) }
        }
        content.addView(mBtnPickMainAction)

        val isLandscape = mCtx.resources.configuration.orientation == Configuration.ORIENTATION_LANDSCAPE
        mSendImmediately = createTriggerRadio(mCtx, R.string.hud_send_immediately)
        mSendOnRelease = createTriggerRadio(mCtx, R.string.hud_send_on_release)
        mSendModeGroup = RadioGroup(mCtx).apply {
            orientation = if (isLandscape) LinearLayout.HORIZONTAL else LinearLayout.VERTICAL
            addView(mSendImmediately)
            addView(mSendOnRelease)
            setOnCheckedChangeListener { _, checkedId ->
                val b = mHost.activeButton()
                if (mHost.isProgrammaticChange() || b == null) return@setOnCheckedChangeListener
                b.sendOnRelease = checkedId == mSendOnRelease.id
                mHost.notifyModelChanged()
            }
        }
        content.addView(mSendModeGroup)

        mRepeatSwitch = EditorialUi.createSwitch(mCtx, false) { _, checked ->
            val b = mHost.activeButton()
            if (mHost.isProgrammaticChange() || b == null) return@createSwitch
            b.action.repeat = checked
            mHost.notifyModelChanged()
        }.apply {
            setText(R.string.hud_hold_to_repeat)
            setTextColor(HudInspectorUi.COLOR_INK)
            textSize = 11.5f
        }
        content.addView(mRepeatSwitch)

        mSectionPopupAction = HudInspectorUi.createSectionHeader(mCtx, mCtx.getString(R.string.hud_editor_popup_action))
        content.addView(mSectionPopupAction)
        mBtnPickPopupAction = HudInspectorUi.createBadgeButton(mCtx, mCtx.getString(R.string.hud_none)).apply {
            setOnClickListener { mHost.onPickAction(1) }
        }
        content.addView(mBtnPickPopupAction)

        mSectionLongPressAction = HudInspectorUi.createSectionHeader(mCtx, mCtx.getString(R.string.hud_long_press_action))
        content.addView(mSectionLongPressAction)
        mBtnPickLongPressAction = HudInspectorUi.createBadgeButton(mCtx, mCtx.getString(R.string.hud_none)).apply {
            setOnClickListener { mHost.onPickAction(6) }
        }
        content.addView(mBtnPickLongPressAction)

        mLongPressDelayRow = HudInspectorUi.createSliderRow(
            mCtx, mHost, mCtx.getString(R.string.hud_long_press_delay),
            SeekBar(mCtx), HudInspectorUi.createBadgeTextView(mCtx, "1000ms"),
            HudButton.LONG_PRESS_MIN_MS, HudButton.LONG_PRESS_MAX_MS, "ms"
        ) { value ->
            mHost.activeButton()?.let { b ->
                b.longPressMs = value
                mHost.notifyModelChanged()
            }
        }
        content.addView(mLongPressDelayRow)

        mBtnPickSwipeLeft = HudInspectorUi.createBadgeButton(mCtx, mCtx.getString(R.string.hud_direction_left)).apply {
            setOnClickListener { mHost.onPickAction(2) }
        }
        mBtnPickSwipeRight = HudInspectorUi.createBadgeButton(mCtx, mCtx.getString(R.string.hud_direction_right)).apply {
            setOnClickListener { mHost.onPickAction(3) }
        }
        mBtnPickSwipeUp = HudInspectorUi.createBadgeButton(mCtx, mCtx.getString(R.string.hud_direction_up)).apply {
            setOnClickListener { mHost.onPickAction(4) }
        }
        mBtnPickSwipeDown = HudInspectorUi.createBadgeButton(mCtx, mCtx.getString(R.string.hud_direction_down)).apply {
            setOnClickListener { mHost.onPickAction(5) }
        }
        mSuperGestureOptions = LinearLayout(mCtx).apply {
            orientation = LinearLayout.VERTICAL
            addView(HudInspectorUi.createSectionHeader(mCtx, mCtx.getString(R.string.hud_editor_direction_actions)))
            addView(mBtnPickSwipeUp)
            addView(mBtnPickSwipeDown)
            addView(mBtnPickSwipeLeft)
            addView(mBtnPickSwipeRight)
        }
        content.addView(mSuperGestureOptions)

        mBtnTrackPointMode = HudInspectorUi.createBadgeButton(
            mCtx, mCtx.getString(R.string.hud_editor_mode_format, mCtx.getString(R.string.hud_mode_mouse))
        ).apply { setOnClickListener { toggleTrackPointMode() } }
        mTrackPointOptions = LinearLayout(mCtx).apply {
            orientation = LinearLayout.VERTICAL
            addView(HudInspectorUi.createSectionHeader(mCtx, mCtx.getString(R.string.hud_editor_pointer_settings)))
            addView(mBtnTrackPointMode)
            addView(HudInspectorUi.createSliderRow(
                mCtx, mHost, mCtx.getString(R.string.hud_editor_sensitivity),
                SeekBar(mCtx), HudInspectorUi.createBadgeTextView(mCtx, "1.5x"),
                5, 30, "x"
            ) { value ->
                mHost.activeButton()?.let { b ->
                    b.trackpointSensitivity = value / 10f
                    mHost.notifyModelChanged()
                }
            })
        }
        content.addView(mTrackPointOptions)

        view = HudInspectorUi.createTabScrollView(mCtx, content)
    }

    fun bind(b: HudButton) {
        val isDpad = HudButton.WIDGET_DPAD == b.widgetType
        val isTouchpadOrScrollbar = HudButton.WIDGET_TOUCHPAD == b.widgetType || HudButton.WIDGET_SCROLLBAR == b.widgetType
        val isSuperGesture = HudButton.WIDGET_SUPER_GESTURE == b.widgetType

        val keyVis = if (isTouchpadOrScrollbar || isDpad || isSuperGesture) View.GONE else View.VISIBLE
        mSectionPrimaryAction.visibility = keyVis
        mBtnPickMainAction.visibility = keyVis
        mSendModeGroup.visibility = keyVis
        mRepeatSwitch.visibility = keyVis
        mSectionPopupAction.visibility = keyVis
        mBtnPickPopupAction.visibility = keyVis
        mSectionLongPressAction.visibility = keyVis
        mBtnPickLongPressAction.visibility = keyVis
        mLongPressDelayRow.visibility = keyVis

        mBtnPickMainAction.text = HudInspectorUi.formatActionBadge(mCtx, b.action)
        mBtnPickPopupAction.text = HudInspectorUi.formatActionBadge(mCtx, b.popupAction)
        mBtnPickLongPressAction.text = HudInspectorUi.formatActionBadge(mCtx, b.longPressAction)

        mSendOnRelease.isChecked = b.sendOnRelease
        mSendImmediately.isChecked = !b.sendOnRelease
        mRepeatSwitch.isChecked = b.action.repeat

        val isSuper = isSuperGesture || isDpad
        mSuperGestureOptions.visibility = if (isSuper) View.VISIBLE else View.GONE
        if (isSuper) {
            val prefix = mCtx.getString(if (isDpad) R.string.hud_editor_widget_dpad else R.string.hud_editor_swipe_prefix)
            mBtnPickSwipeUp.text = mCtx.getString(R.string.hud_editor_direction_action, prefix, mCtx.getString(R.string.hud_direction_up), HudInspectorUi.formatActionBadge(mCtx, b.directionalAction(4)))
            mBtnPickSwipeDown.text = mCtx.getString(R.string.hud_editor_direction_action, prefix, mCtx.getString(R.string.hud_direction_down), HudInspectorUi.formatActionBadge(mCtx, b.directionalAction(5)))
            mBtnPickSwipeLeft.text = mCtx.getString(R.string.hud_editor_direction_action, prefix, mCtx.getString(R.string.hud_direction_left), HudInspectorUi.formatActionBadge(mCtx, b.directionalAction(2)))
            mBtnPickSwipeRight.text = mCtx.getString(R.string.hud_editor_direction_action, prefix, mCtx.getString(R.string.hud_direction_right), HudInspectorUi.formatActionBadge(mCtx, b.directionalAction(3)))
        }

        mTrackPointOptions.visibility = if (HudButton.WIDGET_TOUCHPAD == b.widgetType) View.VISIBLE else View.GONE
    }

    private fun toggleTrackPointMode() {
        val b = mHost.activeButton() ?: return
        val mouse = HudButton.MODE_MOUSE == b.trackpointMode
        b.trackpointMode = if (mouse) HudButton.MODE_SCROLL else HudButton.MODE_MOUSE
        mBtnTrackPointMode.text = mCtx.getString(
            R.string.hud_editor_mode_format,
            mCtx.getString(if (HudButton.MODE_MOUSE == b.trackpointMode) R.string.hud_mode_mouse else R.string.hud_mode_scroll)
        )
        mHost.notifyModelChanged()
    }

    companion object {
        private fun createTriggerRadio(ctx: Context, textRes: Int): RadioButton = RadioButton(ctx).apply {
            setText(textRes)
            setTextColor(HudInspectorUi.COLOR_INK)
            textSize = 11.5f
            buttonTintList = ColorStateList.valueOf(HudInspectorUi.COLOR_TAB_ACTIVE)
        }
    }
}
