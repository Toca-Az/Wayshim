package com.wayshim.consumer.hud

import android.content.Context
import android.graphics.Color
import android.graphics.Typeface
import android.text.TextUtils
import android.view.View
import android.widget.Button
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.SeekBar
import android.widget.Switch
import android.widget.TextView
import com.wayshim.consumer.EditorialUi
import com.wayshim.consumer.R
import kotlin.math.roundToInt

/** Style tab (Opacity, Haptics, Colors, Border, Control Style) for [HudPropertyInspectorView]. */
internal class InspectorStyleTab(
    ctx: Context,
    private val mHost: HudPropertyInspectorView
) {
    val view: ScrollView
    private val mOpacitySeekBar = SeekBar(ctx)
    private val mOpacityBadge = HudInspectorUi.createBadgeTextView(ctx, "85% ✎")
    private val mBorderWidthSeekBar = SeekBar(ctx)
    private val mBorderWidthBadge = HudInspectorUi.createBadgeTextView(ctx, "1dp ✎")
    private val mHapticSwitch: Switch
    private val mStyleVariantSection: LinearLayout
    private val mStyleVariantRow: LinearLayout

    init {
        val content = HudInspectorUi.createTabContent(ctx)

        content.addView(HudInspectorUi.createSliderRow(
            ctx, mHost, ctx.getString(R.string.hud_editor_opacity), mOpacitySeekBar, mOpacityBadge,
            0, 100, "%"
        ) { value ->
            mHost.activeButton()?.let { b ->
                b.opacity = value / 100f
                mHost.notifyModelChanged()
            }
        })

        mHapticSwitch = EditorialUi.createSwitch(ctx, false) { _, checked ->
            val b = mHost.activeButton()
            if (mHost.isProgrammaticChange() || b == null) return@createSwitch
            b.hapticEnabled = checked
            mHost.notifyModelChanged()
        }.apply {
            setText(R.string.hud_haptic_feedback)
            setTextColor(HudInspectorUi.COLOR_INK)
            textSize = 12f
            setTypeface(Typeface.DEFAULT_BOLD)
            setPadding(0, HudInspectorUi.dp(ctx, 10f), 0, HudInspectorUi.dp(ctx, 10f))
        }
        content.addView(mHapticSwitch)

        content.addView(HudInspectorUi.createSectionHeader(ctx, ctx.getString(R.string.hud_editor_background_color)))
        content.addView(HudInspectorUi.createColorSwatchRow(
            ctx, mHost,
            intArrayOf(HudButton.DEFAULT_BG_COLOR, 0xCC22252C.toInt(), 0xBA525866.toInt(), 0xCCF5F2F8.toInt(), 0xCC5B1987.toInt()),
            28, 10, false
        ) { b, c -> b.bgColor = c })

        content.addView(HudInspectorUi.createSliderRow(
            ctx, mHost, ctx.getString(R.string.hud_editor_border_stroke), mBorderWidthSeekBar, mBorderWidthBadge,
            0, 10, "dp"
        ) { value ->
            mHost.activeButton()?.let { b ->
                b.borderStrokeWidthDp = value
                mHost.notifyModelChanged()
            }
        })

        content.addView(HudInspectorUi.createSectionHeader(ctx, ctx.getString(R.string.hud_editor_border_color)))
        content.addView(HudInspectorUi.createColorSwatchRow(
            ctx, mHost,
            intArrayOf(HudButton.DEFAULT_BORDER_COLOR, 0xFFFFFFFF.toInt(), 0xCC121212.toInt(), HudButton.DEFAULT_ACTIVE_COLOR, 0xFFA39CB8.toInt(), 0x00000000),
            26, 8, true
        ) { b, c -> b.borderColor = c })

        mStyleVariantRow = createStyleVariantsRow(ctx)
        mStyleVariantSection = LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            addView(HudInspectorUi.createSectionHeader(ctx, ctx.getString(R.string.hud_editor_control_style)))
            addView(mStyleVariantRow)
        }
        content.addView(mStyleVariantSection)

        view = HudInspectorUi.createTabScrollView(ctx, content)
    }

    fun bind(b: HudButton) {
        HudInspectorUi.syncSliderAndBadge(mOpacitySeekBar, mOpacityBadge, (b.opacity * 100f).roundToInt(), 0, "%")
        HudInspectorUi.syncSliderAndBadge(mBorderWidthSeekBar, mBorderWidthBadge, b.borderStrokeWidthDp, 0, "dp")
        mHapticSwitch.isChecked = b.hapticEnabled

        val hasStyleVariant = HudButton.WIDGET_DPAD == b.widgetType ||
            HudButton.WIDGET_TOUCHPAD == b.widgetType ||
            HudButton.WIDGET_SCROLLBAR == b.widgetType
        mStyleVariantSection.visibility = if (hasStyleVariant) View.VISIBLE else View.GONE
        updateStyleVariantButtons(b)
    }

    private fun createStyleVariantsRow(ctx: Context): LinearLayout {
        val row = LinearLayout(ctx).apply {
            orientation = LinearLayout.HORIZONTAL
            setPadding(0, HudInspectorUi.dp(ctx, 4f), 0, HudInspectorUi.dp(ctx, 4f))
        }
        val variants = arrayOf(
            ctx.getString(R.string.hud_editor_style_flat),
            ctx.getString(R.string.hud_editor_style_bevel),
            ctx.getString(R.string.hud_editor_style_glass)
        )
        variants.forEachIndexed { varIdx, title ->
            val b = EditorialUi.createCompactButton(ctx, title, R.style.EditorialButtonSecondary).apply {
                textSize = 10.5f
                isSingleLine = true
                ellipsize = TextUtils.TruncateAt.END
                minHeight = HudInspectorUi.dp(ctx, 32f)
                setPadding(
                    HudInspectorUi.dp(ctx, 6f), HudInspectorUi.dp(ctx, 4f),
                    HudInspectorUi.dp(ctx, 6f), HudInspectorUi.dp(ctx, 4f)
                )
                setOnClickListener {
                    mHost.activeButton()?.let { active ->
                        active.styleVariant = varIdx
                        mHost.notifyModelChanged()
                        updateStyleVariantButtons(active)
                    }
                }
            }
            row.addView(b, LinearLayout.LayoutParams(0, HudInspectorUi.dp(ctx, 34f), 1f).apply {
                if (varIdx > 0) leftMargin = HudInspectorUi.dp(ctx, 6f)
            })
        }
        return row
    }

    private fun updateStyleVariantButtons(activeBtn: HudButton) {
        val sel = activeBtn.styleVariant
        for (i in 0 until mStyleVariantRow.childCount) {
            val btn = mStyleVariantRow.getChildAt(i) as? Button ?: continue
            val active = i == sel
            btn.setBackgroundResource(if (active) R.drawable.btn_editorial_primary else R.drawable.btn_editorial_secondary)
            btn.setTextColor(if (active) Color.WHITE else HudInspectorUi.COLOR_INK)
        }
    }
}
