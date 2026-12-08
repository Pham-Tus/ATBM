package vn.qlpt.auth

import vn.qlpt.config.Database
import java.time.Duration
import java.time.Instant

/**
 * [YC 1] Chống brute-force 2 lớp:
 *  1) Theo IP: plugin RateLimit của Ktor (xem Application.kt) – 10 request/phút cho nhóm API /auth
 *  2) Theo tài khoản: sai 5 lần liên tiếp -> khóa 15 phút, lần khóa sau tăng gấp đôi (tối đa 24h).
 *     Đếm theo tài khoản nên kẻ tấn công đổi IP (botnet) vẫn bị chặn.
 */
object LoginGuard {
    private const val MAX_FAILS = 5
    private val BASE_LOCK: Duration = Duration.ofMinutes(15)
    private val MAX_LOCK: Duration = Duration.ofHours(24)

    /** Trả về số giây còn bị khóa, 0 nếu được phép thử. */
    fun lockedSeconds(username: String): Long = Database.tx { c ->
        c.prepareStatement("SELECT locked_until FROM login_attempts WHERE username = ?").use { ps ->
            ps.setString(1, username.lowercase())
            ps.executeQuery().use { rs ->
                if (rs.next() && rs.getTimestamp(1) != null)
                    maxOf(0, Duration.between(Instant.now(), rs.getTimestamp(1).toInstant()).seconds)
                else 0
            }
        }
    }

    fun onFailure(username: String) = Database.tx { c ->
        c.prepareStatement(
            """INSERT INTO login_attempts(username, fail_count, lock_count) VALUES (?, 1, 0)
               ON CONFLICT (username) DO UPDATE SET fail_count = login_attempts.fail_count + 1"""
        ).use { it.setString(1, username.lowercase()); it.executeUpdate() }
        c.prepareStatement("SELECT fail_count, lock_count FROM login_attempts WHERE username = ?").use { ps ->
            ps.setString(1, username.lowercase())
            ps.executeQuery().use { rs ->
                rs.next()
                if (rs.getInt(1) >= MAX_FAILS) {
                    val lock = BASE_LOCK.multipliedBy(1L shl rs.getInt(2).coerceAtMost(6)).coerceAtMost(MAX_LOCK)
                    c.prepareStatement(
                        "UPDATE login_attempts SET fail_count = 0, lock_count = lock_count + 1, locked_until = ? WHERE username = ?"
                    ).use {
                        it.setTimestamp(1, java.sql.Timestamp.from(Instant.now().plus(lock)))
                        it.setString(2, username.lowercase()); it.executeUpdate()
                    }
                }
            }
        }
    }

    fun onSuccess(username: String) = Database.tx { c ->
        c.prepareStatement("DELETE FROM login_attempts WHERE username = ?").use { it.setString(1, username.lowercase()); it.executeUpdate() }
    }
}
