package vn.qlpt.routes

import io.ktor.http.HttpStatusCode
import io.ktor.server.plugins.ratelimit.RateLimitName
import io.ktor.server.plugins.ratelimit.rateLimit
import io.ktor.server.request.receive
import io.ktor.server.response.respond
import io.ktor.server.routing.Route
import io.ktor.server.routing.delete
import io.ktor.server.routing.get
import io.ktor.server.routing.post
import io.ktor.server.routing.route
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import vn.qlpt.audit.AuditLogger
import vn.qlpt.config.Database
import vn.qlpt.model.ApproveJoinRequest
import vn.qlpt.model.CreateInviteRequest
import vn.qlpt.model.CreateJoinRequest
import vn.qlpt.model.InviteCodeRequest
import vn.qlpt.model.JoinRequestDto
import vn.qlpt.model.RejectJoinRequest
import vn.qlpt.model.RoomInviteCreatedDto
import vn.qlpt.model.RoomInvitePreviewDto
import vn.qlpt.model.TenantDto
import vn.qlpt.security.Authz
import vn.qlpt.security.DomainConflictException
import vn.qlpt.security.DomainValidationException
import vn.qlpt.security.FieldEncryptor
import vn.qlpt.security.NotFoundException
import vn.qlpt.security.requireDomain
import java.net.URLDecoder
import java.nio.charset.StandardCharsets
import java.security.MessageDigest
import java.security.SecureRandom
import java.sql.Connection
import java.sql.Timestamp
import java.time.Instant
import java.time.format.DateTimeFormatter
import java.util.Base64

object QrTokenCodec {
    private val random = SecureRandom()
    private val RAW_CODE_REGEX = Regex("^[A-Za-z0-9_-]{22,64}$")

    /** Sinh mã ngẫu nhiên 192-bit (24 byte -> đúng 32 ký tự Base64URL không padding). */
    fun generateRawCode(): String {
        val bytes = ByteArray(24)
        random.nextBytes(bytes)
        return Base64.getUrlEncoder().withoutPadding().encodeToString(bytes)
    }

    fun buildQrPayload(rawCode: String): String = "qlpt://join?v=1&code=$rawCode"

    fun extractRawCode(input: String): String? {
        val trimmed = input.trim()
        if (trimmed.isEmpty() || trimmed.length > 256) return null

        if (trimmed.startsWith("qlpt://join", ignoreCase = true)) {
            val query = trimmed.substringAfter('?', missingDelimiterValue = "")
            if (query.isBlank()) return null
            for (pair in query.split('&')) {
                val idx = pair.indexOf('=')
                if (idx <= 0) continue
                val key = pair.substring(0, idx).trim()
                if (key.equals("code", ignoreCase = true)) {
                    val value = runCatching {
                        URLDecoder.decode(pair.substring(idx + 1).trim(), StandardCharsets.UTF_8.name())
                    }.getOrNull()?.trim() ?: return null
                    return value.takeIf { RAW_CODE_REGEX.matches(it) }
                }
            }
            return null
        }

        return trimmed.takeIf { RAW_CODE_REGEX.matches(it) }
    }

    fun sha256Hex(rawCode: String): String =
        MessageDigest.getInstance("SHA-256")
            .digest(rawCode.toByteArray(StandardCharsets.UTF_8))
            .joinToString("") { "%02x".format(it) }
}

/**
 * Luồng QR Onboarding 2 bước an toàn:
 * 1. Chủ trọ tạo mã QR mời vào phòng (`POST /landlord/rooms/{id}/invites`) -> DB chỉ lưu `SHA-256(code)`.
 * 2. Khách thuê quét QR xem trước (`POST /me/join-requests/preview`) và gửi yêu cầu kèm CCCD (`POST /me/join-requests`).
 * 3. Chủ trọ xem yêu cầu, đối chiếu CCCD (có ghi Audit Log `JOIN_REQUEST_VIEW_PII`) và bấm Duyệt (`approve`) hoặc Từ chối (`reject`).
 */
