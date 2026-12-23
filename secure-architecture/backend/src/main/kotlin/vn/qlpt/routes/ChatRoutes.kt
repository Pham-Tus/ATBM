package vn.qlpt.routes

import io.ktor.http.HttpStatusCode
import io.ktor.server.application.ApplicationCall
import io.ktor.server.request.receive
import io.ktor.server.response.respond
import io.ktor.server.routing.Route
import io.ktor.server.routing.get
import io.ktor.server.routing.post
import io.ktor.server.routing.route
import vn.qlpt.config.Database
import vn.qlpt.model.ChatMessageDto
import vn.qlpt.model.ChatPageDto
import vn.qlpt.model.ChatReadRequest
import vn.qlpt.model.SendChatRequest
import vn.qlpt.security.ActivePrincipal
import vn.qlpt.security.Authz
import vn.qlpt.security.DomainConflictException
import vn.qlpt.security.DomainValidationException
import vn.qlpt.security.FieldEncryptor
import vn.qlpt.security.NotFoundException
import vn.qlpt.security.checkDomain
import vn.qlpt.security.requireDomain
import java.sql.Connection
import java.time.Instant
import java.time.format.DateTimeFormatter

private const val CHAT_PAGE_SIZE = 50
private const val CHAT_MAX_LENGTH = 2000

/**
 * Chat giữa chủ trọ và từng khách thuê. Mỗi hồ sơ khách là một cuộc trò chuyện riêng:
 * - Khách (`/me/chat`): hồ sơ luôn suy ra từ JWT, không nhận mã khách từ client.
 * - Chủ trọ (`/admin/tenants/{id}/chat`): đọc được cả khách đã trả phòng, nhưng chỉ gửi được cho khách đang ở.
 *
 * `GET` nhận `after` (tin mới hơn, dùng khi đang mở chat) hoặc `before` (tin cũ hơn, dùng khi cuộn lên).
 */
fun Route.chatRoutes() {
    route("/me/chat") {
        get {
            val principal = Authz.requireActiveUser(call)
            val (after, before) = call.chatCursor()
            call.respond(Database.tx { c -> readPage(c, ownChatTenantId(c, principal), after, before) })
        }
        post {
            val principal = Authz.requireActiveUser(call)
            val body = validateBody(call.receive<SendChatRequest>())
            val sent = Database.tx { c -> sendMessage(c, ownChatTenantId(c, principal), principal.id, fromLandlord = false, body) }
            call.respond(HttpStatusCode.Created, sent)
        }
        post("/read") {
            val principal = Authz.requireActiveUser(call)
            val upToId = call.receive<ChatReadRequest>().upToId
            Database.tx { c -> markRead(c, ownChatTenantId(c, principal), sentByLandlord = true, upToId) }
            call.respond(HttpStatusCode.NoContent)
        }
    }

    route("/admin/tenants/{id}/chat") {
        get {
            Authz.requireAdmin(call)
            val tenantId = call.requirePathId()
            val (after, before) = call.chatCursor()
            call.respond(Database.tx { c -> readPage(c, tenantId, after, before) })
        }
        post {
            val admin = Authz.requireAdmin(call)
            val tenantId = call.requirePathId()
            val body = validateBody(call.receive<SendChatRequest>())
            val sent = Database.tx { c -> sendMessage(c, tenantId, admin.id, fromLandlord = true, body) }
            call.respond(HttpStatusCode.Created, sent)
        }
        post("/read") {
            Authz.requireAdmin(call)
            val tenantId = call.requirePathId()
            val upToId = call.receive<ChatReadRequest>().upToId
            Database.tx { c -> markRead(c, tenantId, sentByLandlord = false, upToId) }
            call.respond(HttpStatusCode.NoContent)
        }
    }
}

private fun ApplicationCall.chatCursor(): Pair<Long?, Long?> {
    fun read(name: String): Long? = request.queryParameters[name]?.let {
        it.toLongOrNull()?.takeIf { id -> id >= 0 } ?: throw DomainValidationException(message = "Mã tin nhắn không hợp lệ")
    }
    return read("after") to read("before")
}

private fun validateBody(req: SendChatRequest): String {
    val body = req.body.trim()
    requireDomain(body.isNotEmpty()) { "Vui lòng nhập nội dung tin nhắn" }
    requireDomain(body.length <= CHAT_MAX_LENGTH) { "Tin nhắn tối đa $CHAT_MAX_LENGTH ký tự" }
    return body
}

/** Khách chỉ chat được khi tài khoản khớp hồ sơ ĐANG ở (cùng phòng và cùng SĐT), giống quy tắc của cổng khách thuê. */
private fun ownChatTenantId(c: Connection, principal: ActivePrincipal): Long =
    principal.roomId
        ?.takeIf { principal.phoneNorm.isNotBlank() }
        ?.let { findOwnMaskedTenantProfile(c, it, principal.phoneNorm)?.id }
        ?: throw DomainConflictException(
            code = "TENANT_PROFILE_REQUIRED",
            message = "Tài khoản chưa khớp với hồ sơ khách thuê nào đang ở. Hãy nhờ chủ trọ kiểm tra số điện thoại và phòng."
        )

