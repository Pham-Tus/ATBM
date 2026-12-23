package vn.qlpt.security

/**
 * [YC 1] Chính sách mật khẩu: >= 8 ký tự, có cả chữ và số, không thuộc danh sách mật khẩu phổ biến.
 * Giới hạn tính theo byte UTF-8 vì bcrypt chỉ nhận tối đa 72 byte (chữ có dấu chiếm 2-3 byte).
 * Quy tắc phải khớp với `util/PasswordPolicy.kt` của ứng dụng Android.
 */
object PasswordPolicy {
    private const val MIN_LENGTH = 8
    private const val MAX_BYTES = 72

    private val COMMON = setOf(
        "12345678", "123456789", "1234567890", "password", "password1", "matkhau123",
        "qwerty123", "abc12345", "admin123", "admin1234", "11111111", "00000000"
    )

    /** Trả về null nếu hợp lệ; ngược lại là thông báo lỗi tiếng Việt. */
    fun validate(password: String): String? = when {
        password.length < MIN_LENGTH -> "Mật khẩu phải có ít nhất $MIN_LENGTH ký tự"
        !fitsBcrypt(password) -> "Mật khẩu quá dài, vui lòng chọn mật khẩu ngắn hơn"
        password.none { it.isLetter() } -> "Mật khẩu phải chứa ít nhất một chữ cái"
        password.none { it.isDigit() } -> "Mật khẩu phải chứa ít nhất một chữ số"
        password.lowercase() in COMMON -> "Mật khẩu quá phổ biến, vui lòng chọn mật khẩu khác"
        else -> null
    }

    /** bcrypt ném ngoại lệ khi mật khẩu dài hơn [MAX_BYTES], nên phải kiểm tra trước khi băm hoặc đối chiếu. */
    fun fitsBcrypt(password: String): Boolean = password.toByteArray(Charsets.UTF_8).size <= MAX_BYTES
}
