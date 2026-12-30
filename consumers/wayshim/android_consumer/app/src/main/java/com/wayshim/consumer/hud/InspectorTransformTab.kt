package com.wayshim.consumer.hud

import android.content.Context
import android.graphics.Typeface
import android.view.View
import android.widget.ScrollView
import android.widget.SeekBar
import android.widget.TextView
import com.wayshim.consumer.R

/** Transform tab (Width, Height, Corner Radius, Corner Shape) for [HudPropertyInspectorView]. */
internal class InspectorTransformTab(
    ctx: Context,
    host: HudPropertyInspectorView,
    aspectRatioLocked: Boolean
) {
    val view: ScrollView
    private val mHeightRow: View
    private val mWidthSeekBar = SeekBar(ctx)
    private val mWidthBadge = HudInspectorUi.createBadgeTextView(ctx, "75px ✎")
    private val mHeightSeekBar = SeekBar(ctx)
    private val mHeightBadge = HudInspectorUi.createBadgeTextView(ctx, "75px ✎")
    private val mCornerRow: View
    private val mCornerSeekBar = SeekBar(ctx)
    private val mCornerBadge = HudInspectorUi.createBadgeTextView(ctx, "8dp ✎")
    private val mShapeTitle: TextView
    private val mShapePickerView: HudCornerShapePickerView

    init {
        val content = HudInspectorUi.createTabContent(ctx)

        content.addView(HudInspectorUi.createSliderRow(
            ctx, host, ctx.getString(R.string.hud_editor_width), mWidthSeekBar, mWidthBadge,
            HudInspectorUi.SIZE_MIN_DP, HudInspectorUi.SIZE_MAX_DP, "px"
        ) { value ->
            val b = host.activeButton() ?: return@createSliderRow
            b.widthDp = value
            if (aspectRatioLocked || HudButton.WIDGET_DPAD == b.widgetType) {
                b.heightDp = value
                HudInspectorUi.syncSliderAndBadge(mHeightSeekBar, mHeightBadge, value, HudInspectorUi.SIZE_MIN_DP, "px")
            }
            host.notifyModelChanged()
        })

        mHeightRow = HudInspectorUi.createSliderRow(
            ctx, host, ctx.getString(R.string.hud_editor_height), mHeightSeekBar, mHeightBadge,
            HudInspectorUi.SIZE_MIN_DP, HudInspectorUi.SIZE_MAX_DP, "px"
        ) { value ->
            val b = host.activeButton() ?: return@createSliderRow
            b.heightDp = value
            if (aspectRatioLocked || HudButton.WIDGET_DPAD == b.widgetType) {
                b.widthDp = value
                HudInspectorUi.syncSliderAndBadge(mWidthSeekBar, mWidthBadge, value, HudInspectorUi.SIZE_MIN_DP, "px")
            }
            host.notifyModelChanged()
        }
        content.addView(mHeightRow)

        mCornerRow = HudInspectorUi.createSliderRow(
            ctx, host, ctx.getString(R.string.hud_editor_corner_radius), mCornerSeekBar, mCornerBadge,
            0, 50, "dp"
        ) { value ->
            host.activeButton()?.let { b ->
                b.cornerRadiusDp = value
                host.notifyModelChanged()
            }
        }
        content.addView(mCornerRow)

        mShapeTitle = TextView(ctx).apply {
            text = ctx.getString(R.string.hud_editor_corner_shape)
            setTextColor(HudInspectorUi.COLOR_INK)
            textSize = 12f
            setTypeface(Typeface.SERIF, Typeface.BOLD)
            setPadding(0, HudInspectorUi.dp(ctx, 8f), 0, HudInspectorUi.dp(ctx, 4f))
        }
        content.addView(mShapeTitle)

        mShapePickerView = HudCornerShapePickerView(ctx).apply {
            setOnShapeSelectedListener { shape ->
                host.activeButton()?.let { b ->
                    b.cornerShape = shape
                    host.notifyModelChanged()
                }
            }
        }
        content.addView(mShapePickerView)

        view = HudInspectorUi.createTabScrollView(ctx, content)
    }

    fun adaptColumns(wide: Boolean) = mShapePickerView.setColumnCountForOrientation(wide)

    fun bind(b: HudButton) {
        val sizeMax = HudInspectorUi.sizeMaxDp(b)
        mWidthSeekBar.max = sizeMax - HudInspectorUi.SIZE_MIN_DP
        mHeightSeekBar.max = sizeMax - HudInspectorUi.SIZE_MIN_DP
        HudInspectorUi.syncSliderAndBadge(mWidthSeekBar, mWidthBadge, b.widthDp, HudInspectorUi.SIZE_MIN_DP, "px")
        HudInspectorUi.syncSliderAndBadge(mHeightSeekBar, mHeightBadge, b.heightDp, HudInspectorUi.SIZE_MIN_DP, "px")
        HudInspectorUi.syncSliderAndBadge(mCornerSeekBar, mCornerBadge, b.cornerRadiusDp, 0, "dp")

        val isDpad = HudButton.WIDGET_DPAD == b.widgetType
        val vis = if (isDpad) View.GONE else View.VISIBLE
        mCornerRow.visibility = vis
        mShapeTitle.visibility = vis
        mShapePickerView.visibility = vis
        mHeightRow.visibility = vis
        mShapePickerView.selectedShape = if (b.cornerShape > 0) b.cornerShape else HudButton.CORNER_ALL
    }
}
