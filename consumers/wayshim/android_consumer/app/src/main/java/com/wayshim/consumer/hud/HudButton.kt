package com.wayshim.consumer.hud

import org.json.JSONArray
import org.json.JSONException
import org.json.JSONObject
import java.util.UUID

/**
 * Model representing a single customizable on-screen widget (Button, TrackPoint, Super Gesture).
 */
class HudButton {
    enum class WidgetKind {
        KEY,
        SUPER_GESTURE,
        TRACKPOINT,
        TOUCHPAD,
        SCROLLBAR,
        DPAD,
        GROUP
    }

    @JvmField var id: String = UUID.randomUUID().toString()
    @JvmField var widgetType: String = WIDGET_STANDARD
    @JvmField var label: String = "BTN"

    @JvmField var posXPercent: Float = 0.5f
    @JvmField var posYPercent: Float = 0.5f

    @JvmField var widthDp: Int = 64
    @JvmField var heightDp: Int = 40
    @JvmField var padDp: Int = 8
    @JvmField var cornerShape: Int = CORNER_ALL
    @JvmField var cornerRadiusDp: Int = 0
    @JvmField var opacity: Float = 0.85f

    @JvmField var bgColor: Int = DEFAULT_BG_COLOR
    @JvmField var textColor: Int = DEFAULT_TEXT_COLOR
    @JvmField var activeColor: Int = DEFAULT_ACTIVE_COLOR
    @JvmField var borderStrokeWidthDp: Int = 1
    @JvmField var borderColor: Int = DEFAULT_BORDER_COLOR
    @JvmField var iconId: String? = null
    @JvmField var styleVariant: Int = 0
    @JvmField var textAlign: Int = ALIGN_CENTER

    @JvmField var action: HudAction = HudAction()
    @JvmField var sendOnRelease: Boolean = false
    @JvmField var children: MutableList<HudButton> = ArrayList()
    @JvmField var popupAction: HudAction? = null
    @JvmField var longPressAction: HudAction? = null
    @JvmField var longPressMs: Int = 1000

    @JvmField var swipeLeftAction: HudAction? = HudAction.combo(125, 105)
    @JvmField var swipeRightAction: HudAction? = HudAction.combo(125, 106)
    @JvmField var swipeUpAction: HudAction? = HudAction.combo(125, 24)
    @JvmField var swipeDownAction: HudAction? = HudAction.combo(125, 57)
    @JvmField var swipeThresholdDp: Int = 30

    @JvmField var trackpointSensitivity: Float = 1.5f
    @JvmField var trackpointDeadzoneDp: Int = 4
    @JvmField var trackpointMode: String? = MODE_MOUSE

    @JvmField var hapticEnabled: Boolean = true

    @JvmField var dpadUpAction: HudAction? = HudAction.key(103)
    @JvmField var dpadDownAction: HudAction? = HudAction.key(108)
    @JvmField var dpadLeftAction: HudAction? = HudAction.key(105)
    @JvmField var dpadRightAction: HudAction? = HudAction.key(106)

    fun directionalAction(slot: Int): HudAction? {
        val dpad = WIDGET_DPAD == widgetType
        return when (slot) {
            2 -> if (dpad) dpadLeftAction else swipeLeftAction
            3 -> if (dpad) dpadRightAction else swipeRightAction
            4 -> if (dpad) dpadUpAction else swipeUpAction
            5 -> if (dpad) dpadDownAction else swipeDownAction
            else -> throw IllegalArgumentException("Invalid direction slot")
        }
    }

    fun setDirectionalAction(slot: Int, value: HudAction?) {
        if (WIDGET_DPAD == widgetType) {
            when (slot) {
                2 -> dpadLeftAction = value
                3 -> dpadRightAction = value
                4 -> dpadUpAction = value
                5 -> dpadDownAction = value
                else -> throw IllegalArgumentException("Invalid direction slot")
            }
        } else {
            when (slot) {
                2 -> swipeLeftAction = value
                3 -> swipeRightAction = value
                4 -> swipeUpAction = value
                5 -> swipeDownAction = value
                else -> throw IllegalArgumentException("Invalid direction slot")
            }
        }
    }

