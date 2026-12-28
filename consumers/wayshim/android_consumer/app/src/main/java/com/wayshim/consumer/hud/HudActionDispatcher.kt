package com.wayshim.consumer.hud

import android.view.View
import java.util.function.IntConsumer

/**
 * Modifier latch state and [HudAction] dispatch for [HudOverlayView].
 */
internal class HudActionDispatcher {
    private class ModState(val evdev: Int) {
        var active = false
        var locked = false
    }

    private val modifiers = HashMap<Int, ModState>()

    fun reset(host: HudOverlayView.HudHost?) {
        for (m in modifiers.values) {
            if (m.active) host?.sendKey(1, m.evdev)
            m.active = false
            m.locked = false
        }
    }

    fun dispatch(
        anchor: View,
        host: HudOverlayView.HudHost?,
        action: HudAction?,
        isEditMode: Boolean,
        toggleHudHidden: Runnable,
        switchLayoutSlot: IntConsumer
    ) {
        if (action == null || host == null || isEditMode) return

        when (action.type) {
            HudAction.TYPE_KEY -> {
                if (action.code <= 0) return
                sendWithModifiers(host) {
                    host.sendKey(0, action.code)
                    host.sendKey(1, action.code)
                }
            }
            HudAction.TYPE_MODIFIER -> toggleModifier(action.code)
            HudAction.TYPE_COMBO -> HudAction.sendComboKeys(anchor, action.comboKeys) { down, code ->
                host.sendKey(if (down) 0 else 1, code)
            }
            HudAction.TYPE_TEXT -> sendWithModifiers(host) {
                host.sendTextInput(action.text.toByteArray())
            }
            HudAction.TYPE_SYSTEM -> when (action.systemCommand) {
                "switch_layout_1" -> anchor.post { switchLayoutSlot.accept(0) }
                "switch_layout_2" -> anchor.post { switchLayoutSlot.accept(1) }
                "switch_layout_3" -> anchor.post { switchLayoutSlot.accept(2) }
                "toggle_vk" -> host.toggleVirtualKeyboard()
                "toggle_hud_hidden" -> toggleHudHidden.run()
                "open_settings" -> host.openSettings()
                "clipboard_push" -> host.pushClipboardToRemote()
                "clipboard_pull" -> host.pullClipboardFromRemote()
                "mouse_left" -> HudAction.sendMouseClick(anchor, 0x110, host::sendMouseButton)
                "mouse_right" -> HudAction.sendMouseClick(anchor, 0x111, host::sendMouseButton)
                "mouse_middle" -> HudAction.sendMouseClick(anchor, 0x112, host::sendMouseButton)
            }
        }
    }

    private fun toggleModifier(evdev: Int) {
        val state = modifiers.getOrPut(evdev) { ModState(evdev) }
        setModifierActive(state, !state.active)
    }

    private fun setModifierActive(state: ModState, active: Boolean) {
        state.active = active
        if (!active) state.locked = false
    }

    private inline fun sendWithModifiers(host: HudOverlayView.HudHost, emit: () -> Unit) {
        val held = modifiers.values.filter { it.active }
        held.forEach { host.sendKey(0, it.evdev) }
        emit()
        for (i in held.size - 1 downTo 0) {
            host.sendKey(1, held[i].evdev)
        }
        held.forEach { if (!it.locked) setModifierActive(it, false) }
    }
}
