package com.myprinter.app

import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.graphics.Color
import android.hardware.usb.UsbManager
import android.os.Bundle
import android.os.CancellationSignal
import android.os.ParcelFileDescriptor
import android.print.PageRange
import android.print.PrintAttributes
import android.print.PrintDocumentAdapter
import android.print.PrintDocumentInfo
import android.print.PrintManager
import android.view.View
import android.widget.ImageView
import android.widget.NumberPicker
import android.widget.TextView
import android.widget.Toast
import androidx.activity.SystemBarStyle
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.updatePadding
import androidx.lifecycle.lifecycleScope
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.PagerSnapHelper
import androidx.recyclerview.widget.RecyclerView
import com.myprinter.app.adapters.PrintAdapter
import com.myprinter.app.driver.FirmwareMissingException
import com.myprinter.app.driver.FirmwareStore
import com.myprinter.app.driver.PaperSize
import com.myprinter.app.driver.PdfExporter
import com.myprinter.app.driver.PrintJobRunner
import com.myprinter.app.driver.UsbPermissionNeededException
import com.myprinter.app.driver.zjs.HpFirmware
import com.myprinter.app.models.PrintItem
import com.myprinter.app.models.PrintSettings
import com.myprinter.app.models.PrinterDestination
import com.myprinter.app.models.PrinterManager
import com.myprinter.app.utils.PrintUtils
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.FileOutputStream
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

class PreviewActivity : AppCompatActivity() {

    private lateinit var printAdapter: PrintAdapter
    private val printItems = mutableListOf<PrintItem>()
    private var printSettings = PrintSettings()
    private var printJob: Job? = null
    private var progressDialog: AlertDialog? = null
    private var pendingFirmwareModel: HpFirmware.Model? = null

    private val pickMoreImages = registerForActivityResult(ActivityResultContracts.PickMultipleVisualMedia()) { uris ->
        uris.forEach { uri -> PrintUtils.getPrintItemFromUri(this, uri)?.let { printItems.add(it) } }
        updateUI()
    }

