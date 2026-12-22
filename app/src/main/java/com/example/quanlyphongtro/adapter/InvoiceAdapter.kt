package com.example.quanlyphongtro.adapter

import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.LinearLayout
import android.widget.TextView
import androidx.core.content.ContextCompat
import androidx.recyclerview.widget.RecyclerView
import com.example.quanlyphongtro.R
import com.example.quanlyphongtro.model.Invoice
import com.example.quanlyphongtro.util.CurrencyUtils
import com.google.android.material.button.MaterialButton

class InvoiceAdapter(
    private var invoices: List<Invoice>,
    private val readOnly: Boolean = false,
    private val onTogglePaid: (Invoice) -> Unit = {},
    private val onPublishDraft: (Invoice) -> Unit = {},
    private val onPayTenant: (Invoice) -> Unit = {},
    private val onEdit: (Invoice) -> Unit = {},
    private val onDelete: (Invoice) -> Unit = {}
) : RecyclerView.Adapter<InvoiceAdapter.InvoiceViewHolder>() {

    fun submitList(newList: List<Invoice>) {
        invoices = newList
        notifyDataSetChanged()
    }

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): InvoiceViewHolder {
        val view = LayoutInflater.from(parent.context).inflate(R.layout.item_invoice, parent, false)
        return InvoiceViewHolder(view)
    }

    override fun onBindViewHolder(holder: InvoiceViewHolder, position: Int) {
        holder.bind(invoices[position])
    }

    override fun getItemCount(): Int = invoices.size

    inner class InvoiceViewHolder(itemView: View) : RecyclerView.ViewHolder(itemView) {
        private val tvTitle: TextView = itemView.findViewById(R.id.tvInvoiceTitle)
        private val tvStatus: TextView = itemView.findViewById(R.id.tvInvoiceStatus)
        private val tvTenant: TextView = itemView.findViewById(R.id.tvInvoiceTenant)
        private val tvBreakdown: TextView = itemView.findViewById(R.id.tvInvoiceBreakdown)
        private val tvTotal: TextView = itemView.findViewById(R.id.tvInvoiceTotal)
        private val layoutActions: LinearLayout = itemView.findViewById(R.id.layoutInvoiceActions)
        private val btnTogglePaid: MaterialButton = itemView.findViewById(R.id.btnInvoiceTogglePaid)
        private val btnEdit: MaterialButton = itemView.findViewById(R.id.btnInvoiceEdit)
        private val btnDelete: MaterialButton = itemView.findViewById(R.id.btnInvoiceDelete)

        fun bind(invoice: Invoice) {
            val context = itemView.context
            tvTitle.text = "${invoice.roomName} - Kỳ ${invoice.monthYear}"
            tvTenant.text = "Khách: ${invoice.tenantName} • Ngày lập: ${invoice.createdDate}"

            val breakdown = buildString {
                append("• Tiền phòng: ${CurrencyUtils.formatVnd(invoice.roomPrice)}\n")
                append("• Điện (${invoice.oldElectric} → ${invoice.newElectric} = ${invoice.electricUsage} kWh): ${CurrencyUtils.formatVnd(invoice.electricCost)}\n")
                append("• Nước (${invoice.oldWater} → ${invoice.newWater} = ${invoice.waterUsage} m³): ${CurrencyUtils.formatVnd(invoice.waterCost)}\n")
                append("• Phí dịch vụ (Wifi/Rác/Xe): ${CurrencyUtils.formatVnd(invoice.serviceFee)}")
            }
            tvBreakdown.text = breakdown
            tvTotal.text = CurrencyUtils.formatVnd(invoice.totalAmount)

            if (invoice.isDraft) {
                tvStatus.text = "Bản nháp"
                tvStatus.setBackgroundResource(R.drawable.bg_badge_occupied)
                tvStatus.setTextColor(ContextCompat.getColor(context, R.color.status_occupied_text))
                btnTogglePaid.text = "Chốt & Phát hành"
                btnTogglePaid.isEnabled = true
                btnTogglePaid.setTextColor(ContextCompat.getColor(context, R.color.primary))
            } else if (invoice.isPaid) {
                tvStatus.text = if (readOnly) "Đã thanh toán" else "Đã thu"
                tvStatus.setBackgroundResource(R.drawable.bg_badge_available)
                tvStatus.setTextColor(ContextCompat.getColor(context, R.color.status_available_text))
                btnTogglePaid.text = "Hủy xác nhận"
                // Thanh toán qua cổng thanh toán (webhook) không thể hủy thủ công
                btnTogglePaid.isEnabled = invoice.paymentMethod != Invoice.PAYMENT_GATEWAY
                btnTogglePaid.setTextColor(ContextCompat.getColor(context, R.color.text_secondary))
            } else {
                tvStatus.text = if (readOnly) "Chưa thanh toán" else "Chưa thu"
                tvStatus.setBackgroundResource(R.drawable.bg_badge_unpaid)
                tvStatus.setTextColor(ContextCompat.getColor(context, R.color.status_unpaid_text))
                btnTogglePaid.text = "Xác nhận đã thu"
                btnTogglePaid.isEnabled = true
                btnTogglePaid.setTextColor(ContextCompat.getColor(context, R.color.status_available_text))
            }

            if (readOnly) {
                if (!invoice.isPaid && !invoice.isDraft) {
                    layoutActions.visibility = View.VISIBLE
                    btnTogglePaid.text = "Thanh toán / Chuyển khoản"
                    btnTogglePaid.isEnabled = true
                    btnTogglePaid.setTextColor(ContextCompat.getColor(context, R.color.primary))
                    btnTogglePaid.setOnClickListener { onPayTenant(invoice) }
                    btnEdit.visibility = View.GONE
                    btnDelete.visibility = View.GONE
                } else {
                    layoutActions.visibility = View.GONE
                }
                itemView.setOnClickListener(null)
            } else {
                layoutActions.visibility = View.VISIBLE
                btnTogglePaid.setOnClickListener {
                    if (invoice.isDraft) onPublishDraft(invoice) else onTogglePaid(invoice)
                }
                btnEdit.setOnClickListener { onEdit(invoice) }
                btnDelete.setOnClickListener { onDelete(invoice) }
                // [YC 3] Hóa đơn đã thanh toán là bất biến: không sửa, không xóa
                btnEdit.visibility = if (invoice.isPaid) View.GONE else View.VISIBLE
                btnDelete.visibility = if (invoice.isPaid) View.GONE else View.VISIBLE
                itemView.setOnClickListener {
                    if (invoice.isDraft) onPublishDraft(invoice) else onEdit(invoice)
                }
            }
        }
    }
}
