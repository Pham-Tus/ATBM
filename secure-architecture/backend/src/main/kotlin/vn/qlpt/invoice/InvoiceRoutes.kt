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
import vn.qlpt.model.CreateInvoiceRequest
import vn.qlpt.model.InvoiceDto
import vn.qlpt.model.InvoicePreviewDto
import vn.qlpt.model.InvoicePreviewRequest
import vn.qlpt.model.IssueInvoiceResponse
import vn.qlpt.model.ReasonRequest
import vn.qlpt.model.UpdateReadingsRequest
import vn.qlpt.routes.VN_DATE_FORMAT
import vn.qlpt.routes.VN_ZONE
import vn.qlpt.routes.clientIp
import vn.qlpt.routes.readBillingSettings
import vn.qlpt.routes.requirePathId
import vn.qlpt.security.Authz
import vn.qlpt.security.DomainConflictException
import vn.qlpt.security.DomainValidationException
import vn.qlpt.security.NotFoundException
import vn.qlpt.security.checkDomain
import vn.qlpt.security.requireDomain
import java.sql.Connection
import java.sql.Types
import java.time.LocalDate
import java.time.format.DateTimeFormatter

private val MONTH_YEAR_REGEX = Regex("^(0[1-9]|1[0-2])/\\d{4}$")
private val invoiceJson = Json {
    ignoreUnknownKeys = true
    encodeDefaults = true
}

internal data class StoredInvoice(
    val dto: InvoiceDto,
    val electricTiers: String,
    val waterTiers: String
)

/**
 * [YC 3] API Quản trị Hóa đơn (`/admin/invoices` — bắt buộc `ADMIN`):
 * - Client chỉ gửi phòng, kỳ và chỉ số mới (cùng chỉ số đầu kỳ nếu phòng chưa từng có hóa đơn).
 * - Server tự lấy giá phòng, đơn giá / bậc thang từ `settings`, chỉ số kỳ gần nhất và tính tổng tiền
 *   bằng [BillingCalculator]; mọi giá trị tiền/trạng thái client tự gửi thêm đều bị bỏ qua.
 * - Hóa đơn đã thanh toán không được sửa/xóa; thanh toán từ `GATEWAY_WEBHOOK` tuyệt đối không thể hủy.
 */