fun Route.qrInviteAndJoinRoutes() {
    // ==================== NHÓM API CHỦ TRỌ ====================
    route("/landlord") {
        route("/rooms/{id}/invites") {
            post {
                val landlord = Authz.requireLandlord(call)
                val roomId = call.requirePathId()
                val req = runCatching { call.receive<CreateInviteRequest>() }.getOrDefault(CreateInviteRequest())
                requireDomain(req.ttlMinutes in 5..1440) { "Thời hạn mã QR phải từ 5 phút đến 24 giờ (1440 phút)" }
                requireDomain(req.maxUses in 1..10) { "Số lượt sử dụng tối đa của mã QR phải từ 1 đến 10" }

                val rawCode = QrTokenCodec.generateRawCode()
                val tokenHash = QrTokenCodec.sha256Hex(rawCode)
                val codeHint = rawCode.takeLast(6)
                val expiresInstant = Instant.now().plusSeconds(req.ttlMinutes.toLong() * 60L)
                val expiresFormatted = expiresInstant.atZone(VN_ZONE).format(DateTimeFormatter.ISO_OFFSET_DATE_TIME)

                val created = Database.tx { c ->
                    val ownedRoom = requireOwnedRoom(c, roomId, landlord.id)
                    // Tự động thu hồi các mã QR đang hiệu lực trước đó của cùng phòng này
                    c.prepareStatement(
                        "UPDATE room_invites SET revoked_at = now() WHERE room_id = ? AND revoked_at IS NULL"
                    ).use { ps ->
                        ps.setLong(1, roomId)
                        ps.executeUpdate()
                    }

                    val inviteId = c.prepareStatement(
                        """
                        INSERT INTO room_invites(room_id, token_hash, code_hint, created_by, expires_at, max_uses, used_count)
                        VALUES (?, ?, ?, ?, ?, ?, 0)
                        """.trimIndent(),
                        arrayOf("id")
                    ).use { ps ->
                        ps.setLong(1, roomId)
                        ps.setString(2, tokenHash)
                        ps.setString(3, codeHint)
                        ps.setLong(4, landlord.id)
                        ps.setTimestamp(5, Timestamp.from(expiresInstant))
                        ps.setInt(6, req.maxUses)
                        ps.executeUpdate()
                        ps.generatedKeys.use { rs ->
                            check(rs.next()) { "Không lấy được id mã mời vừa tạo" }
                            rs.getLong(1)
                        }
                    }

                    AuditLogger.log(
                        actorId = landlord.id,
                        action = "ROOM_INVITE_CREATE",
                        entity = "room_invite",
                        entityId = inviteId,
                        newValue = buildJsonObject {
                            put("roomId", roomId)
                            put("codeHint", codeHint)
                            put("ttlMinutes", req.ttlMinutes)
                            put("maxUses", req.maxUses)
                        }.toString(),
                        ip = call.clientIp(),
                        conn = c,
                        actorUsername = landlord.username
                    )

                    RoomInviteCreatedDto(
                        inviteId = inviteId,
                        roomId = roomId,
                        roomName = ownedRoom.roomName,
                        houseName = ownedRoom.house.name,
                        qrPayload = QrTokenCodec.buildQrPayload(rawCode),
                        inviteCode = rawCode,
                        codeHint = codeHint,
                        expiresAt = expiresFormatted,
                        maxUses = req.maxUses
                    )
                }
                call.respond(HttpStatusCode.Created, created)
            }

            delete {
                val landlord = Authz.requireLandlord(call)
                val roomId = call.requirePathId()

                Database.tx { c ->
                    requireOwnedRoom(c, roomId, landlord.id)
                    val revokedCount = c.prepareStatement(
                        "UPDATE room_invites SET revoked_at = now() WHERE room_id = ? AND revoked_at IS NULL"
                    ).use { ps ->
                        ps.setLong(1, roomId)
                        ps.executeUpdate()
                    }
                    AuditLogger.log(
                        actorId = landlord.id,
                        action = "ROOM_INVITE_REVOKE",
                        entity = "room",
                        entityId = roomId,
                        newValue = buildJsonObject { put("revokedCount", revokedCount) }.toString(),
                        ip = call.clientIp(),
                        conn = c,
                        actorUsername = landlord.username
                    )
                }
                call.respond(HttpStatusCode.NoContent)
            }
        }

        route("/join-requests") {
            get {
                val landlord = Authz.requireLandlord(call)
                val houseIdParam = call.request.queryParameters["houseId"]?.toLongOrNull()?.takeIf { it > 0 }
                val statusParam = call.request.queryParameters["status"]?.trim()?.uppercase()?.takeIf { it.isNotEmpty() }
                val list = Database.tx { c ->
                    if (houseIdParam != null) {
                        requireOwnedHouse(c, houseIdParam, landlord.id)
                    }
                    listJoinRequestsForLandlord(c, landlord.id, houseIdParam, statusParam)
                }
                call.respond(list)
            }

            get("/{id}") {
                val landlord = Authz.requireLandlord(call)
                val requestId = call.requirePathId()

                val detail = Database.tx { c ->
                    val stored = findOwnedJoinRequest(c, requestId, landlord.id) ?: throw NotFoundException()
                    val decryptedIdCard = FieldEncryptor.decrypt(stored.idCardEnc, FieldEncryptor.JOIN_REQUEST_ID_CARD_AAD)
                    AuditLogger.log(
                        actorId = landlord.id,
                        action = "JOIN_REQUEST_VIEW_PII",
                        entity = "room_join_request",
                        entityId = requestId,
                        ip = call.clientIp(),
                        conn = c,
                        actorUsername = landlord.username
                    )
                    stored.dto.copy(idCard = decryptedIdCard)
                }
                call.respond(detail)
            }

            post("/{id}/approve") {
                val landlord = Authz.requireLandlord(call)
                val requestId = call.requirePathId()
                val req = call.receive<ApproveJoinRequest>()
                val startDate = req.startDate.trim()
                requireDomain(startDate.isNotBlank()) { "Vui lòng nhập ngày bắt đầu thuê" }
                requireDomain(req.deposit >= 0L) { "Tiền cọc không được âm" }

                val createdTenant = Database.tx { c ->
                    val ownedMeta = findOwnedJoinRequest(c, requestId, landlord.id) ?: throw NotFoundException()

                    // 1. Khóa dòng room_join_requests FOR UPDATE chống duyệt trùng đồng thời
                    val (roomId, inviteId, tenantUserId, idCardEnc, hometown, currentStatus) = c.prepareStatement(
                        """
                        SELECT room_id, invite_id, tenant_user_id, id_card_enc, hometown, status
                        FROM room_join_requests
                        WHERE id = ?
                        FOR UPDATE
                        """.trimIndent()
                    ).use { ps ->
                        ps.setLong(1, requestId)
                        ps.executeQuery().use { rs ->
                            if (!rs.next()) throw NotFoundException()
                            val inv = rs.getLong(2).takeUnless { rs.wasNull() }
                            LockedJoinReqRow(
                                roomId = rs.getLong(1),
                                inviteId = inv,
                                tenantUserId = rs.getLong(3),
                                idCardEnc = rs.getString(4),
                                hometown = rs.getString(5) ?: "",
                                status = rs.getString(6)
                            )
                        }
                    }

                    if (currentStatus != "PENDING") {
                        throw DomainConflictException(message = "Yêu cầu này đã được xử lý trước đó")
                    }

                    // 2. Kiểm tra và khóa dòng room_invites FOR UPDATE để đảm bảo không vượt max_uses
                    if (inviteId != null) {
                        val (revokedAt, maxUses, usedCount) = c.prepareStatement(
                            "SELECT revoked_at, max_uses, used_count FROM room_invites WHERE id = ? FOR UPDATE"
                        ).use { ps ->
                            ps.setLong(1, inviteId)
                            ps.executeQuery().use { rs ->
                                if (!rs.next()) Triple(null, 0, 0)
                                else Triple(rs.getTimestamp(1), rs.getInt(2), rs.getInt(3))
                            }
                        }
                        if (revokedAt != null) {
                            throw DomainConflictException(code = "INVITE_REVOKED", message = "Mã mời của yêu cầu này đã bị thu hồi")
                        }
                        if (usedCount >= maxUses) {
                            throw DomainConflictException(code = "INVITE_EXHAUSTED", message = "Mã mời QR này đã hết lượt sử dụng")
                        }
                        c.prepareStatement("UPDATE room_invites SET used_count = used_count + 1 WHERE id = ?").use { ps ->
                            ps.setLong(1, inviteId)
                            ps.executeUpdate()
                        }
                    }

                    // 3. Khóa dòng users của khách thuê FOR UPDATE để đảm bảo khách chưa vào phòng khác
                    val (fullName, phone, phoneNorm, role, existingRoomId, isActive) = c.prepareStatement(
                        "SELECT full_name, phone, phone_norm, role, room_id, is_active FROM users WHERE id = ? FOR UPDATE"
                    ).use { ps ->
                        ps.setLong(1, tenantUserId)
                        ps.executeQuery().use { rs ->
                            if (!rs.next()) throw DomainConflictException(message = "Tài khoản khách thuê không còn tồn tại")
                            val rId = rs.getLong(5).takeUnless { rs.wasNull() }
                            LockedTenantUserRow(
                                fullName = rs.getString(1),
                                phone = rs.getString(2),
                                phoneNorm = rs.getString(3),
                                role = rs.getString(4),
                                roomId = rId,
                                isActive = rs.getBoolean(6)
                            )
                        }
                    }

                    if (!isActive || role != "TENANT") {
                        throw DomainConflictException(message = "Tài khoản khách thuê đang bị khóa hoặc không hợp lệ")
                    }
                    if (existingRoomId != null) {
                        throw DomainConflictException(code = "ALREADY_IN_ROOM", message = "Khách thuê này đã được xếp vào một phòng khác")
                    }

                    // 4. Giải mã CCCD từ yêu cầu và mã hóa lại theo ngữ cảnh bảng tenants
                    val plainIdCard = FieldEncryptor.decrypt(idCardEnc, FieldEncryptor.JOIN_REQUEST_ID_CARD_AAD)
                    val tenantIdCardEnc = FieldEncryptor.encrypt(plainIdCard, FieldEncryptor.TENANT_ID_CARD_AAD)
                    val tenantIdCardBidx = FieldEncryptor.blindIndex(plainIdCard)
                    val tenantIdCardMasked = FieldEncryptor.mask(plainIdCard)

                    val newTenantId = c.prepareStatement(
                        """
                        INSERT INTO tenants(
                            user_id, full_name, phone, phone_norm, id_card_enc, id_card_bidx, id_card_masked,
                            hometown, room_id, start_date, deposit
                        ) VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)
                        """.trimIndent(),
                        arrayOf("id")
                    ).use { ps ->
                        ps.setLong(1, tenantUserId)
                        ps.setString(2, fullName)
                        ps.setString(3, phone)
                        ps.setString(4, phoneNorm)
                        ps.setString(5, tenantIdCardEnc)
                        ps.setString(6, tenantIdCardBidx)
                        ps.setString(7, tenantIdCardMasked)
                        ps.setString(8, hometown)
                        ps.setLong(9, roomId)
                        ps.setString(10, startDate)
                        ps.setLong(11, req.deposit)
                        ps.executeUpdate()
                        ps.generatedKeys.use { rs ->
                            check(rs.next()) { "Không lấy được id khách thuê vừa tạo" }
                            rs.getLong(1)
                        }
                    }

                    // 5. Gắn phòng cho user, đồng bộ trạng thái phòng và chốt trạng thái yêu cầu
                    c.prepareStatement("UPDATE users SET room_id = ? WHERE id = ?").use { ps ->
                        ps.setLong(1, roomId)
                        ps.setLong(2, tenantUserId)
                        ps.executeUpdate()
                    }
                    syncRoomStatus(c, roomId)

                    c.prepareStatement(
                        "UPDATE room_join_requests SET status = 'APPROVED', reviewed_by = ?, reviewed_at = now() WHERE id = ?"
                    ).use { ps ->
                        ps.setLong(1, landlord.id)
                        ps.setLong(2, requestId)
                        ps.executeUpdate()
                    }
                    c.prepareStatement(
                        "UPDATE room_join_requests SET status = 'CANCELLED', reviewed_at = now() WHERE tenant_user_id = ? AND status = 'PENDING' AND id <> ?"
                    ).use { ps ->
                        ps.setLong(1, tenantUserId)
                        ps.setLong(2, requestId)
                        ps.executeUpdate()
                    }

                    AuditLogger.log(
                        actorId = landlord.id,
                        action = "JOIN_REQUEST_APPROVE",
                        entity = "room_join_request",
                        entityId = requestId,
                        newValue = tenantAuditJson(fullName, roomId, tenantIdCardMasked, req.deposit),
                        ip = call.clientIp(),
                        conn = c,
                        actorUsername = landlord.username
                    )

                    TenantDto(
                        id = newTenantId,
                        fullName = fullName,
                        phone = phone,
                        idCard = tenantIdCardMasked,
                        hometown = hometown,
                        roomId = roomId,
                        roomName = ownedMeta.dto.roomName,
                        startDate = startDate,
                        deposit = req.deposit,
                        houseId = ownedMeta.dto.houseId,
                        houseName = ownedMeta.dto.houseName,
                        userId = tenantUserId
                    )
                }
                call.respond(createdTenant)
            }

            post("/{id}/reject") {
                val landlord = Authz.requireLandlord(call)
                val requestId = call.requirePathId()
                val req = runCatching { call.receive<RejectJoinRequest>() }.getOrDefault(RejectJoinRequest())
                val reason = req.reason.trim().ifBlank { "Chủ trọ từ chối yêu cầu" }

                val rejected = Database.tx { c ->
                    findOwnedJoinRequest(c, requestId, landlord.id) ?: throw NotFoundException()
                    val status = c.prepareStatement(
                        "SELECT status FROM room_join_requests WHERE id = ? FOR UPDATE"
                    ).use { ps ->
                        ps.setLong(1, requestId)
                        ps.executeQuery().use { rs -> if (rs.next()) rs.getString(1) else null }
                    } ?: throw NotFoundException()

                    if (status != "PENDING") {
                        throw DomainConflictException(message = "Yêu cầu này đã được xử lý trước đó")
                    }

                    c.prepareStatement(
                        """
                        UPDATE room_join_requests
                        SET status = 'REJECTED', rejection_reason = ?, reviewed_by = ?, reviewed_at = now()
                        WHERE id = ?
                        """.trimIndent()
                    ).use { ps ->
                        ps.setString(1, reason)
                        ps.setLong(2, landlord.id)
                        ps.setLong(3, requestId)
                        ps.executeUpdate()
                    }

                    AuditLogger.log(
                        actorId = landlord.id,
                        action = "JOIN_REQUEST_REJECT",
                        entity = "room_join_request",
                        entityId = requestId,
                        reason = reason,
                        ip = call.clientIp(),
                        conn = c,
                        actorUsername = landlord.username
                    )
                    findOwnedJoinRequest(c, requestId, landlord.id)!!.dto
                }
                call.respond(rejected)
            }
        }
    }

    // ==================== NHÓM API KHÁCH THUÊ (CÓ RATE LIMIT CHỐNG DÒ MÃ QR) ====================
    rateLimit(RateLimitName("qr-join")) {
        route("/me/join-requests") {
            post("/preview") {
                Authz.requireTenant(call)
                val req = call.receive<InviteCodeRequest>()
                val rawCode = QrTokenCodec.extractRawCode(req.inviteCode)
                    ?: throw DomainValidationException(
                        code = "INVALID_OR_EXPIRED_INVITE",
                        message = "Mã QR hoặc mã mời không hợp lệ hoặc đã hết hạn"
                    )
                val tokenHash = QrTokenCodec.sha256Hex(rawCode)

                val preview = Database.tx { c ->
                    findActiveInvitePreview(c, tokenHash)
                        ?: throw DomainValidationException(
                            code = "INVALID_OR_EXPIRED_INVITE",
                            message = "Mã QR hoặc mã mời không hợp lệ hoặc đã hết hạn"
                        )
                }
                call.respond(preview)
            }

            post {
                val tenant = Authz.requireTenant(call)
                if (tenant.roomId != null) {
                    throw DomainConflictException(
                        code = "ALREADY_IN_ROOM",
                        message = "Tài khoản của bạn đã được gắn vào một phòng thuê"
                    )
                }

                val req = call.receive<CreateJoinRequest>()
                val rawCode = QrTokenCodec.extractRawCode(req.inviteCode)
                    ?: throw DomainValidationException(
                        code = "INVALID_OR_EXPIRED_INVITE",
                        message = "Mã QR hoặc mã mời không hợp lệ hoặc đã hết hạn"
                    )
                val idCard = req.idCard.trim()
                validateIdCardFormat(idCard)
                val hometown = req.hometown.trim().take(120)
                val note = req.note.trim().take(250)
                val tokenHash = QrTokenCodec.sha256Hex(rawCode)

                val created = Database.tx { c ->
                    // Khóa dòng user để ngăn gửi song song 2 request từ cùng 1 tài khoản
                    val currentRoomId = c.prepareStatement("SELECT room_id FROM users WHERE id = ? FOR UPDATE").use { ps ->
                        ps.setLong(1, tenant.id)
                        ps.executeQuery().use { rs ->
                            if (!rs.next()) throw NotFoundException()
                            rs.getLong(1).takeUnless { rs.wasNull() }
                        }
                    }
                    if (currentRoomId != null) {
                        throw DomainConflictException(
                            code = "ALREADY_IN_ROOM",
                            message = "Tài khoản của bạn đã được gắn vào một phòng thuê"
                        )
                    }

                    val hasPending = c.prepareStatement(
                        "SELECT 1 FROM room_join_requests WHERE tenant_user_id = ? AND status = 'PENDING'"
                    ).use { ps ->
                        ps.setLong(1, tenant.id)
                        ps.executeQuery().use { it.next() }
                    }
                    if (hasPending) {
                        throw DomainConflictException(
                            code = "PENDING_REQUEST_EXISTS",
                            message = "Bạn đang có một yêu cầu vào phòng chờ chủ trọ duyệt"
                        )
                    }

                    val (inviteId, roomId) = c.prepareStatement(
                        """
                        SELECT id, room_id
                        FROM room_invites
                        WHERE token_hash = ? AND revoked_at IS NULL AND expires_at > now() AND used_count < max_uses
                        FOR UPDATE
                        """.trimIndent()
                    ).use { ps ->
                        ps.setString(1, tokenHash)
                        ps.executeQuery().use { rs ->
                            if (!rs.next()) null
                            else rs.getLong(1) to rs.getLong(2)
                        }
                    } ?: throw DomainValidationException(
                        code = "INVALID_OR_EXPIRED_INVITE",
                        message = "Mã QR hoặc mã mời không hợp lệ hoặc đã hết hạn"
                    )

                    val enc = FieldEncryptor.encrypt(idCard, FieldEncryptor.JOIN_REQUEST_ID_CARD_AAD)
                    val bidx = FieldEncryptor.blindIndex(idCard)
                    val masked = FieldEncryptor.mask(idCard)

                    val reqId = c.prepareStatement(
                        """
                        INSERT INTO room_join_requests(
                            room_id, invite_id, tenant_user_id,
                            id_card_enc, id_card_bidx, id_card_masked,
                            hometown, note, status
                        ) VALUES (?, ?, ?, ?, ?, ?, ?, ?, 'PENDING')
                        """.trimIndent(),
                        arrayOf("id")
                    ).use { ps ->
                        ps.setLong(1, roomId)
                        ps.setLong(2, inviteId)
                        ps.setLong(3, tenant.id)
                        ps.setString(4, enc)
                        ps.setString(5, bidx)
                        ps.setString(6, masked)
                        ps.setString(7, hometown)
                        ps.setString(8, note)
                        ps.executeUpdate()
                        ps.generatedKeys.use { rs ->
                            check(rs.next()) { "Không lấy được id yêu cầu vừa tạo" }
                            rs.getLong(1)
                        }
                    }

                    AuditLogger.log(
                        actorId = tenant.id,
                        action = "JOIN_REQUEST_CREATE",
                        entity = "room_join_request",
                        entityId = reqId,
                        newValue = buildJsonObject {
                            put("roomId", roomId)
                            put("inviteId", inviteId)
                            put("idCardMasked", masked)
                        }.toString(),
                        ip = call.clientIp(),
                        conn = c,
                        actorUsername = tenant.username
                    )

                    findJoinRequestByIdForTenant(c, reqId, tenant.id)!!
                }
                call.respond(HttpStatusCode.Created, created)
            }

            delete("/{id}") {
                val tenant = Authz.requireTenant(call)
                val requestId = call.requirePathId()

                Database.tx { c ->
                    val status = c.prepareStatement(
                        "SELECT status FROM room_join_requests WHERE id = ? AND tenant_user_id = ? FOR UPDATE"
                    ).use { ps ->
                        ps.setLong(1, requestId)
                        ps.setLong(2, tenant.id)
                        ps.executeQuery().use { rs -> if (rs.next()) rs.getString(1) else null }
                    } ?: throw NotFoundException()

                    if (status != "PENDING") {
                        throw DomainConflictException(message = "Yêu cầu này không còn ở trạng thái chờ duyệt")
                    }

                    c.prepareStatement(
                        "UPDATE room_join_requests SET status = 'CANCELLED', reviewed_at = now() WHERE id = ?"
                    ).use { ps ->
                        ps.setLong(1, requestId)
                        ps.executeUpdate()
                    }
                    AuditLogger.log(
                        actorId = tenant.id,
                        action = "JOIN_REQUEST_CANCEL",
                        entity = "room_join_request",
                        entityId = requestId,
                        ip = call.clientIp(),
                        conn = c,
                        actorUsername = tenant.username
                    )
                }
                call.respond(HttpStatusCode.NoContent)
            }
        }
    }
}

