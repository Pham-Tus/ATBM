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
import vn.qlpt.model.BoardingHouseDto
import vn.qlpt.model.BoardingHouseUpsertRequest
import vn.qlpt.model.DashboardStatsDto
import vn.qlpt.security.Authz
import vn.qlpt.security.DomainConflictException
import vn.qlpt.security.NotFoundException
import vn.qlpt.security.UserStore
import vn.qlpt.security.checkDomain
import vn.qlpt.security.requireDomain
import java.sql.Connection

internal data class OwnedRoomInfo(
    val roomId: Long,
    val roomName: String,
    val roomPrice: Long,
    val roomArea: Double,
    val roomStatus: Int,
    val roomDescription: String,
    val house: BoardingHouseDto
)

/**
 * API Quản lý Đa Dãy trọ & Bảng thống kê Chủ trọ (`/landlord/houses`, `/landlord/dashboard`).
 * Mọi thao tác đều đối chiếu `landlord_id = principal.id`; truy cập dãy của chủ trọ khác luôn trả `404`.
 */
fun Route.landlordHouseRoutes() {
    route("/landlord") {
        route("/houses") {
            get {
                val landlord = Authz.requireLandlord(call)
                val list = Database.tx { c -> listHousesForLandlord(c, landlord.id) }
                call.respond(list)
            }

            post {
                val landlord = Authz.requireLandlord(call)
                val req = call.receive<BoardingHouseUpsertRequest>()
                val validated = validateHouseRequest(req)

                val created = Database.tx { c ->
                    checkDomain(!houseNameExists(c, landlord.id, validated.name, excludeId = null)) {
                        "Bạn đã có dãy trọ trùng tên này"
                    }
                    val landlordRow = UserStore.findById(c, landlord.id)!!
                    val effectivePhone = validated.contactPhone.ifBlank { landlordRow.phone }

                    val id = c.prepareStatement(
                        """
                        INSERT INTO boarding_houses(
                            landlord_id, name, address, contact_phone,
                            electric_rate, water_rate, service_fee, electric_tiers, water_tiers,
                            billing_day, auto_generate_invoices, bank_name, bank_account_number, bank_account_name, bank_bin
                        ) VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)
                        """.trimIndent(),
                        arrayOf("id")
                    ).use { ps ->
                        ps.setLong(1, landlord.id)
                        ps.setString(2, validated.name)
                        ps.setString(3, validated.address)
                        ps.setString(4, effectivePhone)
                        ps.setLong(5, validated.electricRate)
                        ps.setLong(6, validated.waterRate)
                        ps.setLong(7, validated.serviceFee)
                        ps.setString(8, validated.electricTiers)
                        ps.setString(9, validated.waterTiers)
                        ps.setInt(10, validated.billingDay)
                        ps.setBoolean(11, validated.autoGenerateInvoices)
                        ps.setString(12, validated.bankName)
                        ps.setString(13, validated.bankAccountNumber)
                        ps.setString(14, validated.bankAccountName)
                        ps.setString(15, validated.bankBin)
                        ps.executeUpdate()
                        ps.generatedKeys.use { rs ->
                            check(rs.next()) { "Không lấy được mã dãy trọ vừa tạo" }
                            rs.getLong(1)
                        }
                    }

                    val dto = requireOwnedHouse(c, id, landlord.id)
                    AuditLogger.log(
                        actorId = landlord.id,
                        action = "HOUSE_CREATE",
                        entity = "boarding_house",
                        entityId = id,
                        newValue = houseAuditJson(dto),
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
                val houseId = call.requirePathId()
                val req = call.receive<BoardingHouseUpsertRequest>()
                val validated = validateHouseRequest(req)

                val updated = Database.tx { c ->
                    val before = requireOwnedHouse(c, houseId, landlord.id)
                    checkDomain(!houseNameExists(c, landlord.id, validated.name, excludeId = houseId)) {
                        "Bạn đã có dãy trọ trùng tên này"
                    }
                    val effectivePhone = validated.contactPhone.ifBlank { before.contactPhone }

                    c.prepareStatement(
                        """
                        UPDATE boarding_houses
                        SET name = ?, address = ?, contact_phone = ?,
                            electric_rate = ?, water_rate = ?, service_fee = ?,
                            electric_tiers = ?, water_tiers = ?,
                            billing_day = ?, auto_generate_invoices = ?,
                            bank_name = ?, bank_account_number = ?, bank_account_name = ?, bank_bin = ?
                        WHERE id = ? AND landlord_id = ?
                        """.trimIndent()
                    ).use { ps ->
                        ps.setString(1, validated.name)
                        ps.setString(2, validated.address)
                        ps.setString(3, effectivePhone)
                        ps.setLong(4, validated.electricRate)
                        ps.setLong(5, validated.waterRate)
                        ps.setLong(6, validated.serviceFee)
                        ps.setString(7, validated.electricTiers)
                        ps.setString(8, validated.waterTiers)
                        ps.setInt(9, validated.billingDay)
                        ps.setBoolean(10, validated.autoGenerateInvoices)
                        ps.setString(11, validated.bankName)
                        ps.setString(12, validated.bankAccountNumber)
                        ps.setString(13, validated.bankAccountName)
                        ps.setString(14, validated.bankBin)
                        ps.setLong(15, houseId)
                        ps.setLong(16, landlord.id)
                        ps.executeUpdate()
                    }

                    val after = requireOwnedHouse(c, houseId, landlord.id)
                    AuditLogger.log(
                        actorId = landlord.id,
                        action = "HOUSE_UPDATE",
                        entity = "boarding_house",
                        entityId = houseId,
                        oldValue = houseAuditJson(before),
                        newValue = houseAuditJson(after),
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
                val houseId = call.requirePathId()

                Database.tx { c ->
                    val before = requireOwnedHouse(c, houseId, landlord.id)
                    if (before.totalRooms > 0) {
                        throw DomainConflictException(
                            message = "Dãy trọ đang chứa ${before.totalRooms} phòng, không thể xóa trực tiếp. Hãy xóa các phòng trống không có lịch sử công nợ trước."
                        )
                    }
                    c.prepareStatement("DELETE FROM boarding_houses WHERE id = ? AND landlord_id = ?").use { ps ->
                        ps.setLong(1, houseId)
                        ps.setLong(2, landlord.id)
                        ps.executeUpdate()
                    }
                    AuditLogger.log(
                        actorId = landlord.id,
                        action = "HOUSE_DELETE",
                        entity = "boarding_house",
                        entityId = houseId,
                        oldValue = houseAuditJson(before),
                        ip = call.clientIp(),
                        conn = c,
                        actorUsername = landlord.username
                    )
                }
                call.respond(HttpStatusCode.NoContent)
            }
        }

        get("/dashboard") {
            val landlord = Authz.requireLandlord(call)
            val houseIdParam = call.request.queryParameters["houseId"]?.toLongOrNull()?.takeIf { it > 0 }
            val stats = Database.tx { c ->
                if (houseIdParam != null) {
                    requireOwnedHouse(c, houseIdParam, landlord.id)
                }
                computeLandlordDashboardStats(c, landlord.id, houseIdParam)
            }
            call.respond(stats)
        }
    }
}

private data class ValidatedHouse(
    val name: String,
    val address: String,
    val contactPhone: String,
    val electricRate: Long,
    val waterRate: Long,
    val serviceFee: Long,
    val electricTiers: String,
    val waterTiers: String,
    val billingDay: Int,
    val autoGenerateInvoices: Boolean,
    val bankName: String,
    val bankAccountNumber: String,
    val bankAccountName: String,
    val bankBin: String
)

private fun validateHouseRequest(req: BoardingHouseUpsertRequest): ValidatedHouse {
    val name = req.name.trim()
    val address = req.address.trim()
    val contactPhone = req.contactPhone.trim()
    val electricTiers = req.electricTiers.trim()
    val waterTiers = req.waterTiers.trim()
    val bankName = req.bankName.trim()
    val bankAccountNumber = req.bankAccountNumber.trim()
    val bankAccountName = req.bankAccountName.trim()
    val bankBin = req.bankBin.trim()

    requireDomain(name.isNotBlank() && name.length <= 100) { "Vui lòng nhập tên dãy trọ (tối đa 100 ký tự)" }
    requireDomain(req.electricRate in 0L..1_000_000L) { "Đơn giá điện không hợp lệ" }
    requireDomain(req.waterRate in 0L..1_000_000L) { "Đơn giá nước không hợp lệ" }
    requireDomain(req.serviceFee in 0L..100_000_000L) { "Phí dịch vụ không hợp lệ" }
    requireDomain(req.billingDay in 1..28) { "Ngày chốt hóa đơn phải từ ngày 1 đến ngày 28 hàng tháng" }
    requireDomain(bankName.length <= 80) { "Tên ngân hàng quá dài" }
    requireDomain(bankAccountNumber.length <= 40) { "Số tài khoản ngân hàng không hợp lệ" }
    requireDomain(bankAccountName.length <= 100) { "Tên chủ tài khoản quá dài" }
    requireDomain(bankBin.isEmpty() || Regex("^\\d{6}$").matches(bankBin)) { "Mã BIN ngân hàng phải gồm đúng 6 chữ số" }
    validateTiersSyntax(electricTiers, req.electricRate, "điện")
    validateTiersSyntax(waterTiers, req.waterRate, "nước")

    return ValidatedHouse(
        name = name,
        address = address,
        contactPhone = contactPhone,
        electricRate = req.electricRate,
        waterRate = req.waterRate,
        serviceFee = req.serviceFee,
        electricTiers = electricTiers,
        waterTiers = waterTiers,
        billingDay = req.billingDay,
        autoGenerateInvoices = req.autoGenerateInvoices,
        bankName = bankName,
        bankAccountNumber = bankAccountNumber,
        bankAccountName = bankAccountName,
        bankBin = bankBin
    )
}

private fun houseNameExists(c: Connection, landlordId: Long, name: String, excludeId: Long?): Boolean {
    val sql = if (excludeId == null) {
        "SELECT 1 FROM boarding_houses WHERE landlord_id = ? AND lower(name) = ?"
    } else {
        "SELECT 1 FROM boarding_houses WHERE landlord_id = ? AND lower(name) = ? AND id <> ?"
    }
    return c.prepareStatement(sql).use { ps ->
        ps.setLong(1, landlordId)
        ps.setString(2, name.lowercase())
        if (excludeId != null) ps.setLong(3, excludeId)
        ps.executeQuery().use { it.next() }
    }
}

internal fun listHousesForLandlord(c: Connection, landlordId: Long): List<BoardingHouseDto> {
    val countsByHouse = mutableMapOf<Long, Pair<Int, Int>>() // total to occupied
    c.prepareStatement(
        """
        SELECT r.house_id, r.status, COUNT(*)
        FROM rooms r
        JOIN boarding_houses bh ON bh.id = r.house_id
        WHERE bh.landlord_id = ?
        GROUP BY r.house_id, r.status
        """.trimIndent()
    ).use { ps ->
        ps.setLong(1, landlordId)
        ps.executeQuery().use { rs ->
            while (rs.next()) {
                val hId = rs.getLong(1)
                val status = rs.getInt(2)
                val cnt = rs.getInt(3)
                val prev = countsByHouse[hId] ?: (0 to 0)
                countsByHouse[hId] = (prev.first + cnt) to (prev.second + if (status == 1) cnt else 0)
            }
        }
    }

    return c.prepareStatement(
        """
        SELECT id, landlord_id, name, address, contact_phone,
               electric_rate, water_rate, service_fee, electric_tiers, water_tiers, created_at,
               billing_day, auto_generate_invoices, bank_name, bank_account_number, bank_account_name, bank_bin
        FROM boarding_houses
        WHERE landlord_id = ?
        ORDER BY id ASC
        """.trimIndent()
    ).use { ps ->
        ps.setLong(1, landlordId)
        ps.executeQuery().use { rs ->
            buildList {
                while (rs.next()) {
                    val id = rs.getLong(1)
                    val (total, occupied) = countsByHouse[id] ?: (0 to 0)
                    add(
                        BoardingHouseDto(
                            id = id,
                            landlordId = rs.getLong(2),
                            name = rs.getString(3),
                            address = rs.getString(4) ?: "",
                            contactPhone = rs.getString(5) ?: "",
                            electricRate = rs.getLong(6),
                            waterRate = rs.getLong(7),
                            serviceFee = rs.getLong(8),
                            electricTiers = rs.getString(9) ?: "",
                            waterTiers = rs.getString(10) ?: "",
                            billingDay = rs.getInt(12),
                            autoGenerateInvoices = rs.getBoolean(13),
                            bankName = rs.getString(14) ?: "",
                            bankAccountNumber = rs.getString(15) ?: "",
                            bankAccountName = rs.getString(16) ?: "",
                            bankBin = rs.getString(17) ?: "",
                            totalRooms = total,
                            occupiedRooms = occupied,
                            availableRooms = (total - occupied).coerceAtLeast(0),
                            createdAt = rs.getTimestamp(11)?.toInstant()?.atZone(VN_ZONE)?.format(VN_DATE_FORMAT) ?: ""
                        )
                    )
                }
            }
        }
    }
}

internal fun findHouseById(c: Connection, houseId: Long): BoardingHouseDto? {
    var total = 0
    var occupied = 0
    c.prepareStatement("SELECT status, COUNT(*) FROM rooms WHERE house_id = ? GROUP BY status").use { ps ->
        ps.setLong(1, houseId)
        ps.executeQuery().use { rs ->
            while (rs.next()) {
                val cnt = rs.getInt(2)
                total += cnt
                if (rs.getInt(1) == 1) occupied += cnt
            }
        }
    }
    return c.prepareStatement(
        """
        SELECT id, landlord_id, name, address, contact_phone,
               electric_rate, water_rate, service_fee, electric_tiers, water_tiers, created_at,
               billing_day, auto_generate_invoices, bank_name, bank_account_number, bank_account_name, bank_bin
        FROM boarding_houses
        WHERE id = ?
        """.trimIndent()
    ).use { ps ->
        ps.setLong(1, houseId)
        ps.executeQuery().use { rs ->
            if (!rs.next()) null
            else BoardingHouseDto(
                id = rs.getLong(1),
                landlordId = rs.getLong(2),
                name = rs.getString(3),
                address = rs.getString(4) ?: "",
                contactPhone = rs.getString(5) ?: "",
                electricRate = rs.getLong(6),
                waterRate = rs.getLong(7),
                serviceFee = rs.getLong(8),
                electricTiers = rs.getString(9) ?: "",
                waterTiers = rs.getString(10) ?: "",
                billingDay = rs.getInt(12),
                autoGenerateInvoices = rs.getBoolean(13),
                bankName = rs.getString(14) ?: "",
                bankAccountNumber = rs.getString(15) ?: "",
                bankAccountName = rs.getString(16) ?: "",
                bankBin = rs.getString(17) ?: "",
                totalRooms = total,
                occupiedRooms = occupied,
                availableRooms = (total - occupied).coerceAtLeast(0),
                createdAt = rs.getTimestamp(11)?.toInstant()?.atZone(VN_ZONE)?.format(VN_DATE_FORMAT) ?: ""
            )
        }
    }
}

internal fun requireOwnedHouse(c: Connection, houseId: Long, landlordId: Long): BoardingHouseDto {
    val house = findHouseById(c, houseId) ?: throw NotFoundException()
    if (house.landlordId != landlordId) throw NotFoundException()
    return house
}

internal fun requireOwnedRoom(
    c: Connection,
    roomId: Long,
    landlordId: Long,
    forUpdate: Boolean = false
): OwnedRoomInfo {
    val houseId = c.prepareStatement(
        """
        SELECT r.house_id
        FROM rooms r
        JOIN boarding_houses bh ON bh.id = r.house_id
        WHERE r.id = ? AND bh.landlord_id = ?
        """.trimIndent()
    ).use { ps ->
        ps.setLong(1, roomId)
        ps.setLong(2, landlordId)
        ps.executeQuery().use { rs -> if (rs.next()) rs.getLong(1) else null }
    } ?: throw NotFoundException()

    val sql = "SELECT id, name, price, area, status, description FROM rooms WHERE id = ?" +
        if (forUpdate) " FOR UPDATE" else ""
    val (name, price, area, status, desc) = c.prepareStatement(sql).use { ps ->
        ps.setLong(1, roomId)
        ps.executeQuery().use { rs ->
            if (!rs.next()) throw NotFoundException()
            RoomBasicTuple(
                name = rs.getString(2),
                price = rs.getLong(3),
                area = rs.getDouble(4),
                status = rs.getInt(5),
                description = rs.getString(6) ?: ""
            )
        }
    }
    val house = requireOwnedHouse(c, houseId, landlordId)
    return OwnedRoomInfo(
        roomId = roomId,
        roomName = name,
        roomPrice = price,
        roomArea = area,
        roomStatus = status,
        roomDescription = desc,
        house = house
    )
}

private data class RoomBasicTuple(
    val name: String,
    val price: Long,
    val area: Double,
    val status: Int,
    val description: String
)

private fun computeLandlordDashboardStats(c: Connection, landlordId: Long, houseId: Long?): DashboardStatsDto {
    var totalHouses = 0
    var totalRooms = 0
    var availableRooms = 0
    var occupiedRooms = 0
    var totalTenants = 0
    var totalDeposit = 0L
    var unpaidInvoices = 0
    var paidInvoices = 0
    var unpaidAmount = 0L
    var paidAmount = 0L
    var pendingJoinRequests = 0

    c.prepareStatement("SELECT COUNT(*) FROM boarding_houses WHERE landlord_id = ?").use { ps ->
        ps.setLong(1, landlordId)
        ps.executeQuery().use { rs -> if (rs.next()) totalHouses = rs.getInt(1) }
    }

    val houseFilterSql = if (houseId != null) " AND bh.id = ?" else ""

    c.prepareStatement(
        "SELECT r.status, COUNT(*) FROM rooms r JOIN boarding_houses bh ON bh.id = r.house_id WHERE bh.landlord_id = ?$houseFilterSql GROUP BY r.status"
    ).use { ps ->
        ps.setLong(1, landlordId)
        if (houseId != null) ps.setLong(2, houseId)
        ps.executeQuery().use { rs ->
            while (rs.next()) {
                val count = rs.getInt(2)
                totalRooms += count
                if (rs.getInt(1) == 1) occupiedRooms += count else availableRooms += count
            }
        }
    }

    c.prepareStatement(
        """
        SELECT COUNT(*), COALESCE(SUM(t.deposit), 0)
        FROM tenants t
        JOIN rooms r ON r.id = t.room_id
        JOIN boarding_houses bh ON bh.id = r.house_id
        WHERE bh.landlord_id = ?$houseFilterSql
        """.trimIndent()
    ).use { ps ->
        ps.setLong(1, landlordId)
        if (houseId != null) ps.setLong(2, houseId)
        ps.executeQuery().use { rs ->
            if (rs.next()) {
                totalTenants = rs.getInt(1)
                totalDeposit = rs.getLong(2)
            }
        }
    }

    c.prepareStatement(
        """
        SELECT i.is_paid, COUNT(*), COALESCE(SUM(i.total_amount), 0)
        FROM invoices i
        JOIN rooms r ON r.id = i.room_id
        JOIN boarding_houses bh ON bh.id = r.house_id
        WHERE bh.landlord_id = ? AND i.status = 'PUBLISHED'$houseFilterSql
        GROUP BY i.is_paid
        """.trimIndent()
    ).use { ps ->
        ps.setLong(1, landlordId)
        if (houseId != null) ps.setLong(2, houseId)
        ps.executeQuery().use { rs ->
            while (rs.next()) {
                if (rs.getBoolean(1)) {
                    paidInvoices += rs.getInt(2)
                    paidAmount += rs.getLong(3)
                } else {
                    unpaidInvoices += rs.getInt(2)
                    unpaidAmount += rs.getLong(3)
                }
            }
        }
    }

    c.prepareStatement(
        """
        SELECT COUNT(*)
        FROM room_join_requests jr
        JOIN rooms r ON r.id = jr.room_id
        JOIN boarding_houses bh ON bh.id = r.house_id
        WHERE bh.landlord_id = ? AND jr.status = 'PENDING'$houseFilterSql
        """.trimIndent()
    ).use { ps ->
        ps.setLong(1, landlordId)
        if (houseId != null) ps.setLong(2, houseId)
        ps.executeQuery().use { rs ->
            if (rs.next()) pendingJoinRequests = rs.getInt(1)
        }
    }

    return DashboardStatsDto(
        totalHouses = totalHouses,
        totalRooms = totalRooms,
        availableRooms = availableRooms,
        occupiedRooms = occupiedRooms,
        totalTenants = totalTenants,
        unpaidInvoices = unpaidInvoices,
        paidInvoices = paidInvoices,
        unpaidAmount = unpaidAmount,
        paidAmount = paidAmount,
        totalDeposit = totalDeposit,
        pendingJoinRequests = pendingJoinRequests
    )
}

private fun houseAuditJson(h: BoardingHouseDto): String = buildJsonObject {
    put("name", h.name)
    put("address", h.address)
    put("contactPhone", h.contactPhone)
    put("electricRate", h.electricRate)
    put("waterRate", h.waterRate)
    put("serviceFee", h.serviceFee)
    put("electricTiers", h.electricTiers)
    put("waterTiers", h.waterTiers)
}.toString()
