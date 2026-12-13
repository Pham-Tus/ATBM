package com.example.quanlyphongtro

import android.content.Intent
import android.os.Bundle
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity
import androidx.lifecycle.lifecycleScope
import com.example.quanlyphongtro.data.QlptRepository
import com.example.quanlyphongtro.remote.AppResult
import com.example.quanlyphongtro.util.PasswordPolicy
import com.google.android.material.button.MaterialButton
import com.google.android.material.textfield.TextInputEditText
import kotlinx.coroutines.launch

class RegisterActivity : AppCompatActivity() {

    private lateinit var repository: QlptRepository
    private var isSubmitting = false

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_register)

        repository = QlptRepository.getInstance(this)

        val etFullName = findViewById<TextInputEditText>(R.id.etRegFullName)
        val etUsername = findViewById<TextInputEditText>(R.id.etRegUsername)
        val etPhone = findViewById<TextInputEditText>(R.id.etRegPhone)
        val etPassword = findViewById<TextInputEditText>(R.id.etRegPassword)
        val etConfirmPassword = findViewById<TextInputEditText>(R.id.etRegConfirmPassword)
        val btnRegister = findViewById<MaterialButton>(R.id.btnRegister)
        val tvBackToLogin = findViewById<TextView>(R.id.tvBackToLogin)

        btnRegister.setOnClickListener {
            if (isSubmitting) return@setOnClickListener

            val fullName = etFullName.text?.toString()?.trim().orEmpty()
            val username = etUsername.text?.toString()?.trim().orEmpty()
            val phone = etPhone.text?.toString()?.trim().orEmpty()
            val password = etPassword.text?.toString().orEmpty()
            val confirmPassword = etConfirmPassword.text?.toString().orEmpty()
            // [YC 1] Tự đăng ký luôn tạo tài khoản TENANT chưa gắn phòng; không bao giờ cấp ADMIN/LANDLORD từ client.

            if (fullName.isEmpty() || fullName.contains('<') || fullName.contains('>')) {
                etFullName.error = "Vui lòng nhập họ và tên hợp lệ"
                etFullName.requestFocus()
                return@setOnClickListener
            }
            PasswordPolicy.validateUsername(username)?.let {
                etUsername.error = it
                etUsername.requestFocus()
                return@setOnClickListener
            }
            if (!PasswordPolicy.isPhoneLike(phone) || PasswordPolicy.normalizePhone(phone).length < 9) {
                etPhone.error = "Vui lòng nhập số điện thoại hợp lệ"
                etPhone.requestFocus()
                return@setOnClickListener
            }
            PasswordPolicy.validate(password, username, phone)?.let {
                etPassword.error = it
                etPassword.requestFocus()
                return@setOnClickListener
            }
            if (password != confirmPassword) {
                etConfirmPassword.error = "Mật khẩu nhập lại không khớp"
                etConfirmPassword.requestFocus()
                return@setOnClickListener
            }

            isSubmitting = true
            btnRegister.isEnabled = false
            btnRegister.text = "Đang đăng ký..."

            lifecycleScope.launch {
                try {
                    when (val result = repository.register(username, password, fullName, phone)) {
                        is AppResult.Success -> {
                            Toast.makeText(
                                this@RegisterActivity,
                                "Đăng ký thành công! Hãy quét mã QR phòng từ chủ trọ để tham gia phòng thuê.",
                                Toast.LENGTH_LONG
                            ).show()

                            val target = Intent(this@RegisterActivity, TenantPortalActivity::class.java)
                            target.flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK
                            startActivity(target)
                            finish()
                        }
                        is AppResult.Error -> {
                            if (result.code == "CONFLICT" && result.message.contains("Tên đăng nhập", ignoreCase = true)) {
                                etUsername.error = result.message
                                etUsername.requestFocus()
                            } else if (result.code == "CONFLICT" && result.message.contains("điện thoại", ignoreCase = true)) {
                                etPhone.error = result.message
                                etPhone.requestFocus()
                            }
                            Toast.makeText(this@RegisterActivity, result.message, Toast.LENGTH_LONG).show()
                        }
                    }
                } finally {
                    isSubmitting = false
                    if (!isFinishing && !isDestroyed) {
                        btnRegister.isEnabled = true
                        btnRegister.text = "Hoàn tất đăng ký"
                    }
                }
            }
        }

        tvBackToLogin.setOnClickListener {
            finish()
        }
    }
}
