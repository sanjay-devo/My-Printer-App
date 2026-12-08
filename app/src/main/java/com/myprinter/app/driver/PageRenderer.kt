package com.myprinter.app.driver

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.pdf.PdfRenderer
import androidx.exifinterface.media.ExifInterface
import com.myprinter.app.models.FileType
import com.myprinter.app.models.PrintItem

/** Paper sizes the app supports, in inches, with the codes each printer language needs. */
enum class PaperSize(val label: String, val wInch: Double, val hInch: Double, val pwgName: String) {
    A4("A4", 8.2677, 11.6929, "iso_a4_210x297mm"),
    LETTER("Letter", 8.5, 11.0, "na_letter_8.5x11in"),
    LEGAL("Legal", 8.5, 14.0, "na_legal_8.5x14in"),
    A5("A5", 5.8268, 8.2677, "iso_a5_148x210mm"),
    EXECUTIVE("Executive", 7.25, 10.5, "na_executive_7.25x10.5in"),
    B5("B5", 7.1654, 10.1181, "jis_b5_182x257mm");

    val widthPt get() = Math.round(wInch * 72).toInt()
    val heightPt get() = Math.round(hInch * 72).toInt()

    companion object {
        fun from(name: String?): PaperSize =
            entries.firstOrNull { it.label.equals(name, true) || it.name.equals(name, true) } ?: A4
    }
}

/** One page of one document. */
data class PageRef(val item: PrintItem, val pageIndex: Int)

/**
 * Renders photos / PDF pages into printer rasters at full printer resolution, band by band,
 * so even a 600 dpi A4 page needs only a few MB of memory.
 */
class PageRenderer(private val context: Context) {

    companion object {
        private const val BAND = 256
    }

    /**
     * @param widthPx/heightPx full page size in device pixels
     * @param marginPx unprintable margin to keep content away from (content is scaled to fit inside)
     * @param gray true = 8-bit gray (0 = black), false = 1bpp Floyd-Steinberg dithered (1 = black)
     */
    fun render(page: PageRef, widthPx: Int, heightPx: Int, marginPx: Int, gray: Boolean): ByteArray {
        val bpl = if (gray) widthPx else (widthPx + 7) / 8
        val out = ByteArray(bpl * heightPx)
        val band = Bitmap.createBitmap(widthPx, minOf(BAND, heightPx), Bitmap.Config.ARGB_8888)
        val pixels = IntArray(widthPx * band.height)
        val dither = if (gray) null else Dither(widthPx)
        val area = RectF(marginPx.toFloat(), marginPx.toFloat(), (widthPx - marginPx).toFloat(), (heightPx - marginPx).toFloat())

        val source = openSource(page, area)
        try {
            var top = 0
            while (top < heightPx) {
                val h = minOf(band.height, heightPx - top)
                band.eraseColor(Color.WHITE)
                source.draw(band, top)
                band.getPixels(pixels, 0, widthPx, 0, 0, widthPx, h)
                for (y in 0 until h) {
                    val rowOff = y * widthPx
                    if (gray) {
                        val o = (top + y) * bpl
                        for (x in 0 until widthPx) out[o + x] = luminance(pixels[rowOff + x]).toByte()
                    } else {
                        dither!!.row(pixels, rowOff, out, (top + y) * bpl)
                    }
                }
                top += h
            }
        } finally {
            source.close()
            band.recycle()
        }
        return out
    }

    /**
     * Renders a page for a roll-paper thermal printer: width is fixed, height follows the content.
     */
    fun renderForRoll(page: PageRef, widthDots: Int): Pair<Int, ByteArray> {
        val (cw, ch) = contentSize(page)
        val heightDots = maxOf(1, (widthDots.toDouble() * ch / cw).toInt())
        return heightDots to render(page, widthDots, heightDots, 0, false)
    }

    private fun contentSize(page: PageRef): Pair<Int, Int> {
        val it = page.item
        return if (it.fileType == FileType.PDF) {
            context.contentResolver.openFileDescriptor(it.uri, "r")!!.use { pfd ->
                PdfRenderer(pfd).use { r -> r.openPage(page.pageIndex).use { p -> p.width to p.height } }
            }
        } else {
            val rotated = it.orientation == ExifInterface.ORIENTATION_ROTATE_90 ||
                    it.orientation == ExifInterface.ORIENTATION_ROTATE_270
            if (rotated) it.heightPx to it.widthPx else it.widthPx to it.heightPx
        }
    }

    private fun luminance(c: Int): Int {
        val r = (c shr 16) and 0xff
        val g = (c shr 8) and 0xff
        val b = c and 0xff
        return (r * 299 + g * 587 + b * 114) / 1000
    }

