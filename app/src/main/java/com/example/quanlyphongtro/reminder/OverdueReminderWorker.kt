package com.example.quanlyphongtro.reminder

import android.content.Context
import androidx.work.CoroutineWorker
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import com.example.quanlyphongtro.data.QlptRepository
import com.example.quanlyphongtro.remote.AppResult
import java.util.concurrent.TimeUnit

/**
 * Khoảng 6 giờ một lần, hỏi Server xem tài khoản đang đăng nhập có hóa đơn quá hạn không rồi hiện thông báo.
 * Chủ trọ nhận theo toàn bộ hóa đơn, khách thuê chỉ nhận theo hóa đơn của chính mình.
 */
class OverdueReminderWorker(appContext: Context, params: WorkerParameters) : CoroutineWorker(appContext, params) {

    companion object {
        private const val UNIQUE_WORK_NAME = "qlpt_overdue_reminder"

        fun schedule(context: Context) {
            // Không đặt điều kiện mạng: máy chủ có thể nằm trong Wi-Fi nội bộ không có Internet
            val request = PeriodicWorkRequestBuilder<OverdueReminderWorker>(6, TimeUnit.HOURS)
                .build()
            WorkManager.getInstance(context).enqueueUniquePeriodicWork(
                UNIQUE_WORK_NAME,
                ExistingPeriodicWorkPolicy.UPDATE,
                request
            )
        }
    }

    override suspend fun doWork(): Result {
        val repository = QlptRepository.getInstance(applicationContext)
        val session = repository.sessionManager
        val user = session.getCachedUser()?.takeIf { session.hasSession() && !it.mustChangePassword }
            ?: return Result.success()

        val invoices = if (user.isAdmin) {
            freshOrNull(repository.getInvoices())
        } else {
            freshOrNull(repository.getTenantPortal())?.myInvoices
        } ?: return if (session.hasSession()) Result.retry() else Result.success() // không gọi được Server: thử lại, thưa dần

        // Người dùng có thể đã đăng xuất hoặc đổi tài khoản trong lúc chờ Server
        if (session.getCachedUser()?.id == user.id) {
            OverdueNotifier.show(applicationContext, isLandlord = user.isAdmin, invoices = invoices)
        }
        return Result.success()
    }

    private fun <T> freshOrNull(result: AppResult<T>): T? =
        (result as? AppResult.Success)?.takeIf { !it.fromOfflineCache }?.data
}
