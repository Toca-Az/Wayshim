package com.wayshim.consumer

import android.content.Context
import android.content.SharedPreferences
import java.util.TreeSet

/**
 * Per-key policy for top-row media, brightness, and vendor function keys when
 * physical keyboards are exclusively grabbed.
 */
internal object KeyboardKeyPolicy {
    const val MODE_ANDROID = "android"
    const val MODE_DESKTOP = "desktop"
    const val MODE_BIND_PREFIX = "bind:"

    private const val PREF_KEY_PREFIX = "kbd_key_policy_"
    private const val PREF_CUSTOM_CODES = "kbd_custom_policy_codes"

    class KeySpec(
        @JvmField val evdevCode: Int,
        @JvmField val labelRes: Int,
        @JvmField val defaultMode: String
    )

    class TargetSpec(
        @JvmField val evdevCode: Int,
        @JvmField val labelRes: Int,
        @JvmField val label: String?
    ) {
        constructor(evdevCode: Int, label: String) : this(evdevCode, 0, label)
        constructor(evdevCode: Int, labelRes: Int) : this(evdevCode, labelRes, null)

        fun resolveLabel(context: Context): String =
            if (labelRes != 0) context.getString(labelRes) else label.orEmpty()
    }

    @JvmField
    val KNOWN_KEYS = arrayOf(
        KeySpec(224, R.string.kbd_key_brightness_down, MODE_ANDROID),
        KeySpec(225, R.string.kbd_key_brightness_up, MODE_ANDROID),
        KeySpec(113, R.string.kbd_key_mute, MODE_ANDROID),
        KeySpec(114, R.string.kbd_key_volume_down, MODE_ANDROID),
        KeySpec(115, R.string.kbd_key_volume_up, MODE_ANDROID),
        KeySpec(164, R.string.kbd_key_play_pause, MODE_ANDROID),
        KeySpec(99, R.string.kbd_key_print_screen, MODE_DESKTOP),
        KeySpec(158, R.string.kbd_key_back, MODE_DESKTOP)
    )

    @JvmField
    val BIND_TARGETS = arrayOf(
        TargetSpec(99, R.string.kbd_key_print_screen),
        TargetSpec(59, "F1"),
        TargetSpec(60, "F2"),
        TargetSpec(61, "F3"),
        TargetSpec(62, "F4"),
        TargetSpec(63, "F5"),
        TargetSpec(64, "F6"),
        TargetSpec(65, "F7"),
        TargetSpec(66, "F8"),
        TargetSpec(67, "F9"),
        TargetSpec(68, "F10"),
        TargetSpec(87, "F11"),
        TargetSpec(88, "F12"),
        TargetSpec(191, R.string.kbd_target_touchpad_toggle),
        TargetSpec(190, R.string.kbd_target_mic_mute),
        TargetSpec(113, R.string.kbd_key_mute),
        TargetSpec(114, R.string.kbd_key_volume_down),
        TargetSpec(115, R.string.kbd_key_volume_up),
        TargetSpec(164, R.string.kbd_key_play_pause),
        TargetSpec(165, R.string.key_media_previous),
        TargetSpec(163, R.string.key_media_next),
        TargetSpec(1, "Esc"),
        TargetSpec(125, "Super (Meta)"),
        TargetSpec(111, "Delete"),
        TargetSpec(102, "Home"),
        TargetSpec(107, "End")
    )

    @JvmStatic
    fun defaultPolicyFor(evdevCode: Int): String =
        KNOWN_KEYS.firstOrNull { it.evdevCode == evdevCode }?.defaultMode ?: MODE_DESKTOP

    @JvmStatic
    fun getPolicy(prefs: SharedPreferences?, evdevCode: Int): String {
        if (prefs == null) return defaultPolicyFor(evdevCode)
        val value = prefs.getString(PREF_KEY_PREFIX + evdevCode, null)
        if (value.isNullOrEmpty()) return defaultPolicyFor(evdevCode)
        if (value == MODE_ANDROID || value == MODE_DESKTOP || parseBindTarget(value) > 0) return value
        return defaultPolicyFor(evdevCode)
    }

    @JvmStatic
    fun setPolicy(prefs: SharedPreferences?, evdevCode: Int, policy: String?) {
        if (prefs == null || evdevCode <= 0) return
        prefs.edit().putString(PREF_KEY_PREFIX + evdevCode, policy).apply()
    }

    @JvmStatic
    fun parseBindTarget(policy: String?): Int {
        if (policy == null || !policy.startsWith(MODE_BIND_PREFIX)) return -1
        return policy.substring(MODE_BIND_PREFIX.length).trim().toIntOrNull()?.takeIf { it > 0 } ?: -1
    }

    @JvmStatic
    fun customCodes(prefs: SharedPreferences?): MutableList<Int> {
        val result = ArrayList<Int>()
        if (prefs == null) return result
        val raw = prefs.getString(PREF_CUSTOM_CODES, "")
        if (raw.isNullOrEmpty()) return result
        val seen = KNOWN_KEYS.mapTo(LinkedHashSet()) { it.evdevCode }
        for (part in raw.split(",")) {
            val code = part.trim().toIntOrNull() ?: continue
            if (code > 0 && seen.add(code)) result.add(code)
        }
        return result
    }

    @JvmStatic
    fun addCustomCode(prefs: SharedPreferences?, evdevCode: Int) {
        if (prefs == null || evdevCode <= 0) return
        if (KNOWN_KEYS.any { it.evdevCode == evdevCode }) return
        val existing = customCodes(prefs)
        if (evdevCode in existing) return
        existing.add(evdevCode)
        prefs.edit().putString(PREF_CUSTOM_CODES, existing.joinToString(",")).apply()
    }

    @JvmStatic
    fun removeCustomCode(prefs: SharedPreferences?, evdevCode: Int) {
        if (prefs == null || evdevCode <= 0) return
        val existing = customCodes(prefs)
        if (!existing.remove(evdevCode)) return
        prefs.edit()
            .putString(PREF_CUSTOM_CODES, existing.joinToString(","))
            .remove(PREF_KEY_PREFIX + evdevCode)
            .apply()
    }

    @JvmStatic
    fun androidPassthroughCodes(prefs: SharedPreferences?): Set<Int> {
        val codes = TreeSet<Int>()
        KNOWN_KEYS.forEach { if (getPolicy(prefs, it.evdevCode) == MODE_ANDROID) codes.add(it.evdevCode) }
        customCodes(prefs).forEach { if (getPolicy(prefs, it) == MODE_ANDROID) codes.add(it) }
        return codes
    }

    @JvmStatic
    fun desktopBindings(prefs: SharedPreferences?): Map<Int, Int> {
        val bindings = LinkedHashMap<Int, Int>()
        KNOWN_KEYS.forEach { spec ->
            val target = parseBindTarget(getPolicy(prefs, spec.evdevCode))
            if (target > 0) bindings[spec.evdevCode] = target
        }
        customCodes(prefs).forEach { code ->
            val target = parseBindTarget(getPolicy(prefs, code))
            if (target > 0) bindings[code] = target
        }
        return bindings
    }

    @JvmStatic
    fun serializeAndroidKeysArg(codes: Collection<Int>?): String {
        val sorted = codes?.filter { it > 0 }?.toSortedSet() ?: return ""
        if (sorted.isEmpty()) return ""
        return "android_keys=" + sorted.joinToString(",")
    }
}
