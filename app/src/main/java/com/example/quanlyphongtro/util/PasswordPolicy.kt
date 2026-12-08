package com.example.quanlyphongtro.util

/** [ATBM - YC 1] Chính sách mật khẩu tối thiểu: >= 8 ký tự, có cả chữ và số, không phải mật khẩu phổ biến. */
object PasswordPolicy {
    private val COMMON = setOf("12345678", "123456789", "password", "password1", "11111111", "abc12345", "qwerty123")

    /** Trả về thông báo lỗi, hoặc null nếu mật khẩu đạt yêu cầu. */
    fun validate(password: String): String? = when {
        password.length < 8 -> "Mật khẩu tối thiểu 8 ký tự"
        password.none { it.isLetter() } || password.none { it.isDigit() } -> "Mật khẩu phải có cả chữ và số"
        password.lowercase() in COMMON -> "Mật khẩu quá phổ biến, hãy chọn mật khẩu khác"
        else -> null
    }
}
