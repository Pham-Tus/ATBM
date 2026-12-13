package com.example.quanlyphongtro

import android.content.Intent
import android.os.Bundle
import android.text.InputType
import android.view.LayoutInflater
import android.view.View
import android.widget.CheckBox
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.lifecycle.lifecycleScope
import com.example.quanlyphongtro.data.QlptRepository
import com.example.quanlyphongtro.model.UserAccount
import com.example.quanlyphongtro.remote.AppResult
import com.example.quanlyphongtro.remote.ServerConfig
import com.example.quanlyphongtro.util.PasswordPolicy
import com.example.quanlyphongtro.util.SessionManager
import com.example.quanlyphongtro.util.UiSecurity
import com.google.android.material.button.MaterialButton
import com.google.android.material.textfield.TextInputEditText
import kotlinx.coroutines.launch

class LoginActivity : AppCompatActivity() {

    private lateinit var repository: QlptRepository
    private lateinit var sessionManager: SessionManager
    private lateinit var serverConfig: ServerConfig

    private lateinit var etUsername: TextInputEditText
    private lateinit var etPassword: TextInputEditText
    private lateinit var cbRemember: CheckBox
    private lateinit var btnLogin: MaterialButton
    private lateinit var btnQuickAdmin: MaterialButton
    private lateinit var btnQuickTenant: MaterialButton
    private lateinit var btnServerConfig: MaterialButton
    private lateinit var tvGoRegister: TextView

    private var isSubmitting = false

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        repository = QlptRepository.getInstance(this)
        sessionManager = repository.sessionManager
        serverConfig = repository.serverConfig

        setContentView(R.layout.activity_login)

        etUsername = findViewById(R.id.etLoginUsername)
        etPassword = findViewById(R.id.etLoginPassword)
        cbRemember = findViewById(R.id.cbRememberMe)
        btnLogin = findViewById(R.id.btnLogin)
        btnQuickAdmin = findViewById(R.id.btnQuickAdmin)
        btnQuickTenant = findViewById(R.id.btnQuickTenant)
        btnServerConfig = findViewById(R.id.btnServerConfig)
        tvGoRegister = findViewById(R.id.tvGoRegister)

        // [YC 5] Nút điền sẵn tài khoản mẫu và cấu hình máy chủ chỉ có ở bản debug, ẩn hoàn toàn ở bản release
        if (UiSecurity.isDebugBuild(this)) {
            btnQuickAdmin.setOnClickListener {
                etUsername.setText("chutro")
                etPassword.setText("123456")
            }
            btnQuickTenant.setOnClickListener {
                etUsername.setText("khachmoi")
                etPassword.setText("123456")
            }
            btnServerConfig.visibility = View.VISIBLE
            btnServerConfig.setOnClickListener { showServerConfigDialog() }
        } else {
            (btnQuickAdmin.parent?.parent as? View)?.visibility = View.GONE
            btnServerConfig.visibility = View.GONE
        }

        btnLogin.setOnClickListener { submitLogin() }

        tvGoRegister.setOnClickListener {
            startActivity(Intent(this, RegisterActivity::class.java))
        }

