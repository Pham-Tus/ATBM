package com.example.quanlyphongtro.util

import java.text.NumberFormat
import java.util.Locale

object CurrencyUtils {
    private val formatter = NumberFormat.getInstance(Locale.forLanguageTag("vi-VN"))

    fun formatVnd(amount: Long): String {
        return "${formatter.format(amount)} đ"
    }
}
