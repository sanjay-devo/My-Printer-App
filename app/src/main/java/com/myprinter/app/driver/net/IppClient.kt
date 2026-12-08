package com.myprinter.app.driver.net

import java.io.ByteArrayOutputStream
import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.InputStream
import java.net.HttpURLConnection
import java.net.URL

/**
 * Minimal IPP/1.1 client (RFC 8010/8011): Get-Printer-Attributes and Print-Job.
 * Enough for driverless printing to IPP Everywhere, AirPrint and Mopria printers.
 */
class IppClient(private val host: String, private val port: Int = 631, private val path: String = "/ipp/print") {

    private val printerUri get() = "ipp://$host:$port$path"
    private val httpUrl get() = URL("http://$host:$port$path")
    private var requestId = 1

    class IppException(msg: String) : Exception(msg)

    private fun DataOutputStream.attr(tag: Int, name: String, value: ByteArray) {
        writeByte(tag); writeShort(name.length); write(name.toByteArray(Charsets.US_ASCII))
        writeShort(value.size); write(value)
    }

    private fun DataOutputStream.str(tag: Int, name: String, value: String) =
        attr(tag, name, value.toByteArray(Charsets.UTF_8))

    private fun DataOutputStream.int(tag: Int, name: String, value: Int) {
        writeByte(tag); writeShort(name.length); write(name.toByteArray(Charsets.US_ASCII))
        writeShort(4); writeInt(value)
    }

    private fun header(op: Int): Pair<ByteArrayOutputStream, DataOutputStream> {
        val bos = ByteArrayOutputStream()
        val d = DataOutputStream(bos)
        d.writeShort(0x0101); d.writeShort(op); d.writeInt(requestId++)
        d.writeByte(0x01) // operation-attributes-tag
        d.str(0x47, "attributes-charset", "utf-8")
        d.str(0x48, "attributes-natural-language", "en")
        d.str(0x45, "printer-uri", printerUri)
        return bos to d
    }

    private fun post(body: ByteArray, document: (DataOutputStream) -> Unit = {}): Map<String, List<String>> {
        val con = httpUrl.openConnection() as HttpURLConnection
        con.connectTimeout = 10_000
        con.readTimeout = 120_000
        con.doOutput = true
        con.requestMethod = "POST"
        con.setRequestProperty("Content-Type", "application/ipp")
        con.setChunkedStreamingMode(64 * 1024)
        DataOutputStream(con.outputStream.buffered()).use { o ->
            o.write(body)
            document(o)
        }
        if (con.responseCode != 200) throw IppException("Printer HTTP error ${con.responseCode}")
        return con.inputStream.use { parse(it) }
    }

    private fun parse(input: InputStream): Map<String, List<String>> {
        val d = DataInputStream(input.buffered())
        d.readShort()
        val status = d.readUnsignedShort()
        d.readInt()
        val attrs = linkedMapOf<String, MutableList<String>>()
        var lastName = ""
        while (true) {
            val tag = d.read()
            if (tag < 0 || tag == 0x03) break
            if (tag < 0x10) continue // group delimiter
            val nlen = d.readUnsignedShort()
            val name = if (nlen > 0) String(ByteArray(nlen).also { d.readFully(it) }, Charsets.US_ASCII) else lastName
            val vlen = d.readUnsignedShort()
            val v = ByteArray(vlen).also { d.readFully(it) }
            lastName = name
            val value = when (tag) {
                0x21, 0x23 -> if (vlen == 4) java.nio.ByteBuffer.wrap(v).int.toString() else ""
                0x22 -> (v.firstOrNull()?.toInt() ?: 0).toString()
                in 0x30..0x4f -> String(v, Charsets.UTF_8)
                else -> ""
            }
            attrs.getOrPut(name) { mutableListOf() }.add(value)
        }
        attrs["__status"] = mutableListOf(status.toString())
        return attrs
    }

    fun getPrinterAttributes(): Map<String, List<String>> {
        val (bos, d) = header(0x000B)
        d.str(0x44, "requested-attributes", "document-format-supported")
        d.str(0x44, "", "printer-make-and-model")
        d.str(0x44, "", "pwg-raster-document-resolution-supported")
        d.str(0x44, "", "printer-state")
        d.writeByte(0x03)
        return post(bos.toByteArray())
    }

    fun printJob(documentFormat: String, jobName: String, copies: Int, writeDocument: (java.io.OutputStream) -> Unit) {
        val (bos, d) = header(0x0002)
        d.str(0x42, "requesting-user-name", "MyPrinter")
        d.str(0x42, "job-name", jobName)
        d.str(0x49, "document-format", documentFormat)
        d.writeByte(0x02) // job-attributes-tag
        if (copies > 1) d.int(0x21, "copies", copies)
        d.writeByte(0x03)
        val res = post(bos.toByteArray()) { o -> writeDocument(o) }
        val status = res["__status"]?.firstOrNull()?.toIntOrNull() ?: 0xffff
        if (status >= 0x0400) throw IppException("Printer rejected the job (IPP status 0x${status.toString(16)})")
    }
}
