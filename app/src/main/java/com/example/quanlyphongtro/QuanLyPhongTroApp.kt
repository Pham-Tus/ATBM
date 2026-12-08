package com.example.quanlyphongtro

import android.app.Application
import android.content.Context
import com.example.quanlyphongtro.backup.DatabaseBackupWorker
import com.example.quanlyphongtro.data.DatabaseHelper

/**
 * Khởi tạo bảo mật một lần khi mở ứng dụng:
 * 1. Chuyển DB cũ dạng bản rõ sang SQLCipher và xóa file bản rõ.
 * 2. Chuyển đơn giá từ SharedPreferences bản rõ cũ vào DB mã hóa, xóa file prefs cũ
 *    (file này từng chứa user_id/role/SĐT dạng rõ).
 * 3. Lên lịch sao lưu tự động định kỳ.
 */
class QuanLyPhongTroApp : Application() {

    override fun onCreate() {
        super.onCreate()
        System.loadLibrary("sqlcipher")
        DatabaseHelper.migrateLegacyPlaintextDatabase(this)
        migrateLegacyPreferences()
        DatabaseBackupWorker.schedule(this)
    }

    private fun migrateLegacyPreferences() {
        val legacyName = "phongtro_session_prefs"
        val legacy = getSharedPreferences(legacyName, Context.MODE_PRIVATE)
        if (legacy.all.isEmpty()) return
        DatabaseHelper(this).importLegacySettings(
            electricRate = if (legacy.contains("default_electric_rate")) legacy.getLong("default_electric_rate", 3500L) else null,
            waterRate = if (legacy.contains("default_water_rate")) legacy.getLong("default_water_rate", 15000L) else null,
            serviceFee = if (legacy.contains("default_service_fee")) legacy.getLong("default_service_fee", 100000L) else null,
            landlordPhone = legacy.getString("landlord_phone", null)
        )
        legacy.edit().clear().commit()
        deleteSharedPreferences(legacyName)
    }
}
