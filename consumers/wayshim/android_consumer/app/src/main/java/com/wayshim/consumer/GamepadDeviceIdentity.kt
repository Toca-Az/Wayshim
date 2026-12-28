package com.wayshim.consumer

import android.view.InputDevice

/** Conservative identity match between an evdev gamepad node and Android's device list. */
internal object GamepadDeviceIdentity {
    // Android also marks gamepad button events as keyboard-class input.
    private const val ALLOWED_SOURCES = InputDevice.SOURCE_GAMEPAD or
        InputDevice.SOURCE_JOYSTICK or
        InputDevice.SOURCE_DPAD or
        InputDevice.SOURCE_KEYBOARD

    class Candidate(
        @JvmField val id: Int,
        @JvmField val name: String?,
        @JvmField val vendor: Int,
        @JvmField val product: Int,
        @JvmField val sources: Int,
        @JvmField val keyboardType: Int
    )

    @JvmStatic
    fun sameIdentity(
        expectedName: String?,
        expectedVendor: Int,
        expectedProduct: Int,
        actualName: String?,
        actualVendor: Int,
        actualProduct: Int
    ): Boolean = !expectedName.isNullOrEmpty() &&
        expectedVendor in 0..0xffff &&
        expectedProduct in 0..0xffff &&
        expectedName == actualName &&
        expectedVendor == actualVendor &&
        expectedProduct == actualProduct

    @JvmStatic
    fun hasControllerSource(sources: Int): Boolean =
        (sources and InputDevice.SOURCE_GAMEPAD) == InputDevice.SOURCE_GAMEPAD ||
            (sources and InputDevice.SOURCE_JOYSTICK) == InputDevice.SOURCE_JOYSTICK

    @JvmStatic
    fun matches(
        expectedName: String?,
        expectedVendor: Int,
        expectedProduct: Int,
        device: InputDevice?
    ): Boolean = device != null && matches(
        expectedName, expectedVendor, expectedProduct,
        device.name, device.vendorId, device.productId,
        device.sources, device.keyboardType
    )

    @JvmStatic
    fun matches(
        expectedName: String?,
        expectedVendor: Int,
        expectedProduct: Int,
        actualName: String?,
        actualVendor: Int,
        actualProduct: Int,
        sources: Int,
        keyboardType: Int
    ): Boolean {
        if (!sameIdentity(expectedName, expectedVendor, expectedProduct, actualName, actualVendor, actualProduct)) {
            return false
        }
        val controller = hasControllerSource(sources)
        val keyboardSource = (sources and InputDevice.SOURCE_KEYBOARD) == InputDevice.SOURCE_KEYBOARD
        val safeKeyboardType = keyboardType == InputDevice.KEYBOARD_TYPE_NON_ALPHABETIC
        // SOURCE_KEYBOARD can describe gamepad buttons; unknown keyboard type is not safe to infer.
        return controller && (!keyboardSource || safeKeyboardType) && (sources and ALLOWED_SOURCES.inv()) == 0
    }

    @JvmStatic
    fun findUniqueDeviceId(
        name: String?,
        vendor: Int,
        product: Int,
        devices: Array<Candidate?>?
    ): Int {
        if (devices == null) return -1
        var match = -1
        for (device in devices) {
            if (device == null || device.id < 0 ||
                !sameIdentity(name, vendor, product, device.name, device.vendor, device.product)
            ) {
                continue
            }
            // A composite device with this identity must not be mistaken for a
            // different, pure controller having the same name/VID/PID.
            if (match >= 0 || !matches(
                    name, vendor, product, device.name,
                    device.vendor, device.product, device.sources, device.keyboardType
                )
            ) {
                return -1
            }
            match = device.id
        }
        return match
    }
}
