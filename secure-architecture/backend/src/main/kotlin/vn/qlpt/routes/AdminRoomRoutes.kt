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
import vn.qlpt.security.NotFoundException
import vn.qlpt.security.checkDomain
import vn.qlpt.security.requireDomain
import java.sql.Connection
import java.sql.Timestamp
import java.time.ZonedDateTime

/**
 * API Quản trị Phòng (`/admin/rooms` — bắt buộc `ADMIN`).
 * Bảo vệ lịch sử công nợ: cấm xóa phòng đã có hóa đơn thanh toán (409), hướng dẫn dùng `POST /{id}/checkout`.
 */
fun Route.adminRoomRoutes() {
    route("/admin/rooms") {
        get {
            Authz.requireAdmin(call)
            val rooms = Database.tx { c -> listAllRoomsWithTenants(c) }
            call.respond(rooms)
        }

        post {
            val admin = Authz.requireAdmin(call)
            val req = call.receive<RoomUpsertRequest>()
            val validated = validateRoomRequest(req)

            val created = Database.tx { c ->
                checkDomain(!roomNameExists(c, validated.name, excludeId = null)) { "Tên phòng này đã tồn tại" }
                val id = c.prepareStatement(
                    "INSERT INTO rooms(name, price, area, status, description) VALUES (?, ?, ?, ?, ?)",
                    arrayOf("id")
                ).use { ps ->
                    ps.setString(1, validated.name)
                    ps.setLong(2, validated.price)
                    ps.setDouble(3, validated.area)
                    ps.setInt(4, validated.status)
                    ps.setString(5, validated.description)
                    ps.executeUpdate()
                    ps.generatedKeys.use { rs ->
                        check(rs.next()) { "Không lấy được mã phòng vừa tạo" }
                        rs.getLong(1)
                    }
                }
                val dto = RoomDto(id, validated.name, validated.price, validated.area, validated.status, validated.description, null)
                AuditLogger.log(
                    actorId = admin.id,
                    action = "ROOM_CREATE",
                    entity = "room",
                    entityId = id,
                    newValue = roomAuditJson(dto),
                    ip = call.clientIp(),
                    conn = c,
                    actorUsername = admin.username
                )
                dto
            }
            call.respond(HttpStatusCode.Created, created)
        }

        put("/{id}") {
            val admin = Authz.requireAdmin(call)
            val roomId = call.requirePathId()
            val req = call.receive<RoomUpsertRequest>()
            val validated = validateRoomRequest(req)

            val updated = Database.tx { c ->
                val before = findRoomWithTenants(c, roomId) ?: throw NotFoundException()
                checkDomain(!roomNameExists(c, validated.name, excludeId = roomId)) { "Tên phòng này đã tồn tại" }
                val tenantCount = c.prepareStatement(
                    "SELECT COUNT(*) FROM tenants WHERE room_id = ? AND ended_at IS NULL"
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
                    "UPDATE rooms SET name = ?, price = ?, area = ?, status = ?, description = ? WHERE id = ?"
                ).use { ps ->
                    ps.setString(1, validated.name)
                    ps.setLong(2, validated.price)
                    ps.setDouble(3, validated.area)
                    ps.setInt(4, validated.status)
                    ps.setString(5, validated.description)
                    ps.setLong(6, roomId)
                    ps.executeUpdate()
                }
                val after = findRoomWithTenants(c, roomId)!!
                AuditLogger.log(
                    actorId = admin.id,
                    action = "ROOM_UPDATE",
                    entity = "room",
                    entityId = roomId,
                    oldValue = roomAuditJson(before),
                    newValue = roomAuditJson(after),
                    ip = call.clientIp(),
                    conn = c,
                    actorUsername = admin.username
                )
                after
            }
            call.respond(updated)
        }

        delete("/{id}") {
            val admin = Authz.requireAdmin(call)
            val roomId = call.requirePathId()

            Database.tx { c ->
                val before = findRoomWithTenants(c, roomId) ?: throw NotFoundException()
                if (before.tenantName != null) {
                    throw DomainConflictException(message = "Phòng đang có khách thuê, không thể xóa. Hãy dùng Trả phòng trước.")
                }
                if (hasRecentFormerTenant(c, roomId)) {
                    throw DomainConflictException(
                        message = "Phòng còn hồ sơ khách trả phòng chưa đủ $FORMER_TENANT_RETENTION_MONTHS tháng, chưa thể xóa."
                    )
                }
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

                c.prepareStatement("UPDATE users SET room_id = NULL WHERE room_id = ?").use { ps ->
                    ps.setLong(1, roomId)
                    ps.executeUpdate()
                }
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
                    actorId = admin.id,
                    action = "ROOM_DELETE",
                    entity = "room",
                    entityId = roomId,
                    oldValue = roomAuditJson(before),
                    ip = call.clientIp(),
                    conn = c,
                    actorUsername = admin.username
                )
            }
            call.respond(HttpStatusCode.NoContent)
        }

        post("/{id}/checkout") {
            val admin = Authz.requireAdmin(call)
            val roomId = call.requirePathId()

            val updated = Database.tx { c ->
                val before = findRoomWithTenants(c, roomId) ?: throw NotFoundException()
                c.prepareStatement("UPDATE users SET room_id = NULL WHERE room_id = ?").use { ps ->
                    ps.setLong(1, roomId)
                    ps.executeUpdate()
                }
                endTenancies(c, activeTenantIds(c, roomId), admin, call.clientIp())
                c.prepareStatement("UPDATE rooms SET status = 0 WHERE id = ?").use { ps ->
                    ps.setLong(1, roomId)
                    ps.executeUpdate()
                }
                val after = findRoomWithTenants(c, roomId)!!
                AuditLogger.log(
                    actorId = admin.id,
                    action = "ROOM_CHECKOUT",
                    entity = "room",
                    entityId = roomId,
                    oldValue = roomAuditJson(before),
                    newValue = roomAuditJson(after),
                    ip = call.clientIp(),
                    conn = c,
                    actorUsername = admin.username
                )
                after
            }
            call.respond(updated)
        }
    }
}

