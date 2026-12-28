package com.wayshim.consumer.hud

import android.app.AlertDialog
import android.content.Context
import android.content.res.Configuration
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Typeface
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.LinearLayout
import android.widget.TextView
import com.wayshim.consumer.EditorialUi
import com.wayshim.consumer.R

/**
 * Floating editorial toolbar and widget/layout chooser dialogs for [HudOverlayView].
 */
internal class HudToolbarController(private val mHost: Host) {

    interface Host {
        fun getContext(): Context
        fun getActiveLayout(): HudLayout
        fun getLayoutSlot(): Int
        fun isEditMode(): Boolean
        fun isSnapEnabled(): Boolean
        fun setSnapEnabled(enabled: Boolean)
        fun saveProfile()
        fun requestExit()
        fun switchLayoutSlot(slot: Int)
        fun onLayoutModified(clearSelection: Boolean)
        fun onWidgetAdded(b: HudButton)
        fun hideInspector()
    }

    fun createTopToolbar(): LinearLayout {
        val ctx = mHost.getContext()
        val bar = LinearLayout(ctx).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setBackgroundResource(R.drawable.bg_editorial_popup)
            setPadding(dp(6), dp(5), dp(6), dp(5))
            elevation = 0f
        }

        addTool(bar, ctx.getString(R.string.hud_overlay_toolbar_save), HudVectorIcons.ICON_SAVE, false) {
            mHost.saveProfile()
        }
        addTool(bar, ctx.getString(R.string.hud_overlay_toolbar_add), HudVectorIcons.ICON_ADD, true) {
            showAddWidgetChooser()
        }

        val btnSnap = addTool(bar, ctx.getString(R.string.hud_editor_snap), HudVectorIcons.ICON_SNAP, true, null)
        btnSnap.setOnClickListener {
            val next = !mHost.isSnapEnabled()
            mHost.setSnapEnabled(next)
            btnSnap.invalidate()
            EditorialUi.showToast(
                mHost.getContext(),
                if (next) R.string.hud_editor_snap_on else R.string.hud_editor_snap_off
            )
        }

        addTool(bar, ctx.getString(R.string.hud_overlay_toolbar_layout), HudVectorIcons.ICON_LAYOUT, true) {
            showLayoutOptionsChooser()
        }
        addTool(bar, ctx.getString(R.string.hud_overlay_toolbar_exit), HudVectorIcons.ICON_EXIT, true) {
            mHost.requestExit()
        }

