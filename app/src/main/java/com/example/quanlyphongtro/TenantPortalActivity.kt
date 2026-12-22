package com.example.quanlyphongtro

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.text.InputType
import android.view.LayoutInflater
import android.view.View
import android.widget.EditText
import android.widget.ImageButton
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.lifecycle.lifecycleScope
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import com.example.quanlyphongtro.adapter.InvoiceAdapter
import com.example.quanlyphongtro.data.QlptRepository
import com.example.quanlyphongtro.model.BoardingHouse
import com.example.quanlyphongtro.model.Invoice
import com.example.quanlyphongtro.model.JoinRequest
import com.example.quanlyphongtro.model.RoomInvitePreview
import com.example.quanlyphongtro.model.UserAccount
import com.example.quanlyphongtro.remote.AppResult
import com.example.quanlyphongtro.remote.TenantPortalData
import com.example.quanlyphongtro.util.CurrencyUtils
import com.example.quanlyphongtro.util.PasswordPolicy
import com.example.quanlyphongtro.util.QrPayloadParser
import com.example.quanlyphongtro.util.SessionManager
import com.example.quanlyphongtro.util.UiSecurity
import com.google.android.material.bottomnavigation.BottomNavigationView
import com.google.android.material.button.MaterialButton
import com.google.android.material.card.MaterialCardView
import com.google.android.material.textfield.TextInputEditText
import com.google.zxing.BarcodeFormat
import com.journeyapps.barcodescanner.BarcodeEncoder
import com.journeyapps.barcodescanner.ScanContract
import com.journeyapps.barcodescanner.ScanOptions
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch

class TenantPortalActivity : AppCompatActivity() {

    private lateinit var repository: QlptRepository
    private lateinit var sessionManager: SessionManager

    private lateinit var tvGreeting: TextView
    private lateinit var tvSubInfo: TextView
    private lateinit var tvMyRoomTitle: TextView
    private lateinit var tvMyRoomDetails: TextView
    private lateinit var cardQrOnboarding: MaterialCardView
    private lateinit var layoutQrScanActions: LinearLayout
    private lateinit var layoutPendingRequest: LinearLayout
    private lateinit var tvPendingRequestDetails: TextView
    private lateinit var btnScanRoomQr: MaterialButton
    private lateinit var btnEnterInviteCode: MaterialButton
    private lateinit var btnCancelJoinRequest: MaterialButton
    private lateinit var tvSectionTitle: TextView
    private lateinit var rvList: RecyclerView
    private lateinit var tvEmpty: TextView
    private lateinit var btnLogout: ImageButton
    private lateinit var btnCallLandlord: MaterialButton
    private lateinit var btnChatLandlord: MaterialButton
    private lateinit var btnChangePass: MaterialButton
    private lateinit var tenantBottomNav: BottomNavigationView

    private var landlordPhone: String = ""
    private var currentHouse: BoardingHouse? = null
    private var currentUser: UserAccount? = null
    private var currentPendingRequest: JoinRequest? = null
    private var portalLoadJob: Job? = null
    private var activeDialog: AlertDialog? = null
    private var viewsInitialized = false
    private var skipNextResume = false
    private var isLoggingOut = false

