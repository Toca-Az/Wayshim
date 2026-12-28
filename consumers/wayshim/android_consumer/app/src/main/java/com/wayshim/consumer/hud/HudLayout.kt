package com.wayshim.consumer.hud

import org.json.JSONArray
import org.json.JSONException
import org.json.JSONObject

/**
 * Encapsulates an orientation layout (Portrait vs Landscape) containing floating buttons and a dock strip.
 */
class HudLayout {
    @JvmField var dockEnabled: Boolean = true
    @JvmField var dockScrollable: Boolean = false
    @JvmField var dockHeightDp: Int = 40
    @JvmField var dockBgColor: Int = 0xCC11111B.toInt()
    @JvmField var dockItems: MutableList<HudButton> = ArrayList()
    @JvmField var floatingButtons: MutableList<HudButton> = ArrayList()

    @Throws(JSONException::class)
    fun toJSON(): JSONObject = JSONObject().apply {
        put("dock_enabled", dockEnabled)
        put("dock_scrollable", dockScrollable)
        put("dock_height_dp", dockHeightDp)
        put("dock_bg_color", dockBgColor)
        put("dock_items", JSONArray().apply { dockItems.forEach { put(it.toJSON()) } })
        put("floating_buttons", JSONArray().apply { floatingButtons.forEach { put(it.toJSON()) } })
    }

    companion object {
        @JvmStatic
        fun fromJSON(obj: JSONObject?): HudLayout {
            if (obj == null) return HudLayout()
            return HudLayout().apply {
                dockEnabled = obj.optBoolean("dock_enabled", true)
                dockScrollable = obj.optBoolean("dock_scrollable", false)
                dockHeightDp = obj.optInt("dock_height_dp", 40)
                dockBgColor = obj.optInt("dock_bg_color", 0xCC11111B.toInt())
                obj.optJSONArray("dock_items")?.let { arr ->
                    for (i in 0 until arr.length()) {
                        HudButton.fromJSON(arr.optJSONObject(i))?.let { dockItems.add(it) }
                    }
                }
                obj.optJSONArray("floating_buttons")?.let { arr ->
                    for (i in 0 until arr.length()) {
                        HudButton.fromJSON(arr.optJSONObject(i))?.let { floatingButtons.add(it) }
                    }
                }
            }
        }
    }
}
