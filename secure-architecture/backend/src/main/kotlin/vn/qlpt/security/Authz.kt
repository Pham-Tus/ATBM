package vn.qlpt.security

import vn.qlpt.config.Database

class ForbiddenException(message: String = "FORBIDDEN") : RuntimeException(message)
class NotFoundException(message: String = "NOT_FOUND") : RuntimeException(message)

/**
 * [YC 1] Chống IDOR: mọi truy vấn phòng / hợp đồng / hóa đơn đều gọi một trong các hàm dưới đây
 * với user_id lấy từ JWT. Không tồn tại API nào trả dữ liệu chỉ dựa vào id do client gửi.
 *
 * Quy tắc truy cập:
 *  - Chủ trọ (LANDLORD): chỉ truy cập phòng thuộc tòa nhà mình sở hữu (buildings.owner_id).
 *  - Khách thuê (TENANT): chỉ truy cập phòng có HỢP ĐỒNG ĐANG HIỆU LỰC đứng tên mình.
 *
 * Trả 404 (không phải 403) khi không có quyền để kẻ tấn công không dò được id nào tồn tại.
 */
object Authz {

    enum class Access { OWNER, TENANT }

    fun roomAccess(userId: Long, roomId: Long): Access = Database.tx { c ->
        c.prepareStatement(
            """
            SELECT CASE
                     WHEN b.owner_id = ? THEN 'OWNER'
                     WHEN EXISTS (SELECT 1 FROM contracts ct
                                  WHERE ct.room_id = r.id AND ct.tenant_user_id = ?
                                    AND ct.status = 'ACTIVE' AND now() BETWEEN ct.start_date AND COALESCE(ct.end_date, 'infinity'))
                       THEN 'TENANT'
                   END
            FROM rooms r JOIN buildings b ON b.id = r.building_id
            WHERE r.id = ?
            """.trimIndent()
        ).use { ps ->
            ps.setLong(1, userId); ps.setLong(2, userId); ps.setLong(3, roomId)
            ps.executeQuery().use { rs ->
                if (rs.next() && rs.getString(1) != null) Access.valueOf(rs.getString(1)) else throw NotFoundException()
            }
        }
    }

    fun requireRoomOwner(userId: Long, roomId: Long) {
        if (roomAccess(userId, roomId) != Access.OWNER) throw NotFoundException()
    }

    /** Hóa đơn -> phòng -> kiểm tra quyền phòng. */
    fun invoiceAccess(userId: Long, invoiceId: Long): Access {
        val roomId = Database.tx { c ->
            c.prepareStatement("SELECT room_id FROM invoices WHERE id = ?").use { ps ->
                ps.setLong(1, invoiceId)
                ps.executeQuery().use { rs -> if (rs.next()) rs.getLong(1) else throw NotFoundException() }
            }
        }
        return roomAccess(userId, roomId)
    }

    fun requireInvoiceOwner(userId: Long, invoiceId: Long) {
        if (invoiceAccess(userId, invoiceId) != Access.OWNER) throw NotFoundException()
    }
}
