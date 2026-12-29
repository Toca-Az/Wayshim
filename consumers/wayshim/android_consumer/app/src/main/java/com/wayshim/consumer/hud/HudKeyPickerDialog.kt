package com.wayshim.consumer.hud

import android.app.AlertDialog
import android.content.Context
import android.content.res.Configuration
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.text.Editable
import android.text.TextUtils
import android.text.TextWatcher
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.Button
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.HorizontalScrollView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import com.wayshim.consumer.EditorialUi
import com.wayshim.consumer.R

/**
 * Categorized Tabbed Dialog for picking keys, WM macros, standard
 * alphanumeric keys, and system actions. Strictly adheres to Wayshim
 * design language without emojis.
 */
object HudKeyPickerDialog {

    interface OnActionSelectedListener {
        fun onActionSelected(action: HudAction, displayLabel: String)

        fun onComboBuilt(context: Context, action: HudAction) {
            onActionSelected(action, formatComboLabel(context, action))
        }
    }

    @JvmStatic
    fun formatComboLabel(context: Context, action: HudAction?): String {
        val keys = action?.comboKeys
        if (keys.isNullOrEmpty()) return context.getString(R.string.hud_none)
        return keys.joinToString(" + ") { HudPropertyInspectorView.labelForEvdev(context, it) }
    }

    internal data class KeyEntry(val label: String, val action: HudAction)