    @Throws(JSONException::class)
    fun toJSON(): JSONObject = JSONObject().apply {
        put("id", id)
        put("widget_type", widgetType)
        put("label", label)
        put("pos_x_pct", posXPercent.toDouble())
        put("pos_y_pct", posYPercent.toDouble())
        put("width_dp", widthDp)
        put("height_dp", heightDp)
        put("corner_shape", cornerShape)
        put("corner_radius_dp", cornerRadiusDp)
        put("opacity", opacity.toDouble())
        put("bg_color", bgColor)
        put("text_color", textColor)
        put("active_color", activeColor)
        put("border_stroke_width_dp", borderStrokeWidthDp)
        put("border_color", borderColor)
        if (iconId != null) put("icon_id", iconId)
        put("style_variant", styleVariant)
        put("text_align", textAlign)
        put("action", action.toJSON())
        put("send_on_release", sendOnRelease)
        if (popupAction != null) put("popup_action", actionJSON(popupAction))
        // Explicit null distinguishes a cleared binding from a pre-migration profile.
        put("long_press_action", actionJSON(longPressAction))
        put("long_press_ms", longPressMs)

        when (widgetType) {
            WIDGET_SUPER_GESTURE -> {
                put("swipe_left", actionJSON(swipeLeftAction))
                put("swipe_right", actionJSON(swipeRightAction))
                put("swipe_up", actionJSON(swipeUpAction))
                put("swipe_down", actionJSON(swipeDownAction))
                put("swipe_threshold_dp", swipeThresholdDp)
            }
            WIDGET_TRACKPOINT, WIDGET_TOUCHPAD, WIDGET_SCROLLBAR -> {
                put("trackpoint_sensitivity", trackpointSensitivity.toDouble())
                put("trackpoint_deadzone_dp", trackpointDeadzoneDp)
                put("trackpoint_mode", trackpointMode ?: MODE_MOUSE)
            }
        }
        if (WIDGET_DPAD == widgetType) {
            put("dpad_up", actionJSON(dpadUpAction))
            put("dpad_down", actionJSON(dpadDownAction))
            put("dpad_left", actionJSON(dpadLeftAction))
            put("dpad_right", actionJSON(dpadRightAction))
        }
        put("haptic_enabled", hapticEnabled)
        if (WIDGET_GROUP == widgetType) {
            put("pad_dp", padDp)
            put("children", JSONArray().apply { children.forEach { put(it.toJSON()) } })
        }
    }

    fun resolveBgColor(): Int = if (bgColor != 0) bgColor else DEFAULT_BG_COLOR
    fun resolveTextColor(): Int = if (textColor != 0) textColor else DEFAULT_TEXT_COLOR
    fun resolveActiveColor(): Int = if (activeColor != 0) activeColor else DEFAULT_ACTIVE_COLOR
    fun resolveBorderColor(): Int = if (borderColor != 0) borderColor else DEFAULT_BORDER_COLOR
    fun resolveFillColor(active: Boolean): Int =
        withOpacity(if (active) resolveActiveColor() else resolveBgColor(), opacity)

    fun isVirtualKeyboardToggle(): Boolean =
        HudAction.TYPE_SYSTEM == action.type && "toggle_vk" == action.systemCommand

    fun canToggleHudVisibility(): Boolean = when (widgetType) {
        WIDGET_STANDARD ->
            isHudVisibilityAction(action) || isHudVisibilityAction(popupAction) || isHudVisibilityAction(longPressAction)
        WIDGET_SUPER_GESTURE ->
            isHudVisibilityAction(action) || isHudVisibilityAction(swipeLeftAction) ||
                isHudVisibilityAction(swipeRightAction) || isHudVisibilityAction(swipeUpAction) ||
                isHudVisibilityAction(swipeDownAction)
        WIDGET_DPAD ->
            isHudVisibilityAction(dpadUpAction) || isHudVisibilityAction(dpadDownAction) ||
                isHudVisibilityAction(dpadLeftAction) || isHudVisibilityAction(dpadRightAction)
        WIDGET_GROUP -> children.any { it.canToggleHudVisibility() }
        else -> false
    }

