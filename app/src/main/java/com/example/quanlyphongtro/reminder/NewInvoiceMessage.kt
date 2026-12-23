package com.example.quanlyphongtro.reminder

import com.example.quanlyphongtro.model.Invoice
import com.example.quanlyphongtro.util.CurrencyUtils

/** Nội dung báo hóa đơn chủ trọ vừa xuất, dùng chung cho dải thông báo trong app và thông báo của điện thoại. */
data class NewInvoiceMessage(val title: String, val body: String) {

    companion object {
        fun build(invoices: List<Invoice>): NewInvoiceMessage? {
            if (invoices.isEmpty()) return null
            return NewInvoiceMessage(
                title = if (invoices.size == 1) "Bạn có hóa đơn tiền phòng mới" else "Bạn có ${invoices.size} hóa đơn tiền phòng mới",
                body = invoices.joinToString("\n") { invoice ->
                    "${invoice.roomName}, kỳ ${invoice.monthYear}: ${CurrencyUtils.formatVnd(invoice.totalAmount)}" +
                        invoice.dueDate?.let { ", hạn $it" }.orEmpty()
                }
            )
        }
    }
}
