package vn.qlpt.invoice

import io.ktor.http.HttpStatusCode
import io.ktor.server.plugins.origin
import io.ktor.server.request.receive
import io.ktor.server.response.respond
import io.ktor.server.routing.Route
import io.ktor.server.routing.get
import io.ktor.server.routing.patch
import io.ktor.server.routing.post
import kotlinx.serialization.Serializable
import vn.qlpt.audit.AuditLogger
import vn.qlpt.auth.currentUserId
import vn.qlpt.config.Database
import vn.qlpt.security.Authz
import vn.qlpt.security.NotFoundException
import java.sql.Connection

// ---------- DTO: client CHỈ gửi chỉ số + khóa ảnh minh chứng. Không có total, rate, status ----------
@Serializable
data class MeterReadingRequest(
    val period: String,                 // "2026-12"
    val newElectric: Long,
    val newWater: Long,
    val electricPhotoKey: String,       // object key do API upload-url cấp (không phải URL public)
    val waterPhotoKey: String
)

@Serializable data class UpdateReadingsRequest(val newElectric: Long, val newWater: Long, val reason: String)
@Serializable data class ManualPaymentRequest(val reason: String)

@Serializable
data class InvoiceDto(
    val id: Long, val roomId: Long, val period: String,
    val oldElectric: Long, val newElectric: Long, val electricCost: Long,
    val oldWater: Long, val newWater: Long, val waterCost: Long,
    val roomPrice: Long, val serviceFee: Long, val total: Long,
    val status: String, val paymentMethod: String?
)

private val PERIOD_REGEX = Regex("^\\d{4}-(0[1-9]|1[0-2])$")