private data class StoredJoinRequest(
    val dto: JoinRequestDto,
    val idCardEnc: String
)

private data class LockedJoinReqRow(
    val roomId: Long,
    val inviteId: Long?,
    val tenantUserId: Long,
    val idCardEnc: String,
    val hometown: String,
    val status: String
)

private data class LockedTenantUserRow(
    val fullName: String,
    val phone: String,
    val phoneNorm: String,
    val role: String,
    val roomId: Long?,
    val isActive: Boolean
)

private fun findActiveInvitePreview(c: Connection, tokenHash: String): RoomInvitePreviewDto? =
    c.prepareStatement(
        """
        SELECT r.id, bh.id, bh.name, bh.address,
               r.name, r.price, r.area,
               bh.electric_rate, bh.water_rate, bh.service_fee,
               u.full_name, COALESCE(NULLIF(bh.contact_phone, ''), u.phone),
               ri.expires_at
        FROM room_invites ri
        JOIN rooms r ON r.id = ri.room_id
        JOIN boarding_houses bh ON bh.id = r.house_id
        JOIN users u ON u.id = bh.landlord_id
        WHERE ri.token_hash = ?
          AND ri.revoked_at IS NULL
          AND ri.expires_at > now()
          AND ri.used_count < ri.max_uses
        """.trimIndent()
    ).use { ps ->
        ps.setString(1, tokenHash)
        ps.executeQuery().use { rs ->
            if (!rs.next()) null
            else RoomInvitePreviewDto(
                roomId = rs.getLong(1),
                houseId = rs.getLong(2),
                houseName = rs.getString(3),
                houseAddress = rs.getString(4) ?: "",
                roomName = rs.getString(5),
                roomPrice = rs.getLong(6),
                roomArea = rs.getDouble(7),
                electricRate = rs.getLong(8),
                waterRate = rs.getLong(9),
                serviceFee = rs.getLong(10),
                landlordName = rs.getString(11) ?: "Chủ trọ",
                landlordPhone = rs.getString(12) ?: "",
                expiresAt = rs.getTimestamp(13)?.toInstant()?.atZone(VN_ZONE)
                    ?.format(DateTimeFormatter.ISO_OFFSET_DATE_TIME) ?: ""
            )
        }
    }

