package com.example.quanlyphongtro.util

import android.content.Context
import com.example.quanlyphongtro.data.DatabaseHelper
import com.example.quanlyphongtro.data.SessionTokens
import com.example.quanlyphongtro.model.UserAccount
import com.example.quanlyphongtro.security.SecurePrefs

/**
 * [ATBM - YC 1] Quản lý phiên đăng nhập theo mô hình Access Token + Refresh Token.
 *
 * Bản cũ lưu user_id, role, SĐT dạng rõ trong SharedPreferences thường: chỉ cần sửa file XML
 * (máy root / bản backup adb) đổi role thành ADMIN hoặc user_id của người khác là chiếm quyền.
 *
 * Bản mới:
 * - Chỉ lưu 2 token ngẫu nhiên 256 bit, được mã hóa AES-256-GCM bằng khóa Android Keystore
 *   ([SecurePrefs], tương đương EncryptedSharedPreferences).
 * - user_id / role KHÔNG còn lưu ở client; luôn được tra lại từ DB qua token (giống backend
 *   giải mã JWT lấy `sub`), nên sửa prefs không thể leo thang quyền.
 * - Access token sống 15 phút; Refresh token xoay vòng (rotation) mỗi lần dùng, phát hiện
 *   tái sử dụng refresh token cũ -> thu hồi toàn bộ phiên.
 */
class SessionManager(context: Context) {

    private val store = SecurePrefs(context, PREF_NAME, KEY_ALIAS)

    companion object {
        private const val PREF_NAME = "qlpt_secure_session"
        private const val KEY_ALIAS = "qlpt_session_key_v1"
        private const val KEY_ACCESS = "access_token"
        private const val KEY_REFRESH = "refresh_token"
        private const val KEY_REMEMBER = "remember_me"
    }

    fun saveTokens(tokens: SessionTokens, remember: Boolean) {
        store.putString(KEY_ACCESS, tokens.accessToken)
        store.putString(KEY_REFRESH, tokens.refreshToken)
        store.putString(KEY_REMEMBER, remember.toString())
    }

    fun isRememberMe(): Boolean = store.getString(KEY_REMEMBER) == "true"

    fun hasSession(): Boolean = store.getString(KEY_REFRESH) != null || store.getString(KEY_ACCESS) != null

    /**
     * Xác thực phiên hiện tại với DB. Tự động xoay vòng token khi access token hết hạn.
     * Trả về null nếu phiên không hợp lệ / hết hạn / tài khoản bị khóa (và xóa phiên local).
     */
    fun currentUser(db: DatabaseHelper): UserAccount? {
        val access = store.getString(KEY_ACCESS)
        val refresh = store.getString(KEY_REFRESH)
        if (access == null && refresh == null) return null

        val resolution = db.resolveSession(access, refresh)
        if (resolution == null) {
            clearLocal()
            return null
        }
        resolution.rotatedTokens?.let { saveTokens(it, isRememberMe()) }
        return resolution.user
    }

    fun logout(db: DatabaseHelper) {
        db.revokeSession(store.getString(KEY_ACCESS), store.getString(KEY_REFRESH))
        clearLocal()
    }

    fun clearSession() = clearLocal()

    private fun clearLocal() {
        store.remove(KEY_ACCESS, KEY_REFRESH, KEY_REMEMBER)
    }
}
