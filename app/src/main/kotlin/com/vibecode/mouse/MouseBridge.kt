package com.vibecode.mouse

import android.view.InputDevice
import android.view.MotionEvent
import java.io.DataInputStream
import java.io.File
import java.io.FileInputStream
import java.lang.reflect.Method
import java.nio.ByteBuffer
import java.nio.ByteOrder

/**
 * Reads the physical mouse from evdev in the privileged process, disables the
 * real mouse device and re-injects its movement as SOURCE_MOUSE_RELATIVE events
 * with relative X/Y deltas. Because there is no absolute cursor position, the
 * Roblox "screen edge" limit simply does not exist anymore.
 *
 * No pointer capture and no window focus are involved, so WASD keeps reaching
 * Roblox normally.
 */
object MouseBridge {

    private const val EV_SYN = 0
    private const val EV_KEY = 1
    private const val EV_REL = 2
    private const val EV_ABS = 3
    private const val REL_X = 0x00
    private const val REL_Y = 0x01
    private const val BTN_LEFT = 0x110
    private const val BTN_RIGHT = 0x111

    @Volatile
    private var running = false
    private var worker: Thread? = null

    private var sensitivity = 1.5f
    private var mouseDeviceId = -1

    private var dragging = false

    private val disabledIds = ArrayList<Int>()
    private var inputManager: Any? = null

    fun handleControl(code: Int, x: Float, y: Float) {
        when (code) {
            CTRL_START -> start(x)
            CTRL_STOP -> stop()
        }
    }

    @Synchronized
    private fun start(sens: Float) {
        if (running) return
        sensitivity = sens.coerceIn(0.1f, 5.0f)
        dragging = false
        running = true
        worker = Thread({ readLoop() }, "vb-evdev").apply { start() }
        android.util.Log.i(TAG, "MouseBridge started (${sensitivity}x, relative mouse)")
    }

    @Synchronized
    private fun stop() {
        if (!running) return
        running = false
        worker?.interrupt()
        worker = null
        restoreDevices()
        android.util.Log.i(TAG, "MouseBridge stopped")
    }

    private fun readLoop() {
        val paths = findMouseDevices()
        if (paths.isEmpty()) {
            android.util.Log.e(TAG, "No mouse found in /dev/input")
            running = false
            return
        }
        mouseDeviceId = findMouseDeviceId()
        disableMouseDevices()

        val is64 = System.getProperty("os.arch")?.contains("64") == true
        val recordSize = if (is64) 24 else 16
        val dataOffset = if (is64) 16 else 8

        val streams = ArrayList<DataInputStream>()
        for (path in paths) {
            try {
                streams.add(DataInputStream(FileInputStream(path)))
                android.util.Log.i(TAG, "Reading $path")
            } catch (t: Throwable) {
                android.util.Log.e(TAG, "Cannot open $path", t)
            }
        }
        if (streams.isEmpty()) {
            running = false
            restoreDevices()
            return
        }

        var pendingDx = 0f
        var pendingDy = 0f
        val buffer = ByteArray(recordSize)

        while (running) {
            try {
                for (stream in streams) {
                    stream.readFully(buffer)
                    val bb = ByteBuffer.wrap(buffer).order(ByteOrder.LITTLE_ENDIAN)
                    val type = bb.getShort(dataOffset).toInt() and 0xFFFF
                    val code = bb.getShort(dataOffset + 2).toInt() and 0xFFFF
                    val value = bb.getInt(dataOffset + 4)

                    when (type) {
                        EV_REL -> when (code) {
                            REL_X -> pendingDx += value
                            REL_Y -> pendingDy += value
                        }

                        EV_KEY -> when (code) {
                            BTN_RIGHT -> if (value == 1) beginDrag() else endDrag()
                            BTN_LEFT -> if (value == 1) primaryClick()
                        }

                        EV_SYN -> if (pendingDx != 0f || pendingDy != 0f) {
                            move(pendingDx, pendingDy)
                            pendingDx = 0f
                            pendingDy = 0f
                        }
                    }
                }
            } catch (_: Throwable) {
                if (!running) break
            }
        }

        streams.forEach { runCatching { it.close() } }
        restoreDevices()
    }

    private fun findMouseDevices(): List<String> {
        val result = ArrayList<String>()
        try {
            val text = File("/proc/bus/input/devices").readText()
            var hasRel = false
            var hasAbs = false
            var eventName: String? = null
            for (line in text.lines()) {
                when {
                    line.startsWith("B: EV=") -> {
                        val mask = line.substringAfter("=").trim().toLong(16)
                        hasRel = mask and (1L shl EV_REL) != 0L
                        hasAbs = mask and (1L shl EV_ABS) != 0L
                    }

                    line.startsWith("H: Handlers=") -> {
                        eventName = Regex("event(\\d+)").find(line)?.value
                    }

                    line.isBlank() -> {
                        if (hasRel && !hasAbs && eventName != null) result.add("/dev/input/$eventName")
                        hasRel = false
                        hasAbs = false
                        eventName = null
                    }
                }
            }
            if (hasRel && !hasAbs && eventName != null) result.add("/dev/input/$eventName")
        } catch (t: Throwable) {
            android.util.Log.e(TAG, "Cannot parse /proc/bus/input/devices", t)
        }
        return result
    }

