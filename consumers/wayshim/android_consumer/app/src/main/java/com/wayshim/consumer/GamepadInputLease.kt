package com.wayshim.consumer

import android.net.LocalServerSocket
import android.os.IBinder
import android.os.Process
import android.os.SystemClock
import android.system.ErrnoException
import android.system.Os
import android.system.OsConstants
import android.system.StructPollfd
import android.util.Log
import android.view.InputDevice
import java.io.FileDescriptor
import java.io.FileInputStream
import java.io.FileOutputStream
import java.lang.reflect.Method

/**
 * Root app_process child managed by [WayshimRootHost]. Disables Android
 * InputReader only; the container keeps reading the original evdev node through
 * its existing /dev/input mount.
 */
class GamepadInputLease private constructor(args: Array<String>) {
    private val input: Any
    private val getDevice: Method
    private val isEnabled: Method?
    private val enable: Method
    private val disable: Method
    private val deviceId: Int
    private val descriptor: String
    private val devicePath: String
    private val deviceName: String
    private val vendorId: Int
    private val productId: Int
    private val owner: LocalServerSocket
    private var restore = false
    private var closing = false

    init {
        if (args.size != 5 || args[0] != "--device-id") {
            throw IllegalArgumentException("expected --device-id <deviceId> <name> <vidHex> <pidHex>")
        }
        deviceId = args[1].toInt()
        devicePath = "android-input:$deviceId"
        deviceName = args[2]
        val vidHex = args[3]
        val pidHex = args[4]
        val hex4 = Regex("[0-9a-fA-F]{4}")
        if (deviceId < 0 || deviceName.isEmpty() || !hex4.matches(vidHex) || !hex4.matches(pidHex)) {
            throw IllegalArgumentException("Invalid evdev controller identity")
        }
        vendorId = vidHex.toInt(16)
        productId = pidHex.toInt(16)

        val manager = Class.forName("android.os.ServiceManager")
        val binder = manager.getDeclaredMethod("getService", String::class.java).invoke(null, "input") as? IBinder
            ?: throw IllegalStateException("Input service unavailable")
        val stub = Class.forName("android.hardware.input.IInputManager\$Stub")
        input = stub.getDeclaredMethod("asInterface", IBinder::class.java).invoke(null, binder)!!
        val api = Class.forName("android.hardware.input.IInputManager")
        getDevice = api.getMethod("getInputDevice", Int::class.javaPrimitiveType)
        isEnabled = try {
            api.getMethod("isInputDeviceEnabled", Int::class.javaPrimitiveType)
        } catch (_: NoSuchMethodException) {
            null
        }
        enable = api.getMethod("enableInputDevice", Int::class.javaPrimitiveType)
        disable = api.getMethod("disableInputDevice", Int::class.javaPrimitiveType)

        val device = device()
        if (!GamepadDeviceIdentity.matches(deviceName, vendorId, productId, device)) {
            throw IllegalStateException("Controller changed during identity lookup")
        }
        descriptor = device?.descriptor?.takeIf { it.isNotEmpty() }
            ?: throw IllegalStateException("Controller descriptor unavailable")
        owner = LocalServerSocket("wayshim.gamepad.lease.$deviceId")
    }

    private fun device(): InputDevice? = getDevice.invoke(input, deviceId) as? InputDevice

    private fun sameIdentity(device: InputDevice?): Boolean =
        device != null && !device.isVirtual && descriptor == device.descriptor &&
            GamepadDeviceIdentity.sameIdentity(
                deviceName, vendorId, productId,
                device.name, device.vendorId, device.productId
            )

    private fun sameDevice(): Boolean {
        val dev = device()
        return sameIdentity(dev) && GamepadDeviceIdentity.matches(deviceName, vendorId, productId, dev)
    }

    private fun enabled(): Boolean {
        if (isEnabled != null) return isEnabled.invoke(input, deviceId) as Boolean
        return device()?.isEnabled == true
    }

    @Synchronized
    private fun acquire() {
        check(!closing) { "Controller lease already closing" }
        check(sameDevice()) { "Controller changed before suppression" }
        val parent = StructPollfd().apply {
            fd = FileDescriptor.`in`
            events = OsConstants.POLLIN.toShort()
        }
        Os.poll(arrayOf(parent), 0)
        if ((parent.revents.toInt() and (OsConstants.POLLHUP or OsConstants.POLLERR or OsConstants.POLLNVAL)) != 0) {
            throw IllegalStateException("Immersive helper already stopped")
        }
        if (enabled()) {
            restore = true
            disable.invoke(input, deviceId)
            waitEnabled(false)
        }
        check(sameDevice()) { "Controller identity changed during suppression" }
        check(!enabled()) { "Android controller suppression was not retained" }
        Log.i(TAG, "Android controller $deviceId suppressed for $devicePath; raw evdev stays in container")
    }

