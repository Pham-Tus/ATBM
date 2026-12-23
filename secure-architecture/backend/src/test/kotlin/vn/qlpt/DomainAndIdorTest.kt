package vn.qlpt

import io.ktor.client.request.delete
import io.ktor.client.request.get
import io.ktor.client.request.header
import io.ktor.client.request.patch
import io.ktor.client.request.post
import io.ktor.client.request.put
import io.ktor.client.request.setBody
import io.ktor.client.statement.bodyAsText
import io.ktor.http.ContentType
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.http.contentType
import io.ktor.server.testing.ApplicationTestBuilder
import io.ktor.server.testing.testApplication
import kotlinx.serialization.json.Json
import vn.qlpt.config.Database
import vn.qlpt.model.AuditLogDto
import vn.qlpt.model.AuthResponse
import vn.qlpt.model.BillingSettingsDto
import vn.qlpt.model.DashboardStatsDto
import vn.qlpt.model.ErrorResponse
import vn.qlpt.model.RoomDto
import vn.qlpt.model.TenantDto
import vn.qlpt.model.TenantPortalDto
import vn.qlpt.model.UserDto
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class DomainAndIdorTest {

    private val json = Json { ignoreUnknownKeys = true }

    private suspend fun ApplicationTestBuilder.loginAndActivate(
        identifier: String,
        initialPassword: String,
        newPassword: String
    ): AuthResponse {
        val loginRes = client.post("/auth/login") {
            contentType(ContentType.Application.Json)
            setBody("""{"identifier":"$identifier","password":"$initialPassword","rememberMe":true}""")
        }
        assertEquals(HttpStatusCode.OK, loginRes.status)
        val auth = json.decodeFromString<AuthResponse>(loginRes.bodyAsText())
        if (auth.user.mustChangePassword) {
            val changeRes = client.post("/auth/change-password") {
                header(HttpHeaders.Authorization, "Bearer ${auth.accessToken}")
                contentType(ContentType.Application.Json)
                setBody("""{"oldPassword":"$initialPassword","newPassword":"$newPassword","refreshToken":"${auth.refreshToken}"}""")
            }
            assertEquals(HttpStatusCode.OK, changeRes.status)
        }
        return auth
    }

    @Test
    fun `tenant portal derives room strictly from JWT and hides roommate profile when phone differs`() = testApplication {
        TestDbSupport.configureApp(this)

        val admin = loginAndActivate("admin", "123456", "AdminSecure2026")
        val an = loginAndActivate("an", "123456", "AnSecure2026")

        // 'an' gọi /me/portal kèm query giả mạo roomId/userId -> server bỏ qua, chỉ trả phòng 101 của 'an'
        val anPortalRes = client.get("/me/portal?roomId=2&userId=1") {
            header(HttpHeaders.Authorization, "Bearer ${an.accessToken}")
        }
        assertEquals(HttpStatusCode.OK, anPortalRes.status)
        val anPortalText = anPortalRes.bodyAsText()
        assertFalse(anPortalText.contains("001099012345"), "Portal không được lộ CCCD bản rõ")
        val anPortal = json.decodeFromString<TenantPortalDto>(anPortalText)
        assertEquals("an", anPortal.user.username)
        assertEquals("Phòng 101", anPortal.myRoom?.name)
        assertNotNull(anPortal.myTenantProfile)
        assertEquals("********2345", anPortal.myTenantProfile.idCard)
        assertEquals(2_500_000L, anPortal.myTenantProfile.deposit)
        assertEquals(1, anPortal.myInvoices.size)
        assertEquals("Phòng 101", anPortal.myInvoices.first().roomName)
        assertEquals("0909888999", anPortal.landlordPhone)
        assertTrue(anPortal.availableRooms.all { it.status == 0 })
        assertTrue(anPortal.availableRooms.any { it.name == "Phòng 103" })

        // Kiểm tra các endpoint công khai cho user đã đăng nhập
        val availRes = client.get("/rooms/available") {
            header(HttpHeaders.Authorization, "Bearer ${an.accessToken}")
        }
        assertEquals(HttpStatusCode.OK, availRes.status)
        val availRooms = json.decodeFromString<List<RoomDto>>(availRes.bodyAsText())
        assertEquals(2, availRooms.size)
        assertTrue(availRooms.all { it.status == 0 && it.tenantName == null })

        val pubSettingsRes = client.get("/settings/public") {
            header(HttpHeaders.Authorization, "Bearer ${an.accessToken}")
        }
        assertEquals(HttpStatusCode.OK, pubSettingsRes.status)
        val pubSettings = json.decodeFromString<BillingSettingsDto>(pubSettingsRes.bodyAsText())
        assertEquals(3500L, pubSettings.electricRate)
        assertEquals("0909888999", pubSettings.landlordPhone)

        // Review Focus #4: Admin gắn user mới vào Phòng 101 nhưng có SĐT khác Nguyễn Văn An
        val room101Id = anPortal.myRoom!!.id
        val createRoommateRes = client.post("/admin/users") {
            header(HttpHeaders.Authorization, "Bearer ${admin.accessToken}")
            contentType(ContentType.Application.Json)
            setBody(
                """
                {
                    "username":"banphong101",
                    "password":"Roommate2026",
                    "fullName":"Bạn Cùng Phòng",
                    "phone":"0988111222",
                    "role":"USER",
                    "roomId":$room101Id,
                    "isActive":true
                }
                """.trimIndent()
            )
        }
        assertEquals(HttpStatusCode.Created, createRoommateRes.status)
        val roommate = loginAndActivate("banphong101", "Roommate2026", "RoommateNew2026")

        val roommatePortalRes = client.get("/me/portal") {
            header(HttpHeaders.Authorization, "Bearer ${roommate.accessToken}")
        }
        assertEquals(HttpStatusCode.OK, roommatePortalRes.status)
        val roommatePortalText = roommatePortalRes.bodyAsText()
        assertFalse(roommatePortalText.contains("001099012345"), "Không lộ CCCD bản rõ của bạn cùng phòng")
        assertFalse(roommatePortalText.contains("********2345"), "Không lộ CCCD đã che của bạn cùng phòng")
        assertFalse(roommatePortalText.contains("Nguyễn Văn An"), "Không lộ tên bạn cùng phòng")

        val roommatePortal = json.decodeFromString<TenantPortalDto>(roommatePortalText)
        assertEquals("Phòng 101", roommatePortal.myRoom?.name)
        assertNull(roommatePortal.myTenantProfile)

        // User thường gọi API quản trị -> phải trả 404 (không trả 403 để tránh lộ cấu trúc admin API)
        assertEquals(
            HttpStatusCode.NotFound,
            client.get("/admin/tenants") { header(HttpHeaders.Authorization, "Bearer ${roommate.accessToken}") }.status
        )
        assertEquals(
            HttpStatusCode.NotFound,
            client.get("/admin/rooms") { header(HttpHeaders.Authorization, "Bearer ${roommate.accessToken}") }.status
        )
        assertEquals(
            HttpStatusCode.NotFound,
            client.get("/admin/users") { header(HttpHeaders.Authorization, "Bearer ${roommate.accessToken}") }.status
        )
        assertEquals(
            HttpStatusCode.NotFound,
            client.get("/admin/dashboard") { header(HttpHeaders.Authorization, "Bearer ${roommate.accessToken}") }.status
        )
        assertEquals(
            HttpStatusCode.NotFound,
            client.get("/admin/audit-logs") { header(HttpHeaders.Authorization, "Bearer ${roommate.accessToken}") }.status
        )
    }

    @Test
    fun `admin tenant list masks idCard while detail endpoint returns decrypted idCard`() = testApplication {
        TestDbSupport.configureApp(this)

        val admin = loginAndActivate("admin", "123456", "AdminSecure2026")

        // GET /admin/tenants -> CCCD luôn ở dạng che, tuyệt đối không chứa bản rõ
        val listRes = client.get("/admin/tenants") {
            header(HttpHeaders.Authorization, "Bearer ${admin.accessToken}")
        }
        assertEquals(HttpStatusCode.OK, listRes.status)
        val listText = listRes.bodyAsText()
        assertFalse(listText.contains("001099012345"))
        val tenants = json.decodeFromString<List<TenantDto>>(listText)
        val anTenant = tenants.first { it.fullName == "Nguyễn Văn An" }
        assertEquals("********2345", anTenant.idCard)

        // GET /admin/tenants/{id} -> giải mã CCCD và ghi audit log TENANT_VIEW_PII
        val detailRes = client.get("/admin/tenants/${anTenant.id}") {
            header(HttpHeaders.Authorization, "Bearer ${admin.accessToken}")
        }
        assertEquals(HttpStatusCode.OK, detailRes.status)
        val anDetail = json.decodeFromString<TenantDto>(detailRes.bodyAsText())
        assertEquals("001099012345", anDetail.idCard)

        val auditRes = client.get("/admin/audit-logs?limit=20") {
            header(HttpHeaders.Authorization, "Bearer ${admin.accessToken}")
        }
        assertEquals(HttpStatusCode.OK, auditRes.status)
        val auditText = auditRes.bodyAsText()
        assertFalse(auditText.contains("001099012345"), "Audit log không được lưu CCCD bản rõ")
        val logs = json.decodeFromString<List<AuditLogDto>>(auditText)
        assertTrue(logs.any { it.action == "TENANT_VIEW_PII" && it.entityId == anTenant.id })

        // Thêm khách mới vào Phòng 103 (trống) -> đồng bộ trạng thái phòng thành 1, chuyển phòng -> gỡ user room_id & đồng bộ phòng cũ/mới
        val rooms = json.decodeFromString<List<RoomDto>>(
            client.get("/admin/rooms") { header(HttpHeaders.Authorization, "Bearer ${admin.accessToken}") }.bodyAsText()
        )
        val room103 = rooms.first { it.name == "Phòng 103" }
        val room202 = rooms.first { it.name == "Phòng 202" }
        assertEquals(0, room103.status)
        assertEquals(0, room202.status)

        val createUser103 = client.post("/admin/users") {
            header(HttpHeaders.Authorization, "Bearer ${admin.accessToken}")
            contentType(ContentType.Application.Json)
            setBody(
                """{"username":"khach103","password":"Khach103Pass","fullName":"Phạm Văn Cường","phone":"0977666555","role":"USER","roomId":${room103.id}}"""
            )
        }
        assertEquals(HttpStatusCode.Created, createUser103.status)
        val user103Id = json.decodeFromString<UserDto>(createUser103.bodyAsText()).id

        val createTenantRes = client.post("/admin/tenants") {
            header(HttpHeaders.Authorization, "Bearer ${admin.accessToken}")
            contentType(ContentType.Application.Json)
            setBody(
                """
                {
                    "fullName":"Phạm Văn Cường",
                    "phone":"+84 977 666 555",
                    "idCard":"079095009999",
                    "hometown":"Hà Nội",
                    "roomId":${room103.id},
                    "startDate":"01/12/2026",
                    "deposit":2200000
                }
                """.trimIndent()
            )
        }
        assertEquals(HttpStatusCode.Created, createTenantRes.status)
        val createdTenant = json.decodeFromString<TenantDto>(createTenantRes.bodyAsText())
        assertEquals("********9999", createdTenant.idCard)

        // Kiểm tra Phòng 103 đã chuyển sang status = 1
        val roomsAfterAdd = json.decodeFromString<List<RoomDto>>(
            client.get("/admin/rooms") { header(HttpHeaders.Authorization, "Bearer ${admin.accessToken}") }.bodyAsText()
        )
        assertEquals(1, roomsAfterAdd.first { it.id == room103.id }.status)
        assertEquals("Phạm Văn Cường", roomsAfterAdd.first { it.id == room103.id }.tenantName)

        // Chuyển khách sang Phòng 202 -> Phòng 103 về 0, Phòng 202 lên 1, tài khoản khach103 đi theo sang Phòng 202
        val moveTenantRes = client.put("/admin/tenants/${createdTenant.id}") {
            header(HttpHeaders.Authorization, "Bearer ${admin.accessToken}")
            contentType(ContentType.Application.Json)
            setBody(
                """
                {
                    "fullName":"Phạm Văn Cường",
                    "phone":"0977666555",
                    "idCard":"079095009999",
                    "hometown":"Hà Nội",
                    "roomId":${room202.id},
                    "startDate":"01/12/2026",
                    "deposit":2600000
                }
                """.trimIndent()
            )
        }
        assertEquals(HttpStatusCode.OK, moveTenantRes.status)

        val roomsAfterMove = json.decodeFromString<List<RoomDto>>(
            client.get("/admin/rooms") { header(HttpHeaders.Authorization, "Bearer ${admin.accessToken}") }.bodyAsText()
        )
        assertEquals(0, roomsAfterMove.first { it.id == room103.id }.status)
        assertEquals(1, roomsAfterMove.first { it.id == room202.id }.status)

        val usersAfterMove = json.decodeFromString<List<UserDto>>(
            client.get("/admin/users") { header(HttpHeaders.Authorization, "Bearer ${admin.accessToken}") }.bodyAsText()
        )
        assertEquals(room202.id, usersAfterMove.first { it.id == user103Id }.roomId)

        // Xóa tài khoản khách phụ -> 204 No Content và biến mất khỏi danh sách
        val delUser103 = client.delete("/admin/users/$user103Id") {
            header(HttpHeaders.Authorization, "Bearer ${admin.accessToken}")
        }
        assertEquals(HttpStatusCode.NoContent, delUser103.status)
        val usersAfterDel = json.decodeFromString<List<UserDto>>(
            client.get("/admin/users") { header(HttpHeaders.Authorization, "Bearer ${admin.accessToken}") }.bodyAsText()
        )
        assertTrue(usersAfterDel.none { it.id == user103Id })

        // Xóa khách thuê -> Phòng 202 về 0
        val delTenantRes = client.delete("/admin/tenants/${createdTenant.id}") {
            header(HttpHeaders.Authorization, "Bearer ${admin.accessToken}")
        }
        assertEquals(HttpStatusCode.NoContent, delTenantRes.status)
        val roomsAfterDel = json.decodeFromString<List<RoomDto>>(
            client.get("/admin/rooms") { header(HttpHeaders.Authorization, "Bearer ${admin.accessToken}") }.bodyAsText()
        )
        assertEquals(0, roomsAfterDel.first { it.id == room202.id }.status)
    }

    @Test
    fun `deleting room with paid invoice fails with 409 while checkout clears tenants and user links`() = testApplication {
        TestDbSupport.configureApp(this)

        val admin = loginAndActivate("admin", "123456", "AdminSecure2026")
        val rooms = json.decodeFromString<List<RoomDto>>(
            client.get("/admin/rooms") { header(HttpHeaders.Authorization, "Bearer ${admin.accessToken}") }.bodyAsText()
        )
        val room101 = rooms.first { it.name == "Phòng 101" }
        val room102 = rooms.first { it.name == "Phòng 102" }

        // Review Focus #4: Phòng 101 đã có hóa đơn thanh toán -> DELETE bị chặn 409 Conflict
        val deletePaidRoomRes = client.delete("/admin/rooms/${room101.id}") {
            header(HttpHeaders.Authorization, "Bearer ${admin.accessToken}")
        }
        assertEquals(HttpStatusCode.Conflict, deletePaidRoomRes.status)

        // POST /admin/rooms/{room102Id}/checkout -> 200 OK, status = 0, user 'binh' mất roomId, khách Bình bị gỡ
        val checkoutRes = client.post("/admin/rooms/${room102.id}/checkout") {
            header(HttpHeaders.Authorization, "Bearer ${admin.accessToken}")
        }
        assertEquals(HttpStatusCode.OK, checkoutRes.status)
        val checkedOutRoom = json.decodeFromString<RoomDto>(checkoutRes.bodyAsText())
        assertEquals(0, checkedOutRoom.status)
        assertNull(checkedOutRoom.tenantName)

        val users = json.decodeFromString<List<UserDto>>(
            client.get("/admin/users") { header(HttpHeaders.Authorization, "Bearer ${admin.accessToken}") }.bodyAsText()
        )
        val binh = users.first { it.username == "binh" }
        assertNull(binh.roomId)

        val tenants = json.decodeFromString<List<TenantDto>>(
            client.get("/admin/tenants") { header(HttpHeaders.Authorization, "Bearer ${admin.accessToken}") }.bodyAsText()
        )
        assertTrue(tenants.none { it.roomId == room102.id })

        // CRUD phòng bình thường: tạo phòng mới, trùng tên trả 409, cập nhật và xóa phòng chưa có hóa đơn đã thanh toán
        val createRoomRes = client.post("/admin/rooms") {
            header(HttpHeaders.Authorization, "Bearer ${admin.accessToken}")
            contentType(ContentType.Application.Json)
            setBody("""{"name":"Phòng 301","price":3000000,"area":25.5,"status":0,"description":"Tầng 3 mới"}""")
        }
        assertEquals(HttpStatusCode.Created, createRoomRes.status)
        val createdRoom = json.decodeFromString<RoomDto>(createRoomRes.bodyAsText())

        val dupRoomRes = client.post("/admin/rooms") {
            header(HttpHeaders.Authorization, "Bearer ${admin.accessToken}")
            contentType(ContentType.Application.Json)
            setBody("""{"name":"phòng 301","price":3100000,"area":25.0,"status":0,"description":"Trùng tên"}""")
        }
        assertEquals(HttpStatusCode.Conflict, dupRoomRes.status)

        val updateRoomRes = client.put("/admin/rooms/${createdRoom.id}") {
            header(HttpHeaders.Authorization, "Bearer ${admin.accessToken}")
            contentType(ContentType.Application.Json)
            setBody("""{"name":"Phòng 301A","price":3200000,"area":26.0,"status":0,"description":"Đã nâng cấp"}""")
        }
        assertEquals(HttpStatusCode.OK, updateRoomRes.status)
        assertEquals("Phòng 301A", json.decodeFromString<RoomDto>(updateRoomRes.bodyAsText()).name)

        val deleteNewRoomRes = client.delete("/admin/rooms/${createdRoom.id}") {
            header(HttpHeaders.Authorization, "Bearer ${admin.accessToken}")
        }
        assertEquals(HttpStatusCode.NoContent, deleteNewRoomRes.status)
    }

    @Test
    fun `updating occupied room to vacant or deleting room with payment transactions returns 409`() = testApplication {
        TestDbSupport.configureApp(this)

        val admin = loginAndActivate("admin", "123456", "AdminSecure2026")
        val rooms = json.decodeFromString<List<RoomDto>>(
            client.get("/admin/rooms") { header(HttpHeaders.Authorization, "Bearer ${admin.accessToken}") }.bodyAsText()
        )
        val room101 = rooms.first { it.name == "Phòng 101" }
        val room201 = rooms.first { it.name == "Phòng 201" }

        // Phòng 101 đang có khách thuê -> PUT với status = 0 phải bị từ chối 409 Conflict
        val resetStatusRes = client.put("/admin/rooms/${room101.id}") {
            header(HttpHeaders.Authorization, "Bearer ${admin.accessToken}")
            contentType(ContentType.Application.Json)
            setBody("""{"name":"Phòng 101","price":2600000,"area":20.0,"status":0,"description":"Cố đặt về trống"}""")
        }
        assertEquals(HttpStatusCode.Conflict, resetStatusRes.status)

        // Cập nhật Phòng 101 giữ nguyên status = 1 -> 200 OK
        val validUpdateRes = client.put("/admin/rooms/${room101.id}") {
            header(HttpHeaders.Authorization, "Bearer ${admin.accessToken}")
            contentType(ContentType.Application.Json)
            setBody("""{"name":"Phòng 101","price":2600000,"area":20.0,"status":1,"description":"Đã cập nhật giá"}""")
        }
        assertEquals(HttpStatusCode.OK, validUpdateRes.status)
        val updated101 = json.decodeFromString<RoomDto>(validUpdateRes.bodyAsText())
        assertEquals(1, updated101.status)
        assertEquals(2_600_000L, updated101.price)

        // Chèn bản ghi payment_transactions gắn với hóa đơn CHƯA thanh toán của Phòng 201
        val unpaidInvoiceId = Database.tx { c ->
            val invId = c.prepareStatement(
                "SELECT id FROM invoices WHERE room_id = ? AND is_paid = FALSE LIMIT 1"
            ).use { ps ->
                ps.setLong(1, room201.id)
                ps.executeQuery().use { rs ->
                    assertTrue(rs.next())
                    rs.getLong(1)
                }
            }
            c.prepareStatement(
                """
                INSERT INTO payment_transactions(transaction_id, invoice_id, amount, status, raw_payload)
                VALUES ('TXN-FAILED-201', ?, 100000, 'AMOUNT_MISMATCH', '{"txn":"TXN-FAILED-201"}')
                """.trimIndent()
            ).use { ps ->
                ps.setLong(1, invId)
                ps.executeUpdate()
            }
            invId
        }

        // DELETE Phòng 201 có lịch sử giao dịch cổng thanh toán -> 409 Conflict (không phải 500 FK error)
        val deleteTxnRoomRes = client.delete("/admin/rooms/${room201.id}") {
            header(HttpHeaders.Authorization, "Bearer ${admin.accessToken}")
        }
        assertEquals(HttpStatusCode.Conflict, deleteTxnRoomRes.status)

        // Phòng 201 và bản ghi giao dịch phải còn nguyên vẹn
        val (roomStillExists, txnStillExists) = Database.tx { c ->
            val rExists = c.prepareStatement("SELECT 1 FROM rooms WHERE id = ?").use { ps ->
                ps.setLong(1, room201.id)
                ps.executeQuery().use { it.next() }
            }
            val tExists = c.prepareStatement(
                "SELECT 1 FROM payment_transactions WHERE transaction_id = 'TXN-FAILED-201' AND invoice_id = ?"
            ).use { ps ->
                ps.setLong(1, unpaidInvoiceId)
                ps.executeQuery().use { it.next() }
            }
            rExists to tExists
        }
        assertTrue(roomStillExists)
        assertTrue(txnStillExists)
    }

    @Test
    fun `admin cannot lock demote or delete own active account`() = testApplication {
        TestDbSupport.configureApp(this)

        val admin = loginAndActivate("admin", "123456", "AdminSecure2026")
        val an = loginAndActivate("an", "123456", "AnSecure2026")
        val adminId = admin.user.id

        // Không được tự khóa qua PATCH /active
        val selfLock = client.patch("/admin/users/$adminId/active") {
            header(HttpHeaders.Authorization, "Bearer ${admin.accessToken}")
            contentType(ContentType.Application.Json)
            setBody("""{"isActive":false}""")
        }
        assertTrue(selfLock.status == HttpStatusCode.BadRequest || selfLock.status == HttpStatusCode.Conflict)

        // Không được tự hạ quyền qua PUT
        val selfDemote = client.put("/admin/users/$adminId") {
            header(HttpHeaders.Authorization, "Bearer ${admin.accessToken}")
            contentType(ContentType.Application.Json)
            setBody("""{"fullName":"Quản Trị Viên","phone":"0909888999","role":"USER","roomId":null,"isActive":true}""")
        }
        assertTrue(selfDemote.status == HttpStatusCode.BadRequest || selfDemote.status == HttpStatusCode.Conflict)

        // Không được tự khóa qua PUT
        val selfDisableViaPut = client.put("/admin/users/$adminId") {
            header(HttpHeaders.Authorization, "Bearer ${admin.accessToken}")
            contentType(ContentType.Application.Json)
            setBody("""{"fullName":"Quản Trị Viên","phone":"0909888999","role":"ADMIN","roomId":null,"isActive":false}""")
        }
        assertTrue(selfDisableViaPut.status == HttpStatusCode.BadRequest || selfDisableViaPut.status == HttpStatusCode.Conflict)

        // Không được tự xóa qua DELETE
        val selfDelete = client.delete("/admin/users/$adminId") {
            header(HttpHeaders.Authorization, "Bearer ${admin.accessToken}")
        }
        assertTrue(selfDelete.status == HttpStatusCode.BadRequest || selfDelete.status == HttpStatusCode.Conflict)

        // Khóa tài khoản khác ('an') -> thu hồi toàn bộ refresh token và vô hiệu hóa JWT hiện tại tức thì
        val lockAn = client.patch("/admin/users/${an.user.id}/active") {
            header(HttpHeaders.Authorization, "Bearer ${admin.accessToken}")
            contentType(ContentType.Application.Json)
            setBody("""{"isActive":false}""")
        }
        assertEquals(HttpStatusCode.OK, lockAn.status)
        assertFalse(json.decodeFromString<UserDto>(lockAn.bodyAsText()).isActive)

        val refreshAn = client.post("/auth/refresh") {
            contentType(ContentType.Application.Json)
            setBody("""{"refreshToken":"${an.refreshToken}"}""")
        }
        assertEquals(HttpStatusCode.Unauthorized, refreshAn.status)

        val anPortalAfterLock = client.get("/me/portal") {
            header(HttpHeaders.Authorization, "Bearer ${an.accessToken}")
        }
        assertEquals(HttpStatusCode.Forbidden, anPortalAfterLock.status)

        // Đổi vai trò của 'binh' (USER -> ADMIN) cũng phải thu hồi toàn bộ refresh token hiện có
        val binh = loginAndActivate("binh", "123456", "BinhSecure2026")
        val promoteBinh = client.put("/admin/users/${binh.user.id}") {
            header(HttpHeaders.Authorization, "Bearer ${admin.accessToken}")
            contentType(ContentType.Application.Json)
            setBody("""{"fullName":"Trần Thị Bình","phone":"0912345678","role":"ADMIN","roomId":${binh.user.roomId},"isActive":true}""")
        }
        assertEquals(HttpStatusCode.OK, promoteBinh.status)
        assertEquals("ADMIN", json.decodeFromString<UserDto>(promoteBinh.bodyAsText()).role)

        val binhRefreshAfterRoleChange = client.post("/auth/refresh") {
            contentType(ContentType.Application.Json)
            setBody("""{"refreshToken":"${binh.refreshToken}"}""")
        }
        assertEquals(HttpStatusCode.Unauthorized, binhRefreshAfterRoleChange.status)
    }

    @Test
    fun `admin password reset revokes refresh tokens forces password change and clears LoginGuard lockout`() = testApplication {
        TestDbSupport.configureApp(this)

        val admin = loginAndActivate("admin", "123456", "AdminSecure2026")

        // 'binh' đăng nhập từ thiết bị riêng (X-Forwarded-For khác để không đụng IP rate-limit của admin)
        val binhLoginRes = client.post("/auth/login") {
            header("X-Forwarded-For", "10.0.0.2")
            contentType(ContentType.Application.Json)
            setBody("""{"identifier":"binh","password":"123456","rememberMe":true}""")
        }
        assertEquals(HttpStatusCode.OK, binhLoginRes.status)
        val binhAuth = json.decodeFromString<AuthResponse>(binhLoginRes.bodyAsText())
        val binhChangeRes = client.post("/auth/change-password") {
            header("X-Forwarded-For", "10.0.0.2")
            header(HttpHeaders.Authorization, "Bearer ${binhAuth.accessToken}")
            contentType(ContentType.Application.Json)
            setBody("""{"oldPassword":"123456","newPassword":"BinhSecure2026","refreshToken":"${binhAuth.refreshToken}"}""")
        }
        assertEquals(HttpStatusCode.OK, binhChangeRes.status)

        // Sai mật khẩu 5 lần -> bị LoginGuard khóa tạm thời (429)
        repeat(5) {
            val fail = client.post("/auth/login") {
                header("X-Forwarded-For", "10.0.0.2")
                contentType(ContentType.Application.Json)
                setBody("""{"identifier":"binh","password":"WrongPassword99"}""")
            }
            assertEquals(HttpStatusCode.Unauthorized, fail.status)
        }
        val lockedLogin = client.post("/auth/login") {
            header("X-Forwarded-For", "10.0.0.2")
            contentType(ContentType.Application.Json)
            setBody("""{"identifier":"binh","password":"BinhSecure2026"}""")
        }
        assertEquals(HttpStatusCode.TooManyRequests, lockedLogin.status)

        // Admin đặt lại mật khẩu -> bật mustChangePassword, thu hồi refresh token cũ, gỡ khóa LoginGuard
        val resetRes = client.post("/admin/users/${binhAuth.user.id}/reset-password") {
            header(HttpHeaders.Authorization, "Bearer ${admin.accessToken}")
            contentType(ContentType.Application.Json)
            setBody("""{"newPassword":"BinhReset2026"}""")
        }
        assertEquals(HttpStatusCode.OK, resetRes.status)
        assertTrue(json.decodeFromString<UserDto>(resetRes.bodyAsText()).mustChangePassword)

        val binhOldRefresh = client.post("/auth/refresh") {
            header("X-Forwarded-For", "10.0.0.2")
            contentType(ContentType.Application.Json)
            setBody("""{"refreshToken":"${binhAuth.refreshToken}"}""")
        }
        assertEquals(HttpStatusCode.Unauthorized, binhOldRefresh.status)

        val binhNewLogin = client.post("/auth/login") {
            header("X-Forwarded-For", "10.0.0.2")
            contentType(ContentType.Application.Json)
            setBody("""{"identifier":"binh","password":"BinhReset2026"}""")
        }
        assertEquals(HttpStatusCode.OK, binhNewLogin.status)
        assertTrue(json.decodeFromString<AuthResponse>(binhNewLogin.bodyAsText()).user.mustChangePassword)
    }

    @Test
    fun `admin user anti-squatting rules settings tier validation dashboard and audit limits work`() = testApplication {
        TestDbSupport.configureApp(this)

        val admin = loginAndActivate("admin", "123456", "AdminSecure2026")

        // Carry-Forward Ruling: POST /admin/users từ chối username giống SĐT (400), SĐT không hợp lệ (400), trùng phone_norm (409)
        val phoneLikeUser = client.post("/admin/users") {
            header(HttpHeaders.Authorization, "Bearer ${admin.accessToken}")
            contentType(ContentType.Application.Json)
            setBody("""{"username":"0933444555","password":"ValidPass2026","fullName":"Test","phone":"0933444555","role":"USER"}""")
        }
        assertEquals(HttpStatusCode.BadRequest, phoneLikeUser.status)

        val invalidPhone = client.post("/admin/users") {
            header(HttpHeaders.Authorization, "Bearer ${admin.accessToken}")
            contentType(ContentType.Application.Json)
            setBody("""{"username":"validuser1","password":"ValidPass2026","fullName":"Test","phone":"abc123","role":"USER"}""")
        }
        assertEquals(HttpStatusCode.BadRequest, invalidPhone.status)

        val dupPhoneCreate = client.post("/admin/users") {
            header(HttpHeaders.Authorization, "Bearer ${admin.accessToken}")
            contentType(ContentType.Application.Json)
            setBody("""{"username":"validuser2","password":"ValidPass2026","fullName":"Test","phone":"+84 901 234 567","role":"USER"}""")
        }
        assertEquals(HttpStatusCode.Conflict, dupPhoneCreate.status)

        // PUT /admin/users/{binhId} không được trùng SĐT của 'an' (409), nhưng được giữ SĐT của chính mình định dạng +84 (200)
        val users = json.decodeFromString<List<UserDto>>(
            client.get("/admin/users") { header(HttpHeaders.Authorization, "Bearer ${admin.accessToken}") }.bodyAsText()
        )
        val binh = users.first { it.username == "binh" }

        val dupPhoneUpdate = client.put("/admin/users/${binh.id}") {
            header(HttpHeaders.Authorization, "Bearer ${admin.accessToken}")
            contentType(ContentType.Application.Json)
            setBody("""{"fullName":"Trần Thị Bình","phone":"+84 901 234 567","role":"USER","roomId":${binh.roomId},"isActive":true}""")
        }
        assertEquals(HttpStatusCode.Conflict, dupPhoneUpdate.status)

        val ownPhoneUpdate = client.put("/admin/users/${binh.id}") {
            header(HttpHeaders.Authorization, "Bearer ${admin.accessToken}")
            contentType(ContentType.Application.Json)
            setBody("""{"fullName":"Trần Thị Bình","phone":"+84 912 345 678","role":"USER","roomId":${binh.roomId},"isActive":true}""")
        }
        assertEquals(HttpStatusCode.OK, ownPhoneUpdate.status)

        // PUT /admin/settings kiểm tra cú pháp bậc thang
        val badTier1 = client.put("/admin/settings") {
            header(HttpHeaders.Authorization, "Bearer ${admin.accessToken}")
            contentType(ContentType.Application.Json)
            setBody("""{"electricRate":3500,"waterRate":15000,"serviceFee":100000,"landlordPhone":"0909888999","electricTiers":"bad-syntax","waterTiers":""}""")
        }
        assertEquals(HttpStatusCode.BadRequest, badTier1.status)

        val badTier2 = client.put("/admin/settings") {
            header(HttpHeaders.Authorization, "Bearer ${admin.accessToken}")
            contentType(ContentType.Application.Json)
            setBody("""{"electricRate":3500,"waterRate":15000,"serviceFee":100000,"landlordPhone":"0909888999","electricTiers":"50:2000,100:2500","waterTiers":""}""")
        }
        assertEquals(HttpStatusCode.BadRequest, badTier2.status)

        val badTier3 = client.put("/admin/settings") {
            header(HttpHeaders.Authorization, "Bearer ${admin.accessToken}")
            contentType(ContentType.Application.Json)
            setBody("""{"electricRate":3500,"waterRate":15000,"serviceFee":100000,"landlordPhone":"0909888999","electricTiers":"100:2000,50:2500,-:3000","waterTiers":""}""")
        }
        assertEquals(HttpStatusCode.BadRequest, badTier3.status)

        val goodSettings = client.put("/admin/settings") {
            header(HttpHeaders.Authorization, "Bearer ${admin.accessToken}")
            contentType(ContentType.Application.Json)
            setBody("""{"electricRate":3500,"waterRate":18000,"serviceFee":120000,"landlordPhone":"0909777888","electricTiers":"50:1984,100:2050,-:2998","waterTiers":"10:15000,-:20000"}""")
        }
        assertEquals(HttpStatusCode.OK, goodSettings.status)
        val savedSettings = json.decodeFromString<BillingSettingsDto>(
            client.get("/admin/settings") { header(HttpHeaders.Authorization, "Bearer ${admin.accessToken}") }.bodyAsText()
        )
        assertEquals("50:1984,100:2050,-:2998", savedSettings.electricTiers)
        assertEquals("0909777888", savedSettings.landlordPhone)

        // GET /admin/dashboard khớp dữ liệu mẫu
        val dashRes = client.get("/admin/dashboard") {
            header(HttpHeaders.Authorization, "Bearer ${admin.accessToken}")
        }
        assertEquals(HttpStatusCode.OK, dashRes.status)
        val dash = json.decodeFromString<DashboardStatsDto>(dashRes.bodyAsText())
        assertEquals(5, dash.totalRooms)
        assertEquals(2, dash.availableRooms)
        assertEquals(3, dash.occupiedRooms)
        assertEquals(3, dash.totalTenants)
        assertEquals(7_800_000L, dash.totalDeposit)
        assertEquals(1, dash.paidInvoices)
        assertEquals(2, dash.unpaidInvoices)
        assertEquals(3, dash.totalUsers)
        assertEquals(1, dash.adminCount)
        assertEquals(3, dash.activeUsers)

        // GET /admin/audit-logs?limit=2 tôn trọng tham số limit
        val limitedLogsRes = client.get("/admin/audit-logs?limit=2") {
            header(HttpHeaders.Authorization, "Bearer ${admin.accessToken}")
        }
        assertEquals(HttpStatusCode.OK, limitedLogsRes.status)
        val limitedLogs = json.decodeFromString<List<AuditLogDto>>(limitedLogsRes.bodyAsText())
        assertEquals(2, limitedLogs.size)
        assertTrue(limitedLogs[0].id > limitedLogs[1].id)
    }

    @Test
    fun `malformed tier config and malformed json return sanitized 400 without leaking jdk or serialization internals`() = testApplication {
        TestDbSupport.configureApp(this)

        val admin = loginAndActivate("admin", "123456", "AdminSecure2026")

        // Chuỗi bậc thang không phải số ("abc:2000,-:3000") -> 400 tiếng Việt, không lộ NumberFormatException / "For input string"
        val nonNumericTierRes = client.put("/admin/settings") {
            header(HttpHeaders.Authorization, "Bearer ${admin.accessToken}")
            contentType(ContentType.Application.Json)
            setBody("""{"electricRate":3500,"waterRate":15000,"serviceFee":100000,"landlordPhone":"0909888999","electricTiers":"abc:2000,-:3000","waterTiers":""}""")
        }
        assertEquals(HttpStatusCode.BadRequest, nonNumericTierRes.status)
        val tierBody = nonNumericTierRes.bodyAsText()
        assertFalse(tierBody.contains("For input string"), "Không được lộ thông điệp NumberFormatException: $tierBody")
        assertFalse(tierBody.contains("NumberFormatException"), "Không được lộ tên lớp ngoại lệ JDK: $tierBody")
        val tierErr = json.decodeFromString<ErrorResponse>(tierBody)
        assertEquals("BAD_REQUEST", tierErr.error)
        assertTrue(tierErr.message.orEmpty().contains("bậc thang"), "Phải trả thông báo tiếng Việt hợp lệ: $tierBody")

        // JSON sai cú pháp trên POST /auth/login -> 400 BAD_REQUEST cố định, không lộ chi tiết kotlinx.serialization
        val brokenJsonRes = client.post("/auth/login") {
            header("X-Forwarded-For", "10.0.0.9")
            contentType(ContentType.Application.Json)
            setBody("""{"identifier": "admin", "password": """)
        }
        assertEquals(HttpStatusCode.BadRequest, brokenJsonRes.status)
        val brokenJsonBody = brokenJsonRes.bodyAsText()
        assertFalse(brokenJsonBody.contains("kotlinx.serialization"), "Không lộ kotlinx.serialization: $brokenJsonBody")
        assertFalse(brokenJsonBody.contains("JsonDecodingException"), "Không lộ JsonDecodingException: $brokenJsonBody")
        assertFalse(brokenJsonBody.contains("LoginRequest"), "Không lộ tên DTO nội bộ: $brokenJsonBody")
        val brokenJsonErr = json.decodeFromString<ErrorResponse>(brokenJsonBody)
        assertEquals("BAD_REQUEST", brokenJsonErr.error)
        assertEquals("Dữ liệu gửi lên không hợp lệ", brokenJsonErr.message)

        // JSON thiếu trường bắt buộc trên POST /auth/login -> 400 BAD_REQUEST cố định, không lộ MissingFieldException / tên field
        val missingFieldRes = client.post("/auth/login") {
            header("X-Forwarded-For", "10.0.0.9")
            contentType(ContentType.Application.Json)
            setBody("""{"identifier": "admin"}""")
        }
        assertEquals(HttpStatusCode.BadRequest, missingFieldRes.status)
        val missingFieldBody = missingFieldRes.bodyAsText()
        assertFalse(missingFieldBody.contains("MissingFieldException"), "Không lộ MissingFieldException: $missingFieldBody")
        assertFalse(missingFieldBody.contains("LoginRequest"), "Không lộ tên DTO nội bộ: $missingFieldBody")
        assertFalse(missingFieldBody.contains("password"), "Không lộ tên trường nội bộ trong thông báo lỗi: $missingFieldBody")
        val missingFieldErr = json.decodeFromString<ErrorResponse>(missingFieldBody)
        assertEquals("BAD_REQUEST", missingFieldErr.error)
        assertEquals("Dữ liệu gửi lên không hợp lệ", missingFieldErr.message)

        // Tham số nhạy cảm trên URL -> 400 SENSITIVE_DATA_IN_URL
        val sensitiveUrlRes = client.get("/health?token=secret123")
        assertEquals(HttpStatusCode.BadRequest, sensitiveUrlRes.status)
        val sensitiveErr = json.decodeFromString<ErrorResponse>(sensitiveUrlRes.bodyAsText())
        assertEquals("SENSITIVE_DATA_IN_URL", sensitiveErr.error)
        assertNull(sensitiveErr.message)
    }
}
