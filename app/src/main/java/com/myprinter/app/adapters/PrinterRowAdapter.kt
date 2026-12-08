package com.myprinter.app.adapters

import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.ImageView
import android.widget.TextView
import androidx.recyclerview.widget.RecyclerView
import com.myprinter.app.R

data class PrinterRow(
    val key: String,
    val title: String,
    val subtitle: String,
    val status: String,
    val iconRes: Int,
    val payload: Any
)

/** Simple list of printers (re-uses item_usb_device.xml). */
class PrinterRowAdapter(private val onClick: (PrinterRow) -> Unit) :
    RecyclerView.Adapter<PrinterRowAdapter.VH>() {

    private val rows = mutableListOf<PrinterRow>()

    fun submit(newRows: List<PrinterRow>) {
        rows.clear(); rows.addAll(newRows); notifyDataSetChanged()
    }

    fun addOrReplace(row: PrinterRow) {
        val i = rows.indexOfFirst { it.key == row.key }
        if (i >= 0) { rows[i] = row; notifyItemChanged(i) } else { rows.add(row); notifyItemInserted(rows.size - 1) }
    }

    val isEmpty get() = rows.isEmpty()

    class VH(v: View) : RecyclerView.ViewHolder(v) {
        val icon: ImageView = v.findViewById(R.id.ivIcon)
        val name: TextView = v.findViewById(R.id.tvName)
        val details: TextView = v.findViewById(R.id.tvDetails)
        val status: TextView = v.findViewById(R.id.tvStatus)
    }

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int) =
        VH(LayoutInflater.from(parent.context).inflate(R.layout.item_usb_device, parent, false))

    override fun onBindViewHolder(h: VH, position: Int) {
        val r = rows[position]
        h.icon.setImageResource(r.iconRes)
        h.name.text = r.title
        h.details.text = r.subtitle
        h.status.text = r.status
        h.itemView.setOnClickListener { onClick(r) }
    }

    override fun getItemCount() = rows.size
}
