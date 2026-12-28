package com.wayshim.consumer.hud

/** Held keyboard actions for one sliding cross, including overlapping diagonal bindings. */
class HudDpadInput(private val sender: Sender) {
    fun interface Sender {
        fun sendKey(action: Int, code: Int)
    }

    private val directions = LinkedHashMap<Int, List<Int>>()
    private val references = LinkedHashMap<Int, Int>()

    fun update(direction: Int, action: HudAction?, pressed: Boolean) {
        if (pressed) {
            if (directions.containsKey(direction)) return
            val keys = LinkedHashSet<Int>()
            if (action != null) {
                if (HudAction.TYPE_COMBO == action.type) {
                    keys.addAll(action.comboKeys)
                } else if (isHeldAction(action)) {
                    keys.add(action.code)
                }
            }
            keys.removeIf { it <= 0 }
            val held = ArrayList(keys)
            directions[direction] = held
            for (code in held) {
                val count = references[code] ?: 0
                references[code] = count + 1
                if (count == 0) sender.sendKey(0, code)
            }
        } else {
            // Release the action that was pressed, even if the binding has since changed.
            val held = directions.remove(direction) ?: return
            for (i in held.size - 1 downTo 0) {
                val code = held[i]
                val count = (references[code] ?: 1) - 1
                if (count <= 0) {
                    references.remove(code)
                    sender.sendKey(1, code)
                } else {
                    references[code] = count
                }
            }
        }
    }

    companion object {
        @JvmStatic
        fun isHeldAction(action: HudAction): Boolean =
            action.type == HudAction.TYPE_KEY ||
                action.type == HudAction.TYPE_MODIFIER ||
                action.type == HudAction.TYPE_COMBO
    }
}
