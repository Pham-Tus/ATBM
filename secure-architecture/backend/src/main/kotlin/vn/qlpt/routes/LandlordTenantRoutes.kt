package vn.qlpt.routes

import io.ktor.http.HttpStatusCode
import io.ktor.server.request.receive
import io.ktor.server.response.respond
import io.ktor.server.routing.Route
import io.ktor.server.routing.delete
import io.ktor.server.routing.get
import io.ktor.server.routing.post
import io.ktor.server.routing.put
import io.ktor.server.routing.route
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import vn.qlpt.audit.AuditLogger
import vn.qlpt.config.Database
import vn.qlpt.config.PhoneNormalizer
import vn.qlpt.model.TenantDto
import vn.qlpt.model.TenantUpsertRequest
import vn.qlpt.security.Authz
import vn.qlpt.security.FieldEncryptor
import vn.qlpt.security.NotFoundException
import vn.qlpt.security.requireDomain
import java.sql.Connection
import java.sql.Types

/**
 * [YC 2] API Quản lý Khách thuê theo Chủ trọ (`/landlord/tenants` — bắt buộc `LANDLORD`):
 * - Luôn cô lập theo `bh.landlord_id = landlord.id` (chống IDOR chéo chủ trọ).
 * - `GET /landlord/tenants`: LUÔN trả CCCD đã che (`id_card_masked`).
 * - `GET /landlord/tenants/{id}`: Giải mã `id_card_enc` bằng AES-256-GCM và ghi Audit Log `TENANT_VIEW_PII`.
 */
