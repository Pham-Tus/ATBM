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
import vn.qlpt.config.DatabaseSeeder
import vn.qlpt.model.AuthResponse
import vn.qlpt.model.DashboardStatsDto
import vn.qlpt.model.InvoiceDto
import vn.qlpt.model.TenantDto
import vn.qlpt.model.TenantPortalDto
import vn.qlpt.model.UserDto
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

/** Hóa đơn thuộc về khách tại thời điểm lập, và hồ sơ khách được giữ lại sau khi trả phòng. */
class FormerTenantTest {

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

    private suspend fun ApplicationTestBuilder.portalInvoices(token: String): List<InvoiceDto> =
        call(HttpMethod.Get, "/me/portal", token).read<TenantPortalDto>().myInvoices

    private suspend fun ApplicationTestBuilder.addTenant(token: String, roomId: Long, name: String, phone: String): HttpResponse =
        call(
            HttpMethod.Post, "/admin/tenants", token,
            """{"fullName":"$name","phone":"$phone","idCard":"001200000001","roomId":$roomId,"startDate":"22/12/2026","deposit":1000000}"""
        )

    private fun execute(sql: String) = Database.tx { c -> c.createStatement().use { it.executeUpdate(sql) } }

    @Test
    fun `new tenant never sees invoices of the previous tenant and old invoices keep the old name`() = testApplication {
        TestDbSupport.configureApp(this)
        val admin = activate("admin", "AdminSecure2026")
        val binh = activate("binh", "BinhSecure2026")
        assertEquals(listOf("11/2026"), portalInvoices(binh).map { it.monthYear })

        assertEquals(HttpStatusCode.OK, call(HttpMethod.Post, "/admin/rooms/2/checkout", admin).status)

        val newcomer = call(
            HttpMethod.Post, "/auth/register",
            body = """{"username":"khachmoi","password":"KhachMoi2026","fullName":"Khách Mới","phone":"0977000111"}"""
        ).read<AuthResponse>()
        val linkBody = """{"fullName":"Khách Mới","phone":"0977000111","role":"USER","roomId":2,"isActive":true}"""
        assertEquals(HttpStatusCode.OK, call(HttpMethod.Put, "/admin/users/${newcomer.user.id}", admin, linkBody).status)
        assertTrue(portalInvoices(newcomer.accessToken).isEmpty(), "Chưa có hồ sơ khách thì không thấy hóa đơn cũ")

        // Phòng chưa có khách thì không lập được hóa đơn
        val invoiceBody = """{"roomId":2,"monthYear":"12/2026","newElectric":150,"newWater":25}"""
        assertEquals(HttpStatusCode.Conflict, call(HttpMethod.Post, "/admin/invoices", admin, invoiceBody).status)

        assertEquals(HttpStatusCode.Created, addTenant(admin, 2, "Khách Mới", "0977000111").status)
        assertTrue(portalInvoices(newcomer.accessToken).isEmpty())
        assertEquals(HttpStatusCode.Created, call(HttpMethod.Post, "/admin/invoices", admin, invoiceBody).status)
        assertEquals(listOf("12/2026"), portalInvoices(newcomer.accessToken).map { it.monthYear })

        val names = call(HttpMethod.Get, "/admin/invoices", admin).read<List<InvoiceDto>>()
            .filter { it.roomId == 2L }.associate { it.monthYear to it.tenantName }
        assertEquals(mapOf("11/2026" to "Trần Thị Bình", "12/2026" to "Khách Mới"), names)
    }

