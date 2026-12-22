package vn.qlpt

import io.ktor.client.request.get
import io.ktor.client.request.header
import io.ktor.client.request.post
import io.ktor.client.request.setBody
import io.ktor.client.statement.bodyAsText
import io.ktor.http.ContentType
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.http.contentType
import io.ktor.server.testing.ApplicationTestBuilder
import io.ktor.server.testing.testApplication
import kotlinx.serialization.json.Json
import vn.qlpt.model.AuthResponse
import vn.qlpt.model.ChatMessageDto
import vn.qlpt.model.ChatThreadDto
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class ChatRoutesTest {

    private val json = Json { ignoreUnknownKeys = true }

    private suspend fun ApplicationTestBuilder.loginAndActivate(
        identifier: String,
        password: String = "123456"
    ): String {
        val res = client.post("/auth/login") {
            contentType(ContentType.Application.Json)
            setBody("""{"identifier":"$identifier","password":"$password"}""")
        }
        assertEquals(HttpStatusCode.OK, res.status)
        val auth = json.decodeFromString(AuthResponse.serializer(), res.bodyAsText())
        if (auth.user.mustChangePassword) {
            val ch = client.post("/auth/change-password") {
                header(HttpHeaders.Authorization, "Bearer ${auth.accessToken}")
                contentType(ContentType.Application.Json)
                setBody("""{"oldPassword":"$password","newPassword":"NewPass123"}""")
            }
            assertEquals(HttpStatusCode.OK, ch.status)
        }
        return auth.accessToken
    }

    @Test
    fun `tenant and landlord can chat, mark read, and IDOR is blocked`() = testApplication {
        TestDbSupport.configureApp(this)

        val anToken = loginAndActivate("an")
        val binhToken = loginAndActivate("binh")
        val chutroToken = loginAndActivate("chutro")
        val adminToken = loginAndActivate("admin")

        // 1. Tenant 'an' creates/gets chat thread with landlord
        val createRes = client.post("/chat/threads") {
            header(HttpHeaders.Authorization, "Bearer $anToken")
            contentType(ContentType.Application.Json)
            setBody("""{}""")
        }
        assertEquals(HttpStatusCode.OK, createRes.status)
        val thread = json.decodeFromString(ChatThreadDto.serializer(), createRes.bodyAsText())
        assertEquals("Phòng 101", thread.roomName)

        // 2. Tenant 'an' sends a message
        val sendRes = client.post("/chat/threads/${thread.id}/messages") {
            header(HttpHeaders.Authorization, "Bearer $anToken")
            contentType(ContentType.Application.Json)
            setBody("""{"content":"Chào anh, bóng đèn phòng em bị hỏng ạ","messageType":"ISSUE_REPORT"}""")
        }
        assertEquals(HttpStatusCode.Created, sendRes.status)
        val msg1 = json.decodeFromString(ChatMessageDto.serializer(), sendRes.bodyAsText())
        assertEquals("TENANT", msg1.senderRole)

        // 3. Landlord sees unreadCount = 1, reads messages, marks read
        val threadsRes = client.get("/chat/threads") {
            header(HttpHeaders.Authorization, "Bearer $chutroToken")
        }
        assertEquals(HttpStatusCode.OK, threadsRes.status)
        val threads = json.decodeFromString<List<ChatThreadDto>>(threadsRes.bodyAsText())
        assertTrue(threads.any { it.id == thread.id && it.unreadCount == 1 })

        val readRes = client.post("/chat/threads/${thread.id}/read") {
            header(HttpHeaders.Authorization, "Bearer $chutroToken")
        }
        assertEquals(HttpStatusCode.NoContent, readRes.status)

        val threadsAfterRead = json.decodeFromString<List<ChatThreadDto>>(
            client.get("/chat/threads") {
                header(HttpHeaders.Authorization, "Bearer $chutroToken")
            }.bodyAsText()
        )
        assertTrue(threadsAfterRead.any { it.id == thread.id && it.unreadCount == 0 })

        // 4. IDOR: Tenant 'binh' cannot read or post to 'an's thread -> 404
        val idorGet = client.get("/chat/threads/${thread.id}/messages") {
            header(HttpHeaders.Authorization, "Bearer $binhToken")
        }
        assertEquals(HttpStatusCode.NotFound, idorGet.status)

        val idorPost = client.post("/chat/threads/${thread.id}/messages") {
            header(HttpHeaders.Authorization, "Bearer $binhToken")
            contentType(ContentType.Application.Json)
            setBody("""{"content":"hack"}""")
        }
        assertEquals(HttpStatusCode.NotFound, idorPost.status)

        // 5. ADMIN is blocked from chat
        val adminGet = client.get("/chat/threads") {
            header(HttpHeaders.Authorization, "Bearer $adminToken")
        }
        assertEquals(HttpStatusCode.NotFound, adminGet.status)

        // 6. Empty message is rejected with 400
        val emptyMsg = client.post("/chat/threads/${thread.id}/messages") {
            header(HttpHeaders.Authorization, "Bearer $anToken")
            contentType(ContentType.Application.Json)
            setBody("""{"content":"   "}""")
        }
        assertEquals(HttpStatusCode.BadRequest, emptyMsg.status)
    }
}
