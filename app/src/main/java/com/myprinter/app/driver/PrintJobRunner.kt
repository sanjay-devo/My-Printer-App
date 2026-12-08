package com.myprinter.app.driver

import android.content.Context
import android.hardware.usb.UsbDevice
import android.hardware.usb.UsbManager
import com.myprinter.app.driver.net.IppClient
import com.myprinter.app.driver.pdl.EscPosEncoder
import com.myprinter.app.driver.pdl.PclEncoder
import com.myprinter.app.driver.pdl.PostScriptEncoder
import com.myprinter.app.driver.pdl.PwgRasterEncoder
import com.myprinter.app.driver.pdl.RasterPage
import com.myprinter.app.driver.transport.BluetoothSppTransport
import com.myprinter.app.driver.transport.PrinterTransport
import com.myprinter.app.driver.transport.TcpTransport
import com.myprinter.app.driver.transport.UsbPrinterTransport
import com.myprinter.app.driver.zjs.HpFirmware
import com.myprinter.app.driver.zjs.ZjsJobOptions
import com.myprinter.app.driver.zjs.ZjsPaper
import com.myprinter.app.driver.zjs.ZjsWriter
import com.myprinter.app.models.PrintItem
import com.myprinter.app.models.PrintSettings
import com.myprinter.app.models.PrinterDestination
import java.io.IOException

class UsbPermissionNeededException(val device: UsbDevice) : IOException("USB permission needed")
class UnsupportedPrinterException(msg: String) : IOException(msg)

/**
 * Picks the right printer language for the selected printer and sends the job.
 *
 *  USB   : IEEE-1284 device id -> ZjStream (HP 1000/1005/1018/1020 incl. firmware upload),
 *          PCL, PostScript or ESC/POS.
 *  Wi-Fi : IPP (PDF / PWG raster / PCL / PostScript, whatever the printer advertises) or
 *          raw port 9100 (PCL / PostScript).
 *  BT    : ESC/POS raster over SPP (thermal / portable printers).
 */
class PrintJobRunner(private val context: Context, private val onStatus: (String) -> Unit) {

    private val renderer = PageRenderer(context)

    /** Host-based protocols we can recognise but that need a vendor-specific driver. */
    private val unsupportedHostBased = mapOf(
        "XQX" to "HP LaserJet P1005/P1006/P1007/P1008 (XQX)",
        "CAPT" to "Canon CAPT (LBP2900 etc.)",
        "LAVAFLOW" to "Lexmark LAVAFLOW",
        "QPDL" to "Samsung QPDL/SPL",
        "SPL" to "Samsung SPL",
        "HBPL" to "Dell/Xerox HBPL",
        "OAKT" to "Oak Technology",
        "SLX" to "Lexmark SLX"
    )

    fun pages(items: List<PrintItem>): List<PageRef> =
        items.flatMap { item -> (0 until item.pageCount).map { PageRef(item, it) } }

    fun print(dest: PrinterDestination, items: List<PrintItem>, settings: PrintSettings) {
        val pages = pages(items)
        require(pages.isNotEmpty()) { "Nothing to print" }
        val paper = PaperSize.from(settings.paperSize)
        when (dest) {
            is PrinterDestination.Usb -> printUsb(dest, pages, paper, settings.copies)
            is PrinterDestination.Wifi -> printWifi(dest, items, pages, paper, settings.copies)
            is PrinterDestination.Bluetooth -> printThermal(BluetoothSppTransport(dest.address), pages, dest.widthDots, settings.copies)
            else -> throw IllegalArgumentException("Destination handled by the activity")
        }
    }

    // ---------------------------------------------------------------- USB

    private fun findUsbDevice(dest: PrinterDestination.Usb): UsbDevice? {
        val um = context.getSystemService(Context.USB_SERVICE) as UsbManager
        val all = um.deviceList.values
        return all.firstOrNull { it.deviceName == dest.deviceName && it.vendorId == dest.vendorId && it.productId == dest.productId }
            ?: all.firstOrNull { it.vendorId == dest.vendorId && it.productId == dest.productId }
    }

    private fun openUsb(dest: PrinterDestination.Usb): UsbPrinterTransport {
        val um = context.getSystemService(Context.USB_SERVICE) as UsbManager
        val dev = findUsbDevice(dest) ?: throw IOException("USB printer not connected. Check the OTG cable and that the printer is on.")
        if (!um.hasPermission(dev)) throw UsbPermissionNeededException(dev)
        return UsbPrinterTransport(um, dev).also { it.open() }
    }

