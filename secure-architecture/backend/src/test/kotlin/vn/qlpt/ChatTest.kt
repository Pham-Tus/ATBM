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
import vn.qlpt.model.AuthResponse
import vn.qlpt.model.ChatMessageDto
import vn.qlpt.model.ChatPageDto
import vn.qlpt.model.TenantDto
import vn.qlpt.model.TenantPortalDto
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/** Dữ liệu mẫu: khách 1 = an (phòng 1), khách 2 = binh (phòng 2), khách 3 chưa có tài khoản. */
class ChatTest {

    private val json = Json { ignoreUnknownKeys = true }

    private suspend fun ApplicationTestBuilder.call(
        method: HttpMethod, path: String, token: String? = null, body: String? = null
    ): HttpResponse = client.request(path) {
        this.method = method
        token?.let { header(HttpHeaders.Authorization, "Bearer $it") }
        body?.let { contentType(ContentType.Application.Json); setBody(it) }
    }

    private suspend inline fun <reified T> HttpResponse.read(): T = json.decodeFromString(bodyAsText())

    private suspend fun ApplicationTestBuilder.activate(username: String): String {
        val auth = call(HttpMethod.Post, "/auth/login", body = """{"identifier":"$username","password":"123456"}""").read<AuthResponse>()
        call(HttpMethod.Post, "/auth/change-password", auth.accessToken, """{"oldPassword":"123456","newPassword":"ChatSecure2026"}""")
        return auth.accessToken
    }

    private suspend fun ApplicationTestBuilder.send(path: String, token: String, text: String): HttpResponse =
        call(HttpMethod.Post, path, token, """{"body":"$text"}""")

    private suspend fun ApplicationTestBuilder.bodies(path: String, token: String): List<String> =
        call(HttpMethod.Get, path, token).read<ChatPageDto>().messages.map { it.body }

    @Test
    fun `landlord and tenant exchange messages with unread counts and encrypted storage`() = testApplication {
        TestDbSupport.configureApp(this)
        val admin = activate("admin")
        val an = activate("an")
        val binh = activate("binh")

        assertEquals(HttpStatusCode.Created, send("/admin/tenants/1/chat", admin, "Chào An").status)
        val reply = send("/me/chat", an, "  Dạ chào chú  ").read<ChatMessageDto>()
        assertEquals("Dạ chào chú", reply.body)
        assertFalse(reply.fromLandlord)

        assertEquals(listOf("Chào An", "Dạ chào chú"), bodies("/me/chat", an))
        assertEquals(listOf("Chào An", "Dạ chào chú"), bodies("/admin/tenants/1/chat", admin))
        assertTrue(bodies("/me/chat", binh).isEmpty())

        suspend fun unreadForAdmin() = call(HttpMethod.Get, "/admin/tenants", admin).read<List<TenantDto>>().associate { it.id to it.unreadMessages }
        suspend fun unreadForAn() = call(HttpMethod.Get, "/me/portal", an).read<TenantPortalDto>().unreadMessages
        assertEquals(mapOf(1L to 1, 2L to 0, 3L to 0), unreadForAdmin())
        assertEquals(1, unreadForAn())
        call(HttpMethod.Post, "/admin/tenants/1/chat/read", admin, """{"upToId":${reply.id - 1}}""")
        assertEquals(1, unreadForAdmin()[1L])
        assertEquals(HttpStatusCode.NoContent, call(HttpMethod.Post, "/admin/tenants/1/chat/read", admin, """{"upToId":${reply.id}}""").status)
        assertEquals(0, unreadForAdmin()[1L])
        assertEquals(1, unreadForAn(), "Chủ trọ đọc không làm tin của khách thành đã đọc")
        call(HttpMethod.Post, "/me/chat/read", an, """{"upToId":${reply.id}}""")
        assertEquals(0, unreadForAn())

        val stored = Database.tx { c ->
            c.createStatement().use { s -> s.executeQuery("SELECT body_enc FROM chat_messages ORDER BY id").use { rs -> rs.next(); rs.getString(1) } }
        }
        assertTrue(stored.startsWith("v1:") && !stored.contains("An"))
    }

