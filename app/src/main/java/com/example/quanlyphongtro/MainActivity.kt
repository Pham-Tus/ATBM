package com.example.quanlyphongtro

import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.text.Editable
import android.text.TextWatcher
import android.view.LayoutInflater
import android.view.View
import android.widget.AdapterView
import android.widget.ArrayAdapter
import android.widget.CheckBox
import android.widget.EditText
import android.widget.ImageButton
import android.widget.ProgressBar
import android.widget.Spinner
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.lifecycle.lifecycleScope
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import com.example.quanlyphongtro.adapter.InvoiceAdapter
import com.example.quanlyphongtro.adapter.RoomAdapter
import com.example.quanlyphongtro.adapter.TenantAdapter
import com.example.quanlyphongtro.adapter.UserAdapter
import com.example.quanlyphongtro.data.BillingCalculator
import com.example.quanlyphongtro.data.QlptRepository
import com.example.quanlyphongtro.model.BillingSettings
import com.example.quanlyphongtro.model.DashboardStats
import com.example.quanlyphongtro.model.Invoice
import com.example.quanlyphongtro.model.Room
import com.example.quanlyphongtro.model.Tenant
import com.example.quanlyphongtro.model.UserAccount
import com.example.quanlyphongtro.reminder.OverdueMessage
import com.example.quanlyphongtro.reminder.OverdueNotifier
import com.example.quanlyphongtro.remote.AppResult
import com.example.quanlyphongtro.util.CurrencyUtils
import com.example.quanlyphongtro.util.PasswordPolicy
import com.example.quanlyphongtro.util.SessionManager
import com.example.quanlyphongtro.util.UiSecurity
import com.google.android.material.bottomnavigation.BottomNavigationView
import com.google.android.material.button.MaterialButton
import com.google.android.material.card.MaterialCardView
import com.google.android.material.chip.Chip
import com.google.android.material.chip.ChipGroup
import com.google.android.material.floatingactionbutton.ExtendedFloatingActionButton
import com.google.android.material.textfield.TextInputEditText
import com.google.android.material.textfield.TextInputLayout
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

class MainActivity : AppCompatActivity() {

    private lateinit var repository: QlptRepository
    private lateinit var sessionManager: SessionManager

    private lateinit var tvWelcomeUser: TextView
    private lateinit var tvRoleBadgeHeader: TextView
    private lateinit var btnHeaderLogout: ImageButton

    private lateinit var tvStatRooms: TextView
    private lateinit var tvStatTenants: TextView
    private lateinit var tvStatUnpaid: TextView
    private lateinit var etSearch: EditText
    private lateinit var chipGroupFilter: ChipGroup
    private lateinit var chipFilterAll: Chip
    private lateinit var chipFilterOption1: Chip
    private lateinit var chipFilterOption2: Chip
    private lateinit var chipFilterOverdue: Chip
    private lateinit var tvOverdueBanner: TextView

    private lateinit var cardAdminPanel: MaterialCardView
    private lateinit var tvAdminOccupancy: TextView
    private lateinit var pbOccupancy: ProgressBar
    private lateinit var tvAdminPaidTotal: TextView
    private lateinit var tvAdminDepositTotal: TextView
    private lateinit var tvAdminRateInfo: TextView
    private lateinit var btnAdminSettings: MaterialButton
    private lateinit var btnAdminChangePass: MaterialButton

    private lateinit var recyclerView: RecyclerView
    private lateinit var tvEmptyState: TextView
    private lateinit var fabAdd: ExtendedFloatingActionButton
    private lateinit var bottomNav: BottomNavigationView

    private lateinit var roomAdapter: RoomAdapter
    private lateinit var tenantAdapter: TenantAdapter
    private lateinit var invoiceAdapter: InvoiceAdapter
    private lateinit var userAdapter: UserAdapter

    private var currentTab: Int = R.id.nav_rooms

    // Bộ nhớ tạm trên RAM để tìm kiếm & lọc chip tức thì không giật UI
    private var currentAdmin: UserAccount? = null
    private var adminId: Long = -1L
    private var roomsList: List<Room> = emptyList()
    private var tenantsList: List<Tenant> = emptyList()
    private var formerTenantsList: List<Tenant> = emptyList()
    private var invoicesList: List<Invoice> = emptyList()
    private var usersList: List<UserAccount> = emptyList()
    private var currentSettings: BillingSettings = BillingSettings(
        electricRate = 3500L,
        waterRate = 15000L,
        serviceFee = 100000L,
        landlordPhone = ""
    )
    private var dashboardStats: DashboardStats = DashboardStats()

    private var isOfflineReadOnly: Boolean = false
    private var hasLoadedOnce: Boolean = false
    private var viewsInitialized: Boolean = false
    private var skipNextResume: Boolean = false
    private var isLoggingOut: Boolean = false
    private var isNavigatingToPortal: Boolean = false
    private var isOpeningTenantDetail: Boolean = false
    private val togglingUserIds = mutableSetOf<Long>()
    private val openDialogs = mutableSetOf<AlertDialog>()
    private var roomSheet: RoomSheet? = null
    private var reloadJob: Job? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        UiSecurity.protectScreen(this) // [YC 2] màn hình có CCCD, SĐT: chặn chụp màn hình
        repository = QlptRepository.getInstance(this)
        sessionManager = repository.sessionManager

        if (!sessionManager.hasSession()) {
            logoutToLogin()
            return
        }

        val cachedUser = sessionManager.getCachedUser()
        if (cachedUser != null) {
            if (cachedUser.mustChangePassword) {
                logoutToLogin()
                return
            }
            if (!cachedUser.isAdmin) {
                navigateToTenantPortal()
                return
            }
            currentAdmin = cachedUser
            adminId = cachedUser.id
        }

        setContentView(R.layout.activity_main)

        initViews(cachedUser)
        setupAdapters(adminId)
        setupListeners()