fun Route.invoiceRoutes() {
    route("/admin/invoices") {
        get {
            Authz.requireAdmin(call)
            val list = Database.tx { c -> listAllInvoices(c) }
            call.respond(list)
        }

        post("/preview") {
            Authz.requireAdmin(call)
            val req = call.receive<InvoicePreviewRequest>()
            val preview = Database.tx { c ->
                val roomPrice = findRoomPrice(c, req.roomId) ?: throw NotFoundException()
                val prev = findPreviousReadings(c, req.roomId)
                val hasPrevious = prev != null
                val oldE = prev?.first ?: (req.initialOldElectric ?: 0)
                val oldW = prev?.second ?: (req.initialOldWater ?: 0)
                val settings = readBillingSettings(c)

                val breakdown = BillingCalculator.calculate(
                    oldElectric = oldE.toLong(),
                    newElectric = req.newElectric.toLong(),
                    oldWater = oldW.toLong(),
                    newWater = req.newWater.toLong(),
                    roomPrice = roomPrice,
                    serviceFee = settings.serviceFee,
                    electricTiers = BillingCalculator.parseTiers(settings.electricTiers, settings.electricRate),
                    waterTiers = BillingCalculator.parseTiers(settings.waterTiers, settings.waterRate)
                )

                InvoicePreviewDto(
                    roomId = req.roomId,
                    roomPrice = roomPrice,
                    oldElectric = oldE,
                    newElectric = req.newElectric,
                    electricUsage = breakdown.electricUsage.toInt(),
                    electricRate = settings.electricRate,
                    electricCost = breakdown.electricCost,
                    oldWater = oldW,
                    newWater = req.newWater,
                    waterUsage = breakdown.waterUsage.toInt(),
                    waterRate = settings.waterRate,
                    waterCost = breakdown.waterCost,
                    serviceFee = settings.serviceFee,
                    totalAmount = breakdown.total,
                    hasPreviousInvoice = hasPrevious,
                    dueDate = roomDueDate(c, req.roomId)?.toDisplayDate()
                )
            }
            call.respond(preview)
        }

        post {
            val admin = Authz.requireAdmin(call)
            val req = call.receive<CreateInvoiceRequest>()
            val monthYear = req.monthYear.trim()
            requireDomain(MONTH_YEAR_REGEX.matches(monthYear)) { "Kỳ hóa đơn phải có dạng MM/yyyy" }

            val created = Database.tx { c ->
                val roomPrice = findRoomPrice(c, req.roomId, forUpdate = true) ?: throw NotFoundException()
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
                val settings = readBillingSettings(c)

                val breakdown = BillingCalculator.calculate(
                    oldElectric = oldE.toLong(),
                    newElectric = req.newElectric.toLong(),
                    oldWater = oldW.toLong(),
                    newWater = req.newWater.toLong(),
                    roomPrice = roomPrice,
                    serviceFee = settings.serviceFee,
                    electricTiers = BillingCalculator.parseTiers(settings.electricTiers, settings.electricRate),
                    waterTiers = BillingCalculator.parseTiers(settings.waterTiers, settings.waterRate)
                )

                val id = c.prepareStatement(
                    """
                    INSERT INTO invoices(
                        room_id, month_year, room_price,
                        old_electric, new_electric, electric_rate,
                        old_water, new_water, water_rate,
                        service_fee, electric_cost, water_cost,
                        electric_tiers, water_tiers, total_amount,
                        is_paid, created_by, due_date
                    ) VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, FALSE, ?, ?)
                    """.trimIndent(),
                    arrayOf("id")
                ).use { ps ->
                    ps.setLong(1, req.roomId)
                    ps.setString(2, monthYear)
                    ps.setLong(3, roomPrice)
                    ps.setInt(4, oldE)
                    ps.setInt(5, req.newElectric)
                    ps.setLong(6, settings.electricRate)
                    ps.setInt(7, oldW)
                    ps.setInt(8, req.newWater)
                    ps.setLong(9, settings.waterRate)
                    ps.setLong(10, settings.serviceFee)
                    ps.setLong(11, breakdown.electricCost)
                    ps.setLong(12, breakdown.waterCost)
                    ps.setString(13, settings.electricTiers)
                    ps.setString(14, settings.waterTiers)
                    ps.setLong(15, breakdown.total)
                    ps.setLong(16, admin.id)
                    ps.setObject(17, roomDueDate(c, req.roomId), Types.DATE)
                    ps.executeUpdate()
                    ps.generatedKeys.use { rs ->
                        check(rs.next()) { "Không lấy được mã hóa đơn vừa tạo" }
                        rs.getLong(1)
                    }
                }

                if (!linkInvoiceToActiveTenants(c, id, req.roomId)) {
                    throw DomainConflictException(message = "Phòng chưa có khách thuê, hãy thêm khách trước khi lập hóa đơn")
                }

                val dto = loadStoredInvoice(c, id).dto
                AuditLogger.log(
                    actorId = admin.id,
                    action = "INVOICE_CREATE",
                    entity = "invoice",
                    entityId = id,
                    newValue = dto.toAuditJson(),
                    ip = call.clientIp(),
                    conn = c,
                    actorUsername = admin.username
                )
                dto
            }
            call.respond(HttpStatusCode.Created, created)
        }

        patch("/{id}/readings") {
            val admin = Authz.requireAdmin(call)
            val invoiceId = call.requirePathId()
            val req = call.receive<UpdateReadingsRequest>()
            val reason = req.reason.trim()
            requireDomain(reason.length >= 5) { "Vui lòng nhập lý do chỉnh sửa (tối thiểu 5 ký tự)" }

            val updated = Database.tx { c ->
                val before = loadStoredInvoice(c, invoiceId, forUpdate = true)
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
                        total_amount = ?, updated_at = now(), issued_at = NULL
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

                val after = loadStoredInvoice(c, invoiceId).dto
                AuditLogger.log(
                    actorId = admin.id,
                    action = "INVOICE_UPDATE",
                    entity = "invoice",
                    entityId = invoiceId,
                    oldValue = before.dto.toAuditJson(),
                    newValue = after.toAuditJson(),
                    reason = reason,
                    ip = call.clientIp(),
                    conn = c,
                    actorUsername = admin.username
                )
                after
            }
            call.respond(updated)
        }

        // Xuất hóa đơn cho khách (gọi lại để gửi lại). App của khách thấy `issuedAt` mới thì hiện thông báo.
        post("/{id}/issue") {
            val admin = Authz.requireAdmin(call)
            val invoiceId = call.requirePathId()

            val response = Database.tx { c ->
                val before = loadStoredInvoice(c, invoiceId, forUpdate = true).dto
                checkDomain(!before.isPaid) { "Hóa đơn đã thanh toán, không cần gửi cho khách nữa" }
                val bank = readBankAccount(c) ?: throw DomainConflictException(
                    code = "BANK_ACCOUNT_REQUIRED",
                    message = "Hãy nhập tài khoản ngân hàng nhận tiền trước khi xuất hóa đơn"
                )
                c.prepareStatement("UPDATE invoices SET issued_at = now() WHERE id = ?").use { ps ->
                    ps.setLong(1, invoiceId)
                    ps.executeUpdate()
                }

                val after = loadStoredInvoice(c, invoiceId).dto
                AuditLogger.log(
                    actorId = admin.id,
                    action = "INVOICE_ISSUE",
                    entity = "invoice",
                    entityId = invoiceId,
                    newValue = after.toAuditJson(),
                    ip = call.clientIp(),
                    conn = c,
                    actorUsername = admin.username
                )
                val (notified, notNotified) = invoiceRecipients(c, invoiceId).partition { it.second }
                IssueInvoiceResponse(after.withPayment(bank), notified.map { it.first }, notNotified.map { it.first })
            }
            call.respond(response)
        }

        post("/{id}/manual-payment") {
            val admin = Authz.requireAdmin(call)
            val invoiceId = call.requirePathId()
            val req = call.receive<ReasonRequest>()
            val reason = req.reason.trim()
            requireDomain(reason.length >= 5) { "Vui lòng nhập ghi chú xác nhận (tối thiểu 5 ký tự)" }

            val after = Database.tx { c ->
                val before = loadStoredInvoice(c, invoiceId, forUpdate = true)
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
                    ps.setLong(1, admin.id)
                    ps.setLong(2, invoiceId)
                    ps.executeUpdate()
                }
                if (updatedRows != 1) {
                    throw DomainConflictException(message = "Hóa đơn đã được thanh toán")
                }

                val updated = loadStoredInvoice(c, invoiceId).dto
                AuditLogger.log(
                    actorId = admin.id,
                    action = "PAYMENT_MANUAL_CONFIRM",
                    entity = "invoice",
                    entityId = invoiceId,
                    oldValue = before.dto.toAuditJson(),
                    newValue = updated.toAuditJson(),
                    reason = reason,
                    ip = call.clientIp(),
                    conn = c,
                    actorUsername = admin.username
                )
                updated
            }
            call.respond(after)
        }

        post("/{id}/revert-manual-payment") {
            val admin = Authz.requireAdmin(call)
            val invoiceId = call.requirePathId()
            val req = call.receive<ReasonRequest>()
            val reason = req.reason.trim()
            requireDomain(reason.length >= 5) { "Vui lòng nhập lý do hủy xác nhận (tối thiểu 5 ký tự)" }

            val after = Database.tx { c ->
                val before = loadStoredInvoice(c, invoiceId, forUpdate = true)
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

                val updated = loadStoredInvoice(c, invoiceId).dto
                AuditLogger.log(
                    actorId = admin.id,
                    action = "PAYMENT_MANUAL_REVERT",
                    entity = "invoice",
                    entityId = invoiceId,
                    oldValue = before.dto.toAuditJson(),
                    newValue = updated.toAuditJson(),
                    reason = reason,
                    ip = call.clientIp(),
                    conn = c,
                    actorUsername = admin.username
                )
                updated
            }
            call.respond(after)
        }

        delete("/{id}") {
            val admin = Authz.requireAdmin(call)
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
                val before = loadStoredInvoice(c, invoiceId, forUpdate = true)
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
                    actorId = admin.id,
                    action = "INVOICE_DELETE",
                    entity = "invoice",
                    entityId = invoiceId,
                    oldValue = before.dto.toAuditJson(),
                    reason = reason,
                    ip = call.clientIp(),
                    conn = c,
                    actorUsername = admin.username
                )
            }
            call.respond(HttpStatusCode.NoContent)
        }
    }
}

