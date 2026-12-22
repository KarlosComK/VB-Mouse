package com.vibecode.mouse

import android.os.SystemClock
import android.util.Log
import android.view.InputDevice
import android.view.InputEvent
import android.view.MotionEvent
import java.lang.reflect.Method

/**
 * Privileged input injection shared by the Shizuku user service and the root process.
 * The packed action carries source (mouse/touch) and button state.
 */
object TouchInjector {

    private var inputManager: Any? = null
    private var injectMethod: Method? = null
    private var downTime = 0L

    @Synchronized
    private fun ensureInitialized() {
        if (injectMethod != null) return
        val clazz = Class.forName("android.hardware.input.InputManager")
        val getInstance = clazz.getDeclaredMethod("getInstance")
        getInstance.isAccessible = true
        inputManager = getInstance.invoke(null)

        val method = clazz.getDeclaredMethod(
            "injectInputEvent",
            InputEvent::class.java,
            Int::class.javaPrimitiveType
        )
        method.isAccessible = true
        injectMethod = method
    }

    /** Control codes (>= 110) are handled by MouseBridge; everything else is an event. */
    @Synchronized
    fun inject(packedAction: Int, posX: Float, posY: Float) {
        if (packedAction in CTRL_MIN..CTRL_MAX) {
            Diag.write("ctrl: recebido code=$packedAction x=$posX y=$posY")
            MouseBridge.handleControl(packedAction, posX, posY)
            return
        }
        injectRaw(packedAction, posX, posY)
    }

    /** mode 0 == INPUT_EVENT_INJECTION_SYNC_NONE (asynchronous, lowest latency). */
    @Synchronized
    fun injectRaw(packedAction: Int, posX: Float, posY: Float, deviceId: Int = 0) {
        try {
            ensureInitialized()
            val action = decodeAction(packedAction)
            val buttons = decodeButtons(packedAction)
            val mouse = isMouseInput(packedAction)
            val relative = isRelativeInput(packedAction)
            // ACTION_BUTTON_PRESS/RELEASE carry which button changed in bits 16..23.
            val eventAction = action or (decodeActionButton(packedAction) shl 16)

            val now = SystemClock.uptimeMillis()
            if (action == MotionEvent.ACTION_DOWN || downTime == 0L) {
                downTime = now
            }

            val properties = MotionEvent.PointerProperties().apply {
                id = 0
                toolType = if (mouse) MotionEvent.TOOL_TYPE_MOUSE else MotionEvent.TOOL_TYPE_FINGER
            }
            val coords = MotionEvent.PointerCoords().apply {
                x = posX
                y = posY
                pressure = 1f
                size = 1f
            }

            val event = MotionEvent.obtain(
                downTime,
                now,
                eventAction,
                1,                                  // pointerCount
                arrayOf(properties),
                arrayOf(coords),
                0,                                  // metaState
                buttons,                            // buttonState
                1f,                                 // xPrecision
                1f,                                 // yPrecision
                if (deviceId >= 0) deviceId else 0,  // deviceId
                0,                                  // edgeFlags
                when {
                    mouse && relative -> InputDevice.SOURCE_MOUSE_RELATIVE
                    mouse -> InputDevice.SOURCE_MOUSE
                    else -> InputDevice.SOURCE_TOUCHSCREEN
                },
                0                                   // displayId
            )
            try {
                injectMethod?.invoke(inputManager, event, 0)
            } finally {
                event.recycle()
            }
        } catch (t: Throwable) {
            Log.e(TAG, "injectInputEvent failed (action=$packedAction x=$posX y=$posY)", t)
        }
    }

    @Synchronized
    fun destroy() {
        injectMethod = null
        inputManager = null
        downTime = 0L
    }
}
