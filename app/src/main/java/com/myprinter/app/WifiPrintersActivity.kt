package com.myprinter.app

import android.Manifest
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Color
import android.net.nsd.NsdManager
import android.net.nsd.NsdServiceInfo
import android.net.wifi.WifiManager
import android.os.Build
import android.os.Bundle
import android.text.InputType
import android.view.View
import android.widget.EditText
import android.widget.ImageView
import android.widget.TextView
import androidx.activity.SystemBarStyle
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.updatePadding
import androidx.lifecycle.lifecycleScope
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import com.myprinter.app.adapters.PrinterRow
import com.myprinter.app.adapters.PrinterRowAdapter
import com.myprinter.app.driver.net.IppClient
import com.myprinter.app.models.PrinterDestination
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.net.InetSocketAddress
import java.net.Socket

/**
 * Finds network printers with mDNS/DNS-SD (the same discovery AirPrint and Mopria use):
 *   _ipp._tcp, _ipps._tcp (driverless IPP) and _pdl-datastream._tcp (raw port 9100).
 * Printers can also be added by IP address.
 */
class WifiPrintersActivity : AppCompatActivity() {

    private lateinit var nsd: NsdManager
    private lateinit var adapter: PrinterRowAdapter
    private val listeners = mutableListOf<NsdManager.DiscoveryListener>()
    private var multicastLock: WifiManager.MulticastLock? = null
    private val serviceTypes = listOf("_ipp._tcp.", "_pdl-datastream._tcp.", "_printer._tcp.")

    private val permissionLauncher = registerForActivityResult(ActivityResultContracts.RequestPermission()) {
        startDiscovery()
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
        findViewById<TextView>(R.id.tvTitle).setText(R.string.wifi_printers)
        findViewById<ImageView>(R.id.ivEmptyIcon).setImageResource(R.drawable.ic_wifi)
        findViewById<TextView>(R.id.tvEmptyMessage).setText(R.string.wifi_empty_hint)
        findViewById<View>(R.id.ivBack).setOnClickListener { finish() }
        findViewById<View>(R.id.tvRefresh).setOnClickListener { restart() }
        findViewById<View>(R.id.btnRefresh).setOnClickListener { restart() }
        findViewById<View>(R.id.btnAction1).setOnClickListener { addByIp() }
        findViewById<View>(R.id.btnEmptyAction).apply { visibility = View.VISIBLE; setOnClickListener { addByIp() } }
        findViewById<View>(R.id.btnAction2).setOnClickListener { select(PrinterDestination.SystemPrint) }

        nsd = getSystemService(Context.NSD_SERVICE) as NsdManager
        adapter = PrinterRowAdapter { row -> select(row.payload as PrinterDestination) }
        findViewById<RecyclerView>(R.id.rvPrinters).apply {
            layoutManager = LinearLayoutManager(this@WifiPrintersActivity)
            adapter = this@WifiPrintersActivity.adapter
        }

        if (Build.VERSION.SDK_INT >= 33 &&
            ContextCompat.checkSelfPermission(this, Manifest.permission.NEARBY_WIFI_DEVICES) != PackageManager.PERMISSION_GRANTED
        ) {
            permissionLauncher.launch(Manifest.permission.NEARBY_WIFI_DEVICES)
        } else {
            startDiscovery()
        }
    }

    private fun updateEmpty() {
        val empty = adapter.isEmpty
        findViewById<View>(R.id.emptyView).visibility = if (empty) View.VISIBLE else View.GONE
        findViewById<View>(R.id.rvPrinters).visibility = if (empty) View.GONE else View.VISIBLE
    }

    private fun restart() {
        stopDiscovery()
        adapter.submit(emptyList())
        startDiscovery()
    }

    private fun startDiscovery() {
        updateEmpty()
        findViewById<View>(R.id.progress).visibility = View.VISIBLE
        val wifi = applicationContext.getSystemService(Context.WIFI_SERVICE) as WifiManager
        multicastLock = wifi.createMulticastLock("printer-discovery").apply { setReferenceCounted(false); acquire() }
        for (type in serviceTypes) {
            val l = object : NsdManager.DiscoveryListener {
                override fun onDiscoveryStarted(serviceType: String) {}
                override fun onDiscoveryStopped(serviceType: String) {}
                override fun onStartDiscoveryFailed(serviceType: String, errorCode: Int) {}
                override fun onStopDiscoveryFailed(serviceType: String, errorCode: Int) {}
                override fun onServiceLost(serviceInfo: NsdServiceInfo) {}
                override fun onServiceFound(serviceInfo: NsdServiceInfo) = resolve(serviceInfo)
            }
            try {
                nsd.discoverServices(type, NsdManager.PROTOCOL_DNS_SD, l)
                listeners += l
            } catch (_: Exception) { }
        }
    }

