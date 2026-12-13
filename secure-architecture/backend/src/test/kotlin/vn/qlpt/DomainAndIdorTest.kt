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
import vn.qlpt.model.BoardingHouseDto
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
        newPassword: String,
        forwardedIp: String = "10.2.0.1"
    ): AuthResponse {
        val loginRes = client.post("/auth/login") {
            header("X-Forwarded-For", forwardedIp)
            contentType(ContentType.Application.Json)
            setBody("""{"identifier":"$identifier","password":"$initialPassword","rememberMe":true}""")
        }
        assertEquals(HttpStatusCode.OK, loginRes.status)
        val auth = json.decodeFromString<AuthResponse>(loginRes.bodyAsText())
        if (auth.user.mustChangePassword) {
            val changeRes = client.post("/auth/change-password") {
                header("X-Forwarded-For", forwardedIp)
                header(HttpHeaders.Authorization, "Bearer ${auth.accessToken}")
                contentType(ContentType.Application.Json)
                setBody("""{"oldPassword":"$initialPassword","newPassword":"$newPassword","refreshToken":"${auth.refreshToken}"}""")
            }
            assertEquals(HttpStatusCode.OK, changeRes.status)
        }
        return auth
    }

    @Test
    fun `strict 3-role separation blocks ADMIN from landlord APIs LANDLORD from admin APIs and TENANT from both`() = testApplication {
        TestDbSupport.configureApp(this)

        val admin = loginAndActivate("admin", "123456", "RootGuard2026", "10.2.0.10")
        val landlord = loginAndActivate("chutro", "123456", "OwnerSafe2026", "10.2.0.11")
        val an = loginAndActivate("an", "123456", "SafeTenant2026", "10.2.0.12")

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

        // Bạn cùng phòng khác SĐT/userId không thấy hồ sơ PII của Nguyễn Văn An
        val room101Id = anPortal.myRoom!!.id
        val createRoommateRes = client.post("/admin/users") {
            header(HttpHeaders.Authorization, "Bearer ${admin.accessToken}")
            contentType(ContentType.Application.Json)
            setBody(
                """
                {
                    "username":"banphong101",
                    "password":"RoommateSafe2026",
                    "fullName":"Bạn Cùng Phòng",
                    "phone":"0988111222",
                    "role":"TENANT",
                    "roomId":$room101Id,
                    "isActive":true
                }
                """.trimIndent()
            )
        }
        assertEquals(HttpStatusCode.Created, createRoommateRes.status)
        val roommate = loginAndActivate("banphong101", "RoommateSafe2026", "RoommateNew2026", "10.2.0.13")

        val roommatePortalText = client.get("/me/portal") {
            header(HttpHeaders.Authorization, "Bearer ${roommate.accessToken}")
        }.bodyAsText()
        assertFalse(roommatePortalText.contains("001099012345"))
        assertFalse(roommatePortalText.contains("********2345"))
        assertFalse(roommatePortalText.contains("Nguyễn Văn An"))

        // ADMIN không được phép gọi bất kỳ API nghiệp vụ /landlord/* nào (trả 404)
        for (path in listOf("/landlord/houses", "/landlord/rooms", "/landlord/tenants", "/landlord/invoices", "/landlord/dashboard")) {
            assertEquals(
                HttpStatusCode.NotFound,
                client.get(path) { header(HttpHeaders.Authorization, "Bearer ${admin.accessToken}") }.status,
                "ADMIN phải nhận 404 tại $path"
            )
        }

        // LANDLORD gọi API /landlord/* hợp lệ (200 OK), nhưng gọi /admin/* bị chặn 404
        assertEquals(
            HttpStatusCode.OK,
            client.get("/landlord/houses") { header(HttpHeaders.Authorization, "Bearer ${landlord.accessToken}") }.status
        )
        for (path in listOf("/admin/users", "/admin/dashboard", "/admin/audit-logs")) {
            assertEquals(
                HttpStatusCode.NotFound,
                client.get(path) { header(HttpHeaders.Authorization, "Bearer ${landlord.accessToken}") }.status,
                "LANDLORD phải nhận 404 tại $path"
            )
        }

        // TENANT không được phép gọi cả /admin/* lẫn /landlord/* (trả 404)
        for (path in listOf("/admin/users", "/admin/dashboard", "/admin/audit-logs", "/landlord/houses", "/landlord/rooms", "/landlord/tenants", "/landlord/invoices")) {
            assertEquals(
                HttpStatusCode.NotFound,
                client.get(path) { header(HttpHeaders.Authorization, "Bearer ${roommate.accessToken}") }.status,
                "TENANT phải nhận 404 tại $path"
            )
        }
    }

    @Test
    fun `cross-landlord anti-IDOR blocks landlord B from viewing or mutating landlord A houses rooms and tenants`() = testApplication {
        TestDbSupport.configureApp(this)

        val admin = loginAndActivate("admin", "123456", "RootGuard2026", "10.2.1.1")
        val landlordA = loginAndActivate("chutro", "123456", "OwnerSafe2026", "10.2.1.2")

        // Admin tạo Chủ trọ B độc lập
        val createB = client.post("/admin/users") {
            header(HttpHeaders.Authorization, "Bearer ${admin.accessToken}")
            contentType(ContentType.Application.Json)
            setBody("""{"username":"chutro_b","password":"SecondOwner2026","fullName":"Chủ Trọ B","phone":"0944555666","role":"LANDLORD"}""")
        }
        assertEquals(HttpStatusCode.Created, createB.status)
        val landlordB = loginAndActivate("chutro_b", "SecondOwner2026", "OwnerBSecure2026", "10.2.1.3")

        val housesA = json.decodeFromString<List<BoardingHouseDto>>(
            client.get("/landlord/houses") { header(HttpHeaders.Authorization, "Bearer ${landlordA.accessToken}") }.bodyAsText()
        )
        assertEquals(2, housesA.size)
        val houseA1 = housesA.first()

        val roomsA = json.decodeFromString<List<RoomDto>>(
            client.get("/landlord/rooms") { header(HttpHeaders.Authorization, "Bearer ${landlordA.accessToken}") }.bodyAsText()
        )
        val roomA101 = roomsA.first { it.houseId == houseA1.id && it.name == "Phòng 101" }

        val tenantsA = json.decodeFromString<List<TenantDto>>(
            client.get("/landlord/tenants") { header(HttpHeaders.Authorization, "Bearer ${landlordA.accessToken}") }.bodyAsText()
        )
        val anTenant = tenantsA.first { it.fullName == "Nguyễn Văn An" }

        // Landlord B mới tạo chưa có dãy trọ nào -> danh sách rỗng, không thấy dãy/phòng/khách của Landlord A
        assertEquals(
            0,
            json.decodeFromString<List<BoardingHouseDto>>(
                client.get("/landlord/houses") { header(HttpHeaders.Authorization, "Bearer ${landlordB.accessToken}") }.bodyAsText()
            ).size
        )
        assertEquals(
            0,
            json.decodeFromString<List<RoomDto>>(
                client.get("/landlord/rooms") { header(HttpHeaders.Authorization, "Bearer ${landlordB.accessToken}") }.bodyAsText()
            ).size
        )
        assertEquals(
            0,
            json.decodeFromString<List<TenantDto>>(
                client.get("/landlord/tenants") { header(HttpHeaders.Authorization, "Bearer ${landlordB.accessToken}") }.bodyAsText()
            ).size
        )

        // Landlord B tạo Dãy C của riêng mình (cũng được đặt tên giống Dãy A vì khác landlord_id)
        val createHouseB = client.post("/landlord/houses") {
            header(HttpHeaders.Authorization, "Bearer ${landlordB.accessToken}")
            contentType(ContentType.Application.Json)
            setBody("""{"name":"${houseA1.name}","address":"Hà Đông","contactPhone":"0944555666","electricRate":4000,"waterRate":20000,"serviceFee":90000}""")
        }
        assertEquals(HttpStatusCode.Created, createHouseB.status)

        // Mọi thao tác IDOR của Landlord B sang tài nguyên của Landlord A đều trả 404 NotFound
        assertEquals(
            HttpStatusCode.NotFound,
            client.put("/landlord/houses/${houseA1.id}") {
                header(HttpHeaders.Authorization, "Bearer ${landlordB.accessToken}")
                contentType(ContentType.Application.Json)
                setBody("""{"name":"Chiếm Dãy A","address":"Hack","contactPhone":"0944555666","electricRate":1,"waterRate":1,"serviceFee":1}""")
            }.status
        )
        assertEquals(
            HttpStatusCode.NotFound,
            client.delete("/landlord/houses/${houseA1.id}") { header(HttpHeaders.Authorization, "Bearer ${landlordB.accessToken}") }.status
        )
        assertEquals(
            HttpStatusCode.NotFound,
            client.post("/landlord/rooms") {
                header(HttpHeaders.Authorization, "Bearer ${landlordB.accessToken}")
                contentType(ContentType.Application.Json)
                setBody("""{"houseId":${houseA1.id},"name":"Phòng Lạ","price":2000000,"area":20.0,"status":0}""")
            }.status
        )
        assertEquals(
            HttpStatusCode.NotFound,
            client.put("/landlord/rooms/${roomA101.id}") {
                header(HttpHeaders.Authorization, "Bearer ${landlordB.accessToken}")
                contentType(ContentType.Application.Json)
                setBody("""{"houseId":${houseA1.id},"name":"Phòng 101","price":2000000,"area":20.0,"status":1}""")
            }.status
        )
        assertEquals(
            HttpStatusCode.NotFound,
            client.post("/landlord/rooms/${roomA101.id}/checkout") { header(HttpHeaders.Authorization, "Bearer ${landlordB.accessToken}") }.status
        )
        assertEquals(
            HttpStatusCode.NotFound,
            client.get("/landlord/tenants/${anTenant.id}") { header(HttpHeaders.Authorization, "Bearer ${landlordB.accessToken}") }.status
        )
        assertEquals(
            HttpStatusCode.NotFound,
            client.delete("/landlord/tenants/${anTenant.id}") { header(HttpHeaders.Authorization, "Bearer ${landlordB.accessToken}") }.status
        )
    }

    @Test
    fun `landlord multi-house supports duplicate room names across houses masks PII in list and audits detail decryption`() = testApplication {
        TestDbSupport.configureApp(this)

        val admin = loginAndActivate("admin", "123456", "RootGuard2026", "10.2.2.1")
        val landlord = loginAndActivate("chutro", "123456", "OwnerSafe2026", "10.2.2.2")

        val houses = json.decodeFromString<List<BoardingHouseDto>>(
            client.get("/landlord/houses") { header(HttpHeaders.Authorization, "Bearer ${landlord.accessToken}") }.bodyAsText()
        )
        val houseA = houses.first { it.name.contains("Dãy A") }
        val houseB = houses.first { it.name.contains("Dãy B") }

        // Trùng tên "Phòng 102" trong cùng Dãy A -> 409 Conflict
        val dupInSameHouse = client.post("/landlord/rooms") {
            header(HttpHeaders.Authorization, "Bearer ${landlord.accessToken}")
            contentType(ContentType.Application.Json)
            setBody("""{"houseId":${houseA.id},"name":"phòng 102","price":2500000,"area":20.0,"status":0}""")
        }
        assertEquals(HttpStatusCode.Conflict, dupInSameHouse.status)

        // Nhưng tạo "Phòng 102" ở Dãy B -> 201 Created thành công!
        val sameNameInHouseB = client.post("/landlord/rooms") {
            header(HttpHeaders.Authorization, "Bearer ${landlord.accessToken}")
            contentType(ContentType.Application.Json)
            setBody("""{"houseId":${houseB.id},"name":"Phòng 102","price":2700000,"area":22.0,"status":0,"description":"Dãy B P.102"}""")
        }
        assertEquals(HttpStatusCode.Created, sameNameInHouseB.status)
        val createdRoomB102 = json.decodeFromString<RoomDto>(sameNameInHouseB.bodyAsText())
        assertEquals(houseB.id, createdRoomB102.houseId)
        assertEquals(houseB.name, createdRoomB102.houseName)

        // Lọc phòng theo houseId chỉ trả về phòng thuộc dãy đó
        val roomsHouseB = json.decodeFromString<List<RoomDto>>(
            client.get("/landlord/rooms?houseId=${houseB.id}") { header(HttpHeaders.Authorization, "Bearer ${landlord.accessToken}") }.bodyAsText()
        )
        assertTrue(roomsHouseB.all { it.houseId == houseB.id })
        assertTrue(roomsHouseB.any { it.name == "Phòng 102" })

        // Xóa Dãy A đang có phòng / hóa đơn đã thanh toán -> 409 Conflict; tạo Dãy Tạm trống và xóa -> 204
        assertEquals(
            HttpStatusCode.Conflict,
            client.delete("/landlord/houses/${houseA.id}") { header(HttpHeaders.Authorization, "Bearer ${landlord.accessToken}") }.status
        )
        val tempHouseRes = client.post("/landlord/houses") {
            header(HttpHeaders.Authorization, "Bearer ${landlord.accessToken}")
            contentType(ContentType.Application.Json)
            setBody("""{"name":"Dãy Tạm","address":"Thử nghiệm","contactPhone":"0909888999"}""")
        }
        assertEquals(HttpStatusCode.Created, tempHouseRes.status)
        val tempHouse = json.decodeFromString<BoardingHouseDto>(tempHouseRes.bodyAsText())
        assertEquals(
            HttpStatusCode.NoContent,
            client.delete("/landlord/houses/${tempHouse.id}") { header(HttpHeaders.Authorization, "Bearer ${landlord.accessToken}") }.status
        )

        // GET /landlord/tenants che CCCD; GET /landlord/tenants/{id} giải mã và ghi TENANT_VIEW_PII
        val listRes = client.get("/landlord/tenants") {
            header(HttpHeaders.Authorization, "Bearer ${landlord.accessToken}")
        }
        assertEquals(HttpStatusCode.OK, listRes.status)
        val listText = listRes.bodyAsText()
        assertFalse(listText.contains("001099012345"))
        val tenants = json.decodeFromString<List<TenantDto>>(listText)
        val anTenant = tenants.first { it.fullName == "Nguyễn Văn An" }
        assertEquals("********2345", anTenant.idCard)

        val detailRes = client.get("/landlord/tenants/${anTenant.id}") {
            header(HttpHeaders.Authorization, "Bearer ${landlord.accessToken}")
        }
        assertEquals(HttpStatusCode.OK, detailRes.status)
        assertEquals("001099012345", json.decodeFromString<TenantDto>(detailRes.bodyAsText()).idCard)

        val auditText = client.get("/admin/audit-logs?limit=20") {
            header(HttpHeaders.Authorization, "Bearer ${admin.accessToken}")
        }.bodyAsText()
        assertFalse(auditText.contains("001099012345"))
        val logs = json.decodeFromString<List<AuditLogDto>>(auditText)
        assertTrue(logs.any { it.action == "TENANT_VIEW_PII" && it.entityId == anTenant.id && it.actorUsername == "chutro" })
    }

    @Test
    fun `deleting room with paid invoice or gateway txn fails with 409 while checkout unlinks user_id and phone`() = testApplication {
        TestDbSupport.configureApp(this)

        val admin = loginAndActivate("admin", "123456", "RootGuard2026", "10.2.3.1")
        val landlord = loginAndActivate("chutro", "123456", "OwnerSafe2026", "10.2.3.2")

        val rooms = json.decodeFromString<List<RoomDto>>(
            client.get("/landlord/rooms") { header(HttpHeaders.Authorization, "Bearer ${landlord.accessToken}") }.bodyAsText()
        )
        val roomA101 = rooms.first { it.houseName.contains("Dãy A") && it.name == "Phòng 101" }
        val roomA102 = rooms.first { it.houseName.contains("Dãy A") && it.name == "Phòng 102" }
        val roomB201 = rooms.first { it.houseName.contains("Dãy B") && it.name == "Phòng 201" }

        // Phòng 101 Dãy A có hóa đơn đã thanh toán -> DELETE bị chặn 409
        assertEquals(
            HttpStatusCode.Conflict,
            client.delete("/landlord/rooms/${roomA101.id}") { header(HttpHeaders.Authorization, "Bearer ${landlord.accessToken}") }.status
        )

        // Phòng đang có khách thuê -> PUT status = 0 bị chặn 409
        val resetStatusRes = client.put("/landlord/rooms/${roomA101.id}") {
            header(HttpHeaders.Authorization, "Bearer ${landlord.accessToken}")
            contentType(ContentType.Application.Json)
            setBody("""{"houseId":${roomA101.houseId},"name":"Phòng 101","price":2600000,"area":20.0,"status":0,"description":"Cố đặt về trống"}""")
        }
        assertEquals(HttpStatusCode.Conflict, resetStatusRes.status)

        // Review Focus #3: Checkout Phòng 102 Dãy A -> gỡ sạch room_id của 'binh' (kể cả khi SĐT hiển thị từng đổi, vì khớp theo user_id)
        val checkoutRes = client.post("/landlord/rooms/${roomA102.id}/checkout") {
            header(HttpHeaders.Authorization, "Bearer ${landlord.accessToken}")
        }
        assertEquals(HttpStatusCode.OK, checkoutRes.status)
        assertEquals(0, json.decodeFromString<RoomDto>(checkoutRes.bodyAsText()).status)

        val users = json.decodeFromString<List<UserDto>>(
            client.get("/admin/users") { header(HttpHeaders.Authorization, "Bearer ${admin.accessToken}") }.bodyAsText()
        )
        assertNull(users.first { it.username == "binh" }.roomId)

        // Phòng 201 Dãy B có bản ghi payment_transactions -> DELETE bị chặn 409
        Database.tx { c ->
            val invId = c.prepareStatement("SELECT id FROM invoices WHERE room_id = ? AND is_paid = FALSE LIMIT 1").use { ps ->
                ps.setLong(1, roomB201.id)
                ps.executeQuery().use { rs -> assertTrue(rs.next()); rs.getLong(1) }
            }
            c.prepareStatement(
                "INSERT INTO payment_transactions(transaction_id, invoice_id, amount, status, raw_payload) VALUES ('TXN-FAILED-201', ?, 100000, 'AMOUNT_MISMATCH', '{}')"
            ).use { ps ->
                ps.setLong(1, invId)
                ps.executeUpdate()
            }
        }
        assertEquals(
            HttpStatusCode.Conflict,
            client.delete("/landlord/rooms/${roomB201.id}") { header(HttpHeaders.Authorization, "Bearer ${landlord.accessToken}") }.status
        )
    }

    @Test
    fun `admin self-protection session revocation password reset and sanitized 400 validation work`() = testApplication {
        TestDbSupport.configureApp(this)

        val admin = loginAndActivate("admin", "123456", "RootGuard2026", "10.2.4.1")
        val landlord = loginAndActivate("chutro", "123456", "OwnerSafe2026", "10.2.4.2")
        val an = loginAndActivate("an", "123456", "SafeTenant2026", "10.2.4.3")
        val adminId = admin.user.id

        // Admin không được tự khóa, tự hạ quyền, tự xóa
        assertEquals(
            HttpStatusCode.Conflict,
            client.patch("/admin/users/$adminId/active") {
                header(HttpHeaders.Authorization, "Bearer ${admin.accessToken}")
                contentType(ContentType.Application.Json)
                setBody("""{"isActive":false}""")
            }.status
        )
        assertEquals(
            HttpStatusCode.Conflict,
            client.put("/admin/users/$adminId") {
                header(HttpHeaders.Authorization, "Bearer ${admin.accessToken}")
                contentType(ContentType.Application.Json)
                setBody("""{"fullName":"Quản Trị Hệ Thống","phone":"0909000000","role":"TENANT","roomId":null,"isActive":true}""")
            }.status
        )
        assertEquals(
            HttpStatusCode.Conflict,
            client.delete("/admin/users/$adminId") { header(HttpHeaders.Authorization, "Bearer ${admin.accessToken}") }.status
        )

        // Khóa tài khoản 'an' -> thu hồi refresh token & chặn JWT ngay lập tức
        val lockAn = client.patch("/admin/users/${an.user.id}/active") {
            header(HttpHeaders.Authorization, "Bearer ${admin.accessToken}")
            contentType(ContentType.Application.Json)
            setBody("""{"isActive":false}""")
        }
        assertEquals(HttpStatusCode.OK, lockAn.status)
        assertEquals(
            HttpStatusCode.Unauthorized,
            client.post("/auth/refresh") {
                header("X-Forwarded-For", "10.2.4.3")
                contentType(ContentType.Application.Json)
                setBody("""{"refreshToken":"${an.refreshToken}"}""")
            }.status
        )
        assertEquals(
            HttpStatusCode.Forbidden,
            client.get("/me/portal") { header(HttpHeaders.Authorization, "Bearer ${an.accessToken}") }.status
        )

        // Kiểm tra cú pháp bậc thang sai trên Dãy trọ -> 400 tiếng Việt, không lộ NumberFormatException
        val houses = json.decodeFromString<List<BoardingHouseDto>>(
            client.get("/landlord/houses") { header(HttpHeaders.Authorization, "Bearer ${landlord.accessToken}") }.bodyAsText()
        )
        val houseA = houses.first()
        val badTierRes = client.put("/landlord/houses/${houseA.id}") {
            header(HttpHeaders.Authorization, "Bearer ${landlord.accessToken}")
            contentType(ContentType.Application.Json)
            setBody(
                """{"name":"${houseA.name}","address":"${houseA.address}","contactPhone":"0909888999","electricRate":3500,"waterRate":15000,"serviceFee":100000,"electricTiers":"abc:2000,-:3000","waterTiers":""}"""
            )
        }
        assertEquals(HttpStatusCode.BadRequest, badTierRes.status)
        val tierBody = badTierRes.bodyAsText()
        assertFalse(tierBody.contains("NumberFormatException"))
        assertFalse(tierBody.contains("For input string"))

        // Dashboard Admin & Landlord trả đúng số liệu
        val adminDash = json.decodeFromString<DashboardStatsDto>(
            client.get("/admin/dashboard") { header(HttpHeaders.Authorization, "Bearer ${admin.accessToken}") }.bodyAsText()
        )
        assertEquals(5, adminDash.totalUsers)
        assertEquals(1, adminDash.adminCount)
        assertEquals(1, adminDash.landlordCount)
        assertEquals(3, adminDash.tenantCount)
        assertEquals(2, adminDash.totalHouses)

        val landlordDash = json.decodeFromString<DashboardStatsDto>(
            client.get("/landlord/dashboard") { header(HttpHeaders.Authorization, "Bearer ${landlord.accessToken}") }.bodyAsText()
        )
        assertEquals(2, landlordDash.totalHouses)
        assertEquals(5, landlordDash.totalRooms)
        assertEquals(3, landlordDash.occupiedRooms)
        assertEquals(2, landlordDash.availableRooms)

        // JSON sai cú pháp và query nhạy cảm trên URL -> 400 an toàn
        val brokenJsonRes = client.post("/auth/login") {
            header("X-Forwarded-For", "10.2.4.9")
            contentType(ContentType.Application.Json)
            setBody("""{"identifier": "admin", "password": """)
        }
        assertEquals(HttpStatusCode.BadRequest, brokenJsonRes.status)
        assertEquals("BAD_REQUEST", json.decodeFromString<ErrorResponse>(brokenJsonRes.bodyAsText()).error)

        val sensitiveUrlRes = client.get("/health?token=secret123")
        assertEquals(HttpStatusCode.BadRequest, sensitiveUrlRes.status)
        assertEquals("SENSITIVE_DATA_IN_URL", json.decodeFromString<ErrorResponse>(sensitiveUrlRes.bodyAsText()).error)
    }
}