    private fun printUsb(dest: PrinterDestination.Usb, pages: List<PageRef>, paper: PaperSize, copies: Int) {
        onStatus("Connecting to USB printer...")
        var t = openUsb(dest)
        try {
            val deviceId = t.readDeviceId()
            val cmd = Regex("(?:CMD|COMMAND SET):([^;]*)", RegexOption.IGNORE_CASE)
                .find(deviceId ?: "")?.groupValues?.get(1)?.uppercase() ?: ""
            val hpModel = HpFirmware.byUsbId(dest.vendorId, dest.productId) ?: HpFirmware.byDeviceId(deviceId)

            val language = when {
                dest.language != "AUTO" -> dest.language
                hpModel != null || cmd.split(',').any { it.trim() == "ZJS" } -> "ZJS"
                cmd.contains("ESC/POS") || cmd.contains("ESCPOS") -> "ESCPOS"
                cmd.contains("PCL") -> "PCL"
                cmd.contains("POSTSCRIPT") || cmd.contains("PS") && !cmd.contains("PCL") -> "POSTSCRIPT"
                else -> {
                    unsupportedHostBased.entries.firstOrNull { (k, _) -> cmd.split(',').any { it.trim() == k } }
                        ?.let { throw UnsupportedPrinterException("${it.value} printers use a closed protocol that is not supported yet.") }
                    if (UsbPrinterTransport.isLikelyPrinter(t.device)) "PCL" else "ESCPOS"
                }
            }

            when (language) {
                "ZJS" -> {
                    val model = hpModel ?: throw UnsupportedPrinterException("Unknown ZjStream printer: $deviceId")
                    if (!HpFirmware.firmwareLoaded(deviceId)) {
                        val fw = FirmwareStore.get(context, model, onStatus)
                        onStatus("Loading firmware into ${model.name}...")
                        t.writeAll(fw)
                        t.close()
                        // printer re-initialises (orange light flashes ~5 s)
                        Thread.sleep(6000)
                        t = reopenAfterFirmware(dest)
                    }
                    sendZjs(t, model, pages, paper, copies)
                }
                "PCL" -> {
                    onStatus("Printing (PCL)...")
                    PclEncoder.encode(monoPages(pages, paper, 600), pclPaper(paper), copies, t.output)
                }
                "POSTSCRIPT" -> {
                    onStatus("Printing (PostScript)...")
                    PostScriptEncoder.encode(monoPages(pages, paper, 300), paper.widthPt, paper.heightPt, copies, t.output)
                }
                "ESCPOS" -> {
                    t.close()
                    printThermal(openUsb(dest), pages, dest.thermalWidthDots, copies)
                    return
                }
            }
        } finally {
            t.close()
        }
    }

    private fun reopenAfterFirmware(dest: PrinterDestination.Usb): UsbPrinterTransport {
        var lastError: Exception? = null
        repeat(10) {
            try {
                return openUsb(dest)
            } catch (e: UsbPermissionNeededException) {
                throw e // device re-enumerated: activity asks permission, then the job is retried
            } catch (e: Exception) {
                lastError = e
                Thread.sleep(1500)
            }
        }
        throw IOException("Printer did not come back after firmware upload", lastError)
    }

    private fun zjsPaper(p: PaperSize) = when (p) {
        PaperSize.A4 -> ZjsPaper.A4
        PaperSize.LETTER -> ZjsPaper.LETTER
        PaperSize.LEGAL -> ZjsPaper.LEGAL
        PaperSize.A5 -> ZjsPaper.A5
        PaperSize.EXECUTIVE -> ZjsPaper.EXECUTIVE
        PaperSize.B5 -> ZjsPaper.B5
    }

    private fun pclPaper(p: PaperSize) = when (p) {
        PaperSize.A4 -> PclEncoder.Paper.A4
        PaperSize.LETTER -> PclEncoder.Paper.LETTER
        PaperSize.LEGAL -> PclEncoder.Paper.LEGAL
        PaperSize.A5 -> PclEncoder.Paper.A5
        PaperSize.EXECUTIVE -> PclEncoder.Paper.EXECUTIVE
        PaperSize.B5 -> PclEncoder.Paper.B5
    }

