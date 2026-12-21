package com.vibecode.mouse

import android.os.SystemClock
import android.util.Log
import android.view.InputDevice
import android.view.InputEvent
import android.view.MotionEvent
import java.lang.reflect.Method

/**
 * Privileged touch injection shared by the Shizuku user service and the root process.
 *
 * Both processes run outside the normal app sandbox, so the hidden InputManager API
 * is reachable through reflection (no non-SDK restrictions in shell/root processes).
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

    /** mode 0 == INPUT_EVENT_INJECTION_SYNC_NONE (asynchronous, lowest latency). */
    @Synchronized
    fun inject(action: Int, posX: Float, posY: Float) {
        try {
            ensureInitialized()
            val now = SystemClock.uptimeMillis()
            if (action == MotionEvent.ACTION_DOWN || downTime == 0L) {
                downTime = now
            }

            // PointerProperties is the public way to force TOOL_TYPE_FINGER.
            val properties = MotionEvent.PointerProperties().apply {
                id = 0
                toolType = MotionEvent.TOOL_TYPE_FINGER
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
                action,
                1,                                  // pointerCount
                arrayOf(properties),
                arrayOf(coords),
                0,                                  // metaState
                0,                                  // buttonState
                1f,                                 // xPrecision
                1f,                                 // yPrecision
                0,                                  // deviceId
                0,                                  // edgeFlags
                InputDevice.SOURCE_TOUCHSCREEN,
                0                                   // displayId
            )
            try {
                injectMethod?.invoke(inputManager, event, 0)
            } finally {
                event.recycle()
            }
        } catch (t: Throwable) {
            Log.e(TAG, "injectInputEvent failed (action=$action x=$posX y=$posY)", t)
        }
    }

    @Synchronized
    fun destroy() {
        injectMethod = null
        inputManager = null
        downTime = 0L
    }
}
