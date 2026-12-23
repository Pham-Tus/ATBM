package com.example.quanlyphongtro

import com.example.quanlyphongtro.model.Invoice
import com.example.quanlyphongtro.reminder.OverdueMessage
import com.example.quanlyphongtro.remote.ApiClient
import com.example.quanlyphongtro.remote.InvoiceDto
import com.example.quanlyphongtro.remote.TenantDto
import com.example.quanlyphongtro.remote.toDomain
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class OverdueMessageTest {

    private fun invoice(id: Long, overdueDays: Int, isPaid: Boolean = false): Invoice = InvoiceDto(
        id = id, roomName = "Phòng 10$id", monthYear = "12/2026", totalAmount = 1_000_000L,
        isPaid = isPaid, dueDate = "05/12/2026", overdueDays = overdueDays
    ).toDomain()

    @Test
    fun noMessageWhenNothingIsOverdue() {
        val invoices = listOf(invoice(1, 0), invoice(2, 4, isPaid = true))
        assertNull(OverdueMessage.forLandlord(invoices))
        assertNull(OverdueMessage.forTenant(emptyList()))
    }

    @Test
    fun landlordMessageCountsAndListsLongestOverdueFirst() {
        val message = OverdueMessage.forLandlord(listOf(invoice(1, 1), invoice(2, 0), invoice(3, 9), invoice(4, 5), invoice(5, 2)))!!
        assertTrue(message.title, message.title.startsWith("4 hóa đơn quá hạn"))
        val lines = message.body.lines()
        assertEquals("Phòng 103, kỳ 12/2026: hạn 05/12/2026, quá 9 ngày", lines[0])
        assertEquals("và 1 hóa đơn khác", lines[3])
    }

    @Test
    fun responsesFromOldServerOrCacheWithoutDueFieldsAreNotOverdue() {
        val old = ApiClient.gson.fromJson("""{"id":1,"roomName":"Phòng 101","isPaid":false}""", InvoiceDto::class.java).toDomain()
        assertNull(old.dueDate)
        assertFalse(old.isOverdue)
        assertNull(ApiClient.gson.fromJson("""{"id":1}""", TenantDto::class.java).toDomain().paymentDueDay)
    }
}
