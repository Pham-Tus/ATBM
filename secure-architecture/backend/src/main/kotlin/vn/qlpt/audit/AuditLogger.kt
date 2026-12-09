package vn.qlpt.audit

import vn.qlpt.config.Database
import java.sql.Connection

/**
 * [YC 3] Ghi Audit Log: ai (actor), lúc nào (created_at do DB đặt), làm gì, giá trị cũ / mới (JSON dạng TEXT),
 * lý do, IP. Bảng audit_logs là append-only (trigger trong db/schema.sql chặn UPDATE/DELETE).
 * Ghi trong CÙNG transaction với thay đổi nghiệp vụ (truyền [conn]) để không thể "sửa mà không log".
 *
 * [actorUsername] để null: tự tra theo [actorId]; không có actor thì ghi "SYSTEM".
 */
object AuditLogger {
    fun log(
        actorId: Long?, action: String, entity: String, entityId: Long?,
        oldValue: String? = null, newValue: String? = null, reason: String? = null, ip: String? = null,
        conn: Connection? = null, actorUsername: String? = null
    ) {
        val write: (Connection) -> Unit = { c ->
            val username = actorUsername ?: actorId?.let { lookupUsername(c, it) } ?: "SYSTEM"
            c.prepareStatement(
                """INSERT INTO audit_logs(actor_id, actor_username, action, entity, entity_id, old_value, new_value, reason, ip)
                   VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?)"""
            ).use {
                if (actorId != null) it.setLong(1, actorId) else it.setNull(1, java.sql.Types.BIGINT)
                it.setString(2, username)
                it.setString(3, action)
                it.setString(4, entity)
                if (entityId != null) it.setLong(5, entityId) else it.setNull(5, java.sql.Types.BIGINT)
                it.setString(6, oldValue)
                it.setString(7, newValue)
                it.setString(8, reason)
                it.setString(9, ip)
                it.executeUpdate()
            }
        }
        if (conn != null) write(conn) else Database.tx(write)
    }

    private fun lookupUsername(c: Connection, id: Long): String? =
        c.prepareStatement("SELECT username FROM users WHERE id = ?").use { ps ->
            ps.setLong(1, id)
            ps.executeQuery().use { rs -> if (rs.next()) rs.getString(1) else null }
        }
}
