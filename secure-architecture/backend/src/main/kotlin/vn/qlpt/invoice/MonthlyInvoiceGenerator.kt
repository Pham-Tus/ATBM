package vn.qlpt.invoice

import vn.qlpt.audit.AuditLogger
import vn.qlpt.config.Database
import vn.qlpt.model.GenerateDraftInvoicesResponse
import vn.qlpt.model.InvoiceDto
import vn.qlpt.routes.VN_ZONE
import java.sql.Connection
import java.time.ZonedDateTime
import java.time.format.DateTimeFormatter

/**
 * Bộ sinh hóa đơn nháp hàng tháng (`DRAFT`) tự động cho các phòng đang thuê (`status = 1`):
 * - Có thể chạy tự động theo lịch (`billing_day` của từng dãy trọ) hoặc do Chủ trọ kích hoạt thủ công.
 * - Idempotent nhờ ràng buộc `UNIQUE(room_id, month_year)`: phòng đã có hóa đơn kỳ đó sẽ được bỏ qua.
 * - Hóa đơn `DRAFT` khóa sẵn tiền phòng, phí dịch vụ và chỉ số điện/nước cũ từ kỳ gần nhất; ẩn khỏi cổng khách thuê
 *   cho đến khi chủ trọ chốt số và phát hành (`PUBLISHED`).
 */
object MonthlyInvoiceGenerator {

    private val MONTH_YEAR_FMT: DateTimeFormatter = DateTimeFormatter.ofPattern("MM/yyyy")

    fun currentMonthYear(): String = ZonedDateTime.now(VN_ZONE).format(MONTH_YEAR_FMT)

    /** Chạy định kỳ từ background scheduler: chỉ sinh nháp cho các dãy có `auto_generate_invoices = TRUE` và `billing_day <= hôm nay`. */
    fun runScheduledCheck(): Int {
        val now = ZonedDateTime.now(VN_ZONE)
        val today = now.dayOfMonth
        val monthYear = now.format(MONTH_YEAR_FMT)
        return Database.tx { c ->
            val result = generateDraftsInTx(
                c = c,
                monthYear = monthYear,
                landlordId = null,
                houseId = null,
                onlyAutoEnabledUpToDay = today,
                actorId = null,
                actorUsername = "SYSTEM_SCHEDULER",
                ip = "127.0.0.1"
            )
            result.createdCount
        }
    }

    internal fun generateDraftsInTx(
        c: Connection,
        monthYear: String,
        landlordId: Long?,
        houseId: Long?,
        onlyAutoEnabledUpToDay: Int?,
        actorId: Long?,
        actorUsername: String,
        ip: String?
    ): GenerateDraftInvoicesResponse {
        data class TargetRoom(
            val roomId: Long,
            val roomPrice: Long,
            val landlordId: Long,
            val electricRate: Long,
            val waterRate: Long,
            val serviceFee: Long,
            val electricTiers: String,
            val waterTiers: String
        )

        val whereParts = mutableListOf("r.status = 1")
        if (landlordId != null) whereParts += "bh.landlord_id = ?"
        if (houseId != null) whereParts += "bh.id = ?"
        if (onlyAutoEnabledUpToDay != null) {
            whereParts += "bh.auto_generate_invoices = TRUE"
            whereParts += "bh.billing_day <= ?"
        }

        val sql = """
            SELECT r.id, r.price, bh.landlord_id,
                   bh.electric_rate, bh.water_rate, bh.service_fee, bh.electric_tiers, bh.water_tiers
            FROM rooms r
            JOIN boarding_houses bh ON bh.id = r.house_id
            WHERE ${whereParts.joinToString(" AND ")}
            ORDER BY bh.id ASC, r.name ASC
        """.trimIndent()

        val targetRooms = c.prepareStatement(sql).use { ps ->
            var idx = 1
            if (landlordId != null) ps.setLong(idx++, landlordId)
            if (houseId != null) ps.setLong(idx++, houseId)
            if (onlyAutoEnabledUpToDay != null) ps.setInt(idx++, onlyAutoEnabledUpToDay)
            ps.executeQuery().use { rs ->
                buildList {
                    while (rs.next()) {
                        add(
                            TargetRoom(
                                roomId = rs.getLong(1),
                                roomPrice = rs.getLong(2),
                                landlordId = rs.getLong(3),
                                electricRate = rs.getLong(4),
                                waterRate = rs.getLong(5),
                                serviceFee = rs.getLong(6),
                                electricTiers = rs.getString(7) ?: "",
                                waterTiers = rs.getString(8) ?: ""
                            )
                        )
                    }
                }
            }
        }

        var createdCount = 0
        var skippedCount = 0
        val createdDrafts = mutableListOf<InvoiceDto>()

        for (room in targetRooms) {
            val exists = c.prepareStatement(
                "SELECT 1 FROM invoices WHERE room_id = ? AND month_year = ?"
            ).use { ps ->
                ps.setLong(1, room.roomId)
                ps.setString(2, monthYear)
                ps.executeQuery().use { it.next() }
            }
            if (exists) {
                skippedCount++
                continue
            }

            val prev = c.prepareStatement(
                "SELECT new_electric, new_water FROM invoices WHERE room_id = ? ORDER BY id DESC LIMIT 1"
            ).use { ps ->
                ps.setLong(1, room.roomId)
                ps.executeQuery().use { rs ->
                    if (rs.next()) rs.getInt(1) to rs.getInt(2) else 0 to 0
                }
            }
            val oldE = prev.first
            val oldW = prev.second
            val total = Math.addExact(room.roomPrice, room.serviceFee)

            val id = c.prepareStatement(
                """
                INSERT INTO invoices(
                    room_id, month_year, room_price,
                    old_electric, new_electric, electric_rate,
                    old_water, new_water, water_rate,
                    service_fee, electric_cost, water_cost,
                    electric_tiers, water_tiers, total_amount,
                    status, is_paid, created_by
                ) VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, 0, 0, ?, ?, ?, 'DRAFT', FALSE, ?)
                """.trimIndent(),
                arrayOf("id")
            ).use { ps ->
                ps.setLong(1, room.roomId)
                ps.setString(2, monthYear)
                ps.setLong(3, room.roomPrice)
                ps.setInt(4, oldE)
                ps.setInt(5, oldE)
                ps.setLong(6, room.electricRate)
                ps.setInt(7, oldW)
                ps.setInt(8, oldW)
                ps.setLong(9, room.waterRate)
                ps.setLong(10, room.serviceFee)
                ps.setString(11, room.electricTiers)
                ps.setString(12, room.waterTiers)
                ps.setLong(13, total)
                if (actorId != null) ps.setLong(14, actorId) else ps.setLong(14, room.landlordId)
                ps.executeUpdate()
                ps.generatedKeys.use { rs ->
                    check(rs.next()) { "Không lấy được mã hóa đơn nháp vừa tạo" }
                    rs.getLong(1)
                }
            }

            val dto = loadStoredInvoice(c, id).dto
            AuditLogger.log(
                actorId = actorId,
                action = "INVOICE_AUTO_DRAFT",
                entity = "invoice",
                entityId = id,
                newValue = dto.toAuditJson(),
                ip = ip,
                conn = c,
                actorUsername = actorUsername
            )
            createdDrafts += dto
            createdCount++
        }

        return GenerateDraftInvoicesResponse(
            monthYear = monthYear,
            createdCount = createdCount,
            skippedCount = skippedCount,
            drafts = createdDrafts
        )
    }
}
