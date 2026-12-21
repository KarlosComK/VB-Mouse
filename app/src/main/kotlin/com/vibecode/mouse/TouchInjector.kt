package com.vibecode.mouse

import android.hardware.input.InputDevice
import android.os.SystemClock
import android.util.Log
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
    fun inject(action: Int, x: Float, y: Float) {
        try {
            ensureInitialized()
            val now = SystemClock.uptimeMillis()
            if (action == MotionEvent.ACTION_DOWN || downTime == 0L) {
                downTime = now
            }

            val event = MotionEvent.obtain(
                downTime,
                now,
                action,
                x,
                y,
                1f,      // pressure
                1f,      // size
                0,       // metaState
                1f,      // xPrecision
                1f,      // yPrecision
                0,       // deviceId
                0,       // edgeFlags
                InputDevice.SOURCE_TOUCHSCREEN,
                0        // displayId
            )
            // Roblox must see a finger drag, never a mouse cursor.
            event.setToolType(0, MotionEvent.TOOL_TYPE_FINGER)
            try {
                injectMethod?.invoke(inputManager, event, 0)
            } finally {
                event.recycle()
            }
        } catch (t: Throwable) {
            Log.e(TAG, "injectInputEvent failed (action=$action x=$x y=$y)", t)
        }
    }

    @Synchronized
    fun destroy() {
        injectMethod = null
        inputManager = null
        downTime = 0L
    }
}
