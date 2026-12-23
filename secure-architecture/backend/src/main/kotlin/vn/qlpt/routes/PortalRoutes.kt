package vn.qlpt.routes

import io.ktor.server.application.ApplicationCall
import io.ktor.server.plugins.origin
import io.ktor.server.response.respond
import io.ktor.server.routing.Route
import io.ktor.server.routing.get
import vn.qlpt.config.Database
import vn.qlpt.invoice.dueDate
import vn.qlpt.invoice.overdueDays
import vn.qlpt.invoice.readBankAccount
import vn.qlpt.invoice.toDisplayDate
import vn.qlpt.invoice.withPayment
import vn.qlpt.model.InvoiceDto
import vn.qlpt.model.RoomDto
import vn.qlpt.model.TenantDto
import vn.qlpt.model.TenantPortalDto
import vn.qlpt.security.Authz
import vn.qlpt.security.DomainValidationException
import vn.qlpt.security.UserStore
import java.sql.Connection
import java.time.ZoneId
import java.time.format.DateTimeFormatter

internal val VN_ZONE: ZoneId = ZoneId.of("Asia/Ho_Chi_Minh")
internal val VN_DATE_FORMAT: DateTimeFormatter = DateTimeFormatter.ofPattern("dd/MM/yyyy")

internal fun ApplicationCall.clientIp(): String = request.origin.remoteHost

internal fun ApplicationCall.requirePathId(param: String = "id"): Long =
    parameters[param]?.toLongOrNull()?.takeIf { it > 0 }
        ?: throw DomainValidationException(message = "Mã định danh không hợp lệ")

/**
 * [YC 1 - Chống IDOR tuyệt đối] Cổng khách thuê & API đọc thông tin chung cho tài khoản đã đăng nhập.
 * Không bao giờ nhận `roomId` hay `userId` từ client: mọi dữ liệu cá nhân được suy diễn hoàn toàn từ
 * JWT `sub` sau khi đã đối chiếu lại trạng thái `is_active` / `room_id` / `phone_norm` trong DB.
 */
fun Route.portalRoutes() {
    get("/me/portal") {
        val principal = Authz.requireActiveUser(call)
        val portal = Database.tx { c ->
            val userDto = UserStore.findById(c, principal.id)!!.toDto()
            val myRoom = principal.roomId?.let { findRoomWithoutTenants(c, it) }
            val myTenantProfile = if (principal.roomId != null && principal.phoneNorm.isNotBlank()) {
                findOwnMaskedTenantProfile(c, principal.roomId, principal.phoneNorm)
            } else {
                null
            }
            val myInvoices = if (principal.roomId != null) {
                findPortalInvoices(c, principal.roomId, myTenantProfile?.id, myTenantProfile?.fullName ?: userDto.fullName)
            } else {
                emptyList()
            }
            val availableRooms = queryAvailableRooms(c)
            val settings = readBillingSettings(c)

            TenantPortalDto(
                user = userDto,
                myRoom = myRoom,
                myTenantProfile = myTenantProfile,
                myInvoices = myInvoices,
                availableRooms = availableRooms,
                landlordPhone = settings.landlordPhone,
                unreadMessages = myTenantProfile?.let { countUnreadFromLandlord(c, it.id) } ?: 0
            )
        }
        call.respond(portal)
    }

    get("/rooms/available") {
        Authz.requireActiveUser(call)
        call.respond(Database.tx { c -> queryAvailableRooms(c) })
    }

    get("/settings/public") {
        Authz.requireActiveUser(call)
        call.respond(Database.tx { c -> readBillingSettings(c) })
    }
}

private fun findRoomWithoutTenants(c: Connection, roomId: Long): RoomDto? =
    c.prepareStatement(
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
                tenantName = null
            )
        }
    }

/**
 * Hồ sơ cư dân chỉ khớp khi trùng ĐỒNG THỜI `room_id` và `phone_norm` của chính tài khoản đăng nhập.
 * CCCD luôn đọc từ cột `id_card_masked`, không bao giờ giải mã bản rõ tại cổng khách thuê.
 */