    @Test
    fun `later roommate sees only own invoices and linked account without profile sees current tenants invoices`() = testApplication {
        TestDbSupport.configureApp(this)
        val admin = activate("admin", "AdminSecure2026")
        suspend fun account(username: String, phone: String): String {
            val auth = call(
                HttpMethod.Post, "/auth/register",
                body = """{"username":"$username","password":"Roommate2026","fullName":"$username","phone":"$phone"}"""
            ).read<AuthResponse>()
            call(
                HttpMethod.Put, "/admin/users/${auth.user.id}", admin,
                """{"fullName":"$username","phone":"$phone","role":"USER","roomId":1,"isActive":true}"""
            )
            return auth.accessToken
        }
        addTenant(admin, 1, "Ở Ghép", "0977000222")
        assertTrue(portalInvoices(account("oghep", "0977000222")).isEmpty())
        assertEquals(listOf("11/2026"), portalInvoices(account("nguoinha", "0977000333")).map { it.monthYear })
    }

    @Test
    fun `checkout keeps tenant record and room cannot be deleted within three months`() = testApplication {
        TestDbSupport.configureApp(this)
        val admin = activate("admin", "AdminSecure2026")
        assertEquals(HttpStatusCode.Conflict, call(HttpMethod.Delete, "/admin/rooms/2", admin).status)

        assertEquals(HttpStatusCode.OK, call(HttpMethod.Post, "/admin/rooms/2/checkout", admin).status)
        assertEquals(HttpStatusCode.NoContent, call(HttpMethod.Delete, "/admin/tenants/3", admin).status)
        assertEquals(HttpStatusCode.NotFound, call(HttpMethod.Delete, "/admin/tenants/3", admin).status)

        assertEquals(listOf("Nguyễn Văn An"), call(HttpMethod.Get, "/admin/tenants", admin).read<List<TenantDto>>().map { it.fullName })
        val former = call(HttpMethod.Get, "/admin/tenants/former", admin).read<List<TenantDto>>()
        assertEquals(setOf("Trần Thị Bình", "Lê Hoàng Nam"), former.map { it.fullName }.toSet())
        former.forEach { assertNotNull(it.endedDate); assertTrue(it.idCard.startsWith("****")) }
        assertEquals(2_500_000L, former.first { it.fullName == "Trần Thị Bình" }.deposit)

        val stats = call(HttpMethod.Get, "/admin/dashboard", admin).read<DashboardStatsDto>()
        assertEquals(1, stats.totalTenants)
        assertEquals(1, stats.occupiedRooms)
        assertEquals(2_500_000L, stats.totalDeposit)
        assertEquals(null, call(HttpMethod.Get, "/admin/users", admin).read<List<UserDto>>().first { it.username == "binh" }.roomId)

        assertEquals(HttpStatusCode.Conflict, call(HttpMethod.Delete, "/admin/rooms/2", admin).status)
        execute("UPDATE tenants SET ended_at = TIMESTAMP WITH TIME ZONE '2026-01-01 00:00:00+07' WHERE id = 2")
        assertEquals(HttpStatusCode.NoContent, call(HttpMethod.Delete, "/admin/rooms/2", admin).status)
    }

    @Test
    fun `legacy invoices are linked by audit name or start date and otherwise stay hidden`() = testApplication {
        TestDbSupport.configureApp(this)
        val admin = activate("admin", "AdminSecure2026")
        // Giả lập dữ liệu cũ: chưa có liên kết, khách phòng 102 vào ở sau ngày lập hóa đơn
        execute("DELETE FROM invoice_tenants")
        execute("UPDATE tenants SET start_date = '22/12/2026' WHERE id = 2")
        execute("""INSERT INTO audit_logs(action, entity, entity_id, new_value) VALUES ('INVOICE_CREATE', 'invoice', 3, '{"tenantName":"Người Cũ"}')""")
        repeat(2) { DatabaseSeeder.initAndSeed() }

        val names = call(HttpMethod.Get, "/admin/invoices", admin).read<List<InvoiceDto>>().associate { it.id to it.tenantName }
        assertEquals(mapOf(1L to "Nguyễn Văn An", 2L to "Khách thuê cũ", 3L to "Người Cũ"), names)
        assertTrue(portalInvoices(activate("binh", "BinhSecure2026")).isEmpty())
        assertEquals(1, portalInvoices(activate("an", "AnSecure2026")).size)
    }
}
