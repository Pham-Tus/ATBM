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
import vn.qlpt.model.RoomDto
import vn.qlpt.model.RoomUpsertRequest
import vn.qlpt.security.Authz
import vn.qlpt.security.DomainConflictException
import vn.qlpt.security.DomainValidationException
import vn.qlpt.security.checkDomain
import vn.qlpt.security.requireDomain
import java.sql.Connection

/**
 * API Quản lý Phòng theo Dãy trọ (`/landlord/rooms` — bắt buộc `LANDLORD`).
 * - Cho phép trùng tên phòng ở khác dãy (`UNIQUE(house_id, name)`), chặn trùng tên trong cùng dãy (409).
 * - Mọi thao tác đều kiểm tra `bh.landlord_id = landlord.id` chống IDOR chéo chủ trọ.
 * - Bảo vệ lịch sử công nợ: cấm xóa phòng đã có hóa đơn đã thanh toán hoặc giao dịch cổng thanh toán (409).
 */
fun Route.landlordRoomRoutes() {
    route("/landlord/rooms") {
        get {
            val landlord = Authz.requireLandlord(call)
            val houseIdParam = call.request.queryParameters["houseId"]?.toLongOrNull()?.takeIf { it > 0 }
            val rooms = Database.tx { c ->
                if (houseIdParam != null) {
                    requireOwnedHouse(c, houseIdParam, landlord.id)
                }
                listLandlordRoomsWithTenants(c, landlord.id, houseIdParam)
            }
            call.respond(rooms)
        }

        post {
            val landlord = Authz.requireLandlord(call)
            val req = call.receive<RoomUpsertRequest>()
            val validated = validateRoomRequest(req, requireHouseId = true)

            val created = Database.tx { c ->
                val house = requireOwnedHouse(c, validated.houseId, landlord.id)
                checkDomain(!roomNameExistsInHouse(c, house.id, validated.name, excludeId = null)) {
                    "Tên phòng này đã tồn tại trong ${house.name}"
                }
                val id = c.prepareStatement(
                    "INSERT INTO rooms(house_id, name, price, area, status, description) VALUES (?, ?, ?, ?, ?, ?)",
                    arrayOf("id")
                ).use { ps ->
                    ps.setLong(1, house.id)
                    ps.setString(2, validated.name)
                    ps.setLong(3, validated.price)
                    ps.setDouble(4, validated.area)
                    ps.setInt(5, validated.status)
                    ps.setString(6, validated.description)
                    ps.executeUpdate()
                    ps.generatedKeys.use { rs ->
                        check(rs.next()) { "Không lấy được mã phòng vừa tạo" }
                        rs.getLong(1)
                    }
                }
                val dto = RoomDto(
                    id = id,
                    name = validated.name,
                    price = validated.price,
                    area = validated.area,
                    status = validated.status,
                    description = validated.description,
                    tenantName = null,
                    houseId = house.id,
                    houseName = house.name
                )
                AuditLogger.log(
                    actorId = landlord.id,
                    action = "ROOM_CREATE",
                    entity = "room",
                    entityId = id,
                    newValue = roomAuditJson(dto),
                    ip = call.clientIp(),
                    conn = c,
                    actorUsername = landlord.username
                )
                dto
            }
            call.respond(HttpStatusCode.Created, created)
        }

        put("/{id}") {
            val landlord = Authz.requireLandlord(call)
            val roomId = call.requirePathId()
            val req = call.receive<RoomUpsertRequest>()
            val validated = validateRoomRequest(req, requireHouseId = false)

            val updated = Database.tx { c ->
                val owned = requireOwnedRoom(c, roomId, landlord.id)
                val before = findOwnedRoomWithTenants(c, roomId, landlord.id)!!
                val targetHouse = if (validated.houseId > 0 && validated.houseId != owned.house.id) {
                    requireOwnedHouse(c, validated.houseId, landlord.id)
                } else {
                    owned.house
                }

                checkDomain(!roomNameExistsInHouse(c, targetHouse.id, validated.name, excludeId = roomId)) {
                    "Tên phòng này đã tồn tại trong ${targetHouse.name}"
                }
                val tenantCount = c.prepareStatement(
                    "SELECT COUNT(*) FROM tenants WHERE room_id = ?"
                ).use { ps ->
                    ps.setLong(1, roomId)
                    ps.executeQuery().use { rs -> if (rs.next()) rs.getInt(1) else 0 }
                }
                if (tenantCount > 0 && validated.status == 0) {
                    throw DomainConflictException(
                        message = "Phòng đang có khách thuê, không thể chuyển về trạng thái Trống. Hãy dùng Trả phòng hoặc chuyển khách trước."
                    )
                }

                c.prepareStatement(
                    "UPDATE rooms SET house_id = ?, name = ?, price = ?, area = ?, status = ?, description = ? WHERE id = ?"
                ).use { ps ->
                    ps.setLong(1, targetHouse.id)
                    ps.setString(2, validated.name)
                    ps.setLong(3, validated.price)
                    ps.setDouble(4, validated.area)
                    ps.setInt(5, validated.status)
                    ps.setString(6, validated.description)
                    ps.setLong(7, roomId)
                    ps.executeUpdate()
                }

                val after = findOwnedRoomWithTenants(c, roomId, landlord.id)!!
                AuditLogger.log(
                    actorId = landlord.id,
                    action = "ROOM_UPDATE",
                    entity = "room",
                    entityId = roomId,
                    oldValue = roomAuditJson(before),
                    newValue = roomAuditJson(after),
                    ip = call.clientIp(),
                    conn = c,
                    actorUsername = landlord.username
                )
                after
            }
            call.respond(updated)
        }

        delete("/{id}") {
            val landlord = Authz.requireLandlord(call)
            val roomId = call.requirePathId()

            Database.tx { c ->
                requireOwnedRoom(c, roomId, landlord.id, forUpdate = true)
                val before = findOwnedRoomWithTenants(c, roomId, landlord.id)!!

                val paidCount = c.prepareStatement(
                    "SELECT COUNT(*) FROM invoices WHERE room_id = ? AND is_paid = TRUE"
                ).use { ps ->
                    ps.setLong(1, roomId)
                    ps.executeQuery().use { rs -> if (rs.next()) rs.getInt(1) else 0 }
                }
                if (paidCount > 0) {
                    throw DomainConflictException(
                        message = "Phòng đã có hóa đơn đã thanh toán, không thể xóa (cần giữ lịch sử công nợ). Hãy dùng Trả phòng."
                    )
                }

                val txnCount = c.prepareStatement(
                    "SELECT COUNT(*) FROM payment_transactions pt JOIN invoices i ON i.id = pt.invoice_id WHERE i.room_id = ?"
                ).use { ps ->
                    ps.setLong(1, roomId)
                    ps.executeQuery().use { rs -> if (rs.next()) rs.getInt(1) else 0 }
                }
                if (txnCount > 0) {
                    throw DomainConflictException(
                        message = "Phòng đã có lịch sử giao dịch cổng thanh toán, không thể xóa. Hãy dùng Trả phòng."
                    )
                }

                unlinkAllRoomUsers(c, roomId)
                c.prepareStatement("DELETE FROM tenants WHERE room_id = ?").use { ps ->
                    ps.setLong(1, roomId)
                    ps.executeUpdate()
                }
                c.prepareStatement("DELETE FROM invoices WHERE room_id = ?").use { ps ->
                    ps.setLong(1, roomId)
                    ps.executeUpdate()
                }
                c.prepareStatement("DELETE FROM rooms WHERE id = ?").use { ps ->
                    ps.setLong(1, roomId)
                    ps.executeUpdate()
                }
                AuditLogger.log(
                    actorId = landlord.id,
                    action = "ROOM_DELETE",
                    entity = "room",
                    entityId = roomId,
                    oldValue = roomAuditJson(before),
                    ip = call.clientIp(),
                    conn = c,
                    actorUsername = landlord.username
                )
            }
            call.respond(HttpStatusCode.NoContent)
        }

        post("/{id}/checkout") {
            val landlord = Authz.requireLandlord(call)
            val roomId = call.requirePathId()

            val updated = Database.tx { c ->
                requireOwnedRoom(c, roomId, landlord.id, forUpdate = true)
                val before = findOwnedRoomWithTenants(c, roomId, landlord.id)!!

                unlinkAllRoomUsers(c, roomId)
                c.prepareStatement("DELETE FROM tenants WHERE room_id = ?").use { ps ->
                    ps.setLong(1, roomId)
                    ps.executeUpdate()
                }
                c.prepareStatement(
                    "UPDATE room_invites SET revoked_at = now() WHERE room_id = ? AND revoked_at IS NULL"
                ).use { ps ->
                    ps.setLong(1, roomId)
                    ps.executeUpdate()
                }
                c.prepareStatement("UPDATE rooms SET status = 0 WHERE id = ?").use { ps ->
                    ps.setLong(1, roomId)
                    ps.executeUpdate()
                }
                val after = findOwnedRoomWithTenants(c, roomId, landlord.id)!!
                AuditLogger.log(
                    actorId = landlord.id,
                    action = "ROOM_CHECKOUT",
                    entity = "room",
                    entityId = roomId,
                    oldValue = roomAuditJson(before),
                    newValue = roomAuditJson(after),
                    ip = call.clientIp(),
                    conn = c,
                    actorUsername = landlord.username
                )
                after
            }
            call.respond(updated)
        }
    }
}

