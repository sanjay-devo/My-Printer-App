package com.myprinter.app.driver

import android.content.Context
import android.net.Uri
import com.myprinter.app.driver.zjs.HpFirmware
import java.io.File
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL

/**
 * Keeps the HP host-based printer firmware (sihpXXXX.dl) on the phone.
 * First use downloads it once from the public foo2zjs mirrors; after that printing works offline.
 */
class FirmwareMissingException(val model: HpFirmware.Model, cause: Throwable?) :
    IOException("Firmware for ${model.name} is not available", cause)

object FirmwareStore {

    private fun dir(context: Context) = File(context.filesDir, "firmware").apply { mkdirs() }

    fun file(context: Context, model: HpFirmware.Model) = File(dir(context), "${model.firmwareName}.dl")

    fun has(context: Context, model: HpFirmware.Model) = file(context, model).let { it.exists() && it.length() > 1024 }

    /** Returns the .dl firmware image, downloading it on first use. */
    fun get(context: Context, model: HpFirmware.Model, onStatus: (String) -> Unit = {}): ByteArray {
        val f = file(context, model)
        if (has(context, model)) return f.readBytes()
        var last: Exception? = null
        for (mirror in HpFirmware.MIRRORS) {
            try {
                onStatus("Downloading ${model.name} firmware (one time)...")
                val raw = download("$mirror${model.firmwareName}.tar.gz")
                val dl = HpFirmware.toDownloadImage(raw, model.firmwareName)
                if (dl.size < 1024) throw IOException("Firmware too small")
                f.writeBytes(dl)
                return dl
            } catch (e: Exception) {
                last = e
            }
        }
        throw FirmwareMissingException(model, last)
    }

    /** Import a firmware file picked by the user (.dl, .img or the .tar.gz from foo2zjs). */
    fun import(context: Context, model: HpFirmware.Model, uri: Uri) {
        val raw = context.contentResolver.openInputStream(uri)?.use { it.readBytes() }
            ?: throw IOException("Cannot read file")
        val dl = HpFirmware.toDownloadImage(raw, model.firmwareName)
        file(context, model).writeBytes(dl)
    }

    private fun download(url: String): ByteArray {
        var u = URL(url)
        repeat(5) {
            val con = u.openConnection() as HttpURLConnection
            con.connectTimeout = 15_000
            con.readTimeout = 30_000
            con.instanceFollowRedirects = true
            con.setRequestProperty("User-Agent", "MyPrinter/1.0.1")
            val code = con.responseCode
            if (code in 300..399) {
                u = URL(u, con.getHeaderField("Location")); con.disconnect(); return@repeat
            }
            if (code != 200) throw IOException("HTTP $code for $u")
            return con.inputStream.use { it.readBytes() }
        }
        throw IOException("Too many redirects")
    }
}
