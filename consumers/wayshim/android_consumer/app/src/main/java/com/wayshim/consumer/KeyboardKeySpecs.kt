package com.wayshim.consumer

import android.view.KeyEvent

/**
 * Static key-layout data, symbol mappings, and label-to-keycode/weight tables
 * for [VirtualKeyboardView].
 */
internal object KeyboardKeySpecs {
    class SymbolInfo(
        @JvmField val baseKeyCode: Int,
        @JvmField val needsShift: Boolean
    )

    @JvmField
    val STANDARD_ROWS = arrayOf(
        arrayOf("ESC", "F1", "F2", "F3", "F4", "F5", "F6", "F7", "F8", "F9", "F10", "F11", "F12"),
        arrayOf("`", "1", "2", "3", "4", "5", "6", "7", "8", "9", "0", "-", "=", "BKSP"),
        arrayOf("Tab", "Q", "W", "E", "R", "T", "Y", "U", "I", "O", "P", "[", "]", "\\"),
        arrayOf("Caps", "A", "S", "D", "F", "G", "H", "J", "K", "L", ";", "'", "Enter"),
        arrayOf("Shift", "Z", "X", "C", "V", "B", "N", "M", ",", "UP", ".", "/", "Shift"),
        arrayOf("Ctrl", "Alt", "Space", "Alt", "Home", "LT", "DN", "RT", "End", "Ctrl", "HIDE")
    )

    private val LEFT_LETTERS_LH = arrayOf(
        arrayOf("Z", "X", "C", "V"),
        arrayOf("A", "S", "D", "F", "G"),
        arrayOf("Q", "W", "E", "R", "T")
    )
    private val RIGHT_LETTERS_LH = arrayOf(
        arrayOf("B", "N", "M"),
        arrayOf("H", "J", "K", "L"),
        arrayOf("Y", "U", "I", "O", "P")
    )
    private val LEFT_LETTERS_RH = arrayOf(
        arrayOf("Z", "X", "C"),
        arrayOf("A", "S", "D", "F"),
        arrayOf("Q", "W", "E", "R", "T")
    )
    private val RIGHT_LETTERS_RH = arrayOf(
        arrayOf("V", "B", "N", "M"),
        arrayOf("G", "H", "J", "K", "L"),
        arrayOf("Y", "U", "I", "O", "P")
    )

    private val LEFT_SYMBOLS_1_LH = arrayOf(
        arrayOf("+", "(", ")", "/"),
        arrayOf("@", "#", "$", "_", "&"),
        arrayOf("1", "2", "3", "4", "5")
    )
    private val RIGHT_SYMBOLS_1_LH = arrayOf(
        arrayOf(";", "!", "?"),
        arrayOf("*", "\"", "'", ":"),
        arrayOf("6", "7", "8", "9", "0")
    )
    private val LEFT_SYMBOLS_1_RH = arrayOf(
        arrayOf("+", "(", ")"),
        arrayOf("@", "#", "$", "_"),
        arrayOf("1", "2", "3", "4", "5")
    )
    private val RIGHT_SYMBOLS_1_RH = arrayOf(
        arrayOf("/", ";", "!", "?"),
        arrayOf("&", "*", "\"", "'", ":"),
        arrayOf("6", "7", "8", "9", "0")
    )

    private val LEFT_SYMBOLS_2_LH = arrayOf(
        arrayOf("^", "°", "=", "§"),
        arrayOf("[", "]", "{", "}", "%"),
        arrayOf("~", "\\", "|", "<", ">")
    )
    private val RIGHT_SYMBOLS_2_LH = arrayOf(
        arrayOf("_", "+", "*"),
        arrayOf("©", "®", "™", "•"),
        arrayOf("€", "£", "¥", "¢", "₹")
    )
    private val LEFT_SYMBOLS_2_RH = arrayOf(
        arrayOf("^", "°", "="),
        arrayOf("[", "]", "{", "}"),
        arrayOf("~", "\\", "|", "<", ">")
    )
    private val RIGHT_SYMBOLS_2_RH = arrayOf(
        arrayOf("§", "_", "+", "*"),
        arrayOf("%", "©", "®", "™", "•"),
        arrayOf("€", "£", "¥", "¢", "₹")
    )

    @JvmStatic
    fun splitArcRows(symbolLayer: Int, rightHanded: Boolean, rightSide: Boolean): Array<Array<String>> =
        when (symbolLayer) {
            1 -> if (rightHanded) {
                if (rightSide) RIGHT_SYMBOLS_1_RH else LEFT_SYMBOLS_1_RH
            } else {
                if (rightSide) RIGHT_SYMBOLS_1_LH else LEFT_SYMBOLS_1_LH
            }
            2 -> if (rightHanded) {
                if (rightSide) RIGHT_SYMBOLS_2_RH else LEFT_SYMBOLS_2_RH
            } else {
                if (rightSide) RIGHT_SYMBOLS_2_LH else LEFT_SYMBOLS_2_LH
            }
            else -> if (rightHanded) {
                if (rightSide) RIGHT_LETTERS_RH else LEFT_LETTERS_RH
            } else {
                if (rightSide) RIGHT_LETTERS_LH else LEFT_LETTERS_LH
            }
        }

