package com.example.quanlyphongtro.security

/**
 * [ATBM - YC 2] Mã hóa cấp trường (field-level) cho dữ liệu định danh: số CCCD,
 * số tài khoản ngân hàng... bằng AES-256-GCM (khóa trong Android Keystore).
 *
 * Đây là lớp bảo vệ thứ hai, chồng lên SQLCipher (mã hóa toàn bộ file DB):
 * kể cả khi ai đó có được passphrase của DB, các trường PII vẫn là ciphertext.
 *
 * Giá trị lưu trong DB có tiền tố "enc:v1:" để phân biệt với dữ liệu cũ chưa mã hóa
 * và để có thể xoay vòng (rotate) khóa sang v2 sau này.
 */
object FieldCrypto {

    private const val PREFIX = "enc:v1:"
    private val cipher = KeystoreCipher("qlpt_pii_field_key_v1")

    fun encrypt(plain: String?): String? {
        if (plain.isNullOrEmpty()) return plain
        if (plain.startsWith(PREFIX)) return plain
        return PREFIX + cipher.encryptString(plain)
    }

    fun decrypt(stored: String?): String {
        if (stored.isNullOrEmpty()) return ""
        if (!stored.startsWith(PREFIX)) return stored // dữ liệu cũ, sẽ được mã hóa khi nâng cấp DB
        return try {
            cipher.decryptString(stored.removePrefix(PREFIX))
        } catch (e: Exception) {
            "" // không giải mã được (khóa mất / dữ liệu bị sửa): không trả ciphertext ra UI
        }
    }

    fun isEncrypted(stored: String?): Boolean = stored?.startsWith(PREFIX) == true

    /** Che dữ liệu khi hiển thị: 001099012345 -> ********2345 */
    fun mask(value: String, visible: Int = 4): String {
        if (value.length <= visible) return value
        return "*".repeat(value.length - visible) + value.takeLast(visible)
    }
}
