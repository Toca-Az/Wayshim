package com.wayshim.consumer.hud

import org.json.JSONException
import org.json.JSONObject

/**
 * Root profile managing separate Portrait and Landscape layouts, persistence, and default factory presets.
 */
class HudLayoutProfile {
    @JvmField var version: Int = 3
    @JvmField var profileName: String = "Desktop WM Profile"
    @JvmField var firstTimeNoticeShown: Boolean = false

    @JvmField var portraitLayout: HudLayout = createDefaultPortraitLayout()
    @JvmField var landscapeLayout: HudLayout = createSteamDeckLayout()
    @JvmField var keyboardPortraitLayout: HudLayout = HudLayout()
    @JvmField var keyboardLandscapeLayout: HudLayout = HudLayout()

    private val extraLayouts = Array(2) { Array(4) { HudLayout() } }

    fun getLayout(slot: Int, landscape: Boolean, keyboard: Boolean): HudLayout {
        if (slot !in 1..2) {
            return if (keyboard) {
                if (landscape) keyboardLandscapeLayout else keyboardPortraitLayout
            } else {
                if (landscape) landscapeLayout else portraitLayout
            }
        }
        return extraLayouts[slot - 1][(if (keyboard) 2 else 0) + (if (landscape) 1 else 0)]
    }

    @Throws(JSONException::class)
    fun exportSlot(slot: Int): JSONObject {
        if (slot !in 0..2) throw JSONException("Invalid layout slot")
        val layouts = JSONObject().apply {
            put("portrait", getLayout(slot, false, false).toJSON())
            put("landscape", getLayout(slot, true, false).toJSON())
            put("keyboard_portrait", getLayout(slot, false, true).toJSON())
            put("keyboard_landscape", getLayout(slot, true, true).toJSON())
        }
        return JSONObject().apply {
            put("format", "wayshim-hud-layout")
            put("version", 1)
            put("layout", layouts)
        }
    }

    @Throws(JSONException::class)
    fun importSlot(document: JSONObject, source: Int, destination: Int) {
        if (source !in 0..2 || destination !in 0..2) throw JSONException("Invalid layout slot")
        val portable = "wayshim-hud-layout" == document.optString("format")
        if (document.has("format") && !portable) throw JSONException("Unknown layout format")
        val layouts = when {
            portable -> document.getJSONObject("layout")
            source == 0 -> document
            else -> document.getJSONObject("layout_${source + 1}")
        }
        val keys = if (portable || source != 0) {
            arrayOf("portrait", "landscape", "keyboard_portrait", "keyboard_landscape")
        } else {
            arrayOf("portrait_layout", "landscape_layout", "keyboard_portrait_layout", "keyboard_landscape_layout")
        }
        val parsed = Array(4) { i ->
            if (!portable && source == 0 && i >= 2 && !layouts.has(keys[i])) {
                HudLayout()
            } else {
                val item = layouts.getJSONObject(keys[i])
                if ((item.has("floating_buttons") && item.optJSONArray("floating_buttons") == null) ||
                    (item.has("dock_items") && item.optJSONArray("dock_items") == null)
                ) {
                    throw JSONException("Invalid layout controls")
                }
                HudLayout.fromJSON(item)
            }
        }
        if (destination == 0) {
            portraitLayout = parsed[0]
            landscapeLayout = parsed[1]
            keyboardPortraitLayout = parsed[2]
            keyboardLandscapeLayout = parsed[3]
        } else {
            System.arraycopy(parsed, 0, extraLayouts[destination - 1], 0, parsed.size)
        }
    }

    @Throws(JSONException::class)
    fun toJSON(): JSONObject = JSONObject().apply {
        put("version", version)
        put("profile_name", profileName)
        put("first_time_notice_shown", firstTimeNoticeShown)
        put("portrait_layout", portraitLayout.toJSON())
        put("landscape_layout", landscapeLayout.toJSON())
        put("keyboard_portrait_layout", keyboardPortraitLayout.toJSON())
        put("keyboard_landscape_layout", keyboardLandscapeLayout.toJSON())
        for (slot in 1..2) {
            put("layout_${slot + 1}", JSONObject().apply {
                put("portrait", getLayout(slot, false, false).toJSON())
                put("landscape", getLayout(slot, true, false).toJSON())
                put("keyboard_portrait", getLayout(slot, false, true).toJSON())
                put("keyboard_landscape", getLayout(slot, true, true).toJSON())
            })
        }
    }

