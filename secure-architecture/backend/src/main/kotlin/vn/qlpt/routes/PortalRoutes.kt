package vn.qlpt.routes

import io.ktor.server.application.ApplicationCall
import io.ktor.server.plugins.origin
import io.ktor.server.response.respond
import io.ktor.server.routing.Route
import io.ktor.server.routing.get
import vn.qlpt.config.Database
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
 * [YC 1 - Chống IDOR tuyệt đối] Cổng khách thuê (`/me/portal`):
 * Không bao giờ nhận `roomId` hay `userId` từ client: mọi dữ liệu cá nhân được suy diễn hoàn toàn từ
 * JWT `sub` sau khi đối chiếu lại trạng thái `is_active` / `room_id` / `phone_norm` trong DB.
 * Không lộ danh sách phòng trống của các chủ trọ trên nền tảng khi khách chưa quét mã QR.
 */
fun Route.portalRoutes() {
    get("/me/portal") {
        val principal = Authz.requireActiveUser(call)
        val portal = Database.tx { c ->
            val userDto = UserStore.findById(c, principal.id)!!.toDto()
            val myRoom = principal.roomId?.let { findRoomWithoutTenants(c, it) }
            val myHouse = myRoom?.takeIf { it.houseId > 0L }?.let { findHouseById(c, it.houseId) }
            val myTenantProfile = if (principal.roomId != null) {
                findOwnMaskedTenantProfile(c, principal.roomId, principal.id, principal.phoneNorm)
            } else {
                null
            }
            val myInvoices = if (principal.roomId != null) {
                findPortalInvoices(c, principal.roomId, myTenantProfile?.fullName ?: userDto.fullName)
            } else {
                emptyList()
            }
            val pendingJoinRequest = if (principal.roomId == null) {
                findPendingJoinRequestForTenant(c, principal.id)
            } else {
                null
            }
            val landlordPhone = when {
                myHouse != null && myHouse.contactPhone.isNotBlank() -> myHouse.contactPhone
                myHouse != null -> UserStore.findById(c, myHouse.landlordId)?.phone.orEmpty()
                else -> ""
            }

            TenantPortalDto(
                user = userDto,
                myHouse = myHouse,
                myRoom = myRoom,
                myTenantProfile = myTenantProfile,
                myInvoices = myInvoices,
                pendingJoinRequest = pendingJoinRequest,
                availableRooms = emptyList(),
                landlordPhone = landlordPhone
            )
        }
        call.respond(portal)
    }
}

private fun findRoomWithoutTenants(c: Connection, roomId: Long): RoomDto? =
    c.prepareStatement(
        """
        SELECT r.id, r.name, r.price, r.area, r.status, r.description, bh.id, bh.name
        FROM rooms r
        JOIN boarding_houses bh ON bh.id = r.house_id
        WHERE r.id = ?
        """.trimIndent()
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
                tenantName = null,
                houseId = rs.getLong(7),
                houseName = rs.getString(8) ?: ""
            )
        }
    }

/**
 * Hồ sơ cư dân khớp theo `user_id` đã xác thực qua QR (ưu tiên), hoặc fallback `(room_id, phone_norm)` khi `user_id IS NULL`.
 * CCCD luôn đọc từ cột `id_card_masked`, không bao giờ giải mã bản rõ tại cổng khách thuê.
 */
private fun findOwnMaskedTenantProfile(
    c: Connection,
    roomId: Long,
    userId: Long,
    phoneNorm: String
): TenantDto? =
    c.prepareStatement(
        """
        SELECT t.id, t.full_name, t.phone, t.id_card_masked, t.hometown,
               t.room_id, COALESCE(r.name, ''), t.start_date, t.deposit,
               COALESCE(bh.id, 0), COALESCE(bh.name, ''), t.user_id
        FROM tenants t
        LEFT JOIN rooms r ON r.id = t.room_id
        LEFT JOIN boarding_houses bh ON bh.id = r.house_id
        WHERE t.room_id = ?
          AND (t.user_id = ? OR (t.user_id IS NULL AND ? <> '' AND t.phone_norm = ?))
        ORDER BY CASE WHEN t.user_id = ? THEN 0 ELSE 1 END, t.id ASC
        LIMIT 1
        """.trimIndent()
    ).use { ps ->
        ps.setLong(1, roomId)
        ps.setLong(2, userId)
        ps.setString(3, phoneNorm)
        ps.setString(4, phoneNorm)
        ps.setLong(5, userId)
        ps.executeQuery().use { rs ->
            if (!rs.next()) null
            else {
                val uid = rs.getLong(12).takeUnless { rs.wasNull() }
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
                    houseId = rs.getLong(10),
                    houseName = rs.getString(11) ?: "",
                    userId = uid
                )
            }
        }
    }

private fun findPortalInvoices(c: Connection, roomId: Long, displayTenantName: String): List<InvoiceDto> =
    c.prepareStatement(
        """
        SELECT i.id, i.room_id, COALESCE(r.name, 'Phòng đã xóa'),
               i.month_year, i.room_price, i.old_electric, i.new_electric, i.electric_rate,
               i.old_water, i.new_water, i.water_rate, i.service_fee, i.electric_cost, i.water_cost,
               i.total_amount, i.is_paid, i.created_at, i.payment_method, i.paid_at,
               COALESCE(bh.id, 0), COALESCE(bh.name, ''), i.status
        FROM invoices i
        LEFT JOIN rooms r ON r.id = i.room_id
        LEFT JOIN boarding_houses bh ON bh.id = r.house_id
        WHERE i.room_id = ? AND i.status = 'PUBLISHED'
        ORDER BY i.is_paid ASC, i.id DESC
        """.trimIndent()
    ).use { ps ->
        ps.setLong(1, roomId)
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
