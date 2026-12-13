package com.example.quanlyphongtro

import com.example.quanlyphongtro.model.BoardingHouse
import com.example.quanlyphongtro.model.UserAccount
import com.example.quanlyphongtro.remote.ApiErrorParser
import com.example.quanlyphongtro.remote.BoardingHouseDto
import com.example.quanlyphongtro.remote.JoinRequestDto
import com.example.quanlyphongtro.remote.toDomain
import com.example.quanlyphongtro.util.PasswordPolicy
import com.example.quanlyphongtro.util.QrPayloadParser
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class QrAndAuthPolicyTest {

    @Test
    fun qrPayloadParser_extractsValidCodeFromQrUriAndRawInput_andRejectsAlienPayloads() {
        val sampleCode = "AbCdEf1234567890_ZYXWVUTSRQPONML"
        assertEquals(sampleCode, QrPayloadParser.extractInviteCode("qlpt://join?v=1&code=$sampleCode"))
        assertEquals(sampleCode, QrPayloadParser.extractInviteCode("   qlpt://join?v=1&code=$sampleCode   "))
        assertEquals(sampleCode, QrPayloadParser.extractInviteCode("  $sampleCode  "))

        // Review Focus #2: QR lạ không thuộc định dạng Smart Nhà Trọ trả về null an toàn
        assertNull(QrPayloadParser.extractInviteCode("https://evil.example/join?code=$sampleCode"))
        assertNull(QrPayloadParser.extractInviteCode("WIFI:S:HomeNet;T:WPA;P:12345678;;"))
        assertNull(QrPayloadParser.extractInviteCode("short_code_123"))
        assertNull(QrPayloadParser.extractInviteCode("qlpt://join?v=1&other=$sampleCode"))
        assertNull(QrPayloadParser.extractInviteCode(""))
    }

    @Test
    fun passwordPolicy_blocksUsernameAndNormalizedPhoneSubstrings_andValidatesUsernameAllowlist() {
        assertNull(PasswordPolicy.validateUsername("khach_2026.a"))
        assertNotNull(PasswordPolicy.validateUsername("ab"))
        assertNotNull(PasswordPolicy.validateUsername("bad<script>"))
        assertNotNull(PasswordPolicy.validateUsername("co khoang trang"))
        assertNotNull(PasswordPolicy.validateUsername("0901234567"))
        assertNotNull(PasswordPolicy.validateUsername("+84 901 234 567"))

        // Review Focus #5: Mật khẩu không được chứa username hoặc SĐT cá nhân
        assertNotNull(PasswordPolicy.validate("MinhKhach2026", username = "minhkhach", phone = "0933444555"))
        assertNotNull(PasswordPolicy.validate("Ab0933444555", username = "minhkhach", phone = "+84 933 444 555"))
        assertNotNull(PasswordPolicy.validate("Ab933444555", username = "minhkhach", phone = "0933 444 555"))
        assertNull(PasswordPolicy.validate("SafeTenant2026", username = "minhkhach", phone = "+84 933 444 555"))
    }

    @Test
    fun userAccount_distinguishesThreeRoles_andSupportsLegacyUserAlias() {
        val admin = UserAccount(username = "admin", fullName = "Admin", phone = "0909", role = UserAccount.ROLE_ADMIN)
        assertTrue(admin.isAdmin)
        assertFalse(admin.isLandlord)
        assertFalse(admin.isTenant)

        val landlord = UserAccount(username = "chutro", fullName = "Chủ trọ", phone = "0908", role = UserAccount.ROLE_LANDLORD)
        assertFalse(landlord.isAdmin)
        assertTrue(landlord.isLandlord)
        assertFalse(landlord.isTenant)

        val tenant = UserAccount(username = "an", fullName = "An", phone = "0901", role = UserAccount.ROLE_TENANT)
        assertFalse(tenant.isAdmin)
        assertFalse(tenant.isLandlord)
        assertTrue(tenant.isTenant)

        val legacyUser = UserAccount(username = "old", fullName = "Old", phone = "0902", role = "USER")
        assertTrue(legacyUser.isTenant)
    }

    @Test
    fun apiErrorParser_andNewDomainMappers_handleChannelSeparationAndQrInviteErrors() {
        val adminWebOnly = ApiErrorParser.parseHttpError(403, """{"error":"ADMIN_MUST_USE_WEB"}""")
        assertEquals("ADMIN_MUST_USE_WEB", adminWebOnly.code)
        assertTrue(adminWebOnly.message.contains("Website", ignoreCase = true))

        val expiredInvite = ApiErrorParser.parseHttpError(400, """{"error":"INVALID_OR_EXPIRED_INVITE"}""")
        assertEquals("INVALID_OR_EXPIRED_INVITE", expiredInvite.code)
        assertTrue(expiredInvite.message.contains("QR", ignoreCase = true) || expiredInvite.message.contains("mã mời", ignoreCase = true))

        val exhausted = ApiErrorParser.parseHttpError(409, """{"error":"INVITE_EXHAUSTED"}""")
        assertEquals("INVITE_EXHAUSTED", exhausted.code)

        val house: BoardingHouse = BoardingHouseDto(
            id = 1L,
            landlordId = 2L,
            name = "Dãy A",
            address = "Cầu Giấy",
            contactPhone = "0909888999",
            electricRate = 3500L,
            waterRate = 15000L,
            serviceFee = 100000L,
            totalRooms = 3,
            occupiedRooms = 2,
            availableRooms = 1
        ).toDomain()
        assertEquals("Dãy A", house.name)
        assertEquals(3, house.totalRooms)

        val joinReq = JoinRequestDto(
            id = 5L,
            roomId = 3L,
            roomName = "Phòng 103",
            houseId = 1L,
            houseName = "Dãy A",
            tenantUserId = 9L,
            tenantUsername = "khachmoi",
            tenantFullName = "Lê Khách Mới",
            tenantPhone = "0922333444",
            idCard = "********5566",
            hometown = "Hải Phòng",
            status = "PENDING",
            createdAt = "2026-12-13T10:00:00+07:00"
        ).toDomain()
        assertEquals("PENDING", joinReq.status)
        assertEquals("********5566", joinReq.idCard)
    }
}
