package com.example.quanlyphongtro

import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.view.LayoutInflater
import android.view.View
import android.widget.ImageButton
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.lifecycle.lifecycleScope
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import com.example.quanlyphongtro.adapter.InvoiceAdapter
import com.example.quanlyphongtro.adapter.RoomAdapter
import com.example.quanlyphongtro.data.QlptRepository
import com.example.quanlyphongtro.model.UserAccount
import com.example.quanlyphongtro.reminder.InvoiceNotifier
import com.example.quanlyphongtro.reminder.NewInvoiceMessage
import com.example.quanlyphongtro.reminder.OverdueMessage
import com.example.quanlyphongtro.reminder.OverdueNotifier
import com.example.quanlyphongtro.remote.AppResult
import com.example.quanlyphongtro.remote.TenantPortalData
import com.example.quanlyphongtro.util.CurrencyUtils
import com.example.quanlyphongtro.util.PasswordPolicy
import com.example.quanlyphongtro.util.SessionManager
import com.example.quanlyphongtro.util.UiSecurity
import com.google.android.material.button.MaterialButton
import com.google.android.material.textfield.TextInputEditText
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch

class TenantPortalActivity : AppCompatActivity() {

    private lateinit var repository: QlptRepository
    private lateinit var sessionManager: SessionManager

    private lateinit var tvGreeting: TextView
    private lateinit var tvSubInfo: TextView
    private lateinit var tvMyRoomTitle: TextView
    private lateinit var tvMyRoomDetails: TextView
    private lateinit var tvSectionTitle: TextView
    private lateinit var tvOverdueBanner: TextView
    private lateinit var tvNewInvoiceBanner: TextView
    private lateinit var rvList: RecyclerView
    private lateinit var tvEmpty: TextView
    private lateinit var btnLogout: ImageButton
    private lateinit var btnCallLandlord: MaterialButton
    private lateinit var btnChangePass: MaterialButton
    private lateinit var btnChat: MaterialButton

    private var landlordPhone: String = ""
    private var portalLoadJob: Job? = null
    private var activeDialog: AlertDialog? = null
    private var viewsInitialized = false
    private var skipNextResume = false
    private var isLoggingOut = false

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        UiSecurity.protectScreen(this)

        repository = QlptRepository.getInstance(this)
        sessionManager = repository.sessionManager

        if (!sessionManager.hasSession() || sessionManager.getCachedUser()?.mustChangePassword == true) {
            logoutToLogin()
            return
        }

        setContentView(R.layout.activity_tenant_portal)

        tvGreeting = findViewById(R.id.tvTenantGreeting)
        tvSubInfo = findViewById(R.id.tvTenantSubInfo)
        tvMyRoomTitle = findViewById(R.id.tvMyRoomTitle)
        tvMyRoomDetails = findViewById(R.id.tvMyRoomDetails)
        tvSectionTitle = findViewById(R.id.tvTenantSectionTitle)
        tvOverdueBanner = findViewById(R.id.tvOverdueBanner)
        tvNewInvoiceBanner = findViewById(R.id.tvNewInvoiceBanner)
        rvList = findViewById(R.id.rvTenantList)
        tvEmpty = findViewById(R.id.tvTenantEmpty)
        btnLogout = findViewById(R.id.btnTenantLogout)
        btnCallLandlord = findViewById(R.id.btnCallLandlord)
        btnChangePass = findViewById(R.id.btnTenantChangePassword)
        btnChat = findViewById(R.id.btnTenantChat)

        rvList.layoutManager = LinearLayoutManager(this)

        sessionManager.getCachedUser()?.let { bindUserHeader(it) }

        btnCallLandlord.setOnClickListener {
            if (landlordPhone.isBlank()) {
                Toast.makeText(this, "Chưa có số điện thoại liên hệ chủ trọ", Toast.LENGTH_SHORT).show()
            } else {
                startActivity(Intent(Intent.ACTION_DIAL, Uri.parse("tel:$landlordPhone")))
            }
        }

        btnChat.setOnClickListener { startActivity(ChatActivity.forTenant(this)) }

        btnChangePass.setOnClickListener {
            showChangePasswordDialog()
        }

        btnLogout.setOnClickListener {
            AlertDialog.Builder(this)
                .setTitle("Đăng xuất")
                .setMessage("Bạn có muốn đăng xuất khỏi tài khoản hiện tại?")
                .setPositiveButton("Đăng xuất") { _, _ -> logoutToLogin() }
                .setNegativeButton("Hủy", null)
                .show()
        }

