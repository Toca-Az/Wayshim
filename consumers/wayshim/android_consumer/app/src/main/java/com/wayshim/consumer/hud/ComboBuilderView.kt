package com.wayshim.consumer.hud

import android.content.Context
import android.content.res.Configuration
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.view.Gravity
import android.view.ViewGroup
import android.widget.Button
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import com.wayshim.consumer.EditorialUi
import com.wayshim.consumer.R

/**
 * Free-form combo builder emitting up to three keys as a [HudAction.combo].
 */
class ComboBuilderView {
    fun interface OnComboBuiltListener {
        fun onComboBuilt(action: HudAction)
    }

    private val mSlotCodes = IntArray(MAX_SLOTS)
    private var mActiveSlot = 0
    private val mSlotLabels = arrayOfNulls<TextView>(MAX_SLOTS)
    private var mListener: OnComboBuiltListener? = null

    private fun buildCandidateKeys(): List<HudKeyPickerDialog.KeyEntry> = buildList {
        add(HudKeyPickerDialog.KeyEntry("CTRL", HudAction.key(29)))
        add(HudKeyPickerDialog.KeyEntry("ALT", HudAction.key(56)))
        add(HudKeyPickerDialog.KeyEntry("SUPER", HudAction.key(125)))
        add(HudKeyPickerDialog.KeyEntry("SHIFT", HudAction.key(42)))

        val navAndEdit = arrayOf(
            "UP" to 103, "DOWN" to 108, "LEFT" to 105, "RIGHT" to 106,
            "HOME" to 102, "END" to 107, "PGUP" to 104, "PGDN" to 109,
            "ESC" to 1, "TAB" to 15, "ENTER" to 28, "SPACE" to 57, "BKSP" to 14, "DEL" to 111
        )
        for ((lbl, code) in navAndEdit) add(HudKeyPickerDialog.KeyEntry(lbl, HudAction.key(code)))

        HudKeyPickerDialog.letterCodes.forEachIndexed { i, code ->
            add(HudKeyPickerDialog.KeyEntry(('A' + i).toString(), HudAction.key(code)))
        }
        HudKeyPickerDialog.numCodes.forEachIndexed { d, code ->
            add(HudKeyPickerDialog.KeyEntry(d.toString(), HudAction.key(code)))
        }
        HudKeyPickerDialog.fCodes.forEachIndexed { i, code ->
            add(HudKeyPickerDialog.KeyEntry("F${i + 1}", HudAction.key(code)))
        }
        HudKeyPickerDialog.punctLabels.forEachIndexed { i, lbl ->
            add(HudKeyPickerDialog.KeyEntry(lbl, HudAction.key(HudKeyPickerDialog.punctCodes[i])))
        }
    }

    fun clear() {
        for (i in 0 until MAX_SLOTS) {
            mSlotCodes[i] = 0
            mSlotLabels[i]?.let { it.text = slotLabel(it.context, i + 1) }
        }
        mActiveSlot = 0
        refreshActiveSlot()
    }

    fun clearSlot(index: Int) {
        if (index !in 0 until MAX_SLOTS) return
        mSlotCodes[index] = 0
        mSlotLabels[index]?.let { it.text = slotLabel(it.context, index + 1) }
        mActiveSlot = index
        refreshActiveSlot()
    }

    fun setSlot(index: Int, keycode: Int) {
        if (index !in 0 until MAX_SLOTS) return
        mSlotCodes[index] = keycode
        mSlotLabels[index]?.let { it.text = labelFor(it.context, keycode) }
        val next = (0 until MAX_SLOTS).firstOrNull { mSlotCodes[it] == 0 }
        mActiveSlot = next ?: ((index + 1) % MAX_SLOTS)
        refreshActiveSlot()
    }

    fun setActiveSlot(index: Int) {
        if (index !in 0 until MAX_SLOTS) return
        mActiveSlot = index
        refreshActiveSlot()
    }

    private fun refreshActiveSlot() {
        for (i in 0 until MAX_SLOTS) {
            val tv = mSlotLabels[i] ?: continue
            val ctx = tv.context
            when {
                i == mActiveSlot -> {
                    tv.background = GradientDrawable().apply {
                        cornerRadius = dp(ctx, 8).toFloat()
                        setColor(0xFFA39CB8.toInt())
                    }
                    tv.setTextColor(Color.WHITE)
                    tv.setTypeface(Typeface.DEFAULT_BOLD)
                }
                mSlotCodes[i] != 0 -> {
                    tv.background = GradientDrawable().apply {
                        cornerRadius = dp(ctx, 8).toFloat()
                        setColor(0xFF484848.toInt())
                        setStroke(dp(ctx, 1), 0xFFA39CB8.toInt())
                    }
                    tv.setTextColor(Color.WHITE)
                    tv.setTypeface(Typeface.DEFAULT)
                }
                else -> {
                    tv.background = GradientDrawable().apply {
                        cornerRadius = dp(ctx, 8).toFloat()
                        setColor(0xFF2E2E2E.toInt())
                        setStroke(dp(ctx, 1), 0x33FFFFFF)
                    }
                    tv.setTextColor(0xFF888888.toInt())
                    tv.setTypeface(Typeface.DEFAULT)
                }
            }
        }
    }

