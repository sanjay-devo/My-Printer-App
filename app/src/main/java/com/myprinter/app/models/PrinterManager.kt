package com.myprinter.app.models

import android.content.Context
import org.json.JSONObject

/** Holds the selected printer and remembers it across app restarts. */
object PrinterManager {
    private const val PREFS = "printer_prefs"
    private const val KEY = "selected_printer"

    var selectedPrinter: PrinterDestination = PrinterDestination.Pdf
        private set

    fun load(context: Context) {
        val json = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getString(KEY, null) ?: return
        selectedPrinter = try { fromJson(JSONObject(json)) } catch (_: Exception) { PrinterDestination.Pdf }
    }

    fun select(context: Context, destination: PrinterDestination) {
        selectedPrinter = destination
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
            .putString(KEY, toJson(destination).toString()).apply()
    }

    internal fun toJson(d: PrinterDestination): JSONObject = JSONObject().apply {
        when (d) {
            is PrinterDestination.Pdf -> put("type", "pdf")
            is PrinterDestination.SystemPrint -> put("type", "system")
            is PrinterDestination.Usb -> {
                put("type", "usb"); put("deviceName", d.deviceName)
                put("manufacturerName", d.manufacturerName ?: ""); put("productName", d.productName ?: "")
                put("vendorId", d.vendorId); put("productId", d.productId)
                put("language", d.language); put("thermalWidthDots", d.thermalWidthDots)
            }
            is PrinterDestination.Wifi -> {
                put("type", "wifi"); put("name", d.name); put("host", d.host); put("port", d.port)
                put("protocol", d.protocol); put("ippPath", d.ippPath); put("language", d.language)
            }
            is PrinterDestination.Bluetooth -> {
                put("type", "bt"); put("name", d.name); put("address", d.address); put("widthDots", d.widthDots)
            }
        }
    }

    internal fun fromJson(j: JSONObject): PrinterDestination = when (j.optString("type")) {
        "system" -> PrinterDestination.SystemPrint
        "usb" -> PrinterDestination.Usb(
            j.getString("deviceName"),
            j.optString("manufacturerName").ifEmpty { null },
            j.optString("productName").ifEmpty { null },
            j.getInt("vendorId"), j.getInt("productId"),
            j.optString("language", "AUTO"), j.optInt("thermalWidthDots", 576)
        )
        "wifi" -> PrinterDestination.Wifi(
            j.getString("name"), j.getString("host"), j.getInt("port"), j.getString("protocol"),
            j.optString("ippPath", "/ipp/print"), j.optString("language", "PCL")
        )
        "bt" -> PrinterDestination.Bluetooth(j.getString("name"), j.getString("address"), j.optInt("widthDots", 384))
        else -> PrinterDestination.Pdf
    }
}
