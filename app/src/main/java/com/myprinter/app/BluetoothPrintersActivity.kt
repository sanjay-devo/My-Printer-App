package com.myprinter.app

import android.Manifest
import android.annotation.SuppressLint
import android.bluetooth.BluetoothAdapter
import android.bluetooth.BluetoothClass
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothManager
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.graphics.Color
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import android.view.View
import android.widget.ImageView
import android.widget.TextView
import android.widget.Toast
import androidx.activity.SystemBarStyle
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.updatePadding
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import com.myprinter.app.adapters.PrinterRow
import com.myprinter.app.adapters.PrinterRowAdapter
import com.myprinter.app.models.PrinterDestination

/**
 * Lists paired and nearby Bluetooth (classic SPP) printers. Portable / thermal Bluetooth
 * printers speak ESC/POS, which the app sends as raster images.
 */
@SuppressLint("MissingPermission")
class BluetoothPrintersActivity : AppCompatActivity() {

    private lateinit var adapter: PrinterRowAdapter
    private var btAdapter: BluetoothAdapter? = null
    private var receiverRegistered = false

    private val requiredPermissions: Array<String>
        get() = if (Build.VERSION.SDK_INT >= 31)
            arrayOf(Manifest.permission.BLUETOOTH_CONNECT, Manifest.permission.BLUETOOTH_SCAN)
        else arrayOf(Manifest.permission.ACCESS_FINE_LOCATION)

    private val permissionLauncher = registerForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { res ->
        if (res.values.all { it }) load() else {
            Toast.makeText(this, R.string.permission_needed, Toast.LENGTH_LONG).show()
            // paired devices can still be listed on Android 11 and older without location
            if (Build.VERSION.SDK_INT < 31) load(scan = false)
        }
    }

    private val enableBtLauncher = registerForActivityResult(ActivityResultContracts.StartActivityForResult()) { load() }

    private val receiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            when (intent.action) {
                BluetoothDevice.ACTION_FOUND -> {
                    val dev: BluetoothDevice? = if (Build.VERSION.SDK_INT >= 33)
                        intent.getParcelableExtra(BluetoothDevice.EXTRA_DEVICE, BluetoothDevice::class.java)
                    else @Suppress("DEPRECATION") intent.getParcelableExtra(BluetoothDevice.EXTRA_DEVICE)
                    dev?.let { add(it, paired = false) }
                }
                BluetoothAdapter.ACTION_DISCOVERY_FINISHED -> findViewById<View>(R.id.progress).visibility = View.GONE
            }
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge(statusBarStyle = SystemBarStyle.dark(Color.parseColor("#5E0006")))
        setContentView(R.layout.activity_printer_list)
        val main = findViewById<View>(R.id.main)
        val header = findViewById<View>(R.id.header)
        ViewCompat.setOnApplyWindowInsetsListener(main) { v, insets ->
            val bars = insets.getInsets(WindowInsetsCompat.Type.systemBars())
            header.updatePadding(top = bars.top)
            v.updatePadding(left = bars.left, right = bars.right, bottom = bars.bottom)
            insets
        }
        findViewById<TextView>(R.id.tvTitle).setText(R.string.bluetooth_printers)
        findViewById<ImageView>(R.id.ivEmptyIcon).setImageResource(R.drawable.ic_bluetooth)
        findViewById<TextView>(R.id.tvEmptyMessage).setText(R.string.bt_empty_hint)
        findViewById<View>(R.id.ivBack).setOnClickListener { finish() }
        findViewById<View>(R.id.tvRefresh).setOnClickListener { load() }
        findViewById<View>(R.id.btnRefresh).setOnClickListener { load() }
        findViewById<TextView>(R.id.btnAction1).apply {
            setText(R.string.bt_settings)
            setOnClickListener { startActivity(Intent(Settings.ACTION_BLUETOOTH_SETTINGS)) }
        }
        findViewById<TextView>(R.id.btnAction2).apply {
            setText(R.string.refresh)
            setOnClickListener { load() }
        }

