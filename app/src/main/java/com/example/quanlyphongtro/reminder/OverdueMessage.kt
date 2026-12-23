package com.example.quanlyphongtro.reminder

import com.example.quanlyphongtro.model.Invoice
import com.example.quanlyphongtro.util.CurrencyUtils

/** Nội dung báo quá hạn đóng tiền phòng, dùng chung cho dải cảnh báo trong app và thông báo của điện thoại. */
data class OverdueMessage(val title: String, val body: String) {

    companion object {
        private const val MAX_LINES = 3

        fun forLandlord(invoices: List<Invoice>): OverdueMessage? = build(invoices) { count, total ->
            "$count hóa đơn quá hạn đóng tiền phòng, tổng $total"
        }

        fun forTenant(invoices: List<Invoice>): OverdueMessage? = build(invoices) { _, total ->
            "Bạn đã quá hạn đóng tiền phòng, tổng $total"
        }

        private fun build(invoices: List<Invoice>, title: (count: Int, total: String) -> String): OverdueMessage? {
            val overdue = invoices.filter { it.isOverdue }.sortedByDescending { it.overdueDays }
            if (overdue.isEmpty()) return null
            val lines = overdue.take(MAX_LINES).map {
                "${it.roomName}, kỳ ${it.monthYear}: hạn ${it.dueDate}, quá ${it.overdueDays} ngày"
            }
            val more = overdue.size - lines.size
            return OverdueMessage(
                title = title(overdue.size, CurrencyUtils.formatVnd(overdue.sumOf { it.totalAmount })),
                body = (lines + listOfNotNull("và $more hóa đơn khác".takeIf { more > 0 })).joinToString("\n")
            )
        }
    }
}
