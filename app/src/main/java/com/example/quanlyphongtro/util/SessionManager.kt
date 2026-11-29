package com.example.quanlyphongtro.util

import android.content.Context

class SessionManager(context: Context) {
    private val prefs = context.getSharedPreferences(PREF_NAME, Context.MODE_PRIVATE)

    companion object {
        private const val PREF_NAME = "phongtro_session_prefs"
        private const val KEY_IS_LOGGED_IN = "is_logged_in"
        private const val KEY_USER_ID = "user_id"
        private const val KEY_USERNAME = "username"
        private const val KEY_FULL_NAME = "full_name"
        private const val KEY_ROLE = "role"
        private const val KEY_PHONE = "phone"

        private const val KEY_DEFAULT_ELECTRIC_RATE = "default_electric_rate"
        private const val KEY_DEFAULT_WATER_RATE = "default_water_rate"
        private const val KEY_DEFAULT_SERVICE_FEE = "default_service_fee"
        private const val KEY_LANDLORD_PHONE = "landlord_phone"
    }

    fun saveSession(userId: Long, username: String, fullName: String, role: String, phone: String, remember: Boolean = true) {
        prefs.edit().apply {
            putBoolean(KEY_IS_LOGGED_IN, remember)
            putLong(KEY_USER_ID, userId)
            putString(KEY_USERNAME, username)
            putString(KEY_FULL_NAME, fullName)
            putString(KEY_ROLE, role)
            putString(KEY_PHONE, phone)
            apply()
        }
    }

    fun isLoggedIn(): Boolean = prefs.getBoolean(KEY_IS_LOGGED_IN, false) && getUserId() > 0

    fun getUserId(): Long = prefs.getLong(KEY_USER_ID, -1L)

    fun getUsername(): String = prefs.getString(KEY_USERNAME, "") ?: ""

    fun getFullName(): String = prefs.getString(KEY_FULL_NAME, "Người dùng") ?: "Người dùng"

    fun getRole(): String = prefs.getString(KEY_ROLE, "USER") ?: "USER"

    fun getPhone(): String = prefs.getString(KEY_PHONE, "") ?: ""

    fun clearSession() {
        prefs.edit().apply {
            remove(KEY_IS_LOGGED_IN)
            remove(KEY_USER_ID)
            remove(KEY_USERNAME)
            remove(KEY_FULL_NAME)
            remove(KEY_ROLE)
            remove(KEY_PHONE)
            apply()
        }
    }

    // Cấu hình đơn giá mặc định cho Admin
    var defaultElectricRate: Long
        get() = prefs.getLong(KEY_DEFAULT_ELECTRIC_RATE, 3500L)
        set(value) = prefs.edit().putLong(KEY_DEFAULT_ELECTRIC_RATE, value).apply()

    var defaultWaterRate: Long
        get() = prefs.getLong(KEY_DEFAULT_WATER_RATE, 15000L)
        set(value) = prefs.edit().putLong(KEY_DEFAULT_WATER_RATE, value).apply()

    var defaultServiceFee: Long
        get() = prefs.getLong(KEY_DEFAULT_SERVICE_FEE, 100000L)
        set(value) = prefs.edit().putLong(KEY_DEFAULT_SERVICE_FEE, value).apply()

    var landlordPhone: String
        get() = prefs.getString(KEY_LANDLORD_PHONE, "0909888999") ?: "0909888999"
        set(value) = prefs.edit().putString(KEY_LANDLORD_PHONE, value).apply()
}