private fun readPage(c: Connection, tenantId: Long, after: Long?, before: Long?): ChatPageDto {
    val (active, hasAccount) = c.prepareStatement(
        """
        SELECT t.ended_at IS NULL,
               EXISTS (SELECT 1 FROM users u WHERE u.room_id = t.room_id AND u.phone_norm = t.phone_norm AND u.is_active = TRUE)
        FROM tenants t WHERE t.id = ?
        """.trimIndent()
    ).use { ps ->
        ps.setLong(1, tenantId)
        ps.executeQuery().use { rs ->
            if (!rs.next()) throw NotFoundException()
            rs.getBoolean(1) to rs.getBoolean(2)
        }
    }

    val filter = when {
        after != null -> "AND id > ? ORDER BY id ASC"
        before != null -> "AND id < ? ORDER BY id DESC"
        else -> "ORDER BY id DESC"
    }
    val messages = c.prepareStatement(
        "SELECT id, from_landlord, body_enc, created_at FROM chat_messages WHERE tenant_id = ? $filter LIMIT $CHAT_PAGE_SIZE"
    ).use { ps ->
        ps.setLong(1, tenantId)
        (after ?: before)?.let { ps.setLong(2, it) }
        ps.executeQuery().use { rs ->
            buildList {
                while (rs.next()) {
                    add(
                        ChatMessageDto(
                            id = rs.getLong(1),
                            fromLandlord = rs.getBoolean(2),
                            body = FieldEncryptor.decrypt(rs.getString(3), FieldEncryptor.chatBodyAad(tenantId)),
                            sentAt = rs.getTimestamp(4).toInstant().toChatTime()
                        )
                    )
                }
            }
        }
    }
    return ChatPageDto(messages.sortedBy { it.id }, canSend = active, tenantHasAccount = hasAccount)
}

private fun sendMessage(c: Connection, tenantId: Long, senderId: Long, fromLandlord: Boolean, body: String): ChatMessageDto {
    // Khóa hồ sơ khách để tin nhắn của một cuộc trò chuyện được ghi theo đúng thứ tự id: client tải tin mới bằng
    // `after=<id cuối>` nên tin có id nhỏ mà ghi xong muộn hơn sẽ bị bỏ sót. Khóa này cũng chặn gửi lúc đang trả phòng.
    val active = c.prepareStatement("SELECT ended_at FROM tenants WHERE id = ? FOR UPDATE").use { ps ->
        ps.setLong(1, tenantId)
        ps.executeQuery().use { rs ->
            if (!rs.next()) throw NotFoundException()
            rs.getTimestamp(1) == null
        }
    }
    checkDomain(active) { "Khách đã trả phòng, không thể gửi thêm tin nhắn" }

    val now = Instant.now()
    val id = c.prepareStatement(
        "INSERT INTO chat_messages(tenant_id, sender_id, from_landlord, body_enc, created_at) VALUES (?, ?, ?, ?, ?)",
        arrayOf("id")
    ).use { ps ->
        ps.setLong(1, tenantId)
        ps.setLong(2, senderId)
        ps.setBoolean(3, fromLandlord)
        ps.setString(4, FieldEncryptor.encrypt(body, FieldEncryptor.chatBodyAad(tenantId)))
        ps.setTimestamp(5, java.sql.Timestamp.from(now))
        ps.executeUpdate()
        ps.generatedKeys.use { rs ->
            check(rs.next()) { "Không lấy được mã tin nhắn vừa gửi" }
            rs.getLong(1)
        }
    }
    return ChatMessageDto(id, fromLandlord, body, now.toChatTime())
}

private fun Instant.toChatTime(): String =
    atZone(VN_ZONE).truncatedTo(java.time.temporal.ChronoUnit.SECONDS).format(DateTimeFormatter.ISO_OFFSET_DATE_TIME)

private fun markRead(c: Connection, tenantId: Long, sentByLandlord: Boolean, upToId: Long) {
    c.prepareStatement(
        "UPDATE chat_messages SET read_at = now() WHERE tenant_id = ? AND from_landlord = ? AND id <= ? AND read_at IS NULL"
    ).use { ps ->
        ps.setLong(1, tenantId)
        ps.setBoolean(2, sentByLandlord)
        ps.setLong(3, upToId)
        ps.executeUpdate()
    }
}

internal fun countUnreadFromLandlord(c: Connection, tenantId: Long): Int =
    c.prepareStatement(
        "SELECT COUNT(*) FROM chat_messages WHERE tenant_id = ? AND from_landlord = TRUE AND read_at IS NULL"
    ).use { ps ->
        ps.setLong(1, tenantId)
        ps.executeQuery().use { rs -> rs.next(); rs.getInt(1) }
    }

/** Số tin nhắn chủ trọ chưa đọc theo từng khách. */
internal fun unreadFromTenants(c: Connection): Map<Long, Int> =
    c.prepareStatement(
        "SELECT tenant_id, COUNT(*) FROM chat_messages WHERE from_landlord = FALSE AND read_at IS NULL GROUP BY tenant_id"
    ).use { ps ->
        ps.executeQuery().use { rs -> buildMap { while (rs.next()) put(rs.getLong(1), rs.getInt(2)) } }
    }
