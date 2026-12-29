package com.wayshim.consumer

import android.content.Context
import android.graphics.Path
import android.graphics.Rect
import android.graphics.RectF
import android.view.KeyEvent
import com.wayshim.consumer.hud.HudAction
import org.json.JSONArray

/**
 * Key model and key-table builders (portrait QWERTY, split-arc thumb clusters,
 * and customizable top wings) for [VirtualKeyboardView].
 */
internal class VirtualKeyboardKey(
    @JvmField var defaultLabel: String,
    @JvmField var defaultKeyCode: Int,
    @JvmField var weight: Float,
    @JvmField var hasSymbol: Boolean
) {
    @JvmField var rect = Rect()
    @JvmField var internalLabel: String? = null
    @JvmField var symbolChar: String? = null
    @JvmField var currentLabel: String? = defaultLabel
    @JvmField var currentKeyCode: Int = defaultKeyCode
    @JvmField var pressed = false
    @JvmField var modActive = false
    @JvmField var comboFired = false

    @JvmField var longPressNumber: String? = null
    @JvmField var longPressFired = false

    @JvmField var isArc = false
    @JvmField var isRight = false
    @JvmField var ringIndex = 0
    @JvmField var colIndex = 0
    @JvmField var ringTotalKeys = 1
    @JvmField var keyWidth = 0f
    @JvmField var keyHeight = 0f
    @JvmField var currentCx = 0f
    @JvmField var currentCy = 0f

    @JvmField var isWing = false
    @JvmField var wingIndex = -1
    @JvmField var wingBounds = RectF()
    @JvmField var beveledPath: Path? = null
    @JvmField var customAction: HudAction? = null

    @JvmField var isSpace = false
    @JvmField var isSymbolToggle = false
    @JvmField var isCornerDismiss = false
    @JvmField var isTouchScrollPad = false
    @JvmField var isActionKey = false

    companion object {
        @JvmStatic
        fun buildStandardKeys(out: MutableList<VirtualKeyboardKey>) {
            out.clear()
            for (r in KeyboardKeySpecs.STANDARD_ROWS.indices) {
                val row = KeyboardKeySpecs.STANDARD_ROWS[r]
                for (c in row.indices) {
                    val rawLabel = row[c]
                    val internalLabel = resolveInternalLabel(rawLabel, r, c)
                    val displayLabel = resolveDisplayLabel(internalLabel)
                    val keyCode = KeyboardKeySpecs.getKeyCodeForLabel(internalLabel)
                    val weight = KeyboardKeySpecs.getWeightForLabel(internalLabel)
                    val hasSym = KeyboardKeySpecs.SYMBOL_CHAR_MAP.containsKey(rawLabel)

                    out.add(VirtualKeyboardKey(displayLabel, keyCode, weight, hasSym).apply {
                        this.internalLabel = internalLabel
                        if (internalLabel == "HIDE") isCornerDismiss = true
                        symbolChar = if (hasSym) KeyboardKeySpecs.SYMBOL_CHAR_MAP[rawLabel] else null
                    })
                }
            }
        }

        @JvmStatic
        fun buildArcKeys(out: MutableList<VirtualKeyboardKey>, symbolLayer: Int, rightHanded: Boolean) {
            out.clear()
            addArcKeysSide(out, KeyboardKeySpecs.splitArcRows(symbolLayer, rightHanded, false), false, symbolLayer)
            addArcKeysSide(out, KeyboardKeySpecs.splitArcRows(symbolLayer, rightHanded, true), true, symbolLayer)
            addSplitActionKey(out, "Caps", "Caps", KeyEvent.KEYCODE_CAPS_LOCK, right = false)
            addSplitActionKey(out, "?123", "SymbolToggle", KeyEvent.KEYCODE_UNKNOWN, right = false) { isSymbolToggle = true }
            addSplitActionKey(out, ",", ",", KeyEvent.KEYCODE_COMMA, right = false)
            addSplitActionKey(out, "", "SpaceL", KeyEvent.KEYCODE_SPACE, right = false) { isSpace = true }
            addSplitActionKey(out, "-", "-", KeyEvent.KEYCODE_MINUS, right = false)
            addSplitActionKey(out, "BKSP", "BKSP", KeyEvent.KEYCODE_DEL, right = true)
            addSplitActionKey(out, "Enter", "Enter", KeyEvent.KEYCODE_ENTER, right = true)
            addSplitActionKey(out, ".", ".", KeyEvent.KEYCODE_PERIOD, right = true)
            addSplitActionKey(out, "", "SpaceR", KeyEvent.KEYCODE_SPACE, right = true) { isSpace = true }
            addSplitActionKey(out, "DOWN", "HIDE", KeyEvent.KEYCODE_UNKNOWN, right = true) { isCornerDismiss = true }
            addSplitActionKey(out, "SCROLL", "SCROLL", KeyEvent.KEYCODE_UNKNOWN, right = !rightHanded) { isTouchScrollPad = true }
        }

        private inline fun addSplitActionKey(
            out: MutableList<VirtualKeyboardKey>,
            label: String,
            internal: String,
            keyCode: Int,
            right: Boolean,
            configure: VirtualKeyboardKey.() -> Unit = {}
        ) {
            out.add(VirtualKeyboardKey(label, keyCode, 1f, false).apply {
                internalLabel = internal
                isRight = right
                isActionKey = true
                configure()
            })
        }

        private fun addArcKeysSide(
            out: MutableList<VirtualKeyboardKey>,
            source: Array<Array<String>>,
            right: Boolean,
            symbolLayer: Int
        ) {
            for (r in source.indices) {
                val row = source[r]
                for (c in row.indices) {
                    val raw = row[c]
                    val display = resolveDisplayLabel(raw)
                    val keyCode = KeyboardKeySpecs.getKeyCodeForLabel(raw)
                    out.add(VirtualKeyboardKey(display, keyCode, 1f, false).apply {
                        internalLabel = raw
                        isArc = true
                        isRight = right
                        ringIndex = r
                        colIndex = c
                        ringTotalKeys = row.size
                        if (symbolLayer == 0) {
                            longPressNumber = KeyboardKeySpecs.NUMBER_SUBSCRIPTS[display.uppercase()]
                        }
                    })
                }
            }
        }

        @JvmStatic
        fun buildTopWings(ctx: Context, out: MutableList<VirtualKeyboardKey>) {
            out.clear()
            val leftDefLabels = arrayOf("ESC", "TAB", "CTRL", "ALT", "SHIFT", "SUPER")
            val leftDefCodes = intArrayOf(
                KeyEvent.KEYCODE_ESCAPE, KeyEvent.KEYCODE_TAB,
                KeyEvent.KEYCODE_CTRL_LEFT, KeyEvent.KEYCODE_ALT_LEFT,
                KeyEvent.KEYCODE_SHIFT_LEFT, KeyEvent.KEYCODE_META_LEFT
            )
            val rightDefLabels = arrayOf("DEL", "▲", "PGUP", "◀", "▼", "▶")
            val rightDefCodes = intArrayOf(
                KeyEvent.KEYCODE_FORWARD_DEL, KeyEvent.KEYCODE_DPAD_UP,
                KeyEvent.KEYCODE_PAGE_UP, KeyEvent.KEYCODE_DPAD_LEFT,
                KeyEvent.KEYCODE_DPAD_DOWN, KeyEvent.KEYCODE_DPAD_RIGHT
            )

            val customJson = AppSettingsStore.prefs(ctx)
                .getString(VirtualKeyboardView.KEY_SPLIT_ARC_TOP_WINGS, null)
            val customLabels = HashMap<Int, String>()
            val customActions = HashMap<Int, HudAction>()
            if (!customJson.isNullOrEmpty()) {
                try {
                    val arr = JSONArray(customJson)
                    for (i in 0 until arr.length()) {
                        val obj = arr.getJSONObject(i)
                        val idx = obj.optInt("index", -1)
                        if (idx >= 0) {
                            customLabels[idx] = obj.optString("label", "")
                            if (obj.has("action")) {
                                customActions[idx] = HudAction.fromJSON(obj.optJSONObject("action"))
                            }
                        }
                    }
                } catch (_: Exception) {
                }
            }

            if (customLabels.containsKey(4) || customLabels.containsKey(5) ||
                customLabels.containsKey(6) || customLabels.containsKey(7)
            ) {
                val hasNew = (6..11).any { customLabels.containsKey(it) }
                if (!hasNew) {
                    for (old in 4..7) {
                        customLabels[old]?.let {
                            val nw = 6 + (old - 4)
                            customLabels[nw] = it
                            customActions[old]?.let { act -> customActions[nw] = act }
                        }
                    }
                }
            }

            for (i in 0 until 6) {
                val lbl = customLabels[i] ?: leftDefLabels[i]
                val act = customActions[i]
                val code = if (act != null && act.code > 0) act.code else leftDefCodes[i]
                out.add(VirtualKeyboardKey(lbl, code, 1f, false).apply {
                    isWing = true
                    isRight = false
                    wingIndex = i
                    customAction = act
                    internalLabel = wingInternalLabel(lbl, code, false)
                })
            }

            for (i in 0 until 6) {
                val slotIdx = 6 + i
                val lbl = customLabels[slotIdx] ?: rightDefLabels[i]
                val act = customActions[slotIdx]
                val code = if (act != null && act.code > 0) act.code else rightDefCodes[i]
                out.add(VirtualKeyboardKey(lbl, code, 1f, false).apply {
                    isWing = true
                    isRight = true
                    wingIndex = slotIdx
                    customAction = act
                    internalLabel = wingInternalLabel(lbl, code, true)
                })
            }

            val extraDefLabels = arrayOf("CLIP↑", "CLIP↓")
            val extraDefActions = arrayOf(HudAction.system("clipboard_push"), HudAction.system("clipboard_pull"))
            val extraDefInternal = arrayOf("CLIP_PUSH", "CLIP_PULL")
            for (i in 0 until 2) {
                val slotIdx = 12 + i
                val lbl = customLabels[slotIdx] ?: extraDefLabels[i]
                val savedAct = customActions[slotIdx]
                val act = savedAct ?: extraDefActions[i]
                val code = if (act.code > 0) act.code else 0
                out.add(VirtualKeyboardKey(lbl, code, 1f, false).apply {
                    isWing = true
                    isRight = true
                    wingIndex = slotIdx
                    customAction = act
                    internalLabel = if (savedAct != null) wingInternalLabel(lbl, code, true) else extraDefInternal[i]
                })
            }
        }

        private fun resolveInternalLabel(rawLabel: String, r: Int, c: Int): String = when {
            rawLabel == "Shift" && r == 4 -> if (c == 0) "ShiftL" else "ShiftR"
            rawLabel == "Ctrl" && r == 5 -> if (c == 0) "CtrlL" else "CtrlR"
            rawLabel == "Alt" && r == 5 -> if (c == 1) "AltL" else "AltR"
            else -> rawLabel
        }

        private fun resolveDisplayLabel(internalLabel: String): String = when {
            internalLabel.startsWith("Shift") -> "Shift"
            internalLabel.startsWith("Ctrl") -> "Ctrl"
            internalLabel.startsWith("Alt") -> "Alt"
            else -> internalLabel
        }

        private fun wingInternalLabel(lbl: String?, code: Int, right: Boolean): String {
            when (code) {
                KeyEvent.KEYCODE_CTRL_LEFT -> return "CtrlL"
                KeyEvent.KEYCODE_ALT_LEFT -> return "AltL"
                KeyEvent.KEYCODE_SHIFT_LEFT -> return "ShiftL"
                KeyEvent.KEYCODE_META_LEFT, KeyEvent.KEYCODE_META_RIGHT -> return "MetaL"
                KeyEvent.KEYCODE_CTRL_RIGHT -> return "CtrlR"
                KeyEvent.KEYCODE_ALT_RIGHT -> return "AltR"
                KeyEvent.KEYCODE_SHIFT_RIGHT -> return "ShiftR"
                KeyEvent.KEYCODE_CAPS_LOCK -> return "Caps"
            }
            val u = lbl?.trim()?.uppercase() ?: return "Wing"
            return when (u) {
                "CTRL" -> if (right) "CtrlR" else "CtrlL"
                "ALT" -> if (right) "AltR" else "AltL"
                "SHIFT" -> if (right) "ShiftR" else "ShiftL"
                "SUPER", "META" -> "MetaL"
                "CAPS" -> "Caps"
                else -> lbl
            }
        }
    }
}