        viewsInitialized = true
        skipNextResume = true
        OverdueNotifier.requestPermissionIfNeeded(this)
        loadPortalData()
    }

    override fun onResume() {
        super.onResume()
        if (!viewsInitialized || isLoggingOut) return
        if (skipNextResume) {
            skipNextResume = false
            return
        }
        if (!sessionManager.hasSession()) {
            logoutToLogin()
            return
        }
        // Làm mới dữ liệu từ /me/portal mỗi khi quay lại màn hình để phát hiện hết hạn phiên / khóa tài khoản
        loadPortalData()
    }

    private fun loadPortalData() {
        portalLoadJob?.cancel()
        portalLoadJob = lifecycleScope.launch {
            when (val result = repository.getTenantPortal()) {
                is AppResult.Success -> {
                    val portal = result.data
                    if (portal.user.mustChangePassword) {
                        logoutToLogin("Bạn phải đổi mật khẩu trước khi tiếp tục")
                        return@launch
                    }
                    renderPortal(portal)
                    // Chỉ gỡ thông báo khi Server xác nhận hết quá hạn
                    if (!result.fromOfflineCache && portal.myInvoices.none { it.isOverdue }) OverdueNotifier.clear(this@TenantPortalActivity)
                    if (result.fromOfflineCache) {
                        Toast.makeText(
                            this@TenantPortalActivity,
                            "Đang xem dữ liệu ngoại tuyến (chỉ đọc) — Không kết nối được máy chủ",
                            Toast.LENGTH_LONG
                        ).show()
                    }
                }
                is AppResult.Error -> {
                    if (result.unauthorized || result.passwordChangeRequired) {
                        logoutToLogin(result.message)
                    } else {
                        Toast.makeText(this@TenantPortalActivity, result.message, Toast.LENGTH_LONG).show()
                    }
                }
            }
        }
    }

    private fun bindUserHeader(user: UserAccount) {
        tvGreeting.text = "Xin chào, ${user.fullName}"
        tvSubInfo.text = "Tài khoản: @${user.username} • SĐT: ${user.phone.ifBlank { "Chưa cập nhật" }}"
    }

    private fun renderPortal(portal: TenantPortalData) {
        bindUserHeader(portal.user)
        landlordPhone = portal.landlordPhone

        // [YC 1 - chống IDOR] Dữ liệu phòng & hóa đơn luôn do Backend suy ra từ JWT (sub)
        val myRoom = portal.myRoom
        val myTenantProfile = portal.myTenantProfile

        val overdue = OverdueMessage.forTenant(portal.myInvoices)
        tvOverdueBanner.visibility = if (overdue != null) View.VISIBLE else View.GONE
        tvOverdueBanner.text = overdue?.let { "⚠ ${it.title}\n${it.body}" }.orEmpty()

        // Hóa đơn chủ trọ vừa xuất mà khách chưa mở xem trên máy này
        val unopened = InvoiceNotifier.unopened(this, portal.myInvoices)
        val newInvoice = NewInvoiceMessage.build(unopened)
        tvNewInvoiceBanner.visibility = if (newInvoice != null) View.VISIBLE else View.GONE
        tvNewInvoiceBanner.text = newInvoice?.let { "${it.title}\n${it.body}\nBấm để xem hóa đơn và mã QR" }.orEmpty()
        tvNewInvoiceBanner.setOnClickListener { unopened.firstOrNull()?.let { startActivity(InvoiceActivity.intent(this, it.id)) } }
        InvoiceNotifier.markShownInApp(this, portal.myInvoices)

        btnChat.visibility = if (myRoom != null) View.VISIBLE else View.GONE
        btnChat.text = if (portal.unreadMessages > 0) "Chat với chủ trọ (${portal.unreadMessages} tin nhắn mới)" else "Chat với chủ trọ"

        if (myRoom != null) {
            tvMyRoomTitle.text = "${myRoom.name} • ${CurrencyUtils.formatVnd(myRoom.price)}/tháng"
            val depositStr = if (myTenantProfile != null) {
                " • Tiền cọc: ${CurrencyUtils.formatVnd(myTenantProfile.deposit)}"
            } else ""
            tvMyRoomDetails.text = buildString {
                append("Diện tích: ${myRoom.area} m²$depositStr\n")
                myTenantProfile?.paymentDueDay?.let { append("Hạn đóng tiền: ngày $it hàng tháng\n") }
                append("Tiện ích: ${myRoom.description.ifBlank { "Đầy đủ tiện nghi cơ bản" }}")
            }

            tvSectionTitle.text = "Hóa đơn hàng tháng (${myRoom.name})"
            val invoices = portal.myInvoices
            rvList.adapter = InvoiceAdapter(
                invoices = invoices,
                readOnly = true,
                onOpenDocument = { startActivity(InvoiceActivity.intent(this, it.id)) }
            )

            if (invoices.isEmpty()) {
                tvEmpty.visibility = View.VISIBLE
                tvEmpty.text = "Phòng của bạn hiện chưa có hóa đơn nào."
            } else {
                tvEmpty.visibility = View.GONE
            }
        } else {
            tvMyRoomTitle.text = "Chưa có phòng thuê liên kết"
            tvMyRoomDetails.text = "Bạn có thể tham khảo các phòng đang trống bên dưới và liên hệ chủ trọ để đăng ký thuê."
            tvSectionTitle.text = "Danh sách phòng trống hiện có"

            val availableRooms = portal.availableRooms
            rvList.adapter = RoomAdapter(rooms = availableRooms, readOnly = true)

            if (availableRooms.isEmpty()) {
                tvEmpty.visibility = View.VISIBLE
                tvEmpty.text = "Hiện tại khu trọ đã kín phòng."
            } else {
                tvEmpty.visibility = View.GONE
            }
        }
    }

    private fun showChangePasswordDialog() {
        val view = LayoutInflater.from(this).inflate(R.layout.dialog_change_password, null)
        val etOld = view.findViewById<TextInputEditText>(R.id.etOldPass)
        val etNew = view.findViewById<TextInputEditText>(R.id.etNewPass)
        val etConfirm = view.findViewById<TextInputEditText>(R.id.etConfirmNewPass)

        val dialog = AlertDialog.Builder(this)
            .setTitle("Đổi mật khẩu")
            .setView(view)
            .setPositiveButton("Cập nhật", null)
            .setNegativeButton("Hủy", null)
            .create()

        dialog.setOnShowListener {
            val btnPositive = dialog.getButton(AlertDialog.BUTTON_POSITIVE)
            val btnNegative = dialog.getButton(AlertDialog.BUTTON_NEGATIVE)

            btnPositive.setOnClickListener {
                val oldPass = etOld.text?.toString().orEmpty()
                val newPass = etNew.text?.toString().orEmpty()
                val confirmPass = etConfirm.text?.toString().orEmpty()

                if (oldPass.isEmpty()) {
                    etOld.error = "Nhập mật khẩu hiện tại"
                    return@setOnClickListener
                }
                PasswordPolicy.validateChange(oldPass, newPass)?.let {
                    etNew.error = it
                    etNew.requestFocus()
                    return@setOnClickListener
                }
                if (newPass != confirmPass) {
                    etConfirm.error = "Mật khẩu nhập lại không khớp"
                    return@setOnClickListener
                }

                btnPositive.isEnabled = false
                btnNegative.isEnabled = false
                lifecycleScope.launch {
                    try {
                        when (val result = repository.changePassword(oldPass, newPass)) {
                            is AppResult.Success -> {
                                Toast.makeText(this@TenantPortalActivity, "Đổi mật khẩu thành công!", Toast.LENGTH_SHORT).show()
                                dialog.dismiss()
                            }
                            is AppResult.Error -> {
                                if (result.unauthorized) {
                                    dialog.dismiss()
                                    logoutToLogin(result.message)
                                } else if (result.code == "INVALID_OLD_PASSWORD") {
                                    etOld.error = result.message
                                    etOld.requestFocus()
                                } else {
                                    Toast.makeText(this@TenantPortalActivity, result.message, Toast.LENGTH_LONG).show()
                                }
                            }
                        }
                    } finally {
                        if (dialog.isShowing) {
                            btnPositive.isEnabled = true
                            btnNegative.isEnabled = true
                        }
                    }
                }
            }
        }
        dialog.setOnDismissListener {
            if (activeDialog === dialog) activeDialog = null
        }
        activeDialog = dialog
        dialog.show()
    }

    override fun onDestroy() {
        activeDialog?.dismiss()
        activeDialog = null
        super.onDestroy()
    }

    private fun logoutToLogin(message: String? = null) {
        if (isLoggingOut) return
        isLoggingOut = true
        portalLoadJob?.cancel()
        activeDialog?.dismiss()
        activeDialog = null

        if (!message.isNullOrBlank()) {
            Toast.makeText(this, message, Toast.LENGTH_LONG).show()
        }

        lifecycleScope.launch {
            repository.logout()
            navigateToLogin()
        }
    }

    private fun navigateToLogin() {
        val intent = Intent(this, LoginActivity::class.java)
        intent.flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK
        startActivity(intent)
        finish()
    }
}