    private fun sendZjs(t: UsbPrinterTransport, model: HpFirmware.Model, pages: List<PageRef>, paper: PaperSize, copies: Int) {
        val opt = ZjsJobOptions(model = model.zjsModel, paper = zjsPaper(paper), copies = copies.coerceIn(1, 99))
        val w = ZjsWriter(opt, t.output)
        w.startDoc()
        pages.forEachIndexed { i, p ->
            onStatus("Printing page ${i + 1} of ${pages.size} on ${model.name}...")
            // render the full sheet at 600 dpi (content kept inside the printable area), then clip
            val full = renderer.render(p, w.fullPageWidth, w.fullPageHeight, maxOf(w.clipLeft, w.clipTop), false)
            w.writePage(w.clipFullPage(full))
        }
        w.endDoc()
    }

    private fun monoPages(pages: List<PageRef>, paper: PaperSize, dpi: Int): Sequence<RasterPage> {
        val w = (paper.wInch * dpi).toInt()
        val h = (paper.hInch * dpi).toInt()
        val margin = dpi / 6 // 1/6 inch - inside every laser's unprintable border
        return pages.asSequence().mapIndexed { i, p ->
            onStatus("Printing page ${i + 1} of ${pages.size}...")
            RasterPage(w, h, dpi, false, renderer.render(p, w, h, margin, false))
        }
    }

    private fun grayPages(pages: List<PageRef>, paper: PaperSize, dpi: Int): Sequence<RasterPage> {
        val w = (paper.wInch * dpi).toInt()
        val h = (paper.hInch * dpi).toInt()
        val margin = dpi / 6
        return pages.asSequence().mapIndexed { i, p ->
            onStatus("Sending page ${i + 1} of ${pages.size}...")
            RasterPage(w, h, dpi, true, renderer.render(p, w, h, margin, true))
        }
    }

    // ---------------------------------------------------------------- Thermal (USB / BT)

    private fun printThermal(t: PrinterTransport, pages: List<PageRef>, widthDots: Int, copies: Int) {
        onStatus("Connecting to printer...")
        t.open()
        try {
            repeat(copies.coerceIn(1, 20)) {
                val seq = pages.asSequence().mapIndexed { i, p ->
                    onStatus("Printing page ${i + 1} of ${pages.size}...")
                    val (h, data) = renderer.renderForRoll(p, widthDots)
                    RasterPage(widthDots, h, 203, false, data)
                }
                EscPosEncoder.encode(seq, t.output)
            }
        } finally {
            t.close()
        }
    }

    // ---------------------------------------------------------------- Wi-Fi

    private fun printWifi(dest: PrinterDestination.Wifi, items: List<PrintItem>, pages: List<PageRef>, paper: PaperSize, copies: Int) {
        if (dest.protocol == "raw") {
            onStatus("Connecting to ${dest.host}...")
            val t = TcpTransport(dest.host, dest.port)
            t.open()
            try {
                val out = t.output
                if (dest.language == "POSTSCRIPT")
                    PostScriptEncoder.encode(monoPages(pages, paper, 300), paper.widthPt, paper.heightPt, copies, out)
                else
                    PclEncoder.encode(monoPages(pages, paper, 600), pclPaper(paper), copies, out)
                out.flush()
            } finally {
                t.close()
            }
            return
        }

        onStatus("Asking ${dest.name} what it supports...")
        val ipp = IppClient(dest.host, dest.port, dest.ippPath)
        val attrs = ipp.getPrinterAttributes()
        val formats = attrs["document-format-supported"].orEmpty().map { it.lowercase() }
        val jobName = items.firstOrNull()?.fileName ?: "My Printer"
        when {
            "application/pdf" in formats -> {
                onStatus("Sending PDF to ${dest.name}...")
                ipp.printJob("application/pdf", jobName, copies) { out ->
                    PdfExporter.write(context, items, paper, out)
                }
            }
            "image/pwg-raster" in formats -> {
                val dpi = 300 // mandatory resolution for IPP Everywhere printers
                ipp.printJob("image/pwg-raster", jobName, copies) { out ->
                    PwgRasterEncoder.encode(grayPages(pages, paper, dpi), paper.pwgName, 1, out)
                }
            }
            formats.any { it.contains("pcl") } -> {
                val f = formats.first { it.contains("pcl") }
                ipp.printJob(f, jobName, 1) { out ->
                    PclEncoder.encode(monoPages(pages, paper, 600), pclPaper(paper), copies, out)
                }
            }
            "application/postscript" in formats -> {
                ipp.printJob("application/postscript", jobName, 1) { out ->
                    PostScriptEncoder.encode(monoPages(pages, paper, 300), paper.widthPt, paper.heightPt, copies, out)
                }
            }
            else -> throw UnsupportedPrinterException(
                "This printer does not accept PDF, PWG raster, PCL or PostScript over IPP. Use 'System print' with the maker's plugin."
            )
        }
    }
}
