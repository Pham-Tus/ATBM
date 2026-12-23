package vn.qlpt

import io.ktor.client.request.header
import io.ktor.client.request.request
import io.ktor.client.request.setBody
import io.ktor.client.statement.HttpResponse
import io.ktor.client.statement.bodyAsText
import io.ktor.http.ContentType
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpMethod
import io.ktor.http.HttpStatusCode
import io.ktor.http.contentType
import io.ktor.server.testing.ApplicationTestBuilder
import io.ktor.server.testing.testApplication
import kotlinx.serialization.json.Json
import vn.qlpt.invoice.crc16
import vn.qlpt.invoice.transferNote
import vn.qlpt.invoice.vietQrPayload
import vn.qlpt.model.AuthResponse
import vn.qlpt.model.BankAccountDto
import vn.qlpt.model.InvoiceDto
import vn.qlpt.model.IssueInvoiceResponse
import vn.qlpt.model.TenantPortalDto
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** Xuất hóa đơn kèm mã QR chuyển khoản và báo cho khách thuê. */
class InvoiceIssueTest {

    private val json = Json { ignoreUnknownKeys = true }
    private val bankBody = """{"bankBin":"970436","accountNumber":"0011 0012 34567","accountName":"NGUYEN VAN CHU"}"""

    private suspend fun ApplicationTestBuilder.call(
        method: HttpMethod, path: String, token: String? = null, body: String? = null
    ): HttpResponse = client.request(path) {
        this.method = method
        token?.let { header(HttpHeaders.Authorization, "Bearer $it") }
        body?.let { contentType(ContentType.Application.Json); setBody(it) }
    }

    private suspend inline fun <reified T> HttpResponse.read(): T = json.decodeFromString(bodyAsText())

    private suspend fun ApplicationTestBuilder.activate(username: String, newPassword: String): String {
        val auth = call(HttpMethod.Post, "/auth/login", body = """{"identifier":"$username","password":"123456"}""").read<AuthResponse>()
        val changed = call(
            HttpMethod.Post, "/auth/change-password", auth.accessToken,
            """{"oldPassword":"123456","newPassword":"$newPassword","refreshToken":"${auth.refreshToken}"}"""
        )
        assertEquals(HttpStatusCode.OK, changed.status)
        return auth.accessToken
    }

    private suspend fun ApplicationTestBuilder.createInvoice(admin: String): InvoiceDto =
        call(HttpMethod.Post, "/admin/invoices", admin, """{"roomId":2,"monthYear":"12/2026","newElectric":150,"newWater":25}""").read()

    private suspend fun ApplicationTestBuilder.issue(token: String, id: Long): HttpResponse =
        call(HttpMethod.Post, "/admin/invoices/$id/issue", token)

    private suspend fun ApplicationTestBuilder.portalInvoice(token: String, id: Long): InvoiceDto? =
        call(HttpMethod.Get, "/me/portal", token).read<TenantPortalDto>().myInvoices.firstOrNull { it.id == id }

    @Test
    fun `vietqr payload follows the napas layout and checksum`() {
        assertEquals(0x29B1, crc16("123456789")) // giá trị kiểm tra chuẩn của CRC-16/CCITT-FALSE
        // Ví dụ trong tài liệu VietQR của NAPAS
        val sample = "00020101021238570010A00000072701270006970403011300110123456780208QRIBFTTA530370454061800005802VN62340107NPS68690819thanh toan don hang6304"
        assertEquals(0x2E2E, crc16(sample))

        val payload = vietQrPayload("970403", "0011012345678", 180000, "HD12 T122026 Phong 101")
        assertEquals(
            "00020101021238570010A00000072701270006970403011300110123456780208QRIBFTTA530370454061800005802VN62260822HD12 T122026 Phong 1016304",
            payload.dropLast(4)
        )
        assertEquals("%04X".format(crc16(payload.dropLast(4))), payload.takeLast(4))
    }

    @Test
    fun `transfer note is plain ascii and keeps the invoice id`() {
        assertEquals("HD12 T122026 Phong 101", transferNote(12, "12/2026", "Phòng 101"))
        assertEquals("HD7 T012027 Day D", transferNote(7, "01/2027", "Dãy Đ!"))
        val long = transferNote(123456, "12/2026", "Phòng tầng thượng số 5")
        assertTrue(long.length <= 25 && long.startsWith("HD123456 T122026"))
    }

