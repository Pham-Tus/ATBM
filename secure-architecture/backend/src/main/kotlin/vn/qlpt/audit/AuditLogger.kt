package vn.qlpt.audit

import vn.qlpt.config.Database
import java.sql.Connection

/**
 * [YC 3] Ghi Audit Log: ai (actor), lúc nào (created_at do DB đặt), làm gì, giá trị cũ / mới (JSONB), lý do, IP.
 * Bảng audit_logs là append-only (trigger trong db/schema.sql chặn UPDATE/DELETE) và user ứng dụng
 * chỉ có quyền INSERT/SELECT. Ghi trong CÙNG transaction với thay đổi nghiệp vụ để không thể "sửa mà không log".
 */
object AuditLogger {
    fun log(
        actorId: Long?, action: String, entity: String, entityId: Long?,
        oldValue: String? = null, newValue: String? = null, reason: String? = null, ip: String? = null,
        conn: Connection? = null
    ) {
        val write: (Connection) -> Unit = { c ->
            c.prepareStatement(
                """INSERT INTO audit_logs(actor_id, action, entity, entity_id, old_value, new_value, reason, ip)
                   VALUES (?, ?, ?, ?, ?::jsonb, ?::jsonb, ?, ?::inet)"""
            ).use {
                if (actorId != null) it.setLong(1, actorId) else it.setNull(1, java.sql.Types.BIGINT)
                it.setString(2, action); it.setString(3, entity)
                if (entityId != null) it.setLong(4, entityId) else it.setNull(4, java.sql.Types.BIGINT)
                it.setString(5, oldValue); it.setString(6, newValue); it.setString(7, reason); it.setString(8, ip)
                it.executeUpdate()
            }
        }
        if (conn != null) write(conn) else Database.tx(write)
    }
}
