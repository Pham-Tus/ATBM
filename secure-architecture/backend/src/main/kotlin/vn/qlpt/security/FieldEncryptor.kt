package vn.qlpt.security

import vn.qlpt.config.AppConfig
import java.security.SecureRandom
import java.util.Base64
import javax.crypto.Cipher
import javax.crypto.Mac
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.SecretKeySpec

/**
 * [YC 2] Mã hóa cấp trường AES-256-GCM cho CCCD trước khi ghi DB.
 *  - IV 96 bit ngẫu nhiên cho MỖI lần mã hóa; tag 128 bit đảm bảo toàn vẹn.
 *  - AAD ràng buộc ngữ cảnh cột dữ liệu (VD: `tenants.id_card`).
 *  - blindIndex(): HMAC-SHA256 để tìm kiếm chính xác theo CCCD mà không cần lưu bản rõ.
 */
object FieldEncryptor {
    private const val VERSION = "v1"
    const val TENANT_ID_CARD_AAD = "tenants.id_card"

    /** Gắn mã khách vào AAD: bản mã của khách này không giải được nếu bị chép sang khách khác. */
    fun chatBodyAad(tenantId: Long): String = "chat_messages.body:$tenantId"

    private val random = SecureRandom()

    private fun aesKey(): SecretKeySpec = SecretKeySpec(AppConfig.piiKey, "AES")
    private fun hmacKey(): SecretKeySpec = SecretKeySpec(AppConfig.piiIndexKey, "HmacSHA256")

    fun encrypt(plain: String, aad: String = TENANT_ID_CARD_AAD): String {
        val iv = ByteArray(12).also { random.nextBytes(it) }
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.ENCRYPT_MODE, aesKey(), GCMParameterSpec(128, iv))
        cipher.updateAAD(aad.toByteArray())
        val ct = cipher.doFinal(plain.toByteArray())
        return "$VERSION:" + Base64.getEncoder().encodeToString(iv + ct)
    }

    fun decrypt(stored: String, aad: String = TENANT_ID_CARD_AAD): String {
        require(stored.startsWith("$VERSION:")) { "Phiên bản khóa không hỗ trợ" }
        val data = Base64.getDecoder().decode(stored.removePrefix("$VERSION:"))
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.DECRYPT_MODE, aesKey(), GCMParameterSpec(128, data, 0, 12))
        cipher.updateAAD(aad.toByteArray())
        return String(cipher.doFinal(data, 12, data.size - 12))
    }

    fun blindIndex(value: String): String {
        val mac = Mac.getInstance("HmacSHA256")
        mac.init(hmacKey())
        return mac.doFinal(value.trim().toByteArray()).joinToString("") { "%02x".format(it) }
    }

    fun mask(value: String): String =
        if (value.length <= 4) value else "*".repeat(value.length - 4) + value.takeLast(4)
}
