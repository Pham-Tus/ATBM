package vn.qlpt.security

/**
 * [YC 1] Chính sách mật khẩu: >= 8 ký tự, có cả chữ và số, không thuộc danh sách mật khẩu phổ biến.
 * Giới hạn 72 ký tự vì bcrypt chỉ dùng 72 byte đầu của mật khẩu.
 */
object PasswordPolicy {
    private const val MIN_LENGTH = 8
    private const val MAX_LENGTH = 72

    private val COMMON = setOf(
        "12345678", "123456789", "1234567890", "password", "password1", "matkhau123",
        "qwerty123", "abc12345", "admin123", "admin1234", "11111111", "00000000"
    )

    /** Trả về null nếu hợp lệ; ngược lại là thông báo lỗi tiếng Việt. */
    fun validate(password: String): String? = when {
        password.length < MIN_LENGTH -> "Mật khẩu phải có ít nhất $MIN_LENGTH ký tự"
        password.length > MAX_LENGTH -> "Mật khẩu không được dài quá $MAX_LENGTH ký tự"
        password.none { it.isLetter() } -> "Mật khẩu phải chứa ít nhất một chữ cái"
        password.none { it.isDigit() } -> "Mật khẩu phải chứa ít nhất một chữ số"
        password.lowercase() in COMMON -> "Mật khẩu quá phổ biến, vui lòng chọn mật khẩu khác"
        else -> null
    }
}
