package vn.qlpt.invoice

import io.ktor.http.HttpStatusCode
import io.ktor.server.request.receive
import io.ktor.server.request.receiveText
import io.ktor.server.response.respond
import io.ktor.server.routing.Route
import io.ktor.server.routing.delete
import io.ktor.server.routing.get
import io.ktor.server.routing.patch
import io.ktor.server.routing.post
import io.ktor.server.routing.route
import kotlinx.serialization.json.Json
import vn.qlpt.audit.AuditLogger
import vn.qlpt.config.Database
import vn.qlpt.model.BatchPublishInvoicesRequest
import vn.qlpt.model.CreateInvoiceRequest
import vn.qlpt.model.GenerateDraftInvoicesRequest
import vn.qlpt.model.InvoiceDto
import vn.qlpt.model.InvoicePreviewDto
import vn.qlpt.model.InvoicePreviewRequest
import vn.qlpt.model.PublishSingleInvoiceRequest
import vn.qlpt.model.ReasonRequest
import vn.qlpt.model.UpdateReadingsRequest
import vn.qlpt.routes.VN_DATE_FORMAT
import vn.qlpt.routes.VN_ZONE
import vn.qlpt.routes.clientIp
import vn.qlpt.routes.requireOwnedHouse
import vn.qlpt.routes.requireOwnedRoom
import vn.qlpt.routes.requirePathId
import vn.qlpt.security.Authz
import vn.qlpt.security.DomainConflictException
import vn.qlpt.security.DomainValidationException
import vn.qlpt.security.NotFoundException
import vn.qlpt.security.requireDomain
import java.sql.Connection
import java.time.format.DateTimeFormatter

private val MONTH_YEAR_REGEX = Regex("^(0[1-9]|1[0-2])/\\d{4}$")
private val invoiceJson = Json {
    ignoreUnknownKeys = true
    encodeDefaults = true
}

internal data class StoredInvoice(
    val dto: InvoiceDto,
    val electricTiers: String,
    val waterTiers: String,
    val landlordId: Long
)

/**
 * [YC 3] API Quản lý Hóa đơn theo Chủ trọ & Dãy trọ (`/landlord/invoices` — bắt buộc `LANDLORD`):
 * - Server tự lấy giá phòng và đơn giá / bậc thang từ `boarding_houses` chứa phòng đó, đồng thời kiểm tra
 *   `bh.landlord_id == landlord.id` (chống IDOR chéo chủ trọ).
 * - Hóa đơn đã thanh toán không được sửa/xóa; thanh toán từ `GATEWAY_WEBHOOK` tuyệt đối không thể hủy.
 */
