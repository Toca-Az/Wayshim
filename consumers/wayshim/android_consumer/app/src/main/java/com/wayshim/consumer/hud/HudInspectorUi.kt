package com.wayshim.consumer.hud

import android.app.AlertDialog
import android.content.Context
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.text.InputType
import android.text.TextUtils
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.Button
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.SeekBar
import android.widget.TextView
import com.wayshim.consumer.EditorialUi
import com.wayshim.consumer.R
import kotlin.math.roundToInt

/** Shared UI builders and formatting helpers for [HudPropertyInspectorView] tabs. */
internal object HudInspectorUi {
    const val COLOR_BODY_BG = 0xFFFFFFFF.toInt()
    const val COLOR_TAB_ACTIVE = 0xFF5B1987.toInt()
    const val COLOR_TEXT_MUTED = 0xFF4A4256.toInt()
    const val COLOR_DIVIDER = 0xFFD9D9D9.toInt()
    const val COLOR_INK = 0xFF121212.toInt()
    const val COLOR_NESTED = 0xFFF5F2F8.toInt()

    const val SIZE_MAX_DP = 240
    const val GROUP_SIZE_MAX_DP = 480
    const val SIZE_MIN_DP = 20

    interface Host {
        fun activeButton(): HudButton?
        fun isProgrammaticChange(): Boolean
        fun notifyModelChanged()
        fun onPickAction(slot: Int)
        fun onSliderDragStart()
        fun onSliderDragEnd()
    }

    fun interface ValueConsumer {
        fun accept(valInt: Int)
    }

    fun interface ColorPickAction {
        fun apply(button: HudButton, color: Int)
    }

    @JvmStatic
    fun dp(ctx: Context, value: Float): Int =
        (value * ctx.resources.displayMetrics.density).roundToInt()

    @JvmStatic
    fun sizeMaxDp(b: HudButton?): Int =
        if (b != null && HudButton.WIDGET_GROUP == b.widgetType) GROUP_SIZE_MAX_DP else SIZE_MAX_DP

    @JvmStatic
    fun createTabScrollView(ctx: Context, content: LinearLayout): ScrollView = ScrollView(ctx).apply {
        isVerticalScrollBarEnabled = true
        isScrollbarFadingEnabled = false
        scrollBarStyle = View.SCROLLBARS_INSIDE_INSET
        setVerticalScrollbarThumbDrawable(GradientDrawable().apply {
            shape = GradientDrawable.RECTANGLE
            cornerRadius = dp(ctx, 4f).toFloat()
            setColor(COLOR_TAB_ACTIVE)
            setSize(dp(ctx, 4f), dp(ctx, 40f))
        })
        addView(content)
    }

    @JvmStatic
    fun createTabContent(ctx: Context): LinearLayout = LinearLayout(ctx).apply {
        orientation = LinearLayout.VERTICAL
        setPadding(0, 0, dp(ctx, 14f), 0)
    }

    @JvmStatic
    fun createSectionHeader(ctx: Context, title: String): TextView = TextView(ctx).apply {
        text = title
        setTextColor(COLOR_TEXT_MUTED)
        textSize = 10.5f
        setTypeface(Typeface.SERIF, Typeface.BOLD)
        setPadding(0, dp(ctx, 10f), 0, dp(ctx, 4f))
    }

    @JvmStatic
    fun createBadgeTextView(ctx: Context, defaultText: String): TextView = TextView(ctx).apply {
        text = defaultText
        textSize = 11f
        setTypeface(Typeface.MONOSPACE, Typeface.BOLD)
        fontFeatureSettings = "tnum"
        setTextColor(COLOR_TAB_ACTIVE)
        gravity = Gravity.CENTER
        setBackgroundResource(R.drawable.bg_editorial_card)
        setPadding(dp(ctx, 8f), dp(ctx, 2f), dp(ctx, 8f), dp(ctx, 2f))
        layoutParams = LinearLayout.LayoutParams(dp(ctx, 76f), dp(ctx, 26f))
    }

