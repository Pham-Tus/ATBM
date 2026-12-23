package vn.qlpt.invoice

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import vn.qlpt.routes.VN_ZONE
import java.sql.Connection
import java.sql.Types
import java.time.LocalDate
import java.time.format.DateTimeFormatter

/** Hiển thị khi không xác định được khách của một hóa đơn lập trước khi có bảng `invoice_tenants`. */
internal const val UNKNOWN_TENANT_NAME = "Khách thuê cũ"

private val START_DATE_FORMAT: DateTimeFormatter = DateTimeFormatter.ofPattern("d/M/yyyy")

private data class RoomTenant(val id: Long, val name: String, val startDate: String)

private fun activeTenants(c: Connection, roomId: Long): List<RoomTenant> =
    c.prepareStatement(
        "SELECT id, full_name, start_date FROM tenants WHERE room_id = ? AND ended_at IS NULL ORDER BY full_name ASC"
    ).use { ps ->
        ps.setLong(1, roomId)
        ps.executeQuery().use { rs ->
            buildList { while (rs.next()) add(RoomTenant(rs.getLong(1), rs.getString(2), rs.getString(3))) }
        }
    }

private fun insertInvoiceTenant(c: Connection, invoiceId: Long, tenantId: Long?, name: String) {
    c.prepareStatement("INSERT INTO invoice_tenants(invoice_id, tenant_id, tenant_name) VALUES (?, ?, ?)").use { ps ->
        ps.setLong(1, invoiceId)
        if (tenantId != null) ps.setLong(2, tenantId) else ps.setNull(2, Types.BIGINT)
        ps.setString(3, name)
        ps.executeUpdate()
    }
}

/** Gắn hóa đơn mới với các khách đang ở phòng. Trả về `false` nếu phòng không có khách nào. */
internal fun linkInvoiceToActiveTenants(c: Connection, invoiceId: Long, roomId: Long): Boolean {
    val tenants = activeTenants(c, roomId)
    tenants.forEach { insertInvoiceTenant(c, invoiceId, it.id, it.name) }
    return tenants.isNotEmpty()
}

/** Từng khách của hóa đơn, kèm `true` nếu khách đang ở và có tài khoản khớp hồ sơ nên thấy được hóa đơn trong app. */
internal fun invoiceRecipients(c: Connection, invoiceId: Long): List<Pair<String, Boolean>> =
    c.prepareStatement(
        """
        SELECT it.tenant_name, EXISTS (
            SELECT 1 FROM tenants t JOIN users u ON u.room_id = t.room_id AND u.phone_norm = t.phone_norm
            WHERE t.id = it.tenant_id AND t.ended_at IS NULL AND u.is_active = TRUE
        )
        FROM invoice_tenants it WHERE it.invoice_id = ? ORDER BY it.tenant_name ASC
        """.trimIndent()
    ).use { ps ->
        ps.setLong(1, invoiceId)
        ps.executeQuery().use { rs -> buildList { while (rs.next()) add(rs.getString(1) to rs.getBoolean(2)) } }
    }

/** Tên khách đã chụp lại theo từng hóa đơn; [invoiceId] = null để lấy cho toàn bộ hóa đơn. */
internal fun invoiceTenantNames(c: Connection, invoiceId: Long? = null): Map<Long, String> {
    val where = if (invoiceId != null) "WHERE invoice_id = ?" else ""
    return c.prepareStatement("SELECT invoice_id, tenant_name FROM invoice_tenants $where ORDER BY tenant_name ASC").use { ps ->
        if (invoiceId != null) ps.setLong(1, invoiceId)
        ps.executeQuery().use { rs ->
            buildList { while (rs.next()) add(rs.getLong(1) to rs.getString(2)) }
        }
    }.groupBy({ it.first }, { it.second }).mapValues { (_, names) -> names.joinToString(", ") }
}

/**
 * Gắn khách cho các hóa đơn lập trước khi có bảng `invoice_tenants` (idempotent, chạy khi khởi động).
 * Ưu tiên tên khách đã ghi trong nhật ký lúc lập hóa đơn; nếu không có thì chỉ gắn khách đã vào ở
 * không muộn hơn ngày lập. Không chắc chắn thì để [UNKNOWN_TENANT_NAME] và ẩn khỏi cổng cư dân.
 */
internal fun backfillInvoiceTenants(c: Connection) {
    data class Legacy(val id: Long, val roomId: Long, val createdOn: LocalDate)

    val legacy = c.prepareStatement(
        """
        SELECT i.id, i.room_id, i.created_at FROM invoices i
        WHERE NOT EXISTS (SELECT 1 FROM invoice_tenants it WHERE it.invoice_id = i.id)
        """.trimIndent()
    ).use { ps ->
        ps.executeQuery().use { rs ->
            buildList {
                while (rs.next()) {
                    add(Legacy(rs.getLong(1), rs.getLong(2), rs.getTimestamp(3).toInstant().atZone(VN_ZONE).toLocalDate()))
                }
            }
        }
    }
    for (inv in legacy) {
        val loggedName = tenantNameLoggedAtCreation(c, inv.id)
        val linked = activeTenants(c, inv.roomId).filter { t ->
            if (loggedName != null) {
                t.name in loggedName.split(", ")
            } else {
                val start = runCatching { LocalDate.parse(t.startDate.trim(), START_DATE_FORMAT) }.getOrNull()
                start != null && !start.isAfter(inv.createdOn)
            }
        }
        linked.forEach { insertInvoiceTenant(c, inv.id, it.id, it.name) }
        val others = loggedName?.split(", ")?.filter { name -> linked.none { it.name == name } }.orEmpty()
        others.forEach { insertInvoiceTenant(c, inv.id, null, it) }
        if (linked.isEmpty() && others.isEmpty()) insertInvoiceTenant(c, inv.id, null, UNKNOWN_TENANT_NAME)
    }
}

private fun tenantNameLoggedAtCreation(c: Connection, invoiceId: Long): String? =
    c.prepareStatement(
        "SELECT new_value FROM audit_logs WHERE action = 'INVOICE_CREATE' AND entity_id = ? ORDER BY id ASC LIMIT 1"
    ).use { ps ->
        ps.setLong(1, invoiceId)
        ps.executeQuery().use { rs -> if (rs.next()) rs.getString(1) else null }
    }?.let { raw ->
        runCatching { Json.parseToJsonElement(raw).jsonObject["tenantName"]?.jsonPrimitive?.contentOrNull }.getOrNull()
    }?.takeIf { it.isNotBlank() }
