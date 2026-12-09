package vn.qlpt.auth

import vn.qlpt.config.Database
import java.sql.SQLException
import java.sql.Timestamp
import java.time.Duration
import java.time.Instant

/**
 * [YC 1] Chống brute-force 2 lớp:
 *  1) Theo IP: plugin RateLimit của Ktor (xem Application.kt) – 10 request/phút cho nhóm /auth
 *  2) Theo tài khoản: sai 5 lần liên tiếp -> khóa 15 phút, lần khóa sau tăng gấp đôi (tối đa 24h).
 *
 * [attemptKey] là `user:<id>` khi tìm thấy tài khoản (đăng nhập bằng username hay SĐT đều chung một bộ đếm),
 * hoặc `id:<identifier>` khi không tồn tại (vẫn đếm để không dò được tài khoản nào có thật).
 */
object LoginGuard {
    private const val MAX_FAILS = 5
    private val BASE_LOCK: Duration = Duration.ofMinutes(15)
    private val MAX_LOCK: Duration = Duration.ofHours(24)

    fun userKey(userId: Long) = "user:$userId"
    fun unknownKey(identifier: String) = "id:${identifier.trim().lowercase()}"

    /** Trả về số giây còn bị khóa, 0 nếu được phép thử. */
    fun lockedSeconds(attemptKey: String): Long = Database.tx { c ->
        c.prepareStatement("SELECT locked_until FROM login_attempts WHERE attempt_key = ?").use { ps ->
            ps.setString(1, attemptKey)
            ps.executeQuery().use { rs ->
                val until = if (rs.next()) rs.getTimestamp(1) else null
                if (until != null) maxOf(0L, Duration.between(Instant.now(), until.toInstant()).seconds) else 0L
            }
        }
    }

    /** Ghi nhận một lần sai; nếu INSERT đầu tiên đụng khóa chính do request song song (23505) thì thử lại một lần. */
    fun onFailure(attemptKey: String) {
        try {
            recordFailure(attemptKey)
        } catch (e: SQLException) {
            if (e.sqlState != "23505") throw e
            recordFailure(attemptKey)
        }
    }

    private fun recordFailure(attemptKey: String) = Database.tx { c ->
        val current = c.prepareStatement("SELECT fail_count, lock_count FROM login_attempts WHERE attempt_key = ? FOR UPDATE").use { ps ->
            ps.setString(1, attemptKey)
            ps.executeQuery().use { rs -> if (rs.next()) rs.getInt(1) to rs.getInt(2) else null }
        }
        val fails = (current?.first ?: 0) + 1
        val locks = current?.second ?: 0
        if (current == null) {
            c.prepareStatement("INSERT INTO login_attempts(attempt_key, fail_count, lock_count) VALUES (?, ?, 0)").use {
                it.setString(1, attemptKey); it.setInt(2, fails); it.executeUpdate()
            }
        }
        if (fails >= MAX_FAILS) {
            val lock = BASE_LOCK.multipliedBy(1L shl locks.coerceAtMost(6)).coerceAtMost(MAX_LOCK)
            c.prepareStatement(
                "UPDATE login_attempts SET fail_count = 0, lock_count = ?, locked_until = ? WHERE attempt_key = ?"
            ).use {
                it.setInt(1, locks + 1)
                it.setTimestamp(2, Timestamp.from(Instant.now().plus(lock)))
                it.setString(3, attemptKey)
                it.executeUpdate()
            }
        } else if (current != null) {
            c.prepareStatement("UPDATE login_attempts SET fail_count = ? WHERE attempt_key = ?").use {
                it.setInt(1, fails); it.setString(2, attemptKey); it.executeUpdate()
            }
        }
    }

    fun onSuccess(attemptKey: String) = Database.tx { c ->
        c.prepareStatement("DELETE FROM login_attempts WHERE attempt_key = ?").use {
            it.setString(1, attemptKey); it.executeUpdate()
        }
    }
}