private fun findRoomPrice(c: Connection, roomId: Long, forUpdate: Boolean = false): Long? {
    val sql = "SELECT price FROM rooms WHERE id = ?" + if (forUpdate) " FOR UPDATE" else ""
    return c.prepareStatement(sql).use { ps ->
        ps.setLong(1, roomId)
        ps.executeQuery().use { rs -> if (rs.next()) rs.getLong(1) else null }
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

private fun listAllInvoices(c: Connection): List<InvoiceDto> {
    val tenantNames = invoiceTenantNames(c)
    val bank = readBankAccount(c)

    return c.prepareStatement(
        """
        SELECT i.id, i.room_id, COALESCE(r.name, 'Phòng đã xóa'),
               i.month_year, i.room_price, i.old_electric, i.new_electric, i.electric_rate,
               i.old_water, i.new_water, i.water_rate, i.service_fee, i.electric_cost, i.water_cost,
               i.total_amount, i.is_paid, i.created_at, i.payment_method, i.paid_at, i.due_date, i.issued_at
        FROM invoices i
        LEFT JOIN rooms r ON r.id = i.room_id
        ORDER BY i.is_paid ASC, i.id DESC
        """.trimIndent()
    ).use { ps ->
        ps.executeQuery().use { rs ->
            buildList {
                while (rs.next()) {
                    val roomId = rs.getLong(2)
                    val tenantName = tenantNames[rs.getLong(1)] ?: UNKNOWN_TENANT_NAME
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
                            isPaid = rs.getBoolean(16),
                            createdDate = rs.getTimestamp(17)?.toInstant()?.atZone(VN_ZONE)?.format(VN_DATE_FORMAT) ?: "",
                            paymentMethod = rs.getString(18),
                            paidAt = rs.getTimestamp(19)?.toInstant()?.atZone(VN_ZONE)?.format(DateTimeFormatter.ISO_OFFSET_DATE_TIME),
                            dueDate = rs.dueDate(20)?.toDisplayDate(),
                            overdueDays = overdueDays(rs.dueDate(20), rs.getBoolean(16)),
                            issuedAt = rs.getTimestamp(21)?.toInstant()?.atZone(VN_ZONE)?.format(DateTimeFormatter.ISO_OFFSET_DATE_TIME)
                        ).withPayment(bank)
                    )
                }
            }
        }
    }
}