    /** Floyd-Steinberg error diffusion that carries its error across bands. */
    private inner class Dither(private val w: Int) {
        private var cur = IntArray(w + 2)
        private var next = IntArray(w + 2)
        fun row(px: IntArray, off: Int, out: ByteArray, outOff: Int) {
            java.util.Arrays.fill(next, 0)
            for (x in 0 until w) {
                val lum = luminance(px[off + x])
                // keep pure white / pure black exact (sharp text, no speckles on paper)
                val v = when {
                    lum >= 250 -> 255
                    lum <= 5 -> 0
                    else -> (lum + cur[x + 1] / 16).coerceIn(0, 255)
                }
                val black = v < 128
                val err = v - (if (black) 0 else 255)
                if (black) {
                    val i = outOff + (x shr 3)
                    out[i] = (out[i].toInt() or (0x80 ushr (x and 7))).toByte()
                }
                if (lum in 6..249) {
                    cur[x + 2] += err * 7
                    next[x] += err * 3
                    next[x + 1] += err * 5
                    next[x + 2] += err * 1
                }
            }
            val t = cur; cur = next; next = t
        }
    }

    private interface Source : AutoCloseable {
        fun draw(band: Bitmap, bandTop: Int)
        override fun close()
    }

    private fun fit(srcW: Float, srcH: Float, area: RectF): Matrix {
        val s = minOf(area.width() / srcW, area.height() / srcH)
        val m = Matrix()
        m.postScale(s, s)
        m.postTranslate(area.left + (area.width() - srcW * s) / 2f, area.top + (area.height() - srcH * s) / 2f)
        return m
    }

    private fun openSource(page: PageRef, area: RectF): Source {
        val item = page.item
        val areaPortrait = area.height() >= area.width()
        if (item.fileType == FileType.PDF) {
            val pfd = context.contentResolver.openFileDescriptor(item.uri, "r")
                ?: throw IllegalStateException("Cannot open ${item.fileName}")
            val renderer = PdfRenderer(pfd)
            val p = renderer.openPage(page.pageIndex)
            val pw = p.width.toFloat()
            val ph = p.height.toFloat()
            val landscape = pw > ph
            val base = Matrix()
            val m: Matrix
            if (landscape && areaPortrait) {
                // rotate 90 degrees clockwise so landscape pages fill the sheet
                base.postRotate(90f); base.postTranslate(ph, 0f)
                m = Matrix(base).apply { postConcat(fit(ph, pw, area)) }
            } else {
                m = fit(pw, ph, area)
            }
            return object : Source {
                override fun draw(band: Bitmap, bandTop: Int) {
                    val mm = Matrix(m).apply { postTranslate(0f, -bandTop.toFloat()) }
                    p.render(band, null, mm, PdfRenderer.Page.RENDER_MODE_FOR_PRINT)
                }
                override fun close() { p.close(); renderer.close(); pfd.close() }
            }
        } else {
            val bmp = decodeImage(item, maxOf(area.width(), area.height()).toInt())
                ?: throw IllegalStateException("Cannot decode ${item.fileName}")
            val bw = bmp.width.toFloat()
            val bh = bmp.height.toFloat()
            val m = if (bw > bh && areaPortrait) {
                Matrix().apply { postRotate(90f); postTranslate(bh, 0f); postConcat(fit(bh, bw, area)) }
            } else fit(bw, bh, area)
            val paint = Paint(Paint.FILTER_BITMAP_FLAG or Paint.ANTI_ALIAS_FLAG)
            return object : Source {
                override fun draw(band: Bitmap, bandTop: Int) {
                    val c = Canvas(band)
                    c.translate(0f, -bandTop.toFloat())
                    c.drawBitmap(bmp, m, paint)
                }
                override fun close() { bmp.recycle() }
            }
        }
    }

    private fun decodeImage(item: PrintItem, maxSide: Int): Bitmap? {
        val cr = context.contentResolver
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        cr.openInputStream(item.uri)?.use { BitmapFactory.decodeStream(it, null, bounds) }
        var sample = 1
        while (maxOf(bounds.outWidth, bounds.outHeight) / (sample * 2) >= maxSide) sample *= 2
        val opts = BitmapFactory.Options().apply { inSampleSize = sample }
        val bmp = cr.openInputStream(item.uri)?.use { BitmapFactory.decodeStream(it, null, opts) } ?: return null
        val rot = when (item.orientation) {
            ExifInterface.ORIENTATION_ROTATE_90 -> 90f
            ExifInterface.ORIENTATION_ROTATE_180 -> 180f
            ExifInterface.ORIENTATION_ROTATE_270 -> 270f
            else -> 0f
        }
        if (rot == 0f) return bmp
        val r = Bitmap.createBitmap(bmp, 0, 0, bmp.width, bmp.height, Matrix().apply { postRotate(rot) }, true)
        if (r !== bmp) bmp.recycle()
        return r
    }
}