        // Chỉ tự đăng nhập khi người dùng chọn "Ghi nhớ" và đang còn phiên; ngược lại dọn sạch phiên cũ
        if (sessionManager.isRememberMe() && sessionManager.hasSession()) {
            attemptAutoLogin()
        } else if (sessionManager.hasSession()) {
            setFormEnabled(false, "Đang dọn phiên cũ...")
            lifecycleScope.launch {
                try {
                    repository.logout()
                } finally {
                    setFormEnabled(true)
                }
            }
        }
    }

    private fun attemptAutoLogin() {
        setFormEnabled(false, "Đang khôi phục phiên...")
        lifecycleScope.launch {
            when (val result = repository.fetchCurrentUser()) {
                is AppResult.Success -> {
                    val user = result.data
                    if (!user.mustChangePassword) {
                        navigateByRole(user)
                    } else {
                        repository.logout()
                        setFormEnabled(true)
                        Toast.makeText(
                            this@LoginActivity,
                            "Tài khoản cần đổi mật khẩu — vui lòng đăng nhập lại để cập nhật.",
                            Toast.LENGTH_LONG
                        ).show()
                    }
                }
                is AppResult.Error -> {
                    if (result.unauthorized || result.passwordChangeRequired) {
                        repository.logout()
                        setFormEnabled(true)
                    } else if (result.code == "NETWORK_ERROR") {
                        val cached = sessionManager.getCachedUser()
                        if (cached != null && !cached.mustChangePassword) {
                            Toast.makeText(
                                this@LoginActivity,
                                "Không kết nối được máy chủ — Đang mở dữ liệu ngoại tuyến (chỉ đọc)",
                                Toast.LENGTH_LONG
                            ).show()
                            navigateByRole(cached)
                        } else {
                            setFormEnabled(true)
                            Toast.makeText(this@LoginActivity, result.message, Toast.LENGTH_LONG).show()
                        }
                    } else {
                        setFormEnabled(true)
                        Toast.makeText(this@LoginActivity, result.message, Toast.LENGTH_LONG).show()
                    }
                }
            }
        }
    }

    private fun submitLogin() {
        if (isSubmitting) return

        val username = etUsername.text?.toString()?.trim().orEmpty()
        val password = etPassword.text?.toString().orEmpty()

        if (username.isEmpty()) {
            etUsername.error = "Vui lòng nhập tên đăng nhập hoặc SĐT"
            etUsername.requestFocus()
            return
        }
        if (password.isEmpty()) {
            etPassword.error = "Vui lòng nhập mật khẩu"
            etPassword.requestFocus()
            return
        }

        isSubmitting = true
        setFormEnabled(false, "Đang đăng nhập...")
        lifecycleScope.launch {
            try {
                when (val result = repository.login(username, password, cbRemember.isChecked)) {
                    is AppResult.Success -> {
                        etPassword.setText("")
                        val user = result.data
                        if (user.mustChangePassword) {
                            if (!isFinishing && !isDestroyed) {
                                showForceChangePasswordDialog(user, password)
                            }
                        } else {
                            Toast.makeText(this@LoginActivity, "Chào mừng ${user.fullName}!", Toast.LENGTH_SHORT).show()
                            navigateByRole(user)
                        }
                    }
                    is AppResult.Error -> {
                        Toast.makeText(this@LoginActivity, result.message, Toast.LENGTH_LONG).show()
                    }
                }
            } finally {
                isSubmitting = false
                if (!isFinishing && !isDestroyed) {
                    setFormEnabled(true)
                }
            }
        }
    }

    private fun setFormEnabled(enabled: Boolean, loginButtonText: String = "Đăng nhập") {
        etUsername.isEnabled = enabled
        etPassword.isEnabled = enabled
        cbRemember.isEnabled = enabled
        btnLogin.isEnabled = enabled
        btnLogin.text = loginButtonText
        btnQuickAdmin.isEnabled = enabled
        btnQuickTenant.isEnabled = enabled
        btnServerConfig.isEnabled = enabled
        tvGoRegister.isEnabled = enabled
    }

    /** Chỉ hiển thị ở bản debug để cấu hình URL HTTPS của máy chủ (Emulator hoặc IP LAN). */
    private fun showServerConfigDialog() {
        val density = resources.displayMetrics.density
        val padH = (20 * density).toInt()
        val padV = (12 * density).toInt()
        val marginTop = (10 * density).toInt()

        val container = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(padH, padV, padH, padV)
        }

        val tvCurrent = TextView(this).apply {
            text = "Máy chủ hiện tại:\n${serverConfig.getBaseUrl()}\n\nBắt buộc dùng HTTPS (https://...). Với điện thoại thật, nhập IP Wi-Fi của máy chạy Docker."
            textSize = 13f
        }
        container.addView(tvCurrent)

        val etUrl = EditText(this).apply {
            hint = "https://192.168.1.x:8443/"
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_URI
            isSingleLine = true
            setText(serverConfig.getBaseUrl())
            setSelection(text.length)
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply { topMargin = marginTop }
        }
        container.addView(etUrl)

        val btnEmulatorPreset = MaterialButton(
            this,
            null,
            com.google.android.material.R.attr.materialButtonOutlinedStyle
        ).apply {
            text = "Preset Máy ảo (${EMULATOR_PRESET_URL})"
            isAllCaps = false
            textSize = 12f
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply { topMargin = marginTop }
            setOnClickListener {
                etUrl.setText(EMULATOR_PRESET_URL)
                etUrl.error = null
                etUrl.setSelection(etUrl.text.length)
            }
        }
        container.addView(btnEmulatorPreset)

        val dialog = AlertDialog.Builder(this)
            .setTitle("Cấu hình máy chủ (Debug)")
            .setView(container)
            .setPositiveButton("Lưu", null)
            .setNeutralButton("Mặc định", null)
            .setNegativeButton("Hủy", null)
            .create()

        dialog.setOnShowListener {
            dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener {
                val rawUrl = etUrl.text?.toString().orEmpty()
                try {
                    val normalized = ServerConfig.normalizeHttpsUrl(rawUrl)
                    serverConfig.setDebugBaseUrl(normalized)
                    Toast.makeText(this, "Đã lưu máy chủ: $normalized", Toast.LENGTH_SHORT).show()
                    dialog.dismiss()
                } catch (e: IllegalArgumentException) {
                    etUrl.error = e.message ?: "URL máy chủ không hợp lệ"
                    etUrl.requestFocus()
                }
            }
            dialog.getButton(AlertDialog.BUTTON_NEUTRAL).setOnClickListener {
                serverConfig.resetDefault()
                Toast.makeText(this, "Đã đặt lại mặc định: ${serverConfig.getBaseUrl()}", Toast.LENGTH_SHORT).show()
                dialog.dismiss()
            }
        }
        dialog.show()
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
            .setMessage("Tài khoản ${user.username} đang dùng mật khẩu mặc định hoặc do quản trị viên cấp. Vui lòng đặt mật khẩu mới (≥ 8 ký tự, có chữ và số).")
            .setView(view)
            .setCancelable(false)
            .setPositiveButton("Cập nhật", null)
            .setNegativeButton("Đăng xuất", null)
            .create()

        dialog.setOnShowListener {
            val btnPositive = dialog.getButton(AlertDialog.BUTTON_POSITIVE)
            val btnNegative = dialog.getButton(AlertDialog.BUTTON_NEGATIVE)

            btnPositive.setOnClickListener {
                val newPass = etNew.text?.toString().orEmpty()
                val confirm = etConfirm.text?.toString().orEmpty()
                PasswordPolicy.validate(newPass, user.username, user.phone)?.let {
                    etNew.error = it
                    return@setOnClickListener
                }
                if (newPass == currentPassword) {
                    etNew.error = "Mật khẩu mới phải khác mật khẩu cũ"
                    return@setOnClickListener
                }
                if (newPass != confirm) {
                    etConfirm.error = "Mật khẩu nhập lại không khớp"
                    return@setOnClickListener
                }

                btnPositive.isEnabled = false
                btnNegative.isEnabled = false
                lifecycleScope.launch {
                    try {
                        when (val result = repository.changePassword(currentPassword, newPass)) {
                            is AppResult.Success -> {
                                Toast.makeText(this@LoginActivity, "Đổi mật khẩu thành công!", Toast.LENGTH_SHORT).show()
                                dialog.dismiss()
                                navigateByRole(result.data)
                            }
                            is AppResult.Error -> {
                                Toast.makeText(this@LoginActivity, result.message, Toast.LENGTH_LONG).show()
                                if (result.unauthorized) {
                                    repository.logout()
                                    dialog.dismiss()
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

            btnNegative.setOnClickListener {
                btnPositive.isEnabled = false
                btnNegative.isEnabled = false
                lifecycleScope.launch {
                    repository.logout()
                    if (dialog.isShowing) {
                        dialog.dismiss()
                    }
                }
            }
        }
        dialog.show()
    }

    private fun navigateByRole(user: UserAccount) {
        if (user.isAdmin) {
            lifecycleScope.launch { repository.logout() }
            setFormEnabled(true)
            Toast.makeText(
                this,
                "Tài khoản Quản trị viên (ADMIN) chỉ đăng nhập trên Website Admin (/admin-web/)",
                Toast.LENGTH_LONG
            ).show()
            return
        }
        val target = if (user.isLandlord) {
            Intent(this, MainActivity::class.java)
        } else {
            Intent(this, TenantPortalActivity::class.java)
        }
        target.flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK
        startActivity(target)
        finish()
    }

    companion object {
        private const val EMULATOR_PRESET_URL = "https://10.0.2.2:8443/"
    }
}
