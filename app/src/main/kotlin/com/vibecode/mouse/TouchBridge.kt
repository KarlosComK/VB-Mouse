package com.vibecode.mouse

import android.view.InputDevice
import android.view.MotionEvent

/**
 * Converts raw mouse deltas from evdev into a continuous finger drag injected
 * through InputManager. SOURCE_TOUCHSCREEN + TOOL_TYPE_FINGER make Roblox treat
 * it as a finger sliding on the screen, and the wrap at the edges allows
 * unlimited 360-degree rotation.
 */
object TouchBridge {

    private var sensitivity = 1.5f
    private var screenW = 0
    private var screenH = 0
    private var deviceId = 0

    private var virtualX = 0f
    private var virtualY = 0f
    private var dragging = false

    fun configure(width: Int, height: Int) {
        screenW = width
        screenH = height
    }

    fun start(sens: Float) {
        sensitivity = sens.coerceIn(0.1f, 5.0f)
        virtualX = screenW * 0.72f
        virtualY = screenH * 0.50f
        dragging = false
        deviceId = findTouchDeviceId()
        Diag.write("toque: iniciado ${screenW}x${screenH} device=$deviceId sens=$sensitivity")
    }

    fun rightButton(down: Boolean) {
        if (down) {
            if (dragging) return
            dragging = true
            inject(MotionEvent.ACTION_DOWN, virtualX, virtualY)
        } else {
            if (!dragging) return
            dragging = false
            inject(MotionEvent.ACTION_UP, virtualX, virtualY)
        }
    }

    fun leftButton() {
        val wasDragging = dragging
        if (wasDragging) {
            inject(MotionEvent.ACTION_UP, virtualX, virtualY)
            dragging = false
        }

        val centerX = screenW * 0.5f
        val centerY = screenH * 0.5f
        inject(MotionEvent.ACTION_DOWN, centerX, centerY)
        inject(MotionEvent.ACTION_UP, centerX, centerY)

        if (wasDragging) {
            virtualX = screenW * 0.72f
            virtualY = screenH * 0.50f
            dragging = true
            inject(MotionEvent.ACTION_DOWN, virtualX, virtualY)
        }
    }

    fun move(dx: Float, dy: Float) {
        if (!dragging) return
        val stepX = dx * sensitivity
        val stepY = dy * sensitivity
        if (stepX == 0f && stepY == 0f) return

        virtualX += stepX
        virtualY += stepY

        val leftLimit = screenW * 0.35f
        val margin = 80f
        if (virtualX < leftLimit || virtualX > screenW - margin ||
            virtualY < margin || virtualY > screenH - margin
        ) {
            inject(MotionEvent.ACTION_UP, virtualX, virtualY)
            virtualX = screenW * 0.72f
            virtualY = screenH * 0.50f
            inject(MotionEvent.ACTION_DOWN, virtualX, virtualY)
        } else {
            inject(MotionEvent.ACTION_MOVE, virtualX, virtualY)
        }
    }

    fun stop() {
        if (dragging) {
            inject(MotionEvent.ACTION_UP, virtualX, virtualY)
            dragging = false
        }
    }

    private fun inject(action: Int, x: Float, y: Float) {
        TouchInjector.injectRaw(
            encodeInput(action, 0, mouse = false, actionButton = 0, relative = false),
            x,
            y,
            deviceId
        )
    }

    private fun findTouchDeviceId(): Int {
        try {
            val clazz = Class.forName("android.hardware.input.InputManager")
            val getInstance = clazz.getDeclaredMethod("getInstance")
            getInstance.isAccessible = true
            val im = getInstance.invoke(null) ?: return 0
            val ids = clazz.getMethod("getInputDeviceIds").invoke(im) as? IntArray ?: return 0
            val getDevice = clazz.getMethod("getInputDevice", Int::class.javaPrimitiveType)
            val supports = InputDevice::class.java.getMethod(
                "supportsSource",
                Int::class.javaPrimitiveType
            )
            for (id in ids) {
                val device = getDevice.invoke(im, id) ?: continue
                val touch = supports.invoke(device, InputDevice.SOURCE_TOUCHSCREEN) as? Boolean ?: false
                if (touch) return id
            }
        } catch (t: Throwable) {
            Diag.write("toque: device id falhou: ${t.javaClass.simpleName}")
        }
        return 0
    }
}
