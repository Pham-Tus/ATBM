package vn.qlpt.config

import java.util.Base64

/**
 * [YC 5] Mọi secret lấy từ biến môi trường (hoặc JVM System Property trong kiểm thử),
 * không hardcode, không commit. Ứng dụng fail-fast nếu thiếu biến bắt buộc.
 */
object AppConfig {
    private fun optional(name: String): String? =
        System.getProperty(name)?.takeIf { it.isNotBlank() }
            ?: System.getenv(name)?.takeIf { it.isNotBlank() }

    private fun required(name: String): String =
        optional(name) ?: error("Thiếu biến môi trường bắt buộc: $name")

    val dbUrl: String get() = required("QLPT_DB_URL")
    val dbUser: String get() = required("QLPT_DB_USER")
    val dbPassword: String get() = required("QLPT_DB_PASSWORD")

    val jwtSecret: ByteArray
        get() = Base64.getDecoder().decode(required("QLPT_JWT_SECRET_B64")).also {
            require(it.size >= 32) { "JWT secret phải >= 256 bit" }
        }

    const val JWT_ISSUER = "https://api.quanlyphongtro.vn"
    const val JWT_AUDIENCE = "qlpt-mobile"
    const val ACCESS_TOKEN_MINUTES = 15L
    const val REFRESH_TOKEN_DAYS = 14L
    const val REFRESH_TOKEN_SESSION_HOURS = 12L

    /** Khóa AES-256 (32 byte) cho mã hóa cấp trường (CCCD). */
    val piiKey: ByteArray
        get() = Base64.getDecoder().decode(required("QLPT_PII_KEY_B64")).also {
            require(it.size == 32) { "PII key phải đúng 32 byte (AES-256)" }
        }

    /** Khóa HMAC-SHA256 dùng để tạo blind index tra cứu CCCD mà không cần lưu bản rõ. */
    val piiIndexKey: ByteArray
        get() = Base64.getDecoder().decode(required("QLPT_PII_INDEX_KEY_B64")).also {
            require(it.isNotEmpty()) { "PII index key không được rỗng" }
        }

    /** Secret do cổng thanh toán cấp để ký webhook (HMAC-SHA256). */
    val paymentWebhookSecret: ByteArray
        get() = required("QLPT_PAYMENT_WEBHOOK_SECRET").toByteArray()

    /** Mật khẩu ban đầu của các tài khoản mẫu, chỉ dùng khi nạp DB trống. Không đặt thì hệ thống tự sinh. */
    val initialPassword: String? get() = optional("QLPT_INITIAL_PASSWORD")

    /** Bucket S3/MinIO tùy chọn cho Presigned URL. */
    val s3Bucket: String? get() = optional("QLPT_S3_BUCKET")
    val s3Region: String get() = optional("QLPT_S3_REGION") ?: "ap-southeast-1"

    /** Kiểm tra sớm toàn bộ biến bắt buộc khi khởi động Backend. */
    fun validateRequired() {
        dbUrl
        dbUser
        dbPassword
        jwtSecret
        piiKey
        piiIndexKey
        paymentWebhookSecret
    }
}

/**
 * Chuẩn hóa số điện thoại để đăng nhập & đối chiếu hồ sơ khách thuê:
 * chuyển tiền tố `+84...` về `0...` và loại bỏ toàn bộ ký tự không phải chữ số.
 */
object PhoneNormalizer {
    fun normalize(raw: String): String {
        val trimmed = raw.trim()
        if (trimmed.isEmpty()) return ""
        if (trimmed.startsWith("+84")) {
            val restDigits = trimmed.removePrefix("+84").filter { it.isDigit() }.removePrefix("0")
            return if (restDigits.isEmpty()) "" else "0$restDigits"
        }
        val digits = trimmed.filter { it.isDigit() }
        return if (digits.startsWith("84") && digits.length == 11) {
            "0" + digits.removePrefix("84")
        } else {
            digits
        }
    }

    /**
     * Kiểm tra chuỗi có dạng số điện thoại hay không: không chứa chữ cái, chỉ gồm chữ số
     * và các ký tự định dạng (`+`, `-`, `.`, `(`, `)`, khoảng trắng), và sau chuẩn hóa có ít nhất 7 chữ số.
     */
    fun isPhoneLike(raw: String): Boolean {
        val trimmed = raw.trim()
        if (trimmed.isEmpty()) return false
        if (!trimmed.all { it.isDigit() || it in "+-.() " }) return false
        return normalize(trimmed).length >= 7
    }
}
