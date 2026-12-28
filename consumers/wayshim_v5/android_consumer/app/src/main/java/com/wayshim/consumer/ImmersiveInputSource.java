package com.wayshim.consumer;

import android.content.SharedPreferences;

import java.util.LinkedHashSet;
import java.util.Set;

/**
 * Input sources for the root helper's exclusive evdev stream.
 */
enum ImmersiveInputSource {
    DIRECT_EVENT_NODES("direct_event_nodes"),
    /** Lightweight mode: exclusively grab keyboards, mice & touchpads while keeping touchscreen. */
    KEYBOARD_AND_POINTER("keyboard_and_pointer");

    /**
     * Whether this source grabs all physical devices including touch/controllers.
     */
    boolean takesDevices() {
        return this == DIRECT_EVENT_NODES;
    }

    /**
     * Whether this source grabs physical pointers (mice/touchpads) via evdev.
     */
    boolean takesPointers() {
        return takesDevices() || this == KEYBOARD_AND_POINTER;
    }

    /**
     * Whether this source only grabs lightweight peripherals on focus while
     * leaving the touchscreen and Android gestures untouched.
     */
    boolean isLightweightDirect() {
        return this == KEYBOARD_AND_POINTER;
    }

    static final String KEY_PREFERENCE = "immersive_input_source";

    /** Index into {@code R.array.immersive_source_options}. */
    int menuIndex() {
        return this == KEYBOARD_AND_POINTER ? 3 : 0;
    }

    final String preferenceValue;

    ImmersiveInputSource(String preferenceValue) {
        this.preferenceValue = preferenceValue;
    }

    /**
     * Anything unrecognised — missing, empty, or a value written by a removed
     * legacy source — falls back to {@link #KEYBOARD_AND_POINTER}.
     */
    static ImmersiveInputSource fromPreference(String value) {
        if (value == null || value.isEmpty() || "keyboard_only".equals(value))
            return KEYBOARD_AND_POINTER;
        for (ImmersiveInputSource source : values()) {
            if (source.preferenceValue.equals(value))
                return source;
        }
        return KEYBOARD_AND_POINTER;
    }

    static ImmersiveInputSource read(SharedPreferences preferences) {
        return fromPreference(preferences == null ? null
                : preferences.getString(KEY_PREFERENCE, null));
    }
}
