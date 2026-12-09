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
        private const val BACKUP_DIR = "backups"
        private const val BACKUP_PREFIX = "qlpt_backup_"
        private const val BACKUP_SUFFIX = ".db"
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

        fun backupDir(context: Context): File = File(context.applicationContext.filesDir, BACKUP_DIR).apply { mkdirs() }

        /** Xóa toàn bộ tệp bản sao lưu `qlpt_backup_*.db` (và sidecar SQLite nếu có) trong vùng riêng của ứng dụng. */
        fun clearBackups(context: Context) {
            clearBackupsInDir(File(context.applicationContext.filesDir, BACKUP_DIR))
        }

        internal fun clearBackupsInDir(dir: File) {
            if (!dir.exists() || !dir.isDirectory) return
            dir.listFiles { f ->
                f.isFile && f.name.startsWith(BACKUP_PREFIX) && (
                    f.name.endsWith(BACKUP_SUFFIX) ||
                        f.name.endsWith("$BACKUP_SUFFIX-journal") ||
                        f.name.endsWith("$BACKUP_SUFFIX-wal") ||
                        f.name.endsWith("$BACKUP_SUFFIX-shm")
                    )
            }?.forEach { file ->
                runCatching { file.delete() }
            }
        }
    }

    override suspend fun doWork(): Result {
        return try {
            val stamp = SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).format(Date())
            val target = File(backupDir(applicationContext), "$BACKUP_PREFIX$stamp$BACKUP_SUFFIX")
            QlptRepository.getInstance(applicationContext).offlineCache.backupTo(target)

            backupDir(applicationContext)
                .listFiles { f -> f.name.startsWith(BACKUP_PREFIX) && f.name.endsWith(BACKUP_SUFFIX) }
                ?.sortedByDescending { it.name }
                ?.drop(KEEP_BACKUPS)
                ?.forEach { it.delete() }
            Result.success()
        } catch (e: Exception) {
            Result.retry()
        }
    }
}
