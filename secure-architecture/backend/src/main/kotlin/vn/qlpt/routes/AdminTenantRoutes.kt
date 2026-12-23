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
import vn.qlpt.security.ActivePrincipal
import vn.qlpt.security.Authz
import vn.qlpt.security.DomainValidationException
import vn.qlpt.security.FieldEncryptor
import vn.qlpt.security.NotFoundException
import vn.qlpt.security.UserStore
import vn.qlpt.security.requireDomain
import java.sql.Connection
import java.sql.ResultSet
import java.sql.Types

/**
 * [YC 2] API Quản trị Khách thuê (`/admin/tenants` — bắt buộc `ADMIN`):
 * - `GET /admin/tenants`: LUÔN trả CCCD đã che (`id_card_masked`), không bao giờ giải mã danh sách.
 * - `GET /admin/tenants/{id}`: Giải mã `id_card_enc` bằng AES-256-GCM (AAD `tenants.id_card`) và ghi
 *   nhật ký truy cập `TENANT_VIEW_PII` (tuyệt đối không ghi CCCD bản rõ vào `audit_logs`).
 * - `DELETE` là trả phòng: hồ sơ được giữ lại và xem ở `GET /admin/tenants/former`.
 * - Đồng bộ `rooms.status`; tài khoản của khách đi theo khi chuyển phòng / đổi SĐT và bị gỡ phòng khi trả phòng.
 */
