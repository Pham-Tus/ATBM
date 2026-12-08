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
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import com.example.quanlyphongtro.adapter.InvoiceAdapter
import com.example.quanlyphongtro.adapter.RoomAdapter
import com.example.quanlyphongtro.data.DatabaseHelper
import com.example.quanlyphongtro.util.CurrencyUtils
import com.example.quanlyphongtro.util.PasswordPolicy
import com.example.quanlyphongtro.util.SessionManager
import com.example.quanlyphongtro.util.UiSecurity
import com.google.android.material.button.MaterialButton
import com.google.android.material.textfield.TextInputEditText

class TenantPortalActivity : AppCompatActivity() {

    private lateinit var dbHelper: DatabaseHelper
    private lateinit var sessionManager: SessionManager

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        UiSecurity.protectScreen(this)
        setContentView(R.layout.activity_tenant_portal)

        dbHelper = DatabaseHelper(this)
        sessionManager = SessionManager(this)

        // [YC 1] Danh tính lấy từ token đã xác thực với DB, không lấy user_id/role lưu ở client
        val currentUser = sessionManager.currentUser(dbHelper)
        if (currentUser == null || currentUser.mustChangePassword) {
            logoutToLogin()
            return
        }

        val tvGreeting = findViewById<TextView>(R.id.tvTenantGreeting)
        val tvSubInfo = findViewById<TextView>(R.id.tvTenantSubInfo)
        val tvMyRoomTitle = findViewById<TextView>(R.id.tvMyRoomTitle)
        val tvMyRoomDetails = findViewById<TextView>(R.id.tvMyRoomDetails)
        val tvSectionTitle = findViewById<TextView>(R.id.tvTenantSectionTitle)
        val rvList = findViewById<RecyclerView>(R.id.rvTenantList)
        val tvEmpty = findViewById<TextView>(R.id.tvTenantEmpty)
        val btnLogout = findViewById<ImageButton>(R.id.btnTenantLogout)
        val btnCallLandlord = findViewById<MaterialButton>(R.id.btnCallLandlord)
        val btnChangePass = findViewById<MaterialButton>(R.id.btnTenantChangePassword)

        rvList.layoutManager = LinearLayoutManager(this)

        tvGreeting.text = "Xin chào, ${currentUser.fullName}"
        tvSubInfo.text = "Tài khoản: @${currentUser.username} • SĐT: ${currentUser.phone.ifBlank { "Chưa cập nhật" }}"

        // [YC 1 - chống IDOR] Không truyền room_id: tầng dữ liệu tự suy ra phòng từ user_id của phiên
        val myRoom = dbHelper.getMyRoom(currentUser.id)
        val myTenantProfile = dbHelper.getMyTenantProfile(currentUser.id)

        if (myRoom != null) {
            tvMyRoomTitle.text = "${myRoom.name} • ${CurrencyUtils.formatVnd(myRoom.price)}/tháng"
            val depositStr = if (myTenantProfile != null) {
                " • Tiền cọc: ${CurrencyUtils.formatVnd(myTenantProfile.deposit)}"
            } else ""
            tvMyRoomDetails.text = buildString {
                append("Diện tích: ${myRoom.area} m²$depositStr\n")
                append("Tiện ích: ${myRoom.description.ifBlank { "Đầy đủ tiện nghi cơ bản" }}")
            }

            tvSectionTitle.text = "Hóa đơn hàng tháng (${myRoom.name})"
            val invoices = dbHelper.getMyInvoices(currentUser.id)
            val invoiceAdapter = InvoiceAdapter(invoices = invoices, readOnly = true)
            rvList.adapter = invoiceAdapter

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

            val availableRooms = dbHelper.getAvailableRooms()
            val roomAdapter = RoomAdapter(rooms = availableRooms, readOnly = true)
            rvList.adapter = roomAdapter

            if (availableRooms.isEmpty()) {
                tvEmpty.visibility = View.VISIBLE
                tvEmpty.text = "Hiện tại khu trọ đã kín phòng."
            } else {
                tvEmpty.visibility = View.GONE
            }
        }

        btnCallLandlord.setOnClickListener {
            val phone = dbHelper.getBillingSettings().landlordPhone
            startActivity(Intent(Intent.ACTION_DIAL, Uri.parse("tel:$phone")))
        }

        btnChangePass.setOnClickListener {
            showChangePasswordDialog(currentUser.id)
        }

        btnLogout.setOnClickListener {
            AlertDialog.Builder(this)
                .setTitle("Đăng xuất")
                .setMessage("Bạn có muốn đăng xuất khỏi tài khoản hiện tại?")
                .setPositiveButton("Đăng xuất") { _, _ -> logoutToLogin() }
                .setNegativeButton("Hủy", null)
                .show()
        }
    }

    private fun showChangePasswordDialog(userId: Long) {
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
            dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener {
                val oldPass = etOld.text?.toString().orEmpty()
                val newPass = etNew.text?.toString().orEmpty()
                val confirmPass = etConfirm.text?.toString().orEmpty()

                if (oldPass.isEmpty()) {
                    etOld.error = "Nhập mật khẩu hiện tại"
                    return@setOnClickListener
                }
                PasswordPolicy.validate(newPass)?.let {
                    etNew.error = it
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

    override fun onResume() {
        super.onResume()
        // Access token 15 phút: kiểm tra lại mỗi khi quay lại màn hình (tự xoay vòng bằng refresh token)
        if (::sessionManager.isInitialized && sessionManager.currentUser(dbHelper) == null) {
            logoutToLogin()
        }
    }

    private fun logoutToLogin() {
        sessionManager.logout(dbHelper)
        val intent = Intent(this, LoginActivity::class.java)
        intent.flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK
        startActivity(intent)
        finish()
    }
}