/**
 * Khóa bản ghi trực tiếp trên bảng `invoices` (không ghép `LEFT JOIN` với `FOR UPDATE` để tương thích PostgreSQL 16).
 */
internal fun findStoredInvoice(c: Connection, invoiceId: Long, forUpdate: Boolean = false): StoredInvoice? {
    val sql = """
        SELECT id, room_id, month_year, room_price,
               old_electric, new_electric, electric_rate,
               old_water, new_water, water_rate,
               service_fee, electric_cost, water_cost,
               electric_tiers, water_tiers, total_amount,
               is_paid, created_at, payment_method, paid_at, due_date, issued_at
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
    var isPaid = false
    var createdDate = ""
    var paymentMethod: String? = null
    var paidAt: String? = null
    var dueDate: LocalDate? = null
    var issuedAt: String? = null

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
                dueDate = rs.dueDate(21)
                issuedAt = rs.getTimestamp(22)?.toInstant()?.atZone(VN_ZONE)?.format(DateTimeFormatter.ISO_OFFSET_DATE_TIME)
                true
            }
        }
    }
    if (!found) return null

    val roomName = c.prepareStatement("SELECT name FROM rooms WHERE id = ?").use { ps ->
        ps.setLong(1, roomId)
        ps.executeQuery().use { rs -> if (rs.next()) rs.getString(1) else "Phòng đã xóa" }
    }
    val tenantName = invoiceTenantNames(c, invoiceId)[invoiceId] ?: UNKNOWN_TENANT_NAME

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
            isPaid = isPaid,
            createdDate = createdDate,
            paymentMethod = paymentMethod,
            paidAt = paidAt,
            dueDate = dueDate?.toDisplayDate(),
            overdueDays = overdueDays(dueDate, isPaid),
            issuedAt = issuedAt
        ),
        electricTiers = electricTiers,
        waterTiers = waterTiers
    )
}

internal fun loadStoredInvoice(c: Connection, invoiceId: Long, forUpdate: Boolean = false): StoredInvoice =
    findStoredInvoice(c, invoiceId, forUpdate) ?: throw NotFoundException()

internal fun InvoiceDto.toAuditJson(): String =
    invoiceJson.encodeToString(InvoiceDto.serializer(), this)