        return bar
    }

    fun createToolButtonLayoutParams(hasLeftMargin: Boolean): LinearLayout.LayoutParams {
        val isLandscape = mHost.getContext().resources.configuration.orientation == Configuration.ORIENTATION_LANDSCAPE
        return LinearLayout.LayoutParams(dp(36), dp(32)).apply {
            if (hasLeftMargin) leftMargin = dp(if (isLandscape) 6 else 5)
        }
    }

    fun addTool(
        bar: LinearLayout,
        label: CharSequence,
        iconId: String?,
        hasLeftMargin: Boolean,
        onClick: Runnable?
    ): View {
        val b = createToolButton(label.toString(), iconId)
        if (onClick != null) b.setOnClickListener { onClick.run() }
        bar.addView(b, createToolButtonLayoutParams(hasLeftMargin))
        return b
    }

    private fun showLayoutOptionsChooser() {
        val ctx = mHost.getContext()
        val isLandscape = ctx.resources.configuration.orientation == Configuration.ORIENTATION_LANDSCAPE

        val root = LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(20), dp(18), dp(20), dp(16))
        }

        root.addView(View(ctx).apply {
            setBackgroundColor(ctx.getColor(R.color.violet))
        }, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(3)).apply {
            bottomMargin = dp(10)
        })

        root.addView(TextView(ctx).apply {
            setText(R.string.hud_overlay_layout_options_title)
            setTextColor(ctx.getColor(R.color.ink))
            textSize = 17f
            setTypeface(Typeface.SERIF, Typeface.BOLD)
            setPadding(0, 0, 0, dp(10))
        })

        val dialog = AlertDialog.Builder(ctx).setView(root).create()
        dialog.window?.setBackgroundDrawableResource(R.drawable.bg_editorial_popup)

        EditorialUi.addSectionHeader(root, R.string.hud_editor_select_layout, "SLOTS", true)

        val slotRow = LinearLayout(ctx).apply { orientation = LinearLayout.HORIZONTAL }
        for (s in 0 until 3) {
            val sb = EditorialUi.createCompactButton(
                ctx,
                ctx.getString(R.string.hud_editor_layout_number, s + 1),
                if (mHost.getLayoutSlot() == s) R.style.EditorialButtonPrimary else R.style.EditorialButtonSecondary
            ).apply {
                setTypeface(Typeface.MONOSPACE, Typeface.BOLD)
                textSize = 12f
                setOnClickListener {
                    dialog.dismiss()
                    mHost.switchLayoutSlot(s)
                }
            }
            slotRow.addView(sb, LinearLayout.LayoutParams(0, dp(38), 1f).apply {
                if (s > 0) leftMargin = dp(6)
            })
        }
        root.addView(slotRow)

        EditorialUi.addSectionHeader(root, R.string.hud_editor_preset_actions, "PRESETS", false)

        EditorialUi.addTextActionRow(
            root,
            R.string.hud_editor_portrait_layout,
            null,
            R.string.hud_editor_portrait_layout
        ) {
            dialog.dismiss()
            val dst = mHost.getActiveLayout()
            dst.floatingButtons.clear()
            val preset = HudLayoutProfile.createDefaultPortraitLayout()
            for (b in preset.floatingButtons) dst.floatingButtons.add(b.duplicate())
            mHost.onLayoutModified(true)
            EditorialUi.showToast(ctx, R.string.hud_overlay_user_portrait_layout_loaded)
        }

        EditorialUi.addTextActionRow(
            root,
            R.string.hud_editor_clear_layout,
            null,
            R.string.hud_editor_clear_layout
        ) {
            dialog.dismiss()
            mHost.getActiveLayout().floatingButtons.clear()
            mHost.onLayoutModified(true)
            EditorialUi.showToast(ctx, R.string.hud_overlay_layout_cleared)
        }
        EditorialUi.addSectionEndRule(root)

        mHost.hideInspector()
        dialog.show()
        dialog.window?.setLayout(dp(if (isLandscape) 460 else 350), ViewGroup.LayoutParams.WRAP_CONTENT)
    }

    private fun showAddWidgetChooser() {
        val ctx = mHost.getContext()
        val root = LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(20), dp(18), dp(20), dp(18))
        }

        root.addView(View(ctx).apply {
            setBackgroundColor(ctx.getColor(R.color.violet))
        }, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(3)).apply {
            bottomMargin = dp(10)
        })

        root.addView(TextView(ctx).apply {
            setText(R.string.hud_overlay_add_widget_title)
            setTextColor(ctx.getColor(R.color.ink))
            textSize = 17f
            setTypeface(Typeface.SERIF, Typeface.BOLD)
            setPadding(0, 0, 0, dp(12))
        })

        val dialog = AlertDialog.Builder(ctx).setView(root).create()
        dialog.window?.setBackgroundDrawableResource(R.drawable.bg_editorial_popup)

        val row1 = LinearLayout(ctx).apply {
            orientation = LinearLayout.HORIZONTAL
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply { bottomMargin = dp(8) }
        }
        val row2 = LinearLayout(ctx).apply {
            orientation = LinearLayout.HORIZONTAL
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            )
        }

        fun addCard(row: LinearLayout, titleRes: Int, subRes: Int, kind: HudButton.WidgetKind, hasLeftMargin: Boolean) {
            val card = createWidgetChoiceCard(ctx, ctx.getString(titleRes), ctx.getString(subRes)) {
                dialog.dismiss()
                if (mHost.isEditMode()) addWidgetOfKind(kind)
            }
            row.addView(card, LinearLayout.LayoutParams(0, dp(58), 1f).apply {
                if (hasLeftMargin) leftMargin = dp(8)
            })
        }

        addCard(row1, R.string.hud_editor_widget_key, R.string.hud_editor_widget_standard, HudButton.WidgetKind.KEY, false)
        addCard(row1, R.string.hud_editor_widget_dpad, R.string.hud_editor_widget_directional, HudButton.WidgetKind.DPAD, true)
        addCard(row1, R.string.hud_editor_widget_touchpad, R.string.hud_editor_widget_mouse_trackpad, HudButton.WidgetKind.TOUCHPAD, true)

        addCard(row2, R.string.hud_editor_widget_slider, R.string.hud_editor_widget_scrollbar, HudButton.WidgetKind.SCROLLBAR, false)
        addCard(row2, R.string.hud_editor_widget_gesture, R.string.hud_editor_widget_swipe, HudButton.WidgetKind.SUPER_GESTURE, true)
        addCard(row2, R.string.hud_editor_widget_group, R.string.hud_editor_widget_container, HudButton.WidgetKind.GROUP, true)

        root.addView(row1)
        root.addView(row2)

        dialog.show()
        val isLandscape = ctx.resources.configuration.orientation == Configuration.ORIENTATION_LANDSCAPE
        dialog.window?.setLayout(dp(if (isLandscape) 440 else 340), ViewGroup.LayoutParams.WRAP_CONTENT)
    }

    private fun createWidgetChoiceCard(ctx: Context, title: String, subtitle: String, onClick: () -> Unit): View {
        return LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER
            setBackgroundResource(R.drawable.bg_editorial_card)
            setPadding(dp(6), dp(8), dp(6), dp(8))
            isClickable = true
            setOnClickListener { onClick() }

            addView(TextView(ctx).apply {
                text = title
                setTextColor(ctx.getColor(R.color.ink))
                textSize = 12f
                typeface = Typeface.DEFAULT_BOLD
                gravity = Gravity.CENTER
                isSingleLine = true
            })
            addView(TextView(ctx).apply {
                text = subtitle
                setTextColor(ctx.getColor(R.color.ink_muted))
                textSize = 9.5f
                gravity = Gravity.CENTER
                isSingleLine = true
                setPadding(0, dp(2), 0, 0)
            })
        }
    }

    private fun addWidgetOfKind(kind: HudButton.WidgetKind) {
        val ctx = mHost.getContext()
        val b = HudButton().apply {
            when (kind) {
                HudButton.WidgetKind.KEY -> {
                    label = ctx.getString(R.string.hud_overlay_label_key)
                    action = HudAction.key(1)
                    posXPercent = 0.5f
                    posYPercent = 0.4f
                }
                HudButton.WidgetKind.SUPER_GESTURE -> {
                    widgetType = HudButton.WIDGET_SUPER_GESTURE
                    label = ctx.getString(R.string.hud_overlay_label_super)
                    widthDp = 58
                    heightDp = 58
                    cornerRadiusDp = 29
                    posXPercent = 0.5f
                    posYPercent = 0.5f
                }
                HudButton.WidgetKind.TRACKPOINT -> {
                    widgetType = HudButton.WIDGET_TRACKPOINT
                    label = ctx.getString(R.string.hud_overlay_label_mouse)
                    widthDp = 60
                    heightDp = 60
                    cornerRadiusDp = 30
                    posXPercent = 0.2f
                    posYPercent = 0.5f
                }
                HudButton.WidgetKind.TOUCHPAD -> {
                    widgetType = HudButton.WIDGET_TOUCHPAD
                    label = ctx.getString(R.string.hud_overlay_label_touchpad)
                    widthDp = 92
                    heightDp = 92
                    cornerRadiusDp = 18
                    posXPercent = 0.85f
                    posYPercent = 0.65f
                }
                HudButton.WidgetKind.SCROLLBAR -> {
                    widgetType = HudButton.WIDGET_SCROLLBAR
                    label = ctx.getString(R.string.hud_overlay_label_scroll)
                    trackpointMode = "vertical"
                    widthDp = 34
                    heightDp = 130
                    cornerRadiusDp = 17
                    posXPercent = 0.95f
                    posYPercent = 0.5f
                }
                HudButton.WidgetKind.DPAD -> {
                    widgetType = HudButton.WIDGET_DPAD
                    label = ctx.getString(R.string.hud_overlay_label_dpad)
                    widthDp = 130
                    heightDp = 130
                    cornerRadiusDp = 65
                    posXPercent = 0.15f
                    posYPercent = 0.6f
                }
                HudButton.WidgetKind.GROUP -> {
                    widgetType = HudButton.WIDGET_GROUP
                    label = ctx.getString(R.string.hud_widget_group)
                    widthDp = 180
                    heightDp = 120
                    cornerRadiusDp = 14
                    padDp = 8
                    opacity = 0.25f
                    posXPercent = 0.5f
                    posYPercent = 0.5f
                }
            }
        }
        avoidOverlap(b)
        mHost.getActiveLayout().floatingButtons.add(b)
        mHost.onWidgetAdded(b)
    }

    private fun avoidOverlap(widget: HudButton) {
        val layout = mHost.getActiveLayout()
        val step = 0.09f
        repeat(30) {
            val clash = layout.floatingButtons.any { other ->
                other !== widget &&
                    kotlin.math.abs(other.posXPercent - widget.posXPercent) < 0.02f &&
                    kotlin.math.abs(other.posYPercent - widget.posYPercent) < 0.02f
            }
            if (!clash) return
            widget.posXPercent += step
            if (widget.posXPercent > 0.94f) {
                widget.posXPercent = 0.14f
                widget.posYPercent = minOf(0.92f, widget.posYPercent + step)
            }
        }
    }

    private fun createToolButton(label: String, iconId: String?): View {
        val ctx = mHost.getContext()
        if (iconId.isNullOrEmpty()) {
            return EditorialUi.createCompactButton(ctx, label, R.style.EditorialButtonSecondary).apply {
                textSize = 11f
                setPadding(dp(8), dp(4), dp(8), dp(4))
            }
        }

        val ink = ctx.getColor(R.color.ink)
        val violet = ctx.getColor(R.color.violet)
        val rule = ctx.getColor(R.color.rule)

        return object : View(ctx) {
            private val mPaint = Paint(Paint.ANTI_ALIAS_FLAG)

            override fun onDraw(canvas: Canvas) {
                super.onDraw(canvas)
                val activeIcon = (tag as? String) ?: iconId
                val isExit = context.getString(R.string.hud_overlay_toolbar_exit) == label
                mPaint.color = if (isExit) violet else ink
                val density = resources.displayMetrics.density
                val iconSize = 18f * density
                HudVectorIcons.drawIcon(canvas, activeIcon, width * 0.5f, height * 0.5f, iconSize, mPaint)

                if (HudVectorIcons.ICON_SNAP == iconId) {
                    mPaint.style = Paint.Style.FILL
                    mPaint.color = if (mHost.isSnapEnabled()) violet else rule
                    canvas.drawRect(
                        width - 7f * density, 3f * density,
                        width - 3f * density, 7f * density, mPaint
                    )
                }
            }
        }.apply {
            contentDescription = label
            tag = iconId
            isClickable = true
            setBackgroundResource(R.drawable.bg_editorial_card)
        }
    }

    private fun dp(valDp: Int): Int = EditorialUi.dp(mHost.getContext(), valDp.toFloat())

    companion object {
        @JvmStatic
        fun updateToolbarButtonIcon(buttonView: View?, newIconId: String, contentDescription: String) {
            buttonView ?: return
            buttonView.contentDescription = contentDescription
            buttonView.tag = newIconId
            buttonView.invalidate()
        }
    }
}
