package com.example.quanlyphongtro

import com.example.quanlyphongtro.model.Invoice
import com.example.quanlyphongtro.reminder.InvoiceNotifier
import com.example.quanlyphongtro.reminder.NewInvoiceMessage
import com.example.quanlyphongtro.util.QrCode
import com.example.quanlyphongtro.util.VietnamBanks
import com.google.zxing.qrcode.decoder.Decoder
import com.google.zxing.common.BitMatrix
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class InvoiceExportTest {

    private fun invoice(id: Long, issuedAt: String?, isPaid: Boolean = false) = Invoice(
        id = id, roomId = 1, roomName = "Phòng 101", monthYear = "12/2026", roomPrice = 2_500_000,
        oldElectric = 0, newElectric = 10, electricRate = 3500, oldWater = 0, newWater = 1, waterRate = 15000,
        serviceFee = 100_000, electricCost = 35_000, waterCost = 15_000, totalAmount = 2_650_000,
        isPaid = isPaid, createdDate = "23/12/2026", dueDate = "05/01/2027", issuedAt = issuedAt
    )

    @Test
    fun `tenant is told once per issue and never about drafts or paid invoices`() {
        val issued = invoice(1, "2026-12-23T08:00:00+07:00")
        val all = listOf(issued, invoice(2, null), invoice(3, "2026-12-23T08:00:00+07:00", isPaid = true))
        assertEquals(listOf(issued), InvoiceNotifier.pending(all, emptySet()))

        val handled = setOf(InvoiceNotifier.issueKey(issued))
        assertTrue(InvoiceNotifier.pending(all, handled).isEmpty())
        val resent = issued.copy(issuedAt = "2026-12-23T09:00:00+07:00")
        assertEquals(listOf(resent), InvoiceNotifier.pending(listOf(resent), handled))
    }

    @Test
    fun `message states room, period, amount and due date`() {
        assertNull(NewInvoiceMessage.build(emptyList()))
        val message = NewInvoiceMessage.build(listOf(invoice(1, "2026-12-23T08:05:09+07:00")))!!
        assertEquals("Phòng 101, kỳ 12/2026: 2.650.000 đ, hạn 05/01/2027", message.body)
        assertEquals("23/12/2026 08:05", invoice(1, "2026-12-23T08:05:09+07:00").issuedDisplay)
    }

    @Test
    fun `qr image decodes back to the payment string`() {
        val payload = "00020101021238570010A00000072701270006970403011300110123456780208QRIBFTTA530370454061800005802VN62260822HD12 T122026 Phong 1016304ABCD"
        val image = QrCode.encode(payload, 1) // kích thước nhỏ nhất: mỗi ô một điểm ảnh, viền trắng 2 ô
        val modules = BitMatrix(image.width - 4)
        for (y in 0 until modules.height) for (x in 0 until modules.width) if (image.get(x + 2, y + 2)) modules.set(x, y)
        assertEquals(payload, Decoder().decode(modules).text)
    }

    @Test
    fun `bank list has unique six digit codes`() {
        assertTrue(VietnamBanks.all.all { Regex("\\d{6}").matches(it.bin) })
        assertEquals(VietnamBanks.all.size, VietnamBanks.all.map { it.bin }.toSet().size)
        assertEquals("Vietcombank", VietnamBanks.nameOf("970436"))
    }
}
