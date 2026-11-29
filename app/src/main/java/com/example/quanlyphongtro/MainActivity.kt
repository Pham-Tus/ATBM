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
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import com.example.quanlyphongtro.adapter.InvoiceAdapter
import com.example.quanlyphongtro.adapter.RoomAdapter
import com.example.quanlyphongtro.adapter.TenantAdapter
import com.example.quanlyphongtro.adapter.UserAdapter
import com.example.quanlyphongtro.data.DatabaseHelper
import com.example.quanlyphongtro.model.Invoice
import com.example.quanlyphongtro.model.Room
import com.example.quanlyphongtro.model.Tenant
import com.example.quanlyphongtro.model.UserAccount
import com.example.quanlyphongtro.util.CurrencyUtils
import com.example.quanlyphongtro.util.SessionManager
import com.google.android.material.bottomnavigation.BottomNavigationView
import com.google.android.material.button.MaterialButton
import com.google.android.material.card.MaterialCardView
import com.google.android.material.chip.Chip
import com.google.android.material.chip.ChipGroup
import com.google.android.material.floatingactionbutton.ExtendedFloatingActionButton
import com.google.android.material.textfield.TextInputEditText
import com.google.android.material.textfield.TextInputLayout
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

class MainActivity : AppCompatActivity() {

    private lateinit var dbHelper: DatabaseHelper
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

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        dbHelper = DatabaseHelper(this)
        sessionManager = SessionManager(this)

        val currentUser = dbHelper.getUserById(sessionManager.getUserId())
        if (currentUser == null || !currentUser.isActive) {
            logoutToLogin()
            return
        }
        if (!currentUser.isAdmin) {
            startActivity(Intent(this, TenantPortalActivity::class.java))
            finish()
            return
        }

        setContentView(R.layout.activity_main)

