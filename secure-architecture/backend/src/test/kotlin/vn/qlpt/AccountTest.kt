package vn.qlpt

import at.favre.lib.crypto.bcrypt.BCrypt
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
import vn.qlpt.model.TenantDto
import vn.qlpt.model.TenantPortalDto
import vn.qlpt.model.UserDto
import vn.qlpt.security.PasswordPolicy
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** Yêu cầu mật khẩu, mật khẩu tạo sẵn và việc tài khoản đi theo khách khi chuyển phòng / đổi SĐT. */
class AccountTest {

    private val json = Json { ignoreUnknownKeys = true }

    private suspend fun ApplicationTestBuilder.call(
        method: HttpMethod, path: String, token: String? = null, body: String? = null
    ): HttpResponse = client.request(path) {
        this.method = method
        token?.let { header(HttpHeaders.Authorization, "Bearer $it") }
        body?.let { contentType(ContentType.Application.Json); setBody(it) }
    }

    private suspend inline fun <reified T> HttpResponse.read(): T = json.decodeFromString(bodyAsText())

    private suspend fun ApplicationTestBuilder.login(username: String, password: String): HttpResponse =
        call(HttpMethod.Post, "/auth/login", body = """{"identifier":"$username","password":"$password"}""")

    private suspend fun ApplicationTestBuilder.activate(username: String, newPassword: String): String {
        val token = login(username, "123456").read<AuthResponse>().accessToken
        assertEquals(HttpStatusCode.OK, changePassword(token, "123456", newPassword).status)
        return token
    }

    private suspend fun ApplicationTestBuilder.changePassword(token: String, old: String, new: String): HttpResponse =
        call(HttpMethod.Post, "/auth/change-password", token, """{"oldPassword":"$old","newPassword":"$new"}""")

    private suspend fun ApplicationTestBuilder.register(username: String, password: String, phone: String): HttpResponse =
        call(
            HttpMethod.Post, "/auth/register",
            body = """{"username":"$username","password":"$password","fullName":"Khách Mới","phone":"$phone"}"""
        )

    private suspend fun ApplicationTestBuilder.updateTenant(admin: String, tenant: TenantDto, roomId: Long, phone: String) {
        val body = """{"fullName":"${tenant.fullName}","phone":"$phone","idCard":"${tenant.idCard}",
            "roomId":$roomId,"startDate":"${tenant.startDate}","deposit":${tenant.deposit}}"""
        assertEquals(HttpStatusCode.OK, call(HttpMethod.Put, "/admin/tenants/${tenant.id}", admin, body).status)
    }

    private suspend fun ApplicationTestBuilder.tenant(admin: String, name: String): TenantDto =
        call(HttpMethod.Get, "/admin/tenants", admin).read<List<TenantDto>>().first { it.fullName == name }

    private suspend fun ApplicationTestBuilder.user(admin: String, username: String): UserDto =
        call(HttpMethod.Get, "/admin/users", admin).read<List<UserDto>>().first { it.username == username }

    @Test
    fun `password limit counts bytes so accented passwords never crash the server`() = testApplication {
        TestDbSupport.configureApp(this)
        val longest = "1" + "ậ".repeat(23) + "ab" // 72 byte
        assertNull(PasswordPolicy.validate(longest))
        assertNotNull(PasswordPolicy.validate(longest + "c"))

        assertEquals(HttpStatusCode.Created, register("dai72", longest, "0977000001").status)
        assertEquals(HttpStatusCode.OK, login("dai72", longest).status)
        assertEquals(HttpStatusCode.BadRequest, register("dai73", longest + "c", "0977000002").status)
        assertEquals(HttpStatusCode.Unauthorized, login("dai72", longest + "c").status)
        val token = login("an", "123456").read<AuthResponse>().accessToken
        assertEquals(HttpStatusCode.BadRequest, changePassword(token, longest + "c", "AnSecure2026").status)
    }

    @Test
    fun `new password must differ from the current one`() = testApplication {
        TestDbSupport.configureApp(this)
        val token = activate("an", "AnSecure2026")
        assertEquals(HttpStatusCode.BadRequest, changePassword(token, "AnSecure2026", "AnSecure2026").status)
        assertEquals(HttpStatusCode.OK, changePassword(token, "AnSecure2026", "AnSecure2027").status)
    }

    @Test
    fun `linked account follows the tenant to a new room and a new phone number`() = testApplication {
        TestDbSupport.configureApp(this)
        val admin = activate("admin", "AdminSecure2026")
        val an = activate("an", "AnSecure2026")

        updateTenant(admin, tenant(admin, "Nguyễn Văn An"), roomId = 3, phone = "0933000111")

        val portal = call(HttpMethod.Get, "/me/portal", an).read<TenantPortalDto>()
        assertEquals("Phòng 103", portal.myRoom?.name)
        assertEquals("0933000111", portal.myTenantProfile?.phone)
        assertEquals(listOf("11/2026"), portal.myInvoices.map { it.monthYear })
        assertEquals(HttpStatusCode.OK, login("0933000111", "AnSecure2026").status)
        assertEquals(HttpStatusCode.Unauthorized, login("0901234567", "AnSecure2026").status)
    }

    @Test
    fun `phone owned by another account is never taken over and unlinked accounts stay unlinked`() = testApplication {
        TestDbSupport.configureApp(this)
        val admin = activate("admin", "AdminSecure2026")
        assertEquals(HttpStatusCode.Created, register("nguoila", "KhachMoi2026", "0933000222").status)

        updateTenant(admin, tenant(admin, "Nguyễn Văn An"), roomId = 1, phone = "0933000222")
        assertEquals("0901234567", user(admin, "an").phone)
        assertNull(user(admin, "nguoila").roomId)

        updateTenant(admin, tenant(admin, "Trần Thị Bình"), roomId = 3, phone = "0933000222")
        assertNull(user(admin, "binh").roomId)
        assertNull(user(admin, "nguoila").roomId)
    }

    @Test
    fun `account stays with the roommate who shares the same phone`() = testApplication {
        TestDbSupport.configureApp(this)
        val admin = activate("admin", "AdminSecure2026")
        val roommate = """{"fullName":"Người Nhà An","phone":"0901234567","idCard":"001200000009","roomId":1,"startDate":"22/12/2026","deposit":0}"""
        assertEquals(HttpStatusCode.Created, call(HttpMethod.Post, "/admin/tenants", admin, roommate).status)

        updateTenant(admin, tenant(admin, "Người Nhà An"), roomId = 3, phone = "0901234567")
        assertEquals(1L, user(admin, "an").roomId)
    }

    @Test
    fun `generated initial password replaces 123456 when none is configured`() {
        TestDbSupport.configureTestProperties()
        System.clearProperty("QLPT_INITIAL_PASSWORD")
        Database.reset()
        Database.tx { c -> c.createStatement().use { it.execute("DROP ALL OBJECTS") } }
        DatabaseSeeder.initAndSeed()
        val hash = Database.tx { c ->
            c.createStatement().use { s ->
                s.executeQuery("SELECT password_hash FROM users WHERE username = 'admin' AND must_change_password").use { it.next(); it.getString(1) }
            }
        }
        assertTrue(hash.startsWith("$2"))
        assertFalse(BCrypt.verifyer().verify("123456".toCharArray(), hash).verified)
    }
}
