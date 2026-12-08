package com.example.quanlyphongtro

import android.content.Intent
import android.os.Bundle
import android.view.LayoutInflater
import android.view.View
import android.widget.CheckBox
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import com.example.quanlyphongtro.data.AuthResult
import com.example.quanlyphongtro.data.DatabaseHelper
import com.example.quanlyphongtro.model.UserAccount
import com.example.quanlyphongtro.util.PasswordPolicy
import com.example.quanlyphongtro.util.SessionManager
import com.example.quanlyphongtro.util.UiSecurity
import com.google.android.material.button.MaterialButton
import com.google.android.material.textfield.TextInputEditText

class LoginActivity : AppCompatActivity() {

    private lateinit var dbHelper: DatabaseHelper
    private lateinit var sessionManager: SessionManager

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        dbHelper = DatabaseHelper(this)
        sessionManager = SessionManager(this)

        // Chỉ tự đăng nhập khi người dùng chọn "Ghi nhớ" và refresh token còn hạn (xác thực lại với DB)
        if (sessionManager.isRememberMe()) {
            val existingUser = sessionManager.currentUser(dbHelper)
            if (existingUser != null && !existingUser.mustChangePassword) {
                navigateByRole(existingUser)
                return
            }
        }
        sessionManager.logout(dbHelper)

        setContentView(R.layout.activity_login)

        val etUsername = findViewById<TextInputEditText>(R.id.etLoginUsername)
        val etPassword = findViewById<TextInputEditText>(R.id.etLoginPassword)
        val cbRemember = findViewById<CheckBox>(R.id.cbRememberMe)
        val btnLogin = findViewById<MaterialButton>(R.id.btnLogin)
        val btnQuickAdmin = findViewById<MaterialButton>(R.id.btnQuickAdmin)
        val btnQuickTenant = findViewById<MaterialButton>(R.id.btnQuickTenant)
        val tvGoRegister = findViewById<TextView>(R.id.tvGoRegister)

        // [YC 5] Nút điền sẵn tài khoản/mật khẩu mẫu chỉ có ở bản debug, không lọt vào bản release
        if (UiSecurity.isDebugBuild(this)) {
            btnQuickAdmin.setOnClickListener {
                etUsername.setText("admin")
                etPassword.setText("123456")
            }
            btnQuickTenant.setOnClickListener {
                etUsername.setText("an")
                etPassword.setText("123456")
            }
        } else {
            (btnQuickAdmin.parent?.parent as? View)?.visibility = View.GONE
        }

        btnLogin.setOnClickListener {
            val username = etUsername.text?.toString()?.trim().orEmpty()
            val password = etPassword.text?.toString().orEmpty()

            if (username.isEmpty()) {
                etUsername.error = "Vui lòng nhập tên đăng nhập hoặc SĐT"
                etUsername.requestFocus()
                return@setOnClickListener
            }
            if (password.isEmpty()) {
                etPassword.error = "Vui lòng nhập mật khẩu"
                etPassword.requestFocus()
                return@setOnClickListener
            }

            when (val result = dbHelper.authenticate(username, password)) {
                is AuthResult.Success -> {
                    etPassword.setText("")
                    val user = result.user
                    val tokens = dbHelper.createSession(user.id, cbRemember.isChecked)
                    sessionManager.saveTokens(tokens, cbRemember.isChecked)
                    if (user.mustChangePassword) {
                        showForceChangePasswordDialog(user, password)
                    } else {
                        Toast.makeText(this, "Chào mừng ${user.fullName}!", Toast.LENGTH_SHORT).show()
                        navigateByRole(user)
                    }
                }
                AuthResult.AccountLocked -> {
                    Toast.makeText(this, "Tài khoản của bạn đã bị khóa bởi Quản trị viên!", Toast.LENGTH_LONG).show()
                }
                AuthResult.InvalidCredentials -> {
                    // Thông báo chung, không tiết lộ là sai username hay sai mật khẩu
                    Toast.makeText(this, "Sai tên đăng nhập hoặc mật khẩu!", Toast.LENGTH_SHORT).show()
                }
                is AuthResult.RateLimited -> {
                    val minutes = (result.retryAfterSeconds + 59) / 60
                    Toast.makeText(
                        this,
                        "Bạn đã nhập sai quá ${DatabaseHelper.MAX_FAILED_ATTEMPTS} lần. Vui lòng thử lại sau $minutes phút.",
                        Toast.LENGTH_LONG
                    ).show()
                }
            }
        }

        tvGoRegister.setOnClickListener {
            startActivity(Intent(this, RegisterActivity::class.java))
        }
    }

    /** Tài khoản dùng mật khẩu mặc định / do admin cấp phải đổi mật khẩu trước khi vào ứng dụng. */
    private fun showForceChangePasswordDialog(user: UserAccount, currentPassword: String) {
        val view = LayoutInflater.from(this).inflate(R.layout.dialog_change_password, null)
        val etOld = view.findViewById<TextInputEditText>(R.id.etOldPass)
        val etNew = view.findViewById<TextInputEditText>(R.id.etNewPass)
        val etConfirm = view.findViewById<TextInputEditText>(R.id.etConfirmNewPass)
        etOld.setText(currentPassword)
        etOld.isEnabled = false

        val dialog = AlertDialog.Builder(this)
            .setTitle("Bắt buộc đổi mật khẩu")
            .setMessage("Tài khoản đang dùng mật khẩu mặc định hoặc do quản trị viên cấp. Vui lòng đặt mật khẩu mới (≥ 8 ký tự, có chữ và số).")
            .setView(view)
            .setCancelable(false)
            .setPositiveButton("Cập nhật", null)
            .setNegativeButton("Đăng xuất", null)
            .create()

        dialog.setOnShowListener {
            dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener {
                val newPass = etNew.text?.toString().orEmpty()
                val confirm = etConfirm.text?.toString().orEmpty()
                PasswordPolicy.validate(newPass)?.let { etNew.error = it; return@setOnClickListener }
                if (newPass == currentPassword) { etNew.error = "Mật khẩu mới phải khác mật khẩu cũ"; return@setOnClickListener }
                if (newPass != confirm) { etConfirm.error = "Mật khẩu nhập lại không khớp"; return@setOnClickListener }
                if (dbHelper.changePassword(user.id, currentPassword, newPass)) {
                    Toast.makeText(this, "Đổi mật khẩu thành công!", Toast.LENGTH_SHORT).show()
                    dialog.dismiss()
                    navigateByRole(user)
                } else {
                    Toast.makeText(this, "Không thể đổi mật khẩu, vui lòng đăng nhập lại", Toast.LENGTH_SHORT).show()
                    sessionManager.logout(dbHelper)
                    dialog.dismiss()
                }
            }
            dialog.getButton(AlertDialog.BUTTON_NEGATIVE).setOnClickListener {
                sessionManager.logout(dbHelper)
                dialog.dismiss()
            }
        }
        dialog.show()
    }

    private fun navigateByRole(user: UserAccount) {
        val target = if (user.isAdmin) {
            Intent(this, MainActivity::class.java)
        } else {
            Intent(this, TenantPortalActivity::class.java)
        }
        target.flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK
        startActivity(target)
        finish()
    }
}
