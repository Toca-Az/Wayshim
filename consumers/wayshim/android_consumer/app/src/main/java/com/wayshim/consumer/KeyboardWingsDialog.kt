package com.wayshim.consumer

import android.app.Activity
import android.content.SharedPreferences
import android.graphics.Typeface
import android.util.Log
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.Button
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import com.wayshim.consumer.hud.HudAction
import org.json.JSONArray
import org.json.JSONObject

/**
 * Editor for the 12 thumb-wing keys of the split-arc virtual keyboard.
 */
object KeyboardWingsDialog {
    private const val TAG = "KeyboardWings"
    private const val KEY_WINGS = VirtualKeyboardView.KEY_SPLIT_ARC_TOP_WINGS

    private val LEFT_WING_DEFAULTS = arrayOf("ESC", "TAB", "CTRL", "ALT", "SHIFT", "SUPER")
    private val RIGHT_WING_DEFAULTS = arrayOf("DEL", "▲", "PGUP", "◀", "▼", "▶")
    private val EXTRA_WING_DEFAULTS = arrayOf("CLIP↑", "CLIP↓")

    private class Preset(
        val label: String,
        val scanCode: Int,
        val modifier: Boolean,
        val systemCommand: String? = null
    )

    @JvmStatic
    fun show(activity: Activity, onChanged: Runnable?) {
        val content = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(activity, 20), dp(activity, 18), dp(activity, 20), dp(activity, 8))
        }

        val labels = Array(14) { i -> defaultLabel(i) }
        val saved = prefs(activity).getString(KEY_WINGS, null)
        if (saved != null) {
            try {
                val slots = JSONArray(saved)
                for (i in 0 until slots.length()) {
                    val slot = slots.optJSONObject(i) ?: continue
                    val index = slot.optInt("index", -1)
                    if (index in labels.indices) {
                        labels[index] = slot.optString("label", labels[index])
                    }
                }
            } catch (e: Exception) {
                Log.w(TAG, "Ignoring invalid keyboard wing settings", e)
            }
        }

        val topRule = View(activity).apply { setBackgroundColor(activity.getColor(R.color.violet)) }
        content.addView(topRule, LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, dp(activity, 3)
        ).apply { bottomMargin = dp(activity, 12) })

        val header = TextView(activity).apply {
            setText(R.string.keyboard_wings_title)
            textSize = 18f
            setTypeface(Typeface.SERIF, Typeface.BOLD)
            setTextColor(activity.getColor(R.color.ink))
            setPadding(0, 0, 0, dp(activity, 8))
        }
        content.addView(header)

        addSection(activity, content, R.string.keyboard_wings_left, "LEFT", 0, 2, 3, labels, onChanged)
        addSection(activity, content, R.string.keyboard_wings_right, "RIGHT", 6, 2, 3, labels, onChanged)
        addSection(activity, content, R.string.keyboard_wings_extra, "EXTRA", 12, 1, 2, labels, onChanged)

        val scroll = ScrollView(activity).apply { addView(content) }
        val wrapper = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            addView(scroll, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f))
        }

        val footer = LinearLayout(activity).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.END or Gravity.CENTER_VERTICAL
            setPadding(dp(activity, 20), dp(activity, 10), dp(activity, 20), dp(activity, 16))
        }

        val reset = EditorialUi.createTextAction(
            activity, activity.getString(R.string.keyboard_wings_reset), null
        ).apply { setTextColor(activity.getColor(R.color.smoke)) }
        footer.addView(reset, LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT
        ).apply { marginEnd = dp(activity, 16) })

        val done = EditorialUi.createCompactButton(
            activity, activity.getString(R.string.keyboard_wings_done), R.style.EditorialButtonPrimary
        )
        footer.addView(done)
        wrapper.addView(footer)

        val dialog = EditorialUi.showDialog(activity, wrapper, 480, 560)
        reset.setOnClickListener {
            prefs(activity).edit().remove(KEY_WINGS).apply()
            onChanged?.run()
            dialog.dismiss()
        }
        done.setOnClickListener { dialog.dismiss() }
    }

    private fun addSection(
        activity: Activity,
        parent: LinearLayout,
        titleRes: Int,
        indexLabel: String,
        baseIndex: Int,
        rows: Int,
        cols: Int,
        labels: Array<String>,
        onChanged: Runnable?
    ) {
        EditorialUi.addSectionHeader(parent, titleRes, indexLabel, baseIndex == 0)
        for (row in 0 until rows) {
            val rowView = LinearLayout(activity).apply { orientation = LinearLayout.HORIZONTAL }
            val rowParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply { if (row > 0) topMargin = dp(activity, 6) }
            parent.addView(rowView, rowParams)

            for (col in 0 until cols) {
                val index = baseIndex + row * cols + col
                val button = EditorialUi.createCompactButton(
                    activity, labels[index], R.style.EditorialButtonSecondary
                ).apply {
                    typeface = Typeface.MONOSPACE
                    textSize = 12f
                    setOnClickListener { showPicker(activity, index, this, onChanged) }
                }
                val buttonParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply {
                    if (col > 0) leftMargin = dp(activity, 6)
                }
                rowView.addView(button, buttonParams)
            }
        }
    }

    private fun showPicker(activity: Activity, index: Int, targetButton: Button, onChanged: Runnable?) {
        val presets = presets()
        val labels = Array(presets.size + 1) { i ->
            if (i == 0) activity.getString(R.string.keyboard_wings_use_default) else presets[i - 1].label
        }

        EditorialUi.showListDialog(activity, R.string.keyboard_wings_picker_title, labels, -1) { which ->
            if (which == 0) {
                clear(activity, index)
                targetButton.text = defaultLabel(index)
            } else {
                val preset = presets[which - 1]
                val action = if (preset.systemCommand != null) {
                    HudAction.system(preset.systemCommand)
                } else {
                    (if (preset.modifier) HudAction.modifier(preset.scanCode) else HudAction.key(preset.scanCode)).apply {
                        repeat = isRepeatable(preset.scanCode)
                    }
                }
                save(activity, index, preset.label, action)
                targetButton.text = preset.label
            }
            onChanged?.run()
        }
    }

    private fun defaultLabel(index: Int): String = when {
        index < 6 -> LEFT_WING_DEFAULTS[index]
        index < 12 -> RIGHT_WING_DEFAULTS[index - 6]
        else -> EXTRA_WING_DEFAULTS[index - 12]
    }

    private fun presets(): List<Preset> = buildList {
        add(Preset("CLIP↑", 0, false, "clipboard_push"))
        add(Preset("CLIP↓", 0, false, "clipboard_pull"))
        add(Preset("CTRL", 29, true))
        add(Preset("ALT", 56, true))
        add(Preset("SHIFT", 42, true))
        add(Preset("SUPER", 125, true))
        val specialLabels = arrayOf(
            "ESC", "TAB", "ENTER", "BKSP", "SPACE", "DEL", "HOME", "END",
            "PGUP", "PGDN", "UP", "DOWN", "LEFT", "RIGHT"
        )
        val specialCodes = intArrayOf(1, 15, 28, 14, 57, 111, 102, 107, 104, 109, 103, 108, 105, 106)
        specialLabels.forEachIndexed { i, lbl -> add(Preset(lbl, specialCodes[i], false)) }

        val letterCodes = intArrayOf(
            30, 48, 46, 32, 18, 33, 34, 35, 23, 36, 37, 38, 50,
            49, 24, 25, 16, 19, 31, 20, 22, 47, 17, 45, 21, 44
        )
        ('A'..'Z').forEachIndexed { i, ch -> add(Preset(ch.toString(), letterCodes[i], false)) }

        val numberCodes = intArrayOf(2, 3, 4, 5, 6, 7, 8, 9, 10, 11)
        numberCodes.forEachIndexed { i, code -> add(Preset(((i + 1) % 10).toString(), code, false)) }

        val functionCodes = intArrayOf(59, 60, 61, 62, 63, 64, 65, 66, 67, 68, 87, 88)
        functionCodes.forEachIndexed { i, code -> add(Preset("F${i + 1}", code, false)) }
    }

    private fun isRepeatable(scanCode: Int): Boolean = when (scanCode) {
        14, 15, 102, 103, 104, 105, 106, 107, 108, 109, 111 -> true
        else -> false
    }

    private fun save(activity: Activity, index: Int, label: String, action: HudAction) {
        try {
            val prefs = prefs(activity)
            val slots = read(prefs.getString(KEY_WINGS, null))
            val replacement = JSONObject().apply {
                put("index", index)
                put("label", label)
                put("action", action.toJSON())
            }
            for (i in slots.length() - 1 downTo 0) {
                val slot = slots.optJSONObject(i)
                if (slot != null && slot.optInt("index", -1) == index) slots.remove(i)
            }
            slots.put(replacement)
            prefs.edit().putString(KEY_WINGS, slots.toString()).apply()
        } catch (e: Exception) {
            Log.e(TAG, "Unable to save keyboard wing", e)
        }
    }

    private fun clear(activity: Activity, index: Int) {
        val prefs = prefs(activity)
        val slots = read(prefs.getString(KEY_WINGS, null))
        val kept = JSONArray()
        for (i in 0 until slots.length()) {
            val slot = slots.optJSONObject(i)
            if (slot != null && slot.optInt("index", -1) != index) kept.put(slot)
        }
        val editor = prefs.edit()
        if (kept.length() == 0) editor.remove(KEY_WINGS) else editor.putString(KEY_WINGS, kept.toString())
        editor.apply()
    }

    private fun read(value: String?): JSONArray {
        if (!value.isNullOrEmpty()) {
            try {
                return JSONArray(value)
            } catch (e: Exception) {
                Log.w(TAG, "Resetting invalid keyboard wing settings", e)
            }
        }
        return JSONArray()
    }

    private fun prefs(activity: Activity): SharedPreferences = AppSettingsStore.from(activity).raw()
    private fun dp(activity: Activity, value: Int): Int = EditorialUi.dp(activity, value.toFloat())
}