    @JvmStatic
    fun createSliderRow(
        ctx: Context,
        host: Host,
        label: String,
        bar: SeekBar,
        badge: TextView,
        min: Int,
        max: Int,
        unit: String,
        consumer: ValueConsumer
    ): View {
        val row = LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(0, dp(ctx, 4f), 0, dp(ctx, 6f))
        }
        val top = LinearLayout(ctx).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        val lbl = TextView(ctx).apply {
            text = label
            setTextColor(COLOR_INK)
            textSize = 12.5f
            setTypeface(Typeface.DEFAULT_BOLD)
        }
        top.addView(lbl, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        top.addView(badge, LinearLayout.LayoutParams(dp(ctx, 76f), dp(ctx, 26f)).apply {
            rightMargin = dp(ctx, 8f)
        })
        row.addView(top)

        badge.isClickable = true
        badge.setOnClickListener { showNumberInputDialog(ctx, label, min, max, unit, bar, badge, consumer) }

        bar.setPadding(dp(ctx, 6f), dp(ctx, 6f), dp(ctx, 6f), dp(ctx, 6f))
        bar.thumbOffset = 0
        bar.splitTrack = false
        bar.progressDrawable = ctx.getDrawable(R.drawable.seekbar_editorial_track)
        bar.thumb = ctx.getDrawable(R.drawable.seekbar_editorial_thumb)
        bar.max = max - min
        bar.setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
            override fun onStartTrackingTouch(seekBar: SeekBar) = host.onSliderDragStart()
            override fun onProgressChanged(seekBar: SeekBar, progress: Int, fromUser: Boolean) {
                if (fromUser) {
                    host.onSliderDragStart()
                    val v = min + progress
                    badge.text = "$v$unit ✎"
                    consumer.accept(v)
                }
            }
            override fun onStopTrackingTouch(seekBar: SeekBar) = host.onSliderDragEnd()
        })

        row.addView(bar)
        return row
    }

    @JvmStatic
    fun showNumberInputDialog(
        ctx: Context,
        label: String,
        min: Int,
        max: Int,
        unit: String,
        bar: SeekBar,
        badge: TextView,
        consumer: ValueConsumer
    ) {
        val root = LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundResource(R.drawable.bg_editorial_popup)
            setPadding(dp(ctx, 20f), dp(ctx, 18f), dp(ctx, 20f), dp(ctx, 16f))
        }
        root.addView(
            View(ctx).apply { setBackgroundColor(ctx.getColor(R.color.violet)) },
            LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(ctx, 3f)).apply {
                bottomMargin = dp(ctx, 10f)
            }
        )
        root.addView(TextView(ctx).apply {
            text = ctx.getString(R.string.hud_editor_set_value, label)
            setTextColor(ctx.getColor(R.color.ink))
            textSize = 16f
            setTypeface(Typeface.SERIF, Typeface.BOLD)
            setPadding(0, 0, 0, dp(ctx, 10f))
        })

        val input = EditText(ctx).apply {
            inputType = InputType.TYPE_CLASS_NUMBER
            setText((min + bar.progress).toString())
            setSelectAllOnFocus(true)
            setTextColor(ctx.getColor(R.color.ink))
            textSize = 16f
            setTypeface(Typeface.MONOSPACE, Typeface.BOLD)
            fontFeatureSettings = "tnum"
            gravity = Gravity.CENTER
            setBackgroundResource(R.drawable.bg_editorial_input)
            setPadding(dp(ctx, 10f), dp(ctx, 8f), dp(ctx, 10f), dp(ctx, 8f))
        }
        root.addView(input)

        root.addView(TextView(ctx).apply {
            text = ctx.getString(R.string.hud_editor_range, min, max, unit)
            setTextColor(ctx.getColor(R.color.smoke))
            textSize = 11f
            typeface = Typeface.MONOSPACE
            gravity = Gravity.CENTER
            setPadding(0, dp(ctx, 6f), 0, dp(ctx, 14f))
        })

        val btnRow = LinearLayout(ctx).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.END or Gravity.CENTER_VERTICAL
        }
        val dialog = AlertDialog.Builder(ctx).setView(root).create()
        dialog.window?.setBackgroundDrawableResource(R.drawable.bg_editorial_popup)

        val btnCancel = EditorialUi.createTextAction(ctx, ctx.getString(R.string.hud_overlay_cancel)) {
            dialog.dismiss()
        }.apply { setTextColor(ctx.getColor(R.color.smoke)) }
        btnRow.addView(btnCancel, LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT
        ).apply { marginEnd = dp(ctx, 14f) })

        val btnOk = EditorialUi.createCompactButton(
            ctx, ctx.getString(R.string.hud_editor_apply), R.style.EditorialButtonPrimary
        ).apply {
            setOnClickListener {
                input.text.toString().trim().toIntOrNull()?.let { parsed ->
                    val v = parsed.coerceIn(min, max)
                    bar.progress = v - min
                    badge.text = "$v$unit ✎"
                    consumer.accept(v)
                }
                dialog.dismiss()
            }
        }
        btnRow.addView(btnOk, LinearLayout.LayoutParams(0, dp(ctx, 34f), 1f).apply { leftMargin = dp(ctx, 8f) })

        root.addView(btnRow)
        dialog.show()
        dialog.window?.setLayout(dp(ctx, 260f), ViewGroup.LayoutParams.WRAP_CONTENT)
    }

    @JvmStatic
    fun createBadgeButton(ctx: Context, label: String): Button =
        EditorialUi.createCompactButton(ctx, label, R.style.EditorialButtonSecondary).apply {
            textSize = 11.5f
            setPadding(dp(ctx, 12f), 0, dp(ctx, 12f), 0)
            minHeight = 0
            minimumHeight = 0
            gravity = Gravity.START or Gravity.CENTER_VERTICAL
            isSingleLine = true
            ellipsize = TextUtils.TruncateAt.END
            layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(ctx, 36f)).apply {
                setMargins(0, dp(ctx, 2f), 0, dp(ctx, 6f))
            }
        }

    @JvmStatic
    fun createColorSwatchRow(
        ctx: Context,
        host: Host,
        colors: IntArray,
        sizeDp: Int,
        marginDp: Int,
        mapZeroToHint: Boolean,
        onPick: ColorPickAction
    ): LinearLayout {
        val row = LinearLayout(ctx).apply {
            orientation = LinearLayout.HORIZONTAL
            setPadding(0, dp(ctx, 4f), 0, dp(ctx, 4f))
        }
        for (c in colors) {
            val dot = View(ctx).apply {
                background = GradientDrawable().apply {
                    shape = GradientDrawable.OVAL
                    setColor(if (mapZeroToHint && c == 0) 0x22FFFFFF else c)
                    setStroke(dp(ctx, 1f), Color.WHITE)
                }
                setOnClickListener {
                    host.activeButton()?.let { active ->
                        onPick.apply(active, c)
                        host.notifyModelChanged()
                    }
                }
            }
            row.addView(dot, LinearLayout.LayoutParams(dp(ctx, sizeDp.toFloat()), dp(ctx, sizeDp.toFloat())).apply {
                rightMargin = dp(ctx, marginDp.toFloat())
            })
        }
        return row
    }

    @JvmStatic
    fun syncSliderAndBadge(bar: SeekBar, badge: TextView, value: Int, min: Int, unit: String) {
        bar.progress = value - min
        badge.text = "$value$unit ✎"
    }

    @JvmStatic
    fun formatActionBadge(ctx: Context, a: HudAction?): String {
        if (a == null) return ctx.getString(R.string.hud_none)
        return when (a.type) {
            HudAction.TYPE_KEY, HudAction.TYPE_MODIFIER ->
                if (a.code > 0) HudPropertyInspectorView.labelForEvdev(ctx, a.code)
                else ctx.getString(R.string.hud_unassigned)
            HudAction.TYPE_COMBO ->
                if (a.comboKeys.isEmpty()) ctx.getString(R.string.hud_editor_empty_combo)
                else a.comboKeys.joinToString(" + ") { HudPropertyInspectorView.labelForEvdev(ctx, it) }
            HudAction.TYPE_TEXT ->
                a.text.ifEmpty { ctx.getString(R.string.hud_editor_text) }
            HudAction.TYPE_SYSTEM ->
                ctx.getString(R.string.hud_system_action, systemActionLabel(ctx, a.systemCommand))
            else ->
                if (a.code > 0) HudPropertyInspectorView.labelForEvdev(ctx, a.code)
                else ctx.getString(R.string.hud_editor_configured)
        }
    }

    private fun systemActionLabel(ctx: Context, command: String?): String {
        if (command == null) return ctx.getString(R.string.hud_none)
        val label = when (command) {
            "toggle_ime" -> R.string.hud_system_soft_keyboard
            "toggle_vk" -> R.string.hud_system_virtual_keyboard
            "toggle_hud_hidden" -> R.string.hud_system_toggle_hud_hidden
            "open_settings" -> R.string.hud_system_settings
            "clipboard_push" -> R.string.hud_system_clip_push
            "clipboard_pull" -> R.string.hud_system_clip_pull
            "mouse_left" -> R.string.hud_system_mouse_left
            "mouse_right" -> R.string.hud_system_mouse_right
            "mouse_middle" -> R.string.hud_system_mouse_middle
            "mouse_scroll_up" -> R.string.hud_system_scroll_up
            "mouse_scroll_down" -> R.string.hud_system_scroll_down
            "switch_layout_1" -> R.string.hud_layout_1
            "switch_layout_2" -> R.string.hud_layout_2
            "switch_layout_3" -> R.string.hud_layout_3
            else -> return command
        }
        return ctx.getString(label)
    }
}
