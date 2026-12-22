package com.vibecode.mouse

import android.app.Service
import android.content.Intent
import android.os.IBinder
import android.util.Log

/**
 * Shizuku "user service". Bound through Shizuku.bindUserService and running as
 * shell (or root when Shizuku uses the root backend).
 */
class InputInjectorService : Service() {

    override fun onCreate() {
        super.onCreate()
        Diag.write("shizuku: user service criado v2")
    }

    private val binder = object : IInputInjector.Stub() {
        override fun injectTouch(action: Int, x: Float, y: Float) {
            TouchInjector.inject(action, x, y)
        }

        override fun destroy() {
            // Shizuku calls this transaction before killing the user service.
            TouchInjector.destroy()
        }
    }

    override fun onBind(intent: Intent?): IBinder = binder

    override fun onDestroy() {
        TouchInjector.destroy()
        Log.i(TAG, "InputInjectorService destroyed")
        super.onDestroy()
    }
}
