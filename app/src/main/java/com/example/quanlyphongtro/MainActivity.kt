package com.example.quanlyphongtro

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.text.Editable
import android.text.InputType
import android.text.TextWatcher
import android.view.LayoutInflater
import android.view.View
import android.widget.AdapterView
import android.widget.ArrayAdapter
import android.widget.CheckBox
import android.widget.EditText
import android.widget.ImageButton
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.RadioButton
import android.widget.RadioGroup
import android.widget.ScrollView
import android.widget.Spinner
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.lifecycle.lifecycleScope
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import com.example.quanlyphongtro.adapter.ChatThreadAdapter
import com.example.quanlyphongtro.adapter.InvoiceAdapter
import com.example.quanlyphongtro.adapter.RoomAdapter
import com.example.quanlyphongtro.adapter.TenantAdapter
import com.example.quanlyphongtro.data.BillingCalculator
import com.example.quanlyphongtro.data.QlptRepository
import com.example.quanlyphongtro.model.BoardingHouse
import com.example.quanlyphongtro.model.ChatThread
import com.example.quanlyphongtro.model.DashboardStats
import com.example.quanlyphongtro.model.Invoice
import com.example.quanlyphongtro.model.JoinRequest
import com.example.quanlyphongtro.model.Room
import com.example.quanlyphongtro.model.RoomInvite
import com.example.quanlyphongtro.model.Tenant
import com.example.quanlyphongtro.model.UserAccount
import com.example.quanlyphongtro.remote.AppResult
import com.example.quanlyphongtro.remote.BatchPublishItemRequest
import com.example.quanlyphongtro.util.CurrencyUtils
import com.example.quanlyphongtro.util.PasswordPolicy
import com.example.quanlyphongtro.util.SessionManager
import com.example.quanlyphongtro.util.UiSecurity
import com.google.android.material.bottomnavigation.BottomNavigationView
import com.google.android.material.button.MaterialButton
import com.google.android.material.chip.Chip
import com.google.android.material.chip.ChipGroup
import com.google.android.material.floatingactionbutton.ExtendedFloatingActionButton
import com.google.android.material.textfield.TextInputEditText
import com.google.zxing.BarcodeFormat
import com.journeyapps.barcodescanner.BarcodeEncoder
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
    private lateinit var btnHeaderChangePass: ImageButton
    private lateinit var btnHeaderLogout: ImageButton

    private lateinit var spinnerHouseFilter: Spinner
    private lateinit var btnEditHouse: MaterialButton
    private lateinit var btnAddHouse: MaterialButton
    private lateinit var btnPendingJoinRequests: MaterialButton

    private lateinit var tvStatRooms: TextView
    private lateinit var tvStatTenants: TextView
    private lateinit var tvStatUnpaid: TextView
    private lateinit var etSearch: EditText
    private lateinit var chipGroupFilter: ChipGroup
    private lateinit var chipFilterAll: Chip
    private lateinit var chipFilterOption1: Chip
    private lateinit var chipFilterOption2: Chip
    private lateinit var chipFilterOption3: Chip
    private lateinit var layoutInvoiceQuickActions: LinearLayout
    private lateinit var btnGenerateDrafts: MaterialButton
    private lateinit var btnBatchPublish: MaterialButton

    private lateinit var recyclerView: RecyclerView
    private lateinit var tvEmptyState: TextView
    private lateinit var fabAdd: ExtendedFloatingActionButton
    private lateinit var bottomNav: BottomNavigationView

    private lateinit var roomAdapter: RoomAdapter
    private lateinit var tenantAdapter: TenantAdapter
    private lateinit var invoiceAdapter: InvoiceAdapter
    private lateinit var chatThreadAdapter: ChatThreadAdapter

    private var currentTab: Int = R.id.nav_rooms

    private var currentLandlord: UserAccount? = null
    private var housesList: List<BoardingHouse> = emptyList()
    private var selectedHouseId: Long? = null
    private var suppressHouseSpinnerEvent: Boolean = false

    private var roomsList: List<Room> = emptyList()
    private var tenantsList: List<Tenant> = emptyList()
    private var invoicesList: List<Invoice> = emptyList()
    private var chatThreadsList: List<ChatThread> = emptyList()
    private var pendingJoinRequests: List<JoinRequest> = emptyList()
    private var dashboardStats: DashboardStats = DashboardStats()

    private var isOfflineReadOnly: Boolean = false
    private var hasLoadedOnce: Boolean = false
    private var viewsInitialized: Boolean = false
    private var skipNextResume: Boolean = false
    private var isLoggingOut: Boolean = false
    private var isNavigatingToPortal: Boolean = false
    private var isOpeningTenantDetail: Boolean = false
    private val openDialogs = mutableSetOf<AlertDialog>()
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
            if (cachedUser.isAdmin) {
                logoutToLogin("Tài khoản Quản trị viên chỉ sử dụng trên Website Admin (/admin-web/)")
                return
            }
            if (!cachedUser.isLandlord) {
                navigateToTenantPortal()
                return
            }
            currentLandlord = cachedUser
        }

        setContentView(R.layout.activity_main)

        initViews(cachedUser)
        setupAdapters()
        setupListeners()

        viewsInitialized = true
        skipNextResume = true
        switchTab(R.id.nav_rooms)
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
    }

    private fun handleAuthError(error: AppResult.Error): Boolean {
        if (error.unauthorized || error.passwordChangeRequired) {
            logoutToLogin(error.message)
            return true
        }
        return false
    }

    /** Tải song song toàn bộ dữ liệu Đa Dãy trọ của Chủ trọ từ Backend. */
    private fun reloadAllData() {
        reloadJob?.cancel()
        reloadJob = lifecycleScope.launch {
            val houseFilter = selectedHouseId
            val bundle = coroutineScope {
                val meDef = async { repository.fetchCurrentUser() }
                val housesDef = async { repository.getHouses() }
                val statsDef = async { repository.getDashboardStats(houseFilter) }
                val roomsDef = async { repository.getRooms(houseFilter) }
                val tenantsDef = async { repository.getTenants(houseFilter) }
                val invoicesDef = async { repository.getInvoices(houseFilter) }
                val joinReqsDef = async { repository.getJoinRequests(houseFilter, "PENDING") }
                ReloadBundle(
                    me = meDef.await(),
                    houses = housesDef.await(),
                    stats = statsDef.await(),
                    rooms = roomsDef.await(),
                    tenants = tenantsDef.await(),
                    invoices = invoicesDef.await(),
                    joinRequests = joinReqsDef.await()
                )
            }

            val allResults: List<AppResult<*>> = listOf(
                bundle.me, bundle.houses, bundle.stats, bundle.rooms,
                bundle.tenants, bundle.invoices, bundle.joinRequests
            )
            val authError = allResults.filterIsInstance<AppResult.Error>()
                .firstOrNull { it.unauthorized || it.passwordChangeRequired }
            if (authError != null) {
                logoutToLogin(authError.message)
                return@launch
            }

            if (bundle.me is AppResult.Success) {
                val liveUser = bundle.me.data
                if (liveUser.mustChangePassword) {
                    logoutToLogin("Bạn phải đổi mật khẩu trước khi tiếp tục")
                    return@launch
                }
                if (liveUser.isAdmin) {
                    logoutToLogin("Tài khoản Quản trị viên chỉ sử dụng trên Website Admin (/admin-web/)")
                    return@launch
                }
                if (!liveUser.isLandlord) {
                    navigateToTenantPortal()
                    return@launch
                }
                currentLandlord = liveUser
                bindLandlordHeader(liveUser)
            }

            var anyFromCache = false
            var firstError: AppResult.Error? = null

            when (val res = bundle.houses) {
                is AppResult.Success -> {
                    housesList = res.data
                    if (selectedHouseId != null && housesList.none { it.id == selectedHouseId }) {
                        selectedHouseId = null
                    }
                    if (res.fromOfflineCache) anyFromCache = true
                }
                is AppResult.Error -> if (firstError == null) firstError = res
            }

            when (val res = bundle.stats) {
                is AppResult.Success -> {
                    dashboardStats = res.data
                    if (res.fromOfflineCache) anyFromCache = true
                }
                is AppResult.Error -> if (firstError == null) firstError = res
            }

            when (val res = bundle.rooms) {
                is AppResult.Success -> {
                    roomsList = res.data
                    if (res.fromOfflineCache) anyFromCache = true
                }
                is AppResult.Error -> if (firstError == null) firstError = res
            }

            when (val res = bundle.tenants) {
                is AppResult.Success -> {
                    tenantsList = res.data
                    if (res.fromOfflineCache) anyFromCache = true
                }
                is AppResult.Error -> if (firstError == null) firstError = res
            }

            when (val res = bundle.invoices) {
                is AppResult.Success -> {
                    invoicesList = res.data
                    if (res.fromOfflineCache) anyFromCache = true
                }
                is AppResult.Error -> if (firstError == null) firstError = res
            }

            when (val res = bundle.joinRequests) {
                is AppResult.Success -> pendingJoinRequests = res.data
                is AppResult.Error -> {
                    if (anyFromCache || res.code == "NETWORK_ERROR") {
                        pendingJoinRequests = emptyList()
                    } else if (firstError == null) {
                        firstError = res
                    }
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
            refreshHouseSpinner()
            updateDashboard()
            refreshCurrentTab()
        }
    }

    private fun refreshHouseSpinner() {
        suppressHouseSpinnerEvent = true
        val labels = mutableListOf("Tất cả dãy trọ (${housesList.size} dãy)")
        labels.addAll(housesList.map { "${it.name} (${it.occupiedRooms}/${it.totalRooms} phòng)" })
        spinnerHouseFilter.adapter = ArrayAdapter(this, android.R.layout.simple_spinner_dropdown_item, labels)
        val idx = selectedHouseId?.let { id -> housesList.indexOfFirst { it.id == id } } ?: -1
        spinnerHouseFilter.setSelection(if (idx >= 0) idx + 1 else 0, false)
        spinnerHouseFilter.post { suppressHouseSpinnerEvent = false }
    }

    private fun initViews(currentUser: UserAccount?) {
        tvWelcomeUser = findViewById(R.id.tvWelcomeUser)
        tvRoleBadgeHeader = findViewById(R.id.tvRoleBadgeHeader)
        btnHeaderChangePass = findViewById(R.id.btnHeaderChangePass)
        btnHeaderLogout = findViewById(R.id.btnHeaderLogout)

        spinnerHouseFilter = findViewById(R.id.spinnerHouseFilter)
        btnEditHouse = findViewById(R.id.btnEditHouse)
        btnAddHouse = findViewById(R.id.btnAddHouse)
        btnPendingJoinRequests = findViewById(R.id.btnPendingJoinRequests)

        tvStatRooms = findViewById(R.id.tvStatRooms)
        tvStatTenants = findViewById(R.id.tvStatTenants)
        tvStatUnpaid = findViewById(R.id.tvStatUnpaid)
        etSearch = findViewById(R.id.etSearch)
        chipGroupFilter = findViewById(R.id.chipGroupFilter)
        chipFilterAll = findViewById(R.id.chipFilterAll)
        chipFilterOption1 = findViewById(R.id.chipFilterOption1)
        chipFilterOption2 = findViewById(R.id.chipFilterOption2)
        chipFilterOption3 = findViewById(R.id.chipFilterOption3)
        layoutInvoiceQuickActions = findViewById(R.id.layoutInvoiceQuickActions)
        btnGenerateDrafts = findViewById(R.id.btnGenerateDrafts)
        btnBatchPublish = findViewById(R.id.btnBatchPublish)

        recyclerView = findViewById(R.id.recyclerView)
        tvEmptyState = findViewById(R.id.tvEmptyState)
        fabAdd = findViewById(R.id.fabAdd)
        bottomNav = findViewById(R.id.bottomNav)

        if (currentUser != null) {
            bindLandlordHeader(currentUser)
        } else {
            tvWelcomeUser.text = "Xin chào, Chủ trọ"
            tvRoleBadgeHeader.text = "CHỦ TRỌ"
        }

        recyclerView.layoutManager = LinearLayoutManager(this)
    }

    private fun bindLandlordHeader(user: UserAccount) {
        tvWelcomeUser.text = "Xin chào, ${user.fullName} (@${user.username})"
        tvRoleBadgeHeader.text = "CHỦ TRỌ"
    }

    private fun setupAdapters() {
        roomAdapter = RoomAdapter(
            rooms = emptyList(),
            readOnly = false,
            onQrInvite = { room -> showRoomQrDialog(room) },
            onPrimaryAction = { room ->
                if (room.isOccupied) {
                    showInvoiceDialog(invoice = null, preselectedRoomId = room.id)
                } else {
                    showTenantDialog(tenant = null, preselectedRoomId = room.id)
                }
            },
            onCheckout = { room -> confirmCheckoutRoom(room) },
            onEdit = { room -> showRoomDialog(room) },
            onDelete = { room -> confirmDeleteRoom(room) }
        )

        tenantAdapter = TenantAdapter(
            tenants = emptyList(),
            onCall = { tenant -> dialPhone(tenant.phone) },
            onEdit = { tenant -> openEditTenantDialog(tenant) },
            onDelete = { tenant -> confirmDeleteTenant(tenant) }
        )

        invoiceAdapter = InvoiceAdapter(
            invoices = emptyList(),
            readOnly = false,
            onTogglePaid = { invoice ->
                if (!invoice.isPaid) {
                    askReasonAndExecute(
                        title = "Xác nhận đã thu tiền mặt",
                        hintText = "Ghi chú (VD: Đã nhận tiền mặt ngày 13/12)",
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
            onPublishDraft = { invoice -> showPublishSingleDraftDialog(invoice) },
            onDelete = { invoice -> confirmDeleteInvoice(invoice) }
        )

        chatThreadAdapter = ChatThreadAdapter(emptyList()) { thread ->
            val intent = Intent(this, ChatActivity::class.java).apply {
                putExtra(ChatActivity.EXTRA_THREAD_ID, thread.id)
                putExtra(ChatActivity.EXTRA_TITLE, thread.tenantName)
                putExtra(ChatActivity.EXTRA_SUBTITLE, "${thread.houseName} • ${thread.roomName}")
            }
            startActivity(intent)
        }
    }

    private fun setupListeners() {
        bottomNav.setOnItemSelectedListener { item ->
            switchTab(item.itemId)
            true
        }

        spinnerHouseFilter.onItemSelectedListener = object : AdapterView.OnItemSelectedListener {
            override fun onItemSelected(parent: AdapterView<*>?, view: View?, position: Int, id: Long) {
                if (suppressHouseSpinnerEvent) return
                val nextHouseId = if (position <= 0) null else housesList.getOrNull(position - 1)?.id
                if (nextHouseId != selectedHouseId) {
                    selectedHouseId = nextHouseId
                    reloadAllData()
                }
            }
            override fun onNothingSelected(parent: AdapterView<*>?) {}
        }

        btnAddHouse.setOnClickListener {
            showHouseDialog(null)
        }

        btnEditHouse.setOnClickListener {
            if (housesList.isEmpty()) {
                showHouseDialog(null)
                return@setOnClickListener
            }
            val target = selectedHouseId?.let { id -> housesList.firstOrNull { it.id == id } }
            if (target != null) {
                showHouseDialog(target)
            } else if (housesList.size == 1) {
                showHouseDialog(housesList.first())
            } else {
                val names = housesList.map { "${it.name} (Điện ${CurrencyUtils.formatVnd(it.electricRate)}/kWh)" }.toTypedArray()
                AlertDialog.Builder(this)
                    .setTitle("Chọn dãy trọ để sửa thông tin & bảng giá")
                    .setItems(names) { _, which -> showHouseDialog(housesList[which]) }
                    .setNegativeButton("Đóng", null)
                    .show()
            }
        }

        btnPendingJoinRequests.setOnClickListener {
            showPendingJoinRequestsDialog()
        }

        btnGenerateDrafts.setOnClickListener {
            confirmGenerateDraftInvoices()
        }

        btnBatchPublish.setOnClickListener {
            showBatchPublishDialog()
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

        fabAdd.setOnClickListener {
            when (currentTab) {
                R.id.nav_rooms -> showRoomDialog(null)
                R.id.nav_tenants -> showTenantDialog(null)
                R.id.nav_invoices -> showInvoiceDialog(null)
            }
        }

        btnHeaderChangePass.setOnClickListener {
            showChangeOwnPasswordDialog()
        }

        btnHeaderLogout.setOnClickListener {
            AlertDialog.Builder(this)
                .setTitle("Đăng xuất")
                .setMessage("Bạn có chắc muốn đăng xuất khỏi tài khoản Chủ trọ?")
                .setPositiveButton("Đăng xuất") { _, _ -> logoutToLogin() }
                .setNegativeButton("Hủy", null)
                .show()
        }
    }

    private fun switchTab(tabId: Int) {
        currentTab = tabId
        chipFilterAll.isChecked = true

        when (tabId) {
            R.id.nav_rooms -> {
                recyclerView.adapter = roomAdapter
                etSearch.hint = "Tìm theo dãy, tên phòng, khách thuê, tiện ích..."
                chipGroupFilter.visibility = View.VISIBLE
                chipFilterOption1.text = "Phòng trống"
                chipFilterOption2.text = "Đang thuê"
                chipFilterOption3.visibility = View.GONE
                layoutInvoiceQuickActions.visibility = View.GONE
                fabAdd.visibility = View.VISIBLE
                fabAdd.text = "Thêm phòng"
            }
            R.id.nav_tenants -> {
                recyclerView.adapter = tenantAdapter
                etSearch.hint = "Tìm theo tên khách, SĐT, CCCD, phòng..."
                chipGroupFilter.visibility = View.GONE
                chipFilterOption3.visibility = View.GONE
                layoutInvoiceQuickActions.visibility = View.GONE
                fabAdd.visibility = View.VISIBLE
                fabAdd.text = "Thêm khách thuê"
            }
            R.id.nav_invoices -> {
                recyclerView.adapter = invoiceAdapter
                etSearch.hint = "Tìm theo dãy, phòng, khách thuê, tháng/năm..."
                chipGroupFilter.visibility = View.VISIBLE
                chipFilterOption1.text = "Chưa thu"
                chipFilterOption2.text = "Đã thu"
                chipFilterOption3.visibility = View.VISIBLE
                chipFilterOption3.text = "Bản nháp"
                layoutInvoiceQuickActions.visibility = View.VISIBLE
                fabAdd.visibility = View.VISIBLE
                fabAdd.text = "Lập hóa đơn"
            }
            R.id.nav_chat -> {
                recyclerView.adapter = chatThreadAdapter
                etSearch.hint = "Tìm theo tên khách thuê, phòng, dãy trọ..."
                chipGroupFilter.visibility = View.GONE
                chipFilterOption3.visibility = View.GONE
                layoutInvoiceQuickActions.visibility = View.GONE
                fabAdd.visibility = View.GONE
                loadChatThreads()
            }
        }
        refreshCurrentTab()
    }

    private fun updateDashboard() {
        val stats = dashboardStats
        tvStatRooms.text = "${stats.availableRooms} / ${stats.totalRooms} phòng"
        tvStatTenants.text = "${stats.occupiedRooms} phòng (${stats.totalTenants} khách)"
        tvStatUnpaid.text = CurrencyUtils.formatVnd(stats.unpaidAmount)

        val pendingCount = pendingJoinRequests.size.coerceAtLeast(stats.pendingJoinRequests)
        btnPendingJoinRequests.text = if (pendingCount > 0) {
            "🔔 Yêu cầu quét QR vào phòng chờ duyệt ($pendingCount)"
        } else {
            "Yêu cầu quét QR vào phòng chờ duyệt (0)"
        }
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
                            it.houseName.lowercase().contains(query) ||
                            (it.tenantName?.lowercase()?.contains(query) == true) ||
                            it.description.lowercase().contains(query)
                    }
                }
                roomAdapter.submitList(list)
                val emptyText = if (housesList.isEmpty()) {
                    "Chưa có dãy trọ nào. Hãy bấm '+ Dãy' ở góc trên để tạo dãy trọ đầu tiên!"
                } else {
                    "Không tìm thấy phòng trọ nào."
                }
                updateEmptyState(list.isEmpty(), emptyText)
            }

            R.id.nav_tenants -> {
                var list = tenantsList
                if (query.isNotEmpty()) {
                    list = list.filter {
                        it.fullName.lowercase().contains(query) ||
                            it.phone.lowercase().contains(query) ||
                            it.idCard.lowercase().contains(query) ||
                            it.roomName.lowercase().contains(query) ||
                            it.houseName.lowercase().contains(query) ||
                            it.hometown.lowercase().contains(query)
                    }
                }
                tenantAdapter.submitList(list)
                updateEmptyState(list.isEmpty(), "Chưa có khách thuê nào.")
            }

            R.id.nav_invoices -> {
                var list = invoicesList
                if (checkedChipId == R.id.chipFilterOption1) {
                    list = list.filter { !it.isPaid && !it.isDraft }
                } else if (checkedChipId == R.id.chipFilterOption2) {
                    list = list.filter { it.isPaid }
                } else if (checkedChipId == R.id.chipFilterOption3) {
                    list = list.filter { it.isDraft }
                }
                if (query.isNotEmpty()) {
                    list = list.filter {
                        it.roomName.lowercase().contains(query) ||
                            it.houseName.lowercase().contains(query) ||
                            it.tenantName.lowercase().contains(query) ||
                            it.monthYear.lowercase().contains(query)
                    }
                }
                invoiceAdapter.submitList(list)
                updateEmptyState(list.isEmpty(), "Chưa có hóa đơn nào.")
            }

            R.id.nav_chat -> {
                var list = chatThreadsList
                if (query.isNotEmpty()) {
                    list = list.filter {
                        it.tenantName.lowercase().contains(query) ||
                            it.roomName.lowercase().contains(query) ||
                            it.houseName.lowercase().contains(query)
                    }
                }
                chatThreadAdapter.updateData(list)
                updateEmptyState(list.isEmpty(), "Chưa có cuộc trò chuyện nào với khách thuê.")
            }
        }
    }

    private fun loadChatThreads() {
        lifecycleScope.launch {
            when (val res = repository.getChatThreads()) {
                is AppResult.Success -> {
                    chatThreadsList = res.data
                    if (currentTab == R.id.nav_chat) {
                        refreshCurrentTab()
                    }
                }
                is AppResult.Error -> {
                    if (!handleAuthError(res)) {
                        Toast.makeText(this@MainActivity, res.message, Toast.LENGTH_SHORT).show()
                    }
                }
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

    // ==================== DIALOG DÃY TRỌ & ĐƠN GIÁ RIÊNG ====================

    private fun showHouseDialog(existing: BoardingHouse?) {
        val view = LayoutInflater.from(this).inflate(R.layout.dialog_house, null)
        val etName = view.findViewById<TextInputEditText>(R.id.etHouseName)
        val etAddress = view.findViewById<TextInputEditText>(R.id.etHouseAddress)
        val etPhone = view.findViewById<TextInputEditText>(R.id.etHousePhone)
        val etElectricRate = view.findViewById<TextInputEditText>(R.id.etHouseElectricRate)
        val etWaterRate = view.findViewById<TextInputEditText>(R.id.etHouseWaterRate)
        val etServiceFee = view.findViewById<TextInputEditText>(R.id.etHouseServiceFee)
        val etElectricTiers = view.findViewById<TextInputEditText>(R.id.etHouseElectricTiers)
        val etWaterTiers = view.findViewById<TextInputEditText>(R.id.etHouseWaterTiers)
        val etBillingDay = view.findViewById<TextInputEditText>(R.id.etHouseBillingDay)
        val cbAutoInvoice = view.findViewById<CheckBox>(R.id.cbHouseAutoInvoice)
        val etBankName = view.findViewById<TextInputEditText>(R.id.etHouseBankName)
        val etBankAccount = view.findViewById<TextInputEditText>(R.id.etHouseBankAccount)
        val etBankOwner = view.findViewById<TextInputEditText>(R.id.etHouseBankOwner)

        if (existing != null) {
            etName.setText(existing.name)
            etAddress.setText(existing.address)
            etPhone.setText(existing.contactPhone)
            etElectricRate.setText(existing.electricRate.toString())
            etWaterRate.setText(existing.waterRate.toString())
            etServiceFee.setText(existing.serviceFee.toString())
            etElectricTiers.setText(existing.electricTiers)
            etWaterTiers.setText(existing.waterTiers)
            etBillingDay.setText(existing.billingDay.toString())
            cbAutoInvoice.isChecked = existing.autoGenerateInvoices
            etBankName.setText(existing.bankName)
            etBankAccount.setText(existing.bankAccountNumber)
            etBankOwner.setText(existing.bankAccountName)
        } else {
            etPhone.setText(currentLandlord?.phone.orEmpty())
            etElectricRate.setText("3500")
            etWaterRate.setText("15000")
            etServiceFee.setText("100000")
            etBillingDay.setText("1")
            cbAutoInvoice.isChecked = true
        }

        val builder = AlertDialog.Builder(this)
            .setTitle(if (existing == null) "Tạo Dãy trọ / Cơ sở mới" else "Cập nhật ${existing.name}")
            .setView(view)
            .setPositiveButton("Lưu dãy trọ", null)
            .setNegativeButton("Hủy", null)

        if (existing != null) {
            builder.setNeutralButton("Xóa dãy", null)
        }

        val dialog = builder.create()
        dialog.setOnShowListener {
            val btnPositive = dialog.getButton(AlertDialog.BUTTON_POSITIVE)
            val btnNegative = dialog.getButton(AlertDialog.BUTTON_NEGATIVE)
            val btnNeutral = dialog.getButton(AlertDialog.BUTTON_NEUTRAL)

            btnNeutral?.setOnClickListener {
                if (existing != null) {
                    dialog.dismiss()
                    showConfirmAndExecute(
                        title = "Xóa ${existing.name}",
                        message = "Chỉ có thể xóa dãy trọ khi bên trong không còn phòng nào. Xác nhận xóa ${existing.name}?",
                        positiveLabel = "Xóa dãy",
                        action = { repository.deleteHouse(existing.id) },
                        successMessage = "Đã xóa ${existing.name}"
                    )
                }
            }

            btnPositive.setOnClickListener {
                val name = etName.text?.toString()?.trim().orEmpty()
                val address = etAddress.text?.toString()?.trim().orEmpty()
                val phone = etPhone.text?.toString()?.trim().orEmpty()
                val eRate = etElectricRate.text?.toString()?.trim()?.toLongOrNull()
                val wRate = etWaterRate.text?.toString()?.trim()?.toLongOrNull()
                val sFee = etServiceFee.text?.toString()?.trim()?.toLongOrNull()
                val eTiers = etElectricTiers.text?.toString()?.trim().orEmpty()
                val wTiers = etWaterTiers.text?.toString()?.trim().orEmpty()
                val billingDay = etBillingDay.text?.toString()?.trim()?.toIntOrNull()
                val autoGen = cbAutoInvoice.isChecked
                val bankName = etBankName.text?.toString()?.trim().orEmpty()
                val bankAccount = etBankAccount.text?.toString()?.trim().orEmpty()
                val bankOwner = etBankOwner.text?.toString()?.trim().orEmpty()

                if (name.isEmpty()) {
                    etName.error = "Nhập tên dãy trọ"
                    return@setOnClickListener
                }
                if (eRate == null || eRate < 0) {
                    etElectricRate.error = "Đơn giá điện không hợp lệ"
                    return@setOnClickListener
                }
                if (wRate == null || wRate < 0) {
                    etWaterRate.error = "Đơn giá nước không hợp lệ"
                    return@setOnClickListener
                }
                if (sFee == null || sFee < 0) {
                    etServiceFee.error = "Phí dịch vụ không hợp lệ"
                    return@setOnClickListener
                }
                if (billingDay == null || billingDay !in 1..28) {
                    etBillingDay.error = "Ngày chốt từ 1 đến 28"
                    return@setOnClickListener
                }

                btnPositive.isEnabled = false
                btnNegative.isEnabled = false
                btnNeutral?.isEnabled = false
                lifecycleScope.launch {
                    try {
                        val res = if (existing == null) {
                            repository.createHouse(
                                name, address, phone, eRate, wRate, sFee, eTiers, wTiers,
                                billingDay, autoGen, bankName, bankAccount, bankOwner
                            )
                        } else {
                            repository.updateHouse(
                                existing.id, name, address, phone, eRate, wRate, sFee, eTiers, wTiers,
                                billingDay, autoGen, bankName, bankAccount, bankOwner
                            )
                        }
                        when (res) {
                            is AppResult.Success -> {
                                Toast.makeText(
                                    this@MainActivity,
                                    if (existing == null) "Đã tạo ${res.data.name}" else "Đã cập nhật ${res.data.name}",
                                    Toast.LENGTH_SHORT
                                ).show()
                                dialog.dismiss()
                                reloadAllData()
                            }
                            is AppResult.Error -> {
                                if (handleAuthError(res)) {
                                    dialog.dismiss()
                                } else {
                                    Toast.makeText(this@MainActivity, res.message, Toast.LENGTH_LONG).show()
                                }
                            }
                        }
                    } finally {
                        if (dialog.isShowing) {
                            btnPositive.isEnabled = true
                            btnNegative.isEnabled = true
                            btnNeutral?.isEnabled = true
                        }
                    }
                }
            }
        }
        trackAndShow(dialog)
    }

    // ==================== DIALOG MÃ QR MỜI VÀO PHÒNG & DUYỆT YÊU CẦU ====================

    private fun showRoomQrDialog(room: Room) {
        val view = LayoutInflater.from(this).inflate(R.layout.dialog_room_qr, null)
        val rgTtl = view.findViewById<RadioGroup>(R.id.rgQrTtl)
        val rb15m = view.findViewById<RadioButton>(R.id.rbTtl15m)
        val ivQr = view.findViewById<ImageView>(R.id.ivRoomQrBitmap)
        val tvCode = view.findViewById<TextView>(R.id.tvRoomInviteCode)
        val tvExpiry = view.findViewById<TextView>(R.id.tvRoomInviteExpiry)
        val btnCopy = view.findViewById<MaterialButton>(R.id.btnCopyInviteCode)
        val btnRefresh = view.findViewById<MaterialButton>(R.id.btnRefreshInviteQr)
        val btnRevoke = view.findViewById<MaterialButton>(R.id.btnRevokeInviteQr)

        var latestInvite: RoomInvite? = null

        val titlePrefix = room.houseName.takeIf { it.isNotBlank() }?.let { "$it • " }.orEmpty()
        val dialog = AlertDialog.Builder(this)
            .setTitle("Mã QR mời khách — $titlePrefix${room.name}")
            .setView(view)
            .setNegativeButton("Đóng", null)
            .create()

        fun generateInvite() {
            val ttlMinutes = if (rb15m.isChecked) 15 else 1440
            btnRefresh.isEnabled = false
            btnCopy.isEnabled = false
            tvCode.text = "Đang sinh mã QR bảo mật..."
            lifecycleScope.launch {
                try {
                    when (val res = repository.createRoomInvite(room.id, ttlMinutes = ttlMinutes, maxUses = 1)) {
                        is AppResult.Success -> {
                            if (!dialog.isShowing) return@launch
                            val inv = res.data
                            latestInvite = inv
                            tvCode.text = "Mã dự phòng: ${inv.inviteCode}"
                            tvExpiry.text = "Hiệu lực tới: ${inv.expiresAt} (tối đa ${inv.maxUses} lượt duyệt)"
                            runCatching {
                                val bmp = BarcodeEncoder().encodeBitmap(inv.qrPayload, BarcodeFormat.QR_CODE, 512, 512)
                                ivQr.setImageBitmap(bmp)
                            }
                            btnCopy.isEnabled = true
                        }
                        is AppResult.Error -> {
                            if (handleAuthError(res)) {
                                dialog.dismiss()
                            } else {
                                tvCode.text = res.message
                                Toast.makeText(this@MainActivity, res.message, Toast.LENGTH_LONG).show()
                            }
                        }
                    }
                } finally {
                    if (dialog.isShowing) {
                        btnRefresh.isEnabled = true
                    }
                }
            }
        }

        rgTtl.setOnCheckedChangeListener { _, _ -> generateInvite() }
        btnRefresh.setOnClickListener { generateInvite() }

        btnCopy.setOnClickListener {
            val code = latestInvite?.inviteCode ?: return@setOnClickListener
            val clipboard = getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
            clipboard.setPrimaryClip(ClipData.newPlainText("QLPT Room Invite", code))
            Toast.makeText(this, "Đã sao chép mã mời vào bộ nhớ tạm!", Toast.LENGTH_SHORT).show()
        }

        btnRevoke.setOnClickListener {
            btnRevoke.isEnabled = false
            lifecycleScope.launch {
                when (val res = repository.revokeRoomInvites(room.id)) {
                    is AppResult.Success -> {
                        latestInvite = null
                        ivQr.setImageDrawable(null)
                        tvCode.text = "Đã thu hồi toàn bộ mã QR của ${room.name}."
                        tvExpiry.text = "Bấm 'Làm mới mã' khi cần cấp mã mới."
                        btnCopy.isEnabled = false
                        Toast.makeText(this@MainActivity, "Đã vô hiệu hóa mã QR hiện tại", Toast.LENGTH_SHORT).show()
                    }
                    is AppResult.Error -> {
                        if (!handleAuthError(res)) {
                            Toast.makeText(this@MainActivity, res.message, Toast.LENGTH_LONG).show()
                        }
                    }
                }
                if (dialog.isShowing) btnRevoke.isEnabled = true
            }
        }

        trackAndShow(dialog)
        generateInvite()
    }

    private fun showPendingJoinRequestsDialog() {
        if (pendingJoinRequests.isEmpty()) {
            AlertDialog.Builder(this)
                .setTitle("Yêu cầu vào phòng chờ duyệt")
                .setMessage("Hiện không có yêu cầu quét QR nào đang chờ duyệt.")
                .setPositiveButton("Làm mới") { _, _ -> reloadAllData() }
                .setNegativeButton("Đóng", null)
                .show()
            return
        }

        val density = resources.displayMetrics.density
        val pad = (16 * density).toInt()
        val scroll = ScrollView(this)
        val container = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(pad, pad / 2, pad, pad)
        }
        scroll.addView(container)

        val listDialog = AlertDialog.Builder(this)
            .setTitle("Yêu cầu vào phòng chờ duyệt (${pendingJoinRequests.size})")
            .setView(scroll)
            .setNegativeButton("Đóng", null)
            .create()

        for (req in pendingJoinRequests) {
            val card = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                setBackgroundResource(R.drawable.bg_search_box)
                setPadding(pad, pad, pad, pad)
                layoutParams = LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT
                ).apply { bottomMargin = (10 * density).toInt() }
            }

            val tvInfo = TextView(this).apply {
                textSize = 13.5f
                text = buildString {
                    append("👤 ${req.tenantFullName} (@${req.tenantUsername})\n")
                    append("📞 SĐT: ${req.tenantPhone}\n")
                    append("🏠 Xin vào: ${req.houseName} • ${req.roomName}\n")
                    append("🪪 CCCD: ${req.idCard}")
                    if (req.hometown.isNotBlank()) append(" • Quê: ${req.hometown}")
                    if (req.note.isNotBlank()) append("\n💬 Ghi chú: ${req.note}")
                }
            }
            card.addView(tvInfo)

            val btnRow = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                layoutParams = LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT
                ).apply { topMargin = (8 * density).toInt() }
            }

            val btnRevealId = MaterialButton(this, null, com.google.android.material.R.attr.materialButtonOutlinedStyle).apply {
                text = "Xem CCCD"
                isAllCaps = false
                textSize = 12f
                setOnClickListener {
                    isEnabled = false
                    lifecycleScope.launch {
                        when (val detailRes = repository.getJoinRequestDetail(req.id)) {
                            is AppResult.Success -> {
                                val d = detailRes.data
                                tvInfo.text = buildString {
                                    append("👤 ${d.tenantFullName} (@${d.tenantUsername})\n")
                                    append("📞 SĐT: ${d.tenantPhone}\n")
                                    append("🏠 Xin vào: ${d.houseName} • ${d.roomName}\n")
                                    append("🪪 CCCD gốc: ${d.idCard} (đã ghi Audit Log)")
                                    if (d.hometown.isNotBlank()) append("\n📍 Quê quán: ${d.hometown}")
                                    if (d.note.isNotBlank()) append("\n💬 Ghi chú: ${d.note}")
                                }
                            }
                            is AppResult.Error -> {
                                isEnabled = true
                                if (!handleAuthError(detailRes)) {
                                    Toast.makeText(this@MainActivity, detailRes.message, Toast.LENGTH_LONG).show()
                                }
                            }
                        }
                    }
                }
            }

            val btnReject = MaterialButton(this, null, com.google.android.material.R.attr.materialButtonOutlinedStyle).apply {
                text = "Từ chối"
                isAllCaps = false
                textSize = 12f
                layoutParams = LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.WRAP_CONTENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT
                ).apply { marginStart = (6 * density).toInt() }
                setOnClickListener {
                    listDialog.dismiss()
                    askReasonAndExecute(
                        title = "Từ chối yêu cầu của ${req.tenantFullName}",
                        hintText = "Lý do từ chối (tối thiểu 5 ký tự)",
                        action = { reason -> repository.rejectJoinRequest(req.id, reason) },
                        onSuccess = {
                            Toast.makeText(this@MainActivity, "Đã từ chối yêu cầu", Toast.LENGTH_SHORT).show()
                            reloadAllData()
                        }
                    )
                }
            }

            val btnApprove = MaterialButton(this).apply {
                text = "Duyệt"
                isAllCaps = false
                textSize = 12f
                layoutParams = LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.WRAP_CONTENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT
                ).apply { marginStart = (6 * density).toInt() }
                setOnClickListener {
                    listDialog.dismiss()
                    showApproveJoinRequestDialog(req)
                }
            }

            btnRow.addView(btnRevealId)
            btnRow.addView(btnReject)
            btnRow.addView(btnApprove)
            card.addView(btnRow)
            container.addView(card)
        }

        trackAndShow(listDialog)
    }

    private fun showApproveJoinRequestDialog(req: JoinRequest) {
        val density = resources.displayMetrics.density
        val pad = (20 * density).toInt()
        val container = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(pad, pad / 2, pad, pad / 2)
        }

        val targetRoomPrice = roomsList.firstOrNull { it.id == req.roomId }?.price ?: 0L
        val todayStr = SimpleDateFormat("dd/MM/yyyy", Locale.getDefault()).format(Date())

        val etStartDate = EditText(this).apply {
            hint = "Ngày bắt đầu thuê (dd/MM/yyyy)"
            setText(todayStr)
            isSingleLine = true
        }
        val etDeposit = EditText(this).apply {
            hint = "Tiền cọc hợp đồng (VNĐ)"
            inputType = InputType.TYPE_CLASS_NUMBER
            setText(targetRoomPrice.toString())
            isSingleLine = true
        }
        container.addView(TextView(this).apply { text = "Ngày bắt đầu thuê:"; textSize = 12f })
        container.addView(etStartDate)
        container.addView(TextView(this).apply {
            text = "Tiền đặt cọc (VNĐ):"
            textSize = 12f
            setPadding(0, (8 * density).toInt(), 0, 0)
        })
        container.addView(etDeposit)

        val dialog = AlertDialog.Builder(this)
            .setTitle("Duyệt ${req.tenantFullName} vào ${req.roomName}")
            .setMessage("Xác nhận ngày nhận phòng và tiền cọc để tự động tạo hồ sơ cư dân & liên kết tài khoản:")
            .setView(container)
            .setPositiveButton("Xác nhận Duyệt", null)
            .setNegativeButton("Hủy", null)
            .create()

        dialog.setOnShowListener {
            val btnPos = dialog.getButton(AlertDialog.BUTTON_POSITIVE)
            val btnNeg = dialog.getButton(AlertDialog.BUTTON_NEGATIVE)
            btnPos.setOnClickListener {
                val startDate = etStartDate.text?.toString()?.trim().orEmpty()
                val deposit = etDeposit.text?.toString()?.trim()?.toLongOrNull()
                if (startDate.isEmpty()) {
                    etStartDate.error = "Nhập ngày bắt đầu"
                    return@setOnClickListener
                }
                if (deposit == null || deposit < 0L) {
                    etDeposit.error = "Tiền cọc không hợp lệ"
                    return@setOnClickListener
                }
                btnPos.isEnabled = false
                btnNeg.isEnabled = false
                lifecycleScope.launch {
                    try {
                        when (val res = repository.approveJoinRequest(req.id, startDate, deposit)) {
                            is AppResult.Success -> {
                                Toast.makeText(
                                    this@MainActivity,
                                    "Đã duyệt ${req.tenantFullName} vào ${req.roomName}!",
                                    Toast.LENGTH_LONG
                                ).show()
                                dialog.dismiss()
                                reloadAllData()
                            }
                            is AppResult.Error -> {
                                if (handleAuthError(res)) {
                                    dialog.dismiss()
                                } else {
                                    Toast.makeText(this@MainActivity, res.message, Toast.LENGTH_LONG).show()
                                }
                            }
                        }
                    } finally {
                        if (dialog.isShowing) {
                            btnPos.isEnabled = true
                            btnNeg.isEnabled = true
                        }
                    }
                }
            }
        }
        trackAndShow(dialog)
    }

    // ==================== HỘP THOẠI TIỆN ÍCH CHUNG & ĐỔI MẬT KHẨU ====================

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

    private fun showChangeOwnPasswordDialog() {
        val view = LayoutInflater.from(this).inflate(R.layout.dialog_change_password, null)
        val etOld = view.findViewById<TextInputEditText>(R.id.etOldPass)
        val etNew = view.findViewById<TextInputEditText>(R.id.etNewPass)
        val etConfirm = view.findViewById<TextInputEditText>(R.id.etConfirmNewPass)

        val dialog = AlertDialog.Builder(this)
            .setTitle("Đổi mật khẩu Chủ trọ")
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
                PasswordPolicy.validate(newPass, currentLandlord?.username, currentLandlord?.phone)?.let {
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

    // ==================== DIALOG PHÒNG TRỌ (GẮN THEO DÃY TRỌ) ====================

    private fun showRoomDialog(room: Room?) {
        if (housesList.isEmpty()) {
            Toast.makeText(this, "Vui lòng tạo Dãy trọ trước khi thêm phòng!", Toast.LENGTH_SHORT).show()
            showHouseDialog(null)
            return
        }

        val view = LayoutInflater.from(this).inflate(R.layout.dialog_room, null)
        val spinnerHouse = view.findViewById<Spinner>(R.id.spinnerRoomHouse)
        val etName = view.findViewById<TextInputEditText>(R.id.etRoomName)
        val etPrice = view.findViewById<TextInputEditText>(R.id.etRoomPrice)
        val etArea = view.findViewById<TextInputEditText>(R.id.etRoomArea)
        val etDesc = view.findViewById<TextInputEditText>(R.id.etRoomDesc)
        val cbOccupied = view.findViewById<CheckBox>(R.id.cbRoomOccupied)

        val houses = housesList
        spinnerHouse.adapter = ArrayAdapter(this, android.R.layout.simple_spinner_dropdown_item, houses.map { it.name })

        if (room != null) {
            val houseIdx = houses.indexOfFirst { it.id == room.houseId }.coerceAtLeast(0)
            spinnerHouse.setSelection(houseIdx)
            etName.setText(room.name)
            etPrice.setText(room.price.toString())
            etArea.setText(room.area.toString())
            etDesc.setText(room.description)
            cbOccupied.isChecked = room.isOccupied
        } else {
            val defaultHouseIdx = selectedHouseId?.let { id -> houses.indexOfFirst { it.id == id } }?.takeIf { it >= 0 } ?: 0
            spinnerHouse.setSelection(defaultHouseIdx)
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
                val chosenHouse = houses[spinnerHouse.selectedItemPosition]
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
                            repository.createRoom(name, price, area, status, desc, houseId = chosenHouse.id)
                        } else {
                            repository.updateRoom(room.id, name, price, area, status, desc, houseId = chosenHouse.id)
                        }
                        when (result) {
                            is AppResult.Success -> {
                                val msg = if (room == null) "Đã thêm $name (${chosenHouse.name})" else "Đã cập nhật $name"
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

    private fun confirmCheckoutRoom(room: Room) {
        showConfirmAndExecute(
            title = "Trả phòng ${room.name}",
            message = "Xác nhận khách trả ${room.name} (${room.houseName})? Hồ sơ khách đang ở phòng này sẽ kết thúc, tài khoản khách được gỡ liên kết phòng và mã QR cũ được thu hồi.",
            positiveLabel = "Trả phòng",
            action = { repository.checkoutRoom(room.id) },
            successMessage = "${room.name} đã chuyển sang Phòng trống"
        )
    }

    private fun confirmDeleteRoom(room: Room) {
        showConfirmAndExecute(
            title = "Xóa ${room.name}",
            message = "Bạn có chắc muốn xóa ${room.name}? Phòng đã có hóa đơn thanh toán sẽ được hệ thống giữ lại để bảo vệ lịch sử công nợ.",
            positiveLabel = "Xóa",
            action = { repository.deleteRoom(room.id) },
            successMessage = "Đã xóa ${room.name}"
        )
    }

    // ==================== DIALOG KHÁCH THUÊ ====================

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
        val etDeposit = view.findViewById<TextInputEditText>(R.id.etTenantDeposit)

        val roomLabels = rooms.map { r ->
            val stateText = if (r.isOccupied) "Đang thuê" else "Trống"
            val housePrefix = r.houseName.takeIf { it.isNotBlank() }?.let { "$it • " }.orEmpty()
            "$housePrefix${r.name} - ${CurrencyUtils.formatVnd(r.price)} ($stateText)"
        }
        spinnerRoom.adapter = ArrayAdapter(this, android.R.layout.simple_spinner_dropdown_item, roomLabels)

        val todayStr = SimpleDateFormat("dd/MM/yyyy", Locale.getDefault()).format(Date())

        if (tenant != null) {
            etName.setText(tenant.fullName)
            etPhone.setText(tenant.phone)
            etIdCard.setText(tenant.idCard)
            etHometown.setText(tenant.hometown)
            etStartDate.setText(tenant.startDate)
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
            .setTitle(if (tenant == null) "Thêm khách thuê trực tiếp" else "Sửa thông tin khách thuê")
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
                    etIdCard.error = "Vui lòng nhập số CCCD/CMND (9 hoặc 12 số)"
                    return@setOnClickListener
                }
                if (startDate.isEmpty()) {
                    etStartDate.error = "Vui lòng nhập ngày bắt đầu thuê"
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
                                deposit = deposit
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
                                deposit = deposit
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
            title = "Trả phòng / Xóa khách thuê",
            message = "Xác nhận xóa khách thuê ${tenant.fullName} (${tenant.roomName})? Tài khoản khách sẽ được gỡ liên kết phòng và trạng thái phòng được đồng bộ tự động.",
            positiveLabel = "Xác nhận",
            action = { repository.deleteTenant(tenant.id) },
            successMessage = "Đã xóa khách thuê ${tenant.fullName}"
        )
    }

    private fun dialPhone(phone: String) {
        val intent = Intent(Intent.ACTION_DIAL, Uri.parse("tel:$phone"))
        startActivity(intent)
    }

    // ==================== DIALOG HÓA ĐƠN (THEO ĐƠN GIÁ TỪNG DÃY TRỌ) ====================

    private fun houseForRoom(room: Room): BoardingHouse? =
        housesList.firstOrNull { it.id == room.houseId }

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

        cbPaid.visibility = View.GONE
        listOf(etRoomPrice, etElectricRate, etWaterRate, etServiceFee).forEach { it.isEnabled = false }

        val roomLabels = rooms.map { r ->
            val housePrefix = r.houseName.takeIf { it.isNotBlank() }?.let { "$it • " }.orEmpty()
            "$housePrefix${r.name} (${r.tenantName ?: "Trống"})"
        }
        spinnerRoom.adapter = ArrayAdapter(this, android.R.layout.simple_spinner_dropdown_item, roomLabels)

        var previewJob: Job? = null
        var suppressWatcher = false
        var dialogRef: AlertDialog? = null

        fun selectedRoom(): Room = rooms[spinnerRoom.selectedItemPosition]

        fun computeLocalDraft(room: Room, oldE: Int, newE: Int, oldW: Int, newW: Int): BillingCalculator.Breakdown? {
            val h = houseForRoom(room)
            val eRate = h?.electricRate ?: 3500L
            val wRate = h?.waterRate ?: 15000L
            val sFee = h?.serviceFee ?: 100000L
            return try {
                BillingCalculator.calculate(
                    oldElectric = oldE.toLong(),
                    newElectric = newE.toLong(),
                    oldWater = oldW.toLong(),
                    newWater = newW.toLong(),
                    roomPrice = room.price,
                    serviceFee = sFee,
                    electricTiers = BillingCalculator.parseTiers(h?.electricTiers, eRate),
                    waterTiers = BillingCalculator.parseTiers(h?.waterTiers, wRate)
                )
            } catch (_: Exception) {
                null
            }
        }

        fun refreshPreview() {
            if (suppressWatcher) return
            previewJob?.cancel()

            if (invoice != null) {
                tvTotalPreview.text = "Tổng tiền sẽ được hệ thống tính lại khi lưu"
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
                "Tạm tính: ${CurrencyUtils.formatVnd(draft.total)} (Server tính theo đơn giá dãy trọ)"
            } else {
                "Chỉ số tiêu thụ không hợp lệ"
            }

            if (dialogRef?.isShowing != true) return
            val initOldE = if (etOldElectric.isEnabled) oldE else null
            val initOldW = if (etOldWater.isEnabled) oldW else null
            previewJob = lifecycleScope.launch {
                delay(250)
                when (val res = repository.previewInvoice(room.id, newE, newW, initOldE, initOldW)) {
                    is AppResult.Success -> {
                        val dto = res.data
                        if (dialogRef?.isShowing == true && selectedRoom().id == room.id) {
                            tvTotalPreview.text = "Tạm tính từ Server: ${CurrencyUtils.formatVnd(dto.totalAmount)} (chốt khi lưu)"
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
            val h = houseForRoom(room)
            suppressWatcher = true
            etRoomPrice.setText(room.price.toString())
            etElectricRate.setText((h?.electricRate ?: 3500L).toString())
            etWaterRate.setText((h?.waterRate ?: 15000L).toString())
            etServiceFee.setText((h?.serviceFee ?: 100000L).toString())

            val lastInvoice = invoicesList.filter { it.roomId == roomId }.maxByOrNull { it.id }
            if (lastInvoice != null) {
                etOldElectric.setText(lastInvoice.newElectric.toString())
                etOldElectric.isEnabled = false
                etOldWater.setText(lastInvoice.newWater.toString())
                etOldWater.isEnabled = false
                etNewElectric.setText(lastInvoice.newElectric.toString())
                etNewWater.setText(lastInvoice.newWater.toString())
            } else {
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
                                    Toast.makeText(this@MainActivity, "Đã lập hóa đơn cho ${room.name}", Toast.LENGTH_SHORT).show()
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
                } else {
                    askReasonAndExecute(
                        title = "Lý do chỉnh sửa hóa đơn",
                        hintText = "VD: Ghi nhầm chỉ số công tơ",
                        action = { reason -> repository.updateInvoiceReadings(invoice.id, newE, newW, reason) },
                        onSuccess = {
                            Toast.makeText(this, "Đã cập nhật hóa đơn", Toast.LENGTH_SHORT).show()
                            dialog.dismiss()
                            reloadAllData()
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

    private fun confirmDeleteInvoice(invoice: Invoice) {
        showConfirmAndExecute(
            title = "Xóa hóa đơn",
            message = "Bạn có chắc muốn xóa hóa đơn ${invoice.roomName} kỳ ${invoice.monthYear}?",
            positiveLabel = "Xóa",
            action = { repository.deleteInvoice(invoice.id, "Xóa hóa đơn chưa thanh toán") },
            successMessage = "Đã xóa hóa đơn"
        )
    }

    private fun confirmGenerateDraftInvoices() {
        val currentMonth = SimpleDateFormat("MM/yyyy", Locale.getDefault()).format(Date())
        val density = resources.displayMetrics.density
        val padH = (20 * density).toInt()
        val padV = (10 * density).toInt()
        val container = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(padH, padV, padH, padV)
        }
        val etMonth = EditText(this).apply {
            hint = "Kỳ hóa đơn (MM/yyyy)"
            setText(currentMonth)
            isSingleLine = true
        }
        container.addView(etMonth)

        val dialog = AlertDialog.Builder(this)
            .setTitle("Tạo hóa đơn nháp hàng tháng")
            .setMessage("Hệ thống sẽ tạo sẵn hóa đơn bản nháp (ẩn với khách) cho tất cả phòng đang thuê chưa có hóa đơn kỳ này.")
            .setView(container)
            .setPositiveButton("Tạo nháp", null)
            .setNegativeButton("Hủy", null)
            .create()

        dialog.setOnShowListener {
            val btnPos = dialog.getButton(AlertDialog.BUTTON_POSITIVE)
            btnPos.setOnClickListener {
                val month = etMonth.text?.toString()?.trim().orEmpty()
                if (!MONTH_YEAR_REGEX.matches(month)) {
                    etMonth.error = "Nhập đúng định dạng MM/yyyy"
                    return@setOnClickListener
                }
                btnPos.isEnabled = false
                lifecycleScope.launch {
                    when (val res = repository.generateDraftInvoices(month, selectedHouseId)) {
                        is AppResult.Success -> {
                            val data = res.data
                            Toast.makeText(
                                this@MainActivity,
                                "Kỳ ${data.monthYear}: đã tạo ${data.createdCount} nháp (bỏ qua ${data.skippedCount} phòng đã có).",
                                Toast.LENGTH_LONG
                            ).show()
                            dialog.dismiss()
                            reloadAllData()
                        }
                        is AppResult.Error -> {
                            btnPos.isEnabled = true
                            if (!handleAuthError(res)) {
                                Toast.makeText(this@MainActivity, res.message, Toast.LENGTH_LONG).show()
                            }
                        }
                    }
                }
            }
        }
        trackAndShow(dialog)
    }

    /** Cách 1 (Chủ trọ ít phòng): Chốt chỉ số điện/nước & phát hành trực tiếp từng hóa đơn nháp. */
    private fun showPublishSingleDraftDialog(invoice: Invoice) {
        val density = resources.displayMetrics.density
        val pad = (18 * density).toInt()
        val container = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(pad, pad / 2, pad, pad / 2)
        }
        val tvInfo = TextView(this).apply {
            text = "${invoice.houseName} • ${invoice.roomName} (Kỳ ${invoice.monthYear})\nĐiện cũ: ${invoice.oldElectric} kWh • Nước cũ: ${invoice.oldWater} m³"
            textSize = 13f
        }
        val etNewE = EditText(this).apply {
            hint = "Chỉ số điện mới (>= ${invoice.oldElectric})"
            inputType = InputType.TYPE_CLASS_NUMBER
            setText(invoice.newElectric.toString())
        }
        val etNewW = EditText(this).apply {
            hint = "Chỉ số nước mới (>= ${invoice.oldWater})"
            inputType = InputType.TYPE_CLASS_NUMBER
            setText(invoice.newWater.toString())
        }
        container.addView(tvInfo)
        container.addView(etNewE)
        container.addView(etNewW)

        val dialog = AlertDialog.Builder(this)
            .setTitle("Chốt số & Phát hành hóa đơn")
            .setView(container)
            .setPositiveButton("Phát hành", null)
            .setNegativeButton("Hủy", null)
            .create()

        dialog.setOnShowListener {
            val btnPos = dialog.getButton(AlertDialog.BUTTON_POSITIVE)
            btnPos.setOnClickListener {
                val newE = etNewE.text?.toString()?.toIntOrNull()
                val newW = etNewW.text?.toString()?.toIntOrNull()
                if (newE == null || newE < invoice.oldElectric) {
                    etNewE.error = "Số điện mới phải >= ${invoice.oldElectric}"
                    return@setOnClickListener
                }
                if (newW == null || newW < invoice.oldWater) {
                    etNewW.error = "Số nước mới phải >= ${invoice.oldWater}"
                    return@setOnClickListener
                }
                btnPos.isEnabled = false
                lifecycleScope.launch {
                    when (val res = repository.publishSingleInvoice(invoice.id, newE, newW)) {
                        is AppResult.Success -> {
                            Toast.makeText(
                                this@MainActivity,
                                "Đã phát hành hóa đơn ${invoice.roomName}: ${CurrencyUtils.formatVnd(res.data.totalAmount)}",
                                Toast.LENGTH_LONG
                            ).show()
                            dialog.dismiss()
                            reloadAllData()
                        }
                        is AppResult.Error -> {
                            btnPos.isEnabled = true
                            if (!handleAuthError(res)) {
                                Toast.makeText(this@MainActivity, res.message, Toast.LENGTH_LONG).show()
                            }
                        }
                    }
                }
            }
        }
        trackAndShow(dialog)
    }

    /** Cách 2 (Chủ trọ nhiều phòng): Chốt chỉ số điện/nước hàng loạt cho tất cả hóa đơn bản nháp cùng lúc. */
    private fun showBatchPublishDialog() {
        val drafts = invoicesList.filter { it.isDraft }
        if (drafts.isEmpty()) {
            Toast.makeText(this, "Chưa có hóa đơn bản nháp nào. Hãy bấm 'Tạo nháp tháng' trước.", Toast.LENGTH_LONG).show()
            return
        }
        val density = resources.displayMetrics.density
        val pad = (16 * density).toInt()
        val scroll = ScrollView(this)
        val container = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(pad, pad / 2, pad, pad / 2)
        }
        scroll.addView(container)

        val rows = mutableListOf<Triple<Invoice, EditText, EditText>>()
        for (draft in drafts) {
            val tvTitle = TextView(this).apply {
                text = "${draft.houseName} • ${draft.roomName} (${draft.monthYear})"
                textSize = 14f
                setPadding(0, (8 * density).toInt(), 0, 2)
            }
            val rowInputs = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
            }
            val etE = EditText(this).apply {
                hint = "Điện mới (cũ ${draft.oldElectric})"
                inputType = InputType.TYPE_CLASS_NUMBER
                setText(draft.newElectric.toString())
                layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
            }
            val etW = EditText(this).apply {
                hint = "Nước mới (cũ ${draft.oldWater})"
                inputType = InputType.TYPE_CLASS_NUMBER
                setText(draft.newWater.toString())
                layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
            }
            rowInputs.addView(etE)
            rowInputs.addView(etW)
            container.addView(tvTitle)
            container.addView(rowInputs)
            rows += Triple(draft, etE, etW)
        }

        val dialog = AlertDialog.Builder(this)
            .setTitle("Chốt số hàng loạt (${drafts.size} phòng)")
            .setView(scroll)
            .setPositiveButton("Phát hành tất cả", null)
            .setNegativeButton("Hủy", null)
            .create()

        dialog.setOnShowListener {
            val btnPos = dialog.getButton(AlertDialog.BUTTON_POSITIVE)
            btnPos.setOnClickListener {
                val items = mutableListOf<BatchPublishItemRequest>()
                for ((draft, etE, etW) in rows) {
                    val newE = etE.text?.toString()?.toIntOrNull()
                    val newW = etW.text?.toString()?.toIntOrNull()
                    if (newE == null || newE < draft.oldElectric) {
                        etE.error = ">= ${draft.oldElectric}"
                        etE.requestFocus()
                        return@setOnClickListener
                    }
                    if (newW == null || newW < draft.oldWater) {
                        etW.error = ">= ${draft.oldWater}"
                        etW.requestFocus()
                        return@setOnClickListener
                    }
                    items += BatchPublishItemRequest(draft.id, newE, newW)
                }
                btnPos.isEnabled = false
                lifecycleScope.launch {
                    when (val res = repository.batchPublishInvoices(items)) {
                        is AppResult.Success -> {
                            Toast.makeText(
                                this@MainActivity,
                                "Đã chốt số và phát hành ${res.data.size} hóa đơn!",
                                Toast.LENGTH_LONG
                            ).show()
                            dialog.dismiss()
                            reloadAllData()
                        }
                        is AppResult.Error -> {
                            btnPos.isEnabled = true
                            if (!handleAuthError(res)) {
                                Toast.makeText(this@MainActivity, res.message, Toast.LENGTH_LONG).show()
                            }
                        }
                    }
                }
            }
        }
        trackAndShow(dialog)
    }

    private data class ReloadBundle(
        val me: AppResult<UserAccount>,
        val houses: AppResult<List<BoardingHouse>>,
        val stats: AppResult<DashboardStats>,
        val rooms: AppResult<List<Room>>,
        val tenants: AppResult<List<Tenant>>,
        val invoices: AppResult<List<Invoice>>,
        val joinRequests: AppResult<List<JoinRequest>>
    )

    companion object {
        private val MONTH_YEAR_REGEX = Regex("^(0[1-9]|1[0-2])/\\d{4}$")
    }
}
