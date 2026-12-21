package com.vibecode.mouse

import android.os.IBinder
import android.util.Log
import java.io.DataOutputStream
import java.io.IOException
import java.net.LocalSocket
import java.net.LocalSocketAddress

interface InjectorClient {
    fun inject(action: Int, x: Float, y: Float)
    fun destroy()
}

/** Shizuku path: Binder call to the AIDL user service. */
class ShizukuInjectorClient(binder: IBinder) : InjectorClient {
    private val remote = IInputInjector.Stub.asInterface(binder)

    override fun inject(action: Int, x: Float, y: Float) {
        try {
            remote.injectTouch(action, x, y)
        } catch (t: Throwable) {
            Log.e(TAG, "Shizuku inject failed", t)
        }
    }

    override fun destroy() {
        try {
            remote.destroy()
        } catch (t: Throwable) {
            Log.e(TAG, "Shizuku destroy failed", t)
        }
    }
}

/** Root path: 12 binary bytes [Int action, Float x, Float y] over a LocalSocket. */
class RootInjectorClient(private val filesystemPath: String) : InjectorClient {

    private var socket: LocalSocket? = null
    private var output: DataOutputStream? = null
    private val lock = Any()

    /** Must be called off the main thread; retries while app_process boots. */
    fun connect(): Boolean {
        repeat(30) {
            LocalSocket().let { candidate ->
                try {
                    candidate.connect(
                        LocalSocketAddress(SOCKET_NAME, LocalSocketAddress.Namespace.ABSTRACT)
                    )
                    socket = candidate
                    output = DataOutputStream(candidate.outputStream)
                    Log.i(TAG, "Connected to root injector (abstract socket)")
                    return true
                } catch (_: IOException) {
                    try { candidate.close() } catch (_: IOException) {}
                }
            }

            LocalSocket().let { candidate ->
                try {
                    candidate.connect(
                        LocalSocketAddress(filesystemPath, LocalSocketAddress.Namespace.FILESYSTEM)
                    )
                    socket = candidate
                    output = DataOutputStream(candidate.outputStream)
                    Log.i(TAG, "Connected to root injector (filesystem socket)")
                    return true
                } catch (_: IOException) {
                    try { candidate.close() } catch (_: IOException) {}
                }
            }

            try {
                Thread.sleep(100)
            } catch (_: InterruptedException) {
                return false
            }
        }
        return false
    }

    override fun inject(action: Int, x: Float, y: Float) {
        synchronized(lock) {
            val stream = output ?: return
            try {
                stream.writeInt(action)
                stream.writeFloat(x)
                stream.writeFloat(y)
                stream.flush()
            } catch (e: IOException) {
                Log.e(TAG, "Root inject failed", e)
            }
        }
    }

    override fun destroy() {
        synchronized(lock) {
            try { output?.close() } catch (_: IOException) {}
            try { socket?.close() } catch (_: IOException) {}
            output = null
            socket = null
        }
    }

    /** Wire format: 4 + 4 + 4 = 12 bytes per packet. */
    companion object {
        const val PACKET_SIZE = Int.SIZE_BYTES + Float.SIZE_BYTES + Float.SIZE_BYTES
    }
}
