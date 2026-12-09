package com.example.quanlyphongtro.remote

import android.content.Context
import com.example.quanlyphongtro.BuildConfig
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull

/**
 * [ATBM - YC 4] Cấu hình địa chỉ máy chủ API (bắt buộc HTTPS).
 *
 * - Bản `release` (`!BuildConfig.DEBUG`): luôn trả về [BuildConfig.API_BASE_URL], không đọc hay cho phép
 *   chỉnh sửa từ SharedPreferences.
 * - Bản `debug`: mặc định trỏ tới `https://10.0.2.2:8443/` (Android Emulator) và cho phép đổi sang
 *   `https://<IP-LAN>:8443/` khi demo trên điện thoại thật cùng mạng Wi-Fi.
 */
class ServerConfig(context: Context) {

    private val prefs = context.applicationContext.getSharedPreferences(PREF_NAME, Context.MODE_PRIVATE)

    fun defaultBaseUrl(): String = normalizeHttpsUrl(BuildConfig.API_BASE_URL)

    fun getBaseUrl(): String {
        val defaultUrl = defaultBaseUrl()
        if (!BuildConfig.DEBUG) return defaultUrl
        val saved = prefs.getString(KEY_BASE_URL, null) ?: return defaultUrl
        return try {
            normalizeHttpsUrl(saved)
        } catch (_: IllegalArgumentException) {
            defaultUrl
        }
    }

    fun setDebugBaseUrl(url: String) {
        check(BuildConfig.DEBUG) { "Chỉ cho phép thay đổi địa chỉ máy chủ ở bản debug" }
        val normalized = normalizeHttpsUrl(url)
        prefs.edit().putString(KEY_BASE_URL, normalized).apply()
    }

    fun resetDefault() {
        prefs.edit().remove(KEY_BASE_URL).apply()
    }

    companion object {
        private const val PREF_NAME = "qlpt_server_config"
        private const val KEY_BASE_URL = "debug_api_base_url"

        /**
         * Chuẩn hóa và kiểm tra URL máy chủ:
         * - Bắt buộc lược đồ `https://` (từ chối tuyệt đối `http://` và mọi lược đồ khác).
         * - Không chấp nhận thông tin đăng nhập nhúng (`user:pass@`), query string hay fragment.
         * - Luôn kết thúc bằng dấu `/` theo yêu cầu của Retrofit.
         */
        fun normalizeHttpsUrl(raw: String): String {
            val trimmed = raw.trim()
            require(trimmed.isNotEmpty()) { "Vui lòng nhập địa chỉ máy chủ HTTPS" }

            val parsed = trimmed.toHttpUrlOrNull()
                ?: throw IllegalArgumentException("Địa chỉ máy chủ không hợp lệ. Ví dụ: https://10.0.2.2:8443/")

            require(parsed.scheme.equals("https", ignoreCase = true)) {
                "Địa chỉ máy chủ bắt buộc dùng HTTPS (https://...)"
            }
            require(parsed.host.isNotBlank()) { "Thiếu tên miền hoặc địa chỉ IP máy chủ" }
            require(parsed.username.isEmpty() && parsed.password.isEmpty()) {
                "Địa chỉ máy chủ không được chứa thông tin đăng nhập"
            }
            require(parsed.query == null && parsed.fragment == null) {
                "Địa chỉ máy chủ không được chứa tham số truy vấn"
            }

            val normalized = parsed.toString()
            return if (normalized.endsWith("/")) normalized else "$normalized/"
        }
    }
}