private fun activeTenantIds(c: Connection, roomId: Long): List<Long> =
    c.prepareStatement("SELECT id FROM tenants WHERE room_id = ? AND ended_at IS NULL ORDER BY id").use { ps ->
        ps.setLong(1, roomId)
        ps.executeQuery().use { rs -> buildList { while (rs.next()) add(rs.getLong(1)) } }
    }

private fun hasRecentFormerTenant(c: Connection, roomId: Long): Boolean {
    val keepAfter = ZonedDateTime.now(VN_ZONE).minusMonths(FORMER_TENANT_RETENTION_MONTHS).toInstant()
    return c.prepareStatement("SELECT 1 FROM tenants WHERE room_id = ? AND ended_at > ?").use { ps ->
        ps.setLong(1, roomId)
        ps.setTimestamp(2, Timestamp.from(keepAfter))
        ps.executeQuery().use { it.next() }
    }
}

/** Đồng bộ trạng thái phòng: `1` nếu còn ít nhất 1 khách thuê, `0` nếu trống. */
internal fun syncRoomStatus(conn: Connection, roomId: Long) {
    val count = conn.prepareStatement("SELECT COUNT(*) FROM tenants WHERE room_id = ? AND ended_at IS NULL").use { ps ->
        ps.setLong(1, roomId)
        ps.executeQuery().use { rs -> if (rs.next()) rs.getInt(1) else 0 }
    }
    conn.prepareStatement("UPDATE rooms SET status = ? WHERE id = ?").use { ps ->
        ps.setInt(1, if (count > 0) 1 else 0)
        ps.setLong(2, roomId)
        ps.executeUpdate()
    }
}

private data class ValidatedRoom(
    val name: String,
    val price: Long,
    val area: Double,
    val status: Int,
    val description: String
)

private fun validateRoomRequest(req: RoomUpsertRequest): ValidatedRoom {
    val name = req.name.trim()
    requireDomain(name.isNotBlank()) { "Vui lòng nhập tên phòng" }
    requireDomain(req.price > 0) { "Giá phòng phải lớn hơn 0" }
    requireDomain(req.area >= 0.0 && req.area.isFinite()) { "Diện tích phòng không hợp lệ" }
    requireDomain(req.status in 0..1) { "Trạng thái phòng không hợp lệ" }
    return ValidatedRoom(name, req.price, req.area, req.status, req.description.trim())
}

private fun roomNameExists(c: Connection, name: String, excludeId: Long?): Boolean {
    val sql = if (excludeId == null) {
        "SELECT 1 FROM rooms WHERE lower(name) = ?"
    } else {
        "SELECT 1 FROM rooms WHERE lower(name) = ? AND id <> ?"
    }
    return c.prepareStatement(sql).use { ps ->
        ps.setString(1, name.lowercase())
        if (excludeId != null) ps.setLong(2, excludeId)
        ps.executeQuery().use { it.next() }
    }
}

private fun listAllRoomsWithTenants(c: Connection): List<RoomDto> {
    val tenantsByRoom = mutableMapOf<Long, MutableList<String>>()
    c.prepareStatement("SELECT room_id, full_name FROM tenants WHERE ended_at IS NULL ORDER BY full_name ASC").use { ps ->
        ps.executeQuery().use { rs ->
            while (rs.next()) {
                tenantsByRoom.getOrPut(rs.getLong(1)) { mutableListOf() }.add(rs.getString(2))
            }
        }
    }
    return c.prepareStatement(
        "SELECT id, name, price, area, status, description FROM rooms ORDER BY name ASC"
    ).use { ps ->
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
                            tenantName = names
                        )
                    )
                }
            }
        }
    }
}

private fun findRoomWithTenants(c: Connection, roomId: Long): RoomDto? {
    val tenantNames = c.prepareStatement(
        "SELECT full_name FROM tenants WHERE room_id = ? AND ended_at IS NULL ORDER BY full_name ASC"
    ).use { ps ->
        ps.setLong(1, roomId)
        ps.executeQuery().use { rs ->
            buildList {
                while (rs.next()) add(rs.getString(1))
            }
        }
    }.takeIf { it.isNotEmpty() }?.joinToString(", ")

    return c.prepareStatement(
        "SELECT id, name, price, area, status, description FROM rooms WHERE id = ?"
    ).use { ps ->
        ps.setLong(1, roomId)
        ps.executeQuery().use { rs ->
            if (!rs.next()) null
            else RoomDto(
                id = rs.getLong(1),
                name = rs.getString(2),
                price = rs.getLong(3),
                area = rs.getDouble(4),
                status = rs.getInt(5),
                description = rs.getString(6) ?: "",
                tenantName = tenantNames
            )
        }
    }
}

private fun roomAuditJson(r: RoomDto): String = buildJsonObject {
    put("name", r.name)
    put("price", r.price)
    put("area", r.area)
    put("status", r.status)
    put("description", r.description)
    r.tenantName?.let { put("tenantName", it) }
}.toString()