/** Đồng bộ trạng thái phòng: `1` nếu còn ít nhất 1 khách thuê, `0` nếu trống. */
internal fun syncRoomStatus(conn: Connection, roomId: Long) {
    val count = conn.prepareStatement("SELECT COUNT(*) FROM tenants WHERE room_id = ?").use { ps ->
        ps.setLong(1, roomId)
        ps.executeQuery().use { rs -> if (rs.next()) rs.getInt(1) else 0 }
    }
    conn.prepareStatement("UPDATE rooms SET status = ? WHERE id = ?").use { ps ->
        ps.setInt(1, if (count > 0) 1 else 0)
        ps.setLong(2, roomId)
        ps.executeUpdate()
    }
}

/**
 * Gỡ liên kết `users.room_id = NULL` theo cả `user_id` đã gắn trên `tenants` (ưu tiên) lẫn `(room_id, phone_norm)`
 * để khách từng quét QR vào phòng không bao giờ bị kẹt `ALREADY_IN_ROOM` sau khi trả phòng/bị xóa.
 */
internal fun unlinkTenantUsersFromRoom(conn: Connection, roomId: Long, tenantUserId: Long?, phoneNorm: String) {
    if (tenantUserId != null) {
        conn.prepareStatement("UPDATE users SET room_id = NULL WHERE id = ? AND room_id = ?").use { ps ->
            ps.setLong(1, tenantUserId)
            ps.setLong(2, roomId)
            ps.executeUpdate()
        }
    }
    if (phoneNorm.isNotBlank()) {
        conn.prepareStatement("UPDATE users SET room_id = NULL WHERE room_id = ? AND phone_norm = ?").use { ps ->
            ps.setLong(1, roomId)
            ps.setString(2, phoneNorm)
            ps.executeUpdate()
        }
    }
}

