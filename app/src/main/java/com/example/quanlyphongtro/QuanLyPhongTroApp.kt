package com.example.quanlyphongtro

import android.app.Application
import android.content.Context
import com.example.quanlyphongtro.backup.DatabaseBackupWorker
import com.example.quanlyphongtro.reminder.InvoiceNoticeWorker
import com.example.quanlyphongtro.reminder.OverdueReminderWorker
import java.io.File

/**
 * Khởi tạo bảo mật một lần khi mở ứng dụng:
 * 1. Nạp thư viện native SQLCipher cho kho cache ngoại tuyến mã hóa ([com.example.quanlyphongtro.data.OfflineCacheStore]).
 * 2. Dọn sạch các tệp DB cục bộ cũ (`quan_ly_phong_tro.db`, `quan_ly_phong_tro_secure.db`),
 *    SharedPreferences bản rõ cũ (`phongtro_session_prefs`) và xóa một lần các bản sao lưu cũ (`qlpt_backup_*.db`)
 *    từ phiên bản offline trước đó để không còn dữ liệu PII/hash cũ trên thiết bị nâng cấp.
 * 3. Lên lịch sao lưu tự động định kỳ kho cache SQLCipher bằng WorkManager.
 * 4. Lên lịch kiểm tra hóa đơn quá hạn để báo cho chủ trọ và khách thuê khi không mở ứng dụng.
 * 5. Lên lịch kiểm tra hóa đơn chủ trọ mới xuất để báo cho khách thuê.
 */
class QuanLyPhongTroApp : Application() {

    override fun onCreate() {
        super.onCreate()
        System.loadLibrary("sqlcipher")
        cleanupLegacyOfflineStorage()
        DatabaseBackupWorker.schedule(this)
        OverdueReminderWorker.schedule(this)
        InvoiceNoticeWorker.schedule(this)
    }

    private fun cleanupLegacyOfflineStorage() {
        // Xóa DB offline cũ (cả bản rõ lẫn bản SQLCipher cục bộ cũ) kèm journal/wal/shm
        listOf(LEGACY_PLAINTEXT_DB_NAME, LEGACY_OFFLINE_DB_NAME).forEach { dbName ->
            val dbFile = getDatabasePath(dbName)
            listOf("", "-journal", "-wal", "-shm").forEach { suffix ->
                val f = File(dbFile.absolutePath + suffix)
                if (f.exists()) {
                    f.delete()
                }
            }
        }

        // Xóa SharedPreferences bản rõ cũ từng chứa user_id / role / SĐT
        val legacy = getSharedPreferences(LEGACY_PREFS_NAME, Context.MODE_PRIVATE)
        if (legacy.all.isNotEmpty()) {
            legacy.edit().clear().commit()
        }
        deleteSharedPreferences(LEGACY_PREFS_NAME)

        // Xóa một lần các tệp backup cũ (qlpt_backup_*.db) tạo từ bản offline trước khi nâng cấp
        val migrationPrefs = getSharedPreferences(MIGRATION_PREFS_NAME, Context.MODE_PRIVATE)
        if (!migrationPrefs.getBoolean(KEY_LEGACY_BACKUPS_WIPED_V1, false)) {
            DatabaseBackupWorker.clearBackups(this)
            migrationPrefs.edit().putBoolean(KEY_LEGACY_BACKUPS_WIPED_V1, true).commit()
        }
    }

    companion object {
        private const val LEGACY_PLAINTEXT_DB_NAME = "quan_ly_phong_tro.db"
        private const val LEGACY_OFFLINE_DB_NAME = "quan_ly_phong_tro_secure.db"
        private const val LEGACY_PREFS_NAME = "phongtro_session_prefs"
        private const val MIGRATION_PREFS_NAME = "qlpt_migration_prefs"
        private const val KEY_LEGACY_BACKUPS_WIPED_V1 = "legacy_backups_wiped_v1"
    }
}
