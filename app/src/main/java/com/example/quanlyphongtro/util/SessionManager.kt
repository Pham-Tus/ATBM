package com.example.quanlyphongtro.util

import android.content.Context
import com.example.quanlyphongtro.data.DatabaseHelper
import com.example.quanlyphongtro.data.SessionTokens
import com.example.quanlyphongtro.model.UserAccount
import com.example.quanlyphongtro.remote.ApiClient
import com.example.quanlyphongtro.security.SecurePrefs

/**
 * [ATBM - YC 1] Quản lý phiên đăng nhập theo mô hình Access Token (JWT) + Refresh Token.
 *
 * - Toàn bộ token và thông tin hiển thị tối giản của người dùng được mã hóa AES-256-GCM bằng
 *   khóa Android Keystore ([SecurePrefs]) trước khi ghi xuống SharedPreferences.
 * - Vai trò / trạng thái tài khoản thật luôn do Backend xác thực lại từ PostgreSQL ở mỗi request;
 *   [getCachedUser] chỉ phục vụ hiển thị nhanh giao diện trong lúc tải hoặc xem cache ngoại tuyến.
 */
class SessionManager(context: Context) {

    private val store = SecurePrefs(context, PREF_NAME, KEY_ALIAS)

    companion object {
        private const val PREF_NAME = "qlpt_secure_session"
        private const val KEY_ALIAS = "qlpt_session_key_v1"
        private const val KEY_ACCESS = "access_token"
        private const val KEY_REFRESH = "refresh_token"
        private const val KEY_REMEMBER = "remember_me"
        private const val KEY_CACHED_USER = "cached_user"
        private val lock = Any()
    }

    fun saveSession(accessToken: String, refreshToken: String, remember: Boolean, user: UserAccount) {
        synchronized(lock) {
            store.putString(KEY_ACCESS, accessToken)
            store.putString(KEY_REFRESH, refreshToken)
            store.putString(KEY_REMEMBER, remember.toString())
            store.putString(KEY_CACHED_USER, ApiClient.gson.toJson(user.copy(passwordHash = "")))
        }
    }

    fun getAccessToken(): String? = synchronized(lock) { store.getString(KEY_ACCESS) }

    fun getRefreshToken(): String? = synchronized(lock) { store.getString(KEY_REFRESH) }

    fun updateTokens(accessToken: String, refreshToken: String) {
        synchronized(lock) {
            store.putString(KEY_ACCESS, accessToken)
            store.putString(KEY_REFRESH, refreshToken)
        }
    }

    fun updateCachedUser(user: UserAccount) {
        synchronized(lock) {
            store.putString(KEY_CACHED_USER, ApiClient.gson.toJson(user.copy(passwordHash = "")))
        }
    }

    fun getCachedUser(): UserAccount? = synchronized(lock) {
        val raw = store.getString(KEY_CACHED_USER) ?: return null
        try {
            ApiClient.gson.fromJson(raw, UserAccount::class.java)?.copy(passwordHash = "")
        } catch (_: Exception) {
            null
        }
    }

    fun isRememberMe(): Boolean = synchronized(lock) { store.getString(KEY_REMEMBER) == "true" }

    fun hasSession(): Boolean = synchronized(lock) {
        !store.getString(KEY_REFRESH).isNullOrBlank() || !store.getString(KEY_ACCESS).isNullOrBlank()
    }

    fun clearSession() = clearLocal()

    private fun clearLocal() {
        synchronized(lock) {
            store.remove(KEY_ACCESS, KEY_REFRESH, KEY_REMEMBER, KEY_CACHED_USER)
        }
    }

    // ==================== LEGACY OFFLINE METHODS (REMOVED IN TASK 7) ====================

    @Deprecated("Legacy offline — removed in Task 7")
    fun saveTokens(tokens: SessionTokens, remember: Boolean) {
        synchronized(lock) {
            store.putString(KEY_ACCESS, tokens.accessToken)
            store.putString(KEY_REFRESH, tokens.refreshToken)
            store.putString(KEY_REMEMBER, remember.toString())
        }
    }

    @Deprecated("Legacy offline — removed in Task 7")
    fun currentUser(db: DatabaseHelper): UserAccount? {
        val access = getAccessToken()
        val refresh = getRefreshToken()
        if (access == null && refresh == null) return null

        val resolution = db.resolveSession(access, refresh)
        if (resolution == null) {
            clearLocal()
            return null
        }
        resolution.rotatedTokens?.let { updateTokens(it.accessToken, it.refreshToken) }
        return resolution.user
    }

    @Deprecated("Legacy offline — removed in Task 7")
    fun logout(db: DatabaseHelper) {
        db.revokeSession(getAccessToken(), getRefreshToken())
        clearLocal()
    }
}
