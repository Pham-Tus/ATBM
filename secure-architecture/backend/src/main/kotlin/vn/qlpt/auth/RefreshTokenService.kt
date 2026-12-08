package vn.qlpt.auth

import vn.qlpt.config.AppConfig
import vn.qlpt.config.Database
import java.security.MessageDigest
import java.security.SecureRandom
import java.sql.Timestamp
import java.time.Instant
import java.time.temporal.ChronoUnit
import java.util.Base64
import java.util.UUID

/**
 * [YC 1] Refresh Token: chuỗi ngẫu nhiên 256 bit (opaque), DB chỉ lưu SHA-256 của token.
 * - Xoay vòng (rotation): mỗi lần /auth/refresh, token cũ bị thu hồi, phát token mới cùng family.
 * - Phát hiện tái sử dụng: token đã thu hồi mà bị dùng lại => coi như bị đánh cắp, thu hồi cả family.
 */
object RefreshTokenService {
    private val random = SecureRandom()

    data class Issued(val token: String, val userId: Long, val role: String)

    private fun sha256(s: String) = MessageDigest.getInstance("SHA-256").digest(s.toByteArray())
        .joinToString("") { "%02x".format(it) }

    private fun newToken(): String = ByteArray(32).also { random.nextBytes(it) }
        .let { Base64.getUrlEncoder().withoutPadding().encodeToString(it) }

    fun issue(userId: Long, familyId: String = UUID.randomUUID().toString()): String {
        val token = newToken()
        Database.tx { c ->
            c.prepareStatement(
                "INSERT INTO refresh_tokens(token_hash, user_id, family_id, expires_at) VALUES (?, ?, ?, ?)"
            ).use {
                it.setString(1, sha256(token)); it.setLong(2, userId); it.setString(3, familyId)
                it.setTimestamp(4, Timestamp.from(Instant.now().plus(AppConfig.REFRESH_TOKEN_DAYS, ChronoUnit.DAYS)))
                it.executeUpdate()
            }
        }
        return token
    }

    /** Trả về (refresh token mới, userId, role) hoặc null nếu không hợp lệ. */
    fun rotate(presented: String): Issued? = Database.tx { c ->
        val row = c.prepareStatement(
            """SELECT rt.user_id, rt.family_id, rt.expires_at, rt.revoked_at, u.role, u.is_active
               FROM refresh_tokens rt JOIN users u ON u.id = rt.user_id
               WHERE rt.token_hash = ? FOR UPDATE"""
        ).use { ps ->
            ps.setString(1, sha256(presented))
            ps.executeQuery().use { rs -> if (!rs.next()) return@tx null else rs.run {
                listOf(getLong(1), getString(2), getTimestamp(3), getTimestamp(4), getString(5), getBoolean(6))
            } }
        }
        val userId = row[0] as Long; val family = row[1] as String
        val expires = row[2] as Timestamp; val revokedAt = row[3] as Timestamp?
        val role = row[4] as String; val active = row[5] as Boolean

        if (revokedAt != null) { // REUSE DETECTED
            c.prepareStatement("UPDATE refresh_tokens SET revoked_at = now() WHERE family_id = ? AND revoked_at IS NULL")
                .use { it.setString(1, family); it.executeUpdate() }
            return@tx null
        }
        c.prepareStatement("UPDATE refresh_tokens SET revoked_at = now() WHERE token_hash = ?")
            .use { it.setString(1, sha256(presented)); it.executeUpdate() }
        if (expires.toInstant().isBefore(Instant.now()) || !active) return@tx null

        val next = newToken()
        c.prepareStatement("INSERT INTO refresh_tokens(token_hash, user_id, family_id, expires_at) VALUES (?, ?, ?, ?)").use {
            it.setString(1, sha256(next)); it.setLong(2, userId); it.setString(3, family); it.setTimestamp(4, expires)
            it.executeUpdate()
        }
        Issued(next, userId, role)
    }

    fun revokeFamilyOf(presented: String) = Database.tx { c ->
        c.prepareStatement(
            """UPDATE refresh_tokens SET revoked_at = now()
               WHERE family_id = (SELECT family_id FROM refresh_tokens WHERE token_hash = ?) AND revoked_at IS NULL"""
        ).use { it.setString(1, sha256(presented)); it.executeUpdate() }
    }
}
