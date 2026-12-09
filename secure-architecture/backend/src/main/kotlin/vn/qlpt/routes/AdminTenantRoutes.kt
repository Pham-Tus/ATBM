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
import vn.qlpt.security.DomainValidationException
import vn.qlpt.security.FieldEncryptor
import vn.qlpt.security.NotFoundException
import vn.qlpt.security.requireDomain
import java.sql.Connection

/**
 * [YC 2] API Quản trị Khách thuê (`/admin/tenants` — bắt buộc `ADMIN`):
 * - `GET /admin/tenants`: LUÔN trả CCCD đã che (`id_card_masked`), không bao giờ giải mã danh sách.
 * - `GET /admin/tenants/{id}`: Giải mã `id_card_enc` bằng AES-256-GCM (AAD `tenants.id_card`) và ghi
 *   nhật ký truy cập `TENANT_VIEW_PII` (tuyệt đối không ghi CCCD bản rõ vào `audit_logs`).
 * - Đồng bộ `rooms.status` và gỡ `users.room_id = NULL` khi khách chuyển phòng hoặc bị xóa.
 */
fun Route.adminTenantRoutes() {
    route("/admin/tenants") {
        get {
            Authz.requireAdmin(call)
            val list = Database.tx { c -> listMaskedTenants(c) }
            call.respond(list)
        }

        get("/{id}") {
            val admin = Authz.requireAdmin(call)
            val tenantId = call.requirePathId()

            val detail = Database.tx { c ->
                val stored = findStoredTenant(c, tenantId) ?: throw NotFoundException()
                val decryptedIdCard = FieldEncryptor.decrypt(stored.idCardEnc, FieldEncryptor.TENANT_ID_CARD_AAD)
                AuditLogger.log(
                    actorId = admin.id,
                    action = "TENANT_VIEW_PII",
                    entity = "tenant",
                    entityId = tenantId,
                    ip = call.clientIp(),
                    conn = c,
                    actorUsername = admin.username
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
                    deposit = stored.deposit
                )
            }
            call.respond(detail)
        }

        post {
            val admin = Authz.requireAdmin(call)
            val req = call.receive<TenantUpsertRequest>()
            val validated = validateTenantRequest(req, allowMaskedIdCard = false)

            val created = Database.tx { c ->
                val roomName = findRoomName(c, validated.roomId)
                    ?: throw DomainValidationException(message = "Phòng không tồn tại")

                val idCardEnc = FieldEncryptor.encrypt(validated.idCard, FieldEncryptor.TENANT_ID_CARD_AAD)
                val idCardBidx = FieldEncryptor.blindIndex(validated.idCard)
                val idCardMasked = FieldEncryptor.mask(validated.idCard)

                val id = c.prepareStatement(
                    """
                    INSERT INTO tenants(
                        full_name, phone, phone_norm, id_card_enc, id_card_bidx, id_card_masked,
                        hometown, room_id, start_date, deposit
                    ) VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?)
                    """.trimIndent(),
                    arrayOf("id")
                ).use { ps ->
                    ps.setString(1, validated.fullName)
                    ps.setString(2, validated.phone)
                    ps.setString(3, validated.phoneNorm)
                    ps.setString(4, idCardEnc)
                    ps.setString(5, idCardBidx)
                    ps.setString(6, idCardMasked)
                    ps.setString(7, validated.hometown)
                    ps.setLong(8, validated.roomId)
                    ps.setString(9, validated.startDate)
                    ps.setLong(10, validated.deposit)
                    ps.executeUpdate()
                    ps.generatedKeys.use { rs ->
                        check(rs.next()) { "Không lấy được mã khách thuê vừa tạo" }
                        rs.getLong(1)
                    }
                }
                syncRoomStatus(c, validated.roomId)
                AuditLogger.log(
                    actorId = admin.id,
                    action = "TENANT_CREATE",
                    entity = "tenant",
                    entityId = id,
                    newValue = tenantAuditJson(validated.fullName, validated.roomId, idCardMasked, validated.deposit),
                    ip = call.clientIp(),
                    conn = c,
                    actorUsername = admin.username
                )
                TenantDto(
                    id = id,
                    fullName = validated.fullName,
                    phone = validated.phone,
                    idCard = idCardMasked,
                    hometown = validated.hometown,
                    roomId = validated.roomId,
                    roomName = roomName,
                    startDate = validated.startDate,
                    deposit = validated.deposit
                )
            }
            call.respond(HttpStatusCode.Created, created)
        }

        put("/{id}") {
            val admin = Authz.requireAdmin(call)
            val tenantId = call.requirePathId()
            val req = call.receive<TenantUpsertRequest>()
            val validated = validateTenantRequest(req, allowMaskedIdCard = true)

            val updated = Database.tx { c ->
                val before = findStoredTenant(c, tenantId) ?: throw NotFoundException()
                val roomName = findRoomName(c, validated.roomId)
                    ?: throw DomainValidationException(message = "Phòng không tồn tại")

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
                    unlinkUserFromRoom(c, before.roomId, before.phoneNorm)
                    if (validated.phoneNorm != before.phoneNorm) {
                        unlinkUserFromRoom(c, before.roomId, validated.phoneNorm)
                    }
                }
                syncRoomStatus(c, validated.roomId)

                AuditLogger.log(
                    actorId = admin.id,
                    action = "TENANT_UPDATE",
                    entity = "tenant",
                    entityId = tenantId,
                    oldValue = tenantAuditJson(before.fullName, before.roomId, before.idCardMasked, before.deposit),
                    newValue = tenantAuditJson(validated.fullName, validated.roomId, masked, validated.deposit),
                    ip = call.clientIp(),
                    conn = c,
                    actorUsername = admin.username
                )
                TenantDto(
                    id = tenantId,
                    fullName = validated.fullName,
                    phone = validated.phone,
                    idCard = masked,
                    hometown = validated.hometown,
                    roomId = validated.roomId,
                    roomName = roomName,
                    startDate = validated.startDate,
                    deposit = validated.deposit
                )
            }
            call.respond(updated)
        }

        delete("/{id}") {
            val admin = Authz.requireAdmin(call)
            val tenantId = call.requirePathId()

            Database.tx { c ->
                val before = findStoredTenant(c, tenantId) ?: throw NotFoundException()
                unlinkUserFromRoom(c, before.roomId, before.phoneNorm)
                c.prepareStatement("DELETE FROM tenants WHERE id = ?").use { ps ->
                    ps.setLong(1, tenantId)
                    ps.executeUpdate()
                }
                syncRoomStatus(c, before.roomId)
                AuditLogger.log(
                    actorId = admin.id,
                    action = "TENANT_DELETE",
                    entity = "tenant",
                    entityId = tenantId,
                    oldValue = tenantAuditJson(before.fullName, before.roomId, before.idCardMasked, before.deposit),
                    ip = call.clientIp(),
                    conn = c,
                    actorUsername = admin.username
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
    val fullName: String,
    val phone: String,
    val phoneNorm: String,
    val idCardEnc: String,
    val idCardBidx: String,
    val idCardMasked: String,
    val hometown: String,
    val roomId: Long,
    val roomName: String,
    val startDate: String,
    val deposit: Long
)

private fun validateTenantRequest(req: TenantUpsertRequest, allowMaskedIdCard: Boolean): ValidatedTenant {
    val fullName = req.fullName.trim()
    val phone = req.phone.trim()
    val phoneNorm = PhoneNormalizer.normalize(phone)
    val idCard = req.idCard.trim()
    val startDate = req.startDate.trim()

    requireDomain(fullName.isNotBlank()) { "Vui lòng nhập họ tên khách thuê" }
    requireDomain(PhoneNormalizer.isPhoneLike(phone) && phoneNorm.length >= 9) { "Vui lòng nhập số điện thoại hợp lệ" }
    requireDomain(idCard.isNotBlank()) { "Vui lòng nhập số CCCD/CMND" }
    if (!allowMaskedIdCard) {
        requireDomain(!idCard.contains('*')) { "Số CCCD/CMND không hợp lệ" }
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

private fun listMaskedTenants(c: Connection): List<TenantDto> =
    c.prepareStatement(
        """
        SELECT t.id, t.full_name, t.phone, t.id_card_masked, t.hometown,
               t.room_id, COALESCE(r.name, 'Chưa xếp phòng'), t.start_date, t.deposit
        FROM tenants t
        LEFT JOIN rooms r ON r.id = t.room_id
        ORDER BY r.name ASC, t.full_name ASC
        """.trimIndent()
    ).use { ps ->
        ps.executeQuery().use { rs ->
            buildList {
                while (rs.next()) {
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
                            deposit = rs.getLong(9)
                        )
                    )
                }
            }
        }
    }

private fun findStoredTenant(c: Connection, tenantId: Long): StoredTenant? =
    c.prepareStatement(
        """
        SELECT t.id, t.full_name, t.phone, t.phone_norm,
               t.id_card_enc, t.id_card_bidx, t.id_card_masked,
               t.hometown, t.room_id, COALESCE(r.name, 'Chưa xếp phòng'), t.start_date, t.deposit
        FROM tenants t
        LEFT JOIN rooms r ON r.id = t.room_id
        WHERE t.id = ?
        """.trimIndent()
    ).use { ps ->
        ps.setLong(1, tenantId)
        ps.executeQuery().use { rs ->
            if (!rs.next()) null
            else StoredTenant(
                id = rs.getLong(1),
                fullName = rs.getString(2),
                phone = rs.getString(3),
                phoneNorm = rs.getString(4),
                idCardEnc = rs.getString(5),
                idCardBidx = rs.getString(6),
                idCardMasked = rs.getString(7),
                hometown = rs.getString(8) ?: "",
                roomId = rs.getLong(9),
                roomName = rs.getString(10) ?: "",
                startDate = rs.getString(11) ?: "",
                deposit = rs.getLong(12)
            )
        }
    }

private fun findRoomName(c: Connection, roomId: Long): String? =
    c.prepareStatement("SELECT name FROM rooms WHERE id = ?").use { ps ->
        ps.setLong(1, roomId)
        ps.executeQuery().use { rs -> if (rs.next()) rs.getString(1) else null }
    }

private fun unlinkUserFromRoom(c: Connection, roomId: Long, phoneNorm: String) {
    if (phoneNorm.isBlank()) return
    c.prepareStatement("UPDATE users SET room_id = NULL WHERE room_id = ? AND phone_norm = ?").use { ps ->
        ps.setLong(1, roomId)
        ps.setString(2, phoneNorm)
        ps.executeUpdate()
    }
}

private fun tenantAuditJson(fullName: String, roomId: Long, idCardMasked: String, deposit: Long): String =
    buildJsonObject {
        put("fullName", fullName)
        put("roomId", roomId)
        put("idCardMasked", idCardMasked)
        put("deposit", deposit)
    }.toString()
