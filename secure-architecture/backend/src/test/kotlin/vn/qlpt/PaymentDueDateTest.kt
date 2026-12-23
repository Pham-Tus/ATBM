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
import vn.qlpt.config.Database
import vn.qlpt.invoice.nextDueDate
import vn.qlpt.invoice.overdueDays
import vn.qlpt.invoice.toDisplayDate
import vn.qlpt.invoice.todayInVietnam
import vn.qlpt.model.AuthResponse
import vn.qlpt.model.InvoiceDto
import vn.qlpt.model.TenantDto
import vn.qlpt.model.TenantPortalDto
import java.time.LocalDate
import kotlin.test.Test
import kotlin.test.assertEquals

/** Hạn đóng tiền phòng: lưu theo khách, chốt vào hóa đơn khi lập, quá hạn thì cả chủ trọ và khách đều thấy. */
class PaymentDueDateTest {

    private val json = Json { ignoreUnknownKeys = true }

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

    private fun tenantBody(name: String, phone: String, roomId: Long, dueDay: Int?) =
        """{"fullName":"$name","phone":"$phone","idCard":"036198004567","roomId":$roomId,"startDate":"15/09/2026","deposit":2500000""" +
            (dueDay?.let { ""","paymentDueDay":$it""" } ?: "") + "}"

    private suspend fun ApplicationTestBuilder.setBinhDueDay(admin: String, dueDay: Int?): HttpResponse =
        call(HttpMethod.Put, "/admin/tenants/2", admin, tenantBody("Trần Thị Bình", "0912345678", 2, dueDay))

    private suspend fun ApplicationTestBuilder.createInvoice(admin: String, monthYear: String = "12/2026"): InvoiceDto {
        val res = call(HttpMethod.Post, "/admin/invoices", admin, """{"roomId":2,"monthYear":"$monthYear","newElectric":150,"newWater":25}""")
        assertEquals(HttpStatusCode.Created, res.status)
        return res.read()
    }

    private suspend fun ApplicationTestBuilder.adminInvoice(admin: String, id: Long): InvoiceDto =
        call(HttpMethod.Get, "/admin/invoices", admin).read<List<InvoiceDto>>().first { it.id == id }

    private fun execute(sql: String) = Database.tx { c -> c.createStatement().use { it.executeUpdate(sql) } }

    @Test
    fun `due date is the next agreed day and overdue starts the day after`() {
        fun d(s: String) = LocalDate.parse(s)
        assertEquals(d("2026-12-05"), nextDueDate(5, d("2026-12-01")))
        assertEquals(d("2026-12-05"), nextDueDate(5, d("2026-12-05")))
        assertEquals(d("2027-01-05"), nextDueDate(5, d("2026-12-06")))
        assertEquals(d("2027-02-28"), nextDueDate(31, d("2027-02-10")))
        assertEquals(d("2027-02-28"), nextDueDate(30, d("2027-01-31")))
        assertEquals(d("2027-03-31"), nextDueDate(31, d("2027-03-01")))

        assertEquals(0, overdueDays(d("2026-12-05"), isPaid = false, today = d("2026-12-05")))
        assertEquals(1, overdueDays(d("2026-12-05"), isPaid = false, today = d("2026-12-06")))
        assertEquals(0, overdueDays(d("2026-12-05"), isPaid = true, today = d("2026-12-20")))
        assertEquals(0, overdueDays(null, isPaid = false, today = d("2026-12-20")))
    }

    @Test
    fun `agreed day is validated, stored and kept when an update omits it`() = testApplication {
        TestDbSupport.configureApp(this)
        val admin = activate("admin", "AdminSecure2026")
        listOf(0, 32, -1).forEach {
            assertEquals(HttpStatusCode.BadRequest, call(HttpMethod.Post, "/admin/tenants", admin, tenantBody("Khách Mới", "0977000111", 3, it)).status)
        }
        val created = call(HttpMethod.Post, "/admin/tenants", admin, tenantBody("Khách Mới", "0977000111", 3, 10))
        assertEquals(HttpStatusCode.Created, created.status)
        assertEquals(10, created.read<TenantDto>().paymentDueDay)

        assertEquals(15, setBinhDueDay(admin, 15).read<TenantDto>().paymentDueDay)
        assertEquals(15, setBinhDueDay(admin, null).read<TenantDto>().paymentDueDay)
        assertEquals(15, call(HttpMethod.Get, "/admin/tenants/2", admin).read<TenantDto>().paymentDueDay)
        val listed = call(HttpMethod.Get, "/admin/tenants", admin).read<List<TenantDto>>().associate { it.fullName to it.paymentDueDay }
        assertEquals(mapOf("Nguyễn Văn An" to null, "Trần Thị Bình" to 15, "Khách Mới" to 10, "Lê Hoàng Nam" to null), listed)
        assertEquals(15, call(HttpMethod.Get, "/me/portal", activate("binh", "BinhSecure2026")).read<TenantPortalDto>().myTenantProfile?.paymentDueDay)
    }

    @Test
    fun `overdue unpaid invoice is flagged for landlord and tenant until it is paid`() = testApplication {
        TestDbSupport.configureApp(this)
        val admin = activate("admin", "AdminSecure2026")
        val binh = activate("binh", "BinhSecure2026")
        val today = todayInVietnam()
        assertEquals(HttpStatusCode.OK, setBinhDueDay(admin, 5).status)

        val invoice = createInvoice(admin)
        assertEquals(nextDueDate(5, today).toDisplayDate(), invoice.dueDate)
        assertEquals(0, invoice.overdueDays)

        // Đổi thỏa thuận sau khi lập không làm đổi hạn của hóa đơn đã lập
        setBinhDueDay(admin, 20)
        assertEquals(invoice.dueDate, adminInvoice(admin, invoice.id).dueDate)

        execute("UPDATE invoices SET due_date = DATE '${today.minusDays(3)}' WHERE id = ${invoice.id}")
        suspend fun portalInvoice() =
            call(HttpMethod.Get, "/me/portal", binh).read<TenantPortalDto>().myInvoices.first { it.id == invoice.id }
        assertEquals(3, adminInvoice(admin, invoice.id).overdueDays)
        assertEquals(3, portalInvoice().overdueDays)
        assertEquals(today.minusDays(3).toDisplayDate(), portalInvoice().dueDate)

        val paid = call(HttpMethod.Post, "/admin/invoices/${invoice.id}/manual-payment", admin, """{"reason":"Đã nhận tiền mặt"}""")
        assertEquals(0, paid.read<InvoiceDto>().overdueDays)
        assertEquals(0, adminInvoice(admin, invoice.id).overdueDays)
        assertEquals(0, portalInvoice().overdueDays)
    }

    @Test
    fun `invoice has no due date without agreement and uses the earliest one of roommates`() = testApplication {
        TestDbSupport.configureApp(this)
        val admin = activate("admin", "AdminSecure2026")
        val withoutAgreement = createInvoice(admin)
        assertEquals(null, withoutAgreement.dueDate)
        assertEquals(0, withoutAgreement.overdueDays)

        val today = todayInVietnam()
        val soon = today.plusDays(1)
        val later = today.plusDays(2)
        setBinhDueDay(admin, later.dayOfMonth)
        call(HttpMethod.Post, "/admin/tenants", admin, tenantBody("Ở Ghép", "0977000222", 2, soon.dayOfMonth))
        assertEquals(soon.toDisplayDate(), createInvoice(admin, "01/2027").dueDate)
    }
}