        initViews(currentUser)
        setupAdapters(currentUser.id)
        setupListeners(currentUser.id)
        switchTab(R.id.nav_rooms)
    }

    private fun initViews(currentUser: UserAccount) {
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

        tvWelcomeUser.text = "Xin chào, ${currentUser.fullName} (@${currentUser.username})"
        tvRoleBadgeHeader.text = "ADMIN"

        recyclerView.layoutManager = LinearLayoutManager(this)
    }

    private fun setupAdapters(currentUserId: Long) {
        roomAdapter = RoomAdapter(
            rooms = emptyList(),
            readOnly = false,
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
            onEdit = { tenant -> showTenantDialog(tenant = tenant) },
            onDelete = { tenant -> confirmDeleteTenant(tenant) }
        )

        invoiceAdapter = InvoiceAdapter(
            invoices = emptyList(),
            readOnly = false,
            onTogglePaid = { invoice ->
                val newState = !invoice.isPaid
                dbHelper.toggleInvoicePaid(invoice.id, newState)
                val msg = if (newState) "Đã xác nhận thu tiền!" else "Đã chuyển về chưa thu!"
                Toast.makeText(this, msg, Toast.LENGTH_SHORT).show()
                refreshData()
            },
            onEdit = { invoice -> showInvoiceDialog(invoice = invoice) },
            onDelete = { invoice -> confirmDeleteInvoice(invoice) }
        )

        userAdapter = UserAdapter(
            users = emptyList(),
            currentUserId = currentUserId,
            onResetPassword = { user -> showResetUserPasswordDialog(user) },
            onToggleLock = { user ->
                val newActive = !user.isActive
                dbHelper.toggleUserActive(user.id, newActive)
                val statusMsg = if (newActive) "Đã mở khóa @${user.username}" else "Đã khóa @${user.username}"
                Toast.makeText(this, statusMsg, Toast.LENGTH_SHORT).show()
                refreshData()
            },
            onEdit = { user -> showAdminUserDialog(user) },
            onDelete = { user -> confirmDeleteUser(user) }
        )
    }

    private fun setupListeners(currentUserId: Long) {
        bottomNav.setOnItemSelectedListener { item ->
            switchTab(item.itemId)
            true
        }

        etSearch.addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) {}
            override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) {
                refreshListOnly()
            }
            override fun afterTextChanged(s: Editable?) {}
        })

        chipGroupFilter.setOnCheckedStateChangeListener { _, _ ->
            refreshListOnly()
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
            showChangeOwnPasswordDialog(currentUserId)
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
        chipFilterAll.isChecked = true

        when (tabId) {
            R.id.nav_rooms -> {
                cardAdminPanel.visibility = View.GONE
                recyclerView.adapter = roomAdapter
                etSearch.hint = "Tìm theo tên phòng, khách thuê, tiện ích..."
                chipGroupFilter.visibility = View.VISIBLE
                chipFilterOption1.text = "Phòng trống"
                chipFilterOption2.text = "Đang thuê"
                fabAdd.text = "Thêm phòng"
            }
            R.id.nav_tenants -> {
                cardAdminPanel.visibility = View.GONE
                recyclerView.adapter = tenantAdapter
                etSearch.hint = "Tìm theo tên khách, SĐT, CCCD, phòng..."
                chipGroupFilter.visibility = View.GONE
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
        refreshData()
    }

    private fun refreshData() {
        updateDashboard()
        refreshListOnly()
    }

    private fun updateDashboard() {
        val stats = dbHelper.getDashboardStats()
        tvStatRooms.text = "${stats.availableRooms} / ${stats.totalRooms} phòng"
        tvStatTenants.text = "${stats.occupiedRooms} phòng (${stats.totalTenants} khách)"
        tvStatUnpaid.text = CurrencyUtils.formatVnd(stats.unpaidAmount)

        tvAdminOccupancy.text = "Lấp đầy: ${stats.occupancyPercent}% (${stats.occupiedRooms}/${stats.totalRooms})"
        pbOccupancy.progress = stats.occupancyPercent
        tvAdminPaidTotal.text = CurrencyUtils.formatVnd(stats.paidAmount)
        tvAdminDepositTotal.text = CurrencyUtils.formatVnd(stats.totalDeposit)
        tvAdminRateInfo.text = "Đơn giá mặc định: Điện ${CurrencyUtils.formatVnd(sessionManager.defaultElectricRate)}/kWh • Nước ${CurrencyUtils.formatVnd(sessionManager.defaultWaterRate)}/m³"
    }

    private fun refreshListOnly() {
        val query = etSearch.text.toString().trim().lowercase(Locale.getDefault())
        val checkedChipId = chipGroupFilter.checkedChipId

        when (currentTab) {
            R.id.nav_rooms -> {
                var list = dbHelper.getAllRooms()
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
                var list = dbHelper.getAllTenants()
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
                updateEmptyState(list.isEmpty(), "Chưa có khách thuê nào.")
            }

            R.id.nav_invoices -> {
                var list = dbHelper.getAllInvoices()
                if (checkedChipId == R.id.chipFilterOption1) {
                    list = list.filter { !it.isPaid }
                } else if (checkedChipId == R.id.chipFilterOption2) {
                    list = list.filter { it.isPaid }
                }
                if (query.isNotEmpty()) {
                    list = list.filter {
                        it.roomName.lowercase().contains(query) ||
                            it.tenantName.lowercase().contains(query) ||
                            it.monthYear.lowercase().contains(query)
                    }
                }
                invoiceAdapter.submitList(list)
                updateEmptyState(list.isEmpty(), "Chưa có hóa đơn nào.")
            }

            R.id.nav_admin -> {
                var list = dbHelper.getAllUsers()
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
                updateEmptyState(list.isEmpty(), "Không tìm thấy tài khoản nào.")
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

        val rooms = dbHelper.getAllRooms()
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
            if (existingUser.id == sessionManager.getUserId()) {
                cbActive.isEnabled = false
                spinnerRole.isEnabled = false
            }
        } else {
            etPassword.setText("123456")
        }

        val dialog = AlertDialog.Builder(this)
            .setTitle(if (existingUser == null) "Tạo tài khoản mới" else "Cập nhật @${existingUser.username}")
            .setView(view)
            .setPositiveButton("Lưu", null)
            .setNegativeButton("Hủy", null)
            .create()

        dialog.setOnShowListener {
            dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener {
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
                    if (dbHelper.isUsernameTaken(username)) {
                        etUsername.error = "Tên đăng nhập đã tồn tại"
                        return@setOnClickListener
                    }
                    if (password.length < 6) {
                        etPassword.error = "Mật khẩu tối thiểu 6 ký tự"
                        return@setOnClickListener
                    }

                    val newId = dbHelper.registerUser(
                        username = username,
                        passwordPlain = password,
                        fullName = fullName,
                        phone = phone,
                        role = role,
                        roomId = selectedRoomId
                    )
                    if (!cbActive.isChecked && newId > 0) {
                        dbHelper.toggleUserActive(newId, false)
                    }
                    Toast.makeText(this, "Đã tạo tài khoản @$username", Toast.LENGTH_SHORT).show()
                } else {
                    dbHelper.updateUserByAdmin(
                        userId = existingUser.id,
                        fullName = fullName,
                        phone = phone,
                        role = role,
                        roomId = selectedRoomId,
                        isActive = cbActive.isChecked
                    )
                    if (existingUser.id == sessionManager.getUserId()) {
                        tvWelcomeUser.text = "Xin chào, $fullName (@${existingUser.username})"
                    }
                    Toast.makeText(this, "Đã cập nhật @${existingUser.username}", Toast.LENGTH_SHORT).show()
                }
                refreshData()
                dialog.dismiss()
            }
        }
        dialog.show()
    }

    private fun showResetUserPasswordDialog(user: UserAccount) {
        val input = EditText(this).apply {
            hint = "Nhập mật khẩu mới (tối thiểu 6 ký tự)"
            setText("123456")
            setPadding(48, 36, 48, 36)
        }

        AlertDialog.Builder(this)
            .setTitle("Đặt lại mật khẩu @${user.username}")
            .setMessage("Nhập mật khẩu mới cho tài khoản ${user.fullName}:")
            .setView(input)
            .setPositiveButton("Đặt lại") { _, _ ->
                val newPass = input.text.toString().trim()
                if (newPass.length < 6) {
                    Toast.makeText(this, "Mật khẩu phải từ 6 ký tự trở lên!", Toast.LENGTH_SHORT).show()
                } else {
                    dbHelper.resetPassword(user.id, newPass)
                    Toast.makeText(this, "Đã đặt lại mật khẩu cho @${user.username}", Toast.LENGTH_SHORT).show()
                }
            }
            .setNegativeButton("Hủy", null)
            .show()
    }

    private fun confirmDeleteUser(user: UserAccount) {
        AlertDialog.Builder(this)
            .setTitle("Xóa tài khoản @${user.username}")
            .setMessage("Bạn có chắc muốn xóa tài khoản của ${user.fullName}? Thao tác này không xóa dữ liệu phòng trọ hay hóa đơn.")
            .setPositiveButton("Xóa") { _, _ ->
                dbHelper.deleteUser(user.id)
                Toast.makeText(this, "Đã xóa @${user.username}", Toast.LENGTH_SHORT).show()
                refreshData()
            }
            .setNegativeButton("Hủy", null)
            .show()
    }

    private fun showSystemSettingsDialog() {
        val view = LayoutInflater.from(this).inflate(R.layout.dialog_system_settings, null)
        val etElectric = view.findViewById<TextInputEditText>(R.id.etSettingElectricRate)
        val etWater = view.findViewById<TextInputEditText>(R.id.etSettingWaterRate)
        val etService = view.findViewById<TextInputEditText>(R.id.etSettingServiceFee)
        val etHotline = view.findViewById<TextInputEditText>(R.id.etSettingLandlordPhone)

        etElectric.setText(sessionManager.defaultElectricRate.toString())
        etWater.setText(sessionManager.defaultWaterRate.toString())
        etService.setText(sessionManager.defaultServiceFee.toString())
        etHotline.setText(sessionManager.landlordPhone)

        AlertDialog.Builder(this)
            .setTitle("Cấu hình đơn giá & Liên hệ")
            .setView(view)
            .setPositiveButton("Lưu cấu hình") { _, _ ->
                sessionManager.defaultElectricRate = etElectric.text?.toString()?.toLongOrNull() ?: 3500L
                sessionManager.defaultWaterRate = etWater.text?.toString()?.toLongOrNull() ?: 15000L
                sessionManager.defaultServiceFee = etService.text?.toString()?.toLongOrNull() ?: 100000L
                sessionManager.landlordPhone = etHotline.text?.toString()?.trim().orEmpty().ifEmpty { "0909888999" }
                updateDashboard()
                Toast.makeText(this, "Đã lưu cấu hình hệ thống!", Toast.LENGTH_SHORT).show()
            }
            .setNegativeButton("Hủy", null)
            .show()
    }

    private fun showChangeOwnPasswordDialog(userId: Long) {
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
            dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener {
                val oldPass = etOld.text?.toString().orEmpty()
                val newPass = etNew.text?.toString().orEmpty()
                val confirmPass = etConfirm.text?.toString().orEmpty()

                if (oldPass.isEmpty()) {
                    etOld.error = "Nhập mật khẩu hiện tại"
                    return@setOnClickListener
                }
                if (newPass.length < 6) {
                    etNew.error = "Mật khẩu mới tối thiểu 6 ký tự"
                    return@setOnClickListener
                }
                if (newPass != confirmPass) {
                    etConfirm.error = "Mật khẩu nhập lại không khớp"
                    return@setOnClickListener
                }

                if (dbHelper.changePassword(userId, oldPass, newPass)) {
                    Toast.makeText(this, "Đổi mật khẩu thành công!", Toast.LENGTH_SHORT).show()
                    dialog.dismiss()
                } else {
                    etOld.error = "Mật khẩu hiện tại không đúng"
                }
            }
        }
        dialog.show()
    }

    private fun logoutToLogin() {
        sessionManager.clearSession()
        val intent = Intent(this, LoginActivity::class.java)
        intent.flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK
        startActivity(intent)
        finish()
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
            dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener {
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

                if (room == null) {
                    dbHelper.insertRoom(
                        Room(
                            name = name,
                            price = price,
                            area = area,
                            status = status,
                            description = desc
                        )
                    )
                    Toast.makeText(this, "Đã thêm $name", Toast.LENGTH_SHORT).show()
                } else {
                    dbHelper.updateRoom(
                        room.copy(
                            name = name,
                            price = price,
                            area = area,
                            status = status,
                            description = desc
                        )
                    )
                    Toast.makeText(this, "Đã cập nhật $name", Toast.LENGTH_SHORT).show()
                }
                refreshData()
                dialog.dismiss()
            }
        }
        dialog.show()
    }

    private fun confirmCheckoutRoom(room: Room) {
        AlertDialog.Builder(this)
            .setTitle("Trả phòng ${room.name}")
            .setMessage("Xác nhận khách trả ${room.name}? Danh sách khách đang ở phòng này sẽ được kết thúc hợp đồng và phòng chuyển về trạng thái Trống.")
            .setPositiveButton("Trả phòng") { _, _ ->
                dbHelper.checkoutRoom(room.id)
                Toast.makeText(this, "${room.name} đã chuyển sang Phòng trống", Toast.LENGTH_SHORT).show()
                refreshData()
            }
            .setNegativeButton("Hủy", null)
            .show()
    }

    private fun confirmDeleteRoom(room: Room) {
        AlertDialog.Builder(this)
            .setTitle("Xóa ${room.name}")
            .setMessage("Bạn có chắc muốn xóa ${room.name}? Dữ liệu khách thuê và hóa đơn của phòng này cũng sẽ bị xóa.")
            .setPositiveButton("Xóa") { _, _ ->
                dbHelper.deleteRoom(room.id)
                Toast.makeText(this, "Đã xóa ${room.name}", Toast.LENGTH_SHORT).show()
                refreshData()
            }
            .setNegativeButton("Hủy", null)
            .show()
    }

    // ==================== DIALOG KHÁCH THUÊ ====================
    private fun showTenantDialog(tenant: Tenant?, preselectedRoomId: Long? = null) {
        val rooms = dbHelper.getAllRooms()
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
            dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener {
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

                if (tenant == null) {
                    dbHelper.insertTenant(
                        Tenant(
                            fullName = fullName,
                            phone = phone,
                            idCard = idCard,
                            hometown = hometown,
                            roomId = selectedRoom.id,
                            startDate = startDate,
                            deposit = deposit
                        )
                    )
                    Toast.makeText(this, "Đã thêm khách thuê vào ${selectedRoom.name}", Toast.LENGTH_SHORT).show()
                } else {
                    dbHelper.updateTenant(
                        tenant.copy(
                            fullName = fullName,
                            phone = phone,
                            idCard = idCard,
                            hometown = hometown,
                            roomId = selectedRoom.id,
                            startDate = startDate,
                            deposit = deposit
                        ),
                        oldRoomId = tenant.roomId
                    )
                    Toast.makeText(this, "Đã cập nhật thông tin khách thuê", Toast.LENGTH_SHORT).show()
                }
                refreshData()
                dialog.dismiss()
            }
        }
        dialog.show()
    }

    private fun confirmDeleteTenant(tenant: Tenant) {
        AlertDialog.Builder(this)
            .setTitle("Trả phòng / Xóa khách thuê")
            .setMessage("Xác nhận xóa khách thuê ${tenant.fullName} (${tenant.roomName})? Nếu phòng không còn khách nào khác, trạng thái phòng sẽ tự động chuyển về Phòng trống.")
            .setPositiveButton("Xác nhận") { _, _ ->
                dbHelper.deleteTenant(tenant)
                Toast.makeText(this, "Đã xóa khách thuê ${tenant.fullName}", Toast.LENGTH_SHORT).show()
                refreshData()
            }
            .setNegativeButton("Hủy", null)
            .show()
    }

    private fun dialPhone(phone: String) {
        val intent = Intent(Intent.ACTION_DIAL, Uri.parse("tel:$phone"))
        startActivity(intent)
    }

    // ==================== DIALOG HÓA ĐƠN ====================
    private fun showInvoiceDialog(invoice: Invoice?, preselectedRoomId: Long? = null) {
        val rooms = dbHelper.getAllRooms()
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

        val roomLabels = rooms.map { r ->
            val tenantInfo = r.tenantName ?: "Trống"
            "${r.name} ($tenantInfo)"
        }
        spinnerRoom.adapter = ArrayAdapter(this, android.R.layout.simple_spinner_dropdown_item, roomLabels)

        fun calculateTotal(): Long {
            val rPrice = etRoomPrice.text?.toString()?.toLongOrNull() ?: 0L
            val oldE = etOldElectric.text?.toString()?.toIntOrNull() ?: 0
            val newE = etNewElectric.text?.toString()?.toIntOrNull() ?: 0
            val eRate = etElectricRate.text?.toString()?.toLongOrNull() ?: 0L
            val oldW = etOldWater.text?.toString()?.toIntOrNull() ?: 0
            val newW = etNewWater.text?.toString()?.toIntOrNull() ?: 0
            val wRate = etWaterRate.text?.toString()?.toLongOrNull() ?: 0L
            val sFee = etServiceFee.text?.toString()?.toLongOrNull() ?: 0L

            val eCost = (newE - oldE).coerceAtLeast(0) * eRate
            val wCost = (newW - oldW).coerceAtLeast(0) * wRate
            val total = rPrice + eCost + wCost + sFee
            tvTotalPreview.text = "Tổng cộng: ${CurrencyUtils.formatVnd(total)}"
            return total
        }

        val calcWatcher = object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) {}
            override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) {
                calculateTotal()
            }
            override fun afterTextChanged(s: Editable?) {}
        }

        listOf(
            etRoomPrice, etOldElectric, etNewElectric, etElectricRate,
            etOldWater, etNewWater, etWaterRate, etServiceFee
        ).forEach { it.addTextChangedListener(calcWatcher) }

        val currentMonthYear = SimpleDateFormat("MM/yyyy", Locale.getDefault()).format(Date())
        val todayStr = SimpleDateFormat("dd/MM/yyyy", Locale.getDefault()).format(Date())

        if (invoice != null) {
            val idx = rooms.indexOfFirst { it.id == invoice.roomId }.coerceAtLeast(0)
            spinnerRoom.setSelection(idx)
            etMonth.setText(invoice.monthYear)
            etRoomPrice.setText(invoice.roomPrice.toString())
            etOldElectric.setText(invoice.oldElectric.toString())
            etNewElectric.setText(invoice.newElectric.toString())
            etElectricRate.setText(invoice.electricRate.toString())
            etOldWater.setText(invoice.oldWater.toString())
            etNewWater.setText(invoice.newWater.toString())
            etWaterRate.setText(invoice.waterRate.toString())
            etServiceFee.setText(invoice.serviceFee.toString())
            cbPaid.isChecked = invoice.isPaid
            calculateTotal()
        } else {
            etMonth.setText(currentMonthYear)
            etElectricRate.setText(sessionManager.defaultElectricRate.toString())
            etWaterRate.setText(sessionManager.defaultWaterRate.toString())
            etServiceFee.setText(sessionManager.defaultServiceFee.toString())

            val defaultRoomId = preselectedRoomId
                ?: rooms.firstOrNull { it.isOccupied }?.id
                ?: rooms.first().id
            val idx = rooms.indexOfFirst { it.id == defaultRoomId }.coerceAtLeast(0)
            spinnerRoom.setSelection(idx)

            spinnerRoom.onItemSelectedListener = object : AdapterView.OnItemSelectedListener {
                override fun onItemSelected(parent: AdapterView<*>?, v: View?, position: Int, id: Long) {
                    val selectedRoom = rooms[position]
                    etRoomPrice.setText(selectedRoom.price.toString())
                    val lastInvoice = dbHelper.getLastInvoiceForRoom(selectedRoom.id)
                    if (lastInvoice != null) {
                        etOldElectric.setText(lastInvoice.newElectric.toString())
                        etNewElectric.setText(lastInvoice.newElectric.toString())
                        etOldWater.setText(lastInvoice.newWater.toString())
                        etNewWater.setText(lastInvoice.newWater.toString())
                        etElectricRate.setText(lastInvoice.electricRate.toString())
                        etWaterRate.setText(lastInvoice.waterRate.toString())
                        etServiceFee.setText(lastInvoice.serviceFee.toString())
                    } else {
                        etOldElectric.setText("0")
                        etNewElectric.setText("0")
                        etOldWater.setText("0")
                        etNewWater.setText("0")
                        etElectricRate.setText(sessionManager.defaultElectricRate.toString())
                        etWaterRate.setText(sessionManager.defaultWaterRate.toString())
                        etServiceFee.setText(sessionManager.defaultServiceFee.toString())
                    }
                    calculateTotal()
                }
                override fun onNothingSelected(parent: AdapterView<*>?) {}
            }
        }

        val dialog = AlertDialog.Builder(this)
            .setTitle(if (invoice == null) "Lập hóa đơn tiền trọ" else "Chỉnh sửa hóa đơn")
            .setView(view)
            .setPositiveButton("Lưu hóa đơn", null)
            .setNegativeButton("Hủy", null)
            .create()

        dialog.setOnShowListener {
            dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener {
                val selectedRoom = rooms[spinnerRoom.selectedItemPosition]
                val monthYear = etMonth.text?.toString()?.trim().orEmpty()
                val roomPrice = etRoomPrice.text?.toString()?.toLongOrNull() ?: 0L
                val oldE = etOldElectric.text?.toString()?.toIntOrNull() ?: 0
                val newE = etNewElectric.text?.toString()?.toIntOrNull() ?: 0
                val eRate = etElectricRate.text?.toString()?.toLongOrNull() ?: 0L
                val oldW = etOldWater.text?.toString()?.toIntOrNull() ?: 0
                val newW = etNewWater.text?.toString()?.toIntOrNull() ?: 0
                val wRate = etWaterRate.text?.toString()?.toLongOrNull() ?: 0L
                val sFee = etServiceFee.text?.toString()?.toLongOrNull() ?: 0L

                if (monthYear.isEmpty()) {
                    etMonth.error = "Nhập tháng/năm"
                    return@setOnClickListener
                }
                if (newE < oldE) {
                    etNewElectric.error = "Số điện mới phải >= số cũ"
                    return@setOnClickListener
                }
                if (newW < oldW) {
                    etNewWater.error = "Số nước mới phải >= số cũ"
                    return@setOnClickListener
                }

                val total = calculateTotal()

                if (invoice == null) {
                    dbHelper.insertInvoice(
                        Invoice(
                            roomId = selectedRoom.id,
                            monthYear = monthYear,
                            roomPrice = roomPrice,
                            oldElectric = oldE,
                            newElectric = newE,
                            electricRate = eRate,
                            oldWater = oldW,
                            newWater = newW,
                            waterRate = wRate,
                            serviceFee = sFee,
                            totalAmount = total,
                            isPaid = cbPaid.isChecked,
                            createdDate = todayStr
                        )
                    )
                    Toast.makeText(this, "Đã lập hóa đơn cho ${selectedRoom.name}", Toast.LENGTH_SHORT).show()
                } else {
                    dbHelper.updateInvoice(
                        invoice.copy(
                            roomId = selectedRoom.id,
                            monthYear = monthYear,
                            roomPrice = roomPrice,
                            oldElectric = oldE,
                            newElectric = newE,
                            electricRate = eRate,
                            oldWater = oldW,
                            newWater = newW,
                            waterRate = wRate,
                            serviceFee = sFee,
                            totalAmount = total,
                            isPaid = cbPaid.isChecked
                        )
                    )
                    Toast.makeText(this, "Đã cập nhật hóa đơn", Toast.LENGTH_SHORT).show()
                }
                refreshData()
                dialog.dismiss()
            }
        }
        dialog.show()
    }

    private fun confirmDeleteInvoice(invoice: Invoice) {
        AlertDialog.Builder(this)
            .setTitle("Xóa hóa đơn")
            .setMessage("Bạn có chắc muốn xóa hóa đơn ${invoice.roomName} kỳ ${invoice.monthYear}?")
            .setPositiveButton("Xóa") { _, _ ->
                dbHelper.deleteInvoice(invoice.id)
                Toast.makeText(this, "Đã xóa hóa đơn", Toast.LENGTH_SHORT).show()
                refreshData()
            }
            .setNegativeButton("Hủy", null)
            .show()
    }
}