    private fun labelFor(ctx: Context, keycode: Int): String =
        if (keycode == 0) slotLabel(ctx, mActiveSlot + 1)
        else HudPropertyInspectorView.labelForEvdev(ctx, keycode)

    private fun commit() {
        val packed = mSlotCodes.filter { it != 0 }.toIntArray()
        if (packed.isEmpty()) return
        mListener?.onComboBuilt(HudAction.combo(*packed))
    }

    @JvmOverloads
    fun showInline(
        ctx: Context,
        host: ViewGroup,
        slotContainer: LinearLayout? = null,
        listener: OnComboBuiltListener
    ) {
        mListener = listener
        host.removeAllViews()
        host.setBackgroundColor(Color.TRANSPARENT)

        slotContainer?.let {
            it.removeAllViews()
            it.addView(buildSlotRow(ctx), ViewGroup.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT
            ))
        }

        val scroll = ScrollView(ctx).apply { isFillViewport = true }
        val content = buildContent(ctx).apply { minimumHeight = dp(ctx, 320) }
        scroll.addView(content, ViewGroup.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
        ))
        host.addView(scroll, ViewGroup.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT
        ))
    }

    private fun buildSlotRow(ctx: Context): LinearLayout {
        val isLandscape = ctx.resources.configuration.orientation == Configuration.ORIENTATION_LANDSCAPE
        return LinearLayout(ctx).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            for (i in 0 until MAX_SLOTS) {
                val slot = TextView(ctx).apply {
                    text = slotLabel(ctx, i + 1)
                    textSize = if (isLandscape) 11f else 12f
                    isAllCaps = false
                    setTextColor(0xFF888888.toInt())
                    gravity = Gravity.CENTER_VERTICAL or Gravity.START
                    setPadding(dp(ctx, 10), 0, dp(ctx, 6), 0)
                    setOnClickListener {
                        if (mActiveSlot == i && mSlotCodes[i] != 0) clearSlot(i) else setActiveSlot(i)
                    }
                }
                mSlotLabels[i] = slot
                addView(slot, LinearLayout.LayoutParams(0, dp(ctx, 32), 1f).apply {
                    if (i > 0) leftMargin = dp(ctx, 6)
                })
            }
            refreshActiveSlot()
        }
    }

    private fun buildContent(ctx: Context): LinearLayout {
        val root = LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(Color.TRANSPARENT)
            setPadding(0, dp(ctx, 4), 0, dp(ctx, 4))
        }

        val keyScroll = HudKeyPickerDialog.buildKeyGrid(ctx, buildCandidateKeys()) { entry ->
            setSlot(mActiveSlot, entry.action.code)
        }
        root.addView(keyScroll, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f).apply {
            setMargins(0, 0, 0, dp(ctx, 6))
        })

        val actions = LinearLayout(ctx).apply {
            orientation = LinearLayout.HORIZONTAL
            setPadding(0, dp(ctx, 4), 0, 0)
        }
        actions.addView(
            createActionButton(ctx, R.string.hud_combo_clear_all, 0xFF878787.toInt(), false) { clear() },
            LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
        )
        actions.addView(
            createActionButton(ctx, R.string.hud_combo_apply, 0xFFA39CB8.toInt(), true) { commit() },
            LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply {
                leftMargin = dp(ctx, 8)
            }
        )

        root.addView(actions)
        refreshActiveSlot()
        return root
    }

    private fun createActionButton(
        ctx: Context,
        textRes: Int,
        bgColor: Int,
        bold: Boolean,
        onClick: () -> Unit
    ): Button = Button(ctx, null, android.R.attr.buttonBarButtonStyle).apply {
        setText(textRes)
        textSize = 12f
        isAllCaps = true
        setTextColor(Color.WHITE)
        if (bold) setTypeface(Typeface.DEFAULT_BOLD)
        background = GradientDrawable().apply {
            cornerRadius = dp(ctx, 12).toFloat()
            setColor(bgColor)
        }
        minHeight = dp(ctx, 32)
        setOnClickListener { onClick() }
    }

    companion object {
        private const val MAX_SLOTS = 3
        private fun slotLabel(context: Context, slot: Int): String =
            context.getString(R.string.hud_combo_slot, slot)
        private fun dp(ctx: Context, v: Int): Int = EditorialUi.dp(ctx, v.toFloat())
    }
}