    fun duplicate(): HudButton = HudButton().also { d ->
        d.id = UUID.randomUUID().toString()
        d.widgetType = widgetType
        d.label = label
        d.posXPercent = minOf(0.95f, posXPercent + 0.04f)
        d.posYPercent = minOf(0.95f, posYPercent + 0.04f)
        d.widthDp = widthDp
        d.heightDp = heightDp
        d.cornerShape = cornerShape
        d.cornerRadiusDp = cornerRadiusDp
        d.opacity = opacity
        d.bgColor = bgColor
        d.textColor = textColor
        d.activeColor = activeColor
        d.borderStrokeWidthDp = borderStrokeWidthDp
        d.borderColor = borderColor
        d.iconId = iconId
        d.styleVariant = styleVariant
        d.textAlign = textAlign
        d.action = action.copy()
        d.sendOnRelease = sendOnRelease
        d.popupAction = popupAction?.copy()
        d.longPressAction = longPressAction?.copy()
        d.longPressMs = longPressMs
        d.swipeLeftAction = swipeLeftAction?.copy()
        d.swipeRightAction = swipeRightAction?.copy()
        d.swipeUpAction = swipeUpAction?.copy()
        d.swipeDownAction = swipeDownAction?.copy()
        d.dpadUpAction = dpadUpAction?.copy()
        d.dpadDownAction = dpadDownAction?.copy()
        d.dpadLeftAction = dpadLeftAction?.copy()
        d.dpadRightAction = dpadRightAction?.copy()
        d.swipeThresholdDp = swipeThresholdDp
        d.trackpointSensitivity = trackpointSensitivity
        d.trackpointDeadzoneDp = trackpointDeadzoneDp
        d.trackpointMode = trackpointMode
        d.hapticEnabled = hapticEnabled
        d.padDp = padDp
        children.forEach { d.children.add(it.duplicate()) }
    }