    companion object {
        @JvmStatic
        fun createDefaultPortraitLayout(): HudLayout = HudLayout().apply {
            dockEnabled = false
            floatingButtons.add(HudButton().apply {
                widgetType = HudButton.WIDGET_SUPER_GESTURE
                label = ""
                posXPercent = 0.817f
                posYPercent = 0.397f
                widthDp = 120
                heightDp = 30
                cornerRadiusDp = 0
                opacity = 0.85f
                action = HudAction.key(0)
                swipeLeftAction = HudAction.combo(125, 105)
                swipeRightAction = HudAction.combo(125, 106)
                swipeUpAction = HudAction.combo(125, 33)
                swipeDownAction = HudAction.system("toggle_ime")
                swipeThresholdDp = 30
            })
            floatingButtons.add(HudButton().apply {
                label = "Q"
                posXPercent = 0.919f
                posYPercent = 0.437f
                widthDp = 36
                heightDp = 36
                cornerRadiusDp = 0
                opacity = 0.85f
                action = HudAction.combo(125, 16)
                popupAction = HudAction.system("open_settings")
                sendOnRelease = true
            })
            floatingButtons.add(HudButton().apply {
                label = "OV"
                posXPercent = 0.812f
                posYPercent = 0.437f
                widthDp = 36
                heightDp = 36
                cornerRadiusDp = 0
                opacity = 0.85f
                action = HudAction.combo(125, 24)
                sendOnRelease = true
                popupAction = HudAction.key(28)
            })
            floatingButtons.add(HudButton().apply {
                label = "CP"
                posXPercent = 0.715f
                posYPercent = 0.437f
                widthDp = 36
                heightDp = 36
                cornerRadiusDp = 0
                opacity = 0.85f
                action = HudAction.combo(29, 42, 47)
                sendOnRelease = true
                popupAction = HudAction.combo(29, 42, 46)
            })
        }

        @JvmStatic
        fun createSteamDeckLayout(): HudLayout = HudLayout().apply {
            dockEnabled = false
            floatingButtons.add(HudButton().apply {
                widgetType = HudButton.WIDGET_DPAD
                label = "D-PAD"
                widthDp = 124
                heightDp = 124
                cornerRadiusDp = 62
                posXPercent = 0.07046875f
                posYPercent = 0.6173611f
            })
            floatingButtons.add(HudButton().apply {
                label = "⚙"
                action = HudAction.system("open_settings")
                widthDp = 42
                heightDp = 30
                cornerRadiusDp = 0
                posXPercent = 0.1104688f
                posYPercent = 0.9309028f
            })
            floatingButtons.add(HudButton().apply {
                widgetType = HudButton.WIDGET_SCROLLBAR
                label = "☰"
                trackpointMode = "horizontal"
                trackpointSensitivity = 1.5f
                trackpointDeadzoneDp = 4
                widthDp = 92
                heightDp = 22
                cornerRadiusDp = 0
                posXPercent = 0.9200000f
                posYPercent = 0.6173611f
            })
            floatingButtons.add(HudButton().apply {
                widgetType = HudButton.WIDGET_TOUCHPAD
                label = "TOUCHPAD"
                trackpointMode = "mouse"
                trackpointSensitivity = 1.4f
                trackpointDeadzoneDp = 4
                widthDp = 92
                heightDp = 92
                cornerRadiusDp = 0
                posXPercent = 0.9200000f
                posYPercent = 0.7729167f
            })
            floatingButtons.add(HudButton().apply {
                label = "KB"
                action = HudAction.system("toggle_vk")
                sendOnRelease = true
                longPressAction = HudAction.system("toggle_hud_hidden")
                widthDp = 42
                heightDp = 30
                cornerRadiusDp = 0
                posXPercent = 0.8926563f
                posYPercent = 0.9333333f
            })
        }

        @JvmStatic
        fun fromJSON(jsonStr: String?): HudLayoutProfile {
            if (jsonStr.isNullOrBlank()) return HudLayoutProfile()
            return try {
                val obj = JSONObject(jsonStr)
                HudLayoutProfile().apply {
                    version = obj.optInt("version", 2)
                    profileName = obj.optString("profile_name", "Desktop WM Profile")
                    firstTimeNoticeShown = obj.optBoolean("first_time_notice_shown", false)
                    if (obj.has("portrait_layout")) portraitLayout = HudLayout.fromJSON(obj.optJSONObject("portrait_layout"))
                    if (obj.has("landscape_layout")) landscapeLayout = HudLayout.fromJSON(obj.optJSONObject("landscape_layout"))
                    if (obj.has("keyboard_portrait_layout")) {
                        keyboardPortraitLayout = HudLayout.fromJSON(obj.optJSONObject("keyboard_portrait_layout"))
                    }
                    if (obj.has("keyboard_landscape_layout")) {
                        keyboardLandscapeLayout = HudLayout.fromJSON(obj.optJSONObject("keyboard_landscape_layout"))
                    }
                    val keys = arrayOf("portrait", "landscape", "keyboard_portrait", "keyboard_landscape")
                    for (slot in 1..2) {
                        val extra = obj.optJSONObject("layout_${slot + 1}") ?: continue
                        for (i in keys.indices) {
                            extra.optJSONObject(keys[i])?.let { extraLayouts[slot - 1][i] = HudLayout.fromJSON(it) }
                        }
                    }
                    version = 3
                }
            } catch (_: Exception) {
                HudLayoutProfile()
            }
        }
    }
}