    @JvmStatic
    @JvmOverloads
    fun show(context: Context, listener: OnActionSelectedListener?, onDismiss: Runnable? = null) {
        val builder = AlertDialog.Builder(context, AlertDialog.THEME_DEVICE_DEFAULT_DARK)

        val root = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(context, 18), dp(context, 16), dp(context, 18), dp(context, 14))
            setBackgroundResource(R.drawable.bg_editorial_popup)
        }

        val topRule = View(context).apply {
            setBackgroundColor(context.getColor(R.color.violet))
        }
        root.addView(topRule, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(context, 3)).apply {
            bottomMargin = dp(context, 10)
        })

        val headerRow = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(0, 0, 0, dp(context, 8))
        }

        val dialog = builder.setView(root).create()
        dialog.window?.setBackgroundDrawableResource(R.drawable.bg_editorial_popup)

        val btnBack = EditorialUi.createTextAction(
            context,
            "← ${context.getString(R.string.hud_picker_back)}"
        ) { dialog.dismiss() }.apply {
            setTextColor(context.getColor(R.color.ink))
        }
        headerRow.addView(btnBack)

        val tabRow = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(context, 10), 0, dp(context, 4), 0)
        }
        val tabScroller = HorizontalScrollView(context).apply {
            isHorizontalScrollBarEnabled = false
            isFillViewport = true
            addView(
                tabRow,
                FrameLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT
                )
            )
        }
        headerRow.addView(tabScroller, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        root.addView(headerRow)

        val subHeader = FrameLayout(context).apply {
            layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(context, 32)).apply {
                setMargins(0, 0, 0, dp(context, 6))
            }
        }

        val searchInput = EditText(context).apply {
            hint = context.getString(R.string.hud_picker_search)
            setHintTextColor(0xFF888888.toInt())
            setTextColor(Color.WHITE)
            textSize = 12f
            isSingleLine = true
            background = GradientDrawable().apply {
                cornerRadius = dp(context, 8).toFloat()
                setColor(0xFF3A3A3A.toInt())
                setStroke(dp(context, 1), 0x33FFFFFF)
            }
            setPadding(dp(context, 10), dp(context, 4), dp(context, 10), dp(context, 4))
        }
        subHeader.addView(
            searchInput,
            FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT)
        )

        val slotContainer = LinearLayout(context).apply { visibility = View.GONE }
        subHeader.addView(
            slotContainer,
            FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT)
        )
        root.addView(subHeader)

        val isLandscape = context.resources.configuration.orientation == Configuration.ORIENTATION_LANDSCAPE
        val dm = context.resources.displayMetrics
        val dialogW = if (isLandscape) minOf(dp(context, 620), dm.widthPixels - dp(context, 24))
        else minOf(dp(context, 380), dm.widthPixels - dp(context, 16))
        val dialogH = if (isLandscape) minOf(dp(context, 560), dm.heightPixels - dp(context, 24))
        else minOf(dp(context, 540), dm.heightPixels - dp(context, 48))
        root.layoutParams = ViewGroup.LayoutParams(dialogW, dialogH)

        val contentContainer = LinearLayout(context).apply { orientation = LinearLayout.VERTICAL }
        root.addView(contentContainer, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f))

        val btnTabKeys = createTabButton(context, context.getString(R.string.hud_tab_keys))
        val btnTabMods = createTabButton(context, context.getString(R.string.hud_tab_mods_system))
        val btnTabCombo = createTabButton(context, context.getString(R.string.hud_tab_combo))
        tabRow.addView(btnTabKeys)
        tabRow.addView(btnTabMods)
        tabRow.addView(btnTabCombo)

        var activeTab = 0

        fun refreshCurrentTab() {
            val query = searchInput.text?.toString()?.trim()?.lowercase().orEmpty()
            val source = if (activeTab == 0) getStandardKeys() else getModsAndSystemKeys(context)
            val filtered = if (query.isEmpty()) source else source.filter { it.label.lowercase().contains(query) }
            contentContainer.removeAllViews()
            contentContainer.addView(
                buildKeyGrid(context, filtered) { entry ->
                    dialog.dismiss()
                    listener?.onActionSelected(entry.action.copy(), entry.label)
                },
                LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f)
            )
        }

        searchInput.addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) = Unit
            override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) = Unit
            override fun afterTextChanged(s: Editable?) {
                if (activeTab != 2) refreshCurrentTab()
            }
        })

        fun selectTab(tabIndex: Int) {
            activeTab = tabIndex
            highlightTab(tabRow, tabIndex)
            if (tabIndex == 2) {
                searchInput.visibility = View.GONE
                slotContainer.visibility = View.VISIBLE
                contentContainer.removeAllViews()
                ComboBuilderView().showInline(context, contentContainer, slotContainer) { combo ->
                    dialog.dismiss()
                    listener?.onComboBuilt(context, combo)
                }
            } else {
                searchInput.visibility = View.VISIBLE
                slotContainer.visibility = View.GONE
                refreshCurrentTab()
            }
        }

        btnTabKeys.setOnClickListener { selectTab(0) }
        btnTabMods.setOnClickListener { selectTab(1) }
        btnTabCombo.setOnClickListener { selectTab(2) }

        dialog.setOnDismissListener { onDismiss?.run() }

        selectTab(0)
        dialog.show()
        dialog.window?.setLayout(dialogW, dialogH)
    }

    private fun createTabButton(ctx: Context, text: String): Button =
        Button(ctx, null, android.R.attr.buttonBarButtonStyle).apply {
            this.text = text
            textSize = 11.5f
            setTextColor(0xFFC3C3CD.toInt())
            setPadding(dp(ctx, 4), dp(ctx, 4), dp(ctx, 4), dp(ctx, 4))
            setBackgroundColor(Color.TRANSPARENT)
            isAllCaps = true
            isSingleLine = true
            gravity = Gravity.CENTER
            minHeight = 0
            minWidth = 0
            layoutParams = LinearLayout.LayoutParams(dp(ctx, 92), dp(ctx, 32)).apply {
                rightMargin = dp(ctx, 6)
            }
        }

    private fun highlightTab(tabRow: LinearLayout, activeIdx: Int) {
        for (i in 0 until tabRow.childCount) {
            val b = tabRow.getChildAt(i) as Button
            if (i == activeIdx) {
                b.setTextColor(Color.WHITE)
                b.typeface = Typeface.DEFAULT_BOLD
                b.background = GradientDrawable().apply {
                    cornerRadius = dp(b.context, 12).toFloat()
                    setColor(0xFFA39CB8.toInt())
                }
            } else {
                b.setTextColor(0xFFC3C3CD.toInt())
                b.typeface = Typeface.DEFAULT
                b.setBackgroundColor(Color.TRANSPARENT)
            }
        }
    }

    internal fun buildKeyGrid(
        ctx: Context,
        entries: List<KeyEntry>,
        onEntryClick: (KeyEntry) -> Unit
    ): ScrollView {
        val isLandscape = ctx.resources.configuration.orientation == Configuration.ORIENTATION_LANDSCAPE
        val columns = if (isLandscape) 5 else 3
        val spacing = dp(ctx, if (isLandscape) 4 else 6)

        val scroll = ScrollView(ctx).apply {
            isVerticalScrollBarEnabled = true
            isScrollbarFadingEnabled = false
            scrollBarStyle = View.SCROLLBARS_INSIDE_INSET
            setVerticalScrollbarThumbDrawable(GradientDrawable().apply {
                shape = GradientDrawable.RECTANGLE
                cornerRadius = dp(ctx, 4).toFloat()
                setColor(0xFFA39CB8.toInt())
                setSize(dp(ctx, 4), dp(ctx, 36))
            })
        }

        val grid = LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(ctx, 2), dp(ctx, 4), dp(ctx, 12), dp(ctx, 6))
        }

        for (row in entries.indices step columns) {
            val rowView = LinearLayout(ctx).apply {
                orientation = LinearLayout.HORIZONTAL
                isBaselineAligned = false
            }
            val rowLp = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply {
                if (row > 0) topMargin = spacing
            }
            grid.addView(rowView, rowLp)

            for (col in 0 until columns) {
                val idx = row + col
                if (idx >= entries.size) {
                    rowView.addView(
                        View(ctx),
                        LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
                    )
                    continue
                }
                val entry = entries[idx]
                val btn = Button(ctx, null, android.R.attr.buttonBarButtonStyle).apply {
                    text = entry.label
                    isAllCaps = false
                    setTextColor(Color.WHITE)
                    background = GradientDrawable().apply {
                        cornerRadius = dp(ctx, 8).toFloat()
                        setColor(0xFF484848.toInt())
                        setStroke(dp(ctx, 1), 0x33FFFFFF)
                    }
                    setPadding(dp(ctx, 4), dp(ctx, 2), dp(ctx, 4), dp(ctx, 2))
                    minHeight = dp(ctx, if (isLandscape) 30 else 38)
                    isSingleLine = true
                    ellipsize = TextUtils.TruncateAt.END
                    gravity = Gravity.CENTER
                    includeFontPadding = false
                    textSize = if (isLandscape) 11f else 12f
                    layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply {
                        if (col > 0) leftMargin = spacing
                    }
                    setOnClickListener { onEntryClick(entry) }
                }
                rowView.addView(btn)
            }
        }

        scroll.addView(
            grid,
            ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
        )
        return scroll
    }

    private fun getModsAndSystemKeys(context: Context): List<KeyEntry> = listOf(
        KeyEntry("SUPER", HudAction.modifier(125)),
        KeyEntry("CTRL", HudAction.modifier(29)),
        KeyEntry("ALT", HudAction.modifier(56)),
        KeyEntry("SHIFT", HudAction.modifier(42)),
        KeyEntry("ESC", HudAction.key(1)),
        KeyEntry("TAB", HudAction.key(15)),
        KeyEntry("ENTER", HudAction.key(28)),
        KeyEntry("BKSP", HudAction.key(14)),
        KeyEntry("SPACE", HudAction.key(57)),
        KeyEntry("DEL", HudAction.key(111)),
        KeyEntry("HOME", HudAction.key(102)),
        KeyEntry("END", HudAction.key(107)),
        KeyEntry("PGUP", HudAction.key(104)),
        KeyEntry("PGDN", HudAction.key(109)),
        KeyEntry("UP", HudAction.key(103)),
        KeyEntry("DOWN", HudAction.key(108)),
        KeyEntry("LEFT", HudAction.key(105)),
        KeyEntry("RIGHT", HudAction.key(106)),
        KeyEntry(context.getString(R.string.hud_layout_1), HudAction.system("switch_layout_1")),
        KeyEntry(context.getString(R.string.hud_layout_2), HudAction.system("switch_layout_2")),
        KeyEntry(context.getString(R.string.hud_layout_3), HudAction.system("switch_layout_3")),
        KeyEntry(context.getString(R.string.hud_system_virtual_keyboard), HudAction.system("toggle_vk")),
        KeyEntry(context.getString(R.string.hud_system_toggle_hud_hidden), HudAction.system("toggle_hud_hidden")),
        KeyEntry(context.getString(R.string.hud_system_settings), HudAction.system("open_settings")),
        KeyEntry(context.getString(R.string.hud_system_clip_push), HudAction.system("clipboard_push")),
        KeyEntry(context.getString(R.string.hud_system_clip_pull), HudAction.system("clipboard_pull")),
        KeyEntry(context.getString(R.string.hud_system_mouse_left), HudAction.system("mouse_left")),
        KeyEntry(context.getString(R.string.hud_system_mouse_right), HudAction.system("mouse_right")),
        KeyEntry(context.getString(R.string.hud_system_mouse_middle), HudAction.system("mouse_middle")),
        KeyEntry(context.getString(R.string.hud_system_scroll_up), HudAction.system("mouse_scroll_up")),
        KeyEntry(context.getString(R.string.hud_system_scroll_down), HudAction.system("mouse_scroll_down"))
    )

    internal val letterCodes = intArrayOf(
        30, 48, 46, 32, 18, 33, 34, 35, 23, 36, 37, 38, 50,
        49, 24, 25, 16, 19, 31, 20, 22, 47, 17, 45, 21, 44
    )
    internal val numCodes = intArrayOf(11, 2, 3, 4, 5, 6, 7, 8, 9, 10)
    internal val fCodes = intArrayOf(59, 60, 61, 62, 63, 64, 65, 66, 67, 68, 87, 88)
    internal val punctLabels = arrayOf("`", "-", "=", "[", "]", "\\", ";", "'", ",", ".", "/")
    internal val punctCodes = intArrayOf(41, 12, 13, 26, 27, 43, 39, 40, 51, 52, 53)

    private fun getStandardKeys(): List<KeyEntry> {
        val list = ArrayList<KeyEntry>()
        for (i in 0 until 26) {
            list.add(KeyEntry(('A' + i).toString(), HudAction.key(letterCodes[i])))
        }
        for (i in 0..9) {
            list.add(KeyEntry(i.toString(), HudAction.key(numCodes[i])))
        }
        for (i in 1..12) {
            list.add(KeyEntry("F$i", HudAction.key(fCodes[i - 1])))
        }

        addKeys(list, punctLabels, punctCodes)

        val shifted = arrayOf(
            "~", "!", "@", "#", "$", "%", "^", "&", "*",
            "(", ")", "_", "+", "{", "}", "|", ":", "\"", "<", ">", "?"
        )
        val shiftedBaseCodes = intArrayOf(
            41, 2, 3, 4, 5, 6, 7, 8, 9, 10, 11, 12, 13, 26, 27, 43, 39, 40, 51, 52, 53
        )
        for (i in shifted.indices) {
            list.add(KeyEntry(shifted[i], combo(42, shiftedBaseCodes[i])))
        }

        addKeys(
            list,
            arrayOf("INSERT", "MENU", "CAPS", "NUMLOCK", "PRTSC", "SCROLL", "PAUSE"),
            intArrayOf(110, 139, 58, 69, 99, 70, 119)
        )
        list.add(KeyEntry("SHIFT (R)", HudAction.modifier(54)))
        list.add(KeyEntry("CTRL (R)", HudAction.modifier(97)))
        list.add(KeyEntry("ALT (R)", HudAction.modifier(100)))

        addKeys(
            list,
            arrayOf("KP0", "KP1", "KP2", "KP3", "KP4", "KP5", "KP6", "KP7", "KP8", "KP9"),
            intArrayOf(82, 79, 80, 81, 75, 76, 77, 71, 72, 73)
        )
        addKeys(
            list,
            arrayOf("KP.", "KP*", "KP-", "KP+", "KPENTER", "KP/"),
            intArrayOf(83, 55, 74, 78, 96, 98)
        )
        addKeys(
            list,
            arrayOf(
                "MEDIA PLAY", "MEDIA NEXT", "MEDIA PREV", "MEDIA STOP",
                "MUTE", "VOL-", "VOL+", "BRI-", "BRI+"
            ),
            intArrayOf(164, 163, 165, 166, 113, 114, 115, 224, 225)
        )
        return list
    }

    private fun combo(modifier: Int, key: Int): HudAction = HudAction().apply {
        type = HudAction.TYPE_COMBO
        comboKeys = ArrayList<Int>().apply {
            add(modifier)
            add(key)
        }
    }

    private fun addKeys(list: MutableList<KeyEntry>, labels: Array<String>, codes: IntArray) {
        for (i in 0 until minOf(labels.size, codes.size)) {
            list.add(KeyEntry(labels[i], HudAction.key(codes[i])))
        }
    }

    private fun dp(ctx: Context, dpVal: Int): Int = EditorialUi.dp(ctx, dpVal.toFloat())
}
