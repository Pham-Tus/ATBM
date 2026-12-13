package vn.qlpt

import io.ktor.client.request.delete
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
import vn.qlpt.config.Database
import vn.qlpt.model.AuditLogDto
import vn.qlpt.model.AuthResponse
import vn.qlpt.model.JoinRequestDto
import vn.qlpt.model.RoomDto
import vn.qlpt.model.RoomInviteCreatedDto
import vn.qlpt.model.RoomInvitePreviewDto
import vn.qlpt.model.TenantDto
import vn.qlpt.model.TenantPortalDto
import vn.qlpt.security.FieldEncryptor
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class QrOnboardingSecurityTest {

    private val json = Json { ignoreUnknownKeys = true }

    private suspend fun ApplicationTestBuilder.loginAndActivate(
        identifier: String,
        initialPassword: String,
        newPassword: String,
        forwardedIp: String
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
    fun `qr invite stores only sha256 hash revokes previous codes and rejects malformed or alien qr payloads`() = testApplication {
        TestDbSupport.configureApp(this)

        val landlord = loginAndActivate("chutro", "123456", "OwnerSafe2026", "10.4.0.1")
        val khachmoi = loginAndActivate("khachmoi", "123456", "GuestSafe2026", "10.4.0.2")

        val rooms = json.decodeFromString<List<RoomDto>>(
            client.get("/landlord/rooms") { header(HttpHeaders.Authorization, "Bearer ${landlord.accessToken}") }.bodyAsText()
        )
        val roomA103 = rooms.first { it.houseName.contains("Dãy A") && it.name == "Phòng 103" }

        // 1. Tạo mã QR lần 1
        val createInv1 = client.post("/landlord/rooms/${roomA103.id}/invites") {
            header(HttpHeaders.Authorization, "Bearer ${landlord.accessToken}")
            contentType(ContentType.Application.Json)
            setBody("""{"ttlMinutes":60,"maxUses":1}""")
        }
        assertEquals(HttpStatusCode.Created, createInv1.status)
        val inv1 = json.decodeFromString<RoomInviteCreatedDto>(createInv1.bodyAsText())
        assertTrue(inv1.qrPayload.startsWith("qlpt://join?v=1&code="))
        assertEquals(32, inv1.inviteCode.length)

        // DB tuyệt đối không chứa token rõ, chỉ lưu 64 ký tự hex SHA-256
        Database.tx { c ->
            c.prepareStatement("SELECT token_hash FROM room_invites WHERE id = ?").use { ps ->
                ps.setLong(1, inv1.inviteId)
                ps.executeQuery().use { rs ->
                    assertTrue(rs.next())
                    val hash = rs.getString(1)
                    assertEquals(64, hash.length)
                    assertNotEquals(inv1.inviteCode, hash)
                    assertFalse(hash.contains(inv1.inviteCode))
                }
            }
        }

        // 2. Tạo mã QR lần 2 trên cùng Phòng 103 -> tự động thu hồi mã lần 1
        val inv2 = json.decodeFromString<RoomInviteCreatedDto>(
            client.post("/landlord/rooms/${roomA103.id}/invites") {
                header(HttpHeaders.Authorization, "Bearer ${landlord.accessToken}")
                contentType(ContentType.Application.Json)
                setBody("""{"ttlMinutes":60,"maxUses":1}""")
            }.bodyAsText()
        )

        val previewOldRes = client.post("/me/join-requests/preview") {
            header("X-Forwarded-For", "10.4.0.2")
            header(HttpHeaders.Authorization, "Bearer ${khachmoi.accessToken}")
            contentType(ContentType.Application.Json)
            setBody("""{"inviteCode":"${inv1.inviteCode}"}""")
        }
        assertEquals(HttpStatusCode.BadRequest, previewOldRes.status)

        // 3. Review Focus #2: Khách gửi nguyên chuỗi qlpt://... có khoảng trắng đầu/cuối -> trích mã chính xác
        val previewValidRes = client.post("/me/join-requests/preview") {
            header("X-Forwarded-For", "10.4.0.2")
            header(HttpHeaders.Authorization, "Bearer ${khachmoi.accessToken}")
            contentType(ContentType.Application.Json)
            setBody("""{"inviteCode":"   ${inv2.qrPayload}   "}""")
        }
        assertEquals(HttpStatusCode.OK, previewValidRes.status)
        val preview = json.decodeFromString<RoomInvitePreviewDto>(previewValidRes.bodyAsText())
        assertEquals("Phòng 103", preview.roomName)
        assertTrue(preview.houseName.contains("Dãy A"))
        assertEquals(2_200_000L, preview.roomPrice)
        assertEquals(3500L, preview.electricRate)
        assertEquals(15000L, preview.waterRate)
        assertEquals(100_000L, preview.serviceFee)

        // 4. Review Focus #2: Quét nhầm QR lạ (URL web, Wi-Fi, chuỗi ngắn) -> 400 an toàn, không lỗi 500
        for (badQr in listOf("https://evil.example/join?code=123", "WIFI:S:MyHome;T:WPA;P:secret;;", "short123")) {
            val badRes = client.post("/me/join-requests/preview") {
                header("X-Forwarded-For", "10.4.0.2")
                header(HttpHeaders.Authorization, "Bearer ${khachmoi.accessToken}")
                contentType(ContentType.Application.Json)
                setBody("""{"inviteCode":"$badQr"}""")
            }
            assertEquals(HttpStatusCode.BadRequest, badRes.status, "QR lạ '$badQr' phải trả 400")
        }

        // 5. Chủ trọ bấm thu hồi mã QR chủ động -> preview trả 400
        val revokeRes = client.delete("/landlord/rooms/${roomA103.id}/invites") {
            header(HttpHeaders.Authorization, "Bearer ${landlord.accessToken}")
        }
        assertEquals(HttpStatusCode.NoContent, revokeRes.status)

        val previewRevokedRes = client.post("/me/join-requests/preview") {
            header("X-Forwarded-For", "10.4.0.2")
            header(HttpHeaders.Authorization, "Bearer ${khachmoi.accessToken}")
            contentType(ContentType.Application.Json)
            setBody("""{"inviteCode":"${inv2.inviteCode}"}""")
        }
        assertEquals(HttpStatusCode.BadRequest, previewRevokedRes.status)
    }

    @Test
    fun `two-step qr join encrypts idCard audits PII view enforces maxUses and blocks cross-landlord or duplicate requests`() = testApplication {
        TestDbSupport.configureApp(this)

        val admin = loginAndActivate("admin", "123456", "RootGuard2026", "10.4.1.1")
        val landlord = loginAndActivate("chutro", "123456", "OwnerSafe2026", "10.4.1.2")
        val an = loginAndActivate("an", "123456", "SafeTenant2026", "10.4.1.3")
        val khachmoi = loginAndActivate("khachmoi", "123456", "GuestSafe2026", "10.4.1.4")

        // Tạo thêm Chủ trọ B và Khách mới thứ 2 để kiểm tra IDOR & tranh chấp mã 1-lượt
        client.post("/admin/users") {
            header(HttpHeaders.Authorization, "Bearer ${admin.accessToken}")
            contentType(ContentType.Application.Json)
            setBody("""{"username":"chutro_other","password":"OtherOwner2026","fullName":"Chủ Trọ Khác","phone":"0966111222","role":"LANDLORD"}""")
        }
        val otherLandlord = loginAndActivate("chutro_other", "OtherOwner2026", "OtherSafe2026", "10.4.1.5")

        val regKhach2 = client.post("/auth/register") {
            header("X-Forwarded-For", "10.4.1.6")
            contentType(ContentType.Application.Json)
            setBody("""{"username":"khachthue2","password":"GuestTwo2026","fullName":"Trần Khách Hai","phone":"0966333444"}""")
        }
        assertEquals(HttpStatusCode.Created, regKhach2.status)
        val khach2 = json.decodeFromString<AuthResponse>(regKhach2.bodyAsText())

        val rooms = json.decodeFromString<List<RoomDto>>(
            client.get("/landlord/rooms") { header(HttpHeaders.Authorization, "Bearer ${landlord.accessToken}") }.bodyAsText()
        )
        val roomA103 = rooms.first { it.houseName.contains("Dãy A") && it.name == "Phòng 103" }

        val invite = json.decodeFromString<RoomInviteCreatedDto>(
            client.post("/landlord/rooms/${roomA103.id}/invites") {
                header(HttpHeaders.Authorization, "Bearer ${landlord.accessToken}")
                contentType(ContentType.Application.Json)
                setBody("""{"ttlMinutes":1440,"maxUses":1}""")
            }.bodyAsText()
        )

        // Khách 'an' đang ở Phòng 101 cố quét QR xin vào phòng khác -> 409 ALREADY_IN_ROOM
        val alreadyInRoomRes = client.post("/me/join-requests") {
            header("X-Forwarded-For", "10.4.1.3")
            header(HttpHeaders.Authorization, "Bearer ${an.accessToken}")
            contentType(ContentType.Application.Json)
            setBody("""{"inviteCode":"${invite.inviteCode}","idCard":"001099012345","hometown":"Nam Định"}""")
        }
        assertEquals(HttpStatusCode.Conflict, alreadyInRoomRes.status)

        // CCCD sai định dạng -> 400
        val badIdCardRes = client.post("/me/join-requests") {
            header("X-Forwarded-For", "10.4.1.4")
            header(HttpHeaders.Authorization, "Bearer ${khachmoi.accessToken}")
            contentType(ContentType.Application.Json)
            setBody("""{"inviteCode":"${invite.inviteCode}","idCard":"12345","hometown":"Hải Phòng"}""")
        }
        assertEquals(HttpStatusCode.BadRequest, badIdCardRes.status)

        // 'khachmoi' gửi yêu cầu hợp lệ -> 201 Created, CCCD trả về ở dạng che
        val submit1Res = client.post("/me/join-requests") {
            header("X-Forwarded-For", "10.4.1.4")
            header(HttpHeaders.Authorization, "Bearer ${khachmoi.accessToken}")
            contentType(ContentType.Application.Json)
            setBody("""{"inviteCode":"${invite.qrPayload}","idCard":"001200055566","hometown":"Hải Phòng","note":"Chuyển vào cuối tuần"}""")
        }
        assertEquals(HttpStatusCode.Created, submit1Res.status)
        val req1 = json.decodeFromString<JoinRequestDto>(submit1Res.bodyAsText())
        assertEquals("********5566", req1.idCard)
        assertEquals("PENDING", req1.status)

        // DB lưu CCCD mã hóa AES-256-GCM với AAD 'room_join_requests.id_card'
        Database.tx { c ->
            c.prepareStatement("SELECT id_card_enc FROM room_join_requests WHERE id = ?").use { ps ->
                ps.setLong(1, req1.id)
                ps.executeQuery().use { rs ->
                    assertTrue(rs.next())
                    val enc = rs.getString(1)
                    assertTrue(enc.startsWith("v1:"))
                    assertEquals("001200055566", FieldEncryptor.decrypt(enc, FieldEncryptor.JOIN_REQUEST_ID_CARD_AAD))
                }
            }
        }

        // 'khachmoi' xem /me/portal thấy pendingJoinRequest, và không thể spam thêm yêu cầu thứ 2 (409)
        val portalPending = json.decodeFromString<TenantPortalDto>(
            client.get("/me/portal") { header(HttpHeaders.Authorization, "Bearer ${khachmoi.accessToken}") }.bodyAsText()
        )
        assertNull(portalPending.myRoom)
        assertNotNull(portalPending.pendingJoinRequest)
        assertEquals(req1.id, portalPending.pendingJoinRequest.id)

        val spamRes = client.post("/me/join-requests") {
            header("X-Forwarded-For", "10.4.1.4")
            header(HttpHeaders.Authorization, "Bearer ${khachmoi.accessToken}")
            contentType(ContentType.Application.Json)
            setBody("""{"inviteCode":"${invite.inviteCode}","idCard":"001200055566","hometown":"Hải Phòng"}""")
        }
        assertEquals(HttpStatusCode.Conflict, spamRes.status)

        // Review Focus #1: 'khach2' cũng kịp quét cùng mã 1-lượt trước khi chủ trọ duyệt
        val submit2Res = client.post("/me/join-requests") {
            header("X-Forwarded-For", "10.4.1.6")
            header(HttpHeaders.Authorization, "Bearer ${khach2.accessToken}")
            contentType(ContentType.Application.Json)
            setBody("""{"inviteCode":"${invite.inviteCode}","idCard":"001200077788","hometown":"Hà Nam"}""")
        }
        assertEquals(HttpStatusCode.Created, submit2Res.status)
        val req2 = json.decodeFromString<JoinRequestDto>(submit2Res.bodyAsText())

        // Danh sách yêu cầu bên Chủ trọ che CCCD; gọi chi tiết giải mã và ghi JOIN_REQUEST_VIEW_PII
        val listReqs = json.decodeFromString<List<JoinRequestDto>>(
            client.get("/landlord/join-requests?status=PENDING") { header(HttpHeaders.Authorization, "Bearer ${landlord.accessToken}") }.bodyAsText()
        )
        assertEquals(2, listReqs.size)
        assertEquals("********5566", listReqs.first { it.id == req1.id }.idCard)

        val detailReq1 = json.decodeFromString<JoinRequestDto>(
            client.get("/landlord/join-requests/${req1.id}") { header(HttpHeaders.Authorization, "Bearer ${landlord.accessToken}") }.bodyAsText()
        )
        assertEquals("001200055566", detailReq1.idCard)

        // Chủ trọ khác cố xem hoặc duyệt req1 -> 404 NotFound (chống IDOR)
        assertEquals(
            HttpStatusCode.NotFound,
            client.get("/landlord/join-requests/${req1.id}") { header(HttpHeaders.Authorization, "Bearer ${otherLandlord.accessToken}") }.status
        )
        assertEquals(
            HttpStatusCode.NotFound,
            client.post("/landlord/join-requests/${req1.id}/approve") {
                header(HttpHeaders.Authorization, "Bearer ${otherLandlord.accessToken}")
                contentType(ContentType.Application.Json)
                setBody("""{"startDate":"13/12/2026","deposit":2200000}""")
            }.status
        )

        // Chủ trọ chính chủ duyệt req1 -> 200 OK, tạo Tenant gắn userId, gán room_id, bật status phòng = 1
        val approve1Res = client.post("/landlord/join-requests/${req1.id}/approve") {
            header(HttpHeaders.Authorization, "Bearer ${landlord.accessToken}")
            contentType(ContentType.Application.Json)
            setBody("""{"startDate":"13/12/2026","deposit":2200000}""")
        }
        assertEquals(HttpStatusCode.OK, approve1Res.status)
        val createdTenant = json.decodeFromString<TenantDto>(approve1Res.bodyAsText())
        assertEquals(roomA103.id, createdTenant.roomId)
        assertEquals(khachmoi.user.id, createdTenant.userId)
        assertEquals("********5566", createdTenant.idCard)
        assertEquals(2_200_000L, createdTenant.deposit)

        // Review Focus #1: Duyệt tiếp req2 trên cùng mã maxUses = 1 bị chặn 409 INVITE_EXHAUSTED
        val approve2Res = client.post("/landlord/join-requests/${req2.id}/approve") {
            header(HttpHeaders.Authorization, "Bearer ${landlord.accessToken}")
            contentType(ContentType.Application.Json)
            setBody("""{"startDate":"13/12/2026","deposit":2200000}""")
        }
        assertEquals(HttpStatusCode.Conflict, approve2Res.status)
        assertTrue(approve2Res.bodyAsText().contains("INVITE_EXHAUSTED"))

        // 'khachmoi' xem /me/portal nay đã thấy đầy đủ Dãy A, Phòng 103, hồ sơ tiền cọc, không còn pendingJoinRequest
        val portalApproved = json.decodeFromString<TenantPortalDto>(
            client.get("/me/portal") { header(HttpHeaders.Authorization, "Bearer ${khachmoi.accessToken}") }.bodyAsText()
        )
        assertEquals("Phòng 103", portalApproved.myRoom?.name)
        assertNotNull(portalApproved.myHouse)
        assertTrue(portalApproved.myHouse.name.contains("Dãy A"))
        assertNotNull(portalApproved.myTenantProfile)
        assertEquals("********5566", portalApproved.myTenantProfile.idCard)
        assertEquals(2_200_000L, portalApproved.myTenantProfile.deposit)
        assertNull(portalApproved.pendingJoinRequest)

        // Kiểm tra Audit Logs ghi đầy đủ vòng đời QR và không lộ CCCD bản rõ
        val auditText = client.get("/admin/audit-logs?limit=50") {
            header(HttpHeaders.Authorization, "Bearer ${admin.accessToken}")
        }.bodyAsText()
        assertFalse(auditText.contains("001200055566"))
        val logs = json.decodeFromString<List<AuditLogDto>>(auditText)
        assertTrue(logs.any { it.action == "ROOM_INVITE_CREATE" })
        assertTrue(logs.any { it.action == "JOIN_REQUEST_CREATE" })
        assertTrue(logs.any { it.action == "JOIN_REQUEST_VIEW_PII" && it.entityId == req1.id })
        assertTrue(logs.any { it.action == "JOIN_REQUEST_APPROVE" && it.entityId == req1.id })
    }

    @Test
    fun `tenant can cancel pending request and checked-out qr tenant can join another room cleanly`() = testApplication {
        TestDbSupport.configureApp(this)

        val landlord = loginAndActivate("chutro", "123456", "OwnerSafe2026", "10.4.2.1")
        val khachmoi = loginAndActivate("khachmoi", "123456", "GuestSafe2026", "10.4.2.2")

        val rooms = json.decodeFromString<List<RoomDto>>(
            client.get("/landlord/rooms") { header(HttpHeaders.Authorization, "Bearer ${landlord.accessToken}") }.bodyAsText()
        )
        val roomA103 = rooms.first { it.houseName.contains("Dãy A") && it.name == "Phòng 103" }
        val roomB101 = rooms.first { it.houseName.contains("Dãy B") && it.name == "Phòng 101" }

        // 1. Duyệt khachmoi vào Phòng 103 (Dãy A) rồi Trả phòng (checkout)
        val invA = json.decodeFromString<RoomInviteCreatedDto>(
            client.post("/landlord/rooms/${roomA103.id}/invites") {
                header(HttpHeaders.Authorization, "Bearer ${landlord.accessToken}")
                contentType(ContentType.Application.Json)
                setBody("""{"ttlMinutes":60,"maxUses":1}""")
            }.bodyAsText()
        )
        val joinA = json.decodeFromString<JoinRequestDto>(
            client.post("/me/join-requests") {
                header("X-Forwarded-For", "10.4.2.2")
                header(HttpHeaders.Authorization, "Bearer ${khachmoi.accessToken}")
                contentType(ContentType.Application.Json)
                setBody("""{"inviteCode":"${invA.inviteCode}","idCard":"001200099911","hometown":"Bắc Ninh"}""")
            }.bodyAsText()
        )
        assertEquals(
            HttpStatusCode.OK,
            client.post("/landlord/join-requests/${joinA.id}/approve") {
                header(HttpHeaders.Authorization, "Bearer ${landlord.accessToken}")
                contentType(ContentType.Application.Json)
                setBody("""{"startDate":"13/12/2026","deposit":2200000}""")
            }.status
        )

        // Review Focus #3: Checkout phòng -> gỡ user_id/room_id, khách có thể quét QR phòng mới ở Dãy B ngay
        assertEquals(
            HttpStatusCode.OK,
            client.post("/landlord/rooms/${roomA103.id}/checkout") {
                header(HttpHeaders.Authorization, "Bearer ${landlord.accessToken}")
            }.status
        )

        val invB = json.decodeFromString<RoomInviteCreatedDto>(
            client.post("/landlord/rooms/${roomB101.id}/invites") {
                header(HttpHeaders.Authorization, "Bearer ${landlord.accessToken}")
                contentType(ContentType.Application.Json)
                setBody("""{"ttlMinutes":60,"maxUses":2}""")
            }.bodyAsText()
        )

        val joinB1Res = client.post("/me/join-requests") {
            header("X-Forwarded-For", "10.4.2.2")
            header(HttpHeaders.Authorization, "Bearer ${khachmoi.accessToken}")
            contentType(ContentType.Application.Json)
            setBody("""{"inviteCode":"${invB.inviteCode}","idCard":"001200099911","hometown":"Bắc Ninh"}""")
        }
        assertEquals(HttpStatusCode.Created, joinB1Res.status)
        val joinB1 = json.decodeFromString<JoinRequestDto>(joinB1Res.bodyAsText())

        // Khách tự hủy yêu cầu đang chờ -> 204 NoContent
        val cancelRes = client.delete("/me/join-requests/${joinB1.id}") {
            header("X-Forwarded-For", "10.4.2.2")
            header(HttpHeaders.Authorization, "Bearer ${khachmoi.accessToken}")
        }
        assertEquals(HttpStatusCode.NoContent, cancelRes.status)

        // Sau khi hủy, khách gửi lại yêu cầu mới và chủ trọ Từ chối kèm lý do
        val joinB2 = json.decodeFromString<JoinRequestDto>(
            client.post("/me/join-requests") {
                header("X-Forwarded-For", "10.4.2.2")
                header(HttpHeaders.Authorization, "Bearer ${khachmoi.accessToken}")
                contentType(ContentType.Application.Json)
                setBody("""{"inviteCode":"${invB.inviteCode}","idCard":"001200099911","hometown":"Bắc Ninh"}""")
            }.bodyAsText()
        )
        val rejectRes = client.post("/landlord/join-requests/${joinB2.id}/reject") {
            header(HttpHeaders.Authorization, "Bearer ${landlord.accessToken}")
            contentType(ContentType.Application.Json)
            setBody("""{"reason":"Phòng đang sơn sửa lại"}""")
        }
        assertEquals(HttpStatusCode.OK, rejectRes.status)
        val rejected = json.decodeFromString<JoinRequestDto>(rejectRes.bodyAsText())
        assertEquals("REJECTED", rejected.status)
        assertEquals("Phòng đang sơn sửa lại", rejected.rejectionReason)
    }
}