    private val setupPrinterLauncher = registerForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
        if (result.resultCode == RESULT_OK) {
            val destination = result.data?.getParcelableExtra<PrinterDestination>("SELECTED_PRINTER")
            if (destination != null) {
                PrinterManager.select(this, destination)
                updatePrinterUI()
            }
        }
    }

    private val savePdfLauncher = registerForActivityResult(ActivityResultContracts.CreateDocument("application/pdf")) { uri ->
        uri?.let { performSavePdf(it) }
    }

    private val importFirmwareLauncher = registerForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        val model = pendingFirmwareModel ?: return@registerForActivityResult
        if (uri == null) return@registerForActivityResult
        lifecycleScope.launch {
            val ok = withContext(Dispatchers.IO) {
                try { FirmwareStore.import(this@PreviewActivity, model, uri); true } catch (e: Exception) { false }
            }
            if (ok) {
                Toast.makeText(this@PreviewActivity, "Firmware imported", Toast.LENGTH_SHORT).show()
                startPrint()
            } else {
                showError("This file is not a valid ${model.name} firmware.")
            }
        }
    }

    /** USB permission result while a job waits (e.g. printer re-connected after firmware upload). */
    private val usbPermissionReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            if (intent.getBooleanExtra(UsbManager.EXTRA_PERMISSION_GRANTED, false)) startPrint()
            else showError(getString(R.string.usb_permission_denied))
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge(statusBarStyle = SystemBarStyle.dark(Color.parseColor("#5E0006")))
        setContentView(R.layout.activity_preview)
        PrinterManager.load(this)

        val main = findViewById<View>(R.id.main)
        val header = findViewById<View>(R.id.header)
        ViewCompat.setOnApplyWindowInsetsListener(main) { v, insets ->
            val systemBars = insets.getInsets(WindowInsetsCompat.Type.systemBars())
            header.updatePadding(top = systemBars.top)
            v.updatePadding(left = systemBars.left, right = systemBars.right, bottom = systemBars.bottom)
            insets
        }

        val initialItem = intent.getParcelableExtra<PrintItem>("INITIAL_ITEM")
        initialItem?.let { printItems.add(it) }

        ContextCompat.registerReceiver(
            this, usbPermissionReceiver,
            IntentFilter(UsbPrintersActivity.ACTION_USB_PERMISSION_RESULT), ContextCompat.RECEIVER_NOT_EXPORTED
        )

        setupRecyclerView()
        setupClickListeners()
        updateUI()
        updatePrinterUI()
    }

    override fun onDestroy() {
        unregisterReceiver(usbPermissionReceiver)
        progressDialog?.dismiss()
        super.onDestroy()
    }

    private fun setupRecyclerView() {
        val rvPages = findViewById<RecyclerView>(R.id.rvPages)
        val tvPageNumber = findViewById<TextView>(R.id.tvGlobalPageNumber)
        printAdapter = PrintAdapter(lifecycleScope)
        rvPages.layoutManager = LinearLayoutManager(this, LinearLayoutManager.HORIZONTAL, false)
        rvPages.adapter = printAdapter
        PagerSnapHelper().attachToRecyclerView(rvPages)
        rvPages.addOnScrollListener(object : RecyclerView.OnScrollListener() {
            override fun onScrolled(recyclerView: RecyclerView, dx: Int, dy: Int) {
                val position = (recyclerView.layoutManager as LinearLayoutManager).findFirstVisibleItemPosition()
                if (position != RecyclerView.NO_POSITION) tvPageNumber.text = "${position + 1} / ${printAdapter.itemCount}"
            }
        })
    }

    private fun setupClickListeners() {
        findViewById<View>(R.id.ivAdd).setOnClickListener {
            pickMoreImages.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly))
        }
        findViewById<View>(R.id.ivSettings).setOnClickListener { showSettingsDialog() }
        findViewById<View>(R.id.tvSaveAsPdf).setOnClickListener {
            setupPrinterLauncher.launch(Intent(this, PrinterSetupActivity::class.java)
                .putExtra("CURRENT_DESTINATION", PrinterManager.selectedPrinter))
        }
        findViewById<View>(R.id.btnPrint).setOnClickListener { startPrint() }
    }

    private fun showSettingsDialog() {
        val papers = PaperSize.entries.toTypedArray()
        val labels = papers.map { it.label }.toTypedArray()
        var selected = papers.indexOf(PaperSize.from(printSettings.paperSize)).coerceAtLeast(0)
        val picker = NumberPicker(this).apply { minValue = 1; maxValue = 99; value = printSettings.copies }
        AlertDialog.Builder(this)
            .setTitle(R.string.paper_size)
            .setSingleChoiceItems(labels, selected) { _, which -> selected = which }
            .setView(picker)
            .setPositiveButton("OK") { _, _ ->
                printSettings = printSettings.copy(paperSize = papers[selected].label, copies = picker.value)
                updateUI()
            }
            .setNegativeButton(R.string.cancel, null)
            .show()
    }

    private fun updatePrinterUI() {
        val destination = PrinterManager.selectedPrinter
        findViewById<TextView>(R.id.tvSaveAsPdf).text = destination.displayName
        findViewById<ImageView>(R.id.ivPrinter).setImageResource(PrinterUi.icon(destination))
    }

    private fun updateUI() {
        printAdapter.setItems(printItems)
        val totalPages = printItems.sumOf { it.pageCount }
        findViewById<TextView>(R.id.tvSettingsSummary).text = "${printSettings.paperSize} | ${printSettings.quality}"
        findViewById<TextView>(R.id.tvCopiesInfo).text = "Copies: ${printSettings.copies} | All ($totalPages pages)"
        findViewById<TextView>(R.id.tvGlobalPageNumber).text = "1 / $totalPages"
    }

    // ------------------------------------------------------------------ printing

    private fun startPrint() {
        if (printItems.isEmpty()) return
        if (printJob?.isActive == true) return
        when (val destination = PrinterManager.selectedPrinter) {
            is PrinterDestination.Pdf -> {
                val date = SimpleDateFormat("yyyy-MM-dd_HH-mm-ss", Locale.getDefault()).format(Date())
                savePdfLauncher.launch("My_Printer_$date.pdf")
            }
            is PrinterDestination.SystemPrint -> systemPrint()
            else -> runDirectPrint(destination)
        }
    }

    private fun runDirectPrint(destination: PrinterDestination) {
        val status = TextView(this).apply { setPadding(64, 48, 64, 16); textSize = 16f; text = getString(R.string.printing) }
        progressDialog = AlertDialog.Builder(this)
            .setTitle(destination.displayName)
            .setView(status)
            .setCancelable(false)
            .setNegativeButton(R.string.cancel) { _, _ -> printJob?.cancel() }
            .show()
        val items = printItems.toList()
        val settings = printSettings
        printJob = lifecycleScope.launch {
            val error: Throwable? = withContext(Dispatchers.IO) {
                try {
                    PrintJobRunner(this@PreviewActivity) { msg -> runOnUiThread { status.text = msg } }
                        .print(destination, items, settings)
                    null
                } catch (t: Throwable) {
                    t
                }
            }
            progressDialog?.dismiss()
            when (error) {
                null -> Toast.makeText(this@PreviewActivity, R.string.print_done, Toast.LENGTH_LONG).show()
                is UsbPermissionNeededException -> {
                    val um = getSystemService(Context.USB_SERVICE) as UsbManager
                    um.requestPermission(error.device, UsbPrintersActivity.usbPermissionPendingIntent(this@PreviewActivity))
                }
                is FirmwareMissingException -> askForFirmware(error.model)
                is kotlinx.coroutines.CancellationException -> Unit
                else -> showError(error.message ?: error.javaClass.simpleName)
            }
        }
    }

    private fun askForFirmware(model: HpFirmware.Model) {
        pendingFirmwareModel = model
        AlertDialog.Builder(this)
            .setTitle(R.string.firmware_needed_title)
            .setMessage(getString(R.string.firmware_needed_msg, model.name))
            .setPositiveButton(R.string.retry) { _, _ -> startPrint() }
            .setNeutralButton(R.string.import_firmware) { _, _ -> importFirmwareLauncher.launch(arrayOf("*/*")) }
            .setNegativeButton(R.string.cancel, null)
            .show()
    }

    private fun showError(msg: String) {
        AlertDialog.Builder(this)
            .setTitle(R.string.print_failed)
            .setMessage(msg)
            .setPositiveButton("OK", null)
            .show()
    }

    /** Android system print dialog: Mopria, HP Print Service Plugin and other installed print services. */
    private fun systemPrint() {
        val items = printItems.toList()
        val paper = PaperSize.from(printSettings.paperSize)
        val pm = getSystemService(Context.PRINT_SERVICE) as PrintManager
        val name = items.firstOrNull()?.fileName ?: "My Printer"
        val total = items.sumOf { it.pageCount }
        pm.print(name, object : PrintDocumentAdapter() {
            override fun onLayout(
                oldAttributes: PrintAttributes?, newAttributes: PrintAttributes,
                cancellationSignal: CancellationSignal?, callback: LayoutResultCallback, extras: Bundle?
            ) {
                if (cancellationSignal?.isCanceled == true) { callback.onLayoutCancelled(); return }
                val info = PrintDocumentInfo.Builder("$name.pdf")
                    .setContentType(PrintDocumentInfo.CONTENT_TYPE_DOCUMENT)
                    .setPageCount(total).build()
                callback.onLayoutFinished(info, oldAttributes != newAttributes)
            }

            override fun onWrite(
                pages: Array<out PageRange>?, destination: ParcelFileDescriptor,
                cancellationSignal: CancellationSignal?, callback: WriteResultCallback
            ) {
                lifecycleScope.launch {
                    val ok = withContext(Dispatchers.IO) {
                        try {
                            FileOutputStream(destination.fileDescriptor).use { PdfExporter.write(this@PreviewActivity, items, paper, it) }
                            true
                        } catch (e: Exception) { false }
                    }
                    if (ok) callback.onWriteFinished(arrayOf(PageRange.ALL_PAGES)) else callback.onWriteFailed("Could not create document")
                }
            }
        }, PrintAttributes.Builder().setMediaSize(
            when (paper) {
                PaperSize.LETTER -> PrintAttributes.MediaSize.NA_LETTER
                PaperSize.LEGAL -> PrintAttributes.MediaSize.NA_LEGAL
                PaperSize.A5 -> PrintAttributes.MediaSize.ISO_A5
                PaperSize.B5 -> PrintAttributes.MediaSize.JIS_B5
                PaperSize.EXECUTIVE -> PrintAttributes.MediaSize.NA_LETTER
                PaperSize.A4 -> PrintAttributes.MediaSize.ISO_A4
            }
        ).build())
    }

    private fun performSavePdf(uri: android.net.Uri) {
        val items = printItems.toList()
        val paper = PaperSize.from(printSettings.paperSize)
        lifecycleScope.launch {
            val error = withContext(Dispatchers.IO) {
                try {
                    contentResolver.openOutputStream(uri, "w")?.use { PdfExporter.write(this@PreviewActivity, items, paper, it) }
                    null
                } catch (e: Exception) { e }
            }
            Toast.makeText(
                this@PreviewActivity,
                if (error == null) "PDF saved successfully" else "Failed to save: ${error.message}",
                Toast.LENGTH_SHORT
            ).show()
        }
    }
}
