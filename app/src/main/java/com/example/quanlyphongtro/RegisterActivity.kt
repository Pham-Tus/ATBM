package com.example.quanlyphongtro

import android.content.Intent
import android.os.Bundle
import android.widget.RadioButton
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity
import com.example.quanlyphongtro.data.DatabaseHelper
import com.example.quanlyphongtro.model.UserAccount
import com.example.quanlyphongtro.util.SessionManager
import com.google.android.material.button.MaterialButton
import com.google.android.material.textfield.TextInputEditText

class RegisterActivity : AppCompatActivity() {

    private lateinit var dbHelper: DatabaseHelper
    private lateinit var sessionManager: SessionManager

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_register)

        dbHelper = DatabaseHelper(this)
        sessionManager = SessionManager(this)

        val rbRoleAdmin = findViewById<RadioButton>(R.id.rbRoleAdmin)
        val etFullName = findViewById<TextInputEditText>(R.id.etRegFullName)
        val etUsername = findViewById<TextInputEditText>(R.id.etRegUsername)
        val etPhone = findViewById<TextInputEditText>(R.id.etRegPhone)
        val etPassword = findViewById<TextInputEditText>(R.id.etRegPassword)
        val etConfirmPassword = findViewById<TextInputEditText>(R.id.etRegConfirmPassword)
        val btnRegister = findViewById<MaterialButton>(R.id.btnRegister)
        val tvBackToLogin = findViewById<TextView>(R.id.tvBackToLogin)

        btnRegister.setOnClickListener {
            val fullName = etFullName.text?.toString()?.trim().orEmpty()
            val username = etUsername.text?.toString()?.trim().orEmpty()
            val phone = etPhone.text?.toString()?.trim().orEmpty()
            val password = etPassword.text?.toString().orEmpty()
            val confirmPassword = etConfirmPassword.text?.toString().orEmpty()
            val role = if (rbRoleAdmin.isChecked) UserAccount.ROLE_ADMIN else UserAccount.ROLE_USER

            if (fullName.isEmpty()) {
                etFullName.error = "Vui lòng nhập họ và tên"
                etFullName.requestFocus()
                return@setOnClickListener
            }
            if (username.length < 3 || username.contains(" ")) {
                etUsername.error = "Tên đăng nhập tối thiểu 3 ký tự, không chứa khoảng trắng"
                etUsername.requestFocus()
                return@setOnClickListener
            }
            if (dbHelper.isUsernameTaken(username)) {
                etUsername.error = "Tên đăng nhập này đã tồn tại"
                etUsername.requestFocus()
                return@setOnClickListener
            }
            if (phone.length < 9) {
                etPhone.error = "Vui lòng nhập số điện thoại hợp lệ"
                etPhone.requestFocus()
                return@setOnClickListener
            }
            if (password.length < 6) {
                etPassword.error = "Mật khẩu phải từ 6 ký tự trở lên"
                etPassword.requestFocus()
                return@setOnClickListener
            }
            if (password != confirmPassword) {
                etConfirmPassword.error = "Mật khẩu nhập lại không khớp"
                etConfirmPassword.requestFocus()
                return@setOnClickListener
            }

            val newId = dbHelper.registerUser(
                username = username,
                passwordPlain = password,
                fullName = fullName,
                phone = phone,
                role = role
            )

            if (newId > 0) {
                sessionManager.saveSession(
                    userId = newId,
                    username = username,
                    fullName = fullName,
                    role = role,
                    phone = phone,
                    remember = true
                )
                Toast.makeText(this, "Đăng ký tài khoản thành công!", Toast.LENGTH_SHORT).show()

                val target = if (role == UserAccount.ROLE_ADMIN) {
                    Intent(this, MainActivity::class.java)
                } else {
                    Intent(this, TenantPortalActivity::class.java)
                }
                target.flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK
                startActivity(target)
                finish()
            } else {
                Toast.makeText(this, "Không thể tạo tài khoản, vui lòng thử lại!", Toast.LENGTH_SHORT).show()
            }
        }

        tvBackToLogin.setOnClickListener {
            finish()
        }
    }
}
