package vn.qlpt.routes

import io.ktor.http.HttpStatusCode
import io.ktor.server.request.receive
import io.ktor.server.response.respond
import io.ktor.server.routing.Route
import io.ktor.server.routing.get
import io.ktor.server.routing.post
import io.ktor.server.routing.route
import vn.qlpt.config.Database
import vn.qlpt.model.ChatMessageDto
import vn.qlpt.model.ChatThreadDto
import vn.qlpt.model.CreateChatThreadRequest
import vn.qlpt.model.SendChatMessageRequest
import vn.qlpt.security.Authz
import vn.qlpt.security.DomainValidationException
import vn.qlpt.security.NotFoundException
import vn.qlpt.security.requireDomain
import java.sql.Connection
import java.time.format.DateTimeFormatter

private val ALLOWED_MESSAGE_TYPES = setOf("TEXT", "INVOICE_REMINDER", "ISSUE_REPORT")
private val CHAT_TIME_FORMAT: DateTimeFormatter = DateTimeFormatter.ofPattern("HH:mm dd/MM")

/**
 * API Chatbox Chủ trọ – Khách thuê (`/chat/threads`):
 * - Chỉ cho phép `LANDLORD` và `TENANT` (chặn `ADMIN`).
 * - Mọi truy vấn đều đối chiếu `landlord_id = principal.id` hoặc `tenant_user_id = principal.id` (chống IDOR).
 */
fun Route.chatRoutes() {
    route("/chat/threads") {
        get {
            val principal = Authz.requireActiveUser(call)
            if (principal.role !in setOf("LANDLORD", "TENANT")) throw NotFoundException()
            val threads = Database.tx { c -> listThreadsForUser(c, principal.id, principal.role) }
            call.respond(threads)
        }

        post {
            val principal = Authz.requireActiveUser(call)
            if (principal.role !in setOf("LANDLORD", "TENANT")) throw NotFoundException()
            val req = call.receive<CreateChatThreadRequest>()

            val thread = Database.tx { c ->
                val (roomId, houseId, landlordId, tenantUserId) = when (principal.role) {
                    "TENANT" -> {
                        val targetRoomId = principal.roomId ?: findPendingJoinRoomId(c, principal.id)
                            ?: throw DomainValidationException(message = "Bạn chưa liên kết phòng thuê nào để nhắn tin")
                        val info = findRoomHouseLandlord(c, targetRoomId) ?: throw NotFoundException()
                        Quad(targetRoomId, info.first, info.second, principal.id)
                    }
                    "LANDLORD" -> {
                        val rId = req.roomId?.takeIf { it > 0 }
                            ?: throw DomainValidationException(message = "Vui lòng chọn phòng")
                        val tUid = req.tenantUserId?.takeIf { it > 0 }
                            ?: throw DomainValidationException(message = "Vui lòng chọn khách thuê")
                        val owned = requireOwnedRoom(c, rId, principal.id)
                        val validTenant = isTenantLinkedToRoom(c, rId, tUid)
                        requireDomain(validTenant) { "Khách thuê không thuộc phòng này" }
                        Quad(rId, owned.house.id, principal.id, tUid)
                    }
                    else -> throw NotFoundException()
                }

                val threadId = findOrCreateThread(c, houseId, roomId, landlordId, tenantUserId)
                loadThreadDto(c, threadId, principal.id) ?: throw NotFoundException()
            }
            call.respond(thread)
        }

        get("/{id}/messages") {
            val principal = Authz.requireActiveUser(call)
            if (principal.role !in setOf("LANDLORD", "TENANT")) throw NotFoundException()
            val threadId = call.requirePathId()
            val afterId = call.request.queryParameters["afterId"]?.toLongOrNull()?.coerceAtLeast(0L) ?: 0L

            val messages = Database.tx { c ->
                requireThreadParticipant(c, threadId, principal.id)
                listMessages(c, threadId, afterId)
            }
            call.respond(messages)
        }

        post("/{id}/messages") {
            val principal = Authz.requireActiveUser(call)
            if (principal.role !in setOf("LANDLORD", "TENANT")) throw NotFoundException()
            val threadId = call.requirePathId()
            val req = call.receive<SendChatMessageRequest>()
            val content = req.content.trim()
            val msgType = req.messageType.trim().uppercase().ifBlank { "TEXT" }
            requireDomain(content.isNotEmpty() && content.length <= 1000) {
                "Nội dung tin nhắn phải từ 1 đến 1000 ký tự"
            }
            requireDomain(msgType in ALLOWED_MESSAGE_TYPES) { "Loại tin nhắn không hợp lệ" }

            val created = Database.tx { c ->
                requireThreadParticipant(c, threadId, principal.id)
                val msgId = c.prepareStatement(
                    """
                    INSERT INTO chat_messages(thread_id, sender_id, sender_role, message_type, content, is_read)
                    VALUES (?, ?, ?, ?, ?, FALSE)
                    """.trimIndent(),
                    arrayOf("id")
                ).use { ps ->
                    ps.setLong(1, threadId)
                    ps.setLong(2, principal.id)
                    ps.setString(3, principal.role)
                    ps.setString(4, msgType)
                    ps.setString(5, content)
                    ps.executeUpdate()
                    ps.generatedKeys.use { rs ->
                        check(rs.next()) { "Không lấy được mã tin nhắn" }
                        rs.getLong(1)
                    }
                }
                c.prepareStatement("UPDATE chat_threads SET updated_at = now() WHERE id = ?").use { ps ->
                    ps.setLong(1, threadId)
                    ps.executeUpdate()
                }
                loadMessageDto(c, msgId) ?: throw NotFoundException()
            }
            call.respond(HttpStatusCode.Created, created)
        }

        post("/{id}/read") {
            val principal = Authz.requireActiveUser(call)
            if (principal.role !in setOf("LANDLORD", "TENANT")) throw NotFoundException()
            val threadId = call.requirePathId()

            Database.tx { c ->
                requireThreadParticipant(c, threadId, principal.id)
                c.prepareStatement(
                    "UPDATE chat_messages SET is_read = TRUE WHERE thread_id = ? AND sender_id <> ? AND is_read = FALSE"
                ).use { ps ->
                    ps.setLong(1, threadId)
                    ps.setLong(2, principal.id)
                    ps.executeUpdate()
                }
            }
            call.respond(HttpStatusCode.NoContent)
        }
    }
}