    @JvmField
    val NUMBER_SUBSCRIPTS: Map<String, String> = "QWERTYUIOP".zip("1234567890")
        .associate { (l, d) -> l.toString() to d.toString() }

    @JvmField
    val SYMBOL_MAP: Map<String, SymbolInfo> = hashMapOf(
        "!" to SymbolInfo(KeyEvent.KEYCODE_1, true),
        "@" to SymbolInfo(KeyEvent.KEYCODE_2, true),
        "#" to SymbolInfo(KeyEvent.KEYCODE_3, true),
        "$" to SymbolInfo(KeyEvent.KEYCODE_4, true),
        "%" to SymbolInfo(KeyEvent.KEYCODE_5, true),
        "^" to SymbolInfo(KeyEvent.KEYCODE_6, true),
        "&" to SymbolInfo(KeyEvent.KEYCODE_7, true),
        "*" to SymbolInfo(KeyEvent.KEYCODE_8, true),
        "(" to SymbolInfo(KeyEvent.KEYCODE_9, true),
        ")" to SymbolInfo(KeyEvent.KEYCODE_0, true),
        "_" to SymbolInfo(KeyEvent.KEYCODE_MINUS, true),
        "+" to SymbolInfo(KeyEvent.KEYCODE_EQUALS, true),
        "{" to SymbolInfo(KeyEvent.KEYCODE_LEFT_BRACKET, true),
        "}" to SymbolInfo(KeyEvent.KEYCODE_RIGHT_BRACKET, true),
        "|" to SymbolInfo(KeyEvent.KEYCODE_BACKSLASH, true),
        ":" to SymbolInfo(KeyEvent.KEYCODE_SEMICOLON, true),
        "\"" to SymbolInfo(KeyEvent.KEYCODE_APOSTROPHE, true),
        "<" to SymbolInfo(KeyEvent.KEYCODE_COMMA, true),
        ">" to SymbolInfo(KeyEvent.KEYCODE_PERIOD, true),
        "?" to SymbolInfo(KeyEvent.KEYCODE_SLASH, true),
        "~" to SymbolInfo(KeyEvent.KEYCODE_GRAVE, true),
        "-" to SymbolInfo(KeyEvent.KEYCODE_MINUS, false),
        "=" to SymbolInfo(KeyEvent.KEYCODE_EQUALS, false),
        "[" to SymbolInfo(KeyEvent.KEYCODE_LEFT_BRACKET, false),
        "]" to SymbolInfo(KeyEvent.KEYCODE_RIGHT_BRACKET, false),
        "\\" to SymbolInfo(KeyEvent.KEYCODE_BACKSLASH, false),
        ";" to SymbolInfo(KeyEvent.KEYCODE_SEMICOLON, false),
        "'" to SymbolInfo(KeyEvent.KEYCODE_APOSTROPHE, false),
        "," to SymbolInfo(KeyEvent.KEYCODE_COMMA, false),
        "." to SymbolInfo(KeyEvent.KEYCODE_PERIOD, false),
        "/" to SymbolInfo(KeyEvent.KEYCODE_SLASH, false),
        "`" to SymbolInfo(KeyEvent.KEYCODE_GRAVE, false)
    )

    @JvmField
    val SYMBOL_CHAR_MAP: Map<String, String> = hashMapOf(
        "1" to "!", "2" to "@", "3" to "#", "4" to "$", "5" to "%",
        "6" to "^", "7" to "&", "8" to "*", "9" to "(", "0" to ")",
        "`" to "~", "-" to "_", "=" to "+", "[" to "{", "]" to "}",
        "\\" to "|", ";" to ":", "'" to "\"", "," to "<", "." to ">", "/" to "?"
    )

