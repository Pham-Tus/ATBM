package com.example.quanlyphongtro

import com.example.quanlyphongtro.data.OfflineCacheStore
import com.example.quanlyphongtro.model.Invoice
import com.example.quanlyphongtro.model.Room
import com.example.quanlyphongtro.model.UserAccount
import com.example.quanlyphongtro.remote.ApiClient
import com.example.quanlyphongtro.remote.ApiErrorParser
import com.example.quanlyphongtro.remote.BillingSettingsDto
import com.example.quanlyphongtro.remote.DashboardStatsDto
import com.example.quanlyphongtro.remote.InvoiceDto
import com.example.quanlyphongtro.remote.RoomDto
import com.example.quanlyphongtro.remote.ServerConfig
import com.example.quanlyphongtro.remote.TenantDto
import com.example.quanlyphongtro.remote.TenantPortalDto
import com.example.quanlyphongtro.remote.UserDto
import com.example.quanlyphongtro.remote.toDomain
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.IOException
import javax.net.ssl.SSLHandshakeException

class RemoteErrorAndConfigTest {

    @Test
    fun normalizeHttpsUrl_rejectsCleartextHttpAndInvalidUrls() {
        assertThrows(IllegalArgumentException::class.java) {
            ServerConfig.normalizeHttpsUrl("http://192.168.1.5:8443")
        }
        assertThrows(IllegalArgumentException::class.java) {
            ServerConfig.normalizeHttpsUrl("HTTP://10.0.2.2:8443/")
        }
        assertThrows(IllegalArgumentException::class.java) {
            ServerConfig.normalizeHttpsUrl("")
        }
        assertThrows(IllegalArgumentException::class.java) {
            ServerConfig.normalizeHttpsUrl("   ")
        }
        assertThrows(IllegalArgumentException::class.java) {
            ServerConfig.normalizeHttpsUrl("192.168.1.5:8443")
        }
        assertThrows(IllegalArgumentException::class.java) {
            ServerConfig.normalizeHttpsUrl("https://")
        }
        assertThrows(IllegalArgumentException::class.java) {
            ServerConfig.normalizeHttpsUrl("https://user:pass@10.0.2.2:8443/")
        }
        assertThrows(IllegalArgumentException::class.java) {
            ServerConfig.normalizeHttpsUrl("https://10.0.2.2:8443/?token=abc")
        }
    }

    @Test
    fun normalizeHttpsUrl_normalizesValidHttpsUrlsWithTrailingSlash() {
        assertEquals(
            "https://192.168.1.5:8443/",
            ServerConfig.normalizeHttpsUrl("https://192.168.1.5:8443")
        )
        assertEquals(
            "https://10.0.2.2:8443/",
            ServerConfig.normalizeHttpsUrl("  HTTPS://10.0.2.2:8443/  ")
        )
        assertEquals(
            "https://qlpt.example.com/api/",
            ServerConfig.normalizeHttpsUrl("https://qlpt.example.com/api")
        )
        assertEquals(
            "https://qlpt.example.com/api/",
            ServerConfig.normalizeHttpsUrl("https://qlpt.example.com/api/")
        )
    }

    @Test
    fun parseHttpError_maps429LockoutAnd409ConflictToVietnameseMessages() {
        val rateErr = ApiErrorParser.parseHttpError(
            429,
            """{"error":"ACCOUNT_TEMPORARILY_LOCKED","retryAfterSeconds":900}"""
        )
        assertTrue(rateErr.message.contains("15 phút"))
        assertEquals("ACCOUNT_TEMPORARILY_LOCKED", rateErr.code)
        assertEquals(900L, rateErr.retryAfterSeconds)
        assertFalse(rateErr.unauthorized)
        assertFalse(rateErr.passwordChangeRequired)

        val roundingErr = ApiErrorParser.parseHttpError(
            429,
            """{"error":"ACCOUNT_TEMPORARILY_LOCKED","retryAfterSeconds":61}"""
        )
        assertTrue(roundingErr.message.contains("2 phút"))

        val conflict = ApiErrorParser.parseHttpError(
            409,
            """{"error":"CONFLICT","message":"Phòng đã có hóa đơn đã thanh toán"}"""
        )
        assertEquals("Phòng đã có hóa đơn đã thanh toán", conflict.message)
        assertEquals("CONFLICT", conflict.code)
        assertFalse(conflict.unauthorized)
    }

