package com.wayshim.consumer

import android.content.SharedPreferences

/**
 * Input sources for the root helper's exclusive evdev stream.
 */
internal enum class ImmersiveInputSource(
    @JvmField val preferenceValue: String
) {
    DIRECT_EVENT_NODES("direct_event_nodes"),

    /** Lightweight mode: exclusively grab keyboards, mice & touchpads while keeping touchscreen. */
    KEYBOARD_AND_POINTER("keyboard_and_pointer");

    /** Whether this source grabs all physical devices including touch/controllers. */
    fun takesDevices(): Boolean = this == DIRECT_EVENT_NODES

    /** Whether this source grabs physical pointers (mice/touchpads) via evdev. */
    fun takesPointers(): Boolean = takesDevices() || this == KEYBOARD_AND_POINTER

    /**
     * Whether this source only grabs lightweight peripherals on focus while
     * leaving the touchscreen and Android gestures untouched.
     */
    fun isLightweightDirect(): Boolean = this == KEYBOARD_AND_POINTER

    /** Index into `R.array.immersive_source_options`. */
    fun menuIndex(): Int = if (this == KEYBOARD_AND_POINTER) 3 else 0

    companion object {
        const val KEY_PREFERENCE = "immersive_input_source"

        /**
         * Anything unrecognised — missing, empty, or a value written by a removed
         * legacy source — falls back to [KEYBOARD_AND_POINTER].
         */
        @JvmStatic
        fun fromPreference(value: String?): ImmersiveInputSource =
            entries.firstOrNull { it.preferenceValue == value } ?: KEYBOARD_AND_POINTER

        @JvmStatic
        fun read(preferences: SharedPreferences?): ImmersiveInputSource =
            fromPreference(preferences?.getString(KEY_PREFERENCE, null))
    }
}