private data class Quad(val roomId: Long, val houseId: Long, val landlordId: Long, val tenantUserId: Long)

private fun findPendingJoinRoomId(c: Connection, tenantUserId: Long): Long? =
    c.prepareStatement(
        "SELECT room_id FROM room_join_requests WHERE tenant_user_id = ? AND status = 'PENDING' ORDER BY id DESC LIMIT 1"
    ).use { ps ->
        ps.setLong(1, tenantUserId)
        ps.executeQuery().use { rs -> if (rs.next()) rs.getLong(1) else null }
    }

private fun findRoomHouseLandlord(c: Connection, roomId: Long): Pair<Long, Long>? =
    c.prepareStatement(
        "SELECT bh.id, bh.landlord_id FROM rooms r JOIN boarding_houses bh ON bh.id = r.house_id WHERE r.id = ?"
    ).use { ps ->
        ps.setLong(1, roomId)
        ps.executeQuery().use { rs -> if (rs.next()) rs.getLong(1) to rs.getLong(2) else null }
    }

private fun isTenantLinkedToRoom(c: Connection, roomId: Long, tenantUserId: Long): Boolean {
    val inRoom = c.prepareStatement(
        "SELECT 1 FROM users WHERE id = ? AND room_id = ? AND role = 'TENANT'"
    ).use { ps ->
        ps.setLong(1, tenantUserId)
        ps.setLong(2, roomId)
        ps.executeQuery().use { it.next() }
    }
    if (inRoom) return true
    return c.prepareStatement(
        "SELECT 1 FROM room_join_requests WHERE room_id = ? AND tenant_user_id = ? AND status = 'PENDING'"
    ).use { ps ->
        ps.setLong(1, roomId)
        ps.setLong(2, tenantUserId)
        ps.executeQuery().use { it.next() }
    }
}

private fun findOrCreateThread(
    c: Connection,
    houseId: Long,
    roomId: Long,
    landlordId: Long,
    tenantUserId: Long
): Long {
    c.prepareStatement(
        "SELECT id FROM chat_threads WHERE room_id = ? AND tenant_user_id = ?"
    ).use { ps ->
        ps.setLong(1, roomId)
        ps.setLong(2, tenantUserId)
        ps.executeQuery().use { rs -> if (rs.next()) return rs.getLong(1) }
    }
    return c.prepareStatement(
        "INSERT INTO chat_threads(house_id, room_id, landlord_id, tenant_user_id) VALUES (?, ?, ?, ?)",
        arrayOf("id")
    ).use { ps ->
        ps.setLong(1, houseId)
        ps.setLong(2, roomId)
        ps.setLong(3, landlordId)
        ps.setLong(4, tenantUserId)
        ps.executeUpdate()
        ps.generatedKeys.use { rs ->
            check(rs.next()) { "Không tạo được hội thoại" }
            rs.getLong(1)
        }
    }
}

private fun requireThreadParticipant(c: Connection, threadId: Long, userId: Long) {
    val ok = c.prepareStatement(
        "SELECT 1 FROM chat_threads WHERE id = ? AND (landlord_id = ? OR tenant_user_id = ?)"
    ).use { ps ->
        ps.setLong(1, threadId)
        ps.setLong(2, userId)
        ps.setLong(3, userId)
        ps.executeQuery().use { it.next() }
    }
    if (!ok) throw NotFoundException()
}