fun Route.landlordTenantRoutes() {
    route("/landlord/tenants") {
        get {
            val landlord = Authz.requireLandlord(call)
            val houseIdParam = call.request.queryParameters["houseId"]?.toLongOrNull()?.takeIf { it > 0 }
            val list = Database.tx { c ->
                if (houseIdParam != null) {
                    requireOwnedHouse(c, houseIdParam, landlord.id)
                }
                listMaskedTenantsForLandlord(c, landlord.id, houseIdParam)
            }
            call.respond(list)
        }

        get("/{id}") {
            val landlord = Authz.requireLandlord(call)
            val tenantId = call.requirePathId()

            val detail = Database.tx { c ->
                val stored = findOwnedStoredTenant(c, tenantId, landlord.id) ?: throw NotFoundException()
                val decryptedIdCard = FieldEncryptor.decrypt(stored.idCardEnc, FieldEncryptor.TENANT_ID_CARD_AAD)
                AuditLogger.log(
                    actorId = landlord.id,
                    action = "TENANT_VIEW_PII",
                    entity = "tenant",
                    entityId = tenantId,
                    ip = call.clientIp(),
                    conn = c,
                    actorUsername = landlord.username
                )
                TenantDto(
                    id = stored.id,
                    fullName = stored.fullName,
                    phone = stored.phone,
                    idCard = decryptedIdCard,
                    hometown = stored.hometown,
                    roomId = stored.roomId,
                    roomName = stored.roomName,
                    startDate = stored.startDate,
                    deposit = stored.deposit,
                    houseId = stored.houseId,
                    houseName = stored.houseName,
                    userId = stored.userId
                )
            }
            call.respond(detail)
        }

        post {
            val landlord = Authz.requireLandlord(call)
            val req = call.receive<TenantUpsertRequest>()
            val validated = validateTenantRequest(req, allowMaskedIdCard = false)

            val created = Database.tx { c ->
                val ownedRoom = requireOwnedRoom(c, validated.roomId, landlord.id)
                val idCardEnc = FieldEncryptor.encrypt(validated.idCard, FieldEncryptor.TENANT_ID_CARD_AAD)
                val idCardBidx = FieldEncryptor.blindIndex(validated.idCard)
                val idCardMasked = FieldEncryptor.mask(validated.idCard)

                // Nếu đã có user TENANT khớp SĐT và đang gắn đúng phòng này thì tự liên kết user_id
                val matchedUserId = findMatchingTenantUserForRoom(c, validated.roomId, validated.phoneNorm)

                val id = c.prepareStatement(
                    """
                    INSERT INTO tenants(
                        user_id, full_name, phone, phone_norm, id_card_enc, id_card_bidx, id_card_masked,
                        hometown, room_id, start_date, deposit
                    ) VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)
                    """.trimIndent(),
                    arrayOf("id")
                ).use { ps ->
                    if (matchedUserId != null) ps.setLong(1, matchedUserId) else ps.setNull(1, Types.BIGINT)
                    ps.setString(2, validated.fullName)
                    ps.setString(3, validated.phone)
                    ps.setString(4, validated.phoneNorm)
                    ps.setString(5, idCardEnc)
                    ps.setString(6, idCardBidx)
                    ps.setString(7, idCardMasked)
                    ps.setString(8, validated.hometown)
                    ps.setLong(9, validated.roomId)
                    ps.setString(10, validated.startDate)
                    ps.setLong(11, validated.deposit)
                    ps.executeUpdate()
                    ps.generatedKeys.use { rs ->
                        check(rs.next()) { "Không lấy được mã khách thuê vừa tạo" }
                        rs.getLong(1)
                    }
                }
                syncRoomStatus(c, validated.roomId)
                AuditLogger.log(
                    actorId = landlord.id,
                    action = "TENANT_CREATE",
                    entity = "tenant",
                    entityId = id,
                    newValue = tenantAuditJson(validated.fullName, validated.roomId, idCardMasked, validated.deposit),
                    ip = call.clientIp(),
                    conn = c,
                    actorUsername = landlord.username
                )
                TenantDto(
                    id = id,
                    fullName = validated.fullName,
                    phone = validated.phone,
                    idCard = idCardMasked,
                    hometown = validated.hometown,
                    roomId = validated.roomId,
                    roomName = ownedRoom.roomName,
                    startDate = validated.startDate,
                    deposit = validated.deposit,
                    houseId = ownedRoom.house.id,
                    houseName = ownedRoom.house.name,
                    userId = matchedUserId
                )
            }
            call.respond(HttpStatusCode.Created, created)
        }

        put("/{id}") {
            val landlord = Authz.requireLandlord(call)
            val tenantId = call.requirePathId()
            val req = call.receive<TenantUpsertRequest>()
            val validated = validateTenantRequest(req, allowMaskedIdCard = true)

            val updated = Database.tx { c ->
                val before = findOwnedStoredTenant(c, tenantId, landlord.id) ?: throw NotFoundException()
                val ownedRoom = requireOwnedRoom(c, validated.roomId, landlord.id)

                val (enc, bidx, masked) = if (validated.idCard.contains('*') && validated.idCard == before.idCardMasked) {
                    Triple(before.idCardEnc, before.idCardBidx, before.idCardMasked)
                } else {
                    requireDomain(!validated.idCard.contains('*')) { "Số CCCD/CMND không hợp lệ" }
                    Triple(
                        FieldEncryptor.encrypt(validated.idCard, FieldEncryptor.TENANT_ID_CARD_AAD),
                        FieldEncryptor.blindIndex(validated.idCard),
                        FieldEncryptor.mask(validated.idCard)
                    )
                }

                c.prepareStatement(
                    """
                    UPDATE tenants
                    SET full_name = ?, phone = ?, phone_norm = ?,
                        id_card_enc = ?, id_card_bidx = ?, id_card_masked = ?,
                        hometown = ?, room_id = ?, start_date = ?, deposit = ?
                    WHERE id = ?
                    """.trimIndent()
                ).use { ps ->
                    ps.setString(1, validated.fullName)
                    ps.setString(2, validated.phone)
                    ps.setString(3, validated.phoneNorm)
                    ps.setString(4, enc)
                    ps.setString(5, bidx)
                    ps.setString(6, masked)
                    ps.setString(7, validated.hometown)
                    ps.setLong(8, validated.roomId)
                    ps.setString(9, validated.startDate)
                    ps.setLong(10, validated.deposit)
                    ps.setLong(11, tenantId)
                    ps.executeUpdate()
                }

                if (before.roomId != validated.roomId) {
                    syncRoomStatus(c, before.roomId)
                    if (before.userId != null) {
                        // Nếu khách đã gắn tài khoản user_id thì chuyển luôn room_id sang phòng mới cùng chủ trọ
                        c.prepareStatement("UPDATE users SET room_id = ? WHERE id = ? AND room_id = ?").use { ps ->
                            ps.setLong(1, validated.roomId)
                            ps.setLong(2, before.userId)
                            ps.setLong(3, before.roomId)
                            ps.executeUpdate()
                        }
                    } else {
                        unlinkTenantUsersFromRoom(c, before.roomId, null, before.phoneNorm)
                    }
                    if (validated.phoneNorm != before.phoneNorm) {
                        unlinkTenantUsersFromRoom(c, before.roomId, null, validated.phoneNorm)
                    }
                }
                syncRoomStatus(c, validated.roomId)

                AuditLogger.log(
                    actorId = landlord.id,
                    action = "TENANT_UPDATE",
                    entity = "tenant",
                    entityId = tenantId,
                    oldValue = tenantAuditJson(before.fullName, before.roomId, before.idCardMasked, before.deposit),
                    newValue = tenantAuditJson(validated.fullName, validated.roomId, masked, validated.deposit),
                    ip = call.clientIp(),
                    conn = c,
                    actorUsername = landlord.username
                )
                TenantDto(
                    id = tenantId,
                    fullName = validated.fullName,
                    phone = validated.phone,
                    idCard = masked,
                    hometown = validated.hometown,
                    roomId = validated.roomId,
                    roomName = ownedRoom.roomName,
                    startDate = validated.startDate,
                    deposit = validated.deposit,
                    houseId = ownedRoom.house.id,
                    houseName = ownedRoom.house.name,
                    userId = before.userId
                )
            }
            call.respond(updated)
        }

        delete("/{id}") {
            val landlord = Authz.requireLandlord(call)
            val tenantId = call.requirePathId()

            Database.tx { c ->
                val before = findOwnedStoredTenant(c, tenantId, landlord.id) ?: throw NotFoundException()
                unlinkTenantUsersFromRoom(c, before.roomId, before.userId, before.phoneNorm)
                c.prepareStatement("DELETE FROM tenants WHERE id = ?").use { ps ->
                    ps.setLong(1, tenantId)
                    ps.executeUpdate()
                }
                syncRoomStatus(c, before.roomId)
                AuditLogger.log(
                    actorId = landlord.id,
                    action = "TENANT_DELETE",
                    entity = "tenant",
                    entityId = tenantId,
                    oldValue = tenantAuditJson(before.fullName, before.roomId, before.idCardMasked, before.deposit),
                    ip = call.clientIp(),
                    conn = c,
                    actorUsername = landlord.username
                )
            }
            call.respond(HttpStatusCode.NoContent)
        }
    }
}

