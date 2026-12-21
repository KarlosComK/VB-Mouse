package com.vibecode.mouse

const val MODE_SHIZUKU = 1
const val MODE_ROOT = 2

const val EXTRA_MODE = "mode"
const val EXTRA_SENSITIVITY = "sensitivity"

/** Abstract UNIX socket name used for the low-latency root IPC. */
const val SOCKET_NAME = "vb_mouse_injector"

const val NOTIFICATION_ID = 1001
const val CHANNEL_ID = "vb_mouse_overlay"

const val REQ_SHIZUKU_PERMISSION = 1001
const val REQ_NOTIFICATION_PERMISSION = 1002

const val TAG = "VBMouse"

/*
 * The AIDL signature and the 12-byte root packet stay unchanged: the extra
 * information (mouse button state + source) is packed into the high bits of
 * the `action` integer.
 *
 *   bits 0..7   -> MotionEvent action
 *   bits 8..15  -> buttonState
 *   bit  16     -> mouse source (1 = SOURCE_MOUSE, 0 = SOURCE_TOUCHSCREEN)
 */
private const val ACTION_BITS = 0xFF
private const val BUTTON_SHIFT = 8
private const val BUTTON_BITS = 0xFF
private const val MOUSE_FLAG = 1 shl 16

fun encodeInput(action: Int, buttonState: Int = 0, mouse: Boolean = false): Int =
    (action and ACTION_BITS) or
        ((buttonState and BUTTON_BITS) shl BUTTON_SHIFT) or
        (if (mouse) MOUSE_FLAG else 0)

fun decodeAction(packed: Int): Int = packed and ACTION_BITS

fun decodeButtons(packed: Int): Int = (packed shr BUTTON_SHIFT) and BUTTON_BITS

fun isMouseInput(packed: Int): Boolean = packed and MOUSE_FLAG != 0