    @Test
    fun parseHttpError_maps403AccountDisabledAndPasswordChangeRequiredAnd401() {
        val disabled = ApiErrorParser.parseHttpError(
            403,
            """{"error":"ACCOUNT_DISABLED","message":"Tài khoản đã bị khóa"}"""
        )
        assertTrue(disabled.unauthorized)
        assertFalse(disabled.passwordChangeRequired)
        assertEquals("ACCOUNT_DISABLED", disabled.code)
        assertEquals("Tài khoản đã bị khóa", disabled.message)

        val mustChange = ApiErrorParser.parseHttpError(
            403,
            """{"error":"PASSWORD_CHANGE_REQUIRED","message":"Bạn phải đổi mật khẩu trước khi tiếp tục"}"""
        )
        assertFalse(mustChange.unauthorized)
        assertTrue(mustChange.passwordChangeRequired)
        assertEquals("PASSWORD_CHANGE_REQUIRED", mustChange.code)

        val unauthExpired = ApiErrorParser.parseHttpError(
            401,
            """{"error":"TOKEN_INVALID_OR_EXPIRED"}"""
        )
        assertTrue(unauthExpired.unauthorized)
        assertEquals("TOKEN_INVALID_OR_EXPIRED", unauthExpired.code)

        val badCreds = ApiErrorParser.parseHttpError(
            401,
            """{"error":"INVALID_CREDENTIALS"}"""
        )
        assertTrue(badCreds.unauthorized)
        assertEquals("INVALID_CREDENTIALS", badCreds.code)
        assertTrue(badCreds.message.contains("Sai tên đăng nhập hoặc mật khẩu"))
    }

    @Test
    fun parseHttpError_handlesMalformedBodyAndNetworkExceptionsSafely() {
        val malformed500 = ApiErrorParser.parseHttpError(502, "<html>Bad Gateway</html>")
        assertFalse(malformed500.unauthorized)
        assertEquals("SERVER_ERROR", malformed500.code)
        assertTrue(malformed500.message.contains("502"))

        val empty404 = ApiErrorParser.parseHttpError(404, null)
        assertEquals("NOT_FOUND", empty404.code)
        assertTrue(empty404.message.isNotBlank())

        val badRequest = ApiErrorParser.parseHttpError(
            400,
            """{"error":"BAD_REQUEST","message":"Kỳ hóa đơn phải có dạng MM/yyyy"}"""
        )
        assertEquals("Kỳ hóa đơn phải có dạng MM/yyyy", badRequest.message)

        val ioErr = ApiErrorParser.parseException(IOException("timeout"))
        assertEquals("NETWORK_ERROR", ioErr.code)
        assertEquals("Không kết nối được máy chủ. Vui lòng kiểm tra mạng hoặc cấu hình Server.", ioErr.message)

        val tlsErr = ApiErrorParser.parseException(SSLHandshakeException("untrusted cert"))
        assertEquals("TLS_ERROR", tlsErr.code)
        assertTrue(tlsErr.message.contains("HTTPS"))
    }

