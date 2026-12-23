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
 * Khoảng 15 phút một lần (mức nhanh nhất Android cho phép chạy nền định kỳ), hỏi Server xem chủ trọ
 * có xuất hóa đơn mới cho khách đang đăng nhập không. Máy chủ nội bộ nên không dùng dịch vụ đẩy tin của Google.
 */
class InvoiceNoticeWorker(appContext: Context, params: WorkerParameters) : CoroutineWorker(appContext, params) {

    companion object {
        private const val UNIQUE_WORK_NAME = "qlpt_invoice_notice"

        /**
         * Lượt đầu chờ 15 phút để không chạy cùng lúc với các việc nền khác khi mở ứng dụng: WorkManager có thể
         * làm mất lịch của việc định kỳ khi nhiều việc kết thúc gần như đồng thời. Dùng UPDATE để mỗi lần ứng dụng
         * khởi động đều đăng ký lại với hệ thống nếu lịch đã mất; thời điểm chạy kế tiếp vẫn giữ nguyên.
         */
        fun schedule(context: Context) {
            WorkManager.getInstance(context).enqueueUniquePeriodicWork(
                UNIQUE_WORK_NAME,
                ExistingPeriodicWorkPolicy.UPDATE,
                PeriodicWorkRequestBuilder<InvoiceNoticeWorker>(15, TimeUnit.MINUTES)
                    .setInitialDelay(15, TimeUnit.MINUTES)
                    .build()
            )
        }
    }

    override suspend fun doWork(): Result {
        val repository = QlptRepository.getInstance(applicationContext)
        val session = repository.sessionManager
        val user = session.getCachedUser()?.takeIf { session.hasSession() && !it.mustChangePassword && !it.isAdmin }
            ?: return Result.success()

        // Không gọi được Server thì đợi lượt sau, không cần thử lại dồn dập
        val portal = (repository.getTenantPortal() as? AppResult.Success)?.takeIf { !it.fromOfflineCache }?.data
        if (portal != null && session.getCachedUser()?.id == user.id) {
            InvoiceNotifier.show(applicationContext, portal.myInvoices)
        }
        return Result.success()
    }
}
