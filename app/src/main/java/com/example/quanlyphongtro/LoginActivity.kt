package com.example.quanlyphongtro

import android.content.Intent
import android.os.Bundle
import android.widget.CheckBox
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity
import com.example.quanlyphongtro.data.AuthResult
import com.example.quanlyphongtro.data.DatabaseHelper
import com.example.quanlyphongtro.model.UserAccount
import com.example.quanlyphongtro.util.SessionManager
import com.google.android.material.button.MaterialButton
import com.google.android.material.textfield.TextInputEditText

class LoginActivity : AppCompatActivity() {

    private lateinit var dbHelper: DatabaseHelper
    private lateinit var sessionManager: SessionManager

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        dbHelper = DatabaseHelper(this)
        sessionManager = SessionManager(this)

        // Tự động chuyển màn hình nếu đã ghi nhớ phiên đăng nhập hợp lệ
        if (sessionManager.isLoggedIn()) {
            val existingUser = dbHelper.getUserById(sessionManager.getUserId())
            if (existingUser != null && existingUser.isActive) {
                navigateByRole(existingUser)
                return
            } else {
                sessionManager.clearSession()
            }
        }

        setContentView(R.layout.activity_login)

        val etUsername = findViewById<TextInputEditText>(R.id.etLoginUsername)
        val etPassword = findViewById<TextInputEditText>(R.id.etLoginPassword)
        val cbRemember = findViewById<CheckBox>(R.id.cbRememberMe)
        val btnLogin = findViewById<MaterialButton>(R.id.btnLogin)
        val btnQuickAdmin = findViewById<MaterialButton>(R.id.btnQuickAdmin)
        val btnQuickTenant = findViewById<MaterialButton>(R.id.btnQuickTenant)
        val tvGoRegister = findViewById<TextView>(R.id.tvGoRegister)

        btnQuickAdmin.setOnClickListener {
            etUsername.setText("admin")
            etPassword.setText("123456")
            Toast.makeText(this, "Đã điền tài khoản Admin mẫu", Toast.LENGTH_SHORT).show()
        }

        btnQuickTenant.setOnClickListener {
            etUsername.setText("an")
            etPassword.setText("123456")
            Toast.makeText(this, "Đã điền tài khoản Khách thuê mẫu (Phòng 101)", Toast.LENGTH_SHORT).show()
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
                    val user = result.user
                    sessionManager.saveSession(
                        userId = user.id,
                        username = user.username,
                        fullName = user.fullName,
                        role = user.role,
                        phone = user.phone,
                        remember = cbRemember.isChecked
                    )
                    Toast.makeText(this, "Chào mừng ${user.fullName}!", Toast.LENGTH_SHORT).show()
                    navigateByRole(user)
                }
                AuthResult.AccountLocked -> {
                    Toast.makeText(
                        this,
                        "Tài khoản của bạn đã bị khóa bởi Quản trị viên!",
                        Toast.LENGTH_LONG
                    ).show()
                }
                AuthResult.InvalidCredentials -> {
                    Toast.makeText(
                        this,
                        "Sai tên đăng nhập hoặc mật khẩu!",
                        Toast.LENGTH_SHORT
                    ).show()
                }
            }
        }

        tvGoRegister.setOnClickListener {
            startActivity(Intent(this, RegisterActivity::class.java))
        }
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
