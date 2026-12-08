package com.example.quanlyphongtro.security

import android.util.Base64
import java.security.MessageDigest
import java.security.SecureRandom
import javax.crypto.Mac
import javax.crypto.spec.SecretKeySpec

/**
 * [ATBM - YC 1] Băm mật khẩu bằng PBKDF2-HMAC-SHA256 + salt ngẫu nhiên.
 *
 * Bản cũ dùng SHA-256 một vòng, không salt: hai người cùng mật khẩu "123456" có cùng hash,
 * tra bảng cầu vồng (rainbow table) ra ngay. PBKDF2 với salt 16 byte và 100.000 vòng lặp
 * làm cho tấn công dò mật khẩu offline chậm hơn hàng trăm nghìn lần.
 *
 * Tự hiện thực PBKDF2 trên Mac("HmacSHA256") vì SecretKeyFactory "PBKDF2WithHmacSHA256"
 * chỉ có từ API 26, còn minSdk của dự án là 24.
 *
 * Định dạng lưu: pbkdf2_sha256$<iterations>$<salt_b64>$<hash_b64>
 */
object PasswordHasher {

    private const val PREFIX = "pbkdf2_sha256"
    private const val ITERATIONS = 100_000
    private const val SALT_BYTES = 16
    private const val KEY_BYTES = 32

    private val random = SecureRandom()

    fun hash(password: String): String {
        val salt = ByteArray(SALT_BYTES).also { random.nextBytes(it) }
        val dk = pbkdf2(password.toByteArray(Charsets.UTF_8), salt, ITERATIONS, KEY_BYTES)
        return listOf(PREFIX, ITERATIONS.toString(), b64(salt), b64(dk)).joinToString("$")
    }

    /** So sánh thời gian hằng (constant-time) để tránh timing attack. */
    fun verify(password: String, stored: String): Boolean {
        if (isLegacyHash(stored)) {
            // Tương thích ngược với hash SHA-256 cũ; sẽ được nâng cấp ngay sau khi đăng nhập đúng.
            return MessageDigest.isEqual(
                sha256Hex(password).toByteArray(Charsets.US_ASCII),
                stored.lowercase().toByteArray(Charsets.US_ASCII)
            )
        }
        val parts = stored.split("$")
        if (parts.size != 4 || parts[0] != PREFIX) return false
        val iterations = parts[1].toIntOrNull() ?: return false
        val salt = Base64.decode(parts[2], Base64.NO_WRAP)
        val expected = Base64.decode(parts[3], Base64.NO_WRAP)
        val actual = pbkdf2(password.toByteArray(Charsets.UTF_8), salt, iterations, expected.size)
        return MessageDigest.isEqual(expected, actual)
    }

    /** true nếu hash còn ở định dạng cũ / số vòng lặp thấp hơn chuẩn hiện tại -> cần băm lại. */
    fun needsRehash(stored: String): Boolean {
        if (isLegacyHash(stored)) return true
        val iterations = stored.split("$").getOrNull(1)?.toIntOrNull() ?: return true
        return iterations < ITERATIONS
    }

    private fun isLegacyHash(stored: String): Boolean =
        stored.length == 64 && stored.all { it in '0'..'9' || it in 'a'..'f' || it in 'A'..'F' }

    fun sha256Hex(input: String): String =
        MessageDigest.getInstance("SHA-256")
            .digest(input.toByteArray(Charsets.UTF_8))
            .joinToString("") { "%02x".format(it) }

    private fun b64(bytes: ByteArray) = Base64.encodeToString(bytes, Base64.NO_WRAP)

    /** PBKDF2 theo RFC 8018, PRF = HMAC-SHA256. */
    private fun pbkdf2(password: ByteArray, salt: ByteArray, iterations: Int, keyLength: Int): ByteArray {
        val mac = Mac.getInstance("HmacSHA256")
        // HMAC chấp nhận khóa rỗng không được -> thay bằng 1 byte 0 nếu mật khẩu rỗng
        mac.init(SecretKeySpec(if (password.isEmpty()) byteArrayOf(0) else password, "HmacSHA256"))
        val hLen = mac.macLength
        val blocks = (keyLength + hLen - 1) / hLen
        val output = ByteArray(blocks * hLen)
        for (i in 1..blocks) {
            mac.update(salt)
            mac.update(byteArrayOf((i ushr 24).toByte(), (i ushr 16).toByte(), (i ushr 8).toByte(), i.toByte()))
            var u = mac.doFinal()
            val t = u.copyOf()
            for (j in 1 until iterations) {
                u = mac.doFinal(u)
                for (k in t.indices) t[k] = (t[k].toInt() xor u[k].toInt()).toByte()
            }
            System.arraycopy(t, 0, output, (i - 1) * hLen, hLen)
        }
        return output.copyOf(keyLength)
    }
}
