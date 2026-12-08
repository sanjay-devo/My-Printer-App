package com.myprinter.app.driver.transport

import android.annotation.SuppressLint
import android.bluetooth.BluetoothAdapter
import android.bluetooth.BluetoothSocket
import android.hardware.usb.UsbConstants
import android.hardware.usb.UsbDevice
import android.hardware.usb.UsbDeviceConnection
import android.hardware.usb.UsbEndpoint
import android.hardware.usb.UsbInterface
import android.hardware.usb.UsbManager
import java.io.IOException
import java.io.OutputStream
import java.net.InetSocketAddress
import java.net.Socket
import java.util.UUID

/** A byte pipe to a printer. */
interface PrinterTransport : AutoCloseable {
    fun open()
    val output: OutputStream
    override fun close()
}

/**
 * USB printer class (7/1/2) transport: bulk OUT endpoint + IEEE-1284 GET_DEVICE_ID.
 */
class UsbPrinterTransport(
    private val usbManager: UsbManager,
    var device: UsbDevice
) : PrinterTransport {

    private var connection: UsbDeviceConnection? = null
    private var iface: UsbInterface? = null
    private var outEp: UsbEndpoint? = null

    companion object {
        private const val CHUNK = 16 * 1024
        private const val TIMEOUT_MS = 30_000

        fun findPrinterInterface(device: UsbDevice): UsbInterface? {
            var fallback: UsbInterface? = null
            for (i in 0 until device.interfaceCount) {
                val itf = device.getInterface(i)
                val hasBulkOut = (0 until itf.endpointCount).any {
                    val ep = itf.getEndpoint(it)
                    ep.type == UsbConstants.USB_ENDPOINT_XFER_BULK && ep.direction == UsbConstants.USB_DIR_OUT
                }
                if (!hasBulkOut) continue
                if (itf.interfaceClass == UsbConstants.USB_CLASS_PRINTER) {
                    // prefer bidirectional (protocol 2), then unidirectional (1); skip IPP-over-USB (4)
                    if (itf.interfaceProtocol == 2 || itf.interfaceProtocol == 1) return itf
                    if (fallback == null || fallback.interfaceClass != UsbConstants.USB_CLASS_PRINTER) fallback = itf
                } else if (fallback == null) {
                    fallback = itf // vendor-specific interface (many thermal printers)
                }
            }
            return fallback
        }

        fun isLikelyPrinter(device: UsbDevice): Boolean {
            if (device.deviceClass == UsbConstants.USB_CLASS_PRINTER) return true
            return (0 until device.interfaceCount).any {
                device.getInterface(it).interfaceClass == UsbConstants.USB_CLASS_PRINTER
            }
        }
    }

    override fun open() {
        val itf = findPrinterInterface(device) ?: throw IOException("No printer interface on this USB device")
        val con = usbManager.openDevice(device) ?: throw IOException("Could not open USB device (permission?)")
        if (!con.claimInterface(itf, true)) {
            con.close()
            throw IOException("Could not claim the USB printer interface")
        }
        if (itf.alternateSetting != 0) con.setInterface(itf)
        connection = con
        iface = itf
        outEp = (0 until itf.endpointCount).map { itf.getEndpoint(it) }.first {
            it.type == UsbConstants.USB_ENDPOINT_XFER_BULK && it.direction == UsbConstants.USB_DIR_OUT
        }
    }

    /** IEEE 1284 device id, e.g. "MFG:Hewlett-Packard;MDL:hp LaserJet 1005 series;CMD:ZJS;" */
    fun readDeviceId(): String? {
        val con = connection ?: return null
        val itf = iface ?: return null
        if (itf.interfaceClass != UsbConstants.USB_CLASS_PRINTER) return null
        val buf = ByteArray(1024)
        val requestType = UsbConstants.USB_DIR_IN or UsbConstants.USB_TYPE_CLASS or 0x01 // interface
        val n = con.controlTransfer(requestType, 0, 0, (itf.id shl 8) or itf.alternateSetting, buf, buf.size, 5000)
        if (n < 2) return null
        var len = ((buf[0].toInt() and 0xff) shl 8) or (buf[1].toInt() and 0xff)
        if (len > n || len < 2) len = n
        return String(buf, 2, len - 2, Charsets.ISO_8859_1).trim()
    }

    fun writeAll(data: ByteArray, off: Int = 0, len: Int = data.size) {
        val con = connection ?: throw IOException("USB printer not open")
        val ep = outEp!!
        var pos = off
        val end = off + len
        var stalls = 0
        val chunk = ByteArray(CHUNK)
        while (pos < end) {
            val n = minOf(CHUNK, end - pos)
            System.arraycopy(data, pos, chunk, 0, n)
            val written = con.bulkTransfer(ep, chunk, n, TIMEOUT_MS)
            if (written < 0) {
                if (++stalls > 3) throw IOException("USB write failed - is the printer on and paper loaded?")
                Thread.sleep(500)
                continue
            }
            stalls = 0
            pos += written
        }
    }

    override val output: OutputStream = object : OutputStream() {
        override fun write(b: Int) = writeAll(byteArrayOf(b.toByte()))
        override fun write(b: ByteArray, off: Int, len: Int) = writeAll(b, off, len)
    }

    override fun close() {
        try {
            iface?.let { connection?.releaseInterface(it) }
        } catch (_: Exception) { }
        connection?.close()
        connection = null
    }
}

/** Raw TCP (JetDirect / AppSocket, port 9100). */
class TcpTransport(private val host: String, private val port: Int = 9100) : PrinterTransport {
    private var socket: Socket? = null
    override fun open() {
        val s = Socket()
        s.connect(InetSocketAddress(host, port), 10_000)
        s.soTimeout = 60_000
        socket = s
    }
    override val output: OutputStream get() = socket?.getOutputStream()?.buffered(64 * 1024)
        ?: throw IOException("Not connected")
    override fun close() {
        try { socket?.shutdownOutput() } catch (_: Exception) { }
        try { socket?.close() } catch (_: Exception) { }
        socket = null
    }
}

/** Bluetooth classic SPP (serial) - used by almost all portable/thermal Bluetooth printers. */
class BluetoothSppTransport(private val address: String) : PrinterTransport {
    private var socket: BluetoothSocket? = null
    private val spp = UUID.fromString("00001101-0000-1000-8000-00805F9B34FB")

    @SuppressLint("MissingPermission")
    override fun open() {
        @Suppress("DEPRECATION")
        val adapter = BluetoothAdapter.getDefaultAdapter() ?: throw IOException("Bluetooth not available")
        if (!adapter.isEnabled) throw IOException("Bluetooth is turned off")
        val dev = adapter.getRemoteDevice(address)
        try { adapter.cancelDiscovery() } catch (_: SecurityException) { }
        val s = try {
            dev.createRfcommSocketToServiceRecord(spp).also { it.connect() }
        } catch (e: IOException) {
            // fallback used by many cheap printers
            dev.createInsecureRfcommSocketToServiceRecord(spp).also { it.connect() }
        }
        socket = s
    }

    override val output: OutputStream get() = socket?.outputStream ?: throw IOException("Not connected")

    override fun close() {
        try { Thread.sleep(800) } catch (_: InterruptedException) { } // let the printer drain its buffer
        try { socket?.close() } catch (_: Exception) { }
        socket = null
    }
}
