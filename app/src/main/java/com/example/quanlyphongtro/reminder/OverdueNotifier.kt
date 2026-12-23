package com.example.quanlyphongtro.reminder

import android.Manifest
import android.app.Activity
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.provider.Settings
import androidx.appcompat.app.AlertDialog
import androidx.core.app.ActivityCompat
import androidx.core.app.NotificationManagerCompat
import com.example.quanlyphongtro.model.Invoice
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/** Hiện thông báo quá hạn trên thanh thông báo của điện thoại, tối đa một lần mỗi ngày cho cùng một nhóm hóa đơn. */
object OverdueNotifier {
    private const val CHANNEL_ID = "overdue_rent"
    private const val NOTIFICATION_ID = 1001
    private const val PREFS_NAME = "qlpt_overdue_reminder"
    private const val KEY_ASKED_TO_ENABLE = "asked_to_enable"
    private const val KEY_LAST_SHOWN = "last_shown" // chỉ chứa ngày và mã hóa đơn, không có dữ liệu cá nhân

    /**
     * Android 13+ hỏi quyền bằng hộp thoại hệ thống. Nếu thông báo của app đang bị tắt trong Cài đặt
     * thì hướng dẫn người dùng bật lại, mỗi máy chỉ hỏi một lần.
     */
    fun requestPermissionIfNeeded(activity: Activity) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU && !AppNotifications.hasPermission(activity)) {
            ActivityCompat.requestPermissions(activity, arrayOf(Manifest.permission.POST_NOTIFICATIONS), 0)
            return
        }
        val prefs = activity.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        if (NotificationManagerCompat.from(activity).areNotificationsEnabled() || prefs.getBoolean(KEY_ASKED_TO_ENABLE, false)) return
        prefs.edit().putBoolean(KEY_ASKED_TO_ENABLE, true).apply()
        AlertDialog.Builder(activity)
            .setTitle("Thông báo đang tắt")
            .setMessage("Điện thoại đang chặn thông báo của ứng dụng, nên bạn sẽ không được báo khi có hóa đơn mới hoặc quá hạn đóng tiền phòng. Mở Cài đặt để bật?")
            .setPositiveButton("Mở Cài đặt") { _, _ -> activity.startActivity(notificationSettingsIntent(activity)) }
            .setNegativeButton("Để sau", null)
            .show()
    }

    private fun notificationSettingsIntent(context: Context): Intent =
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS).putExtra(Settings.EXTRA_APP_PACKAGE, context.packageName)
        } else {
            Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.fromParts("package", context.packageName, null))
        }

    fun show(context: Context, isLandlord: Boolean, invoices: List<Invoice>) {
        val message = if (isLandlord) OverdueMessage.forLandlord(invoices) else OverdueMessage.forTenant(invoices)
        if (message == null) {
            clear(context)
            return
        }
        val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        val today = SimpleDateFormat("yyyy-MM-dd", Locale.US).format(Date())
        val shownKey = "$today|${invoices.filter { it.isOverdue }.map { it.id }.sorted().joinToString(",")}"
        if (prefs.getString(KEY_LAST_SHOWN, null) == shownKey) return

        val shown = AppNotifications.show(
            context, CHANNEL_ID, "Quá hạn đóng tiền phòng", NOTIFICATION_ID, message.title, message.body
        )
        if (shown) prefs.edit().putString(KEY_LAST_SHOWN, shownKey).apply()
    }

    /** Gỡ thông báo khi không còn hóa đơn quá hạn hoặc khi đăng xuất. */
    fun clear(context: Context) {
        AppNotifications.cancel(context, NOTIFICATION_ID)
        context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE).edit().remove(KEY_LAST_SHOWN).apply()
    }
}