    private fun getInputManager(): Any? {
        if (inputManager != null) return inputManager
        try {
            // Use the real system binder instead of the hidden InputManager API.
            val service = Class.forName("android.os.ServiceManager")
                .getMethod("getService", String::class.java)
                .invoke(null, "input") as? android.os.IBinder ?: return null
            inputManager = Class.forName("android.hardware.input.IInputManager\$Stub")
                .getMethod("asInterface", android.os.IBinder::class.java)
                .invoke(null, service)
        } catch (t: Throwable) {
            android.util.Log.e(TAG, "IInputManager unavailable", t)
        }
        return inputManager
    }

    private fun findMouseDeviceId(): Int {
        try {
            val im = getInputManager() ?: return -1
            val ids = im.javaClass.getMethod("getInputDeviceIds").invoke(im) as? IntArray ?: return -1
            val getDevice = im.javaClass.getMethod("getInputDevice", Int::class.javaPrimitiveType)
            val supportsSource = InputDevice::class.java.getMethod(
                "supportsSource",
                Int::class.javaPrimitiveType
            )
            for (id in ids) {
                val device = getDevice.invoke(im, id) ?: continue
                val mouse = supportsSource.invoke(device, InputDevice.SOURCE_MOUSE) as? Boolean ?: false
                if (mouse) return id
            }
        } catch (t: Throwable) {
            android.util.Log.e(TAG, "Cannot find mouse device id", t)
        }
        return -1
    }

    private fun setDeviceEnabled(id: Int, enabled: Boolean) {
        try {
            val im = getInputManager() ?: return
            val method: Method = im.javaClass.getMethod(
                "setInputDeviceEnabled",
                Int::class.javaPrimitiveType,
                Boolean::class.javaPrimitiveType
            )
            method.isAccessible = true
            method.invoke(im, id, enabled)
        } catch (t: Throwable) {
            android.util.Log.w(TAG, "setInputDeviceEnabled unavailable: ${t.message}")
        }
    }

    private fun disableMouseDevices() {
        disabledIds.clear()
        try {
            val im = getInputManager() ?: return
            val ids = im.javaClass.getMethod("getInputDeviceIds").invoke(im) as? IntArray ?: return
            val getDevice = im.javaClass.getMethod("getInputDevice", Int::class.javaPrimitiveType)
            val supportsSource = InputDevice::class.java.getMethod(
                "supportsSource",
                Int::class.javaPrimitiveType
            )
            for (id in ids) {
                val device = getDevice.invoke(im, id) ?: continue
                val mouse = supportsSource.invoke(device, InputDevice.SOURCE_MOUSE) as? Boolean ?: false
                if (mouse) {
                    setDeviceEnabled(id, false)
                    disabledIds.add(id)
                }
            }
        } catch (t: Throwable) {
            android.util.Log.e(TAG, "Cannot disable mouse devices", t)
        }
    }

    private fun restoreDevices() {
        disabledIds.forEach { setDeviceEnabled(it, true) }
        disabledIds.clear()
    }

    private fun raw(action: Int, buttonState: Int, actionButton: Int, x: Float, y: Float) {
        TouchInjector.injectRaw(
            encodeInput(
                action = action,
                buttonState = buttonState,
                mouse = true,
                actionButton = actionButton,
                relative = true
            ),
            x,
            y,
            mouseDeviceId
        )
    }

    private fun beginDrag() {
        if (dragging) return
        dragging = true
        raw(MotionEvent.ACTION_BUTTON_PRESS, MotionEvent.BUTTON_SECONDARY, MotionEvent.BUTTON_SECONDARY, 0f, 0f)
    }

    private fun endDrag() {
        if (!dragging) return
        dragging = false
        raw(MotionEvent.ACTION_BUTTON_RELEASE, 0, MotionEvent.BUTTON_SECONDARY, 0f, 0f)
    }

    /** Relative deltas: no absolute position, therefore no screen edge. */
    private fun move(dx: Float, dy: Float) {
        val buttonState = if (dragging) MotionEvent.BUTTON_SECONDARY else 0
        raw(
            MotionEvent.ACTION_MOVE,
            buttonState,
            0,
            dx * sensitivity,
            dy * sensitivity
        )
    }

    private fun primaryClick() {
        raw(MotionEvent.ACTION_DOWN, MotionEvent.BUTTON_PRIMARY, 0, 0f, 0f)
        raw(MotionEvent.ACTION_UP, 0, 0, 0f, 0f)
    }
}
