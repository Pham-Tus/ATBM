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
import vn.qlpt.auth.LoginGuard
import vn.qlpt.config.Database
import vn.qlpt.security.UserStore
import java.util.concurrent.Callable
import java.util.concurrent.CyclicBarrier
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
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
        assertEquals(HttpStatusCode.Created, regRes.status)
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

    private suspend fun io.ktor.server.testing.ApplicationTestBuilder.registerRaw(username: String, phone: String) =
        client.post("/auth/register") {
            contentType(ContentType.Application.Json)
            setBody("""{"username":"$username","password":"KhachMoi2026","fullName":"Nguoi Dung","phone":"$phone"}""")
        }

    @Test
    fun `register rejects phone-like username and duplicate phone`() = testApplication {
        TestDbSupport.configureApp(this)
        // Tên đăng nhập dạng SĐT bị từ chối (400)
        assertEquals(HttpStatusCode.BadRequest, registerRaw("0901234567", "0977111222").status)
        assertEquals(HttpStatusCode.BadRequest, registerRaw("+84901234567", "0977111222").status)
        // Trùng SĐT của tài khoản 'an' (0901234567) dù định dạng +84 -> 409 Conflict
        assertEquals(HttpStatusCode.Conflict, registerRaw("khachmoi2", "+84 901 234 567").status)
        // Tên đăng nhập có chứa chữ số nhưng không phải SĐT -> cho phép 201 Created
        assertEquals(HttpStatusCode.Created, registerRaw("khach2026", "+84 977 111 222").status)
        // Chuỗi có chữ cái kèm chữ số SĐT của 'an' không được khớp nhầm sang SĐT khi đăng nhập
        val bogusLogin = client.post("/auth/login") {
            contentType(ContentType.Application.Json)
            setBody("""{"identifier":"fake0901234567","password":"123456"}""")
        }
        assertEquals(HttpStatusCode.Unauthorized, bogusLogin.status)
    }

    private suspend fun io.ktor.server.testing.ApplicationTestBuilder.loginRefresh(identifier: String, password: String): String {
        val res = client.post("/auth/login") {
            contentType(ContentType.Application.Json)
            setBody("""{"identifier":"$identifier","password":"$password"}""")
        }
        assertEquals(HttpStatusCode.OK, res.status)
        return json.decodeFromString<AuthResponse>(res.bodyAsText()).let { it.refreshToken }
    }

    private suspend fun io.ktor.server.testing.ApplicationTestBuilder.refreshStatus(token: String) =
        client.post("/auth/refresh") {
            contentType(ContentType.Application.Json)
            setBody("""{"refreshToken":"$token"}""")
        }.status

    private suspend fun io.ktor.server.testing.ApplicationTestBuilder.changePassword(access: String, body: String) =
        client.post("/auth/change-password") {
            header(HttpHeaders.Authorization, "Bearer $access")
            contentType(ContentType.Application.Json)
            setBody(body)
        }.status

    private suspend fun io.ktor.server.testing.ApplicationTestBuilder.loginAccess(identifier: String, password: String): Pair<String, String> {
        val res = client.post("/auth/login") {
            contentType(ContentType.Application.Json)
            setBody("""{"identifier":"$identifier","password":"$password"}""")
        }
        assertEquals(HttpStatusCode.OK, res.status)
        val a = json.decodeFromString<AuthResponse>(res.bodyAsText())
        return a.accessToken to a.refreshToken
    }

    @Test
    fun `change password keeps only presented session family`() = testApplication {
        TestDbSupport.configureApp(this)
        val (accessA, refreshA) = loginAccess("an", "123456")
        val refreshB = loginRefresh("an", "123456")
        assertEquals(
            HttpStatusCode.OK,
            changePassword(accessA, """{"oldPassword":"123456","newPassword":"AnSecure2026","refreshToken":"$refreshA"}""")
        )
        assertEquals(HttpStatusCode.OK, refreshStatus(refreshA))
        assertEquals(HttpStatusCode.Unauthorized, refreshStatus(refreshB))
    }

    @Test
    fun `change password without refresh token revokes all sessions`() = testApplication {
        TestDbSupport.configureApp(this)
        val (access, refresh) = loginAccess("an", "123456")
        assertEquals(
            HttpStatusCode.OK,
            changePassword(access, """{"oldPassword":"123456","newPassword":"AnSecure2026"}""")
        )
        assertEquals(HttpStatusCode.Unauthorized, refreshStatus(refresh))
    }

    @Test
    fun `concurrent failed logins end locked without errors`() {
        TestDbSupport.resetAndSeed()
        val id = Database.tx { c -> UserStore.findForLogin(c, "binh", "")!!.id }
        val key = LoginGuard.userKey(id)
        val threads = 8
        val barrier = CyclicBarrier(threads)
        val pool = Executors.newFixedThreadPool(threads)
        try {
            val futures = (1..threads).map {
                pool.submit(Callable {
                    barrier.await(10, TimeUnit.SECONDS)
                    LoginGuard.onFailure(key)
                })
            }
            futures.forEach { it.get(60, TimeUnit.SECONDS) } // ném ExecutionException nếu có lỗi
        } finally {
            pool.shutdownNow()
        }
        assertTrue(LoginGuard.lockedSeconds(key) > 0L)
        val (failCount, lockCount) = Database.tx { c ->
            c.prepareStatement("SELECT fail_count, lock_count FROM login_attempts WHERE attempt_key = ?").use { ps ->
                ps.setString(1, key)
                ps.executeQuery().use { rs ->
                    assertTrue(rs.next())
                    rs.getInt(1) to rs.getInt(2)
                }
            }
        }
        // 8 lần sai đồng thời = 1 lần khóa (5 lần) + 3 lần sai tích lũy tiếp, không mất đếm
        assertEquals(1, lockCount)
        assertEquals(3, failCount)
        // onSuccess xóa khóa không lỗi SQL
        LoginGuard.onSuccess(key)
        assertEquals(0L, LoginGuard.lockedSeconds(key))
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