private fun listJoinRequestsForLandlord(
    c: Connection,
    landlordId: Long,
    houseId: Long?,
    status: String?
): List<JoinRequestDto> {
    val clauses = StringBuilder("WHERE bh.landlord_id = ?")
    if (houseId != null) clauses.append(" AND bh.id = ?")
    if (status != null) clauses.append(" AND jr.status = ?")

    return c.prepareStatement(
        """
        SELECT jr.id, jr.room_id, r.name, bh.id, bh.name,
               jr.tenant_user_id, u.username, u.full_name, u.phone,
               jr.id_card_masked, jr.hometown, jr.note,
               jr.status, jr.rejection_reason, jr.created_at, jr.reviewed_at
        FROM room_join_requests jr
        JOIN rooms r ON r.id = jr.room_id
        JOIN boarding_houses bh ON bh.id = r.house_id
        JOIN users u ON u.id = jr.tenant_user_id
        $clauses
        ORDER BY CASE WHEN jr.status = 'PENDING' THEN 0 ELSE 1 END, jr.id DESC
        """.trimIndent()
    ).use { ps ->
        var idx = 1
        ps.setLong(idx++, landlordId)
        if (houseId != null) ps.setLong(idx++, houseId)
        if (status != null) ps.setString(idx, status)
        ps.executeQuery().use { rs ->
            buildList {
                while (rs.next()) add(rs.toJoinRequestDto())
            }
        }
    }
}

