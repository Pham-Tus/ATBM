package com.example.quanlyphongtro.security

import android.content.Context
import java.security.SecureRandom

/**
 * [ATBM - YC 2, 5] Cung cấp passphrase cho SQLCipher mà KHÔNG hardcode trong mã nguồn.
 *
 * - Lần chạy đầu: sinh ngẫu nhiên 32 byte (256 bit) bằng SecureRandom.
 * - Passphrase được "bọc" (wrap) bằng khóa AES-256-GCM trong Android Keystore rồi mới lưu
 *   vào SharedPreferences. Đọc file prefs chỉ thấy ciphertext.
 * - Passphrase là chuỗi hex 64 ký tự để dùng được cả trong lệnh ATTACH ... KEY '...'
 *   (khi chuyển đổi DB cũ và khi sao lưu) với cùng một giá trị byte.
 */
object DatabaseKeyProvider {

    private const val PREFS_FILE = "qlpt_db_key_store"
    private const val KEY_ALIAS = "qlpt_db_wrap_key_v1"
    private const val PREF_PASSPHRASE = "sqlcipher_passphrase"

    @Volatile
    private var cached: String? = null

    @Synchronized
    fun getPassphrase(context: Context): String {
        cached?.let { return it }
        val store = SecurePrefs(context, PREFS_FILE, KEY_ALIAS)
        val existing = store.getString(PREF_PASSPHRASE)
        val passphrase = existing ?: run {
            val bytes = ByteArray(32).also { SecureRandom().nextBytes(it) }
            val hex = bytes.joinToString("") { "%02x".format(it) }
            store.putString(PREF_PASSPHRASE, hex)
            hex
        }
        cached = passphrase
        return passphrase
    }

    fun getPassphraseBytes(context: Context): ByteArray =
        getPassphrase(context).toByteArray(Charsets.UTF_8)
}
