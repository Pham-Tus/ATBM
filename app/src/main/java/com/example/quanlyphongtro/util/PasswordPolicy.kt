package com.example.quanlyphongtro.util

/**
 * [ATBM - YC 1] Chính sách mật khẩu & tên đăng nhập đồng bộ với Backend:
 * - Username: 3..32 ký tự chữ không dấu, số, `.`, `_`, `-`; không giống số điện thoại.
 * - Mật khẩu: 8..72 ký tự, có cả chữ và số, không thuộc danh sách mật khẩu phổ biến,
 *   và không chứa tên đăng nhập hay số điện thoại cá nhân.
 */
object PasswordPolicy {
    private val USERNAME_REGEX = Regex("^[a-zA-Z0-9._-]{3,32}$")
    private val PHONE_ALLOWED_REGEX = Regex("^\\+?[0-9\\s.\\-()]+$")
    private val COMMON = setOf(
        "12345678", "123456789", "1234567890", "password", "password1",
        "matkhau123", "11111111", "00000000", "abc12345", "qwerty123", "admin123", "admin1234"
    )

    fun normalizePhone(raw: String): String {
        val digits = raw.filter { it.isDigit() }
        return if (digits.startsWith("84") && digits.length >= 10) {
            "0" + digits.removePrefix("84")
        } else {
            digits
        }
    }

    fun isPhoneLike(raw: String): Boolean {
        val trimmed = raw.trim()
        return trimmed.isNotEmpty() &&
            PHONE_ALLOWED_REGEX.matches(trimmed) &&
            trimmed.count { it.isDigit() } >= 7
    }

    fun validateUsername(username: String): String? {
        val trimmed = username.trim()
        return when {
            trimmed.length !in 3..32 || !USERNAME_REGEX.matches(trimmed) ->
                "Tên đăng nhập phải từ 3–32 ký tự (chỉ chữ không dấu, số, dấu chấm, gạch dưới, gạch ngang)"
            isPhoneLike(trimmed) ->
                "Tên đăng nhập không được giống số điện thoại"
            else -> null
        }
    }

    /** Trả về thông báo lỗi, hoặc null nếu mật khẩu đạt yêu cầu. */
    fun validate(password: String, username: String? = null, phone: String? = null): String? {
        val lower = password.lowercase()
        val cleanUser = username?.trim()?.lowercase().orEmpty()
        val cleanPhone = phone?.let { normalizePhone(it) }.orEmpty()
        val phoneTail = cleanPhone.removePrefix("0")

        return when {
            password.length < 8 -> "Mật khẩu tối thiểu 8 ký tự"
            password.length > 72 -> "Mật khẩu không được dài quá 72 ký tự"
            password.none { it.isLetter() } || password.none { it.isDigit() } -> "Mật khẩu phải có cả chữ và số"
            lower in COMMON -> "Mật khẩu quá phổ biến, hãy chọn mật khẩu khác"
            cleanUser.length >= 3 && lower.contains(cleanUser) ->
                "Mật khẩu không được chứa tên đăng nhập"
            cleanPhone.length >= 6 && (password.contains(cleanPhone) || (phoneTail.length >= 8 && password.contains(phoneTail))) ->
                "Mật khẩu không được chứa số điện thoại cá nhân"
            else -> null
        }
    }
}
