package com.example.quanlyphongtro.util

/**
 * [ATBM - YC 1] Chính sách mật khẩu mới, khớp với máy chủ (vn.qlpt.security.PasswordPolicy):
 * >= 8 ký tự, có cả chữ và số, không phải mật khẩu phổ biến.
 * Giới hạn 72 byte UTF-8 vì bcrypt chỉ dùng 72 byte đầu (chữ tiếng Việt có dấu chiếm 2-3 byte).
 */
object PasswordPolicy {
    private const val MIN_LENGTH = 8
    private const val MAX_BYTES = 72

    private val COMMON = setOf(
        "12345678", "123456789", "1234567890", "password", "password1", "matkhau123",
        "qwerty123", "abc12345", "admin123", "admin1234", "11111111", "00000000"
    )

    /** Trả về thông báo lỗi, hoặc null nếu mật khẩu đạt yêu cầu. */
    fun validate(password: String): String? = when {
        password.length < MIN_LENGTH -> "Mật khẩu tối thiểu $MIN_LENGTH ký tự"
        password.toByteArray(Charsets.UTF_8).size > MAX_BYTES -> "Mật khẩu quá dài, vui lòng chọn mật khẩu ngắn hơn"
        password.none { it.isLetter() } || password.none { it.isDigit() } -> "Mật khẩu phải có cả chữ và số"
        password.lowercase() in COMMON -> "Mật khẩu quá phổ biến, hãy chọn mật khẩu khác"
        else -> null
    }

    /** Dùng khi đổi mật khẩu: như [validate], thêm điều kiện mật khẩu mới phải khác mật khẩu hiện tại. */
    fun validateChange(currentPassword: String, newPassword: String): String? =
        validate(newPassword)
            ?: if (newPassword == currentPassword) "Mật khẩu mới phải khác mật khẩu hiện tại" else null
}
