package com.example.quanlyphongtro

import android.view.LayoutInflater
import android.widget.ArrayAdapter
import android.widget.Spinner
import android.widget.Toast
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.lifecycle.lifecycleScope
import com.example.quanlyphongtro.data.QlptRepository
import com.example.quanlyphongtro.model.BankAccount
import com.example.quanlyphongtro.remote.AppResult
import com.example.quanlyphongtro.util.VietnamBanks
import com.google.android.material.textfield.TextInputEditText
import kotlinx.coroutines.launch

/** Nhập tài khoản ngân hàng nhận tiền phòng, dùng để tạo mã QR trên hóa đơn. */
object BankAccountDialog {

    fun show(activity: AppCompatActivity, repository: QlptRepository, onSaved: () -> Unit = {}) {
        activity.lifecycleScope.launch {
            when (val result = repository.getBankAccount()) {
                is AppResult.Success -> showForm(activity, repository, result.data, onSaved)
                is AppResult.Error -> Toast.makeText(activity, result.message, Toast.LENGTH_LONG).show()
            }
        }
    }

    private fun showForm(activity: AppCompatActivity, repository: QlptRepository, current: BankAccount, onSaved: () -> Unit) {
        val view = LayoutInflater.from(activity).inflate(R.layout.dialog_bank_account, null)
        val spinner = view.findViewById<Spinner>(R.id.spinnerBank)
        val etNumber = view.findViewById<TextInputEditText>(R.id.etBankAccountNumber)
        val etName = view.findViewById<TextInputEditText>(R.id.etBankAccountName)

        val banks = VietnamBanks.all
        spinner.adapter = ArrayAdapter(
            activity, android.R.layout.simple_spinner_dropdown_item, listOf("Chọn ngân hàng") + banks.map { it.name }
        )
        spinner.setSelection(banks.indexOfFirst { it.bin == current.bankBin } + 1)
        etNumber.setText(current.accountNumber)
        etName.setText(current.accountName)

        val dialog = AlertDialog.Builder(activity)
            .setTitle("Tài khoản nhận tiền phòng")
            .setView(view)
            .setPositiveButton("Lưu tài khoản", null)
            .setNegativeButton("Hủy", null)
            .create()
        dialog.setOnShowListener {
            val btnSave = dialog.getButton(AlertDialog.BUTTON_POSITIVE)
            btnSave.setOnClickListener {
                val bank = banks.getOrNull(spinner.selectedItemPosition - 1)
                val number = etNumber.text?.toString().orEmpty().filterNot { it.isWhitespace() }
                val name = etName.text?.toString()?.trim().orEmpty()
                when {
                    bank == null -> Toast.makeText(activity, "Vui lòng chọn ngân hàng", Toast.LENGTH_SHORT).show()
                    !ACCOUNT_NUMBER.matches(number) -> etNumber.error = "Số tài khoản gồm 6 đến 19 chữ số hoặc chữ cái không dấu"
                    name.length < 2 -> etName.error = "Nhập tên chủ tài khoản"
                    else -> {
                        btnSave.isEnabled = false
                        activity.lifecycleScope.launch {
                            when (val result = repository.updateBankAccount(BankAccount(bank.bin, number, name))) {
                                is AppResult.Success -> {
                                    dialog.dismiss()
                                    Toast.makeText(activity, "Đã lưu tài khoản nhận tiền", Toast.LENGTH_SHORT).show()
                                    onSaved()
                                }
                                is AppResult.Error -> {
                                    btnSave.isEnabled = true
                                    Toast.makeText(activity, result.message, Toast.LENGTH_LONG).show()
                                }
                            }
                        }
                    }
                }
            }
        }
        dialog.show()
    }

    private val ACCOUNT_NUMBER = Regex("^[A-Za-z0-9]{6,19}$")
}
