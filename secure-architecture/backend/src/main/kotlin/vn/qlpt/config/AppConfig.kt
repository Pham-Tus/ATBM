package vn.qlpt.config

import java.util.Base64

/**
 * [YC 5] Mọi secret lấy từ biến môi trường / secret manager, không hardcode, không commit.
 * Ứng dụng từ chối khởi động nếu thiếu secret (fail-fast) thay vì chạy với giá trị mặc định yếu.
 */
object AppConfig {
    private fun required(name: String): String =
        System.getenv(name)?.takeIf { it.isNotBlank() } ?: error("Thiếu biến môi trường bắt buộc: $name")

    val dbUrl = required("QLPT_DB_URL")                 // jdbc:postgresql://db:5432/qlpt?sslmode=verify-full
    val dbUser = required("QLPT_DB_USER")
    val dbPassword = required("QLPT_DB_PASSWORD")

    val jwtSecret: ByteArray = Base64.getDecoder().decode(required("QLPT_JWT_SECRET_B64")).also {
        require(it.size >= 32) { "JWT secret phải >= 256 bit" }
    }
    const val JWT_ISSUER = "https://api.quanlyphongtro.vn"
    const val JWT_AUDIENCE = "qlpt-mobile"
    const val ACCESS_TOKEN_MINUTES = 15L
    const val REFRESH_TOKEN_DAYS = 14L

    /** Khóa AES-256 cho mã hóa cấp trường (CCCD, STK ngân hàng). Thực tế nên lấy từ KMS (envelope encryption). */
    val piiKey: ByteArray = Base64.getDecoder().decode(required("QLPT_PII_KEY_B64")).also {
        require(it.size == 32) { "PII key phải đúng 32 byte (AES-256)" }
    }
    /** Khóa HMAC dùng để tạo "blind index" tra cứu CCCD mà không cần giải mã. */
    val piiIndexKey: ByteArray = Base64.getDecoder().decode(required("QLPT_PII_INDEX_KEY_B64"))

    /** Secret do cổng thanh toán cấp để ký webhook (checksum). */
    val paymentWebhookSecret: ByteArray = required("QLPT_PAYMENT_WEBHOOK_SECRET").toByteArray()

    val s3Bucket = required("QLPT_S3_BUCKET")           // bucket PRIVATE, chặn public access
    val s3Region = System.getenv("QLPT_S3_REGION") ?: "ap-southeast-1"
}
