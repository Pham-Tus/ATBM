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
import io.ktor.server.testing.testApplication
import kotlinx.serialization.json.Json
import vn.qlpt.config.Database
import vn.qlpt.model.AuthResponse
import vn.qlpt.model.ErrorResponse
import vn.qlpt.model.UserDto
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class AuthAndSecurityTest {

    private val json = Json { ignoreUnknownKeys = true }

    @Test
    fun `login works with formatted phone +84 and blocks business endpoints until password changed`() = testApplication {
        TestDbSupport.configureApp(this)

        // Review Focus #1: đăng nhập bằng SĐT có khoảng trắng / +84 của tài khoản 'an' (0901234567)
        val loginRes = client.post("/auth/login") {
            contentType(ContentType.Application.Json)
            setBody("""{"identifier":"+84 901 234 567","password":"123456","rememberMe":true}""")
        }
        assertEquals(HttpStatusCode.OK, loginRes.status)
        val auth = json.decodeFromString<AuthResponse>(loginRes.bodyAsText())
        assertEquals("an", auth.user.username)
        assertEquals("Phòng 101", auth.user.roomName)
        assertTrue(auth.user.mustChangePassword)

        // /auth/me vẫn được phép gọi để client kiểm tra trạng thái phiên
        val meBefore = client.get("/auth/me") {
            header(HttpHeaders.Authorization, "Bearer ${auth.accessToken}")
        }
        assertEquals(HttpStatusCode.OK, meBefore.status)
        assertTrue(json.decodeFromString<UserDto>(meBefore.bodyAsText()).mustChangePassword)

        // Review Focus #2: chưa đổi mật khẩu mặc định mà gọi /me/portal phải bị chặn 403 PASSWORD_CHANGE_REQUIRED
        val blocked = client.get("/me/portal") {
            header(HttpHeaders.Authorization, "Bearer ${auth.accessToken}")
        }
        assertEquals(HttpStatusCode.Forbidden, blocked.status)
        assertTrue(blocked.bodyAsText().contains("PASSWORD_CHANGE_REQUIRED"))

        // Mật khẩu yếu bị từ chối bởi PasswordPolicy
        val weakRes = client.post("/auth/change-password") {
            header(HttpHeaders.Authorization, "Bearer ${auth.accessToken}")
            contentType(ContentType.Application.Json)
            setBody("""{"oldPassword":"123456","newPassword":"12345678"}""")
        }
        assertEquals(HttpStatusCode.BadRequest, weakRes.status)

        // Đổi mật khẩu thành công -> cờ mustChangePassword tắt
        val changed = client.post("/auth/change-password") {
            header(HttpHeaders.Authorization, "Bearer ${auth.accessToken}")
            contentType(ContentType.Application.Json)
            setBody("""{"oldPassword":"123456","newPassword":"AnSecure2026"}""")
        }
        assertEquals(HttpStatusCode.OK, changed.status)
        val updatedUser = json.decodeFromString<UserDto>(changed.bodyAsText())
        assertFalse(updatedUser.mustChangePassword)

        // Sau khi đổi mật khẩu, gọi /me/portal thành công 200 OK
        val unblocked = client.get("/me/portal") {
            header(HttpHeaders.Authorization, "Bearer ${auth.accessToken}")
        }
        assertEquals(HttpStatusCode.OK, unblocked.status)

        // Đăng nhập lại bằng mật khẩu cũ thất bại, bằng SĐT + mật khẩu mới thành công
        val oldLogin = client.post("/auth/login") {
            contentType(ContentType.Application.Json)
            setBody("""{"identifier":"an","password":"123456"}""")
        }
        assertEquals(HttpStatusCode.Unauthorized, oldLogin.status)

        val newLogin = client.post("/auth/login") {
            contentType(ContentType.Application.Json)
            setBody("""{"identifier":"+84 901-234-567","password":"AnSecure2026"}""")
        }
        assertEquals(HttpStatusCode.OK, newLogin.status)
        assertFalse(json.decodeFromString<AuthResponse>(newLogin.bodyAsText()).user.mustChangePassword)
    }

    @Test
    fun `self registration forces USER role and refresh token reuse revokes entire family`() = testApplication {
        TestDbSupport.configureApp(this)

        // Tự đăng ký kèm trường giả mạo role/roomId -> server luôn ép cứng USER và roomId = null
        val regRes = client.post("/auth/register") {
            contentType(ContentType.Application.Json)
            setBody(
                """
                {
                    "username":"khachmoi",
                    "password":"KhachMoi2026",
                    "fullName":"Phạm Minh Khách",
                    "phone":"+84 933 444 555",
                    "role":"ADMIN",
                    "roomId":1
                }
                """.trimIndent()
            )
        }
        assertTrue(regRes.status == HttpStatusCode.Created || regRes.status == HttpStatusCode.OK)
        val regAuth = json.decodeFromString<AuthResponse>(regRes.bodyAsText())
        assertEquals("USER", regAuth.user.role)
        assertNull(regAuth.user.roomId)
        assertFalse(regAuth.user.mustChangePassword)

        val token1 = regAuth.refreshToken

        // Xoay vòng lần 1 hợp lệ -> nhận token2 mới
        val refresh1 = client.post("/auth/refresh") {
            contentType(ContentType.Application.Json)
            setBody("""{"refreshToken":"$token1"}""")
        }
        assertEquals(HttpStatusCode.OK, refresh1.status)
        val rotatedAuth = json.decodeFromString<AuthResponse>(refresh1.bodyAsText())
        val token2 = rotatedAuth.refreshToken
        assertNotEquals(token1, token2)

        // Tái sử dụng token1 (đã thu hồi) -> bị phát hiện reuse, trả 401 và thu hồi toàn bộ family
        val reuseRes = client.post("/auth/refresh") {
            contentType(ContentType.Application.Json)
            setBody("""{"refreshToken":"$token1"}""")
        }
        assertEquals(HttpStatusCode.Unauthorized, reuseRes.status)

        // Ngay cả token2 mới nhất cùng family cũng bị vô hiệu hóa hoàn toàn -> 401
        val afterReuseRes = client.post("/auth/refresh") {
            contentType(ContentType.Application.Json)
            setBody("""{"refreshToken":"$token2"}""")
        }
        assertEquals(HttpStatusCode.Unauthorized, afterReuseRes.status)
    }

    @Test
    fun `five failed logins lock account even when switching between username and phone`() = testApplication {
        TestDbSupport.configureApp(this)

        // 4 lần sai qua username 'binh'
        repeat(4) {
            val res = client.post("/auth/login") {
                contentType(ContentType.Application.Json)
                setBody("""{"identifier":"binh","password":"WrongPassword1"}""")
            }
            assertEquals(HttpStatusCode.Unauthorized, res.status)
        }

        // Lần sai thứ 5 đổi sang SĐT định dạng +84 của 'binh' (0912345678) -> chạm ngưỡng khóa
        val fifthFail = client.post("/auth/login") {
            contentType(ContentType.Application.Json)
            setBody("""{"identifier":"+84 912 345 678","password":"WrongPassword2"}""")
        }
        assertEquals(HttpStatusCode.Unauthorized, fifthFail.status)

        // Lần thứ 6 (dù nhập ĐÚNG mật khẩu, thử qua username hoặc SĐT) đều bị chặn 429 ACCOUNT_TEMPORARILY_LOCKED
        val sixthViaUsername = client.post("/auth/login") {
            contentType(ContentType.Application.Json)
            setBody("""{"identifier":"binh","password":"123456"}""")
        }
        assertEquals(HttpStatusCode.TooManyRequests, sixthViaUsername.status)
        assertNotNull(sixthViaUsername.headers[HttpHeaders.RetryAfter])
        val lockErr1 = json.decodeFromString<ErrorResponse>(sixthViaUsername.bodyAsText())
        assertEquals("ACCOUNT_TEMPORARILY_LOCKED", lockErr1.error)
        assertTrue((lockErr1.retryAfterSeconds ?: 0L) > 0L)

        val seventhViaPhone = client.post("/auth/login") {
            contentType(ContentType.Application.Json)
            setBody("""{"identifier":"0912345678","password":"123456"}""")
        }
        assertEquals(HttpStatusCode.TooManyRequests, seventhViaPhone.status)
    }

    @Test
    fun `disabling user immediately invalidates still unexpired JWT`() = testApplication {
        TestDbSupport.configureApp(this)

        val loginRes = client.post("/auth/login") {
            contentType(ContentType.Application.Json)
            setBody("""{"identifier":"admin","password":"123456"}""")
        }
        assertEquals(HttpStatusCode.OK, loginRes.status)
        val adminAuth = json.decodeFromString<AuthResponse>(loginRes.bodyAsText())

        // Khi đang active -> GET /auth/me trả 200 OK
        val activeMe = client.get("/auth/me") {
            header(HttpHeaders.Authorization, "Bearer ${adminAuth.accessToken}")
        }
        assertEquals(HttpStatusCode.OK, activeMe.status)

        // Review Focus #3: vô hiệu hóa user trực tiếp trong DB khi JWT 15 phút vẫn còn hạn
        Database.tx { conn ->
            conn.prepareStatement("UPDATE users SET is_active = FALSE WHERE id = ?").use { ps ->
                ps.setLong(1, adminAuth.user.id)
                ps.executeUpdate()
            }
        }

        // Gọi lại GET /auth/me bằng JWT cũ chưa hết hạn -> phải bị chặn ngay 403 ACCOUNT_DISABLED
        val disabledMe = client.get("/auth/me") {
            header(HttpHeaders.Authorization, "Bearer ${adminAuth.accessToken}")
        }
        assertEquals(HttpStatusCode.Forbidden, disabledMe.status)
        val err = json.decodeFromString<ErrorResponse>(disabledMe.bodyAsText())
        assertEquals("ACCOUNT_DISABLED", err.error)

        // Refresh token của tài khoản bị khóa cũng không thể xoay vòng
        val refreshDisabled = client.post("/auth/refresh") {
            contentType(ContentType.Application.Json)
            setBody("""{"refreshToken":"${adminAuth.refreshToken}"}""")
        }
        assertEquals(HttpStatusCode.Unauthorized, refreshDisabled.status)
    }
}
