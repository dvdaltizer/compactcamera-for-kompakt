package app.kompakt.cameraplus

import android.hardware.usb.UsbConstants
import android.hardware.usb.UsbDevice
import android.hardware.usb.UsbDeviceConnection
import android.hardware.usb.UsbEndpoint
import android.hardware.usb.UsbInterface
import android.hardware.usb.UsbManager
import java.io.Closeable
import java.io.IOException
import java.nio.ByteBuffer
import java.nio.ByteOrder

/**
 * A USB storage device (a card reader, a camera in storage mode) read block by block, as a computer reads it: SCSI
 * commands over USB's bulk-only transport. Kamera+ takes the device from Android for this (Android lets go of the card,
 * as if it were pulled out) so no app has to be given the card through the system's folder picker.
 */
class UsbDisk private constructor(
    private val conn: UsbDeviceConnection,
    private val intf: UsbInterface,
    private val input: UsbEndpoint,
    private val output: UsbEndpoint,
    private val lun: Int,
) : BlockSource, Closeable {
    override var blockSize = 512
        private set
    var blocks = 0L
        private set
    private var tag = 1

    companion object {
        private const val TIMEOUT = 5000

        /** The device's storage, ready to read, or null (no card in the reader, or it isn't the kind we read). */
        fun open(usb: UsbManager, d: UsbDevice): UsbDisk? {
            val intf = (0 until d.interfaceCount).map { d.getInterface(it) }.firstOrNull {
                it.interfaceClass == UsbConstants.USB_CLASS_MASS_STORAGE && it.interfaceSubclass == 6 && it.interfaceProtocol == 0x50
            } ?: return null
            val eps = (0 until intf.endpointCount).map { intf.getEndpoint(it) }.filter { it.type == UsbConstants.USB_ENDPOINT_XFER_BULK }
            val input = eps.firstOrNull { it.direction == UsbConstants.USB_DIR_IN } ?: return null
            val output = eps.firstOrNull { it.direction == UsbConstants.USB_DIR_OUT } ?: return null
            val conn = usb.openDevice(d) ?: return null
            // force: Android's own driver lets go of it.
            if (!conn.claimInterface(intf, true)) { conn.close(); return null }
            val most = ByteArray(1).let { if (conn.controlTransfer(0xA1, 0xFE, 0, intf.id, it, 1, 1000) == 1) it[0].toInt() and 15 else 0 }
            for (lun in 0..most) {
                val disk = UsbDisk(conn, intf, input, output, lun)
                if (runCatching { disk.start() }.getOrDefault(false)) return disk
            }
            conn.releaseInterface(intf)
            conn.close()
            return null
        }
    }

    private fun start(): Boolean {
        // Start clean: an app stopped mid-read (or Android's own driver) can leave the reader halfway through a command.
        reset()
        command(byteArrayOf(0x12, 0, 0, 0, 36, 0), ByteArray(36), 36)  // INQUIRY: some readers want it first
        var ready = false
        for (i in 0 until 15) {
            if (command(ByteArray(6), null, 0)) { ready = true; break }  // TEST UNIT READY
            sense()
            Thread.sleep(200)
        }
        if (!ready) return false
        val cap = ByteArray(8)
        if (!command(byteArrayOf(0x25, 0, 0, 0, 0, 0, 0, 0, 0, 0), cap, 8)) return false
        val bb = ByteBuffer.wrap(cap).order(ByteOrder.BIG_ENDIAN)
        var last = bb.getInt(0).toLong() and 0xFFFFFFFFL
        blockSize = bb.getInt(4)
        if (last == 0xFFFFFFFFL) {  // over 2 TB: READ CAPACITY (16)
            val c16 = ByteArray(32)
            val cb = ByteArray(16).also { it[0] = 0x9E.toByte(); it[1] = 0x10; it[13] = 32 }
            if (!command(cb, c16, 32)) return false
            val b16 = ByteBuffer.wrap(c16).order(ByteOrder.BIG_ENDIAN)
            last = b16.getLong(0)
            blockSize = b16.getInt(8)
        }
        blocks = last + 1
        return blockSize in 512..4096 && blocks > 0
    }

    private fun sense() { command(byteArrayOf(0x03, 0, 0, 0, 18, 0), ByteArray(18), 18) }

    override fun read(lba: Long, count: Int, buf: ByteArray, off: Int) {
        var done = 0
        while (done < count) {
            val n = minOf(count - done, 1024)
            val at = lba + done
            val cb = if (at + n > 0xFFFFFFFFL) ByteArray(16).also {
                it[0] = 0x88.toByte()
                for (k in 0 until 8) it[2 + k] = (at shr (56 - 8 * k)).toByte()
                for (k in 0 until 4) it[10 + k] = (n shr (24 - 8 * k)).toByte()
            } else ByteArray(10).also {
                it[0] = 0x28
                for (k in 0 until 4) it[2 + k] = (at shr (24 - 8 * k)).toByte()
                it[7] = (n shr 8).toByte(); it[8] = n.toByte()
            }
            var ok = false
            for (attempt in 0 until 3) {
                if (command(cb, buf, n * blockSize, off + done * blockSize, exact = true)) { ok = true; break }
                sense()
            }
            if (!ok) throw IOException("Couldn't read the card at block $at.")
            done += n
        }
    }

    /** One SCSI command; [length] bytes in to [data] at [off]. Whether it worked. */
    private fun command(cb: ByteArray, data: ByteArray?, length: Int, off: Int = 0, exact: Boolean = false): Boolean {
        val t = tag++
        val cbw = ByteBuffer.allocate(31).order(ByteOrder.LITTLE_ENDIAN)
            .putInt(0x43425355).putInt(t).putInt(length).put(if (length > 0) 0x80.toByte() else 0)
            .put(lun.toByte()).put(cb.size.toByte()).put(cb.copyOf(16)).array()
        if (conn.bulkTransfer(output, cbw, 31, TIMEOUT) != 31) { reset(); return false }
        var got = 0
        if (data != null && length > 0) {
            while (got < length) {
                val n = conn.bulkTransfer(input, data, off + got, minOf(length - got, 1 shl 16), TIMEOUT)
                if (n < 0) { clear(input); break }
                got += n
                if (n == 0 || n % input.maxPacketSize != 0) break  // a short packet ends the data
            }
        }
        val csw = ByteArray(13)
        var n = conn.bulkTransfer(input, csw, 13, TIMEOUT)
        if (n != 13) { clear(input); n = conn.bulkTransfer(input, csw, 13, TIMEOUT) }
        if (n != 13) { reset(); return false }
        val b = ByteBuffer.wrap(csw).order(ByteOrder.LITTLE_ENDIAN)
        if (b.getInt(0) != 0x53425355 || b.getInt(4) != t) { reset(); return false }
        return csw[12].toInt() == 0 && (!exact || got == length)
    }

    /** CLEAR FEATURE (endpoint halt). */
    private fun clear(ep: UsbEndpoint) { conn.controlTransfer(0x02, 1, 0, ep.address, null, 0, TIMEOUT) }

    /** Bulk-only mass storage reset, then both endpoints cleared. */
    private fun reset() {
        conn.controlTransfer(0x21, 0xFF, 0, intf.id, null, 0, TIMEOUT)
        clear(input); clear(output)
    }

    override fun close() {
        runCatching { conn.releaseInterface(intf) }
        runCatching { conn.close() }
    }
}