fun Route.invoiceRoutes() {
    route("/landlord/invoices") {
        get {
            val landlord = Authz.requireLandlord(call)
            val houseIdParam = call.request.queryParameters["houseId"]?.toLongOrNull()?.takeIf { it > 0 }
            val list = Database.tx { c ->
                if (houseIdParam != null) {
                    requireOwnedHouse(c, houseIdParam, landlord.id)
                }
                listLandlordInvoices(c, landlord.id, houseIdParam)
            }
            call.respond(list)
        }

        post("/generate-drafts") {
            val landlord = Authz.requireLandlord(call)
            val req = call.receive<GenerateDraftInvoicesRequest>()
            val monthYear = req.monthYear.trim().ifBlank { MonthlyInvoiceGenerator.currentMonthYear() }
            requireDomain(MONTH_YEAR_REGEX.matches(monthYear)) { "Kỳ hóa đơn phải có dạng MM/yyyy" }

            val response = Database.tx { c ->
                val targetHouseId = req.houseId?.takeIf { it > 0 }
                if (targetHouseId != null) {
                    requireOwnedHouse(c, targetHouseId, landlord.id)
                }
                MonthlyInvoiceGenerator.generateDraftsInTx(
                    c = c,
                    monthYear = monthYear,
                    landlordId = landlord.id,
                    houseId = targetHouseId,
                    onlyAutoEnabledUpToDay = null,
                    actorId = landlord.id,
                    actorUsername = landlord.username,
                    ip = call.clientIp()
                )
            }
            call.respond(response)
        }

        post("/batch-publish") {
            val landlord = Authz.requireLandlord(call)
            val req = call.receive<BatchPublishInvoicesRequest>()
            requireDomain(req.items.isNotEmpty() && req.items.size <= 200) {
                "Danh sách chốt chỉ số phải có từ 1 đến 200 hóa đơn"
            }

            val published = Database.tx { c ->
                req.items.map { item ->
                    publishInvoiceInTx(
                        c = c,
                        invoiceId = item.invoiceId,
                        landlordId = landlord.id,
                        landlordUsername = landlord.username,
                        newElectric = item.newElectric,
                        newWater = item.newWater,
                        ip = call.clientIp()
                    )
                }
            }
            call.respond(published)
        }

        post("/{id}/publish") {
            val landlord = Authz.requireLandlord(call)
            val invoiceId = call.requirePathId()
            val rawBody = call.receiveText().trim()
            val req = if (rawBody.isNotEmpty()) {
                invoiceJson.decodeFromString(PublishSingleInvoiceRequest.serializer(), rawBody)
            } else {
                PublishSingleInvoiceRequest()
            }

            val published = Database.tx { c ->
                val current = loadOwnedStoredInvoice(c, invoiceId, landlord.id, forUpdate = true)
                publishInvoiceInTx(
                    c = c,
                    invoiceId = invoiceId,
                    landlordId = landlord.id,
                    landlordUsername = landlord.username,
                    newElectric = req.newElectric ?: current.dto.newElectric,
                    newWater = req.newWater ?: current.dto.newWater,
                    ip = call.clientIp()
                )
            }
            call.respond(published)
        }

        post("/preview") {
            val landlord = Authz.requireLandlord(call)
            val req = call.receive<InvoicePreviewRequest>()
            val preview = Database.tx { c ->
                val ownedRoom = requireOwnedRoom(c, req.roomId, landlord.id)
                val house = ownedRoom.house
                val prev = findPreviousReadings(c, req.roomId)
                val hasPrevious = prev != null
                val oldE = prev?.first ?: (req.initialOldElectric ?: 0)
                val oldW = prev?.second ?: (req.initialOldWater ?: 0)

                val breakdown = BillingCalculator.calculate(
                    oldElectric = oldE.toLong(),
                    newElectric = req.newElectric.toLong(),
                    oldWater = oldW.toLong(),
                    newWater = req.newWater.toLong(),
                    roomPrice = ownedRoom.roomPrice,
                    serviceFee = house.serviceFee,
                    electricTiers = BillingCalculator.parseTiers(house.electricTiers, house.electricRate),
                    waterTiers = BillingCalculator.parseTiers(house.waterTiers, house.waterRate)
                )

                InvoicePreviewDto(
                    roomId = req.roomId,
                    roomPrice = ownedRoom.roomPrice,
                    oldElectric = oldE,
                    newElectric = req.newElectric,
                    electricUsage = breakdown.electricUsage.toInt(),
                    electricRate = house.electricRate,
                    electricCost = breakdown.electricCost,
                    oldWater = oldW,
                    newWater = req.newWater,
                    waterUsage = breakdown.waterUsage.toInt(),
                    waterRate = house.waterRate,
                    waterCost = breakdown.waterCost,
                    serviceFee = house.serviceFee,
                    totalAmount = breakdown.total,
                    hasPreviousInvoice = hasPrevious
                )
            }
            call.respond(preview)
        }

        post {
            val landlord = Authz.requireLandlord(call)
            val req = call.receive<CreateInvoiceRequest>()
            val monthYear = req.monthYear.trim()
            requireDomain(MONTH_YEAR_REGEX.matches(monthYear)) { "Kỳ hóa đơn phải có dạng MM/yyyy" }

            val created = Database.tx { c ->
                val ownedRoom = requireOwnedRoom(c, req.roomId, landlord.id, forUpdate = true)
                val house = ownedRoom.house
                val duplicated = c.prepareStatement(
                    "SELECT 1 FROM invoices WHERE room_id = ? AND month_year = ?"
                ).use { ps ->
                    ps.setLong(1, req.roomId)
                    ps.setString(2, monthYear)
                    ps.executeQuery().use { it.next() }
                }
                if (duplicated) {
                    throw DomainConflictException(message = "Phòng này đã có hóa đơn kỳ $monthYear")
                }

                val prev = findPreviousReadings(c, req.roomId)
                val oldE = prev?.first ?: (req.initialOldElectric ?: 0)
                val oldW = prev?.second ?: (req.initialOldWater ?: 0)

                val breakdown = BillingCalculator.calculate(
                    oldElectric = oldE.toLong(),
                    newElectric = req.newElectric.toLong(),
                    oldWater = oldW.toLong(),
                    newWater = req.newWater.toLong(),
                    roomPrice = ownedRoom.roomPrice,
                    serviceFee = house.serviceFee,
                    electricTiers = BillingCalculator.parseTiers(house.electricTiers, house.electricRate),
                    waterTiers = BillingCalculator.parseTiers(house.waterTiers, house.waterRate)
                )

                val id = c.prepareStatement(
                    """
                    INSERT INTO invoices(
                        room_id, month_year, room_price,
                        old_electric, new_electric, electric_rate,
                        old_water, new_water, water_rate,
                        service_fee, electric_cost, water_cost,
                        electric_tiers, water_tiers, total_amount,
                        is_paid, created_by
                    ) VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, FALSE, ?)
                    """.trimIndent(),
                    arrayOf("id")
                ).use { ps ->
                    ps.setLong(1, req.roomId)
                    ps.setString(2, monthYear)
                    ps.setLong(3, ownedRoom.roomPrice)
                    ps.setInt(4, oldE)
                    ps.setInt(5, req.newElectric)
                    ps.setLong(6, house.electricRate)
                    ps.setInt(7, oldW)
                    ps.setInt(8, req.newWater)
                    ps.setLong(9, house.waterRate)
                    ps.setLong(10, house.serviceFee)
                    ps.setLong(11, breakdown.electricCost)
                    ps.setLong(12, breakdown.waterCost)
                    ps.setString(13, house.electricTiers)
                    ps.setString(14, house.waterTiers)
                    ps.setLong(15, breakdown.total)
                    ps.setLong(16, landlord.id)
                    ps.executeUpdate()
                    ps.generatedKeys.use { rs ->
                        check(rs.next()) { "Không lấy được mã hóa đơn vừa tạo" }
                        rs.getLong(1)
                    }
                }

                val dto = loadOwnedStoredInvoice(c, id, landlord.id).dto
                AuditLogger.log(
                    actorId = landlord.id,
                    action = "INVOICE_CREATE",
                    entity = "invoice",
                    entityId = id,
                    newValue = dto.toAuditJson(),
                    ip = call.clientIp(),
                    conn = c,
                    actorUsername = landlord.username
                )
                dto
            }
            call.respond(HttpStatusCode.Created, created)
        }

        patch("/{id}/readings") {
            val landlord = Authz.requireLandlord(call)
            val invoiceId = call.requirePathId()
            val req = call.receive<UpdateReadingsRequest>()
            val reason = req.reason.trim()
            requireDomain(reason.length >= 5) { "Vui lòng nhập lý do chỉnh sửa (tối thiểu 5 ký tự)" }

            val updated = Database.tx { c ->
                val before = loadOwnedStoredInvoice(c, invoiceId, landlord.id, forUpdate = true)
                if (before.dto.isPaid) {
                    throw DomainConflictException(message = "Không thể sửa hóa đơn đã thanh toán")
                }

                val breakdown = BillingCalculator.calculate(
                    oldElectric = before.dto.oldElectric.toLong(),
                    newElectric = req.newElectric.toLong(),
                    oldWater = before.dto.oldWater.toLong(),
                    newWater = req.newWater.toLong(),
                    roomPrice = before.dto.roomPrice,
                    serviceFee = before.dto.serviceFee,
                    electricTiers = BillingCalculator.parseTiers(before.electricTiers, before.dto.electricRate),
                    waterTiers = BillingCalculator.parseTiers(before.waterTiers, before.dto.waterRate)
                )

                val updatedRows = c.prepareStatement(
                    """
                    UPDATE invoices
                    SET new_electric = ?, new_water = ?, electric_cost = ?, water_cost = ?,
                        total_amount = ?, updated_at = now()
                    WHERE id = ? AND is_paid = FALSE
                    """.trimIndent()
                ).use { ps ->
                    ps.setInt(1, req.newElectric)
                    ps.setInt(2, req.newWater)
                    ps.setLong(3, breakdown.electricCost)
                    ps.setLong(4, breakdown.waterCost)
                    ps.setLong(5, breakdown.total)
                    ps.setLong(6, invoiceId)
                    ps.executeUpdate()
                }
                if (updatedRows != 1) {
                    throw DomainConflictException(message = "Không thể sửa hóa đơn đã thanh toán")
                }

                val after = loadOwnedStoredInvoice(c, invoiceId, landlord.id).dto
                AuditLogger.log(
                    actorId = landlord.id,
                    action = "INVOICE_UPDATE",
                    entity = "invoice",
                    entityId = invoiceId,
                    oldValue = before.dto.toAuditJson(),
                    newValue = after.toAuditJson(),
                    reason = reason,
                    ip = call.clientIp(),
                    conn = c,
                    actorUsername = landlord.username
                )
                after
            }
            call.respond(updated)
        }

        post("/{id}/manual-payment") {
            val landlord = Authz.requireLandlord(call)
            val invoiceId = call.requirePathId()
            val req = call.receive<ReasonRequest>()
            val reason = req.reason.trim()
            requireDomain(reason.length >= 5) { "Vui lòng nhập ghi chú xác nhận (tối thiểu 5 ký tự)" }

            val after = Database.tx { c ->
                val before = loadOwnedStoredInvoice(c, invoiceId, landlord.id, forUpdate = true)
                if (before.dto.status != "PUBLISHED") {
                    throw DomainConflictException(message = "Vui lòng chốt chỉ số và phát hành hóa đơn nháp trước khi xác nhận thu tiền")
                }
                if (before.dto.isPaid) {
                    throw DomainConflictException(message = "Hóa đơn đã được thanh toán")
                }

                val updatedRows = c.prepareStatement(
                    """
                    UPDATE invoices
                    SET is_paid = TRUE, payment_method = 'MANUAL_CASH',
                        paid_at = now(), paid_by = ?, updated_at = now()
                    WHERE id = ? AND is_paid = FALSE
                    """.trimIndent()
                ).use { ps ->
                    ps.setLong(1, landlord.id)
                    ps.setLong(2, invoiceId)
                    ps.executeUpdate()
                }
                if (updatedRows != 1) {
                    throw DomainConflictException(message = "Hóa đơn đã được thanh toán")
                }

                val updated = loadOwnedStoredInvoice(c, invoiceId, landlord.id).dto
                AuditLogger.log(
                    actorId = landlord.id,
                    action = "PAYMENT_MANUAL_CONFIRM",
                    entity = "invoice",
                    entityId = invoiceId,
                    oldValue = before.dto.toAuditJson(),
                    newValue = updated.toAuditJson(),
                    reason = reason,
                    ip = call.clientIp(),
                    conn = c,
                    actorUsername = landlord.username
                )
                updated
            }
            call.respond(after)
        }

        post("/{id}/revert-manual-payment") {
            val landlord = Authz.requireLandlord(call)
            val invoiceId = call.requirePathId()
            val req = call.receive<ReasonRequest>()
            val reason = req.reason.trim()
            requireDomain(reason.length >= 5) { "Vui lòng nhập lý do hủy xác nhận (tối thiểu 5 ký tự)" }

            val after = Database.tx { c ->
                val before = loadOwnedStoredInvoice(c, invoiceId, landlord.id, forUpdate = true)
                if (!before.dto.isPaid) {
                    throw DomainConflictException(message = "Hóa đơn chưa thanh toán")
                }
                if (before.dto.paymentMethod != "MANUAL_CASH") {
                    throw DomainConflictException(message = "Không thể hủy thanh toán đến từ cổng thanh toán")
                }

                val updatedRows = c.prepareStatement(
                    """
                    UPDATE invoices
                    SET is_paid = FALSE, payment_method = NULL,
                        paid_at = NULL, paid_by = NULL, updated_at = now()
                    WHERE id = ? AND is_paid = TRUE AND payment_method = 'MANUAL_CASH'
                    """.trimIndent()
                ).use { ps ->
                    ps.setLong(1, invoiceId)
                    ps.executeUpdate()
                }
                if (updatedRows != 1) {
                    throw DomainConflictException(message = "Không thể hủy thanh toán đến từ cổng thanh toán")
                }

                val updated = loadOwnedStoredInvoice(c, invoiceId, landlord.id).dto
                AuditLogger.log(
                    actorId = landlord.id,
                    action = "PAYMENT_MANUAL_REVERT",
                    entity = "invoice",
                    entityId = invoiceId,
                    oldValue = before.dto.toAuditJson(),
                    newValue = updated.toAuditJson(),
                    reason = reason,
                    ip = call.clientIp(),
                    conn = c,
                    actorUsername = landlord.username
                )
                updated
            }
            call.respond(after)
        }

        delete("/{id}") {
            val landlord = Authz.requireLandlord(call)
            val invoiceId = call.requirePathId()
            val rawBody = call.receiveText().trim()
            val reason = if (rawBody.isNotEmpty()) {
                try {
                    invoiceJson.decodeFromString(ReasonRequest.serializer(), rawBody).reason.trim()
                } catch (_: Exception) {
                    throw DomainValidationException(message = "Dữ liệu lý do xóa hóa đơn không hợp lệ")
                }
            } else {
                (call.request.queryParameters["reason"] ?: call.request.headers["X-Reason"]).orEmpty().trim()
            }
            requireDomain(reason.length >= 5) { "Vui lòng nhập lý do xóa hóa đơn (tối thiểu 5 ký tự)" }

            Database.tx { c ->
                val before = loadOwnedStoredInvoice(c, invoiceId, landlord.id, forUpdate = true)
                if (before.dto.isPaid) {
                    throw DomainConflictException(message = "Không thể xóa hóa đơn đã thanh toán")
                }

                val txnCount = c.prepareStatement(
                    "SELECT COUNT(*) FROM payment_transactions WHERE invoice_id = ?"
                ).use { ps ->
                    ps.setLong(1, invoiceId)
                    ps.executeQuery().use { rs -> if (rs.next()) rs.getInt(1) else 0 }
                }
                if (txnCount > 0) {
                    throw DomainConflictException(message = "Hóa đơn đã có lịch sử giao dịch cổng thanh toán, không thể xóa")
                }

                val deletedRows = c.prepareStatement(
                    "DELETE FROM invoices WHERE id = ? AND is_paid = FALSE"
                ).use { ps ->
                    ps.setLong(1, invoiceId)
                    ps.executeUpdate()
                }
                if (deletedRows != 1) {
                    throw DomainConflictException(message = "Không thể xóa hóa đơn đã thanh toán")
                }

                AuditLogger.log(
                    actorId = landlord.id,
                    action = "INVOICE_DELETE",
                    entity = "invoice",
                    entityId = invoiceId,
                    oldValue = before.dto.toAuditJson(),
                    reason = reason,
                    ip = call.clientIp(),
                    conn = c,
                    actorUsername = landlord.username
                )
            }
            call.respond(HttpStatusCode.NoContent)
        }
    }
}