private fun findOwnedJoinRequest(c: Connection, requestId: Long, landlordId: Long): StoredJoinRequest? =
    c.prepareStatement(
        """
        SELECT jr.id, jr.room_id, r.name, bh.id, bh.name,
               jr.tenant_user_id, u.username, u.full_name, u.phone,
               jr.id_card_masked, jr.hometown, jr.note,
               jr.status, jr.rejection_reason, jr.created_at, jr.reviewed_at,
               jr.id_card_enc
        FROM room_join_requests jr
        JOIN rooms r ON r.id = jr.room_id
        JOIN boarding_houses bh ON bh.id = r.house_id
        JOIN users u ON u.id = jr.tenant_user_id
        WHERE jr.id = ? AND bh.landlord_id = ?
        """.trimIndent()
    ).use { ps ->
        ps.setLong(1, requestId)
        ps.setLong(2, landlordId)
        ps.executeQuery().use { rs ->
            if (!rs.next()) null
            else StoredJoinRequest(
                dto = rs.toJoinRequestDto(),
                idCardEnc = rs.getString(17)
            )
        }
    }

internal fun findPendingJoinRequestForTenant(c: Connection, tenantUserId: Long): JoinRequestDto? =
    c.prepareStatement(
        """
        SELECT jr.id, jr.room_id, r.name, bh.id, bh.name,
               jr.tenant_user_id, u.username, u.full_name, u.phone,
               jr.id_card_masked, jr.hometown, jr.note,
               jr.status, jr.rejection_reason, jr.created_at, jr.reviewed_at
        FROM room_join_requests jr
        JOIN rooms r ON r.id = jr.room_id
        JOIN boarding_houses bh ON bh.id = r.house_id
        JOIN users u ON u.id = jr.tenant_user_id
        WHERE jr.tenant_user_id = ? AND jr.status = 'PENDING'
        ORDER BY jr.id DESC
        LIMIT 1
        """.trimIndent()
    ).use { ps ->
        ps.setLong(1, tenantUserId)
        ps.executeQuery().use { rs -> if (rs.next()) rs.toJoinRequestDto() else null }
    }

