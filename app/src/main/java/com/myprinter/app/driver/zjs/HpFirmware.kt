package com.myprinter.app.driver.zjs

import java.io.ByteArrayOutputStream
import java.io.InputStream
import java.util.zip.GZIPInputStream

/**
 * HP host-based LaserJets (1000, 1005, 1018, 1020) have no firmware in ROM.
 * The firmware must be sent to the printer every time it is powered on, otherwise
 * it silently ignores print jobs. This is exactly what the Windows "driver" does.
 *
 * The firmware itself is copyrighted by HP and is therefore not bundled in the app;
 * it is downloaded once from the public foo2zjs mirrors and cached on the phone, or
 * the user can import a sihpXXXX.dl / sihpXXXX.img file.
 */
object HpFirmware {

    data class Model(
        val name: String,
        val usbProductId: Int,
        val firmwareName: String,      // e.g. "sihp1005"
        val zjsModel: ZjsModel
    )

    const val HP_VENDOR_ID = 0x03f0

    val MODELS = listOf(
        Model("HP LaserJet 1000", 0x0517, "sihp1000", ZjsModel.HP1000_1005),
        Model("HP LaserJet 1005", 0x1317, "sihp1005", ZjsModel.HP1000_1005),
        Model("HP LaserJet 1018", 0x4117, "sihp1018", ZjsModel.HP1018_1020),
        Model("HP LaserJet 1020", 0x2b17, "sihp1020", ZjsModel.HP1018_1020)
    )

    /** Public mirrors used by foo2zjs "getweb" (the original rkkda.com site is gone). */
    val MIRRORS = listOf(
        "https://www.quirinux.org/printers/",
        "https://foo2zjs.linkevich.net/foo2zjs/firmware/"
    )

    fun byUsbId(vendorId: Int, productId: Int): Model? =
        if (vendorId != HP_VENDOR_ID) null else MODELS.firstOrNull { it.usbProductId == productId }

    /** Match by IEEE-1284 device id, e.g. "MFG:Hewlett-Packard;MDL:hp LaserJet 1005 series;CMD:ZJS;" */
    fun byDeviceId(deviceId: String?): Model? {
        if (deviceId == null) return null
        val mdl = Regex("(?:MDL|MODEL):([^;]*)", RegexOption.IGNORE_CASE).find(deviceId)?.groupValues?.get(1)
            ?: return null
        val m = Regex("LaserJet\\s+(10\\d\\d)\\b", RegexOption.IGNORE_CASE).find(mdl) ?: return null
        val num = m.groupValues[1]
        return MODELS.firstOrNull { it.name.endsWith(num) }
    }

    /** Firmware is present once the printer reports a FWVER field in its device id. */
    fun firmwareLoaded(deviceId: String?): Boolean =
        deviceId != null && deviceId.contains("FWVER", ignoreCase = true)

    /**
     * Port of foo2zjs arm2hpdl: wraps an ARM ELF firmware image (.img) into the
     * HP download (.dl) format. Files that already carry the HP header are returned as-is.
     */
    fun arm2hpdl(img: ByteArray): ByteArray {
        require(img.size >= 4) { "Firmware file too small" }
        if (img[0] == 0xbe.toByte() && img[1] == 0xef.toByte() && img[2] == 'A'.code.toByte() && img[3] == 'B'.code.toByte())
            return img
        val isElf = img[0] == 0x7f.toByte() && img[1] == 'E'.code.toByte() &&
                img[2] == 'L'.code.toByte() && img[3] == 'F'.code.toByte()
        if (!isElf) {
            // PJL style ("20...") image
            if (img[0] == '2'.code.toByte() && img[1] == '0'.code.toByte()) {
                val out = ByteArrayOutputStream()
                out.write("\u001b%-12345X@PJL ENTER LANGUAGE=ACL\r\n".toByteArray(Charsets.US_ASCII))
                val size = img.size - 8
                out.write(byteArrayOf(0x00, 0xac.toByte(), 0xc0.toByte(), 0xde.toByte(),
                    (size ushr 24).toByte(), (size ushr 16).toByte(), (size ushr 8).toByte(), size.toByte()))
                out.write(img)
                out.write("\u001b%-12345X".toByteArray(Charsets.US_ASCII))
                return out.toByteArray()
            }
            throw IllegalArgumentException("Not a valid HP firmware file")
        }
        require(img.size % 2 == 0) { "Unexpected odd firmware size" }
        val out = ByteArrayOutputStream(img.size + 64)
        val size = img.size + 12 + 4
        val filhdr = byteArrayOf(
            0xbe.toByte(), 0xef.toByte(), 'A'.b, 'B'.b, 'C'.b, 'D'.b, 'E'.b, 'F'.b, 'G'.b, 'H'.b,
            (size ushr 24).toByte(), (size ushr 16).toByte(), (size ushr 8).toByte(), size.toByte(),
            0, 0, 0
        )
        val sechdr = byteArrayOf(0xc0.toByte(), 0xde.toByte(), 'A'.b, 'B'.b, 'C'.b, 'D'.b, 'E'.b, 'F'.b, 'G'.b, 'H'.b, 0, 0)
        out.write(filhdr)
        var check = 0L
        check = checksum(check, sechdr)
        out.write(sechdr)
        check = checksum(check, img)
        out.write(img)
        while (check shr 16 != 0L) check = (check and 0xffff) + (check shr 16)
        check = check.inv()
        out.write(0xff); out.write(0xff)
        out.write((check and 0xff).toInt()); out.write(((check shr 8) and 0xff).toInt())
        return out.toByteArray()
    }

    private val Char.b get() = this.code.toByte()

    private fun checksum(start: Long, buf: ByteArray): Long {
        var c = start
        var i = 0
        while (i < buf.size) {
            c += (buf[i].toLong() and 0xff) or ((buf[i + 1].toLong() and 0xff) shl 8)
            i += 2
        }
        return c
    }

    /** Extracts the first file whose name ends with [suffix] from a .tar.gz stream. */
    fun extractFromTarGz(input: InputStream, suffix: String): ByteArray? {
        val tar = GZIPInputStream(input).readBytes()
        var pos = 0
        while (pos + 512 <= tar.size) {
            val header = tar.copyOfRange(pos, pos + 512)
            if (header.all { it.toInt() == 0 }) break
            val name = String(header, 0, 100, Charsets.US_ASCII).trimEnd('\u0000')
            val sizeStr = String(header, 124, 12, Charsets.US_ASCII).trim('\u0000', ' ')
            val size = if (sizeStr.isEmpty()) 0 else sizeStr.toLong(8).toInt()
            val type = header[156].toInt().toChar()
            pos += 512
            if ((type == '0' || type == '\u0000') && name.endsWith(suffix)) {
                return tar.copyOfRange(pos, pos + size)
            }
            pos += ((size + 511) / 512) * 512
        }
        return null
    }

    /** Converts whatever the user/mirror supplied (.tar.gz, .img or .dl) into a .dl image. */
    fun toDownloadImage(raw: ByteArray, firmwareName: String): ByteArray {
        if (raw.size > 2 && raw[0] == 0x1f.toByte() && raw[1] == 0x8b.toByte()) {
            val dl = extractFromTarGz(raw.inputStream(), "$firmwareName.dl")
            if (dl != null) return dl
            val img = extractFromTarGz(raw.inputStream(), "$firmwareName.img")
                ?: extractFromTarGz(raw.inputStream(), ".img")
                ?: throw IllegalArgumentException("Firmware not found inside archive")
            return arm2hpdl(img)
        }
        return arm2hpdl(raw)
    }
}
