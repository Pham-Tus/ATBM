package vn.qlpt.security

import vn.qlpt.config.AppConfig
import java.security.SecureRandom
import java.util.Base64
import javax.crypto.Cipher
import javax.crypto.Mac
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.SecretKeySpec

/**
 * [YC 2] Mã hóa cấp trường AES-256-GCM cho CCCD / số tài khoản ngân hàng trước khi ghi DB.
 *  - IV 96 bit ngẫu nhiên cho MỖI lần mã hóa; tag 128 bit đảm bảo toàn vẹn.
 *  - AAD = "<bảng>.<cột>:<id bản ghi>": ciphertext bị copy sang dòng khác sẽ không giải mã được.
 *  - blindIndex(): HMAC-SHA256 để tìm kiếm chính xác theo CCCD mà không cần lưu bản rõ.
 *  - Production: thay khóa tĩnh bằng envelope encryption với KMS (AWS KMS / GCP KMS / Vault Transit).
 */
object FieldEncryptor {
    private const val VERSION = "v1"
    private val key = SecretKeySpec(AppConfig.piiKey, "AES")
    private val random = SecureRandom()

    fun encrypt(plain: String, aad: String): String {
        val iv = ByteArray(12).also { random.nextBytes(it) }
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.ENCRYPT_MODE, key, GCMParameterSpec(128, iv))
        cipher.updateAAD(aad.toByteArray())
        val ct = cipher.doFinal(plain.toByteArray())
        return "$VERSION:" + Base64.getEncoder().encodeToString(iv + ct)
    }

    fun decrypt(stored: String, aad: String): String {
        require(stored.startsWith("$VERSION:")) { "Phiên bản khóa không hỗ trợ" }
        val data = Base64.getDecoder().decode(stored.removePrefix("$VERSION:"))
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.DECRYPT_MODE, key, GCMParameterSpec(128, data, 0, 12))
        cipher.updateAAD(aad.toByteArray())
        return String(cipher.doFinal(data, 12, data.size - 12))
    }

    fun blindIndex(value: String): String {
        val mac = Mac.getInstance("HmacSHA256")
        mac.init(SecretKeySpec(AppConfig.piiIndexKey, "HmacSHA256"))
        return mac.doFinal(value.trim().toByteArray()).joinToString("") { "%02x".format(it) }
    }

    fun mask(value: String) = if (value.length <= 4) value else "*".repeat(value.length - 4) + value.takeLast(4)
}
