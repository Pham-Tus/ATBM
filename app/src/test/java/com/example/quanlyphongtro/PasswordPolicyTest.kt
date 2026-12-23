package com.example.quanlyphongtro

import com.example.quanlyphongtro.util.PasswordPolicy
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Test

class PasswordPolicyTest {

    private val tooLong = "Mật khẩu quá dài, vui lòng chọn mật khẩu ngắn hơn"

    @Test
    fun rejectsShorterThanEightCharacters() {
        assertNotNull(PasswordPolicy.validate(""))
        assertNotNull(PasswordPolicy.validate("nha123"))
        assertNotNull(PasswordPolicy.validate("nhat123"))
        assertNull(PasswordPolicy.validate("nhatr123"))
    }

    @Test
    fun requiresBothLettersAndDigits() {
        assertNotNull(PasswordPolicy.validate("chicochuthoi"))
        assertNotNull(PasswordPolicy.validate("9081726354"))
        assertNull(PasswordPolicy.validate("mậtkhẩu2026"))
    }

    @Test
    fun limitsLengthByUtf8Bytes() {
        assertNull(PasswordPolicy.validate("a".repeat(71) + "1"))
        assertEquals(tooLong, PasswordPolicy.validate("a".repeat(72) + "1"))
        // "ậ" chiếm 3 byte UTF-8: 23 chữ + 3 chữ số = 72 byte, 24 chữ + 1 chữ số = 73 byte
        assertNull(PasswordPolicy.validate("ậ".repeat(23) + "123"))
        assertEquals(tooLong, PasswordPolicy.validate("ậ".repeat(24) + "1"))
    }

    @Test
    fun rejectsCommonPasswordsIgnoringCase() {
        listOf(
            "12345678", "123456789", "1234567890", "password", "password1", "matkhau123",
            "qwerty123", "abc12345", "admin123", "admin1234", "11111111", "00000000",
            "Admin123", "MATKHAU123"
        ).forEach { assertNotNull(it, PasswordPolicy.validate(it)) }
    }

    @Test
    fun changeRequiresDifferentPassword() {
        assertEquals(
            "Mật khẩu mới phải khác mật khẩu hiện tại",
            PasswordPolicy.validateChange("nhatro2026", "nhatro2026")
        )
        assertNull(PasswordPolicy.validateChange("nhatro2026", "nhatro2027"))
        // Mật khẩu hiện tại không bị kiểm tra độ dài
        assertNull(PasswordPolicy.validateChange("123456", "nhatro2027"))
        assertNotNull(PasswordPolicy.validateChange("nhatro2026", "ngan1"))
    }
}