    companion object {
        const val WIDGET_STANDARD = "button"
        const val WIDGET_SUPER_GESTURE = "super_gesture"
        const val WIDGET_TRACKPOINT = "trackpoint"
        const val WIDGET_TOUCHPAD = "touchpad"
        const val WIDGET_SCROLLBAR = "scrollbar"
        const val WIDGET_DPAD = "dpad"
        const val WIDGET_GROUP = "group"

        const val CORNER_TOP_LEFT = 1
        const val CORNER_TOP_RIGHT = 2
        const val CORNER_BOTTOM_LEFT = 3
        const val CORNER_BOTTOM_RIGHT = 4
        const val CORNER_LEFT_BOTH = 5
        const val CORNER_RIGHT_BOTH = 6
        const val CORNER_ALL = 7
        const val CORNER_NONE = 8

        const val DEFAULT_BG_COLOR = 0xBA3B3F4A.toInt()
        const val DEFAULT_TEXT_COLOR = 0xFFF8FAFC.toInt()
        const val DEFAULT_ACTIVE_COLOR = 0xFF7B2CBF.toInt()
        const val DEFAULT_BORDER_COLOR = 0x99DCE0E8.toInt()
        const val DEFAULT_TOUCH_ACCENT_COLOR = 0xFFB87BFF.toInt()

        const val ALIGN_CENTER = 0
        const val ALIGN_LEFT = 1
        const val ALIGN_RIGHT = 2

        const val LONG_PRESS_MIN_MS = 500
        const val LONG_PRESS_MAX_MS = 3000

        const val MODE_MOUSE = "mouse"
        const val MODE_SCROLL = "scroll"

        @Throws(JSONException::class)
        private fun actionJSON(value: HudAction?): Any = value?.toJSON() ?: JSONObject.NULL

        @JvmStatic
        fun fromJSON(obj: JSONObject?): HudButton? {
            if (obj == null) return null
            val oldAction = obj.optJSONObject("action")
            if (WIDGET_STANDARD == obj.optString("widget_type", WIDGET_STANDARD) &&
                oldAction != null && "gamepad" == oldAction.optString("type")
            ) return null
            if (WIDGET_STANDARD == obj.optString("widget_type", WIDGET_STANDARD) &&
                HudAction.isRemovedDeckCommand(oldAction) &&
                obj.optJSONObject("popup_action") == null
            ) return null

            return HudButton().apply {
                id = obj.optString("id", UUID.randomUUID().toString())
                widgetType = obj.optString("widget_type", WIDGET_STANDARD)
                label = obj.optString("label", "BTN")
                posXPercent = obj.optDouble("pos_x_pct", 0.5).toFloat()
                posYPercent = obj.optDouble("pos_y_pct", 0.5).toFloat()
                widthDp = obj.optInt("width_dp", 64)
                heightDp = obj.optInt("height_dp", 40)
                cornerShape = obj.optInt("corner_shape", CORNER_ALL)
                cornerRadiusDp = obj.optInt("corner_radius_dp", 0)
                opacity = obj.optDouble("opacity", 0.85).toFloat()
                bgColor = obj.optInt("bg_color", DEFAULT_BG_COLOR)
                textColor = obj.optInt("text_color", DEFAULT_TEXT_COLOR)
                activeColor = obj.optInt("active_color", DEFAULT_ACTIVE_COLOR)
                borderStrokeWidthDp = obj.optInt("border_stroke_width_dp", 1)
                borderColor = obj.optInt("border_color", DEFAULT_BORDER_COLOR)
                if (obj.has("icon_id") && !obj.isNull("icon_id")) {
                    iconId = obj.optString("icon_id")
                }
                styleVariant = obj.optInt("style_variant", 0)
                textAlign = obj.optInt("text_align", ALIGN_CENTER)
                action = HudAction.fromJSON(obj.optJSONObject("action"))
                if (obj.has("popup_action")) popupAction = HudAction.fromJSON(obj.optJSONObject("popup_action"))
                if (obj.has("long_press_action")) {
                    val longAction = obj.optJSONObject("long_press_action")
                    longPressAction = longAction?.let { HudAction.fromJSON(it) }
                } else if (WIDGET_STANDARD == widgetType && isVirtualKeyboardToggle()) {
                    longPressAction = HudAction.system("toggle_hud_hidden")
                }
                longPressMs = obj.optInt("long_press_ms", 1000)
                    .coerceIn(LONG_PRESS_MIN_MS, LONG_PRESS_MAX_MS)
                sendOnRelease = obj.optBoolean(
                    "send_on_release",
                    (popupAction != null || longPressAction != null) && !action.repeat
                )

                if (obj.has("swipe_left")) swipeLeftAction = HudAction.fromJSON(obj.optJSONObject("swipe_left"))
                if (obj.has("swipe_right")) swipeRightAction = HudAction.fromJSON(obj.optJSONObject("swipe_right"))
                if (obj.has("swipe_up")) swipeUpAction = HudAction.fromJSON(obj.optJSONObject("swipe_up"))
                if (obj.has("swipe_down")) swipeDownAction = HudAction.fromJSON(obj.optJSONObject("swipe_down"))
                if (obj.has("dpad_up")) dpadUpAction = HudAction.fromJSON(obj.optJSONObject("dpad_up"))
                if (obj.has("dpad_down")) dpadDownAction = HudAction.fromJSON(obj.optJSONObject("dpad_down"))
                if (obj.has("dpad_left")) dpadLeftAction = HudAction.fromJSON(obj.optJSONObject("dpad_left"))
                if (obj.has("dpad_right")) dpadRightAction = HudAction.fromJSON(obj.optJSONObject("dpad_right"))
                swipeThresholdDp = obj.optInt("swipe_threshold_dp", 30)

                trackpointSensitivity = obj.optDouble("trackpoint_sensitivity", 1.5).toFloat()
                trackpointDeadzoneDp = obj.optInt("trackpoint_deadzone_dp", 4)
                trackpointMode = obj.optString("trackpoint_mode", MODE_MOUSE)
                if (trackpointMode == "stick_left" || trackpointMode == "stick_right") {
                    trackpointMode = MODE_MOUSE
                }
                hapticEnabled = obj.optBoolean("haptic_enabled", true)

                if (WIDGET_GROUP == widgetType) {
                    padDp = obj.optInt("pad_dp", 8)
                    obj.optJSONArray("children")?.let { kids ->
                        for (i in 0 until kids.length()) {
                            fromJSON(kids.optJSONObject(i))?.let { children.add(it) }
                        }
                    }
                }
            }
        }

        @JvmStatic
        fun withOpacity(argb: Int, opacity: Float): Int {
            val origAlpha = argb ushr 24
            val finalAlpha = Math.round(opacity * origAlpha)
            return (argb and 0x00FFFFFF) or (finalAlpha shl 24)
        }

        private fun isHudVisibilityAction(action: HudAction?): Boolean =
            action != null && HudAction.TYPE_SYSTEM == action.type &&
                "toggle_hud_hidden" == action.systemCommand
    }
}
