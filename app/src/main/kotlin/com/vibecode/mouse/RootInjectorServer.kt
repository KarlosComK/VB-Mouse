package com.vibecode.mouse

import android.util.Log
import android.net.LocalServerSocket
import android.net.LocalSocket
import java.io.DataInputStream
import java.io.EOFException
import java.io.File

/**
 * Entry point launched by libsu through:
 *
 *   CLASSPATH=<apkPath> app_process /system/bin com.vibecode.mouse.RootInjectorServer [socketPath]
 *
 * Works with Magisk, KernelSU and APatch because libsu performs the `su` call.
 * Receives 12-byte packets [action: Int, x: Float, y: Float] from OverlayService.
 */
object RootInjectorServer {

    @JvmStatic
    fun main(args: Array<String>) {
        Log.i(TAG_ROOT, "Root injector server starting (args=${args.size})")
        Diag.write("root: servidor iniciado v2")

        val servers = ArrayList<LocalServerSocket>(2)

        // Abstract namespace: zero filesystem overhead, lowest latency.
        try {
            servers.add(LocalServerSocket(SOCKET_NAME))
            Log.i(TAG_ROOT, "Listening on abstract socket '$SOCKET_NAME'")
        } catch (t: Throwable) {
            Log.e(TAG_ROOT, "Failed to create abstract socket", t)
        }

        // Filesystem fallback: useful on devices where SELinux blocks abstract socket
        // connectto between untrusted_app and the su domain.
        args.firstOrNull()?.takeIf { it.isNotBlank() }?.let { path ->
            try {
                val file = File(path)
                if (file.exists()) file.delete()
                servers.add(LocalServerSocket(path))
                Log.i(TAG_ROOT, "Listening on filesystem socket '$path'")
            } catch (t: Throwable) {
                Log.e(TAG_ROOT, "Failed to create filesystem socket", t)
            }
        }

        if (servers.isEmpty()) {
            Log.e(TAG_ROOT, "No server socket could be created, exiting")
            return
        }

        for (server in servers) {
            Thread({
                while (true) {
                    try {
                        val client = server.accept()
                        Thread({ handleClient(client) }, "vb-client")
                            .apply { isDaemon = true }
                            .start()
                    } catch (t: Throwable) {
                        Log.e(TAG_ROOT, "accept() failed", t)
                        break
                    }
                }
            }, "vb-accept").start()
        }

        // Keep the app_process main thread alive (accept threads are non-daemon too).
        try {
            while (true) Thread.sleep(3_600_000L)
        } catch (_: InterruptedException) {
            Log.i(TAG_ROOT, "Root injector interrupted")
        }
    }

    private fun handleClient(client: LocalSocket) {
        try {
            val input = DataInputStream(client.inputStream)
            while (true) {
                val action = input.readInt()
                val x = input.readFloat()
                val y = input.readFloat()
                TouchInjector.inject(action, x, y)
            }
        } catch (_: EOFException) {
            // Client (OverlayService) disconnected normally.
        } catch (t: Throwable) {
            Log.e(TAG_ROOT, "Client connection error", t)
        } finally {
            try {
                client.close()
            } catch (_: Throwable) {
            }
        }
    }

    private const val TAG_ROOT = "VBMouseRoot"
}
