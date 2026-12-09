package vn.qlpt.auth

import vn.qlpt.config.AppConfig
import vn.qlpt.config.Database
import java.security.MessageDigest
import java.security.SecureRandom
import java.sql.Connection
import java.sql.Timestamp
import java.time.Instant
import java.time.temporal.ChronoUnit
import java.util.Base64
import java.util.UUID

/**
 * [YC 1] Refresh Token: chuỗi ngẫu nhiên 256 bit (opaque), DB chỉ lưu SHA-256 của token.
 * - Xoay vòng (rotation): mỗi lần /auth/refresh, token cũ bị thu hồi, phát token mới cùng family.
 * - Phát hiện tái sử dụng: token đã thu hồi mà bị dùng lại => coi như bị đánh cắp, thu hồi cả family.
 * - Hạn dùng: [AppConfig.REFRESH_TOKEN_DAYS] ngày khi "Ghi nhớ", ngược lại [AppConfig.REFRESH_TOKEN_SESSION_HOURS] giờ;
 *   token xoay vòng giữ nguyên hạn của token gốc.
 */
object RefreshTokenService {
    private val random = SecureRandom()

    data class Issued(val token: String, val userId: Long, val role: String)

    private fun sha256(s: String) = MessageDigest.getInstance("SHA-256").digest(s.toByteArray())
        .joinToString("") { "%02x".format(it) }

    private fun newToken(): String = ByteArray(32).also { random.nextBytes(it) }
        .let { Base64.getUrlEncoder().withoutPadding().encodeToString(it) }

    private fun insert(c: Connection, token: String, userId: Long, family: UUID, expiresAt: Instant) {
        c.prepareStatement(
            "INSERT INTO refresh_tokens(token_hash, user_id, family_id, expires_at) VALUES (?, ?, ?, ?)"
        ).use {
            it.setString(1, sha256(token))
            it.setLong(2, userId)
            it.setObject(3, family)
            it.setTimestamp(4, Timestamp.from(expiresAt))
            it.executeUpdate()
        }
    }

    /** Phát refresh token mới cho một phiên đăng nhập mới (family mới). */
    fun issue(userId: Long, rememberMe: Boolean, conn: Connection? = null): String {
        val token = newToken()
        val ttlEnd = if (rememberMe) Instant.now().plus(AppConfig.REFRESH_TOKEN_DAYS, ChronoUnit.DAYS)
        else Instant.now().plus(AppConfig.REFRESH_TOKEN_SESSION_HOURS, ChronoUnit.HOURS)
        if (conn != null) insert(conn, token, userId, UUID.randomUUID(), ttlEnd)
        else Database.tx { insert(it, token, userId, UUID.randomUUID(), ttlEnd) }
        return token
    }

    private class Row(val userId: Long, val family: UUID, val expires: Timestamp, val revokedAt: Timestamp?, val role: String, val active: Boolean)

    /** Trả về (refresh token mới, userId, role) hoặc null nếu không hợp lệ. */
    fun rotate(presented: String): Issued? = Database.tx { c ->
        val hash = sha256(presented)
        val row = c.prepareStatement(
            """SELECT rt.user_id, rt.family_id, rt.expires_at, rt.revoked_at, u.role, u.is_active
               FROM refresh_tokens rt JOIN users u ON u.id = rt.user_id
               WHERE rt.token_hash = ? FOR UPDATE"""
        ).use { ps ->
            ps.setString(1, hash)
            ps.executeQuery().use { rs ->
                if (rs.next()) Row(
                    rs.getLong(1), UUID.fromString(rs.getString(2)), rs.getTimestamp(3),
                    rs.getTimestamp(4), rs.getString(5), rs.getBoolean(6)
                ) else null
            }
        } ?: return@tx null

        if (row.revokedAt != null) { // REUSE DETECTED: thu hồi cả family
            c.prepareStatement("UPDATE refresh_tokens SET revoked_at = now() WHERE family_id = ? AND revoked_at IS NULL")
                .use { it.setObject(1, row.family); it.executeUpdate() }
            return@tx null
        }
        c.prepareStatement("UPDATE refresh_tokens SET revoked_at = now() WHERE token_hash = ?")
            .use { it.setString(1, hash); it.executeUpdate() }
        if (row.expires.toInstant().isBefore(Instant.now()) || !row.active) return@tx null

        val next = newToken()
        insert(c, next, row.userId, row.family, row.expires.toInstant())
        Issued(next, row.userId, row.role)
    }

    fun revokeFamilyOf(presented: String) = Database.tx { c ->
        c.prepareStatement(
            """UPDATE refresh_tokens SET revoked_at = now()
               WHERE revoked_at IS NULL AND family_id IN (SELECT family_id FROM refresh_tokens WHERE token_hash = ?)"""
        ).use { it.setString(1, sha256(presented)); it.executeUpdate() }
    }

    /** Thu hồi mọi phiên của user trừ family của [keepToken] (null/không tồn tại/đã thu hồi => thu hồi tất cả). */
    fun revokeAllForUserExcept(userId: Long, keepToken: String?, conn: Connection) {
        if (keepToken.isNullOrBlank()) {
            revokeAllForUser(userId, conn)
            return
        }
        val keepFamily = conn.prepareStatement(
            "SELECT family_id FROM refresh_tokens WHERE user_id = ? AND token_hash = ? AND revoked_at IS NULL"
        ).use { ps ->
            ps.setLong(1, userId)
            ps.setString(2, sha256(keepToken))
            ps.executeQuery().use { rs -> if (rs.next()) UUID.fromString(rs.getString(1)) else null }
        }
        if (keepFamily == null) {
            revokeAllForUser(userId, conn)
        } else {
            conn.prepareStatement(
                "UPDATE refresh_tokens SET revoked_at = now() WHERE user_id = ? AND revoked_at IS NULL AND family_id <> ?"
            ).use {
                it.setLong(1, userId)
                it.setObject(2, keepFamily)
                it.executeUpdate()
            }
        }
    }

    /** Thu hồi mọi phiên của một tài khoản (khi khóa, đổi vai trò, đặt lại mật khẩu). */
    fun revokeAllForUser(userId: Long, conn: Connection? = null) {
        val run: (Connection) -> Unit = { c ->
            c.prepareStatement("UPDATE refresh_tokens SET revoked_at = now() WHERE user_id = ? AND revoked_at IS NULL")
                .use { it.setLong(1, userId); it.executeUpdate() }
        }
        if (conn != null) run(conn) else Database.tx(run)
    }
}
