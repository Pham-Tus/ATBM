package vn.qlpt.security

import vn.qlpt.config.PhoneNormalizer

/**
 * [YC 1] Chính sách mật khẩu & định danh:
 * - Username: 3..32 ký tự chữ không dấu, số, `.`, `_`, `-`; không giống số điện thoại.
 * - Mật khẩu: 8..72 ký tự, có cả chữ và số, không thuộc danh sách mật khẩu phổ biến,
 *   và không được chứa tên đăng nhập hoặc số điện thoại cá nhân.
 */
object PasswordPolicy {
    private const val MIN_LENGTH = 8
    private const val MAX_LENGTH = 72
    private val USERNAME_REGEX = Regex("^[a-zA-Z0-9._-]{3,32}$")

    private val COMMON = setOf(
        "12345678", "123456789", "1234567890", "password", "password1", "matkhau123",
        "qwerty123", "abc12345", "admin123", "admin1234", "11111111", "00000000"
    )

    fun validateUsername(username: String): String? {
        val trimmed = username.trim()
        return when {
            trimmed.length < 3 || trimmed.length > 32 || !USERNAME_REGEX.matches(trimmed) ->
                "Tên đăng nhập phải từ 3–32 ký tự, chỉ gồm chữ không dấu, số, dấu chấm, gạch dưới hoặc gạch ngang"
            PhoneNormalizer.isPhoneLike(trimmed) ->
                "Tên đăng nhập không được giống số điện thoại"
            else -> null
        }
    }

    /** Trả về null nếu hợp lệ; ngược lại là thông báo lỗi tiếng Việt. */
    fun validate(password: String, username: String? = null, phoneNorm: String? = null): String? {
        val lower = password.lowercase()
        val cleanUser = username?.trim()?.lowercase().orEmpty()
        val cleanPhone = phoneNorm?.trim().orEmpty()
        val phoneTail = cleanPhone.removePrefix("0")

        return when {
            password.length < MIN_LENGTH -> "Mật khẩu phải có ít nhất $MIN_LENGTH ký tự"
            password.length > MAX_LENGTH -> "Mật khẩu không được dài quá $MAX_LENGTH ký tự"
            password.none { it.isLetter() } -> "Mật khẩu phải chứa ít nhất một chữ cái"
            password.none { it.isDigit() } -> "Mật khẩu phải chứa ít nhất một chữ số"
            lower in COMMON -> "Mật khẩu quá phổ biến, vui lòng chọn mật khẩu khác"
            cleanUser.length >= 3 && lower.contains(cleanUser) ->
                "Mật khẩu không được chứa tên đăng nhập"
            cleanPhone.length >= 6 && (password.contains(cleanPhone) || (phoneTail.length >= 8 && password.contains(phoneTail))) ->
                "Mật khẩu không được chứa số điện thoại cá nhân"
            else -> null
        }
    }
}