private fun unlinkAllRoomUsers(conn: Connection, roomId: Long) {
    val linkedUserIds = conn.prepareStatement(
        "SELECT user_id FROM tenants WHERE room_id = ? AND user_id IS NOT NULL"
    ).use { ps ->
        ps.setLong(1, roomId)
        ps.executeQuery().use { rs ->
            buildList {
                while (rs.next()) add(rs.getLong(1))
            }
        }
    }
    for (uid in linkedUserIds) {
        conn.prepareStatement("UPDATE users SET room_id = NULL WHERE id = ?").use { ps ->
            ps.setLong(1, uid)
            ps.executeUpdate()
        }
    }
    conn.prepareStatement("UPDATE users SET room_id = NULL WHERE room_id = ?").use { ps ->
        ps.setLong(1, roomId)
        ps.executeUpdate()
    }
}

private data class ValidatedRoom(
    val houseId: Long,
    val name: String,
    val price: Long,
    val area: Double,
    val status: Int,
    val description: String
)

private fun validateRoomRequest(req: RoomUpsertRequest, requireHouseId: Boolean): ValidatedRoom {
    val name = req.name.trim()
    if (requireHouseId && req.houseId <= 0L) {
        throw DomainValidationException(message = "Vui lòng chọn dãy trọ cho phòng")
    }
    requireDomain(name.isNotBlank()) { "Vui lòng nhập tên phòng" }
    requireDomain(req.price > 0) { "Giá phòng phải lớn hơn 0" }
    requireDomain(req.area >= 0.0 && req.area.isFinite()) { "Diện tích phòng không hợp lệ" }
    requireDomain(req.status in 0..1) { "Trạng thái phòng không hợp lệ" }
    return ValidatedRoom(req.houseId, name, req.price, req.area, req.status, req.description.trim())
}

