package com.example.quanlyphongtro.remote.auth

import android.content.Context
import com.example.quanlyphongtro.security.SecurePrefs

/**
 * [YC 1] Lưu Access/Refresh Token của backend.
 * Dùng lại SecurePrefs của ứng dụng (AES-256-GCM, khóa trong Android Keystore) – tương đương
 * EncryptedSharedPreferences. Tuyệt đối không dùng getSharedPreferences() thường để lưu token.
 * Access token còn được giữ trong RAM để không phải giải mã ở mỗi request.
 */
class TokenStore(context: Context) {
    private val prefs = SecurePrefs(context, "qlpt_remote_tokens", "qlpt_remote_token_key_v1")

    @Volatile private var accessCache: String? = null

    var accessToken: String?
        get() = accessCache ?: prefs.getString(KEY_ACCESS).also { accessCache = it }
        set(value) { accessCache = value; prefs.putString(KEY_ACCESS, value) }

    var refreshToken: String?
        get() = prefs.getString(KEY_REFRESH)
        set(value) = prefs.putString(KEY_REFRESH, value)

    fun clear() {
        accessCache = null
        prefs.remove(KEY_ACCESS, KEY_REFRESH)
    }

    private companion object {
        const val KEY_ACCESS = "access_token"
        const val KEY_REFRESH = "refresh_token"
    }
}
