package com.vibecode.mouse

import android.util.Log
import java.io.File
import java.io.FileOutputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder

/**
 * Creates a real HID mouse through /dev/uhid in the privileged process.
 * Android registers it as a normal mouse with relative axes, so Roblox reads
 * movement deltas instead of an absolute cursor position that could hit an edge.
 *
 * Report: byte0 = buttons (bit0 left, bit1 right), byte1 = delta X (int8),
 * byte2 = delta Y (int8).
 */
object VirtualMouse {

    private const val UHID_DESTROY = 1
    private const val UHID_CREATE2 = 11
    private const val UHID_INPUT2 = 12

    private const val CREATE_EVENT_SIZE = 4 + 276 + 4096
    private const val INPUT_EVENT_SIZE = 4 + 2 + 4096

    // Standard boot-protocol mouse: 3 buttons + relative X/Y.
    private val REPORT_DESCRIPTOR = byteArrayOf(
        0x05, 0x01, 0x09, 0x02, 0xA1.toByte(), 0x01, 0x09, 0x01,
        0xA1.toByte(), 0x00, 0x05, 0x09, 0x19, 0x01, 0x29, 0x03,
        0x15, 0x00, 0x25, 0x01, 0x95.toByte(), 0x03, 0x75, 0x01,
        0x81.toByte(), 0x02, 0x95.toByte(), 0x01, 0x75, 0x05, 0x81.toByte(),
        0x03, 0x05, 0x01, 0x09, 0x30, 0x09, 0x31, 0x15,
        0x81.toByte(), 0x25, 0x7F, 0x75, 0x08, 0x95.toByte(), 0x02,
        0x81.toByte(), 0x06, 0xC0.toByte(), 0xC0.toByte()
    )

    private var output: FileOutputStream? = null
    private var buttons = 0
    private var carryX = 0f
    private var carryY = 0f

    fun open(): Boolean {
        return try {
            output = FileOutputStream(File("/dev/uhid"))
            val event = ByteBuffer.allocate(CREATE_EVENT_SIZE).order(ByteOrder.LITTLE_ENDIAN)
            event.putInt(UHID_CREATE2)

            val name = "VB Mouse Virtual Mouse".toByteArray()
            event.position(4)
            event.put(name, 0, name.size)

            event.position(260)
            event.putShort(REPORT_DESCRIPTOR.size.toShort())
            event.position(262)
            event.putShort(0x03) // BUS_USB
            event.position(264)
            event.putInt(0x1234) // vendor
            event.position(268)
            event.putInt(0x5678) // product
            event.position(272)
            event.putInt(0x0100) // version
            event.position(276)
            event.putInt(0)       // country
            event.position(280)
            event.put(REPORT_DESCRIPTOR)

            output!!.write(event.array())
            output!!.flush()
            Thread.sleep(400)
            Log.i(TAG, "UHID virtual mouse created")
            Diag.write("UHID: criado OK")
            true
        } catch (t: Throwable) {
            Log.e(TAG, "Cannot create UHID virtual mouse", t)
            Diag.write("UHID: FALHOU -> ${t.javaClass.simpleName}: ${t.message}")
            try { output?.close() } catch (_: Throwable) {}
            output = null
            false
        }
    }

    @Synchronized
    fun setButton(bit: Int, pressed: Boolean) {
        buttons = if (pressed) buttons or bit else buttons and bit.inv()
        send(0, 0)
    }

    @Synchronized
    fun move(deltaX: Float, deltaY: Float) {
        carryX += deltaX
        carryY += deltaY
        val stepX = carryX.toInt()
        val stepY = carryY.toInt()
        carryX -= stepX
        carryY -= stepY
        if (stepX != 0 || stepY != 0) {
            send(stepX, stepY)
        }
    }

    @Synchronized
    private fun send(dx: Int, dy: Int) {
        val stream = output ?: return
        val event = ByteBuffer.allocate(INPUT_EVENT_SIZE).order(ByteOrder.LITTLE_ENDIAN)
        event.putInt(UHID_INPUT2)
        event.putShort(3) // report size
        event.put((buttons and 0xFF).toByte())
        event.put(dx.coerceIn(-127, 127).toByte())
        event.put(dy.coerceIn(-127, 127).toByte())
        try {
            stream.write(event.array())
            stream.flush()
        } catch (t: Throwable) {
            Log.e(TAG, "UHID write failed", t)
        }
    }

    fun close() {
        try {
            output?.let {
                val event = ByteBuffer.allocate(4).order(ByteOrder.LITTLE_ENDIAN)
                event.putInt(UHID_DESTROY)
                it.write(event.array())
                it.flush()
                it.close()
            }
        } catch (t: Throwable) {
            Log.w(TAG, "UHID close failed", t)
        } finally {
            output = null
            buttons = 0
            carryX = 0f
            carryY = 0f
        }
    }
}