        viewsInitialized = true
        skipNextResume = true
        switchTab(R.id.nav_rooms)
        OverdueNotifier.requestPermissionIfNeeded(this)
        reloadAllData()
    }

    override fun onResume() {
        super.onResume()
        if (!viewsInitialized || isLoggingOut || isNavigatingToPortal) return
        if (skipNextResume) {
            skipNextResume = false
            return
        }
        if (!sessionManager.hasSession()) {
            logoutToLogin()
            return
        }
        reloadAllData()
    }

    override fun onDestroy() {
        dismissOpenDialogs()
        super.onDestroy()
    }

    private fun trackAndShow(dialog: AlertDialog, onDismiss: (() -> Unit)? = null) {
        openDialogs.add(dialog)
        dialog.setOnDismissListener {
            openDialogs.remove(dialog)
            onDismiss?.invoke()
        }
        dialog.show()
    }

    private fun dismissOpenDialogs() {
        val snapshot = openDialogs.toList()
        openDialogs.clear()
        snapshot.forEach { d ->
            if (d.isShowing) d.dismiss()
        }
        roomSheet?.dismiss()
    }

    /** Nếu lỗi là 401 hoặc 403 buộc đăng xuất/đổi mật khẩu -> điều hướng về LoginActivity ngay. */
    private fun handleAuthError(error: AppResult.Error): Boolean {
        if (error.unauthorized || error.passwordChangeRequired) {
            logoutToLogin(error.message)
            return true
        }
        return false
    }

    /** Tải song song toàn bộ dữ liệu quản trị từ Backend (có fallback SQLCipher cache chỉ đọc khi mất mạng). */
    private fun reloadAllData() {
        reloadJob?.cancel()
        reloadJob = lifecycleScope.launch {
            val (meRes, statsRes, settingsRes, roomsRes, tenantsRes, invoicesRes, usersRes, formerRes) = coroutineScope {
                val meDef = async { repository.fetchCurrentUser() }
                val statsDef = async { repository.getDashboardStats() }
                val settingsDef = async { repository.getSettings() }
                val roomsDef = async { repository.getRooms() }
                val tenantsDef = async { repository.getTenants() }
                val invoicesDef = async { repository.getInvoices() }
                val usersDef = async { repository.getUsers() }
                val formerDef = async { repository.getFormerTenants() }
                ReloadBundle(
                    me = meDef.await(),
                    stats = statsDef.await(),
                    settings = settingsDef.await(),
                    rooms = roomsDef.await(),
                    tenants = tenantsDef.await(),
                    invoices = invoicesDef.await(),
                    users = usersDef.await(),
                    former = formerDef.await()
                )
            }

            // Kiểm tra lỗi mất phiên / khóa tài khoản / bắt buộc đổi mật khẩu ở bất kỳ API nào
            val allResults: List<AppResult<*>> = listOf(meRes, statsRes, settingsRes, roomsRes, tenantsRes, invoicesRes, usersRes, formerRes)
            val authError = allResults.filterIsInstance<AppResult.Error>()
                .firstOrNull { it.unauthorized || it.passwordChangeRequired }
            if (authError != null) {
                logoutToLogin(authError.message)
                return@launch
            }

            // [YC 1] Xác thực lại vai trò & thông tin từ Server (PostgreSQL), không tin cache cục bộ
            if (meRes is AppResult.Success) {
                val liveUser = meRes.data
                if (liveUser.mustChangePassword) {
                    logoutToLogin("Bạn phải đổi mật khẩu trước khi tiếp tục")
                    return@launch
                }
                if (!liveUser.isAdmin) {
                    navigateToTenantPortal()
                    return@launch
                }
                currentAdmin = liveUser
                adminId = liveUser.id
                userAdapter.updateCurrentUserId(adminId)
                bindAdminHeader(liveUser)
            }

            var anyFromCache = false
            var firstError: AppResult.Error? = null

            when (statsRes) {
                is AppResult.Success -> {
                    dashboardStats = statsRes.data
                    if (statsRes.fromOfflineCache) anyFromCache = true
                }
                is AppResult.Error -> if (firstError == null) firstError = statsRes
            }

            when (settingsRes) {
                is AppResult.Success -> {
                    currentSettings = settingsRes.data
                    if (settingsRes.fromOfflineCache) anyFromCache = true
                }
                is AppResult.Error -> if (firstError == null) firstError = settingsRes
            }

            when (roomsRes) {
                is AppResult.Success -> {
                    roomsList = roomsRes.data
                    if (roomsRes.fromOfflineCache) anyFromCache = true
                }
                is AppResult.Error -> if (firstError == null) firstError = roomsRes
            }

            when (tenantsRes) {
                is AppResult.Success -> {
                    tenantsList = tenantsRes.data
                    if (tenantsRes.fromOfflineCache) anyFromCache = true
                }
                is AppResult.Error -> if (firstError == null) firstError = tenantsRes
            }

            when (invoicesRes) {
                is AppResult.Success -> {
                    invoicesList = invoicesRes.data
                    if (invoicesRes.fromOfflineCache) anyFromCache = true
                    // Chỉ gỡ thông báo khi Server xác nhận hết quá hạn, không gỡ khi tải lỗi
                    else if (invoicesList.none { it.isOverdue }) OverdueNotifier.clear(this@MainActivity)
                }
                is AppResult.Error -> if (firstError == null) firstError = invoicesRes
            }

            // Danh sách tài khoản không lưu cache ngoại tuyến vì nhạy cảm
            when (usersRes) {
                is AppResult.Success -> usersList = usersRes.data
                is AppResult.Error -> {
                    if (anyFromCache || usersRes.code == "NETWORK_ERROR") {
                        usersList = emptyList()
                    } else if (firstError == null) {
                        firstError = usersRes
                    }
                }
            }

            // Khách đã trả phòng không lưu cache ngoại tuyến
            when (formerRes) {
                is AppResult.Success -> formerTenantsList = formerRes.data
                is AppResult.Error -> {
                    formerTenantsList = emptyList()
                    if (!anyFromCache && formerRes.code != "NETWORK_ERROR" && firstError == null) firstError = formerRes
                }
            }

            val wasOffline = isOfflineReadOnly
            isOfflineReadOnly = anyFromCache
            if (anyFromCache) {
                if (!wasOffline || !hasLoadedOnce) {
                    Toast.makeText(
                        this@MainActivity,
                        "Đang xem dữ liệu ngoại tuyến (chỉ đọc) — Không kết nối được máy chủ",
                        Toast.LENGTH_LONG
                    ).show()
                }
            } else if (firstError != null) {
                Toast.makeText(this@MainActivity, firstError.message, Toast.LENGTH_LONG).show()
            }

            hasLoadedOnce = true
            updateDashboard()
            refreshCurrentTab()
            refreshRoomSheet()
        }
    }

    /** Hộp thoại bắt buộc nhập lý do cho các thao tác được ghi Audit Log và gửi API bất đồng bộ. */
    private fun askReasonAndExecute(
        title: String,
        hintText: String,
        action: suspend (reason: String) -> AppResult<*>,
        onSuccess: () -> Unit
    ) {
        val input = EditText(this).apply {
            hint = hintText
            setPadding(48, 36, 48, 36)
        }
        val dialog = AlertDialog.Builder(this)
            .setTitle(title)
            .setMessage("Thao tác này được ghi vào nhật ký kiểm toán (người thực hiện, thời gian, giá trị cũ/mới).")
            .setView(input)
            .setPositiveButton("Xác nhận", null)
            .setNegativeButton("Hủy", null)
            .create()

        dialog.setOnShowListener {
            val btnPositive = dialog.getButton(AlertDialog.BUTTON_POSITIVE)
            val btnNegative = dialog.getButton(AlertDialog.BUTTON_NEGATIVE)

            btnPositive.setOnClickListener {
                val reason = input.text.toString().trim()
                if (reason.length < 5) {
                    input.error = "Tối thiểu 5 ký tự"
                    return@setOnClickListener
                }
                btnPositive.isEnabled = false
                btnNegative.isEnabled = false
                lifecycleScope.launch {
                    try {
                        when (val result = action(reason)) {
                            is AppResult.Success -> {
                                dialog.dismiss()
                                onSuccess()
                            }
                            is AppResult.Error -> {
                                if (handleAuthError(result)) {
                                    dialog.dismiss()
                                } else {
                                    Toast.makeText(this@MainActivity, result.message, Toast.LENGTH_LONG).show()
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
        trackAndShow(dialog)
    }

    /** Hộp thoại xác nhận dùng chung có khóa nút chống bấm đúp khi đang gọi API. */
    private fun showConfirmAndExecute(
        title: String,
        message: String,
        positiveLabel: String,
        action: suspend () -> AppResult<*>,
        successMessage: String
    ) {
        val dialog = AlertDialog.Builder(this)
            .setTitle(title)
            .setMessage(message)
            .setPositiveButton(positiveLabel, null)
            .setNegativeButton("Hủy", null)
            .create()

        dialog.setOnShowListener {
            val btnPositive = dialog.getButton(AlertDialog.BUTTON_POSITIVE)
            val btnNegative = dialog.getButton(AlertDialog.BUTTON_NEGATIVE)

            btnPositive.setOnClickListener {
                btnPositive.isEnabled = false
                btnNegative.isEnabled = false
                lifecycleScope.launch {
                    try {
                        when (val result = action()) {
                            is AppResult.Success -> {
                                dialog.dismiss()
                                Toast.makeText(this@MainActivity, successMessage, Toast.LENGTH_SHORT).show()
                                reloadAllData()
                            }
                            is AppResult.Error -> {
                                if (handleAuthError(result)) {
                                    dialog.dismiss()
                                } else {
                                    Toast.makeText(this@MainActivity, result.message, Toast.LENGTH_LONG).show()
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
        trackAndShow(dialog)
    }

    private fun initViews(currentUser: UserAccount?) {
        tvWelcomeUser = findViewById(R.id.tvWelcomeUser)
        tvRoleBadgeHeader = findViewById(R.id.tvRoleBadgeHeader)
        btnHeaderLogout = findViewById(R.id.btnHeaderLogout)

        tvStatRooms = findViewById(R.id.tvStatRooms)
        tvStatTenants = findViewById(R.id.tvStatTenants)
        tvStatUnpaid = findViewById(R.id.tvStatUnpaid)
        etSearch = findViewById(R.id.etSearch)
        chipGroupFilter = findViewById(R.id.chipGroupFilter)
        chipFilterAll = findViewById(R.id.chipFilterAll)
        chipFilterOption1 = findViewById(R.id.chipFilterOption1)
        chipFilterOption2 = findViewById(R.id.chipFilterOption2)
        chipFilterOverdue = findViewById(R.id.chipFilterOverdue)
        tvOverdueBanner = findViewById(R.id.tvOverdueBanner)

        cardAdminPanel = findViewById(R.id.cardAdminPanel)
        tvAdminOccupancy = findViewById(R.id.tvAdminOccupancy)
        pbOccupancy = findViewById(R.id.pbOccupancy)
        tvAdminPaidTotal = findViewById(R.id.tvAdminPaidTotal)
        tvAdminDepositTotal = findViewById(R.id.tvAdminDepositTotal)
        tvAdminRateInfo = findViewById(R.id.tvAdminRateInfo)
        btnAdminSettings = findViewById(R.id.btnAdminSettings)
        btnAdminChangePass = findViewById(R.id.btnAdminChangePass)

        recyclerView = findViewById(R.id.recyclerView)
        tvEmptyState = findViewById(R.id.tvEmptyState)
        fabAdd = findViewById(R.id.fabAdd)
        bottomNav = findViewById(R.id.bottomNav)

        if (currentUser != null) {
            bindAdminHeader(currentUser)
        } else {
            tvWelcomeUser.text = "Xin chào, Quản trị viên"
            tvRoleBadgeHeader.text = "ADMIN"
        }

        recyclerView.layoutManager = LinearLayoutManager(this)
    }

    private fun bindAdminHeader(user: UserAccount) {
        tvWelcomeUser.text = "Xin chào, ${user.fullName} (@${user.username})"
        tvRoleBadgeHeader.text = "ADMIN"
    }

    private fun setupAdapters(currentUserId: Long) {
        roomAdapter = RoomAdapter(rooms = emptyList(), onClick = { room -> showRoomSheet(room) })

        tenantAdapter = TenantAdapter(
            tenants = emptyList(),
            onCall = { tenant -> dialPhone(tenant.phone) },
            onEdit = { tenant -> openEditTenantDialog(tenant) },
            onDelete = { tenant -> confirmDeleteTenant(tenant) }
        )

        invoiceAdapter = createInvoiceAdapter()

        userAdapter = UserAdapter(
            users = emptyList(),
            currentUserId = currentUserId,
            onResetPassword = { user -> showResetUserPasswordDialog(user) },
            onToggleLock = { user -> toggleUserLock(user) },
            onEdit = { user -> showAdminUserDialog(user) },
            onDelete = { user -> confirmDeleteUser(user) }
        )
    }

    /** Dùng chung cho tab Hóa đơn và mục Hóa đơn của từng phòng. */
    private fun createInvoiceAdapter() = InvoiceAdapter(
        invoices = emptyList(),
        readOnly = false,
        onTogglePaid = { invoice ->
            // [YC 3] Không còn "toggle" trạng thái tự do: xác nhận thủ công bắt buộc ghi chú + audit log ở Server
            if (!invoice.isPaid) {
                askReasonAndExecute(
                    title = "Xác nhận đã thu tiền mặt",
                    hintText = "Ghi chú (VD: Đã nhận tiền mặt ngày 05/12)",
                    action = { reason -> repository.confirmManualPayment(invoice.id, reason) },
                    onSuccess = {
                        Toast.makeText(this, "Đã xác nhận thu tiền!", Toast.LENGTH_SHORT).show()
                        reloadAllData()
                    }
                )
            } else {
                askReasonAndExecute(
                    title = "Hủy xác nhận thanh toán",
                    hintText = "Lý do hủy (VD: Bấm nhầm phòng)",
                    action = { reason -> repository.revertManualPayment(invoice.id, reason) },
                    onSuccess = {
                        Toast.makeText(this, "Đã chuyển về chưa thu!", Toast.LENGTH_SHORT).show()
                        reloadAllData()
                    }
                )
            }
        },
        onEdit = { invoice -> showInvoiceDialog(invoice = invoice) },
        onDelete = { invoice -> confirmDeleteInvoice(invoice) },
        onOpenDocument = { invoice -> startActivity(InvoiceActivity.intent(this, invoice.id)) }
    )

    private fun showRoomSheet(room: Room) {
        if (roomSheet != null) return
        roomSheet = RoomSheet(
            activity = this,
            room = room,
            tenants = tenantsList.filter { it.roomId == room.id },
            invoices = invoicesList.filter { it.roomId == room.id },
            invoiceAdapter = createInvoiceAdapter(),
            actions = RoomSheet.Actions(
                createInvoice = { showInvoiceDialog(invoice = null, preselectedRoomId = it.id) },
                openChat = { startActivity(ChatActivity.forLandlord(this, it)) },
                addTenant = { showTenantDialog(tenant = null, preselectedRoomId = it.id) },
                editRoom = { showRoomDialog(it) },
                checkoutRoom = { confirmCheckoutRoom(it) },
                deleteRoom = { confirmDeleteRoom(it) }
            ),
            onDismiss = { roomSheet = null }
        ).also { it.show() }
    }

    private fun refreshRoomSheet() {
        val sheet = roomSheet ?: return
        val room = roomsList.firstOrNull { it.id == sheet.roomId }
        if (room == null) {
            sheet.dismiss()
        } else {
            sheet.update(room, tenantsList.filter { it.roomId == room.id }, invoicesList.filter { it.roomId == room.id })
        }
    }

    private fun setupListeners() {
        bottomNav.setOnItemSelectedListener { item ->
            switchTab(item.itemId)
            true
        }

        etSearch.addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) {}
            override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) {
                refreshCurrentTab()
            }
            override fun afterTextChanged(s: Editable?) {}
        })

        chipGroupFilter.setOnCheckedStateChangeListener { _, _ ->
            refreshCurrentTab()
        }

        tvOverdueBanner.setOnClickListener {
            etSearch.text.clear()
            bottomNav.selectedItemId = R.id.nav_invoices
            chipFilterOverdue.isChecked = true
        }

        fabAdd.setOnClickListener {
            when (currentTab) {
                R.id.nav_rooms -> showRoomDialog(null)
                R.id.nav_tenants -> showTenantDialog(null)
                R.id.nav_invoices -> showInvoiceDialog(null)
                R.id.nav_admin -> showAdminUserDialog(null)
            }
        }

        btnAdminSettings.setOnClickListener {
            showSystemSettingsDialog()
        }

        btnAdminChangePass.setOnClickListener {
            showChangeOwnPasswordDialog()
        }

        btnHeaderLogout.setOnClickListener {
            AlertDialog.Builder(this)
                .setTitle("Đăng xuất")
                .setMessage("Bạn có chắc muốn đăng xuất khỏi phiên Quản trị viên?")
                .setPositiveButton("Đăng xuất") { _, _ -> logoutToLogin() }
                .setNegativeButton("Hủy", null)
                .show()
        }
    }

    private fun switchTab(tabId: Int) {
        currentTab = tabId
        chipFilterAll.visibility = if (tabId == R.id.nav_tenants) View.GONE else View.VISIBLE
        chipFilterOverdue.visibility = if (tabId == R.id.nav_invoices) View.VISIBLE else View.GONE
        if (tabId == R.id.nav_tenants) chipFilterOption1.isChecked = true else chipFilterAll.isChecked = true

        when (tabId) {
            R.id.nav_rooms -> {
                cardAdminPanel.visibility = View.GONE
                recyclerView.adapter = roomAdapter
                etSearch.hint = "Tìm theo tên phòng, khách thuê, tiện ích..."
                chipGroupFilter.visibility = View.VISIBLE
                chipFilterOption1.text = "Chưa thuê"
                chipFilterOption2.text = "Đã thuê"
                fabAdd.text = "Thêm phòng"
            }
            R.id.nav_tenants -> {
                cardAdminPanel.visibility = View.GONE
                recyclerView.adapter = tenantAdapter
                etSearch.hint = "Tìm theo tên khách, SĐT, CCCD, phòng..."
                chipGroupFilter.visibility = View.VISIBLE
                chipFilterOption1.text = "Đang ở"
                chipFilterOption2.text = "Đã trả phòng"
                fabAdd.text = "Thêm khách thuê"
            }
            R.id.nav_invoices -> {
                cardAdminPanel.visibility = View.GONE
                recyclerView.adapter = invoiceAdapter
                etSearch.hint = "Tìm theo phòng, khách thuê, tháng/năm..."
                chipGroupFilter.visibility = View.VISIBLE
                chipFilterOption1.text = "Chưa thu"
                chipFilterOption2.text = "Đã thu"
                fabAdd.text = "Lập hóa đơn"
            }
            R.id.nav_admin -> {
                cardAdminPanel.visibility = View.VISIBLE
                recyclerView.adapter = userAdapter
                etSearch.hint = "Tìm tài khoản theo tên, @username, SĐT..."
                chipGroupFilter.visibility = View.VISIBLE
                chipFilterOption1.text = "Quản trị viên"
                chipFilterOption2.text = "Khách thuê"
                fabAdd.text = "Tạo tài khoản"
            }
        }
        refreshCurrentTab()
    }

    private fun updateDashboard() {
        val stats = dashboardStats
        tvStatRooms.text = "${stats.availableRooms} / ${stats.totalRooms} phòng"
        tvStatTenants.text = "${stats.occupiedRooms} phòng (${stats.totalTenants} khách)"
        tvStatUnpaid.text = CurrencyUtils.formatVnd(stats.unpaidAmount)

        tvAdminOccupancy.text = "Lấp đầy: ${stats.occupancyPercent}% (${stats.occupiedRooms}/${stats.totalRooms})"
        pbOccupancy.progress = stats.occupancyPercent
        tvAdminPaidTotal.text = CurrencyUtils.formatVnd(stats.paidAmount)
        tvAdminDepositTotal.text = CurrencyUtils.formatVnd(stats.totalDeposit)
        val overdue = OverdueMessage.forLandlord(invoicesList)
        tvOverdueBanner.visibility = if (overdue != null) View.VISIBLE else View.GONE
        tvOverdueBanner.text = overdue?.let { "⚠ ${it.title}\n${it.body}" }.orEmpty()

        // Báo có tin nhắn mới ngay ở tab Phòng; số tin của từng phòng nằm ở mục Chat của phòng
        val unread = tenantsList.sumOf { it.unreadMessages }
        if (unread > 0) {
            bottomNav.getOrCreateBadge(R.id.nav_rooms).number = unread
        } else {
            bottomNav.removeBadge(R.id.nav_rooms)
        }

        val settings = currentSettings
        tvAdminRateInfo.text = "Đơn giá mặc định: Điện ${CurrencyUtils.formatVnd(settings.electricRate)}/kWh • Nước ${CurrencyUtils.formatVnd(settings.waterRate)}/m³"
    }

    private fun refreshCurrentTab() {
        val query = etSearch.text.toString().trim().lowercase(Locale.getDefault())
        val checkedChipId = chipGroupFilter.checkedChipId

        when (currentTab) {
            R.id.nav_rooms -> {
                var list = roomsList
                if (checkedChipId == R.id.chipFilterOption1) {
                    list = list.filter { !it.isOccupied }
                } else if (checkedChipId == R.id.chipFilterOption2) {
                    list = list.filter { it.isOccupied }
                }
                if (query.isNotEmpty()) {
                    list = list.filter {
                        it.name.lowercase().contains(query) ||
                            (it.tenantName?.lowercase()?.contains(query) == true) ||
                            it.description.lowercase().contains(query)
                    }
                }
                roomAdapter.submitList(list)
                updateEmptyState(list.isEmpty(), "Không tìm thấy phòng trọ nào.")
            }

            R.id.nav_tenants -> {
                val showFormer = checkedChipId == R.id.chipFilterOption2
                var list = if (showFormer) formerTenantsList else tenantsList
                if (query.isNotEmpty()) {
                    list = list.filter {
                        it.fullName.lowercase().contains(query) ||
                            it.phone.lowercase().contains(query) ||
                            it.idCard.lowercase().contains(query) ||
                            it.roomName.lowercase().contains(query) ||
                            it.hometown.lowercase().contains(query)
                    }
                }
                tenantAdapter.submitList(list)
                val emptyMsg = when {
                    showFormer && isOfflineReadOnly -> "Chế độ ngoại tuyến — Không thể tải khách đã trả phòng."
                    showFormer -> "Chưa có khách nào trả phòng."
                    else -> "Chưa có khách thuê nào."
                }
                updateEmptyState(list.isEmpty(), emptyMsg)
            }

            R.id.nav_invoices -> {
                var list = invoicesList
                if (checkedChipId == R.id.chipFilterOption1) {
                    list = list.filter { !it.isPaid }
                } else if (checkedChipId == R.id.chipFilterOption2) {
                    list = list.filter { it.isPaid }
                } else if (checkedChipId == R.id.chipFilterOverdue) {
                    list = list.filter { it.isOverdue }.sortedByDescending { it.overdueDays }
                }
                if (query.isNotEmpty()) {
                    list = list.filter {
                        it.roomName.lowercase().contains(query) ||
                            it.tenantName.lowercase().contains(query) ||
                            it.monthYear.lowercase().contains(query)
                    }
                }
                invoiceAdapter.submitList(list)
                val emptyMsg = if (checkedChipId == R.id.chipFilterOverdue) "Không có hóa đơn quá hạn." else "Chưa có hóa đơn nào."
                updateEmptyState(list.isEmpty(), emptyMsg)
            }

            R.id.nav_admin -> {
                var list = usersList
                if (checkedChipId == R.id.chipFilterOption1) {
                    list = list.filter { it.isAdmin }
                } else if (checkedChipId == R.id.chipFilterOption2) {
                    list = list.filter { !it.isAdmin }
                }
                if (query.isNotEmpty()) {
                    list = list.filter {
                        it.fullName.lowercase().contains(query) ||
                            it.username.lowercase().contains(query) ||
                            it.phone.lowercase().contains(query) ||
                            (it.roomName?.lowercase()?.contains(query) == true)
                    }
                }
                userAdapter.submitList(list)
                val emptyMsg = if (usersList.isEmpty() && isOfflineReadOnly) {
                    "Chế độ ngoại tuyến chỉ đọc — Không thể tải danh sách tài khoản."
                } else {
                    "Không tìm thấy tài khoản nào."
                }
                updateEmptyState(list.isEmpty(), emptyMsg)
            }
        }
    }

    private fun updateEmptyState(isEmpty: Boolean, message: String) {
        if (isEmpty) {
            tvEmptyState.visibility = View.VISIBLE
            tvEmptyState.text = message
        } else {
            tvEmptyState.visibility = View.GONE
        }
    }

    // ==================== DIALOG QUẢN TRỊ TÀI KHOẢN (ADMIN) ====================
    private fun toggleUserLock(user: UserAccount) {
        if (!togglingUserIds.add(user.id)) return
        val newActive = !user.isActive
        lifecycleScope.launch {
            try {
                when (val result = repository.toggleUserActive(user.id, newActive)) {
                    is AppResult.Success -> {
                        val statusMsg = if (newActive) "Đã mở khóa @${user.username}" else "Đã khóa @${user.username}"
                        Toast.makeText(this@MainActivity, statusMsg, Toast.LENGTH_SHORT).show()
                        reloadAllData()
                    }
                    is AppResult.Error -> {
                        if (!handleAuthError(result)) {
                            Toast.makeText(this@MainActivity, result.message, Toast.LENGTH_LONG).show()
                        }
                    }
                }
            } finally {
                togglingUserIds.remove(user.id)
            }
        }
    }

    private fun showAdminUserDialog(existingUser: UserAccount?) {
        val view = LayoutInflater.from(this).inflate(R.layout.dialog_user_admin, null)
        val etFullName = view.findViewById<TextInputEditText>(R.id.etAdminUserFullName)
        val etUsername = view.findViewById<TextInputEditText>(R.id.etAdminUsername)
        val tilPassword = view.findViewById<TextInputLayout>(R.id.tilAdminPassword)
        val etPassword = view.findViewById<TextInputEditText>(R.id.etAdminPassword)
        val etPhone = view.findViewById<TextInputEditText>(R.id.etAdminUserPhone)
        val spinnerRole = view.findViewById<Spinner>(R.id.spinnerAdminUserRole)
        val spinnerRoom = view.findViewById<Spinner>(R.id.spinnerAdminUserRoom)
        val cbActive = view.findViewById<CheckBox>(R.id.cbAdminUserActive)

        val roleOptions = listOf("Khách thuê (USER)", "Quản trị viên (ADMIN)")
        spinnerRole.adapter = ArrayAdapter(this, android.R.layout.simple_spinner_dropdown_item, roleOptions)

        val rooms = roomsList
        val roomOptions = mutableListOf("-- Không gắn phòng --")
        roomOptions.addAll(rooms.map { "${it.name} (${if (it.isOccupied) "Đang thuê" else "Trống"})" })
        spinnerRoom.adapter = ArrayAdapter(this, android.R.layout.simple_spinner_dropdown_item, roomOptions)

        if (existingUser != null) {
            etFullName.setText(existingUser.fullName)
            etUsername.setText(existingUser.username)
            etUsername.isEnabled = false
            tilPassword.visibility = View.GONE
            etPhone.setText(existingUser.phone)
            spinnerRole.setSelection(if (existingUser.isAdmin) 1 else 0)
            val roomIdx = rooms.indexOfFirst { it.id == existingUser.roomId }
            spinnerRoom.setSelection(if (roomIdx >= 0) roomIdx + 1 else 0)
            cbActive.isChecked = existingUser.isActive
            if (existingUser.id == adminId) {
                cbActive.isEnabled = false
                spinnerRole.isEnabled = false
            }
        }
        // [YC 1] Không điền sẵn mật khẩu mặc định; tài khoản mới do Admin tạo sẽ bị buộc đổi mật khẩu khi đăng nhập

        val dialog = AlertDialog.Builder(this)
            .setTitle(if (existingUser == null) "Tạo tài khoản mới" else "Cập nhật @${existingUser.username}")
            .setView(view)
            .setPositiveButton("Lưu", null)
            .setNegativeButton("Hủy", null)
            .create()

        dialog.setOnShowListener {
            val btnPositive = dialog.getButton(AlertDialog.BUTTON_POSITIVE)
            val btnNegative = dialog.getButton(AlertDialog.BUTTON_NEGATIVE)

            btnPositive.setOnClickListener {
                val fullName = etFullName.text?.toString()?.trim().orEmpty()
                val username = etUsername.text?.toString()?.trim().orEmpty()
                val password = etPassword.text?.toString().orEmpty()
                val phone = etPhone.text?.toString()?.trim().orEmpty()
                val role = if (spinnerRole.selectedItemPosition == 1) UserAccount.ROLE_ADMIN else UserAccount.ROLE_USER
                val selectedRoomId = if (spinnerRoom.selectedItemPosition > 0) {
                    rooms[spinnerRoom.selectedItemPosition - 1].id
                } else null

                if (fullName.isEmpty()) {
                    etFullName.error = "Nhập họ tên"
                    return@setOnClickListener
                }

                if (existingUser == null) {
                    if (username.length < 3 || username.contains(" ")) {
                        etUsername.error = "Tên đăng nhập tối thiểu 3 ký tự, không khoảng trắng"
                        return@setOnClickListener
                    }
                    PasswordPolicy.validate(password)?.let {
                        etPassword.error = it
                        etPassword.requestFocus()
                        return@setOnClickListener
                    }
                }

                btnPositive.isEnabled = false
                btnNegative.isEnabled = false
                lifecycleScope.launch {
                    try {
                        val result = if (existingUser == null) {
                            repository.createUser(
                                username = username,
                                password = password,
                                fullName = fullName,
                                phone = phone,
                                role = role,
                                roomId = selectedRoomId,
                                isActive = cbActive.isChecked
                            )
                        } else {
                            repository.updateUser(
                                id = existingUser.id,
                                fullName = fullName,
                                phone = phone,
                                role = role,
                                roomId = selectedRoomId,
                                isActive = cbActive.isChecked
                            )
                        }

                        when (result) {
                            is AppResult.Success -> {
                                if (existingUser == null) {
                                    Toast.makeText(this@MainActivity, "Đã tạo tài khoản @$username", Toast.LENGTH_SHORT).show()
                                } else {
                                    if (existingUser.id == adminId) {
                                        currentAdmin = result.data
                                        bindAdminHeader(result.data)
                                    }
                                    Toast.makeText(this@MainActivity, "Đã cập nhật @${existingUser.username}", Toast.LENGTH_SHORT).show()
                                }
                                dialog.dismiss()
                                reloadAllData()
                            }
                            is AppResult.Error -> {
                                if (handleAuthError(result)) {
                                    dialog.dismiss()
                                } else {
                                    if (existingUser == null && result.code == "CONFLICT" && result.message.contains("Tên đăng nhập", ignoreCase = true)) {
                                        etUsername.error = result.message
                                        etUsername.requestFocus()
                                    }
                                    Toast.makeText(this@MainActivity, result.message, Toast.LENGTH_LONG).show()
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
        trackAndShow(dialog)
    }

    private fun showResetUserPasswordDialog(user: UserAccount) {
        val input = EditText(this).apply {
            hint = "Mật khẩu tạm (≥ 8 ký tự, có chữ và số)"
            setPadding(48, 36, 48, 36)
        }

        val dialog = AlertDialog.Builder(this)
            .setTitle("Đặt lại mật khẩu @${user.username}")
            .setMessage("Nhập mật khẩu mới cho tài khoản ${user.fullName}:")
            .setView(input)
            .setPositiveButton("Đặt lại", null)
            .setNegativeButton("Hủy", null)
            .create()

        dialog.setOnShowListener {
            val btnPositive = dialog.getButton(AlertDialog.BUTTON_POSITIVE)
            val btnNegative = dialog.getButton(AlertDialog.BUTTON_NEGATIVE)

            btnPositive.setOnClickListener {
                val newPass = input.text.toString().trim()
                val error = PasswordPolicy.validate(newPass)
                if (error != null) {
                    input.error = error
                    return@setOnClickListener
                }

                btnPositive.isEnabled = false
                btnNegative.isEnabled = false
                lifecycleScope.launch {
                    try {
                        when (val result = repository.resetUserPassword(user.id, newPass)) {
                            is AppResult.Success -> {
                                dialog.dismiss()
                                Toast.makeText(
                                    this@MainActivity,
                                    "Đã đặt lại mật khẩu. @${user.username} phải đổi mật khẩu ở lần đăng nhập tới.",
                                    Toast.LENGTH_LONG
                                ).show()
                                reloadAllData()
                            }
                            is AppResult.Error -> {
                                if (handleAuthError(result)) {
                                    dialog.dismiss()
                                } else {
                                    Toast.makeText(this@MainActivity, result.message, Toast.LENGTH_LONG).show()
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
        trackAndShow(dialog)
    }

    private fun confirmDeleteUser(user: UserAccount) {
        showConfirmAndExecute(
            title = "Xóa tài khoản @${user.username}",
            message = "Bạn có chắc muốn xóa tài khoản của ${user.fullName}? Thao tác này không xóa dữ liệu phòng trọ hay hóa đơn.",
            positiveLabel = "Xóa",
            action = { repository.deleteUser(user.id) },
            successMessage = "Đã xóa @${user.username}"
        )
    }

    private fun showSystemSettingsDialog() {
        val view = LayoutInflater.from(this).inflate(R.layout.dialog_system_settings, null)
        val etElectric = view.findViewById<TextInputEditText>(R.id.etSettingElectricRate)
        val etWater = view.findViewById<TextInputEditText>(R.id.etSettingWaterRate)
        val etService = view.findViewById<TextInputEditText>(R.id.etSettingServiceFee)
        val etHotline = view.findViewById<TextInputEditText>(R.id.etSettingLandlordPhone)

        view.findViewById<View>(R.id.btnSettingBankAccount).setOnClickListener { BankAccountDialog.show(this, repository) }

        // [YC 3] Đơn giá lưu trên Backend PostgreSQL, mọi thay đổi được ghi audit log
        val current = currentSettings
        etElectric.setText(current.electricRate.toString())
        etWater.setText(current.waterRate.toString())
        etService.setText(current.serviceFee.toString())
        etHotline.setText(current.landlordPhone)

        val dialog = AlertDialog.Builder(this)
            .setTitle("Cấu hình đơn giá & Liên hệ")
            .setView(view)
            .setPositiveButton("Lưu cấu hình", null)
            .setNegativeButton("Hủy", null)
            .create()

        dialog.setOnShowListener {
            val btnPositive = dialog.getButton(AlertDialog.BUTTON_POSITIVE)
            val btnNegative = dialog.getButton(AlertDialog.BUTTON_NEGATIVE)

            btnPositive.setOnClickListener {
                val electricRate = etElectric.text?.toString()?.trim()?.toLongOrNull()
                val waterRate = etWater.text?.toString()?.trim()?.toLongOrNull()
                val serviceFee = etService.text?.toString()?.trim()?.toLongOrNull()
                val hotline = etHotline.text?.toString()?.trim().orEmpty()

                if (electricRate == null || electricRate < 0) {
                    etElectric.error = "Đơn giá điện không hợp lệ"
                    return@setOnClickListener
                }
                if (waterRate == null || waterRate < 0) {
                    etWater.error = "Đơn giá nước không hợp lệ"
                    return@setOnClickListener
                }
                if (serviceFee == null || serviceFee < 0) {
                    etService.error = "Phí dịch vụ không hợp lệ"
                    return@setOnClickListener
                }

                val updated = current.copy(
                    electricRate = electricRate,
                    waterRate = waterRate,
                    serviceFee = serviceFee,
                    landlordPhone = hotline.ifEmpty { current.landlordPhone }
                )

                btnPositive.isEnabled = false
                btnNegative.isEnabled = false
                lifecycleScope.launch {
                    try {
                        when (val result = repository.updateSettings(updated)) {
                            is AppResult.Success -> {
                                currentSettings = result.data
                                updateDashboard()
                                Toast.makeText(this@MainActivity, "Đã lưu cấu hình hệ thống!", Toast.LENGTH_SHORT).show()
                                dialog.dismiss()
                                reloadAllData()
                            }
                            is AppResult.Error -> {
                                if (handleAuthError(result)) {
                                    dialog.dismiss()
                                } else {
                                    Toast.makeText(this@MainActivity, result.message, Toast.LENGTH_LONG).show()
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
        trackAndShow(dialog)
    }

    private fun showChangeOwnPasswordDialog() {
        val view = LayoutInflater.from(this).inflate(R.layout.dialog_change_password, null)
        val etOld = view.findViewById<TextInputEditText>(R.id.etOldPass)
        val etNew = view.findViewById<TextInputEditText>(R.id.etNewPass)
        val etConfirm = view.findViewById<TextInputEditText>(R.id.etConfirmNewPass)

        val dialog = AlertDialog.Builder(this)
            .setTitle("Đổi mật khẩu Quản trị viên")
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
                                Toast.makeText(this@MainActivity, "Đổi mật khẩu thành công!", Toast.LENGTH_SHORT).show()
                                dialog.dismiss()
                            }
                            is AppResult.Error -> {
                                if (handleAuthError(result)) {
                                    dialog.dismiss()
                                } else if (result.code == "INVALID_OLD_PASSWORD") {
                                    etOld.error = result.message
                                    etOld.requestFocus()
                                } else {
                                    Toast.makeText(this@MainActivity, result.message, Toast.LENGTH_LONG).show()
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
        trackAndShow(dialog)
    }

    private fun navigateToTenantPortal() {
        if (isNavigatingToPortal || isLoggingOut) return
        isNavigatingToPortal = true
        reloadJob?.cancel()
        dismissOpenDialogs()
        lifecycleScope.launch {
            repository.clearCacheAndBackups()
            val intent = Intent(this@MainActivity, TenantPortalActivity::class.java)
            intent.flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK
            startActivity(intent)
            finish()
        }
    }

    private fun logoutToLogin(message: String? = null) {
        if (isLoggingOut) return
        isLoggingOut = true
        reloadJob?.cancel()
        dismissOpenDialogs()

        if (!message.isNullOrBlank()) {
            Toast.makeText(this, message, Toast.LENGTH_LONG).show()
        }

        lifecycleScope.launch {
            repository.logout()
            val intent = Intent(this@MainActivity, LoginActivity::class.java)
            intent.flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK
            startActivity(intent)
            finish()
        }
    }

    // ==================== DIALOG PHÒNG TRỌ ====================
    private fun showRoomDialog(room: Room?) {
        val view = LayoutInflater.from(this).inflate(R.layout.dialog_room, null)
        val etName = view.findViewById<TextInputEditText>(R.id.etRoomName)
        val etPrice = view.findViewById<TextInputEditText>(R.id.etRoomPrice)
        val etArea = view.findViewById<TextInputEditText>(R.id.etRoomArea)
        val etDesc = view.findViewById<TextInputEditText>(R.id.etRoomDesc)
        val cbOccupied = view.findViewById<CheckBox>(R.id.cbRoomOccupied)

        if (room != null) {
            etName.setText(room.name)
            etPrice.setText(room.price.toString())
            etArea.setText(room.area.toString())
            etDesc.setText(room.description)
            cbOccupied.isChecked = room.isOccupied
        } else {
            etArea.setText("20")
            etPrice.setText("2500000")
        }

        val dialog = AlertDialog.Builder(this)
            .setTitle(if (room == null) "Thêm phòng trọ mới" else "Cập nhật ${room.name}")
            .setView(view)
            .setPositiveButton("Lưu", null)
            .setNegativeButton("Hủy", null)
            .create()

        dialog.setOnShowListener {
            val btnPositive = dialog.getButton(AlertDialog.BUTTON_POSITIVE)
            val btnNegative = dialog.getButton(AlertDialog.BUTTON_NEGATIVE)

            btnPositive.setOnClickListener {
                val name = etName.text?.toString()?.trim().orEmpty()
                val price = etPrice.text?.toString()?.trim()?.toLongOrNull() ?: 0L
                val area = etArea.text?.toString()?.trim()?.toDoubleOrNull() ?: 0.0
                val desc = etDesc.text?.toString()?.trim().orEmpty()
                val status = if (cbOccupied.isChecked) Room.STATUS_OCCUPIED else Room.STATUS_AVAILABLE

                if (name.isEmpty()) {
                    etName.error = "Vui lòng nhập tên phòng"
                    return@setOnClickListener
                }
                if (price <= 0) {
                    etPrice.error = "Vui lòng nhập giá thuê hợp lệ"
                    return@setOnClickListener
                }

                btnPositive.isEnabled = false
                btnNegative.isEnabled = false
                lifecycleScope.launch {
                    try {
                        val result = if (room == null) {
                            repository.createRoom(name, price, area, status, desc)
                        } else {
                            repository.updateRoom(room.id, name, price, area, status, desc)
                        }
                        when (result) {
                            is AppResult.Success -> {
                                val msg = if (room == null) "Đã thêm $name" else "Đã cập nhật $name"
                                Toast.makeText(this@MainActivity, msg, Toast.LENGTH_SHORT).show()
                                dialog.dismiss()
                                reloadAllData()
                            }
                            is AppResult.Error -> {
                                if (handleAuthError(result)) {
                                    dialog.dismiss()
                                } else {
                                    Toast.makeText(this@MainActivity, result.message, Toast.LENGTH_LONG).show()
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
        trackAndShow(dialog)
    }

    /** Cảnh báo công nợ trước khi trả phòng; rỗng nếu phòng không còn hóa đơn chưa thu. */
    private fun unpaidWarning(roomId: Long): String {
        val unpaid = invoicesList.filter { it.roomId == roomId && !it.isPaid }
        if (unpaid.isEmpty()) return ""
        return "\n\n⚠ Phòng còn ${unpaid.size} hóa đơn chưa thu, tổng ${CurrencyUtils.formatVnd(unpaid.sumOf { it.totalAmount })}."
    }

    private fun confirmCheckoutRoom(room: Room) {
        showConfirmAndExecute(
            title = "Trả phòng ${room.name}",
            message = "Xác nhận khách trả ${room.name}? Phòng chuyển về trạng thái Trống. Hồ sơ khách được lưu lại trong mục Khách thuê > Đã trả phòng.${unpaidWarning(room.id)}",
            positiveLabel = "Trả phòng",
            action = { repository.checkoutRoom(room.id) },
            successMessage = "${room.name} đã chuyển sang Phòng trống"
        )
    }

    private fun confirmDeleteRoom(room: Room) {
        showConfirmAndExecute(
            title = "Xóa ${room.name}",
            message = "Bạn có chắc muốn xóa ${room.name}? Hóa đơn chưa thu của phòng cũng sẽ bị xóa. Phòng đang có khách, hoặc có khách trả phòng chưa đủ 3 tháng, sẽ không xóa được.",
            positiveLabel = "Xóa",
            action = { repository.deleteRoom(room.id) },
            successMessage = "Đã xóa ${room.name}"
        )
    }

    // ==================== DIALOG KHÁCH THUÊ ====================
    /**
     * [YC 2] Danh sách khách thuê chỉ chứa CCCD đã che (`********2345`).
     * Khi Admin bấm Sửa, gọi `GET /admin/tenants/{id}` để lấy CCCD đã giải mã từ Server (và ghi audit log).
     */
    private fun openEditTenantDialog(tenant: Tenant) {
        if (isOpeningTenantDetail) return
        isOpeningTenantDetail = true
        lifecycleScope.launch {
            try {
                when (val result = repository.getTenantDetail(tenant.id)) {
                    is AppResult.Success -> {
                        if (!isFinishing && !isDestroyed) {
                            showTenantDialog(tenant = result.data)
                        }
                    }
                    is AppResult.Error -> {
                        if (!handleAuthError(result)) {
                            val msg = if (result.code == "NETWORK_ERROR") {
                                "Không kết nối được máy chủ để mở chi tiết CCCD"
                            } else {
                                result.message
                            }
                            Toast.makeText(this@MainActivity, msg, Toast.LENGTH_LONG).show()
                        }
                    }
                }
            } finally {
                isOpeningTenantDetail = false
            }
        }
    }

    private fun showTenantDialog(tenant: Tenant?, preselectedRoomId: Long? = null) {
        val rooms = roomsList
        if (rooms.isEmpty()) {
            Toast.makeText(this, "Vui lòng tạo phòng trọ trước!", Toast.LENGTH_SHORT).show()
            return
        }

        val view = LayoutInflater.from(this).inflate(R.layout.dialog_tenant, null)
        val spinnerRoom = view.findViewById<Spinner>(R.id.spinnerTenantRoom)
        val etName = view.findViewById<TextInputEditText>(R.id.etTenantName)
        val etPhone = view.findViewById<TextInputEditText>(R.id.etTenantPhone)
        val etIdCard = view.findViewById<TextInputEditText>(R.id.etTenantIdCard)
        val etHometown = view.findViewById<TextInputEditText>(R.id.etTenantHometown)
        val etStartDate = view.findViewById<TextInputEditText>(R.id.etTenantStartDate)
        val etDueDay = view.findViewById<TextInputEditText>(R.id.etTenantDueDay)
        val etDeposit = view.findViewById<TextInputEditText>(R.id.etTenantDeposit)

        val roomLabels = rooms.map { r ->
            val stateText = if (r.isOccupied) "Đang thuê" else "Trống"
            "${r.name} - ${CurrencyUtils.formatVnd(r.price)} ($stateText)"
        }
        spinnerRoom.adapter = ArrayAdapter(this, android.R.layout.simple_spinner_dropdown_item, roomLabels)

        val todayStr = SimpleDateFormat("dd/MM/yyyy", Locale.getDefault()).format(Date())

        if (tenant != null) {
            etName.setText(tenant.fullName)
            etPhone.setText(tenant.phone)
            etIdCard.setText(tenant.idCard)
            etHometown.setText(tenant.hometown)
            etStartDate.setText(tenant.startDate)
            etDueDay.setText(tenant.paymentDueDay?.toString().orEmpty())
            etDeposit.setText(tenant.deposit.toString())
            val idx = rooms.indexOfFirst { it.id == tenant.roomId }
            if (idx >= 0) spinnerRoom.setSelection(idx)
        } else {
            etStartDate.setText(todayStr)
            val targetRoomId = preselectedRoomId ?: rooms.firstOrNull { !it.isOccupied }?.id ?: rooms.first().id
            val idx = rooms.indexOfFirst { it.id == targetRoomId }.coerceAtLeast(0)
            spinnerRoom.setSelection(idx)
            etDeposit.setText(rooms[idx].price.toString())

            spinnerRoom.onItemSelectedListener = object : AdapterView.OnItemSelectedListener {
                override fun onItemSelected(parent: AdapterView<*>?, v: View?, position: Int, id: Long) {
                    etDeposit.setText(rooms[position].price.toString())
                }
                override fun onNothingSelected(parent: AdapterView<*>?) {}
            }
        }

        val dialog = AlertDialog.Builder(this)
            .setTitle(if (tenant == null) "Đăng ký khách thuê mới" else "Sửa thông tin khách thuê")
            .setView(view)
            .setPositiveButton("Lưu", null)
            .setNegativeButton("Hủy", null)
            .create()

        dialog.setOnShowListener {
            val btnPositive = dialog.getButton(AlertDialog.BUTTON_POSITIVE)
            val btnNegative = dialog.getButton(AlertDialog.BUTTON_NEGATIVE)

            btnPositive.setOnClickListener {
                val fullName = etName.text?.toString()?.trim().orEmpty()
                val phone = etPhone.text?.toString()?.trim().orEmpty()
                val idCard = etIdCard.text?.toString()?.trim().orEmpty()
                val hometown = etHometown.text?.toString()?.trim().orEmpty()
                val startDate = etStartDate.text?.toString()?.trim().orEmpty()
                val deposit = etDeposit.text?.toString()?.trim()?.toLongOrNull() ?: 0L
                val dueDayText = etDueDay.text?.toString()?.trim().orEmpty()
                val dueDay = dueDayText.toIntOrNull()
                val selectedRoom = rooms[spinnerRoom.selectedItemPosition]

                if (fullName.isEmpty()) {
                    etName.error = "Vui lòng nhập họ tên"
                    return@setOnClickListener
                }
                if (phone.isEmpty()) {
                    etPhone.error = "Vui lòng nhập số điện thoại"
                    return@setOnClickListener
                }
                if (idCard.isEmpty()) {
                    etIdCard.error = "Vui lòng nhập số CCCD/CMND"
                    return@setOnClickListener
                }
                if (startDate.isEmpty()) {
                    etStartDate.error = "Vui lòng nhập ngày bắt đầu thuê"
                    return@setOnClickListener
                }
                // Khách cũ chưa thỏa thuận hạn vẫn sửa được thông tin khác mà không phải nhập hạn
                val dueDayOptional = tenant != null && tenant.paymentDueDay == null && dueDayText.isEmpty()
                if (!dueDayOptional && (dueDay == null || dueDay !in 1..31)) {
                    etDueDay.error = "Nhập ngày từ 1 đến 31"
                    etDueDay.requestFocus()
                    return@setOnClickListener
                }

                btnPositive.isEnabled = false
                btnNegative.isEnabled = false
                lifecycleScope.launch {
                    try {
                        val result = if (tenant == null) {
                            repository.createTenant(
                                fullName = fullName,
                                phone = phone,
                                idCard = idCard,
                                hometown = hometown,
                                roomId = selectedRoom.id,
                                startDate = startDate,
                                deposit = deposit,
                                paymentDueDay = dueDay
                            )
                        } else {
                            repository.updateTenant(
                                id = tenant.id,
                                fullName = fullName,
                                phone = phone,
                                idCard = idCard,
                                hometown = hometown,
                                roomId = selectedRoom.id,
                                startDate = startDate,
                                deposit = deposit,
                                paymentDueDay = dueDay
                            )
                        }

                        when (result) {
                            is AppResult.Success -> {
                                val msg = if (tenant == null) {
                                    "Đã thêm khách thuê vào ${selectedRoom.name}"
                                } else {
                                    "Đã cập nhật thông tin khách thuê"
                                }
                                Toast.makeText(this@MainActivity, msg, Toast.LENGTH_SHORT).show()
                                dialog.dismiss()
                                reloadAllData()
                            }
                            is AppResult.Error -> {
                                if (handleAuthError(result)) {
                                    dialog.dismiss()
                                } else {
                                    Toast.makeText(this@MainActivity, result.message, Toast.LENGTH_LONG).show()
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
        trackAndShow(dialog)
    }

    private fun confirmDeleteTenant(tenant: Tenant) {
        showConfirmAndExecute(
            title = "Trả phòng",
            message = "Xác nhận ${tenant.fullName} trả ${tenant.roomName}? Hồ sơ được lưu lại trong mục Đã trả phòng. Nếu phòng không còn khách nào khác, phòng tự chuyển về trạng thái Trống.${unpaidWarning(tenant.roomId)}",
            positiveLabel = "Xác nhận",
            action = { repository.deleteTenant(tenant.id) },
            successMessage = "${tenant.fullName} đã trả phòng"
        )
    }

    private fun dialPhone(phone: String) {
        val intent = Intent(Intent.ACTION_DIAL, Uri.parse("tel:$phone"))
        startActivity(intent)
    }

    // ==================== DIALOG HÓA ĐƠN ====================
    /**
     * [YC 3] Giao diện chỉ thu thập: phòng, kỳ, chỉ số MỚI (và chỉ số đầu kỳ nếu phòng chưa có hóa đơn).
     * Giá phòng, đơn giá, phí dịch vụ, chỉ số cũ chỉ để hiển thị (không sửa được); tổng tiền hiển thị
     * chỉ là bản tạm tính, Backend luôn tự tính và chốt lại khi lưu. Không có ô "Đã thanh toán" trong form.
     */
    private fun showInvoiceDialog(invoice: Invoice?, preselectedRoomId: Long? = null) {
        if (invoice != null && invoice.isPaid) {
            Toast.makeText(this, "Hóa đơn đã thanh toán, không thể chỉnh sửa", Toast.LENGTH_SHORT).show()
            return
        }
        val rooms = roomsList
        if (rooms.isEmpty()) {
            Toast.makeText(this, "Vui lòng thêm phòng trọ trước!", Toast.LENGTH_SHORT).show()
            return
        }

        val view = LayoutInflater.from(this).inflate(R.layout.dialog_invoice, null)
        val spinnerRoom = view.findViewById<Spinner>(R.id.spinnerInvoiceRoom)
        val etMonth = view.findViewById<TextInputEditText>(R.id.etInvoiceMonth)
        val etRoomPrice = view.findViewById<TextInputEditText>(R.id.etInvoiceRoomPrice)
        val etOldElectric = view.findViewById<TextInputEditText>(R.id.etOldElectric)
        val etNewElectric = view.findViewById<TextInputEditText>(R.id.etNewElectric)
        val etElectricRate = view.findViewById<TextInputEditText>(R.id.etElectricRate)
        val etOldWater = view.findViewById<TextInputEditText>(R.id.etOldWater)
        val etNewWater = view.findViewById<TextInputEditText>(R.id.etNewWater)
        val etWaterRate = view.findViewById<TextInputEditText>(R.id.etWaterRate)
        val etServiceFee = view.findViewById<TextInputEditText>(R.id.etServiceFee)
        val tvTotalPreview = view.findViewById<TextView>(R.id.tvDialogTotalPreview)
        val cbPaid = view.findViewById<CheckBox>(R.id.cbInvoicePaid)

        // Trạng thái thanh toán không được đặt từ form lập hóa đơn
        cbPaid.visibility = View.GONE
        // Các giá trị tiền do Server quyết định -> chỉ đọc
        listOf(etRoomPrice, etElectricRate, etWaterRate, etServiceFee).forEach { it.isEnabled = false }

        val roomLabels = rooms.map { r -> "${r.name} (${r.tenantName ?: "Trống"})" }
        spinnerRoom.adapter = ArrayAdapter(this, android.R.layout.simple_spinner_dropdown_item, roomLabels)

        val settings = currentSettings
        var previewJob: Job? = null
        var suppressWatcher = false
        var dialogRef: AlertDialog? = null

        fun selectedRoom(): Room = rooms[spinnerRoom.selectedItemPosition]

        fun computeLocalDraft(room: Room, oldE: Int, newE: Int, oldW: Int, newW: Int): BillingCalculator.Breakdown? {
            return try {
                BillingCalculator.calculate(
                    oldElectric = oldE.toLong(),
                    newElectric = newE.toLong(),
                    oldWater = oldW.toLong(),
                    newWater = newW.toLong(),
                    roomPrice = room.price,
                    serviceFee = settings.serviceFee,
                    electricTiers = BillingCalculator.parseTiers(settings.electricTiers, settings.electricRate),
                    waterTiers = BillingCalculator.parseTiers(settings.waterTiers, settings.waterRate)
                )
            } catch (_: Exception) {
                null
            }
        }

        fun refreshPreview() {
            if (suppressWatcher) return
            previewJob?.cancel()

            if (invoice != null) {
                tvTotalPreview.text = "Tổng tiền sẽ được hệ thống tính lại khi lưu" +
                    invoice.dueDate?.let { "\nHạn đóng: $it" }.orEmpty()
                return
            }

            val room = selectedRoom()
            val oldE = etOldElectric.text?.toString()?.toIntOrNull()
            val newE = etNewElectric.text?.toString()?.toIntOrNull()
            val oldW = etOldWater.text?.toString()?.toIntOrNull()
            val newW = etNewWater.text?.toString()?.toIntOrNull()

            if (oldE == null || newE == null || oldW == null || newW == null || newE < oldE || newW < oldW) {
                tvTotalPreview.text = "Chỉ số mới phải ≥ chỉ số cũ"
                return
            }

            val draft = computeLocalDraft(room, oldE, newE, oldW, newW)
            tvTotalPreview.text = if (draft != null) {
                "Tạm tính: ${CurrencyUtils.formatVnd(draft.total)} (Server tính lại khi lưu)"
            } else {
                "Chỉ số tiêu thụ không hợp lệ"
            }

            // Chỉ gọi tạm tính từ Backend khi hộp thoại đã hiển thị (tránh rò rỉ job trước khi gắn onDismiss)
            if (dialogRef?.isShowing != true) return
            val initOldE = if (etOldElectric.isEnabled) oldE else null
            val initOldW = if (etOldWater.isEnabled) oldW else null
            previewJob = lifecycleScope.launch {
                delay(250)
                when (val res = repository.previewInvoice(room.id, newE, newW, initOldE, initOldW)) {
                    is AppResult.Success -> {
                        val dto = res.data
                        if (dialogRef?.isShowing == true && selectedRoom().id == room.id) {
                            tvTotalPreview.text = "Tạm tính từ Server: ${CurrencyUtils.formatVnd(dto.totalAmount)} (chốt khi lưu)\n" +
                                (dto.dueDate?.let { "Hạn đóng: $it" } ?: "Khách chưa có hạn đóng tiền, hãy bổ sung ở mục Khách thuê")
                            if (dto.hasPreviousInvoice && etOldElectric.isEnabled) {
                                suppressWatcher = true
                                etOldElectric.setText(dto.oldElectric.toString())
                                etOldElectric.isEnabled = false
                                etOldWater.setText(dto.oldWater.toString())
                                etOldWater.isEnabled = false
                                suppressWatcher = false
                            }
                        }
                    }
                    is AppResult.Error -> {
                        if (res.unauthorized || res.passwordChangeRequired) {
                            dialogRef?.dismiss()
                            logoutToLogin(res.message)
                        }
                    }
                }
            }
        }

        fun loadRoomDefaults(roomId: Long) {
            val room = rooms.first { it.id == roomId }
            suppressWatcher = true
            etRoomPrice.setText(room.price.toString())
            etElectricRate.setText(settings.electricRate.toString())
            etWaterRate.setText(settings.waterRate.toString())
            etServiceFee.setText(settings.serviceFee.toString())

            val lastInvoice = invoicesList.filter { it.roomId == roomId }.maxByOrNull { it.id }
            if (lastInvoice != null) {
                // Chỉ số cũ lấy từ hóa đơn kỳ trước, không cho sửa
                etOldElectric.setText(lastInvoice.newElectric.toString())
                etOldElectric.isEnabled = false
                etOldWater.setText(lastInvoice.newWater.toString())
                etOldWater.isEnabled = false
                etNewElectric.setText(lastInvoice.newElectric.toString())
                etNewWater.setText(lastInvoice.newWater.toString())
            } else {
                // Phòng chưa từng có hóa đơn: cho nhập chỉ số đầu kỳ (lúc nhận phòng)
                etOldElectric.setText("0")
                etOldElectric.isEnabled = true
                etOldWater.setText("0")
                etOldWater.isEnabled = true
                etNewElectric.setText("0")
                etNewWater.setText("0")
            }
            suppressWatcher = false
            refreshPreview()
        }

        val previewWatcher = object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) {}
            override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) {
                refreshPreview()
            }
            override fun afterTextChanged(s: Editable?) {}
        }

        if (invoice != null) {
            val idx = rooms.indexOfFirst { it.id == invoice.roomId }.coerceAtLeast(0)
            spinnerRoom.setSelection(idx)
            spinnerRoom.isEnabled = false
            etMonth.setText(invoice.monthYear)
            etMonth.isEnabled = false
            etRoomPrice.setText(invoice.roomPrice.toString())
            etOldElectric.setText(invoice.oldElectric.toString())
            etOldElectric.isEnabled = false
            etNewElectric.setText(invoice.newElectric.toString())
            etElectricRate.setText(invoice.electricRate.toString())
            etOldWater.setText(invoice.oldWater.toString())
            etOldWater.isEnabled = false
            etNewWater.setText(invoice.newWater.toString())
            etWaterRate.setText(invoice.waterRate.toString())
            etServiceFee.setText(invoice.serviceFee.toString())
        } else {
            etMonth.setText(SimpleDateFormat("MM/yyyy", Locale.getDefault()).format(Date()))
            val defaultRoomId = preselectedRoomId
                ?: rooms.firstOrNull { it.isOccupied }?.id
                ?: rooms.first().id
            val idx = rooms.indexOfFirst { it.id == defaultRoomId }.coerceAtLeast(0)
            spinnerRoom.setSelection(idx)
            loadRoomDefaults(rooms[idx].id)
            spinnerRoom.onItemSelectedListener = object : AdapterView.OnItemSelectedListener {
                override fun onItemSelected(parent: AdapterView<*>?, v: View?, position: Int, id: Long) {
                    loadRoomDefaults(rooms[position].id)
                }
                override fun onNothingSelected(parent: AdapterView<*>?) {}
            }
        }
        listOf(etOldElectric, etNewElectric, etOldWater, etNewWater).forEach { it.addTextChangedListener(previewWatcher) }
        refreshPreview()

        val dialog = AlertDialog.Builder(this)
            .setTitle(if (invoice == null) "Lập hóa đơn tiền trọ" else "Sửa chỉ số hóa đơn")
            .setView(view)
            .setPositiveButton("Lưu hóa đơn", null)
            .setNegativeButton("Hủy", null)
            .create()
        dialogRef = dialog

        dialog.setOnShowListener {
            val btnPositive = dialog.getButton(AlertDialog.BUTTON_POSITIVE)
            val btnNegative = dialog.getButton(AlertDialog.BUTTON_NEGATIVE)

            btnPositive.setOnClickListener {
                val monthYear = etMonth.text?.toString()?.trim().orEmpty()
                val oldE = etOldElectric.text?.toString()?.toIntOrNull() ?: 0
                val newE = etNewElectric.text?.toString()?.toIntOrNull()
                val oldW = etOldWater.text?.toString()?.toIntOrNull() ?: 0
                val newW = etNewWater.text?.toString()?.toIntOrNull()

                if (monthYear.isEmpty()) {
                    etMonth.error = "Nhập tháng/năm (MM/yyyy)"
                    return@setOnClickListener
                }
                if (invoice == null && !MONTH_YEAR_REGEX.matches(monthYear)) {
                    etMonth.error = "Kỳ hóa đơn phải có dạng MM/yyyy"
                    return@setOnClickListener
                }
                if (newE == null || newE < oldE) {
                    etNewElectric.error = "Số điện mới phải >= số cũ"
                    return@setOnClickListener
                }
                if (newW == null || newW < oldW) {
                    etNewWater.error = "Số nước mới phải >= số cũ"
                    return@setOnClickListener
                }

                if (invoice == null) {
                    val room = selectedRoom()
                    val initOldE = if (etOldElectric.isEnabled) oldE else null
                    val initOldW = if (etOldWater.isEnabled) oldW else null

                    btnPositive.isEnabled = false
                    btnNegative.isEnabled = false
                    lifecycleScope.launch {
                        try {
                            when (
                                val result = repository.createInvoice(
                                    roomId = room.id,
                                    monthYear = monthYear,
                                    newElectric = newE,
                                    newWater = newW,
                                    initialOldElectric = initOldE,
                                    initialOldWater = initOldW
                                )
                            ) {
                                is AppResult.Success -> {
                                    dialog.dismiss()
                                    reloadAllData()
                                    offerToIssue("Đã lập hóa đơn cho ${room.name}", result.data)
                                }
                                is AppResult.Error -> {
                                    if (handleAuthError(result)) {
                                        dialog.dismiss()
                                    } else {
                                        Toast.makeText(this@MainActivity, result.message, Toast.LENGTH_LONG).show()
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
                } else {
                    // Sửa hóa đơn: bắt buộc nhập lý do, Server tự ghi audit log giá trị cũ/mới
                    askReasonAndExecute(
                        title = "Lý do chỉnh sửa hóa đơn",
                        hintText = "VD: Ghi nhầm chỉ số công tơ",
                        action = { reason -> repository.updateInvoiceReadings(invoice.id, newE, newW, reason) },
                        onSuccess = {
                            dialog.dismiss()
                            reloadAllData()
                            offerToIssue("Đã cập nhật hóa đơn ${invoice.roomName}", invoice)
                        }
                    )
                }
            }
        }
        trackAndShow(dialog) {
            previewJob?.cancel()
        }
        refreshPreview()
    }

    private fun offerToIssue(title: String, invoice: Invoice) {
        trackAndShow(
            AlertDialog.Builder(this)
                .setTitle(title)
                .setMessage("Xuất hóa đơn kèm mã QR và gửi cho khách thuê ngay?")
                .setPositiveButton("Xuất hóa đơn") { _, _ -> startActivity(InvoiceActivity.intent(this, invoice.id)) }
                .setNegativeButton("Để sau", null)
                .create()
        )
    }

    private fun confirmDeleteInvoice(invoice: Invoice) {
        showConfirmAndExecute(
            title = "Xóa hóa đơn",
            message = "Bạn có chắc muốn xóa hóa đơn ${invoice.roomName} kỳ ${invoice.monthYear}?",
            positiveLabel = "Xóa",
            action = { repository.deleteInvoice(invoice.id, "Xóa hóa đơn chưa thanh toán") },
            successMessage = "Đã xóa hóa đơn"
        )
    }

    private data class ReloadBundle(
        val me: AppResult<UserAccount>,
        val stats: AppResult<DashboardStats>,
        val settings: AppResult<BillingSettings>,
        val rooms: AppResult<List<Room>>,
        val tenants: AppResult<List<Tenant>>,
        val invoices: AppResult<List<Invoice>>,
        val users: AppResult<List<UserAccount>>,
        val former: AppResult<List<Tenant>>
    )

    companion object {
        private val MONTH_YEAR_REGEX = Regex("^(0[1-9]|1[0-2])/\\d{4}$")
    }
}