fun Route.invoiceRoutes() {

    /** Danh sách hóa đơn "của tôi": điều kiện lọc lấy từ user_id trong JWT, KHÔNG nhận room_id/user_id từ client. */
    get("/me/invoices") {
        val uid = call.currentUserId()
        val list = Database.tx { c ->
            c.prepareStatement(
                """
                SELECT i.* FROM invoices i
                JOIN rooms r ON r.id = i.room_id JOIN buildings b ON b.id = r.building_id
                WHERE b.owner_id = ?
                   OR EXISTS (SELECT 1 FROM contracts ct WHERE ct.room_id = i.room_id AND ct.tenant_user_id = ?
                              AND ct.status = 'ACTIVE')
                ORDER BY i.period DESC
                """.trimIndent()
            ).use { ps -> ps.setLong(1, uid); ps.setLong(2, uid); ps.executeQuery().use { rs -> generateSequence { if (rs.next()) rs.toInvoiceDto() else null }.toList() } }
        }
        call.respond(list)
    }

    /** Xem 1 hóa đơn: kiểm tra quyền sở hữu/thuê trước khi đọc dữ liệu (chống IDOR). */
    get("/invoices/{id}") {
        val uid = call.currentUserId()
        val id = call.parameters["id"]?.toLongOrNull() ?: throw NotFoundException()
        Authz.invoiceAccess(uid, id) // ném NotFound nếu không phải chủ trọ / người thuê của phòng
        call.respond(Database.tx { c -> loadInvoice(c, id) })
    }

    /** Chủ trọ ghi chỉ số -> server tính tiền và tạo hóa đơn UNPAID. */
    post("/rooms/{roomId}/meter-readings") {
        val uid = call.currentUserId()
        val roomId = call.parameters["roomId"]?.toLongOrNull() ?: throw NotFoundException()
        Authz.requireRoomOwner(uid, roomId)
        val req = call.receive<MeterReadingRequest>()
        require(PERIOD_REGEX.matches(req.period)) { "period phải có dạng yyyy-MM" }
        require(req.electricPhotoKey.startsWith("meter/$roomId/") && req.waterPhotoKey.startsWith("meter/$roomId/")) {
            "Ảnh minh chứng không thuộc phòng này"
        }

        val created = Database.tx { c ->
            val room = c.prepareStatement("SELECT price, building_id FROM rooms WHERE id = ? FOR UPDATE").use { ps ->
                ps.setLong(1, roomId); ps.executeQuery().use { rs -> rs.next(); rs.getLong(1) to rs.getLong(2) }
            }
            // Chỉ số cũ = chỉ số mới của kỳ gần nhất (server tự lấy, client không gửi)
            val (oldE, oldW) = c.prepareStatement(
                "SELECT new_electric, new_water FROM invoices WHERE room_id = ? ORDER BY period DESC LIMIT 1"
            ).use { ps -> ps.setLong(1, roomId); ps.executeQuery().use { rs -> if (rs.next()) rs.getLong(1) to rs.getLong(2) else 0L to 0L } }

            // Đơn giá bậc thang + phí dịch vụ cấu hình theo tòa nhà
            val (eTiers, wTiers, fee) = c.prepareStatement(
                "SELECT electric_tiers, water_tiers, service_fee FROM building_rates WHERE building_id = ?"
            ).use { ps -> ps.setLong(1, room.second); ps.executeQuery().use { rs -> rs.next(); Triple(rs.getString(1), rs.getString(2), rs.getLong(3)) } }

            val b = BillingCalculator.calculate(
                oldE, req.newElectric, oldW, req.newWater, room.first, fee,
                BillingCalculator.parseTiers(eTiers, 0), BillingCalculator.parseTiers(wTiers, 0)
            )
            val id = c.prepareStatement(
                """INSERT INTO invoices(room_id, period, old_electric, new_electric, electric_cost, old_water, new_water, water_cost,
                                        room_price, service_fee, total, electric_tiers, water_tiers, status,
                                        electric_photo_key, water_photo_key, created_by)
                   VALUES (?,?,?,?,?,?,?,?,?,?,?,?,?,'UNPAID',?,?,?) RETURNING id"""
            ).use { ps ->
                listOf<Any>(roomId, req.period, oldE, req.newElectric, b.electricCost, oldW, req.newWater, b.waterCost,
                    room.first, fee, b.total, eTiers, wTiers, req.electricPhotoKey, req.waterPhotoKey, uid)
                    .forEachIndexed { i, v -> ps.setObject(i + 1, v) }
                ps.executeQuery().use { rs -> rs.next(); rs.getLong(1) }
            }
            val dto = loadInvoice(c, id)
            AuditLogger.log(uid, "INVOICE_CREATE", "invoice", id, newValue = dto.toJson(), ip = call.request.origin.remoteHost, conn = c)
            dto
        }
        call.respond(HttpStatusCode.Created, created)
    }

    /** Sửa chỉ số (chỉ hóa đơn UNPAID), bắt buộc lý do, audit giá trị cũ/mới. */
    patch("/invoices/{id}/readings") {
        val uid = call.currentUserId()
        val id = call.parameters["id"]?.toLongOrNull() ?: throw NotFoundException()
        Authz.requireInvoiceOwner(uid, id)
        val req = call.receive<UpdateReadingsRequest>()
        require(req.reason.trim().length >= 5) { "Cần nhập lý do chỉnh sửa" }

        val updated = Database.tx { c ->
            val before = loadInvoice(c, id, forUpdate = true)
            check(before.status == "UNPAID") { "Hóa đơn đã thanh toán là bất biến" }
            val (eTiers, wTiers) = c.prepareStatement("SELECT electric_tiers, water_tiers FROM invoices WHERE id = ?").use { ps ->
                ps.setLong(1, id); ps.executeQuery().use { rs -> rs.next(); rs.getString(1) to rs.getString(2) }
            }
            val b = BillingCalculator.calculate(before.oldElectric, req.newElectric, before.oldWater, req.newWater,
                before.roomPrice, before.serviceFee, BillingCalculator.parseTiers(eTiers, 0), BillingCalculator.parseTiers(wTiers, 0))
            c.prepareStatement(
                "UPDATE invoices SET new_electric=?, new_water=?, electric_cost=?, water_cost=?, total=?, updated_at=now() WHERE id=? AND status='UNPAID'"
            ).use { ps ->
                ps.setLong(1, req.newElectric); ps.setLong(2, req.newWater); ps.setLong(3, b.electricCost)
                ps.setLong(4, b.waterCost); ps.setLong(5, b.total); ps.setLong(6, id); ps.executeUpdate()
            }
            val after = loadInvoice(c, id)
            AuditLogger.log(uid, "INVOICE_UPDATE", "invoice", id, before.toJson(), after.toJson(), req.reason.trim(), call.request.origin.remoteHost, c)
            after
        }
        call.respond(updated)
    }

    /**
     * Xác nhận thủ công (thu tiền mặt). Đây là NGOẠI LỆ có kiểm soát: chỉ chủ trọ của phòng,
     * bắt buộc lý do, ghi audit log. Khách thuê KHÔNG có bất kỳ endpoint nào đổi trạng thái thanh toán;
     * thanh toán online chỉ được ghi nhận qua /payments/webhook có chữ ký HMAC.
     */
    post("/invoices/{id}/manual-payment") {
        val uid = call.currentUserId()
        val id = call.parameters["id"]?.toLongOrNull() ?: throw NotFoundException()
        Authz.requireInvoiceOwner(uid, id)
        val req = call.receive<ManualPaymentRequest>()
        require(req.reason.trim().length >= 5) { "Cần nhập ghi chú xác nhận" }
        val after = Database.tx { c ->
            val before = loadInvoice(c, id, forUpdate = true)
            check(before.status == "UNPAID") { "Hóa đơn không ở trạng thái chưa thanh toán" }
            c.prepareStatement(
                "UPDATE invoices SET status='PAID', payment_method='MANUAL_CASH', paid_at=now(), paid_confirmed_by=? WHERE id=? AND status='UNPAID'"
            ).use { ps -> ps.setLong(1, uid); ps.setLong(2, id); ps.executeUpdate() }
            val after = loadInvoice(c, id)
            AuditLogger.log(uid, "PAYMENT_MANUAL_CONFIRM", "invoice", id, before.toJson(), after.toJson(), req.reason.trim(), call.request.origin.remoteHost, c)
            after
        }
        call.respond(after)
    }
}

internal fun loadInvoice(c: Connection, id: Long, forUpdate: Boolean = false): InvoiceDto =
    c.prepareStatement("SELECT * FROM invoices WHERE id = ?" + if (forUpdate) " FOR UPDATE" else "").use { ps ->
        ps.setLong(1, id)
        ps.executeQuery().use { rs -> if (rs.next()) rs.toInvoiceDto() else throw NotFoundException() }
    }

private fun java.sql.ResultSet.toInvoiceDto() = InvoiceDto(
    id = getLong("id"), roomId = getLong("room_id"), period = getString("period"),
    oldElectric = getLong("old_electric"), newElectric = getLong("new_electric"), electricCost = getLong("electric_cost"),
    oldWater = getLong("old_water"), newWater = getLong("new_water"), waterCost = getLong("water_cost"),
    roomPrice = getLong("room_price"), serviceFee = getLong("service_fee"), total = getLong("total"),
    status = getString("status"), paymentMethod = getString("payment_method")
)

internal fun InvoiceDto.toJson(): String = kotlinx.serialization.json.Json.encodeToString(InvoiceDto.serializer(), this)