private fun findJoinRequestByIdForTenant(c: Connection, requestId: Long, tenantUserId: Long): JoinRequestDto? =
    c.prepareStatement(
        """
        SELECT jr.id, jr.room_id, r.name, bh.id, bh.name,
               jr.tenant_user_id, u.username, u.full_name, u.phone,
               jr.id_card_masked, jr.hometown, jr.note,
               jr.status, jr.rejection_reason, jr.created_at, jr.reviewed_at
        FROM room_join_requests jr
        JOIN rooms r ON r.id = jr.room_id
        JOIN boarding_houses bh ON bh.id = r.house_id
        JOIN users u ON u.id = jr.tenant_user_id
        WHERE jr.id = ? AND jr.tenant_user_id = ?
        """.trimIndent()
    ).use { ps ->
        ps.setLong(1, requestId)
        ps.setLong(2, tenantUserId)
        ps.executeQuery().use { rs -> if (rs.next()) rs.toJoinRequestDto() else null }
    }

private fun java.sql.ResultSet.toJoinRequestDto(): JoinRequestDto = JoinRequestDto(
    id = getLong(1),
    roomId = getLong(2),
    roomName = getString(3),
    houseId = getLong(4),
    houseName = getString(5),
    tenantUserId = getLong(6),
    tenantUsername = getString(7),
    tenantFullName = getString(8),
    tenantPhone = getString(9),
    idCard = getString(10),
    hometown = getString(11) ?: "",
    note = getString(12) ?: "",
    status = getString(13),
    rejectionReason = getString(14),
    createdAt = getTimestamp(15)?.toInstant()?.atZone(VN_ZONE)
        ?.format(DateTimeFormatter.ISO_OFFSET_DATE_TIME) ?: "",
    reviewedAt = getTimestamp(16)?.toInstant()?.atZone(VN_ZONE)
        ?.format(DateTimeFormatter.ISO_OFFSET_DATE_TIME)
)