private data class ValidatedTenant(
    val fullName: String,
    val phone: String,
    val phoneNorm: String,
    val idCard: String,
    val hometown: String,
    val roomId: Long,
    val startDate: String,
    val deposit: Long
)

private data class StoredTenant(
    val id: Long,
    val userId: Long?,
    val fullName: String,
    val phone: String,
    val phoneNorm: String,
    val idCardEnc: String,
    val idCardBidx: String,
    val idCardMasked: String,
    val hometown: String,
    val roomId: Long,
    val roomName: String,
    val houseId: Long,
    val houseName: String,
    val startDate: String,
    val deposit: Long
)

private val ID_CARD_DIGITS_REGEX = Regex("^\\d{9}(\\d{3})?$")

internal fun validateIdCardFormat(idCard: String) {
    requireDomain(ID_CARD_DIGITS_REGEX.matches(idCard.trim())) {
        "Số CCCD/CMND phải gồm đúng 9 hoặc 12 chữ số"
    }
}

private fun validateTenantRequest(req: TenantUpsertRequest, allowMaskedIdCard: Boolean): ValidatedTenant {
    val fullName = req.fullName.trim()
    val phone = req.phone.trim()
    val phoneNorm = PhoneNormalizer.normalize(phone)
    val idCard = req.idCard.trim()
    val startDate = req.startDate.trim()

    requireDomain(fullName.isNotBlank()) { "Vui lòng nhập họ tên khách thuê" }
    requireDomain(PhoneNormalizer.isPhoneLike(phone) && phoneNorm.length >= 9) { "Vui lòng nhập số điện thoại hợp lệ" }
    requireDomain(idCard.isNotBlank()) { "Vui lòng nhập số CCCD/CMND" }
    if (!allowMaskedIdCard || !idCard.contains('*')) {
        validateIdCardFormat(idCard)
    }
    requireDomain(req.roomId > 0) { "Vui lòng chọn phòng" }
    requireDomain(startDate.isNotBlank()) { "Vui lòng nhập ngày bắt đầu thuê" }
    requireDomain(req.deposit >= 0L) { "Tiền cọc không được âm" }

    return ValidatedTenant(
        fullName = fullName,
        phone = phone,
        phoneNorm = phoneNorm,
        idCard = idCard,
        hometown = req.hometown.trim(),
        roomId = req.roomId,
        startDate = startDate,
        deposit = req.deposit
    )
}

