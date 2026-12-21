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
 * real mouse device and forwards its movement to a UHID virtual mouse.
 *
 * Roblox therefore sees a genuine relative mouse and keeps rotating after the
 * cursor reaches the display edge. No pointer capture and no focus steal, so
 * WASD keeps working normally.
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
        if (!VirtualMouse.open()) {
            android.util.Log.e(TAG, "Virtual mouse failed; aborting MouseBridge")
            return
        }
        sensitivity = sens.coerceIn(0.1f, 5.0f)
        running = true
        worker = Thread({ readLoop() }, "vb-evdev").apply { start() }
        android.util.Log.i(TAG, "MouseBridge started (${sensitivity}x)")
    }

    @Synchronized
    private fun stop() {
        if (!running) return
        running = false
        worker?.interrupt()
        worker = null
        VirtualMouse.close()
        restoreDevices()
        android.util.Log.i(TAG, "MouseBridge stopped")
    }

    private fun readLoop() {
        val paths = findMouseDevices()
        Diag.write("evdev: ${paths.joinToString()}")
        if (paths.isEmpty()) {
            android.util.Log.e(TAG, "No mouse found in /dev/input")
            Diag.write("evdev: nenhum mouse encontrado")
            running = false
            VirtualMouse.close()
            return
        }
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
            VirtualMouse.close()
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
                            BTN_LEFT -> VirtualMouse.setButton(MotionEvent.BUTTON_PRIMARY, value == 1)
                            BTN_RIGHT -> VirtualMouse.setButton(MotionEvent.BUTTON_SECONDARY, value == 1)
                        }

                        EV_SYN -> if (pendingDx != 0f || pendingDy != 0f) {
                            VirtualMouse.move(pendingDx * sensitivity, pendingDy * sensitivity)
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
        VirtualMouse.close()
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
            android.util.Log.i(TAG, "setInputDeviceEnabled($id, $enabled) ok")
            Diag.write("device $id -> enabled=$enabled OK")
        } catch (t: Throwable) {
            android.util.Log.w(TAG, "setInputDeviceEnabled($id, $enabled) failed: ${t.message}")
            Diag.write("device $id -> enabled=$enabled FALHOU: ${t.javaClass.simpleName}: ${t.message}")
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
}
