package com.wayshim.consumer.hud

import android.content.Context
import android.content.res.Configuration
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.text.TextUtils
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.Button
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import com.wayshim.consumer.R
import kotlin.math.roundToInt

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
    private val mKeycodes = ArrayList<Int>()
    private val mKeyLabels = ArrayList<String>()
    private var mListener: OnComboBuiltListener? = null

    init {
        MODIFIER_CODES.forEachIndexed { i, code -> mKeycodes.add(code); mKeyLabels.add(MODIFIER_LABELS[i]) }
        val navCodes = intArrayOf(103, 108, 105, 106, 102, 107, 104, 109)
        val navLabels = arrayOf("UP", "DOWN", "LEFT", "RIGHT", "HOME", "END", "PGUP", "PGDN")
        navCodes.forEachIndexed { i, code -> mKeycodes.add(code); mKeyLabels.add(navLabels[i]) }

        val editCodes = intArrayOf(1, 15, 28, 57, 14, 111)
        val editLabels = arrayOf("ESC", "TAB", "ENTER", "SPACE", "BKSP", "DEL")
        editCodes.forEachIndexed { i, code -> mKeycodes.add(code); mKeyLabels.add(editLabels[i]) }

        val letterCodes = intArrayOf(30, 48, 46, 32, 18, 33, 34, 35, 23, 36, 37, 38, 50, 49, 24, 25, 16, 19, 31, 20, 22, 47, 17, 45, 21, 44)
        for (i in 0 until 26) { mKeycodes.add(letterCodes[i]); mKeyLabels.add(('A' + i).toString()) }

        val numCodes = intArrayOf(11, 2, 3, 4, 5, 6, 7, 8, 9, 10)
        for (d in 0..9) { mKeycodes.add(numCodes[d]); mKeyLabels.add(d.toString()) }

        val fCodes = intArrayOf(59, 60, 61, 62, 63, 64, 65, 66, 67, 68, 87, 88)
        fCodes.forEachIndexed { i, code -> mKeycodes.add(code); mKeyLabels.add("F${i + 1}") }

        val symCodes = intArrayOf(12, 13, 26, 27, 43, 39, 40, 51, 52, 53, 41)
        val symLabels = arrayOf("-", "=", "[", "]", "\\", ";", "'", ",", ".", "/", "`")
        symCodes.forEachIndexed { i, code -> mKeycodes.add(code); mKeyLabels.add(symLabels[i]) }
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
        val slotRow = LinearLayout(ctx).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        for (i in 0 until MAX_SLOTS) {
            val slot = TextView(ctx).apply {
                text = slotLabel(ctx, i + 1)
                textSize = if (isLandscape) 11f else 12f
                isAllCaps = false
                setTextColor(0xFF888888.toInt())
                gravity = Gravity.CENTER_VERTICAL or Gravity.START
                setPadding(dp(ctx, 10), 0, dp(ctx, 6), 0)
            }
            val lp = LinearLayout.LayoutParams(0, dp(ctx, 32), 1f).apply {
                if (i > 0) leftMargin = dp(ctx, 6)
            }
            slotRow.addView(slot, lp)
            mSlotLabels[i] = slot
            slot.setOnClickListener {
                if (mActiveSlot == i && mSlotCodes[i] != 0) clearSlot(i) else setActiveSlot(i)
            }
        }
        refreshActiveSlot()
        return slotRow
    }

    private fun buildContent(ctx: Context): LinearLayout {
        val isLandscape = ctx.resources.configuration.orientation == Configuration.ORIENTATION_LANDSCAPE
        val root = LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(Color.TRANSPARENT)
            setPadding(0, dp(ctx, 4), 0, dp(ctx, 4))
        }
        val keyScroll = ScrollView(ctx).apply {
            isVerticalScrollBarEnabled = true
            isScrollbarFadingEnabled = false
            scrollBarStyle = View.SCROLLBARS_INSIDE_INSET
            setBackgroundColor(Color.TRANSPARENT)
            setVerticalScrollbarThumbDrawable(GradientDrawable().apply {
                shape = GradientDrawable.RECTANGLE
                cornerRadius = dp(ctx, 4).toFloat()
                setColor(0xFFA39CB8.toInt())
                setSize(dp(ctx, 4), dp(ctx, 36))
            })
        }

        val keyGrid = LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(ctx, 2), dp(ctx, 2), dp(ctx, 12), dp(ctx, 4))
        }

        val keyCols = if (isLandscape) 5 else 3
        val hSpacing = dp(ctx, if (isLandscape) 4 else 6)
        val vSpacing = dp(ctx, if (isLandscape) 4 else 6)
        var i = 0
        while (i < mKeycodes.size) {
            val row = LinearLayout(ctx).apply {
                orientation = LinearLayout.HORIZONTAL
                isBaselineAligned = false
            }
            val rowLp = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply { if (i > 0) topMargin = vSpacing }
            keyGrid.addView(row, rowLp)
            for (col in 0 until keyCols) {
                val idx = i + col
                if (idx >= mKeycodes.size) {
                    row.addView(View(ctx), LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
                    continue
                }
                val code = mKeycodes[idx]
                val lbl = mKeyLabels[idx]
                val k = Button(ctx, null, android.R.attr.buttonBarButtonStyle).apply {
                    text = lbl
                    textSize = if (isLandscape) 11f else 12f
                    isAllCaps = false
                    setTextColor(Color.WHITE)
                    background = GradientDrawable().apply {
                        cornerRadius = dp(ctx, 8).toFloat()
                        setColor(0xFF484848.toInt())
                        setStroke(dp(ctx, 1), 0x33FFFFFF)
                    }
                    minHeight = dp(ctx, if (isLandscape) 30 else 38)
                    setPadding(dp(ctx, 4), dp(ctx, 2), dp(ctx, 4), dp(ctx, 2))
                    isSingleLine = true
                    ellipsize = TextUtils.TruncateAt.END
                    gravity = Gravity.CENTER
                    includeFontPadding = false
                    layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply {
                        if (col > 0) leftMargin = hSpacing
                    }
                    setOnClickListener { setSlot(mActiveSlot, code) }
                }
                row.addView(k)
            }
            i += keyCols
        }
        keyScroll.addView(keyGrid, ViewGroup.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
        ))

        root.addView(keyScroll, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f).apply {
            setMargins(0, 0, 0, dp(ctx, 6))
        })

        val actions = LinearLayout(ctx).apply {
            orientation = LinearLayout.HORIZONTAL
            setPadding(0, dp(ctx, 4), 0, 0)
        }
        val btnClear = Button(ctx, null, android.R.attr.buttonBarButtonStyle).apply {
            text = ctx.getString(R.string.hud_combo_clear_all)
            textSize = 12f
            isAllCaps = true
            setTextColor(Color.WHITE)
            background = GradientDrawable().apply {
                cornerRadius = dp(ctx, 12).toFloat()
                setColor(0xFF878787.toInt())
            }
            minHeight = dp(ctx, 32)
            setOnClickListener { clear() }
        }
        actions.addView(btnClear, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))

        val btnApply = Button(ctx, null, android.R.attr.buttonBarButtonStyle).apply {
            text = ctx.getString(R.string.hud_combo_apply)
            textSize = 12f
            isAllCaps = true
            setTextColor(Color.WHITE)
            setTypeface(Typeface.DEFAULT_BOLD)
            background = GradientDrawable().apply {
                cornerRadius = dp(ctx, 12).toFloat()
                setColor(0xFFA39CB8.toInt())
            }
            minHeight = dp(ctx, 32)
            setOnClickListener { commit() }
        }
        actions.addView(btnApply, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply {
            leftMargin = dp(ctx, 8)
        })

        root.addView(actions)
        refreshActiveSlot()
        return root
    }

    companion object {
        private const val MAX_SLOTS = 3
        private val MODIFIER_CODES = intArrayOf(29, 56, 125, 42)
        private val MODIFIER_LABELS = arrayOf("CTRL", "ALT", "SUPER", "SHIFT")

        private fun slotLabel(context: Context, slot: Int): String =
            context.getString(R.string.hud_combo_slot, slot)

        private fun dp(ctx: Context, v: Int): Int =
            (v * ctx.resources.displayMetrics.density).roundToInt()
    }
}