private fun findMatchingTenantUserForRoom(c: Connection, roomId: Long, phoneNorm: String): Long? =
    c.prepareStatement(
        "SELECT id FROM users WHERE role = 'TENANT' AND room_id = ? AND phone_norm = ? ORDER BY id ASC LIMIT 1"
    ).use { ps ->
        ps.setLong(1, roomId)
        ps.setString(2, phoneNorm)
        ps.executeQuery().use { rs -> if (rs.next()) rs.getLong(1) else null }
    }

private fun listMaskedTenantsForLandlord(c: Connection, landlordId: Long, houseId: Long?): List<TenantDto> {
    val houseClause = if (houseId != null) " AND bh.id = ?" else ""
    return c.prepareStatement(
        """
        SELECT t.id, t.full_name, t.phone, t.id_card_masked, t.hometown,
               t.room_id, r.name, t.start_date, t.deposit, bh.id, bh.name, t.user_id
        FROM tenants t
        JOIN rooms r ON r.id = t.room_id
        JOIN boarding_houses bh ON bh.id = r.house_id
        WHERE bh.landlord_id = ?$houseClause
        ORDER BY bh.id ASC, r.name ASC, t.full_name ASC
        """.trimIndent()
    ).use { ps ->
        ps.setLong(1, landlordId)
        if (houseId != null) ps.setLong(2, houseId)
        ps.executeQuery().use { rs ->
            buildList {
                while (rs.next()) {
                    val uid = rs.getLong(12).takeUnless { rs.wasNull() }
                    add(
                        TenantDto(
                            id = rs.getLong(1),
                            fullName = rs.getString(2),
                            phone = rs.getString(3),
                            idCard = rs.getString(4),
                            hometown = rs.getString(5) ?: "",
                            roomId = rs.getLong(6),
                            roomName = rs.getString(7) ?: "",
                            startDate = rs.getString(8) ?: "",
                            deposit = rs.getLong(9),
                            houseId = rs.getLong(10),
                            houseName = rs.getString(11) ?: "",
                            userId = uid
                        )
                    )
                }
            }
        }
    }
}

private fun findOwnedStoredTenant(c: Connection, tenantId: Long, landlordId: Long): StoredTenant? =
    c.prepareStatement(
        """
        SELECT t.id, t.user_id, t.full_name, t.phone, t.phone_norm,
               t.id_card_enc, t.id_card_bidx, t.id_card_masked,
               t.hometown, t.room_id, r.name, bh.id, bh.name, t.start_date, t.deposit
        FROM tenants t
        JOIN rooms r ON r.id = t.room_id
        JOIN boarding_houses bh ON bh.id = r.house_id
        WHERE t.id = ? AND bh.landlord_id = ?
        """.trimIndent()
    ).use { ps ->
        ps.setLong(1, tenantId)
        ps.setLong(2, landlordId)
        ps.executeQuery().use { rs ->
            if (!rs.next()) null
            else {
                val uid = rs.getLong(2).takeUnless { rs.wasNull() }
                StoredTenant(
                    id = rs.getLong(1),
                    userId = uid,
                    fullName = rs.getString(3),
                    phone = rs.getString(4),
                    phoneNorm = rs.getString(5),
                    idCardEnc = rs.getString(6),
                    idCardBidx = rs.getString(7),
                    idCardMasked = rs.getString(8),
                    hometown = rs.getString(9) ?: "",
                    roomId = rs.getLong(10),
                    roomName = rs.getString(11) ?: "",
                    houseId = rs.getLong(12),
                    houseName = rs.getString(13) ?: "",
                    startDate = rs.getString(14) ?: "",
                    deposit = rs.getLong(15)
                )
            }
        }
    }

internal fun tenantAuditJson(fullName: String, roomId: Long, idCardMasked: String, deposit: Long): String =
    buildJsonObject {
        put("fullName", fullName)
        put("roomId", roomId)
        put("idCardMasked", idCardMasked)
        put("deposit", deposit)
    }.toString()
