package vn.qlpt

import io.ktor.client.request.delete
import io.ktor.client.request.get
import io.ktor.client.request.header
import io.ktor.client.request.patch
import io.ktor.client.request.post
import io.ktor.client.request.put
import io.ktor.client.request.setBody
import io.ktor.client.statement.bodyAsText
import io.ktor.http.ContentType
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.http.contentType
import io.ktor.server.testing.ApplicationTestBuilder
import io.ktor.server.testing.testApplication
import kotlinx.serialization.json.Json
import vn.qlpt.config.AppConfig
import vn.qlpt.model.AuditLogDto
import vn.qlpt.model.AuthResponse
import vn.qlpt.model.BoardingHouseDto
import vn.qlpt.model.InvoiceDto
import vn.qlpt.model.InvoicePreviewDto
import vn.qlpt.model.RoomDto
import java.time.Instant
import javax.crypto.Mac
import javax.crypto.spec.SecretKeySpec
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class InvoiceAndWebhookTest {

    private val json = Json { ignoreUnknownKeys = true }

    private suspend fun ApplicationTestBuilder.loginAndActivate(
        identifier: String,
        initialPassword: String,
        newPassword: String,
        forwardedIp: String = "10.3.0.1"
    ): AuthResponse {
        val loginRes = client.post("/auth/login") {
            header("X-Forwarded-For", forwardedIp)
            contentType(ContentType.Application.Json)
            setBody("""{"identifier":"$identifier","password":"$initialPassword","rememberMe":true}""")
        }
        assertEquals(HttpStatusCode.OK, loginRes.status)
        val auth = json.decodeFromString<AuthResponse>(loginRes.bodyAsText())
        if (auth.user.mustChangePassword) {
            val changeRes = client.post("/auth/change-password") {
                header("X-Forwarded-For", forwardedIp)
                header(HttpHeaders.Authorization, "Bearer ${auth.accessToken}")
                contentType(ContentType.Application.Json)
                setBody("""{"oldPassword":"$initialPassword","newPassword":"$newPassword","refreshToken":"${auth.refreshToken}"}""")
            }
            assertEquals(HttpStatusCode.OK, changeRes.status)
        }
        return auth
    }

    private fun signWebhook(timestamp: Long, rawBody: String, secret: ByteArray = AppConfig.paymentWebhookSecret): String {
        val mac = Mac.getInstance("HmacSHA256").apply {
            init(SecretKeySpec(secret, "HmacSHA256"))
        }
        return mac.doFinal("$timestamp.$rawBody".toByteArray(Charsets.UTF_8))
            .joinToString("") { "%02x".format(it) }
    }

    @Test
    fun `server calculates per-house tiered billing blocks cross-landlord IDOR and locks paid invoices`() = testApplication {
        TestDbSupport.configureApp(this)

        val admin = loginAndActivate("admin", "123456", "RootGuard2026", "10.3.0.10")
        val landlord = loginAndActivate("chutro", "123456", "OwnerSafe2026", "10.3.0.11")

        val houses = json.decodeFromString<List<BoardingHouseDto>>(
            client.get("/landlord/houses") { header(HttpHeaders.Authorization, "Bearer ${landlord.accessToken}") }.bodyAsText()
        )
        val houseA = houses.first { it.name.contains("Dãy A") }
        val houseB = houses.first { it.name.contains("Dãy B") }

        val rooms = json.decodeFromString<List<RoomDto>>(
            client.get("/landlord/rooms") { header(HttpHeaders.Authorization, "Bearer ${landlord.accessToken}") }.bodyAsText()
        )
        val roomA102 = rooms.first { it.houseId == houseA.id && it.name == "Phòng 102" }
        val roomA103 = rooms.first { it.houseId == houseA.id && it.name == "Phòng 103" }
        val roomB101 = rooms.first { it.houseId == houseB.id && it.name == "Phòng 101" }

        // 1. Cập nhật bậc thang điện riêng cho Dãy A ('50:2000,-:3000'), Dãy B vẫn giữ giá phẳng 3800 / 18000 / 120000
        val updateHouseARes = client.put("/landlord/houses/${houseA.id}") {
            header(HttpHeaders.Authorization, "Bearer ${landlord.accessToken}")
            contentType(ContentType.Application.Json)
            setBody(
                """
                {
                    "name": "${houseA.name}",
                    "address": "${houseA.address}",
                    "contactPhone": "0909888999",
                    "electricRate": 3500,
                    "waterRate": 15000,
                    "serviceFee": 100000,
                    "electricTiers": "50:2000,-:3000",
                    "waterTiers": ""
                }
                """.trimIndent()
            )
        }
        assertEquals(HttpStatusCode.OK, updateHouseARes.status)

        // 2. Preview trên Phòng 103 (Dãy A, chưa có hóa đơn) -> tính theo bậc thang của Dãy A
        val previewA103 = json.decodeFromString<InvoicePreviewDto>(
            client.post("/landlord/invoices/preview") {
                header(HttpHeaders.Authorization, "Bearer ${landlord.accessToken}")
                contentType(ContentType.Application.Json)
                setBody("""{"roomId":${roomA103.id},"newElectric":80,"newWater":10,"initialOldElectric":10,"initialOldWater":5}""")
            }.bodyAsText()
        )
        assertFalse(previewA103.hasPreviousInvoice)
        assertEquals(160_000L, previewA103.electricCost) // 50*2000 + 20*3000
        assertEquals(75_000L, previewA103.waterCost)     // 5 * 15000
        assertEquals(2_535_000L, previewA103.totalAmount)

        // 3. Preview trên Phòng 101 (Dãy B, giá phòng 2.600.000, điện 3800, nước 18000, phí 120000) -> tính theo bảng giá Dãy B!
        val previewB101 = json.decodeFromString<InvoicePreviewDto>(
            client.post("/landlord/invoices/preview") {
                header(HttpHeaders.Authorization, "Bearer ${landlord.accessToken}")
                contentType(ContentType.Application.Json)
                setBody("""{"roomId":${roomB101.id},"newElectric":50,"newWater":5,"initialOldElectric":0,"initialOldWater":0}""")
            }.bodyAsText()
        )
        assertEquals(3800L, previewB101.electricRate)
        assertEquals(190_000L, previewB101.electricCost) // 50 * 3800
        assertEquals(18000L, previewB101.waterRate)
        assertEquals(90_000L, previewB101.waterCost)     // 5 * 18000
        assertEquals(120_000L, previewB101.serviceFee)
        assertEquals(3_000_000L, previewB101.totalAmount) // 2_600_000 + 120_000 + 190_000 + 90_000

        // 4. Tạo hóa đơn kỳ '12/2026' cho Phòng 102 (Dãy A) kèm trường giả mạo -> server bỏ qua trường giả mạo
        val createRes = client.post("/landlord/invoices") {
            header(HttpHeaders.Authorization, "Bearer ${landlord.accessToken}")
            contentType(ContentType.Application.Json)
            setBody(
                """
                {
                    "roomId": ${roomA102.id},
                    "monthYear": "12/2026",
                    "newElectric": 200,
                    "newWater": 28,
                    "initialOldElectric": 0,
                    "initialOldWater": 0,
                    "roomPrice": 1,
                    "totalAmount": 1,
                    "isPaid": true
                }
                """.trimIndent()
            )
        }
        assertEquals(HttpStatusCode.Created, createRes.status)
        val created = json.decodeFromString<InvoiceDto>(createRes.bodyAsText())
        assertEquals(2_835_000L, created.totalAmount)
        assertFalse(created.isPaid)
        assertEquals(houseA.id, created.houseId)

        // 5. Chủ trọ B khác không thể xem/sửa/thu tiền hóa đơn của Chủ trọ A (404 anti-IDOR)
        client.post("/admin/users") {
            header(HttpHeaders.Authorization, "Bearer ${admin.accessToken}")
            contentType(ContentType.Application.Json)
            setBody("""{"username":"chutro2","password":"SecondOwner2026","fullName":"Chủ Trọ 2","phone":"0955666777","role":"LANDLORD"}""")
        }
        val landlord2 = loginAndActivate("chutro2", "SecondOwner2026", "Owner2Secure2026", "10.3.0.12")
        assertEquals(
            HttpStatusCode.NotFound,
            client.post("/landlord/invoices/${created.id}/manual-payment") {
                header(HttpHeaders.Authorization, "Bearer ${landlord2.accessToken}")
                contentType(ContentType.Application.Json)
                setBody("""{"reason":"Chủ trọ khác cố thu tiền"}""")
            }.status
        )

        // 6. Đổi đơn giá Dãy A sang 9.999đ rồi sửa chỉ số hóa đơn 12/2026 -> phải giữ nguyên snapshot bậc thang lúc lập
        client.put("/landlord/houses/${houseA.id}") {
            header(HttpHeaders.Authorization, "Bearer ${landlord.accessToken}")
            contentType(ContentType.Application.Json)
            setBody("""{"name":"${houseA.name}","address":"${houseA.address}","contactPhone":"0909888999","electricRate":9999,"waterRate":99999,"serviceFee":500000,"electricTiers":"","waterTiers":""}""")
        }
        val editRes = client.patch("/landlord/invoices/${created.id}/readings") {
            header(HttpHeaders.Authorization, "Bearer ${landlord.accessToken}")
            contentType(ContentType.Application.Json)
            setBody("""{"newElectric":190,"newWater":27,"reason":"Ghi nhầm chỉ số công tơ phòng 102"}""")
        }
        assertEquals(HttpStatusCode.OK, editRes.status)
        assertEquals(2_790_000L, json.decodeFromString<InvoiceDto>(editRes.bodyAsText()).totalAmount)

        // 7. Thu tiền mặt -> chặn sửa/xóa 409 -> hoàn tác tiền mặt -> xóa hóa đơn 204
        val confirmRes = client.post("/landlord/invoices/${created.id}/manual-payment") {
            header(HttpHeaders.Authorization, "Bearer ${landlord.accessToken}")
            contentType(ContentType.Application.Json)
            setBody("""{"reason":"Thu tiền mặt tại quầy"}""")
        }
        assertEquals(HttpStatusCode.OK, confirmRes.status)
        assertTrue(json.decodeFromString<InvoiceDto>(confirmRes.bodyAsText()).isPaid)

        assertEquals(
            HttpStatusCode.Conflict,
            client.delete("/landlord/invoices/${created.id}") {
                header(HttpHeaders.Authorization, "Bearer ${landlord.accessToken}")
                contentType(ContentType.Application.Json)
                setBody("""{"reason":"Cố xóa hóa đơn đã thanh toán"}""")
            }.status
        )

        val revertRes = client.post("/landlord/invoices/${created.id}/revert-manual-payment") {
            header(HttpHeaders.Authorization, "Bearer ${landlord.accessToken}")
            contentType(ContentType.Application.Json)
            setBody("""{"reason":"Nhập nhầm phòng 102"}""")
        }
        assertEquals(HttpStatusCode.OK, revertRes.status)
        assertFalse(json.decodeFromString<InvoiceDto>(revertRes.bodyAsText()).isPaid)

        val deleteUnpaidRes = client.delete("/landlord/invoices/${created.id}") {
            header(HttpHeaders.Authorization, "Bearer ${landlord.accessToken}")
            contentType(ContentType.Application.Json)
            setBody("""{"reason":"Hủy hóa đơn lập nhầm kỳ 12/2026"}""")
        }
        assertEquals(HttpStatusCode.NoContent, deleteUnpaidRes.status)

        val auditLogs = json.decodeFromString<List<AuditLogDto>>(
            client.get("/admin/audit-logs?limit=50") { header(HttpHeaders.Authorization, "Bearer ${admin.accessToken}") }.bodyAsText()
        )
        val invoiceLogs = auditLogs.filter { it.entity == "invoice" && it.entityId == created.id }
        assertTrue(invoiceLogs.any { it.action == "INVOICE_CREATE" })
        assertTrue(invoiceLogs.any { it.action == "INVOICE_UPDATE" })
        assertTrue(invoiceLogs.any { it.action == "PAYMENT_MANUAL_CONFIRM" })
        assertTrue(invoiceLogs.any { it.action == "PAYMENT_MANUAL_REVERT" })
        assertTrue(invoiceLogs.any { it.action == "INVOICE_DELETE" })
    }

    @Test
    fun `hmac webhook marks invoice paid idempotently and blocks manual revert on gateway payment`() = testApplication {
        TestDbSupport.configureApp(this)

        val admin = loginAndActivate("admin", "123456", "RootGuard2026", "10.3.1.1")
        val landlord = loginAndActivate("chutro", "123456", "OwnerSafe2026", "10.3.1.2")

        val initialInvoices = json.decodeFromString<List<InvoiceDto>>(
            client.get("/landlord/invoices") { header(HttpHeaders.Authorization, "Bearer ${landlord.accessToken}") }.bodyAsText()
        )
        val inv102 = initialInvoices.first { it.roomName == "Phòng 102" && !it.isPaid }
        val inv201 = initialInvoices.first { it.roomName == "Phòng 201" && !it.isPaid }
        val nowEpoch = Instant.now().epochSecond

        // Chữ ký sai -> 401
        val badSigBody = """{"transactionId":"TXN-BAD-SIG","orderCode":"INV-${inv102.id}","amount":${inv102.totalAmount},"status":"SUCCESS","paidAt":$nowEpoch}"""
        assertEquals(
            HttpStatusCode.Unauthorized,
            client.post("/payments/webhook") {
                contentType(ContentType.Application.Json)
                header("X-Timestamp", nowEpoch.toString())
                header("X-Signature", "00".repeat(32))
                setBody(badSigBody)
            }.status
        )

        // Lệch số tiền trên Phòng 201 -> 200 OK nhưng giữ nguyên chưa thanh toán
        val mismatchBody = """{"transactionId":"TXN-MISMATCH-201","orderCode":"INV-${inv201.id}","amount":${inv201.totalAmount - 10_000},"status":"SUCCESS","paidAt":$nowEpoch}"""
        assertEquals(
            HttpStatusCode.OK,
            client.post("/payments/webhook") {
                contentType(ContentType.Application.Json)
                header("X-Timestamp", nowEpoch.toString())
                header("X-Signature", signWebhook(nowEpoch, mismatchBody))
                setBody(mismatchBody)
            }.status
        )

        // Webhook hợp lệ trên Phòng 102 -> GATEWAY_WEBHOOK & bất biến
        val validBody = """{"transactionId":"TXN-PAYOS-102","orderCode":"INV-${inv102.id}","amount":${inv102.totalAmount},"status":"SUCCESS","paidAt":$nowEpoch}"""
        val validSig = signWebhook(nowEpoch, validBody)
        assertEquals(
            HttpStatusCode.OK,
            client.post("/payments/webhook") {
                contentType(ContentType.Application.Json)
                header("X-Timestamp", nowEpoch.toString())
                header("X-Signature", validSig)
                setBody(validBody)
            }.status
        )

        // Replay idempotent -> 200 OK
        assertEquals(
            HttpStatusCode.OK,
            client.post("/payments/webhook") {
                contentType(ContentType.Application.Json)
                header("X-Timestamp", nowEpoch.toString())
                header("X-Signature", validSig)
                setBody(validBody)
            }.status
        )

        // Chủ trọ cố hủy thanh toán từ cổng thanh toán -> 409 Conflict
        assertEquals(
            HttpStatusCode.Conflict,
            client.post("/landlord/invoices/${inv102.id}/revert-manual-payment") {
                header(HttpHeaders.Authorization, "Bearer ${landlord.accessToken}")
                contentType(ContentType.Application.Json)
                setBody("""{"reason":"Cố gắng hủy thanh toán từ cổng thanh toán"}""")
            }.status
        )

        val logs = json.decodeFromString<List<AuditLogDto>>(
            client.get("/admin/audit-logs?limit=50") { header(HttpHeaders.Authorization, "Bearer ${admin.accessToken}") }.bodyAsText()
        )
        assertTrue(logs.any { it.action == "WEBHOOK_BAD_SIGNATURE" })
        assertTrue(logs.any { it.action == "WEBHOOK_AMOUNT_MISMATCH" && it.entityId == inv201.id })
        assertEquals(1, logs.count { it.action == "PAYMENT_WEBHOOK_CONFIRM" && it.entityId == inv102.id })
    }
}