private fun roomNameExistsInHouse(c: Connection, houseId: Long, name: String, excludeId: Long?): Boolean {
    val sql = if (excludeId == null) {
        "SELECT 1 FROM rooms WHERE house_id = ? AND lower(name) = ?"
    } else {
        "SELECT 1 FROM rooms WHERE house_id = ? AND lower(name) = ? AND id <> ?"
    }
    return c.prepareStatement(sql).use { ps ->
        ps.setLong(1, houseId)
        ps.setString(2, name.lowercase())
        if (excludeId != null) ps.setLong(3, excludeId)
        ps.executeQuery().use { it.next() }
    }
}

private fun listLandlordRoomsWithTenants(c: Connection, landlordId: Long, houseId: Long?): List<RoomDto> {
    val tenantsByRoom = mutableMapOf<Long, MutableList<String>>()
    c.prepareStatement(
        """
        SELECT t.room_id, t.full_name
        FROM tenants t
        JOIN rooms r ON r.id = t.room_id
        JOIN boarding_houses bh ON bh.id = r.house_id
        WHERE bh.landlord_id = ?
        ORDER BY t.full_name ASC
        """.trimIndent()
    ).use { ps ->
        ps.setLong(1, landlordId)
        ps.executeQuery().use { rs ->
            while (rs.next()) {
                tenantsByRoom.getOrPut(rs.getLong(1)) { mutableListOf() }.add(rs.getString(2))
            }
        }
    }

    val houseClause = if (houseId != null) " AND bh.id = ?" else ""
    return c.prepareStatement(
        """
        SELECT r.id, r.name, r.price, r.area, r.status, r.description, bh.id, bh.name
        FROM rooms r
        JOIN boarding_houses bh ON bh.id = r.house_id
        WHERE bh.landlord_id = ?$houseClause
        ORDER BY bh.id ASC, r.name ASC
        """.trimIndent()
    ).use { ps ->
        ps.setLong(1, landlordId)
        if (houseId != null) ps.setLong(2, houseId)
        ps.executeQuery().use { rs ->
            buildList {
                while (rs.next()) {
                    val id = rs.getLong(1)
                    val names = tenantsByRoom[id]?.takeIf { it.isNotEmpty() }?.joinToString(", ")
                    add(
                        RoomDto(
                            id = id,
                            name = rs.getString(2),
                            price = rs.getLong(3),
                            area = rs.getDouble(4),
                            status = rs.getInt(5),
                            description = rs.getString(6) ?: "",
                            tenantName = names,
                            houseId = rs.getLong(7),
                            houseName = rs.getString(8) ?: ""
                        )
                    )
                }
            }
        }
    }
}

private fun findOwnedRoomWithTenants(c: Connection, roomId: Long, landlordId: Long): RoomDto? {
    val tenantNames = c.prepareStatement(
        "SELECT full_name FROM tenants WHERE room_id = ? ORDER BY full_name ASC"
    ).use { ps ->
        ps.setLong(1, roomId)
        ps.executeQuery().use { rs ->
            buildList {
                while (rs.next()) add(rs.getString(1))
            }
        }
    }.takeIf { it.isNotEmpty() }?.joinToString(", ")

    return c.prepareStatement(
        """
        SELECT r.id, r.name, r.price, r.area, r.status, r.description, bh.id, bh.name
        FROM rooms r
        JOIN boarding_houses bh ON bh.id = r.house_id
        WHERE r.id = ? AND bh.landlord_id = ?
        """.trimIndent()
    ).use { ps ->
        ps.setLong(1, roomId)
        ps.setLong(2, landlordId)
        ps.executeQuery().use { rs ->
            if (!rs.next()) null
            else RoomDto(
                id = rs.getLong(1),
                name = rs.getString(2),
                price = rs.getLong(3),
                area = rs.getDouble(4),
                status = rs.getInt(5),
                description = rs.getString(6) ?: "",
                tenantName = tenantNames,
                houseId = rs.getLong(7),
                houseName = rs.getString(8) ?: ""
            )
        }
    }
}

private fun roomAuditJson(r: RoomDto): String = buildJsonObject {
    put("houseId", r.houseId)
    put("houseName", r.houseName)
    put("name", r.name)
    put("price", r.price)
    put("area", r.area)
    put("status", r.status)
    put("description", r.description)
    r.tenantName?.let { put("tenantName", it) }
}.toString()
