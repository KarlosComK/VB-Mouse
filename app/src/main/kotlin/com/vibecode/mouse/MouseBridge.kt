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
 * Reads the physical mouse directly from evdev in the privileged process and
 * re-injects it with an infinite-wrap right-button drag. No pointer capture,
 * so Roblox keeps keyboard focus (WASD) and the app controls the only mouse
 * events the game receives (the real device is disabled while active).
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
    private var screenW = 0
    private var screenH = 0

    private var virtualX = 0f
    private var virtualY = 0f
    private var dragging = false

    private val disabledIds = ArrayList<Int>()
    private var inputManager: Any? = null

    fun handleControl(code: Int, x: Float, y: Float) {
        when (code) {
            CTRL_SCREEN -> {
                screenW = x.toInt()
                screenH = y.toInt()
            }

            CTRL_START -> start(x)

            CTRL_STOP -> stop()
        }
    }

    @Synchronized
    private fun start(sens: Float) {
        if (running || screenW <= 0 || screenH <= 0) return
        sensitivity = sens.coerceIn(0.1f, 5.0f)
        virtualX = screenW * 0.5f
        virtualY = screenH * 0.5f
        dragging = false
        running = true

        worker = Thread({ readLoop() }, "vb-evdev").apply { start() }
        android.util.Log.i(TAG, "MouseBridge started (${screenW}x${screenH}, ${sensitivity}x)")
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
            android.util.Log.e(TAG, "No evdev mouse device found")
            running = false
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

                        EV_SYN -> {
                            if (pendingDx != 0f || pendingDy != 0f) {
                                move(pendingDx, pendingDy)
                                pendingDx = 0f
                                pendingDy = 0f
                            }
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
                        if (hasRel && !hasAbs && eventName != null) {
                            result.add("/dev/input/$eventName")
                        }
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
            val clazz = Class.forName("android.hardware.input.InputManager")
            val getInstance = clazz.getDeclaredMethod("getInstance")
            getInstance.isAccessible = true
            inputManager = getInstance.invoke(null)
        } catch (t: Throwable) {
            android.util.Log.e(TAG, "InputManager reflection failed", t)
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
        } catch (t: Throwable) {
            android.util.Log.w(TAG, "setInputDeviceEnabled($id, $enabled) unavailable: ${t.message}")
        }
    }

    private fun disableMouseDevices() {
        disabledIds.clear()
        try {
            val im = getInputManager() ?: return
            val ids = im.javaClass.getMethod("getInputDeviceIds").invoke(im) as? IntArray ?: return
            val getDevice = im.javaClass.getMethod(
                "getInputDevice",
                Int::class.javaPrimitiveType
            )
            val supportsSource = Class.forName("android.view.InputDevice").getMethod(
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

    private fun raw(action: Int, buttons: Int, button: Int, x: Float, y: Float) {
        TouchInjector.injectRaw(
            encodeInput(action, buttons, true, button),
            x,
            y
        )
    }

    private fun beginDrag() {
        if (dragging) return
        dragging = true
        raw(
            MotionEvent.ACTION_BUTTON_PRESS,
            MotionEvent.BUTTON_SECONDARY,
            MotionEvent.BUTTON_SECONDARY,
            virtualX,
            virtualY
        )
    }

    private fun endDrag() {
        if (!dragging) return
        dragging = false
        raw(MotionEvent.ACTION_BUTTON_RELEASE, 0, MotionEvent.BUTTON_SECONDARY, virtualX, virtualY)
    }

    private fun move(dx: Float, dy: Float) {
        virtualX += dx * sensitivity
        virtualY += dy * sensitivity

        val margin = 80f
        if (virtualX < margin || virtualX > screenW - margin ||
            virtualY < margin || virtualY > screenH - margin
        ) {
            if (dragging) {
                raw(
                    MotionEvent.ACTION_BUTTON_RELEASE,
                    0,
                    MotionEvent.BUTTON_SECONDARY,
                    virtualX,
                    virtualY
                )
            }
            virtualX = screenW * 0.5f
            virtualY = screenH * 0.5f
            if (dragging) {
                raw(
                    MotionEvent.ACTION_BUTTON_PRESS,
                    MotionEvent.BUTTON_SECONDARY,
                    MotionEvent.BUTTON_SECONDARY,
                    virtualX,
                    virtualY
                )
            }
        } else if (dragging) {
            raw(MotionEvent.ACTION_MOVE, MotionEvent.BUTTON_SECONDARY, 0, virtualX, virtualY)
        }
    }

    private fun primaryClick() {
        raw(MotionEvent.ACTION_DOWN, MotionEvent.BUTTON_PRIMARY, 0, virtualX, virtualY)
        raw(MotionEvent.ACTION_UP, 0, 0, virtualX, virtualY)
    }
}
