package com.vibecode.mouse

const val MODE_SHIZUKU = 1
const val MODE_ROOT = 2

const val EXTRA_MODE = "mode"
const val EXTRA_SENSITIVITY = "sensitivity"

/** Abstract UNIX socket name used for the low-latency root IPC. */
const val SOCKET_NAME = "vb_mouse_injector_v2"

/** Kills only stale instances of our own app_process, not every app_process. */
const val KILL_ROOT_SERVER = """for p in $(pidof app_process); do grep -q RootInjectorServer /proc/$p/cmdline 2>/dev/null && kill -9 $p; done"""

const val NOTIFICATION_ID = 1001
const val CHANNEL_ID = "vb_mouse_overlay"

const val REQ_SHIZUKU_PERMISSION = 1001
const val REQ_NOTIFICATION_PERMISSION = 1002

const val TAG = "VBMouse"

// Control packets sent through the same 12-byte channel as input events.
const val CTRL_SCREEN = 110   // x = width, y = height
const val CTRL_START = 111    // x = sensitivity
const val CTRL_STOP = 112
const val CTRL_MIN = CTRL_SCREEN
const val CTRL_MAX = CTRL_STOP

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
private const val ACTION_BUTTON_SHIFT = 17
private const val ACTION_BUTTON_BITS = 0xFF
private const val RELATIVE_FLAG = 1 shl 25

fun encodeInput(
    action: Int,
    buttonState: Int = 0,
    mouse: Boolean = false,
    actionButton: Int = 0,
    relative: Boolean = false
): Int =
    (action and ACTION_BITS) or
        ((buttonState and BUTTON_BITS) shl BUTTON_SHIFT) or
        (if (mouse) MOUSE_FLAG else 0) or
        ((actionButton and ACTION_BUTTON_BITS) shl ACTION_BUTTON_SHIFT) or
        (if (relative) RELATIVE_FLAG else 0)

fun decodeAction(packed: Int): Int = packed and ACTION_BITS

fun decodeButtons(packed: Int): Int = (packed shr BUTTON_SHIFT) and BUTTON_BITS

fun decodeActionButton(packed: Int): Int = (packed shr ACTION_BUTTON_SHIFT) and ACTION_BUTTON_BITS

fun isMouseInput(packed: Int): Boolean = packed and MOUSE_FLAG != 0

fun isRelativeInput(packed: Int): Boolean = packed and RELATIVE_FLAG != 0
