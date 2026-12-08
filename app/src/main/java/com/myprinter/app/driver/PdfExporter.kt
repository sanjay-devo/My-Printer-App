package com.myprinter.app.driver

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.pdf.PdfDocument
import android.graphics.pdf.PdfRenderer
import com.myprinter.app.models.FileType
import com.myprinter.app.models.PrintItem
import com.myprinter.app.utils.PrintUtils
import java.io.OutputStream

/** Builds a print-quality PDF (used for Save as PDF, IPP printers and the system print dialog). */
object PdfExporter {

    /** Rendering scale for PDF pages that are rasterised (3 = 216 dpi). */
    private const val PDF_SCALE = 3f

    fun write(context: Context, items: List<PrintItem>, paper: PaperSize, out: OutputStream) {
        val doc = PdfDocument()
        try {
            var index = 0
            val wPt = paper.widthPt
            val hPt = paper.heightPt
            for (item in items) {
                for (p in 0 until item.pageCount) {
                    val page = doc.startPage(PdfDocument.PageInfo.Builder(wPt, hPt, ++index).create())
                    val canvas = page.canvas
                    canvas.drawColor(Color.WHITE)
                    val area = RectF(0f, 0f, wPt.toFloat(), hPt.toFloat())
                    val bmp = if (item.fileType == FileType.PDF) renderPdf(context, item, p)
                    else PrintUtils.decodeSampledBitmap(context, item.uri, 2480, 3508)
                    if (bmp != null) {
                        val portraitArea = area.height() >= area.width()
                        val bw = bmp.width.toFloat(); val bh = bmp.height.toFloat()
                        val m = Matrix()
                        val rotate = bw > bh && portraitArea
                        val sw = if (rotate) bh else bw
                        val sh = if (rotate) bw else bh
                        if (rotate) { m.postRotate(90f); m.postTranslate(bh, 0f) }
                        val s = minOf(area.width() / sw, area.height() / sh)
                        m.postScale(s, s)
                        m.postTranslate((area.width() - sw * s) / 2f, (area.height() - sh * s) / 2f)
                        canvas.drawBitmap(bmp, m, Paint(Paint.FILTER_BITMAP_FLAG))
                        bmp.recycle()
                    }
                    doc.finishPage(page)
                }
            }
            doc.writeTo(out)
            out.flush()
        } finally {
            doc.close()
        }
    }

    private fun renderPdf(context: Context, item: PrintItem, index: Int): Bitmap? =
        context.contentResolver.openFileDescriptor(item.uri, "r")?.use { pfd ->
            PdfRenderer(pfd).use { r ->
                r.openPage(index).use { page ->
                    val b = Bitmap.createBitmap((page.width * PDF_SCALE).toInt(), (page.height * PDF_SCALE).toInt(), Bitmap.Config.ARGB_8888)
                    b.eraseColor(Color.WHITE)
                    page.render(b, null, Matrix().apply { setScale(PDF_SCALE, PDF_SCALE) }, PdfRenderer.Page.RENDER_MODE_FOR_PRINT)
                    b
                }
            }
        }
}