    @Test
    fun `new tenant of the room and accounts without a profile cannot read the previous conversation`() = testApplication {
        TestDbSupport.configureApp(this)
        val admin = activate("admin")
        val binh = activate("binh")
        send("/me/chat", binh, "Tin riêng của Bình")

        call(HttpMethod.Post, "/admin/rooms/2/checkout", admin)
        assertEquals(HttpStatusCode.Conflict, call(HttpMethod.Get, "/me/chat", binh).status)
        assertEquals(HttpStatusCode.Conflict, send("/me/chat", binh, "còn ở đây").status)

        val newcomer = call(
            HttpMethod.Post, "/auth/register",
            body = """{"username":"khachmoi","password":"KhachMoi2026","fullName":"Khách Mới","phone":"0977000111"}"""
        ).read<AuthResponse>()
        assertEquals(HttpStatusCode.Conflict, call(HttpMethod.Get, "/me/chat", newcomer.accessToken).status)
        call(
            HttpMethod.Put, "/admin/users/${newcomer.user.id}", admin,
            """{"fullName":"Khách Mới","phone":"0977000111","role":"USER","roomId":2,"isActive":true}"""
        )
        assertEquals(HttpStatusCode.Conflict, call(HttpMethod.Get, "/me/chat", newcomer.accessToken).status)
        call(
            HttpMethod.Post, "/admin/tenants", admin,
            """{"fullName":"Khách Mới","phone":"0977000111","idCard":"001200000001","roomId":2,"startDate":"22/12/2026"}"""
        )
        assertTrue(bodies("/me/chat", newcomer.accessToken).isEmpty())

        val old = call(HttpMethod.Get, "/admin/tenants/2/chat", admin).read<ChatPageDto>()
        assertEquals(listOf("Tin riêng của Bình"), old.messages.map { it.body })
        assertFalse(old.canSend)
        assertEquals(HttpStatusCode.Conflict, send("/admin/tenants/2/chat", admin, "x").status)
    }

    @Test
    fun `tenants cannot reach admin chat and invalid input is rejected`() = testApplication {
        TestDbSupport.configureApp(this)
        val admin = activate("admin")
        val an = activate("an")
        for (path in listOf("/admin/tenants/1/chat", "/admin/tenants/2/chat")) {
            assertEquals(HttpStatusCode.NotFound, call(HttpMethod.Get, path, an).status)
            assertEquals(HttpStatusCode.NotFound, send(path, an, "x").status)
            assertEquals(HttpStatusCode.NotFound, call(HttpMethod.Post, "$path/read", an, """{"upToId":1}""").status)
            assertEquals(HttpStatusCode.Unauthorized, call(HttpMethod.Get, path).status)
        }
        assertEquals(HttpStatusCode.NotFound, call(HttpMethod.Get, "/admin/tenants/999/chat", admin).status)
        assertEquals(HttpStatusCode.NotFound, send("/admin/tenants/999/chat", admin, "x").status)
        assertEquals(HttpStatusCode.BadRequest, send("/me/chat", an, "   ").status)
        assertEquals(HttpStatusCode.BadRequest, send("/me/chat", an, "a".repeat(2001)).status)
        assertEquals(HttpStatusCode.BadRequest, call(HttpMethod.Get, "/me/chat?after=abc", an).status)
        assertFalse(call(HttpMethod.Get, "/admin/tenants/3/chat", admin).read<ChatPageDto>().tenantHasAccount)
        assertTrue(call(HttpMethod.Get, "/admin/tenants/1/chat", admin).read<ChatPageDto>().tenantHasAccount)
    }

    @Test
    fun `history is paged from newest and polling returns only newer messages`() = testApplication {
        TestDbSupport.configureApp(this)
        val an = activate("an")
        repeat(60) { send("/me/chat", an, "tin $it") }
        val latest = call(HttpMethod.Get, "/me/chat", an).read<ChatPageDto>().messages
        assertEquals((10..59).map { "tin $it" }, latest.map { it.body })
        assertEquals((0..9).map { "tin $it" }, bodies("/me/chat?before=${latest.first().id}", an))
        assertEquals(listOf("tin 58", "tin 59"), bodies("/me/chat?after=${latest[47].id}", an))
        assertTrue(bodies("/me/chat?after=${latest.last().id}", an).isEmpty())
    }
}
