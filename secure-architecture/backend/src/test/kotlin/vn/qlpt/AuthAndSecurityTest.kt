package vn.qlpt

import io.ktor.client.request.delete
import io.ktor.client.request.get
import io.ktor.client.request.header
import io.ktor.client.request.post
import io.ktor.client.request.put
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
import vn.qlpt.model.AuthResponse
import vn.qlpt.model.ErrorResponse
import vn.qlpt.model.UserDto
import vn.qlpt.security.UserStore
import java.util.concurrent.Callable
import java.util.concurrent.CyclicBarrier
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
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
    fun `login enforces X-Client-Platform surface separation between WEB_ADMIN and ANDROID`() = testApplication {
        TestDbSupport.configureApp(this)

        // ADMIN đăng nhập từ ANDROID -> 403 ADMIN_MUST_USE_WEB
        val adminOnAndroid = client.post("/auth/login") {
            header("X-Client-Platform", "ANDROID")
            contentType(ContentType.Application.Json)
            setBody("""{"identifier":"admin","password":"123456"}""")
        }
        assertEquals(HttpStatusCode.Forbidden, adminOnAndroid.status)
        assertEquals("ADMIN_MUST_USE_WEB", json.decodeFromString<ErrorResponse>(adminOnAndroid.bodyAsText()).error)

        // ADMIN đăng nhập từ WEB_ADMIN -> 200 OK
        val adminOnWeb = client.post("/auth/login") {
            header("X-Client-Platform", "WEB_ADMIN")
            contentType(ContentType.Application.Json)
            setBody("""{"identifier":"admin","password":"123456"}""")
        }
        assertEquals(HttpStatusCode.OK, adminOnWeb.status)

        // LANDLORD & TENANT đăng nhập từ WEB_ADMIN -> 403 USE_MOBILE_APP
        val landlordOnWeb = client.post("/auth/login") {
            header("X-Client-Platform", "WEB_ADMIN")
            contentType(ContentType.Application.Json)
            setBody("""{"identifier":"chutro","password":"123456"}""")
        }
        assertEquals(HttpStatusCode.Forbidden, landlordOnWeb.status)
        assertEquals("USE_MOBILE_APP", json.decodeFromString<ErrorResponse>(landlordOnWeb.bodyAsText()).error)

        val tenantOnWeb = client.post("/auth/login") {
            header("X-Client-Platform", "WEB_ADMIN")
            contentType(ContentType.Application.Json)
            setBody("""{"identifier":"an","password":"123456"}""")
        }
        assertEquals(HttpStatusCode.Forbidden, tenantOnWeb.status)
        assertEquals("USE_MOBILE_APP", json.decodeFromString<ErrorResponse>(tenantOnWeb.bodyAsText()).error)

        // LANDLORD & TENANT đăng nhập từ ANDROID -> 200 OK
        val landlordOnAndroid = client.post("/auth/login") {
            header("X-Client-Platform", "ANDROID")
            contentType(ContentType.Application.Json)
            setBody("""{"identifier":"chutro","password":"123456"}""")
        }
        assertEquals(HttpStatusCode.OK, landlordOnAndroid.status)
        assertEquals("LANDLORD", json.decodeFromString<AuthResponse>(landlordOnAndroid.bodyAsText()).user.role)
    }

    @Test
    fun `login works with formatted phone +84 and blocks business endpoints until password changed`() = testApplication {
        TestDbSupport.configureApp(this)

        val loginRes = client.post("/auth/login") {
            contentType(ContentType.Application.Json)
            setBody("""{"identifier":"+84 901 234 567","password":"123456","rememberMe":true}""")
        }
        assertEquals(HttpStatusCode.OK, loginRes.status)
        val auth = json.decodeFromString<AuthResponse>(loginRes.bodyAsText())
        assertEquals("an", auth.user.username)
        assertEquals("TENANT", auth.user.role)
        assertTrue(auth.user.roomName.orEmpty().contains("Phòng 101"))
        assertTrue(auth.user.mustChangePassword)

        val meBefore = client.get("/auth/me") {
            header(HttpHeaders.Authorization, "Bearer ${auth.accessToken}")
        }
        assertEquals(HttpStatusCode.OK, meBefore.status)
        assertTrue(json.decodeFromString<UserDto>(meBefore.bodyAsText()).mustChangePassword)

        val blocked = client.get("/me/portal") {
            header(HttpHeaders.Authorization, "Bearer ${auth.accessToken}")
        }
        assertEquals(HttpStatusCode.Forbidden, blocked.status)
        assertTrue(blocked.bodyAsText().contains("PASSWORD_CHANGE_REQUIRED"))

        // Review Focus #5: đổi mật khẩu mới chứa SĐT của chính tài khoản 'an' (0901234567) bị chặn 400
        val phoneInPass = client.post("/auth/change-password") {
            header(HttpHeaders.Authorization, "Bearer ${auth.accessToken}")
            contentType(ContentType.Application.Json)
            setBody("""{"oldPassword":"123456","newPassword":"Ab0901234567"}""")
        }
        assertEquals(HttpStatusCode.BadRequest, phoneInPass.status)

        val weakRes = client.post("/auth/change-password") {
            header(HttpHeaders.Authorization, "Bearer ${auth.accessToken}")
            contentType(ContentType.Application.Json)
            setBody("""{"oldPassword":"123456","newPassword":"12345678"}""")
        }
        assertEquals(HttpStatusCode.BadRequest, weakRes.status)

        val changed = client.post("/auth/change-password") {
            header(HttpHeaders.Authorization, "Bearer ${auth.accessToken}")
            contentType(ContentType.Application.Json)
            setBody("""{"oldPassword":"123456","newPassword":"SafeTenant2026"}""")
        }
        assertEquals(HttpStatusCode.OK, changed.status)
        val updatedUser = json.decodeFromString<UserDto>(changed.bodyAsText())
        assertFalse(updatedUser.mustChangePassword)

        val unblocked = client.get("/me/portal") {
            header(HttpHeaders.Authorization, "Bearer ${auth.accessToken}")
        }
        assertEquals(HttpStatusCode.OK, unblocked.status)

        val oldLogin = client.post("/auth/login") {
            contentType(ContentType.Application.Json)
            setBody("""{"identifier":"an","password":"123456"}""")
        }
        assertEquals(HttpStatusCode.Unauthorized, oldLogin.status)

        val newLogin = client.post("/auth/login") {
            contentType(ContentType.Application.Json)
            setBody("""{"identifier":"+84 901-234-567","password":"SafeTenant2026"}""")
        }
        assertEquals(HttpStatusCode.OK, newLogin.status)
        assertFalse(json.decodeFromString<AuthResponse>(newLogin.bodyAsText()).user.mustChangePassword)
    }

    @Test
    fun `self registration forces TENANT role enforces hardened username and password rules and detects refresh reuse`() = testApplication {
        TestDbSupport.configureApp(this)

        // Username chứa HTML/ký tự lạ bị chặn 400
        val xssUserRes = client.post("/auth/register") {
            header("X-Forwarded-For", "10.1.0.1")
            contentType(ContentType.Application.Json)
            setBody("""{"username":"bad<script>","password":"ValidPass2026","fullName":"Test","phone":"0933444555"}""")
        }
        assertEquals(HttpStatusCode.BadRequest, xssUserRes.status)

        // Mật khẩu chứa username bị chặn 400 (Review Focus #5)
        val userInPassRes = client.post("/auth/register") {
            header("X-Forwarded-For", "10.1.0.1")
            contentType(ContentType.Application.Json)
            setBody("""{"username":"minhkhach","password":"MinhKhach2026","fullName":"Phạm Minh Khách","phone":"0933444555"}""")
        }
        assertEquals(HttpStatusCode.BadRequest, userInPassRes.status)

        // Mật khẩu chứa SĐT chuẩn hóa bị chặn 400 (Review Focus #5)
        val phoneInPassRes = client.post("/auth/register") {
            header("X-Forwarded-For", "10.1.0.1")
            contentType(ContentType.Application.Json)
            setBody("""{"username":"minhkhach","password":"Ab0933444555","fullName":"Phạm Minh Khách","phone":"+84 933 444 555"}""")
        }
        assertEquals(HttpStatusCode.BadRequest, phoneInPassRes.status)

        // Tự đăng ký kèm trường giả mạo role/roomId -> server luôn ép cứng TENANT và roomId = null
        val regRes = client.post("/auth/register") {
            header("X-Forwarded-For", "10.1.0.1")
            contentType(ContentType.Application.Json)
            setBody(
                """
                {
                    "username":"minhkhach",
                    "password":"SafeRegister2026",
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
        assertEquals("TENANT", regAuth.user.role)
        assertNull(regAuth.user.roomId)
        assertFalse(regAuth.user.mustChangePassword)

        val token1 = regAuth.refreshToken
        val refresh1 = client.post("/auth/refresh") {
            header("X-Forwarded-For", "10.1.0.1")
            contentType(ContentType.Application.Json)
            setBody("""{"refreshToken":"$token1"}""")
        }
        assertEquals(HttpStatusCode.OK, refresh1.status)
        val rotatedAuth = json.decodeFromString<AuthResponse>(refresh1.bodyAsText())
        val token2 = rotatedAuth.refreshToken
        assertNotEquals(token1, token2)

        val reuseRes = client.post("/auth/refresh") {
            header("X-Forwarded-For", "10.1.0.1")
            contentType(ContentType.Application.Json)
            setBody("""{"refreshToken":"$token1"}""")
        }
        assertEquals(HttpStatusCode.Unauthorized, reuseRes.status)

        val afterReuseRes = client.post("/auth/refresh") {
            header("X-Forwarded-For", "10.1.0.1")
            contentType(ContentType.Application.Json)
            setBody("""{"refreshToken":"$token2"}""")
        }
        assertEquals(HttpStatusCode.Unauthorized, afterReuseRes.status)
    }

    @Test
    fun `admin cannot delete or demote landlord who owns boarding houses`() = testApplication {
        TestDbSupport.configureApp(this)

        val adminLogin = client.post("/auth/login") {
            contentType(ContentType.Application.Json)
            setBody("""{"identifier":"admin","password":"123456","rememberMe":true}""")
        }
        assertEquals(HttpStatusCode.OK, adminLogin.status)
        val adminAuth = json.decodeFromString<AuthResponse>(adminLogin.bodyAsText())
        val changeAdmin = client.post("/auth/change-password") {
            header(HttpHeaders.Authorization, "Bearer ${adminAuth.accessToken}")
            contentType(ContentType.Application.Json)
            setBody("""{"oldPassword":"123456","newPassword":"RootGuard2026","refreshToken":"${adminAuth.refreshToken}"}""")
        }
        assertEquals(HttpStatusCode.OK, changeAdmin.status)

        val users = json.decodeFromString<List<UserDto>>(
            client.get("/admin/users") { header(HttpHeaders.Authorization, "Bearer ${adminAuth.accessToken}") }.bodyAsText()
        )
        val chutro = users.first { it.username == "chutro" }
        assertEquals("LANDLORD", chutro.role)

        // Review Focus #4: Xóa chủ trọ đang sở hữu dãy trọ -> 409 Conflict
        val delLandlord = client.delete("/admin/users/${chutro.id}") {
            header(HttpHeaders.Authorization, "Bearer ${adminAuth.accessToken}")
        }
        assertEquals(HttpStatusCode.Conflict, delLandlord.status)

        // Review Focus #4: Hạ quyền chủ trọ đang sở hữu dãy trọ sang TENANT -> 409 Conflict
        val demoteLandlord = client.put("/admin/users/${chutro.id}") {
            header(HttpHeaders.Authorization, "Bearer ${adminAuth.accessToken}")
            contentType(ContentType.Application.Json)
            setBody("""{"fullName":"Chủ Trọ Mẫu","phone":"0909888999","role":"TENANT","roomId":null,"isActive":true}""")
        }
        assertEquals(HttpStatusCode.Conflict, demoteLandlord.status)
    }

    private suspend fun io.ktor.server.testing.ApplicationTestBuilder.registerRaw(username: String, phone: String) =
        client.post("/auth/register") {
            header("X-Forwarded-For", "10.1.0.2")
            contentType(ContentType.Application.Json)
            setBody("""{"username":"$username","password":"SafeGuest2026","fullName":"Nguoi Dung","phone":"$phone"}""")
        }

    @Test
    fun `register rejects phone-like username and duplicate phone`() = testApplication {
        TestDbSupport.configureApp(this)
        assertEquals(HttpStatusCode.BadRequest, registerRaw("0901234567", "0977111222").status)
        assertEquals(HttpStatusCode.BadRequest, registerRaw("+84901234567", "0977111222").status)
        assertEquals(HttpStatusCode.Conflict, registerRaw("khachmoi2", "+84 901 234 567").status)
        assertEquals(HttpStatusCode.Created, registerRaw("khach2026", "+84 977 111 222").status)
        val bogusLogin = client.post("/auth/login") {
            header("X-Forwarded-For", "10.1.0.2")
            contentType(ContentType.Application.Json)
            setBody("""{"identifier":"fake0901234567","password":"123456"}""")
        }
        assertEquals(HttpStatusCode.Unauthorized, bogusLogin.status)
    }

    private suspend fun io.ktor.server.testing.ApplicationTestBuilder.loginRefresh(identifier: String, password: String): String {
        val res = client.post("/auth/login") {
            header("X-Forwarded-For", "10.1.0.3")
            contentType(ContentType.Application.Json)
            setBody("""{"identifier":"$identifier","password":"$password"}""")
        }
        assertEquals(HttpStatusCode.OK, res.status)
        return json.decodeFromString<AuthResponse>(res.bodyAsText()).refreshToken
    }

    private suspend fun io.ktor.server.testing.ApplicationTestBuilder.refreshStatus(token: String) =
        client.post("/auth/refresh") {
            header("X-Forwarded-For", "10.1.0.3")
            contentType(ContentType.Application.Json)
            setBody("""{"refreshToken":"$token"}""")
        }.status

    private suspend fun io.ktor.server.testing.ApplicationTestBuilder.changePassword(access: String, body: String) =
        client.post("/auth/change-password") {
            header("X-Forwarded-For", "10.1.0.3")
            header(HttpHeaders.Authorization, "Bearer $access")
            contentType(ContentType.Application.Json)
            setBody(body)
        }.status

    private suspend fun io.ktor.server.testing.ApplicationTestBuilder.loginAccess(identifier: String, password: String): Pair<String, String> {
        val res = client.post("/auth/login") {
            header("X-Forwarded-For", "10.1.0.3")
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
            changePassword(accessA, """{"oldPassword":"123456","newPassword":"SafeTenant2026","refreshToken":"$refreshA"}""")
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
            changePassword(access, """{"oldPassword":"123456","newPassword":"SafeTenant2026"}""")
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
            futures.forEach { it.get(60, TimeUnit.SECONDS) }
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
        assertEquals(1, lockCount)
        assertEquals(3, failCount)
        LoginGuard.onSuccess(key)
        assertEquals(0L, LoginGuard.lockedSeconds(key))
    }

    @Test
    fun `five failed logins lock account even when switching between username and phone`() = testApplication {
        TestDbSupport.configureApp(this)

        repeat(4) {
            val res = client.post("/auth/login") {
                header("X-Forwarded-For", "10.1.0.4")
                contentType(ContentType.Application.Json)
                setBody("""{"identifier":"binh","password":"WrongPassword1"}""")
            }
            assertEquals(HttpStatusCode.Unauthorized, res.status)
        }

        val fifthFail = client.post("/auth/login") {
            header("X-Forwarded-For", "10.1.0.4")
            contentType(ContentType.Application.Json)
            setBody("""{"identifier":"+84 912 345 678","password":"WrongPassword2"}""")
        }
        assertEquals(HttpStatusCode.Unauthorized, fifthFail.status)

        val sixthViaUsername = client.post("/auth/login") {
            header("X-Forwarded-For", "10.1.0.4")
            contentType(ContentType.Application.Json)
            setBody("""{"identifier":"binh","password":"123456"}""")
        }
        assertEquals(HttpStatusCode.TooManyRequests, sixthViaUsername.status)
        assertNotNull(sixthViaUsername.headers[HttpHeaders.RetryAfter])
        val lockErr1 = json.decodeFromString<ErrorResponse>(sixthViaUsername.bodyAsText())
        assertEquals("ACCOUNT_TEMPORARILY_LOCKED", lockErr1.error)
        assertTrue((lockErr1.retryAfterSeconds ?: 0L) > 0L)

        val seventhViaPhone = client.post("/auth/login") {
            header("X-Forwarded-For", "10.1.0.4")
            contentType(ContentType.Application.Json)
            setBody("""{"identifier":"0912345678","password":"123456"}""")
        }
        assertEquals(HttpStatusCode.TooManyRequests, seventhViaPhone.status)
    }

    @Test
    fun `disabling user immediately invalidates still unexpired JWT`() = testApplication {
        TestDbSupport.configureApp(this)

        val loginRes = client.post("/auth/login") {
            header("X-Forwarded-For", "10.1.0.5")
            contentType(ContentType.Application.Json)
            setBody("""{"identifier":"admin","password":"123456"}""")
        }
        assertEquals(HttpStatusCode.OK, loginRes.status)
        val adminAuth = json.decodeFromString<AuthResponse>(loginRes.bodyAsText())

        val activeMe = client.get("/auth/me") {
            header(HttpHeaders.Authorization, "Bearer ${adminAuth.accessToken}")
        }
        assertEquals(HttpStatusCode.OK, activeMe.status)

        Database.tx { conn ->
            conn.prepareStatement("UPDATE users SET is_active = FALSE WHERE id = ?").use { ps ->
                ps.setLong(1, adminAuth.user.id)
                ps.executeUpdate()
            }
        }

        val disabledMe = client.get("/auth/me") {
            header(HttpHeaders.Authorization, "Bearer ${adminAuth.accessToken}")
        }
        assertEquals(HttpStatusCode.Forbidden, disabledMe.status)
        val err = json.decodeFromString<ErrorResponse>(disabledMe.bodyAsText())
        assertEquals("ACCOUNT_DISABLED", err.error)

        val refreshDisabled = client.post("/auth/refresh") {
            header("X-Forwarded-For", "10.1.0.5")
            contentType(ContentType.Application.Json)
            setBody("""{"refreshToken":"${adminAuth.refreshToken}"}""")
        }
        assertEquals(HttpStatusCode.Unauthorized, refreshDisabled.status)
    }
}
