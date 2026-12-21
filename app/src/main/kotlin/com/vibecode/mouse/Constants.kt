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