    private fun waitEnabled(target: Boolean) {
        val deadline = SystemClock.uptimeMillis() + 1500
        while (sameIdentity(device()) && enabled() != target) {
            if (SystemClock.uptimeMillis() >= deadline) {
                throw IllegalStateException("InputReader state change timed out")
            }
            Thread.sleep(20)
        }
    }

    @Synchronized
    private fun release(): Boolean {
        closing = true
        if (!restore) return true
        repeat(3) {
            try {
                if (sameIdentity(device())) {
                    enable.invoke(input, deviceId)
                    waitEnabled(true)
                }
                restore = false
                return true
            } catch (error: Exception) {
                Log.e(TAG, "Could not restore Android controller $deviceId", error)
            }
        }
        return false
    }

    companion object {
        private const val TAG = "WayshimGamepad"
        private const val TIMEOUT_MS = 6000

        /** Called by app_process as root, never by an Activity in the app process. */
        @JvmStatic
        fun main(args: Array<String>) {
            if (Process.myUid() != 0 || (args.size != 4 && !(args.size == 5 && args[0] == "--device-id"))) {
                return
            }
            var lease: GamepadInputLease? = null
            var cleanup: Thread? = null
            try {
                FileInputStream(FileDescriptor.`in`).use { input ->
                    FileOutputStream(FileDescriptor.out).use { output ->
                        try {
                            val current = GamepadInputLease(args)
                            lease = current
                            cleanup = Thread({ current.release() }, "gamepad-restore").also {
                                Runtime.getRuntime().addShutdownHook(it)
                            }
                            current.acquire()
                            output.write(1)
                            output.flush()
                            var lastBeat = SystemClock.uptimeMillis()
                            val fd = StructPollfd().apply {
                                fd = FileDescriptor.`in`
                                events = OsConstants.POLLIN.toShort()
                            }
                            val beat = ByteArray(64)
                            var endReason: String
                            leaseLoop@ while (true) {
                                fd.revents = 0
                                val silence = SystemClock.uptimeMillis() - lastBeat
                                val waitMs = (TIMEOUT_MS - silence).coerceIn(0L, 500L).toInt()
                                try {
                                    Os.poll(arrayOf(fd), waitMs)
                                } catch (error: ErrnoException) {
                                    if (error.errno == OsConstants.EINTR) continue
                                    throw error
                                }
                                val revents = fd.revents.toInt()
                                if ((revents and (OsConstants.POLLHUP or OsConstants.POLLERR or OsConstants.POLLNVAL)) != 0) {
                                    endReason = "helper socket closed"
                                    break
                                }
                                if ((revents and OsConstants.POLLIN) != 0) {
                                    val count = input.read(beat)
                                    if (count < 0) {
                                        endReason = "helper EOF"
                                        break
                                    }
                                    if (count > 0) lastBeat = SystemClock.uptimeMillis()
                                    for (i in 0 until count) {
                                        if (beat[i] == 'R'.code.toByte()) {
                                            endReason = "helper released the session"
                                            break@leaseLoop
                                        }
                                    }
                                }
                                val currentSilence = SystemClock.uptimeMillis() - lastBeat
                                if (currentSilence >= TIMEOUT_MS) {
                                    endReason = "helper heartbeat timed out after $currentSilence ms"
                                    break
                                }
                                if (!current.sameDevice()) {
                                    endReason = "controller disconnected or replaced"
                                    break
                                }
                                if (current.enabled()) {
                                    endReason = "Android unexpectedly re-enabled the controller"
                                    break
                                }
                            }
                            Log.i(TAG, "Controller ${current.deviceId} lease ending: $endReason")
                        } finally {
                            lease?.let {
                                check(it.release()) { "Android controller restoration failed" }
                                it.owner.close()
                            }
                            cleanup?.let { Runtime.getRuntime().removeShutdownHook(it) }
                        }
                    }
                }
            } catch (error: Throwable) {
                Log.e(TAG, "Controller passthrough unavailable: ${args[0]}", error)
            }
        }
    }
}