    private val qrScanLauncher = registerForActivityResult(ScanContract()) { result ->
        val rawContents = result.contents
        if (!rawContents.isNullOrBlank()) {
            handleScannedOrEnteredInvite(rawContents)
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        UiSecurity.protectScreen(this)

        repository = QlptRepository.getInstance(this)
        sessionManager = repository.sessionManager

        val cached = sessionManager.getCachedUser()
        if (!sessionManager.hasSession() || cached?.mustChangePassword == true) {
            logoutToLogin()
            return
        }
        if (cached != null) {
            if (cached.isAdmin) {
                logoutToLogin("Tài khoản Quản trị viên chỉ sử dụng trên Website Admin (/admin-web/)")
                return
            }
            if (cached.isLandlord) {
                navigateToLandlordMain()
                return
            }
            currentUser = cached
        }

        setContentView(R.layout.activity_tenant_portal)

        tvGreeting = findViewById(R.id.tvTenantGreeting)
        tvSubInfo = findViewById(R.id.tvTenantSubInfo)
        tvMyRoomTitle = findViewById(R.id.tvMyRoomTitle)
        tvMyRoomDetails = findViewById(R.id.tvMyRoomDetails)
        cardQrOnboarding = findViewById(R.id.cardQrOnboarding)
        layoutQrScanActions = findViewById(R.id.layoutQrScanActions)
        layoutPendingRequest = findViewById(R.id.layoutPendingRequest)
        tvPendingRequestDetails = findViewById(R.id.tvPendingRequestDetails)
        btnScanRoomQr = findViewById(R.id.btnScanRoomQr)
        btnEnterInviteCode = findViewById(R.id.btnEnterInviteCode)
        btnCancelJoinRequest = findViewById(R.id.btnCancelJoinRequest)
        tvSectionTitle = findViewById(R.id.tvTenantSectionTitle)
        rvList = findViewById(R.id.rvTenantList)
        tvEmpty = findViewById(R.id.tvTenantEmpty)
        btnLogout = findViewById(R.id.btnTenantLogout)
        btnCallLandlord = findViewById(R.id.btnCallLandlord)
        btnChatLandlord = findViewById(R.id.btnChatLandlord)
        btnChangePass = findViewById(R.id.btnTenantChangePassword)
        tenantBottomNav = findViewById(R.id.tenantBottomNav)

        rvList.layoutManager = LinearLayoutManager(this)

        cached?.let { bindUserHeader(it) }

        btnCallLandlord.setOnClickListener {
            if (landlordPhone.isBlank()) {
                Toast.makeText(this, "Khi được chủ trọ duyệt vào phòng, số liên hệ dãy trọ sẽ hiện tại đây", Toast.LENGTH_SHORT).show()
            } else {
                startActivity(Intent(Intent.ACTION_DIAL, Uri.parse("tel:$landlordPhone")))
            }
        }

        btnChatLandlord.setOnClickListener {
            openLandlordChat()
        }

        tenantBottomNav.setOnItemSelectedListener { item ->
            when (item.itemId) {
                R.id.nav_tenant_home -> {
                    loadPortalData()
                    true
                }
                R.id.nav_tenant_invoices -> {
                    rvList.smoothScrollToPosition(0)
                    true
                }
                R.id.nav_tenant_chat -> {
                    openLandlordChat()
                    false
                }
                else -> false
            }
        }

        btnChangePass.setOnClickListener {
            showChangePasswordDialog()
        }

        btnScanRoomQr.setOnClickListener {
            val options = ScanOptions()
                .setDesiredBarcodeFormats(ScanOptions.QR_CODE)
                .setPrompt("Đưa khung hình vào mã QR phòng do chủ trọ cung cấp")
                .setBeepEnabled(false)
                .setOrientationLocked(false)
            qrScanLauncher.launch(options)
        }

        btnEnterInviteCode.setOnClickListener {
            showManualInviteCodeDialog()
        }

        btnCancelJoinRequest.setOnClickListener {
            val pending = currentPendingRequest ?: return@setOnClickListener
            confirmCancelPendingRequest(pending)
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
                    if (portal.user.isAdmin) {
                        logoutToLogin("Tài khoản Quản trị viên chỉ sử dụng trên Website Admin (/admin-web/)")
                        return@launch
                    }
                    if (portal.user.isLandlord) {
                        navigateToLandlordMain()
                        return@launch
                    }
                    currentUser = portal.user
                    renderPortal(portal)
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
        currentHouse = portal.myHouse
        currentPendingRequest = portal.pendingJoinRequest

        val myHouse = portal.myHouse
        val myRoom = portal.myRoom
        val myTenantProfile = portal.myTenantProfile
        val pending = portal.pendingJoinRequest

        if (myRoom != null) {
            cardQrOnboarding.visibility = View.GONE
            val housePrefix = myHouse?.name?.takeIf { it.isNotBlank() }?.let { "$it • " }.orEmpty()
            tvMyRoomTitle.text = "$housePrefix${myRoom.name} • ${CurrencyUtils.formatVnd(myRoom.price)}/tháng"

            val depositStr = if (myTenantProfile != null) {
                " • Tiền cọc: ${CurrencyUtils.formatVnd(myTenantProfile.deposit)}"
            } else ""
            val addressLine = myHouse?.address?.takeIf { it.isNotBlank() }?.let { "Địa chỉ: $it\n" }.orEmpty()
            tvMyRoomDetails.text = buildString {
                append(addressLine)
                append("Diện tích: ${myRoom.area} m²$depositStr\n")
                if (myTenantProfile != null) {
                    append("CCCD đã xác thực: ${myTenantProfile.idCard} • Ngày vào: ${myTenantProfile.startDate}\n")
                }
                append("Tiện ích: ${myRoom.description.ifBlank { "Đầy đủ tiện nghi cơ bản" }}")
            }

            tvSectionTitle.text = "Hóa đơn hàng tháng (${myRoom.name})"
            val invoices = portal.myInvoices
            rvList.adapter = InvoiceAdapter(
                invoices = invoices,
                readOnly = true,
                onPayTenant = { inv -> showBankTransferDialog(inv) }
            )

            if (invoices.isEmpty()) {
                tvEmpty.visibility = View.VISIBLE
                tvEmpty.text = "Phòng của bạn hiện chưa có hóa đơn nào."
            } else {
                tvEmpty.visibility = View.GONE
            }
        } else {
            cardQrOnboarding.visibility = View.VISIBLE
            rvList.adapter = InvoiceAdapter(invoices = emptyList(), readOnly = true)
            tvSectionTitle.text = "Trạng thái phòng thuê"

            if (pending != null) {
                layoutQrScanActions.visibility = View.GONE
                layoutPendingRequest.visibility = View.VISIBLE
                tvMyRoomTitle.text = "Đang chờ duyệt vào ${pending.roomName}"
                tvMyRoomDetails.text = "${pending.houseName} • Yêu cầu của bạn đã được gửi tới chủ trọ."
                tvPendingRequestDetails.text = buildString {
                    append("Dãy trọ: ${pending.houseName}\n")
                    append("Phòng đăng ký: ${pending.roomName}\n")
                    append("CCCD (đã mã hóa): ${pending.idCard}")
                    if (pending.hometown.isNotBlank()) {
                        append(" • Quê quán: ${pending.hometown}")
                    }
                }
                tvEmpty.visibility = View.VISIBLE
                tvEmpty.text = "Hóa đơn và hợp đồng phòng sẽ hiển thị tại đây ngay sau khi chủ trọ bấm Duyệt."
            } else {
                layoutQrScanActions.visibility = View.VISIBLE
                layoutPendingRequest.visibility = View.GONE
                tvMyRoomTitle.text = "Chưa liên kết phòng thuê"
                tvMyRoomDetails.text = "Sử dụng nút Quét mã QR hoặc Nhập mã mời bên dưới để gửi yêu cầu nhận phòng."
                tvEmpty.visibility = View.VISIBLE
                tvEmpty.text = "Bạn chưa thuộc phòng thuê nào."
            }
        }
    }

    private fun showManualInviteCodeDialog() {
        val density = resources.displayMetrics.density
        val padH = (20 * density).toInt()
        val padV = (12 * density).toInt()

        val container = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(padH, padV, padH, padV)
        }
        val etCode = EditText(this).apply {
            hint = "Dán mã mời 32 ký tự hoặc chuỗi qlpt://..."
            inputType = InputType.TYPE_CLASS_TEXT
            isSingleLine = true
        }
        container.addView(etCode)

        val dialog = AlertDialog.Builder(this)
            .setTitle("Nhập mã mời phòng")
            .setMessage("Dùng khi thử nghiệm trên máy ảo hoặc khi chủ trọ gửi mã qua tin nhắn:")
            .setView(container)
            .setPositiveButton("Kiểm tra mã", null)
            .setNegativeButton("Hủy", null)
            .create()

        dialog.setOnShowListener {
            dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener {
                val raw = etCode.text?.toString().orEmpty()
                val extracted = QrPayloadParser.extractInviteCode(raw)
                if (extracted == null) {
                    etCode.error = "Mã mời không đúng định dạng Smart Nhà Trọ"
                    etCode.requestFocus()
                    return@setOnClickListener
                }
                dialog.dismiss()
                handleScannedOrEnteredInvite(extracted)
            }
        }
        showTrackedDialog(dialog)
    }

    private fun handleScannedOrEnteredInvite(rawInput: String) {
        val code = QrPayloadParser.extractInviteCode(rawInput)
        if (code == null) {
            Toast.makeText(
                this,
                "Mã QR không hợp lệ hoặc không thuộc ứng dụng Smart Nhà Trọ",
                Toast.LENGTH_LONG
            ).show()
            return
        }

        lifecycleScope.launch {
            when (val res = repository.previewRoomInvite(code)) {
                is AppResult.Success -> {
                    if (!isFinishing && !isDestroyed) {
                        showSubmitJoinRequestDialog(code, res.data)
                    }
                }
                is AppResult.Error -> {
                    if (res.unauthorized || res.passwordChangeRequired) {
                        logoutToLogin(res.message)
                    } else {
                        Toast.makeText(this@TenantPortalActivity, res.message, Toast.LENGTH_LONG).show()
                    }
                }
            }
        }
    }

    private fun showSubmitJoinRequestDialog(inviteCode: String, preview: RoomInvitePreview) {
        val view = LayoutInflater.from(this).inflate(R.layout.dialog_scan_join, null)
        val tvSummary = view.findViewById<TextView>(R.id.tvJoinPreviewSummary)
        val etIdCard = view.findViewById<TextInputEditText>(R.id.etJoinIdCard)
        val etHometown = view.findViewById<TextInputEditText>(R.id.etJoinHometown)
        val etNote = view.findViewById<TextInputEditText>(R.id.etJoinNote)

        tvSummary.text = buildString {
            append("🏠 ${preview.houseName}\n")
            if (preview.houseAddress.isNotBlank()) {
                append("📍 ${preview.houseAddress}\n")
            }
            append("🚪 ${preview.roomName} (${preview.roomArea} m²) • ${CurrencyUtils.formatVnd(preview.roomPrice)}/tháng\n")
            append("⚡ Điện: ${CurrencyUtils.formatVnd(preview.electricRate)}/kWh • 💧 Nước: ${CurrencyUtils.formatVnd(preview.waterRate)}/m³\n")
            append("🛎 Dịch vụ: ${CurrencyUtils.formatVnd(preview.serviceFee)}/tháng • Chủ trọ: ${preview.landlordName}")
        }

        val dialog = AlertDialog.Builder(this)
            .setTitle("Xác nhận xin vào phòng")
            .setView(view)
            .setPositiveButton("Gửi yêu cầu", null)
            .setNegativeButton("Hủy", null)
            .create()

        dialog.setOnShowListener {
            val btnPositive = dialog.getButton(AlertDialog.BUTTON_POSITIVE)
            val btnNegative = dialog.getButton(AlertDialog.BUTTON_NEGATIVE)

            btnPositive.setOnClickListener {
                val idCard = etIdCard.text?.toString()?.trim().orEmpty()
                val hometown = etHometown.text?.toString()?.trim().orEmpty()
                val note = etNote.text?.toString()?.trim().orEmpty()

                if (!ID_CARD_REGEX.matches(idCard)) {
                    etIdCard.error = "Số CCCD/CMND phải gồm đúng 9 hoặc 12 chữ số"
                    etIdCard.requestFocus()
                    return@setOnClickListener
                }
                if (hometown.isEmpty()) {
                    etHometown.error = "Vui lòng nhập quê quán / nơi thường trú"
                    etHometown.requestFocus()
                    return@setOnClickListener
                }

                btnPositive.isEnabled = false
                btnNegative.isEnabled = false
                lifecycleScope.launch {
                    try {
                        when (val res = repository.submitJoinRequest(inviteCode, idCard, hometown, note)) {
                            is AppResult.Success -> {
                                Toast.makeText(
                                    this@TenantPortalActivity,
                                    "Đã gửi yêu cầu vào ${preview.roomName}! Vui lòng chờ chủ trọ duyệt.",
                                    Toast.LENGTH_LONG
                                ).show()
                                dialog.dismiss()
                                loadPortalData()
                            }
                            is AppResult.Error -> {
                                if (res.unauthorized || res.passwordChangeRequired) {
                                    dialog.dismiss()
                                    logoutToLogin(res.message)
                                } else {
                                    Toast.makeText(this@TenantPortalActivity, res.message, Toast.LENGTH_LONG).show()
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
        showTrackedDialog(dialog)
    }

    private fun confirmCancelPendingRequest(pending: JoinRequest) {
        val dialog = AlertDialog.Builder(this)
            .setTitle("Hủy yêu cầu vào phòng")
            .setMessage("Bạn muốn hủy yêu cầu xin vào ${pending.houseName} - ${pending.roomName}?")
            .setPositiveButton("Hủy yêu cầu", null)
            .setNegativeButton("Đóng", null)
            .create()

        dialog.setOnShowListener {
            val btnPos = dialog.getButton(AlertDialog.BUTTON_POSITIVE)
            btnPos.setOnClickListener {
                btnPos.isEnabled = false
                lifecycleScope.launch {
                    when (val res = repository.cancelJoinRequest(pending.id)) {
                        is AppResult.Success -> {
                            Toast.makeText(this@TenantPortalActivity, "Đã hủy yêu cầu.", Toast.LENGTH_SHORT).show()
                            dialog.dismiss()
                            loadPortalData()
                        }
                        is AppResult.Error -> {
                            btnPos.isEnabled = true
                            if (res.unauthorized) {
                                dialog.dismiss()
                                logoutToLogin(res.message)
                            } else {
                                Toast.makeText(this@TenantPortalActivity, res.message, Toast.LENGTH_LONG).show()
                            }
                        }
                    }
                }
            }
        }
        showTrackedDialog(dialog)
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
                PasswordPolicy.validate(newPass, currentUser?.username, currentUser?.phone)?.let {
                    etNew.error = it
                    return@setOnClickListener
                }
                if (newPass == oldPass) {
                    etNew.error = "Mật khẩu mới phải khác mật khẩu hiện tại"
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
        showTrackedDialog(dialog)
    }

    private fun openLandlordChat() {
        lifecycleScope.launch {
            when (val res = repository.createOrGetChatThread()) {
                is AppResult.Success -> {
                    val thread = res.data
                    val intent = Intent(this@TenantPortalActivity, ChatActivity::class.java).apply {
                        putExtra(ChatActivity.EXTRA_THREAD_ID, thread.id)
                        putExtra(ChatActivity.EXTRA_TITLE, thread.landlordName)
                        putExtra(ChatActivity.EXTRA_SUBTITLE, "${thread.houseName} • ${thread.roomName}")
                    }
                    startActivity(intent)
                }
                is AppResult.Error -> {
                    if (res.unauthorized || res.passwordChangeRequired) {
                        logoutToLogin(res.message)
                    } else {
                        Toast.makeText(this@TenantPortalActivity, res.message, Toast.LENGTH_LONG).show()
                    }
                }
            }
        }
    }

    private fun showBankTransferDialog(invoice: Invoice) {
        val house = currentHouse
        val bankName = house?.bankName.orEmpty().trim()
        val bankAccount = house?.bankAccountNumber.orEmpty().trim()
        val bankOwner = house?.bankAccountName.orEmpty().trim()
        val transferMemo = "TIENPHONG ${invoice.roomName} ${invoice.monthYear} HD${invoice.id}"

        val density = resources.displayMetrics.density
        val pad = (18 * density).toInt()
        val scroll = ScrollView(this)
        val container = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(pad, pad / 2, pad, pad / 2)
        }
        scroll.addView(container)

        val summary = buildString {
            append("Số tiền cần thanh toán: ${CurrencyUtils.formatVnd(invoice.totalAmount)}\n")
            append("Kỳ hóa đơn: ${invoice.monthYear} (${invoice.roomName})\n\n")
            if (bankAccount.isNotBlank()) {
                append("Ngân hàng: ${bankName.ifBlank { "Chuyển khoản ngân hàng" }}\n")
                append("Số tài khoản: $bankAccount\n")
                if (bankOwner.isNotBlank()) append("Chủ tài khoản: $bankOwner\n")
                append("Nội dung CK: $transferMemo")
            } else {
                append("Chủ trọ chưa cập nhật số tài khoản ngân hàng cho dãy trọ này.\n")
                append("Bạn có thể nhắn tin trực tiếp hoặc gọi điện cho chủ trọ để thanh toán.")
            }
        }

        val tvInfo = TextView(this).apply {
            text = summary
            textSize = 14f
        }
        container.addView(tvInfo)

        if (bankAccount.isNotBlank()) {
            runCatching {
                val qrContent = "BANK:$bankName|ACC:$bankAccount|NAME:$bankOwner|AMT:${invoice.totalAmount}|MEMO:$transferMemo"
                val sizePx = (200 * density).toInt()
                val bitmap = BarcodeEncoder().encodeBitmap(qrContent, BarcodeFormat.QR_CODE, sizePx, sizePx)
                val ivQr = ImageView(this).apply {
                    setImageBitmap(bitmap)
                    setPadding(0, (12 * density).toInt(), 0, (8 * density).toInt())
                }
                container.addView(ivQr)
            }
        }

        val builder = AlertDialog.Builder(this)
            .setTitle("Thanh toán chuyển khoản")
            .setView(scroll)
            .setNegativeButton("Đóng", null)
            .setNeutralButton("Nhắn báo chủ trọ") { _, _ -> openLandlordChat() }

        if (bankAccount.isNotBlank()) {
            builder.setPositiveButton("Sao chép STK") { _, _ ->
                val cm = getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
                cm.setPrimaryClip(ClipData.newPlainText("bank_account", bankAccount))
                Toast.makeText(this, "Đã sao chép STK: $bankAccount", Toast.LENGTH_SHORT).show()
            }
        }
        showTrackedDialog(builder.create())
    }

    private fun showTrackedDialog(dialog: AlertDialog) {
        activeDialog?.dismiss()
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

    private fun navigateToLandlordMain() {
        val intent = Intent(this, MainActivity::class.java)
        intent.flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK
        startActivity(intent)
        finish()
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
            val intent = Intent(this@TenantPortalActivity, LoginActivity::class.java)
            intent.flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK
            startActivity(intent)
            finish()
        }
    }

    companion object {
        private val ID_CARD_REGEX = Regex("^\\d{9}(\\d{3})?$")
    }
}