private fun listThreadsForUser(c: Connection, userId: Long, role: String): List<ChatThreadDto> {
    val filterCol = if (role == "LANDLORD") "ct.landlord_id" else "ct.tenant_user_id"
    val ids = c.prepareStatement(
        "SELECT ct.id FROM chat_threads ct WHERE $filterCol = ? ORDER BY ct.updated_at DESC, ct.id DESC"
    ).use { ps ->
        ps.setLong(1, userId)
        ps.executeQuery().use { rs ->
            buildList { while (rs.next()) add(rs.getLong(1)) }
        }
    }
    return ids.mapNotNull { loadThreadDto(c, it, userId) }
}

private fun loadThreadDto(c: Connection, threadId: Long, viewerId: Long): ChatThreadDto? {
    val base = c.prepareStatement(
        """
        SELECT ct.id, ct.house_id, bh.name, ct.room_id, r.name,
               ct.landlord_id, ul.full_name, ct.tenant_user_id, ut.full_name
        FROM chat_threads ct
        JOIN boarding_houses bh ON bh.id = ct.house_id
        JOIN rooms r ON r.id = ct.room_id
        JOIN users ul ON ul.id = ct.landlord_id
        JOIN users ut ON ut.id = ct.tenant_user_id
        WHERE ct.id = ?
        """.trimIndent()
    ).use { ps ->
        ps.setLong(1, threadId)
        ps.executeQuery().use { rs ->
            if (!rs.next()) null
            else ChatThreadDto(
                id = rs.getLong(1),
                houseId = rs.getLong(2),
                houseName = rs.getString(3) ?: "",
                roomId = rs.getLong(4),
                roomName = rs.getString(5) ?: "",
                landlordId = rs.getLong(6),
                landlordName = rs.getString(7) ?: "Chủ trọ",
                tenantUserId = rs.getLong(8),
                tenantName = rs.getString(9) ?: "Khách thuê"
            )
        }
    } ?: return null

    var lastMsg = ""
    var lastAt = ""
    c.prepareStatement(
        "SELECT content, created_at FROM chat_messages WHERE thread_id = ? ORDER BY id DESC LIMIT 1"
    ).use { ps ->
        ps.setLong(1, threadId)
        ps.executeQuery().use { rs ->
            if (rs.next()) {
                lastMsg = rs.getString(1) ?: ""
                lastAt = rs.getTimestamp(2)?.toInstant()?.atZone(VN_ZONE)?.format(CHAT_TIME_FORMAT) ?: ""
            }
        }
    }

    val unread = c.prepareStatement(
        "SELECT COUNT(*) FROM chat_messages WHERE thread_id = ? AND sender_id <> ? AND is_read = FALSE"
    ).use { ps ->
        ps.setLong(1, threadId)
        ps.setLong(2, viewerId)
        ps.executeQuery().use { rs -> if (rs.next()) rs.getInt(1) else 0 }
    }

    return base.copy(lastMessage = lastMsg, lastMessageAt = lastAt, unreadCount = unread)
}

private fun listMessages(c: Connection, threadId: Long, afterId: Long): List<ChatMessageDto> =
    c.prepareStatement(
        """
        SELECT m.id, m.thread_id, m.sender_id, m.sender_role, u.full_name,
               m.message_type, m.content, m.is_read, m.created_at
        FROM chat_messages m
        JOIN users u ON u.id = m.sender_id
        WHERE m.thread_id = ? AND m.id > ?
        ORDER BY m.id ASC
        LIMIT 50
        """.trimIndent()
    ).use { ps ->
        ps.setLong(1, threadId)
        ps.setLong(2, afterId)
        ps.executeQuery().use { rs ->
            buildList {
                while (rs.next()) {
                    add(
                        ChatMessageDto(
                            id = rs.getLong(1),
                            threadId = rs.getLong(2),
                            senderId = rs.getLong(3),
                            senderRole = rs.getString(4),
                            senderName = rs.getString(5) ?: "",
                            messageType = rs.getString(6),
                            content = rs.getString(7),
                            isRead = rs.getBoolean(8),
                            createdAt = rs.getTimestamp(9)?.toInstant()?.atZone(VN_ZONE)?.format(CHAT_TIME_FORMAT) ?: ""
                        )
                    )
                }
            }
        }
    }

private fun loadMessageDto(c: Connection, messageId: Long): ChatMessageDto? =
    c.prepareStatement(
        """
        SELECT m.id, m.thread_id, m.sender_id, m.sender_role, u.full_name,
               m.message_type, m.content, m.is_read, m.created_at
        FROM chat_messages m
        JOIN users u ON u.id = m.sender_id
        WHERE m.id = ?
        """.trimIndent()
    ).use { ps ->
        ps.setLong(1, messageId)
        ps.executeQuery().use { rs ->
            if (!rs.next()) null
            else ChatMessageDto(
                id = rs.getLong(1),
                threadId = rs.getLong(2),
                senderId = rs.getLong(3),
                senderRole = rs.getString(4),
                senderName = rs.getString(5) ?: "",
                messageType = rs.getString(6),
                content = rs.getString(7),
                isRead = rs.getBoolean(8),
                createdAt = rs.getTimestamp(9)?.toInstant()?.atZone(VN_ZONE)?.format(CHAT_TIME_FORMAT) ?: ""
            )
        }
    }