    private val KEYCODE_BY_LABEL: Map<String, Int> = HashMap<String, Int>().apply {
        for (i in 0 until 26) put(('A' + i).toString(), KeyEvent.KEYCODE_A + i)
        for (i in 0 until 10) put(i.toString(), KeyEvent.KEYCODE_0 + i)
        for (i in 1..12) put("F$i", KeyEvent.KEYCODE_F1 + (i - 1))
        put("ESC", KeyEvent.KEYCODE_ESCAPE)
        put("`", KeyEvent.KEYCODE_GRAVE)
        put("-", KeyEvent.KEYCODE_MINUS)
        put("=", KeyEvent.KEYCODE_EQUALS)
        put("+", KeyEvent.KEYCODE_PLUS)
        put("@", KeyEvent.KEYCODE_AT)
        put("#", KeyEvent.KEYCODE_POUND)
        put("$", KeyEvent.KEYCODE_4)
        put("_", KeyEvent.KEYCODE_MINUS)
        put("/", KeyEvent.KEYCODE_SLASH)
        put("%", KeyEvent.KEYCODE_5)
        put("&", KeyEvent.KEYCODE_7)
        put("*", KeyEvent.KEYCODE_STAR)
        put("(", KeyEvent.KEYCODE_NUMPAD_LEFT_PAREN)
        put(")", KeyEvent.KEYCODE_NUMPAD_RIGHT_PAREN)
        put("\"", KeyEvent.KEYCODE_APOSTROPHE)
        put("'", KeyEvent.KEYCODE_APOSTROPHE)
        put(":", KeyEvent.KEYCODE_SEMICOLON)
        put(";", KeyEvent.KEYCODE_SEMICOLON)
        put("!", KeyEvent.KEYCODE_1)
        put("?", KeyEvent.KEYCODE_SLASH)
        put("BKSP", KeyEvent.KEYCODE_DEL)
        put("Tab", KeyEvent.KEYCODE_TAB)
        put("[", KeyEvent.KEYCODE_LEFT_BRACKET)
        put("]", KeyEvent.KEYCODE_RIGHT_BRACKET)
        put("\\", KeyEvent.KEYCODE_BACKSLASH)
        put("Caps", KeyEvent.KEYCODE_CAPS_LOCK)
        put("Enter", KeyEvent.KEYCODE_ENTER)
        put("Shift", KeyEvent.KEYCODE_SHIFT_LEFT)
        put("ShiftL", KeyEvent.KEYCODE_SHIFT_LEFT)
        put("ShiftR", KeyEvent.KEYCODE_SHIFT_RIGHT)
        put(",", KeyEvent.KEYCODE_COMMA)
        put("UP", KeyEvent.KEYCODE_DPAD_UP)
        put("▲", KeyEvent.KEYCODE_DPAD_UP)
        put("↑", KeyEvent.KEYCODE_DPAD_UP)
        put("DN", KeyEvent.KEYCODE_DPAD_DOWN)
        put("DOWN", KeyEvent.KEYCODE_DPAD_DOWN)
        put("▼", KeyEvent.KEYCODE_DPAD_DOWN)
        put("↓", KeyEvent.KEYCODE_DPAD_DOWN)
        put("LT", KeyEvent.KEYCODE_DPAD_LEFT)
        put("LEFT", KeyEvent.KEYCODE_DPAD_LEFT)
        put("◀", KeyEvent.KEYCODE_DPAD_LEFT)
        put("←", KeyEvent.KEYCODE_DPAD_LEFT)
        put("RT", KeyEvent.KEYCODE_DPAD_RIGHT)
        put("RIGHT", KeyEvent.KEYCODE_DPAD_RIGHT)
        put("▶", KeyEvent.KEYCODE_DPAD_RIGHT)
        put("→", KeyEvent.KEYCODE_DPAD_RIGHT)
        put("PGUP", KeyEvent.KEYCODE_PAGE_UP)
        put("PGDN", KeyEvent.KEYCODE_PAGE_DOWN)
        put("DEL", KeyEvent.KEYCODE_FORWARD_DEL)
        put(".", KeyEvent.KEYCODE_PERIOD)
        put("Ctrl", KeyEvent.KEYCODE_CTRL_LEFT)
        put("CtrlL", KeyEvent.KEYCODE_CTRL_LEFT)
        put("CtrlR", KeyEvent.KEYCODE_CTRL_RIGHT)
        put("Alt", KeyEvent.KEYCODE_ALT_LEFT)
        put("AltL", KeyEvent.KEYCODE_ALT_LEFT)
        put("AltR", KeyEvent.KEYCODE_ALT_RIGHT)
        put("Home", KeyEvent.KEYCODE_MOVE_HOME)
        put("End", KeyEvent.KEYCODE_MOVE_END)
        put("SUPER", KeyEvent.KEYCODE_META_LEFT)
        put("Meta", KeyEvent.KEYCODE_META_LEFT)
        put("MetaL", KeyEvent.KEYCODE_META_LEFT)
        put("Space", KeyEvent.KEYCODE_SPACE)
    }

    private val WEIGHT_BY_LABEL = mapOf(
        "BKSP" to 2.0f,
        "Tab" to 1.5f,
        "Caps" to 1.5f,
        "Enter" to 1.5f,
        "ShiftL" to 1.75f,
        "ShiftR" to 1.75f,
        "CtrlL" to 1.5f,
        "CtrlR" to 1.5f,
        "AltL" to 1.5f,
        "AltR" to 1.5f,
        "Space" to 3.0f
    )

    @JvmStatic
    fun getKeyCodeForLabel(label: String): Int = KEYCODE_BY_LABEL[label] ?: KeyEvent.KEYCODE_UNKNOWN

    @JvmStatic
    fun getWeightForLabel(label: String): Float = WEIGHT_BY_LABEL[label] ?: 1.0f
}