    @Test
    fun dtoToDomain_mapsAllCoreEntitiesAccurately() {
        val userDto = UserDto(
            id = 1L,
            username = "admin",
            fullName = "Quản trị viên",
            phone = "0909888999",
            role = UserAccount.ROLE_ADMIN,
            roomId = null,
            roomName = null,
            isActive = true,
            createdAt = "2026-12-09T07:00:00+07:00",
            mustChangePassword = true
        )
        val user = userDto.toDomain()
        assertEquals(1L, user.id)
        assertEquals("", user.passwordHash)
        assertTrue(user.isAdmin)
        assertTrue(user.mustChangePassword)

        val roomDto = RoomDto(
            id = 10L,
            name = "Phòng 101",
            price = 3_000_000L,
            area = 25.5,
            status = Room.STATUS_OCCUPIED,
            description = "Có ban công",
            tenantName = "Nguyễn Văn An"
        )
        val room = roomDto.toDomain()
        assertEquals(10L, room.id)
        assertTrue(room.isOccupied)
        assertEquals("Nguyễn Văn An", room.tenantName)

        val tenantDto = TenantDto(
            id = 20L,
            fullName = "Nguyễn Văn An",
            phone = "0912345678",
            idCard = "********2345",
            hometown = "Hà Nội",
            roomId = 10L,
            roomName = "Phòng 101",
            startDate = "01/01/2026",
            deposit = 3_000_000L
        )
        val tenant = tenantDto.toDomain()
        assertEquals(20L, tenant.id)
        assertEquals("********2345", tenant.idCard)
        assertEquals(3_000_000L, tenant.deposit)

        val invoiceDto = InvoiceDto(
            id = 30L,
            roomId = 10L,
            roomName = "Phòng 101",
            tenantName = "Nguyễn Văn An",
            monthYear = "11/2026",
            roomPrice = 3_000_000L,
            oldElectric = 100,
            newElectric = 150,
            electricRate = 3_500L,
            oldWater = 20,
            newWater = 25,
            waterRate = 15_000L,
            serviceFee = 100_000L,
            electricCost = 175_000L,
            waterCost = 75_000L,
            totalAmount = 3_350_000L,
            isPaid = true,
            createdDate = "01/12/2026",
            paymentMethod = Invoice.PAYMENT_MANUAL,
            paidAt = "2026-12-02T10:00:00+07:00"
        )
        val invoice = invoiceDto.toDomain()
        assertEquals(50, invoice.electricUsage)
        assertEquals(5, invoice.waterUsage)
        assertEquals(3_350_000L, invoice.totalAmount)
        assertEquals(Invoice.PAYMENT_MANUAL, invoice.paymentMethod)

        val settings = BillingSettingsDto(
            electricRate = 3_500L,
            waterRate = 15_000L,
            serviceFee = 100_000L,
            landlordPhone = "0909888999",
            electricTiers = "50:1984,-:2998",
            waterTiers = ""
        ).toDomain()
        assertEquals("50:1984,-:2998", settings.electricTiers)
        assertEquals("0909888999", settings.landlordPhone)

        val stats = DashboardStatsDto(
            totalRooms = 5,
            availableRooms = 2,
            occupiedRooms = 3,
            totalTenants = 3,
            unpaidInvoices = 1,
            paidInvoices = 2,
            unpaidAmount = 3_200_000L,
            paidAmount = 6_400_000L,
            totalDeposit = 9_000_000L,
            totalUsers = 3,
            adminCount = 1,
            activeUsers = 3
        ).toDomain()
        assertEquals(60, stats.occupancyPercent)
        assertEquals(9_000_000L, stats.totalDeposit)

        val portal = TenantPortalDto(
            user = userDto.copy(id = 2L, username = "an", role = UserAccount.ROLE_USER, roomId = 10L),
            myRoom = roomDto,
            myTenantProfile = tenantDto,
            myInvoices = listOf(invoiceDto),
            availableRooms = listOf(roomDto.copy(id = 11L, name = "Phòng 102", status = Room.STATUS_AVAILABLE, tenantName = null)),
            landlordPhone = "0909888999"
        ).toDomain()
        assertEquals("an", portal.user.username)
        assertNotNull(portal.myRoom)
        assertEquals("********2345", portal.myTenantProfile?.idCard)
        assertEquals(1, portal.myInvoices.size)
        assertEquals(1, portal.availableRooms.size)
        assertEquals("0909888999", portal.landlordPhone)
    }

    @Test
    fun gsonDeserialization_preservesKotlinDefaultsWhenBackendOmitsDefaultFields() {
        // Ktor kotlinx.serialization (encodeDefaults = false) omits fields equal to their default values
        val minimalUserJson = """{"id":1,"username":"admin","fullName":"Admin","phone":"0909","role":"ADMIN"}"""
        val user = ApiClient.gson.fromJson(minimalUserJson, UserDto::class.java).toDomain()
        assertTrue(user.isActive)
        assertFalse(user.mustChangePassword)
        assertEquals("", user.createdAt)
        assertNull(user.roomId)

        val minimalPortalJson = """{"user":$minimalUserJson,"landlordPhone":"0909888999"}"""
        val portal = ApiClient.gson.fromJson(minimalPortalJson, TenantPortalDto::class.java).toDomain()
        assertTrue(portal.myInvoices.isEmpty())
        assertTrue(portal.availableRooms.isEmpty())
        assertNull(portal.myRoom)
        assertNull(portal.myTenantProfile)
    }

    @Test
    fun maskIdCardForCache_masksRawIdCardAndPreservesAlreadyMasked() {
        assertEquals("********2345", OfflineCacheStore.maskIdCardForCache("********2345"))
        assertEquals("********8901", OfflineCacheStore.maskIdCardForCache("012345678901"))
        assertEquals("****", OfflineCacheStore.maskIdCardForCache("1234"))
        assertEquals("", OfflineCacheStore.maskIdCardForCache("   "))
    }
}