fun Route.adminTenantRoutes() {
    route("/admin/tenants") {
        get {
            Authz.requireAdmin(call)
            val list = Database.tx { c ->
                val unread = unreadFromTenants(c)
                listMaskedTenants(c, former = false).map { it.copy(unreadMessages = unread[it.id] ?: 0) }
            }
            call.respond(list)
        }

        get("/former") {
            Authz.requireAdmin(call)
            call.respond(Database.tx { c -> listMaskedTenants(c, former = true) })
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
                    deposit = stored.deposit,
                    endedDate = stored.endedDate,
                    paymentDueDay = stored.paymentDueDay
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
                        hometown, room_id, start_date, deposit, payment_due_day
                    ) VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)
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
                    ps.setObject(11, validated.paymentDueDay, Types.INTEGER)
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
                    newValue = tenantAuditJson(validated.fullName, validated.roomId, idCardMasked, validated.deposit, validated.paymentDueDay),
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
                    deposit = validated.deposit,
                    paymentDueDay = validated.paymentDueDay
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
                val before = findStoredTenant(c, tenantId)?.takeIf { it.endedDate == null } ?: throw NotFoundException()
                val roomName = findRoomName(c, validated.roomId)
                    ?: throw DomainValidationException(message = "Phòng không tồn tại")
                val paymentDueDay = validated.paymentDueDay ?: before.paymentDueDay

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
                        hometown = ?, room_id = ?, start_date = ?, deposit = ?, payment_due_day = ?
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
                    ps.setObject(11, paymentDueDay, Types.INTEGER)
                    ps.setLong(12, tenantId)
                    ps.executeUpdate()
                }

                if (before.roomId != validated.roomId) syncRoomStatus(c, before.roomId)
                syncRoomStatus(c, validated.roomId)
                syncLinkedAccount(c, before, validated, admin, call.clientIp())

                AuditLogger.log(
                    actorId = admin.id,
                    action = "TENANT_UPDATE",
                    entity = "tenant",
                    entityId = tenantId,
                    oldValue = tenantAuditJson(before.fullName, before.roomId, before.idCardMasked, before.deposit, before.paymentDueDay),
                    newValue = tenantAuditJson(validated.fullName, validated.roomId, masked, validated.deposit, paymentDueDay),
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
                    deposit = validated.deposit,
                    paymentDueDay = paymentDueDay
                )
            }
            call.respond(updated)
        }

        delete("/{id}") {
            val admin = Authz.requireAdmin(call)
            val tenantId = call.requirePathId()

            Database.tx { c ->
                val before = findStoredTenant(c, tenantId)?.takeIf { it.endedDate == null } ?: throw NotFoundException()
                unlinkUserFromRoom(c, before.roomId, before.phoneNorm)
                endTenancies(c, listOf(tenantId), admin, call.clientIp())
                syncRoomStatus(c, before.roomId)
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
    val deposit: Long,
    val paymentDueDay: Int?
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
    val deposit: Long,
    val endedDate: String?,
    val paymentDueDay: Int?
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
    requireDomain(req.paymentDueDay == null || req.paymentDueDay in 1..31) { "Hạn đóng tiền phòng phải là ngày từ 1 đến 31" }

    return ValidatedTenant(
        fullName = fullName,
        phone = phone,
        phoneNorm = phoneNorm,
        idCard = idCard,
        hometown = req.hometown.trim(),
        roomId = req.roomId,
        startDate = startDate,
        deposit = req.deposit,
        paymentDueDay = req.paymentDueDay
    )
}

private fun listMaskedTenants(c: Connection, former: Boolean): List<TenantDto> =
    c.prepareStatement(
        """
        SELECT t.id, t.full_name, t.phone, t.id_card_masked, t.hometown,
               t.room_id, COALESCE(r.name, 'Chưa xếp phòng'), t.start_date, t.deposit, t.ended_at, t.payment_due_day
        FROM tenants t
        LEFT JOIN rooms r ON r.id = t.room_id
        WHERE ${if (former) "t.ended_at IS NOT NULL" else "t.ended_at IS NULL"}
        ORDER BY ${if (former) "t.ended_at DESC, t.id DESC" else "r.name ASC, t.full_name ASC"}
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
                            deposit = rs.getLong(9),
                            endedDate = rs.endedDate(10),
                            paymentDueDay = rs.intOrNull(11)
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
               t.hometown, t.room_id, COALESCE(r.name, 'Chưa xếp phòng'), t.start_date, t.deposit, t.ended_at, t.payment_due_day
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
                deposit = rs.getLong(12),
                endedDate = rs.endedDate(13),
                paymentDueDay = rs.intOrNull(14)
            )
        }
    }

private fun ResultSet.endedDate(column: Int): String? =
    getTimestamp(column)?.toInstant()?.atZone(VN_ZONE)?.format(VN_DATE_FORMAT)

internal fun ResultSet.intOrNull(column: Int): Int? = getInt(column).takeUnless { wasNull() }

/** Thời gian tối thiểu giữ hồ sơ khách sau khi trả phòng; trong thời gian này phòng không xóa được. */
internal const val FORMER_TENANT_RETENTION_MONTHS = 3L

/** Kết thúc thuê: giữ nguyên hồ sơ (CCCD vẫn mã hóa), chỉ đánh dấu ngày trả phòng và ghi nhật ký kèm tiền cọc. */
internal fun endTenancies(c: Connection, tenantIds: List<Long>, admin: ActivePrincipal, ip: String) {
    for (id in tenantIds) {
        val tenant = findStoredTenant(c, id) ?: continue
        c.prepareStatement("UPDATE tenants SET ended_at = now() WHERE id = ? AND ended_at IS NULL").use { ps ->
            ps.setLong(1, id)
            ps.executeUpdate()
        }
        AuditLogger.log(
            actorId = admin.id,
            action = "TENANT_CHECKOUT",
            entity = "tenant",
            entityId = id,
            oldValue = tenantAuditJson(tenant.fullName, tenant.roomId, tenant.idCardMasked, tenant.deposit, tenant.paymentDueDay),
            ip = ip,
            conn = c,
            actorUsername = admin.username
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

/**
 * Giữ tài khoản đã gắn với khách khớp hồ sơ sau khi chuyển phòng hoặc đổi SĐT.
 * Chỉ áp dụng cho tài khoản quản trị viên ĐÃ gắn phòng: SĐT lúc tự đăng ký chưa được xác minh
 * nên không bao giờ tự gắn tài khoản mới vào phòng theo SĐT.
 */
private fun syncLinkedAccount(c: Connection, before: StoredTenant, after: ValidatedTenant, admin: ActivePrincipal, ip: String) {
    val roomChanged = before.roomId != after.roomId
    val phoneChanged = before.phoneNorm != after.phoneNorm
    if (!roomChanged && !phoneChanged) return

    val sharedPhone = countActiveTenants(c, before.roomId, before.phoneNorm) > 0
    val oldPhoneAccount = if (sharedPhone) null else findLinkedUserId(c, before.roomId, before.phoneNorm)
    val newPhoneAccount = if (phoneChanged) findLinkedUserId(c, before.roomId, after.phoneNorm) else null

    // Tài khoản đã mang SĐT mới khớp hồ sơ hơn; nếu chưa có thì đổi SĐT của tài khoản cũ (khi SĐT còn trống)
    val accountId = newPhoneAccount
        ?: oldPhoneAccount?.takeIf { !phoneChanged || !UserStore.phoneNormExists(c, after.phoneNorm, excludeUserId = it) }
    if (accountId != null) {
        val old = UserStore.findById(c, accountId)!!
        if (old.roomId != after.roomId || old.phoneNorm != after.phoneNorm) {
            c.prepareStatement("UPDATE users SET room_id = ?, phone = ?, phone_norm = ? WHERE id = ?").use { ps ->
                ps.setLong(1, after.roomId)
                ps.setString(2, after.phone)
                ps.setString(3, after.phoneNorm)
                ps.setLong(4, accountId)
                ps.executeUpdate()
            }
            AuditLogger.log(
                actorId = admin.id,
                action = "USER_FOLLOW_TENANT",
                entity = "user",
                entityId = accountId,
                oldValue = accountAuditJson(old.roomId, old.phone),
                newValue = accountAuditJson(after.roomId, after.phone),
                ip = ip,
                conn = c,
                actorUsername = admin.username
            )
        }
    }
    if (roomChanged && oldPhoneAccount != null && oldPhoneAccount != accountId) {
        unlinkUserFromRoom(c, before.roomId, before.phoneNorm)
    }
}

private fun findLinkedUserId(c: Connection, roomId: Long, phoneNorm: String): Long? {
    if (phoneNorm.isBlank()) return null
    return c.prepareStatement("SELECT id FROM users WHERE room_id = ? AND phone_norm = ? ORDER BY id LIMIT 1").use { ps ->
        ps.setLong(1, roomId)
        ps.setString(2, phoneNorm)
        ps.executeQuery().use { rs -> if (rs.next()) rs.getLong(1) else null }
    }
}

/** Người ở cùng phòng có thể khai chung một SĐT; khi đó tài khoản ở lại với người còn ở phòng. */
private fun countActiveTenants(c: Connection, roomId: Long, phoneNorm: String): Int =
    c.prepareStatement("SELECT COUNT(*) FROM tenants WHERE room_id = ? AND phone_norm = ? AND ended_at IS NULL").use { ps ->
        ps.setLong(1, roomId)
        ps.setString(2, phoneNorm)
        ps.executeQuery().use { rs -> rs.next(); rs.getInt(1) }
    }

private fun accountAuditJson(roomId: Long?, phone: String): String =
    buildJsonObject {
        put("roomId", roomId)
        put("phone", phone)
    }.toString()

private fun tenantAuditJson(fullName: String, roomId: Long, idCardMasked: String, deposit: Long, paymentDueDay: Int?): String =
    buildJsonObject {
        put("fullName", fullName)
        put("roomId", roomId)
        put("idCardMasked", idCardMasked)
        put("deposit", deposit)
        put("paymentDueDay", paymentDueDay)
    }.toString()
