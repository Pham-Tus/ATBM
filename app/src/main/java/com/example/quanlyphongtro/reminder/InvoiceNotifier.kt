package com.example.quanlyphongtro.reminder

import android.content.Context
import android.content.SharedPreferences
import com.example.quanlyphongtro.model.Invoice

/**
 * Báo cho khách thuê khi chủ trọ xuất hóa đơn. Mỗi lần xuất chỉ báo một lần trên mỗi máy;
 * chủ trọ gửi lại thì `issuedAt` đổi nên được báo lại.
 */
object InvoiceNotifier {
    private const val CHANNEL_ID = "new_invoice"
    private const val NOTIFICATION_ID = 1002
    private const val PREFS_NAME = "qlpt_new_invoice"
    private const val KEY_NOTIFIED = "notified" // chỉ chứa mã hóa đơn và thời điểm xuất
    private const val KEY_OPENED = "opened"

    /** Hóa đơn đã xuất, chưa thanh toán mà khách chưa mở xem trên máy này. */
    fun unopened(context: Context, invoices: List<Invoice>): List<Invoice> =
        pending(invoices, prefs(context).keys(KEY_OPENED))

    fun show(context: Context, invoices: List<Invoice>) {
        val prefs = prefs(context)
        val fresh = pending(invoices, prefs.keys(KEY_OPENED) + prefs.keys(KEY_NOTIFIED))
        val message = NewInvoiceMessage.build(fresh) ?: return
        val shown = AppNotifications.show(
            context, CHANNEL_ID, "Hóa đơn tiền phòng mới", NOTIFICATION_ID, message.title, message.body
        )
        if (shown) prefs.add(KEY_NOTIFIED, fresh)
    }

    /** Khách đang nhìn thấy danh sách hóa đơn trong app nên không cần báo trên điện thoại nữa. */
    fun markShownInApp(context: Context, invoices: List<Invoice>) {
        AppNotifications.cancel(context, NOTIFICATION_ID)
        prefs(context).add(KEY_NOTIFIED, pending(invoices, emptySet()))
    }

    fun markOpened(context: Context, invoice: Invoice) = prefs(context).add(KEY_OPENED, listOf(invoice))

    /** Gọi khi đăng xuất hoặc đổi tài khoản. */
    fun clear(context: Context) {
        AppNotifications.cancel(context, NOTIFICATION_ID)
        prefs(context).edit().clear().apply()
    }

    internal fun pending(invoices: List<Invoice>, handled: Set<String>): List<Invoice> =
        invoices.filter { it.isIssued && !it.isPaid && issueKey(it) !in handled }

    internal fun issueKey(invoice: Invoice): String = "${invoice.id}@${invoice.issuedAt}"

    private fun prefs(context: Context): SharedPreferences = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

    private fun SharedPreferences.keys(name: String): Set<String> = getStringSet(name, null).orEmpty().toSet()

    private fun SharedPreferences.add(name: String, invoices: List<Invoice>) {
        if (invoices.isNotEmpty()) edit().putStringSet(name, keys(name) + invoices.map(::issueKey)).apply()
    }
}