internal fun findOwnMaskedTenantProfile(c: Connection, roomId: Long, phoneNorm: String): TenantDto? =
    c.prepareStatement(
        """
        SELECT t.id, t.full_name, t.phone, t.id_card_masked, t.hometown,
               t.room_id, COALESCE(r.name, ''), t.start_date, t.deposit, t.payment_due_day
        FROM tenants t
        LEFT JOIN rooms r ON r.id = t.room_id
        WHERE t.room_id = ? AND t.phone_norm = ? AND t.ended_at IS NULL
        ORDER BY t.id ASC
        LIMIT 1
        """.trimIndent()
    ).use { ps ->
        ps.setLong(1, roomId)
        ps.setString(2, phoneNorm)
        ps.executeQuery().use { rs ->
            if (!rs.next()) null
            else TenantDto(
                id = rs.getLong(1),
                fullName = rs.getString(2),
                phone = rs.getString(3),
                idCard = rs.getString(4),
                hometown = rs.getString(5) ?: "",
                roomId = rs.getLong(6),
                roomName = rs.getString(7) ?: "",
                startDate = rs.getString(8) ?: "",
                deposit = rs.getLong(9),
                paymentDueDay = rs.intOrNull(10)
            )
        }
    }

/**
 * Chỉ trả hóa đơn gắn với khách ĐANG ở, nên người thuê mới không thấy hóa đơn của khách trước:
 * - Tài khoản có hồ sơ khách thuê: đúng các hóa đơn của hồ sơ đó.
 * - Tài khoản được gắn phòng nhưng không khớp hồ sơ (VD: người nhà): hóa đơn của khách đang ở phòng này.
 */
private fun findPortalInvoices(c: Connection, roomId: Long, ownTenantId: Long?, displayTenantName: String): List<InvoiceDto> {
    val bank = readBankAccount(c)
    val tenantFilter = if (ownTenantId != null) "t.id = ?" else "t.room_id = ? AND i.room_id = t.room_id"
    return c.prepareStatement(
        """
        SELECT i.id, i.room_id, COALESCE(r.name, 'Phòng đã xóa'),
               i.month_year, i.room_price, i.old_electric, i.new_electric, i.electric_rate,
               i.old_water, i.new_water, i.water_rate, i.service_fee, i.electric_cost, i.water_cost,
               i.total_amount, i.is_paid, i.created_at, i.payment_method, i.paid_at, i.due_date, i.issued_at
        FROM invoices i
        LEFT JOIN rooms r ON r.id = i.room_id
        WHERE EXISTS (
            SELECT 1 FROM invoice_tenants it JOIN tenants t ON t.id = it.tenant_id
            WHERE it.invoice_id = i.id AND t.ended_at IS NULL AND $tenantFilter
        )
        ORDER BY i.is_paid ASC, i.id DESC
        """.trimIndent()
    ).use { ps ->
        ps.setLong(1, ownTenantId ?: roomId)
        ps.executeQuery().use { rs ->
            buildList {
                while (rs.next()) {
                    add(
                        InvoiceDto(
                            id = rs.getLong(1),
                            roomId = rs.getLong(2),
                            roomName = rs.getString(3) ?: "",
                            tenantName = displayTenantName,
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
                        ).let { if (it.issuedAt != null) it.withPayment(bank) else it }
                    )
                }
            }
        }
    }
}

private fun queryAvailableRooms(c: Connection): List<RoomDto> =
    c.prepareStatement(
        "SELECT id, name, price, area, status, description FROM rooms WHERE status = 0 ORDER BY name ASC"
    ).use { ps ->
        ps.executeQuery().use { rs ->
            buildList {
                while (rs.next()) {
                    add(
                        RoomDto(
                            id = rs.getLong(1),
                            name = rs.getString(2),
                            price = rs.getLong(3),
                            area = rs.getDouble(4),
                            status = rs.getInt(5),
                            description = rs.getString(6) ?: "",
                            tenantName = null
                        )
                    )
                }
            }
        }
    }