        btAdapter = (getSystemService(Context.BLUETOOTH_SERVICE) as BluetoothManager).adapter
        adapter = PrinterRowAdapter { row -> chooseWidth(row.payload as BluetoothDevice) }
        findViewById<RecyclerView>(R.id.rvPrinters).apply {
            layoutManager = LinearLayoutManager(this@BluetoothPrintersActivity)
            adapter = this@BluetoothPrintersActivity.adapter
        }
        ensurePermissionsAndLoad()
    }

    private fun ensurePermissionsAndLoad() {
        val missing = requiredPermissions.filter {
            ContextCompat.checkSelfPermission(this, it) != PackageManager.PERMISSION_GRANTED
        }
        if (missing.isEmpty()) load() else permissionLauncher.launch(missing.toTypedArray())
    }

    private fun updateEmpty() {
        val empty = adapter.isEmpty
        findViewById<View>(R.id.emptyView).visibility = if (empty) View.VISIBLE else View.GONE
        findViewById<View>(R.id.rvPrinters).visibility = if (empty) View.GONE else View.VISIBLE
    }

    private fun load(scan: Boolean = true) {
        val bt = btAdapter
        if (bt == null) {
            findViewById<TextView>(R.id.tvEmptyMessage).text = "This phone has no Bluetooth."
            updateEmpty(); return
        }
        if (!bt.isEnabled) {
            try {
                enableBtLauncher.launch(Intent(BluetoothAdapter.ACTION_REQUEST_ENABLE))
            } catch (_: SecurityException) {
                Toast.makeText(this, R.string.bluetooth_off, Toast.LENGTH_LONG).show()
            }
            return
        }
        adapter.submit(emptyList())
        try {
            bt.bondedDevices?.forEach { add(it, paired = true) }
        } catch (_: SecurityException) { }
        updateEmpty()
        if (scan) {
            if (!receiverRegistered) {
                val f = IntentFilter(BluetoothDevice.ACTION_FOUND).apply { addAction(BluetoothAdapter.ACTION_DISCOVERY_FINISHED) }
                ContextCompat.registerReceiver(this, receiver, f, ContextCompat.RECEIVER_EXPORTED)
                receiverRegistered = true
            }
            try {
                if (bt.isDiscovering) bt.cancelDiscovery()
                if (bt.startDiscovery()) findViewById<View>(R.id.progress).visibility = View.VISIBLE
            } catch (_: SecurityException) { }
        }
    }

    private fun add(dev: BluetoothDevice, paired: Boolean) {
        val name = try { dev.name } catch (_: SecurityException) { null } ?: return
        val cls = try { dev.bluetoothClass } catch (_: SecurityException) { null }
        val isImaging = cls?.majorDeviceClass == BluetoothClass.Device.Major.IMAGING
        val looksLikePrinter = isImaging || Regex("print|pos|mtp|rpp|pt-|ptp|thermal|bt-?58|bt-?80|zj|xp-|goojprt|peripage|phomemo|epson|tm-|star|bixolon|zebra", RegexOption.IGNORE_CASE).containsMatchIn(name)
        // only show non-printer devices if they are paired (user may have an unusual printer name)
        if (!paired && !looksLikePrinter) return
        val status = when {
            paired && looksLikePrinter -> "Paired printer"
            paired -> "Paired"
            else -> "Nearby (pair first)"
        }
        adapter.addOrReplace(PrinterRow(dev.address, name, dev.address, status,
            if (looksLikePrinter) R.drawable.ic_printer else R.drawable.ic_bluetooth, dev))
        updateEmpty()
    }

    private fun chooseWidth(dev: BluetoothDevice) {
        val name = try { dev.name } catch (_: SecurityException) { null } ?: dev.address
        val labels = arrayOf("58 mm (2 inch)", "80 mm (3 inch)", "110 mm (4 inch)")
        val dots = intArrayOf(384, 576, 832)
        AlertDialog.Builder(this)
            .setTitle(R.string.thermal_width_title)
            .setItems(labels) { _, which ->
                try { if (dev.bondState == BluetoothDevice.BOND_NONE) dev.createBond() } catch (_: SecurityException) { }
                val dest = PrinterDestination.Bluetooth(name, dev.address, dots[which])
                setResult(RESULT_OK, Intent().putExtra("SELECTED_PRINTER", dest))
                finish()
            }
            .show()
    }

    override fun onDestroy() {
        try { btAdapter?.cancelDiscovery() } catch (_: SecurityException) { }
        if (receiverRegistered) unregisterReceiver(receiver)
        super.onDestroy()
    }
}
