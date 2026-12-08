package com.example.quanlyphongtro.security

import android.content.Context
import android.content.SharedPreferences

/**
 * [ATBM - YC 1] Kho key-value được mã hóa, tương đương EncryptedSharedPreferences.
 *
 * Thư viện androidx.security:security-crypto (EncryptedSharedPreferences) đã bị Google
 * đánh dấu deprecated, nên ở đây tự hiện thực cùng cơ chế: mỗi giá trị được mã hóa
 * AES-256-GCM bằng khóa nằm trong Android Keystore trước khi ghi xuống file XML.
 * Tên khóa (key) được băm để không lộ ý nghĩa trường dữ liệu khi đọc file prefs.
 */
class SecurePrefs(context: Context, fileName: String, keyAlias: String) {

    private val prefs: SharedPreferences =
        context.applicationContext.getSharedPreferences(fileName, Context.MODE_PRIVATE)
    private val cipher = KeystoreCipher(keyAlias)

    private fun storageKey(key: String): String = PasswordHasher.sha256Hex("pref:$key")

    fun putString(key: String, value: String?) {
        val editor = prefs.edit()
        if (value == null) {
            editor.remove(storageKey(key))
        } else {
            editor.putString(storageKey(key), cipher.encryptString(value))
        }
        editor.apply()
    }

    fun getString(key: String): String? {
        val raw = prefs.getString(storageKey(key), null) ?: return null
        return try {
            cipher.decryptString(raw)
        } catch (e: Exception) {
            // Dữ liệu bị sửa đổi / khóa Keystore bị mất -> coi như không có giá trị
            null
        }
    }

    fun putLong(key: String, value: Long) = putString(key, value.toString())

    fun getLong(key: String, default: Long): Long = getString(key)?.toLongOrNull() ?: default

    fun remove(vararg keys: String) {
        val editor = prefs.edit()
        keys.forEach { editor.remove(storageKey(it)) }
        editor.apply()
    }

    fun clear() {
        prefs.edit().clear().apply()
    }
}
