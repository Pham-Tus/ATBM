package vn.qlpt.security

import vn.qlpt.config.PhoneNormalizer
import vn.qlpt.model.UserDto
import java.sql.Connection
import java.sql.ResultSet
import java.time.ZoneId
import java.time.format.DateTimeFormatter

/** Truy vấn người dùng dùng chung cho xác thực, Authz và các route quản trị. */
object UserStore {

    data class Row(
        val id: Long,
        val username: String,
        val passwordHash: String,
        val fullName: String,
        val phone: String,
        val phoneNorm: String,
        val role: String,
        val roomId: Long?,
        val roomName: String?,
        val isActive: Boolean,
        val mustChangePassword: Boolean,
        val createdAt: String
    ) {
        /** DTO trả ra client: không bao giờ chứa password_hash. */
        fun toDto() = UserDto(
            id = id, username = username, fullName = fullName, phone = phone, role = role,
            roomId = roomId, roomName = roomName, isActive = isActive,
            createdAt = createdAt, mustChangePassword = mustChangePassword
        )
    }

    private const val SELECT = """
        SELECT u.id, u.username, u.password_hash, u.full_name, u.phone, u.phone_norm, u.role,
               u.room_id, r.name, u.is_active, u.must_change_password, u.created_at
        FROM users u LEFT JOIN rooms r ON r.id = u.room_id
    """

    private val DATE_FORMAT = DateTimeFormatter.ofPattern("dd/MM/yyyy")
    private val ZONE = ZoneId.of("Asia/Ho_Chi_Minh")

    fun findById(c: Connection, id: Long): Row? =
        c.prepareStatement("$SELECT WHERE u.id = ?").use { ps ->
            ps.setLong(1, id)
            ps.executeQuery().use { rs -> if (rs.next()) rs.toRow() else null }
        }

    fun findAll(c: Connection): List<Row> =
        c.prepareStatement(
            "$SELECT ORDER BY CASE WHEN u.role = 'ADMIN' THEN 0 ELSE 1 END, u.id ASC"
        ).use { ps ->
            ps.executeQuery().use { rs ->
                buildList {
                    while (rs.next()) add(rs.toRow())
                }
            }
        }

    /**
     * Đăng nhập bằng username hoặc SĐT (đã chuẩn hóa). Khớp username được ưu tiên.
     * Chỉ khớp theo `phone_norm` khi [identifier] thực sự có dạng số điện thoại và [phoneNorm] >= 9 chữ số.
     */
    fun findForLogin(c: Connection, identifier: String, phoneNorm: String): Row? {
        val lowered = identifier.trim().lowercase()
        val effectivePhone = if (PhoneNormalizer.isPhoneLike(identifier) && phoneNorm.length >= 9) phoneNorm else ""
        return c.prepareStatement(
            """$SELECT
               WHERE lower(u.username) = ? OR (? <> '' AND u.phone_norm = ?)
               ORDER BY CASE WHEN lower(u.username) = ? THEN 0 ELSE 1 END, u.id
               LIMIT 1"""
        ).use { ps ->
            ps.setString(1, lowered)
            ps.setString(2, effectivePhone)
            ps.setString(3, effectivePhone)
            ps.setString(4, lowered)
            ps.executeQuery().use { rs -> if (rs.next()) rs.toRow() else null }
        }
    }

    fun usernameExists(c: Connection, username: String): Boolean =
        c.prepareStatement("SELECT 1 FROM users WHERE lower(username) = ?").use { ps ->
            ps.setString(1, username.trim().lowercase())
            ps.executeQuery().use { it.next() }
        }

    fun phoneNormExists(c: Connection, phoneNorm: String, excludeUserId: Long? = null): Boolean {
        if (phoneNorm.isEmpty()) return false
        val sql = if (excludeUserId == null) {
            "SELECT 1 FROM users WHERE phone_norm = ?"
        } else {
            "SELECT 1 FROM users WHERE phone_norm = ? AND id <> ?"
        }
        return c.prepareStatement(sql).use { ps ->
            ps.setString(1, phoneNorm)
            if (excludeUserId != null) ps.setLong(2, excludeUserId)
            ps.executeQuery().use { it.next() }
        }
    }

    private fun ResultSet.toRow(): Row {
        val room = getLong(8).takeUnless { wasNull() }
        return Row(
            id = getLong(1), username = getString(2), passwordHash = getString(3), fullName = getString(4),
            phone = getString(5), phoneNorm = getString(6), role = getString(7),
            roomId = room, roomName = getString(9),
            isActive = getBoolean(10), mustChangePassword = getBoolean(11),
            createdAt = getTimestamp(12)?.toInstant()?.atZone(ZONE)?.format(DATE_FORMAT) ?: ""
        )
    }
}
