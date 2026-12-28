package com.wayshim.consumer.hud

import android.view.View
import org.json.JSONArray
import org.json.JSONException
import org.json.JSONObject

/**
 * Encapsulates an action triggered by a HUD widget (single key, combo macro, text, or system command).
 */
class HudAction {
    @JvmField var type: String = TYPE_KEY
    @JvmField var code: Int = 0
    @JvmField var repeat: Boolean = false
    @JvmField var text: String = ""
    @JvmField var systemCommand: String = ""
    @JvmField var comboKeys: MutableList<Int> = ArrayList()

    fun interface KeySink {
        fun sendKey(down: Boolean, evdevCode: Int)
    }

    fun interface MouseSink {
        fun sendButton(buttonCode: Int, pressed: Boolean)
    }

    @Throws(JSONException::class)
    fun toJSON(): JSONObject = JSONObject().apply {
        put("type", type)
        when (type) {
            TYPE_KEY, TYPE_MODIFIER -> {
                put("code", code)
                put("repeat", repeat)
            }
            TYPE_COMBO -> {
                put("combo_keys", JSONArray().apply { comboKeys.forEach { put(it) } })
            }
            TYPE_TEXT -> put("text", text)
            TYPE_SYSTEM -> put("command", systemCommand)
        }
    }

    fun copy(): HudAction = HudAction().also { c ->
        c.type = type
        c.code = code
        c.repeat = repeat
        c.text = text
        c.systemCommand = systemCommand
        c.comboKeys.addAll(comboKeys)
    }

    companion object {
        const val TYPE_KEY = "key"
        const val TYPE_MODIFIER = "modifier"
        const val TYPE_COMBO = "combo"
        const val TYPE_TEXT = "text"
        const val TYPE_SYSTEM = "system"

        @JvmStatic
        fun key(evdevCode: Int): HudAction = HudAction().apply {
            type = TYPE_KEY
            code = evdevCode
        }

        @JvmStatic
        fun modifier(evdevCode: Int): HudAction = HudAction().apply {
            type = TYPE_MODIFIER
            code = evdevCode
        }

        @JvmStatic
        fun combo(vararg evdevCodes: Int): HudAction = HudAction().apply {
            type = TYPE_COMBO
            for (c in evdevCodes) comboKeys.add(c)
        }

        @JvmStatic
        fun text(text: String): HudAction = HudAction().apply {
            type = TYPE_TEXT
            this.text = text
        }

        @JvmStatic
        fun system(command: String): HudAction = HudAction().apply {
            type = TYPE_SYSTEM
            systemCommand = command
        }

        @JvmStatic
        internal fun isRemovedDeckCommand(obj: JSONObject?): Boolean {
            if (obj == null || TYPE_SYSTEM != obj.optString("type")) return false
            val command = obj.optString("command")
            return command == "toggle_steam_deck" || command == "exit_steam_deck"
        }

        @JvmStatic
        fun fromJSON(obj: JSONObject?): HudAction {
            if (obj == null) return key(0)
            // Old profiles can still contain the removed mode in any action slot.
            if (isRemovedDeckCommand(obj)) return key(0)
            val parsedType = obj.optString("type", TYPE_KEY)
            if (parsedType == "gamepad") return key(0)
            return HudAction().apply {
                type = parsedType
                code = obj.optInt("code", 0)
                repeat = obj.optBoolean("repeat", false)
                text = obj.optString("text", "")
                systemCommand = obj.optString("command", "")
                obj.optJSONArray("combo_keys")?.let { arr ->
                    for (i in 0 until arr.length()) comboKeys.add(arr.optInt(i))
                }
            }
        }

        @JvmStatic
        fun sendComboKeys(scheduler: View?, comboKeys: List<Int>?, sink: KeySink?) {
            if (scheduler == null || sink == null || comboKeys.isNullOrEmpty()) return
            for (k in comboKeys) sink.sendKey(true, k)
            scheduler.postDelayed({
                for (i in comboKeys.size - 1 downTo 0) sink.sendKey(false, comboKeys[i])
            }, 50)
        }

        @JvmStatic
        fun sendMouseClick(scheduler: View?, buttonCode: Int, sink: MouseSink?) {
            if (scheduler == null || sink == null) return
            sink.sendButton(buttonCode, true)
            scheduler.postDelayed({ sink.sendButton(buttonCode, false) }, 50)
        }
    }
}