private fun findPreviousReadings(c: Connection, roomId: Long): Pair<Int, Int>? =
    c.prepareStatement(
        "SELECT new_electric, new_water FROM invoices WHERE room_id = ? ORDER BY id DESC LIMIT 1"
    ).use { ps ->
        ps.setLong(1, roomId)
        ps.executeQuery().use { rs ->
            if (rs.next()) rs.getInt(1) to rs.getInt(2) else null
        }
    }

private fun listLandlordInvoices(c: Connection, landlordId: Long, houseId: Long?): List<InvoiceDto> {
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
        SELECT i.id, i.room_id, r.name,
               i.month_year, i.room_price, i.old_electric, i.new_electric, i.electric_rate,
               i.old_water, i.new_water, i.water_rate, i.service_fee, i.electric_cost, i.water_cost,
               i.total_amount, i.is_paid, i.created_at, i.payment_method, i.paid_at,
               bh.id, bh.name, i.status
        FROM invoices i
        JOIN rooms r ON r.id = i.room_id
        JOIN boarding_houses bh ON bh.id = r.house_id
        WHERE bh.landlord_id = ?$houseClause
        ORDER BY CASE WHEN i.status = 'DRAFT' THEN 0 ELSE 1 END, i.is_paid ASC, i.id DESC
        """.trimIndent()
    ).use { ps ->
        ps.setLong(1, landlordId)
        if (houseId != null) ps.setLong(2, houseId)
        ps.executeQuery().use { rs ->
            buildList {
                while (rs.next()) {
                    val roomId = rs.getLong(2)
                    val tenantName = tenantsByRoom[roomId]?.takeIf { it.isNotEmpty() }?.joinToString(", ") ?: "Khách thuê"
                    add(
                        InvoiceDto(
                            id = rs.getLong(1),
                            roomId = roomId,
                            roomName = rs.getString(3) ?: "Phòng đã xóa",
                            tenantName = tenantName,
                            monthYear = rs.getString(4),
                            roomPrice = rs.getLong(5),
                            oldElectric = rs.getInt(6),
                            newElectric = rs.getInt(7),
                            electricRate = rs.getLong(8),
                            oldWater = rs.getInt(9),
                            newWater = rs.getInt(10),
                            waterRate = rs.getLong(11),
                            serviceFee = rs.getLong(12),
                            electricCost = rs.getLong(13),
                            waterCost = rs.getLong(14),
                            totalAmount = rs.getLong(15),
                            status = rs.getString(22) ?: "PUBLISHED",
                            isPaid = rs.getBoolean(16),
                            createdDate = rs.getTimestamp(17)?.toInstant()?.atZone(VN_ZONE)?.format(VN_DATE_FORMAT) ?: "",
                            paymentMethod = rs.getString(18),
                            paidAt = rs.getTimestamp(19)?.toInstant()?.atZone(VN_ZONE)?.format(DateTimeFormatter.ISO_OFFSET_DATE_TIME),
                            houseId = rs.getLong(20),
                            houseName = rs.getString(21) ?: ""
                        )
                    )
                }
            }
        }
    }
}

/**
 * Khóa bản ghi trực tiếp trên bảng `invoices` (tương thích PostgreSQL 16 + dùng chung cho Webhook cổng thanh toán).
 */
internal fun findStoredInvoice(c: Connection, invoiceId: Long, forUpdate: Boolean = false): StoredInvoice? {
    val sql = """
        SELECT id, room_id, month_year, room_price,
               old_electric, new_electric, electric_rate,
               old_water, new_water, water_rate,
               service_fee, electric_cost, water_cost,
               electric_tiers, water_tiers, total_amount,
               is_paid, created_at, payment_method, paid_at, status
        FROM invoices
        WHERE id = ?
    """.trimIndent() + if (forUpdate) " FOR UPDATE" else ""

    var roomId = 0L
    var monthYear = ""
    var roomPrice = 0L
    var oldElectric = 0
    var newElectric = 0
    var electricRate = 0L
    var oldWater = 0
    var newWater = 0
    var waterRate = 0L
    var serviceFee = 0L
    var electricCost = 0L
    var waterCost = 0L
    var electricTiers = ""
    var waterTiers = ""
    var totalAmount = 0L
    var status = "PUBLISHED"
    var isPaid = false
    var createdDate = ""
    var paymentMethod: String? = null
    var paidAt: String? = null

    val found = c.prepareStatement(sql).use { ps ->
        ps.setLong(1, invoiceId)
        ps.executeQuery().use { rs ->
            if (!rs.next()) {
                false
            } else {
                roomId = rs.getLong(2)
                monthYear = rs.getString(3)
                roomPrice = rs.getLong(4)
                oldElectric = rs.getInt(5)
                newElectric = rs.getInt(6)
                electricRate = rs.getLong(7)
                oldWater = rs.getInt(8)
                newWater = rs.getInt(9)
                waterRate = rs.getLong(10)
                serviceFee = rs.getLong(11)
                electricCost = rs.getLong(12)
                waterCost = rs.getLong(13)
                electricTiers = rs.getString(14) ?: ""
                waterTiers = rs.getString(15) ?: ""
                totalAmount = rs.getLong(16)
                isPaid = rs.getBoolean(17)
                createdDate = rs.getTimestamp(18)?.toInstant()?.atZone(VN_ZONE)?.format(VN_DATE_FORMAT) ?: ""
                paymentMethod = rs.getString(19)
                paidAt = rs.getTimestamp(20)?.toInstant()?.atZone(VN_ZONE)?.format(DateTimeFormatter.ISO_OFFSET_DATE_TIME)
                status = rs.getString(21) ?: "PUBLISHED"
                true
            }
        }
    }
    if (!found) return null

    var roomName = "Phòng đã xóa"
    var houseId = 0L
    var houseName = ""
    var landlordId = 0L
    c.prepareStatement(
        """
        SELECT r.name, bh.id, bh.name, bh.landlord_id
        FROM rooms r
        JOIN boarding_houses bh ON bh.id = r.house_id
        WHERE r.id = ?
        """.trimIndent()
    ).use { ps ->
        ps.setLong(1, roomId)
        ps.executeQuery().use { rs ->
            if (rs.next()) {
                roomName = rs.getString(1) ?: "Phòng đã xóa"
                houseId = rs.getLong(2)
                houseName = rs.getString(3) ?: ""
                landlordId = rs.getLong(4)
            }
        }
    }

    val tenantName = c.prepareStatement(
        "SELECT full_name FROM tenants WHERE room_id = ? ORDER BY full_name ASC"
    ).use { ps ->
        ps.setLong(1, roomId)
        ps.executeQuery().use { rs ->
            buildList {
                while (rs.next()) add(rs.getString(1))
            }
        }
    }.takeIf { it.isNotEmpty() }?.joinToString(", ") ?: "Khách thuê"

    return StoredInvoice(
        dto = InvoiceDto(
            id = invoiceId,
            roomId = roomId,
            roomName = roomName,
            tenantName = tenantName,
            monthYear = monthYear,
            roomPrice = roomPrice,
            oldElectric = oldElectric,
            newElectric = newElectric,
            electricRate = electricRate,
            oldWater = oldWater,
            newWater = newWater,
            waterRate = waterRate,
            serviceFee = serviceFee,
            electricCost = electricCost,
            waterCost = waterCost,
            totalAmount = totalAmount,
            status = status,
            isPaid = isPaid,
            createdDate = createdDate,
            paymentMethod = paymentMethod,
            paidAt = paidAt,
            houseId = houseId,
            houseName = houseName
        ),
        electricTiers = electricTiers,
        waterTiers = waterTiers,
        landlordId = landlordId
    )
}

internal fun loadStoredInvoice(c: Connection, invoiceId: Long, forUpdate: Boolean = false): StoredInvoice =
    findStoredInvoice(c, invoiceId, forUpdate) ?: throw NotFoundException()

private fun loadOwnedStoredInvoice(
    c: Connection,
    invoiceId: Long,
    landlordId: Long,
    forUpdate: Boolean = false
): StoredInvoice {
    val ownerMatches = c.prepareStatement(
        """
        SELECT 1
        FROM invoices i
        JOIN rooms r ON r.id = i.room_id
        JOIN boarding_houses bh ON bh.id = r.house_id
        WHERE i.id = ? AND bh.landlord_id = ?
        """.trimIndent()
    ).use { ps ->
        ps.setLong(1, invoiceId)
        ps.setLong(2, landlordId)
        ps.executeQuery().use { it.next() }
    }
    if (!ownerMatches) throw NotFoundException()
    return loadStoredInvoice(c, invoiceId, forUpdate)
}

internal fun InvoiceDto.toAuditJson(): String =
    invoiceJson.encodeToString(InvoiceDto.serializer(), this)

private fun publishInvoiceInTx(
    c: Connection,
    invoiceId: Long,
    landlordId: Long,
    landlordUsername: String,
    newElectric: Int,
    newWater: Int,
    ip: String?
): InvoiceDto {
    val before = loadOwnedStoredInvoice(c, invoiceId, landlordId, forUpdate = true)
    if (before.dto.isPaid) {
        throw DomainConflictException(message = "Hóa đơn đã thanh toán, không thể phát hành lại")
    }
    val breakdown = BillingCalculator.calculate(
        oldElectric = before.dto.oldElectric.toLong(),
        newElectric = newElectric.toLong(),
        oldWater = before.dto.oldWater.toLong(),
        newWater = newWater.toLong(),
        roomPrice = before.dto.roomPrice,
        serviceFee = before.dto.serviceFee,
        electricTiers = BillingCalculator.parseTiers(before.electricTiers, before.dto.electricRate),
        waterTiers = BillingCalculator.parseTiers(before.waterTiers, before.dto.waterRate)
    )
    c.prepareStatement(
        """
        UPDATE invoices
        SET new_electric = ?, new_water = ?, electric_cost = ?, water_cost = ?,
            total_amount = ?, status = 'PUBLISHED', updated_at = now()
        WHERE id = ? AND is_paid = FALSE
        """.trimIndent()
    ).use { ps ->
        ps.setInt(1, newElectric)
        ps.setInt(2, newWater)
        ps.setLong(3, breakdown.electricCost)
        ps.setLong(4, breakdown.waterCost)
        ps.setLong(5, breakdown.total)
        ps.setLong(6, invoiceId)
        ps.executeUpdate()
    }
    val after = loadOwnedStoredInvoice(c, invoiceId, landlordId).dto
    AuditLogger.log(
        actorId = landlordId,
        action = "INVOICE_PUBLISH",
        entity = "invoice",
        entityId = invoiceId,
        oldValue = before.dto.toAuditJson(),
        newValue = after.toAuditJson(),
        ip = ip,
        conn = c,
        actorUsername = landlordUsername
    )
    return after
}
