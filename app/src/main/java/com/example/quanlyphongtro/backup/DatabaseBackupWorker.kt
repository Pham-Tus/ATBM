package com.example.quanlyphongtro.backup

import android.content.Context
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import com.example.quanlyphongtro.data.QlptRepository
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.TimeUnit

/**
 * [ATBM - YC 6] Sao lưu tự động định kỳ (mỗi 24 giờ) kho cache ngoại tuyến mã hóa SQLCipher.
 *
 * - Chạy bằng WorkManager: tự lên lịch lại sau khi khởi động máy, chỉ chạy khi pin không yếu.
 * - Bản sao lưu là snapshot nhất quán qua `sqlcipher_export` từ [com.example.quanlyphongtro.data.OfflineCacheStore],
 *   VẪN ĐƯỢC MÃ HÓA AES-256 (SQLCipher), lưu trong vùng riêng của ứng dụng (`filesDir/backups`), giữ 7 bản gần nhất.
 * - Tắt Android Auto Backup lên cloud (`allowBackup=false`) vì passphrase nằm trong Keystore,
 *   không đi theo bản backup -> bản backup cloud vừa vô dụng vừa làm lộ metadata.
 *
 * Lưu ý: dữ liệu chính nằm trên PostgreSQL ở Backend; sao lưu chống mất thiết bị được thực hiện ở server
 * (xem `secure-architecture/backend/scripts/backup_db.sh`).
 */
class DatabaseBackupWorker(appContext: Context, params: WorkerParameters) : CoroutineWorker(appContext, params) {

    companion object {
        private const val UNIQUE_WORK_NAME = "qlpt_periodic_db_backup"
        private const val KEEP_BACKUPS = 7

        fun schedule(context: Context) {
            val request = PeriodicWorkRequestBuilder<DatabaseBackupWorker>(24, TimeUnit.HOURS)
                .setConstraints(Constraints.Builder().setRequiresBatteryNotLow(true).build())
                .build()
            WorkManager.getInstance(context).enqueueUniquePeriodicWork(
                UNIQUE_WORK_NAME,
                ExistingPeriodicWorkPolicy.KEEP,
                request
            )
        }

        fun backupDir(context: Context): File = File(context.filesDir, "backups").apply { mkdirs() }
    }

    override suspend fun doWork(): Result {
        return try {
            val stamp = SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).format(Date())
            val target = File(backupDir(applicationContext), "qlpt_backup_$stamp.db")
            QlptRepository.getInstance(applicationContext).offlineCache.backupTo(target)

            backupDir(applicationContext)
                .listFiles { f -> f.name.startsWith("qlpt_backup_") && f.name.endsWith(".db") }
                ?.sortedByDescending { it.name }
                ?.drop(KEEP_BACKUPS)
                ?.forEach { it.delete() }
            Result.success()
        } catch (e: Exception) {
            Result.retry()
        }
    }
}
