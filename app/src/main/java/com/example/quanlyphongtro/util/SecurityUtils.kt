package com.example.quanlyphongtro.util

import com.example.quanlyphongtro.security.PasswordHasher

/**
 * [ATBM - YC 1] Giữ lại để tương thích; toàn bộ logic đã chuyển sang [PasswordHasher]
 * (PBKDF2-HMAC-SHA256 + salt) thay cho SHA-256 không salt.
 */
object SecurityUtils {
    fun hashPassword(password: String): String = PasswordHasher.hash(password)

    fun verifyPassword(password: String, storedHash: String): Boolean =
        PasswordHasher.verify(password, storedHash)
}
