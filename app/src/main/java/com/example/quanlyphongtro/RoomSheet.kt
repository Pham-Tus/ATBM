package com.example.quanlyphongtro

import android.graphics.Typeface
import android.text.SpannableStringBuilder
import android.text.Spanned
import android.text.style.ForegroundColorSpan
import android.text.style.StyleSpan
import android.view.View
import android.view.WindowManager
import android.widget.ImageButton
import android.widget.TextView
import androidx.activity.OnBackPressedCallback
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import com.example.quanlyphongtro.adapter.InvoiceAdapter
import com.example.quanlyphongtro.model.Invoice
import com.example.quanlyphongtro.model.Room
import com.example.quanlyphongtro.model.Tenant
import com.example.quanlyphongtro.util.CurrencyUtils
import com.google.android.material.bottomsheet.BottomSheetBehavior
import com.google.android.material.bottomsheet.BottomSheetDialog
import com.google.android.material.button.MaterialButton

/** Các mục của một phòng khi chủ trọ bấm vào thẻ phòng: Hóa đơn, Chat với khách thuê, Thông tin phòng. */
class RoomSheet(
    private val activity: AppCompatActivity,
    private var room: Room,
    private var tenants: List<Tenant>,
    private var invoices: List<Invoice>,
    private val invoiceAdapter: InvoiceAdapter,
    private val actions: Actions,
    onDismiss: () -> Unit
) {
    class Actions(
        val createInvoice: (Room) -> Unit,
        val openChat: (Tenant) -> Unit,
        val addTenant: (Room) -> Unit,
        val editRoom: (Room) -> Unit,
        val checkoutRoom: (Room) -> Unit,
        val deleteRoom: (Room) -> Unit
    )

    private enum class Section { MENU, INVOICES, INFO }

    private val dialog = BottomSheetDialog(activity)
    private var tenantPicker: AlertDialog? = null
    private var section = Section.MENU

    /** Nút Back của điện thoại: từ một mục thì về danh sách mục, từ danh sách mục thì đóng. */
    private val backToMenu = object : OnBackPressedCallback(false) {
        override fun handleOnBackPressed() = open(Section.MENU)
    }

    val roomId: Long get() = room.id

    init {
        dialog.setContentView(R.layout.sheet_room)
        // Có SĐT và CCCD (đã che) của khách: chặn chụp màn hình như màn hình chính
        dialog.window?.addFlags(WindowManager.LayoutParams.FLAG_SECURE)
        dialog.behavior.skipCollapsed = true
        dialog.setOnDismissListener { onDismiss() }
        dialog.onBackPressedDispatcher.addCallback(backToMenu)

        view<RecyclerView>(R.id.rvRoomInvoices).apply {
            layoutManager = LinearLayoutManager(activity)
            adapter = invoiceAdapter
        }
        view<ImageButton>(R.id.btnRoomSheetBack).setOnClickListener {
            if (section == Section.MENU) dialog.dismiss() else open(Section.MENU)
        }
        view<View>(R.id.rowRoomInvoices).setOnClickListener { open(Section.INVOICES) }
        view<View>(R.id.rowRoomInfo).setOnClickListener { open(Section.INFO) }
        view<View>(R.id.rowRoomChat).setOnClickListener { chooseTenantToChat() }
        view<View>(R.id.btnRoomCreateInvoice).setOnClickListener { actions.createInvoice(room) }
        view<View>(R.id.btnRoomAddTenant).setOnClickListener { actions.addTenant(room) }
        view<View>(R.id.btnRoomEdit).setOnClickListener { actions.editRoom(room) }
        view<View>(R.id.btnRoomCheckout).setOnClickListener { actions.checkoutRoom(room) }
        view<View>(R.id.btnRoomDelete).setOnClickListener { actions.deleteRoom(room) }
        render()
    }

    fun show() {
        dialog.show()
        dialog.behavior.state = BottomSheetBehavior.STATE_EXPANDED
    }

    fun dismiss() {
        tenantPicker?.dismiss()
        dialog.dismiss()
    }

    /** Cập nhật sau khi tải lại dữ liệu (VD: vừa thu tiền, sửa phòng), giữ nguyên mục đang xem. */
    fun update(room: Room, tenants: List<Tenant>, invoices: List<Invoice>) {
        this.room = room
        this.tenants = tenants
        this.invoices = invoices
        render()
    }

    private fun open(target: Section) {
        section = target
        backToMenu.isEnabled = target != Section.MENU
        render()
        dialog.behavior.state = BottomSheetBehavior.STATE_EXPANDED
    }

    private fun chooseTenantToChat() {
        if (tenants.size <= 1) {
            tenants.firstOrNull()?.let(actions.openChat)
            return
        }
        // Mỗi khách ở ghép có cuộc trò chuyện riêng với chủ trọ
        val labels = tenants.map { it.fullName + unreadText(it.unreadMessages)?.let { text -> " ($text)" }.orEmpty() }
        tenantPicker = AlertDialog.Builder(activity)
            .setTitle("Chat với khách nào?")
            .setItems(labels.toTypedArray()) { _, which -> actions.openChat(tenants[which]) }
            .setNegativeButton("Hủy", null)
            .show()
    }

    private fun unreadText(count: Int): String? = "$count tin nhắn mới".takeIf { count > 0 }

    private fun render() {
        view<View>(R.id.layoutRoomMenu).visibility = visibleIf(section == Section.MENU)
        view<View>(R.id.layoutRoomInvoices).visibility = visibleIf(section == Section.INVOICES)
        view<View>(R.id.layoutRoomInfo).visibility = visibleIf(section == Section.INFO)

        val status = if (room.isOccupied) "Đã thuê" else "Chưa thuê"
        view<TextView>(R.id.tvRoomSheetTitle).text = room.name
        view<TextView>(R.id.tvRoomSheetSubtitle).text = when (section) {
            Section.MENU -> listOfNotNull(status, room.tenantName).joinToString(" • ")
            Section.INVOICES -> "Hóa đơn"
            Section.INFO -> "Thông tin phòng"
        }

        val unpaid = invoices.filter { !it.isPaid }
        view<TextView>(R.id.tvRoomInvoicesHint).text = when {
            invoices.isEmpty() -> "Chưa có hóa đơn"
            unpaid.isEmpty() -> "${invoices.size} hóa đơn, đã thu đủ"
            else -> "${unpaid.size} hóa đơn chưa thu, ${CurrencyUtils.formatVnd(unpaid.sumOf { it.totalAmount })}"
        }
        view<View>(R.id.btnRoomCreateInvoice).visibility = visibleIf(tenants.isNotEmpty())
        view<View>(R.id.tvRoomInvoicesEmpty).visibility = visibleIf(invoices.isEmpty())
        invoiceAdapter.submitList(invoices)

        val unread = unreadText(tenants.sumOf { it.unreadMessages })
        view<TextView>(R.id.tvRoomChatHint).apply {
            text = when {
                tenants.isEmpty() -> "Phòng chưa có khách thuê"
                unread != null -> unread
                else -> "Nhắn tin trong ứng dụng"
            }
            setTextColor(ContextCompat.getColor(activity, if (unread != null) R.color.status_unpaid_text else R.color.text_secondary))
        }
        view<View>(R.id.rowRoomChat).apply {
            isEnabled = tenants.isNotEmpty()
            alpha = if (tenants.isNotEmpty()) 1f else 0.5f
        }

        view<TextView>(R.id.tvRoomInfoHint).text = "Dữ liệu phòng và khách thuê"
        view<TextView>(R.id.tvRoomInfo).text = buildInfo(status)
        view<MaterialButton>(R.id.btnRoomAddTenant).text = if (tenants.isEmpty()) "Cho thuê phòng" else "Thêm khách ở ghép"
        view<View>(R.id.btnRoomCheckout).visibility = visibleIf(room.isOccupied)
    }

    private fun buildInfo(status: String): CharSequence = SpannableStringBuilder().apply {
        heading("Phòng")
        field("Tình trạng", status)
        field("Giá thuê", "${CurrencyUtils.formatVnd(room.price)}/tháng")
        field("Diện tích", "${room.area} m²")
        field("Tiện ích", room.description)
        tenants.forEach { tenant ->
            append("\n")
            heading("Khách thuê: ${tenant.fullName}")
            field("Số điện thoại", tenant.phone)
            field("CCCD", tenant.idCard)
            field("Quê quán", tenant.hometown)
            field("Ngày vào ở", tenant.startDate)
            field("Tiền cọc", CurrencyUtils.formatVnd(tenant.deposit))
            field("Hạn đóng tiền", tenant.paymentDueDay?.let { "ngày $it hàng tháng" } ?: "chưa thỏa thuận")
        }
        if (tenants.isEmpty()) {
            append("\n")
            append("Phòng chưa có khách thuê.")
        }
    }

    private fun SpannableStringBuilder.heading(text: String) {
        val start = length
        append(text).append("\n")
        setSpan(StyleSpan(Typeface.BOLD), start, length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
        setSpan(ForegroundColorSpan(ContextCompat.getColor(activity, R.color.primary)), start, length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
    }

    private fun SpannableStringBuilder.field(label: String, value: String) {
        val start = length
        append("$label: ")
        setSpan(ForegroundColorSpan(ContextCompat.getColor(activity, R.color.text_secondary)), start, length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
        append(value.ifBlank { "chưa cập nhật" }).append("\n")
    }

    private fun visibleIf(condition: Boolean): Int = if (condition) View.VISIBLE else View.GONE

    private fun <T : View> view(id: Int): T = dialog.findViewById<T>(id)!!
}