    @Test
    fun `bank account is admin only, validated and survives a rate update`() = testApplication {
        TestDbSupport.configureApp(this)
        val admin = activate("admin", "AdminSecure2026")
        val binh = activate("binh", "BinhSecure2026")
        val path = "/admin/settings/bank-account"
        assertEquals(BankAccountDto("", "", ""), call(HttpMethod.Get, path, admin).read())
        assertFalse(call(HttpMethod.Get, path, binh).status == HttpStatusCode.OK)
        assertFalse(call(HttpMethod.Put, path, binh, bankBody).status == HttpStatusCode.OK)

        listOf(
            """{"bankBin":"","accountNumber":"00110012345","accountName":"A B"}""",
            """{"bankBin":"970436","accountNumber":"123","accountName":"A B"}""",
            """{"bankBin":"970436","accountNumber":"0011-0012345","accountName":"A B"}""",
            """{"bankBin":"970436","accountNumber":"00110012345","accountName":" "}"""
        ).forEach { assertEquals(HttpStatusCode.BadRequest, call(HttpMethod.Put, path, admin, it).status) }

        val saved = BankAccountDto("970436", "0011001234567", "NGUYEN VAN CHU")
        assertEquals(saved, call(HttpMethod.Put, path, admin, bankBody).read())
        val rates = """{"electricRate":4000,"waterRate":15000,"serviceFee":100000,"landlordPhone":"0909888999"}"""
        assertEquals(HttpStatusCode.OK, call(HttpMethod.Put, "/admin/settings", admin, rates).status)
        assertEquals(saved, call(HttpMethod.Get, path, admin).read())
        assertFalse("0011001234567" in call(HttpMethod.Get, "/settings/public", binh).bodyAsText())
    }

    @Test
    fun `issued invoice reaches its tenant with a qr until it is edited or paid`() = testApplication {
        TestDbSupport.configureApp(this)
        val admin = activate("admin", "AdminSecure2026")
        val binh = activate("binh", "BinhSecure2026")
        val an = activate("an", "AnSecure20261")
        val invoice = createInvoice(admin)

        val withoutBank = issue(admin, invoice.id)
        assertEquals(HttpStatusCode.Conflict, withoutBank.status)
        assertTrue("BANK_ACCOUNT_REQUIRED" in withoutBank.bodyAsText())
        call(HttpMethod.Put, "/admin/settings/bank-account", admin, bankBody)

        // Chưa xuất thì khách chưa có mã QR, kể cả khi đã cấu hình tài khoản
        assertNull(portalInvoice(binh, invoice.id)!!.issuedAt)
        assertNull(portalInvoice(binh, invoice.id)!!.payment)
        assertFalse(issue(binh, invoice.id).status == HttpStatusCode.OK)

        val issued = issue(admin, invoice.id).read<IssueInvoiceResponse>()
        assertEquals(listOf("Trần Thị Bình"), issued.notified)
        assertEquals(emptyList(), issued.notNotified)
        val seen = portalInvoice(binh, invoice.id)!!
        assertNotNull(seen.issuedAt)
        assertEquals("0011001234567", seen.payment?.accountNumber)
        assertTrue("54%02d%d".format(invoice.totalAmount.toString().length, invoice.totalAmount) in seen.payment!!.qrPayload)
        assertNull(portalInvoice(an, invoice.id))

        // Sửa chỉ số làm hóa đơn đã gửi không còn đúng: phải xuất lại
        val edited = call(
            HttpMethod.Patch, "/admin/invoices/${invoice.id}/readings", admin,
            """{"newElectric":160,"newWater":25,"reason":"Ghi nhầm công tơ"}"""
        )
        assertEquals(HttpStatusCode.OK, edited.status)
        assertNull(portalInvoice(binh, invoice.id)!!.issuedAt)
        assertEquals(HttpStatusCode.OK, issue(admin, invoice.id).status)

        call(HttpMethod.Post, "/admin/invoices/${invoice.id}/manual-payment", admin, """{"reason":"Đã nhận tiền mặt"}""")
        val paid = portalInvoice(binh, invoice.id)!!
        assertNotNull(paid.issuedAt)
        assertNull(paid.payment)
        assertEquals(HttpStatusCode.Conflict, issue(admin, invoice.id).status)
    }

    @Test
    fun `landlord is told which roommates cannot receive the invoice`() = testApplication {
        TestDbSupport.configureApp(this)
        val admin = activate("admin", "AdminSecure2026")
        call(HttpMethod.Put, "/admin/settings/bank-account", admin, bankBody)
        call(
            HttpMethod.Post, "/admin/tenants", admin,
            """{"fullName":"Ở Ghép","phone":"0977000222","idCard":"036198004567","roomId":2,"startDate":"15/09/2026","deposit":0}"""
        )
        val issued = issue(admin, createInvoice(admin).id).read<IssueInvoiceResponse>()
        assertEquals(listOf("Trần Thị Bình"), issued.notified)
        assertEquals(listOf("Ở Ghép"), issued.notNotified)
    }
}