    @Suppress("DEPRECATION")
    private fun resolve(info: NsdServiceInfo) {
        try {
            nsd.resolveService(info, object : NsdManager.ResolveListener {
                override fun onResolveFailed(serviceInfo: NsdServiceInfo, errorCode: Int) {
                    // resolver is busy (only one at a time on old Android) - retry shortly
                    if (errorCode == NsdManager.FAILURE_ALREADY_ACTIVE) main.postDelayed({ resolve(info) }, 300)
                }

                override fun onServiceResolved(s: NsdServiceInfo) {
                    val host = s.host?.hostAddress ?: return
                    val type = s.serviceType.lowercase()
                    val txt = s.attributes.mapValues { (_, v) -> v?.toString(Charsets.UTF_8) ?: "" }
                    val model = txt["ty"]?.takeIf { it.isNotBlank() } ?: s.serviceName
                    val dest: PrinterDestination
                    val subtitle: String
                    if (type.contains("_ipp")) {
                        val rp = txt["rp"]?.takeIf { it.isNotBlank() } ?: "ipp/print"
                        dest = PrinterDestination.Wifi(model, host, s.port, "ipp", "/$rp")
                        subtitle = "$host  •  IPP (driverless)"
                    } else {
                        val pdl = txt["pdl"]?.lowercase() ?: ""
                        val lang = if (pdl.contains("postscript") && !pdl.contains("pcl")) "POSTSCRIPT" else "PCL"
                        dest = PrinterDestination.Wifi(model, host, if (type.contains("pdl")) s.port else 9100, "raw", language = lang)
                        subtitle = "$host  •  Port ${dest.port} ($lang)"
                    }
                    runOnUiThread {
                        // prefer IPP entry for the same host
                        val key = host
                        adapter.addOrReplace(PrinterRow(key + dest.protocol, model, subtitle, "Tap to select", R.drawable.ic_wifi, dest))
                        findViewById<View>(R.id.progress).visibility = View.GONE
                        updateEmpty()
                    }
                }
            })
        } catch (_: Exception) { }
    }

    private val main by lazy { findViewById<View>(R.id.main) }

    private fun stopDiscovery() {
        listeners.forEach { try { nsd.stopServiceDiscovery(it) } catch (_: Exception) { } }
        listeners.clear()
        multicastLock?.release()
        multicastLock = null
    }

    override fun onDestroy() {
        stopDiscovery()
        super.onDestroy()
    }

    private fun addByIp() {
        val input = EditText(this).apply {
            hint = "192.168.1.50"
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_URI
        }
        AlertDialog.Builder(this)
            .setTitle(R.string.add_by_ip)
            .setView(input)
            .setPositiveButton("OK") { _, _ ->
                val host = input.text.toString().trim()
                if (host.isNotEmpty()) probe(host)
            }
            .setNegativeButton(R.string.cancel, null)
            .show()
    }

    /** Checks which protocol the printer at [host] speaks: IPP (631) first, then raw 9100. */
    private fun probe(host: String) {
        findViewById<View>(R.id.progress).visibility = View.VISIBLE
        lifecycleScope.launch {
            val dest = withContext(Dispatchers.IO) {
                val ippPaths = listOf("/ipp/print", "/ipp", "/ipp/printer", "/printers/printer")
                for (p in ippPaths) {
                    try {
                        val a = IppClient(host, 631, p).getPrinterAttributes()
                        val status = a["__status"]?.firstOrNull()?.toIntOrNull() ?: 0xffff
                        if (status < 0x0400) {
                            val name = a["printer-make-and-model"]?.firstOrNull() ?: host
                            return@withContext PrinterDestination.Wifi(name, host, 631, "ipp", p)
                        }
                    } catch (_: Exception) { }
                }
                try {
                    Socket().use { it.connect(InetSocketAddress(host, 9100), 4000) }
                    return@withContext PrinterDestination.Wifi("Printer $host", host, 9100, "raw")
                } catch (_: Exception) { }
                null
            }
            findViewById<View>(R.id.progress).visibility = View.GONE
            if (dest == null) {
                AlertDialog.Builder(this@WifiPrintersActivity)
                    .setTitle(R.string.print_failed)
                    .setMessage("No printer answered at $host (IPP port 631 or raw port 9100).")
                    .setPositiveButton("OK", null).show()
            } else {
                select(dest)
            }
        }
    }

    private fun select(dest: PrinterDestination) {
        setResult(RESULT_OK, Intent().putExtra("SELECTED_PRINTER", dest))
        finish()
    }
}
