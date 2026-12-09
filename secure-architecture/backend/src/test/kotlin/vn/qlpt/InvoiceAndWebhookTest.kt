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
        newPassword: String
    ): AuthResponse {
        val loginRes = client.post("/auth/login") {
            contentType(ContentType.Application.Json)
            setBody("""{"identifier":"$identifier","password":"$initialPassword","rememberMe":true}""")
        }
        assertEquals(HttpStatusCode.OK, loginRes.status)
        val auth = json.decodeFromString<AuthResponse>(loginRes.bodyAsText())
        if (auth.user.mustChangePassword) {
            val changeRes = client.post("/auth/change-password") {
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
    fun `server calculates tiered billing ignores client tampering and locks paid invoices`() = testApplication {
        TestDbSupport.configureApp(this)

        val admin = loginAndActivate("admin", "123456", "AdminSecure2026")
        val rooms = json.decodeFromString<List<RoomDto>>(
            client.get("/admin/rooms") { header(HttpHeaders.Authorization, "Bearer ${admin.accessToken}") }.bodyAsText()
        )
        val room102 = rooms.first { it.name == "Phòng 102" }
        val room103 = rooms.first { it.name == "Phòng 103" }

        // 1. Cập nhật cấu hình bậc thang điện '50:2000,-:3000', nước 15.000đ, phí dịch vụ 100.000đ
        val updateSettingsRes = client.put("/admin/settings") {
            header(HttpHeaders.Authorization, "Bearer ${admin.accessToken}")
            contentType(ContentType.Application.Json)
            setBody(
                """
                {
                    "electricRate": 3500,
                    "waterRate": 15000,
                    "serviceFee": 100000,
                    "landlordPhone": "0909888999",
                    "electricTiers": "50:2000,-:3000",
                    "waterTiers": ""
                }
                """.trimIndent()
            )
        }
        assertEquals(HttpStatusCode.OK, updateSettingsRes.status)

        // 2. Preview trên Phòng 103 (chưa từng có hóa đơn) -> dùng initialOldElectric/initialOldWater
        val preview103Res = client.post("/admin/invoices/preview") {
            header(HttpHeaders.Authorization, "Bearer ${admin.accessToken}")
            contentType(ContentType.Application.Json)
            setBody("""{"roomId":${room103.id},"newElectric":80,"newWater":10,"initialOldElectric":10,"initialOldWater":5}""")
        }
        assertEquals(HttpStatusCode.OK, preview103Res.status)
        val preview103 = json.decodeFromString<InvoicePreviewDto>(preview103Res.bodyAsText())
        assertFalse(preview103.hasPreviousInvoice)
        assertEquals(10, preview103.oldElectric)
        assertEquals(70, preview103.electricUsage)
        assertEquals(160_000L, preview103.electricCost) // 50*2000 + 20*3000
        assertEquals(5, preview103.oldWater)
        assertEquals(5, preview103.waterUsage)
        assertEquals(75_000L, preview103.waterCost)
        assertEquals(2_535_000L, preview103.totalAmount) // 2_200_000 + 100_000 + 160_000 + 75_000

        // 3. Preview trên Phòng 102 (đã có hóa đơn 11/2026: newElectric=130, newWater=23) -> phớt lờ initialOld* từ client
        val preview102Res = client.post("/admin/invoices/preview") {
            header(HttpHeaders.Authorization, "Bearer ${admin.accessToken}")
            contentType(ContentType.Application.Json)
            setBody("""{"roomId":${room102.id},"newElectric":200,"newWater":28,"initialOldElectric":0,"initialOldWater":0}""")
        }
        assertEquals(HttpStatusCode.OK, preview102Res.status)
        val preview102 = json.decodeFromString<InvoicePreviewDto>(preview102Res.bodyAsText())
        assertTrue(preview102.hasPreviousInvoice)
        assertEquals(130, preview102.oldElectric)
        assertEquals(70, preview102.electricUsage)
        assertEquals(160_000L, preview102.electricCost)
        assertEquals(23, preview102.oldWater)
        assertEquals(5, preview102.waterUsage)
        assertEquals(75_000L, preview102.waterCost)
        assertEquals(2_835_000L, preview102.totalAmount) // 2_500_000 + 100_000 + 160_000 + 75_000

        // 4. Kiểm tra định dạng monthYear không hợp lệ -> 400 Bad Request
        val badPeriodRes = client.post("/admin/invoices") {
            header(HttpHeaders.Authorization, "Bearer ${admin.accessToken}")
            contentType(ContentType.Application.Json)
            setBody("""{"roomId":${room102.id},"monthYear":"2026-12","newElectric":200,"newWater":28}""")
        }
        assertEquals(HttpStatusCode.BadRequest, badPeriodRes.status)

        // 5. Tạo hóa đơn kỳ '12/2026' cho Phòng 102 kèm các trường giả mạo từ client -> server tự tính & bỏ qua trường giả mạo
        val createRes = client.post("/admin/invoices") {
            header(HttpHeaders.Authorization, "Bearer ${admin.accessToken}")
            contentType(ContentType.Application.Json)
            setBody(
                """
                {
                    "roomId": ${room102.id},
                    "monthYear": "12/2026",
                    "newElectric": 200,
                    "newWater": 28,
                    "initialOldElectric": 0,
                    "initialOldWater": 0,
                    "roomPrice": 1,
                    "electricRate": 1,
                    "totalAmount": 1,
                    "isPaid": true,
                    "paymentMethod": "GATEWAY_WEBHOOK"
                }
                """.trimIndent()
            )
        }
        assertEquals(HttpStatusCode.Created, createRes.status)
        val created = json.decodeFromString<InvoiceDto>(createRes.bodyAsText())
        assertEquals(room102.id, created.roomId)
        assertEquals("Phòng 102", created.roomName)
        assertEquals("Trần Thị Bình", created.tenantName)
        assertEquals("12/2026", created.monthYear)
        assertEquals(130, created.oldElectric)
        assertEquals(200, created.newElectric)
        assertEquals(160_000L, created.electricCost)
        assertEquals(23, created.oldWater)
        assertEquals(28, created.newWater)
        assertEquals(75_000L, created.waterCost)
        assertEquals(2_500_000L, created.roomPrice)
        assertEquals(100_000L, created.serviceFee)
        assertEquals(2_835_000L, created.totalAmount)
        assertFalse(created.isPaid)
        assertNull(created.paymentMethod)
        assertNull(created.paidAt)
        assertTrue(created.createdDate.isNotBlank())

        // 6. Tạo trùng kỳ (roomId, monthYear) -> 409 Conflict
        val dupRes = client.post("/admin/invoices") {
            header(HttpHeaders.Authorization, "Bearer ${admin.accessToken}")
            contentType(ContentType.Application.Json)
            setBody("""{"roomId":${room102.id},"monthYear":"12/2026","newElectric":210,"newWater":29}""")
        }
        assertEquals(HttpStatusCode.Conflict, dupRes.status)

        // 7. Đổi đơn giá toàn cục sang 9.999đ rồi sửa chỉ số hóa đơn 12/2026 -> phải tính theo bậc thang đã snapshot lúc lập!
        val changeSettingsRes = client.put("/admin/settings") {
            header(HttpHeaders.Authorization, "Bearer ${admin.accessToken}")
            contentType(ContentType.Application.Json)
            setBody("""{"electricRate":9999,"waterRate":99999,"serviceFee":500000,"landlordPhone":"0909888999","electricTiers":"","waterTiers":""}""")
        }
        assertEquals(HttpStatusCode.OK, changeSettingsRes.status)

        val shortReasonEdit = client.patch("/admin/invoices/${created.id}/readings") {
            header(HttpHeaders.Authorization, "Bearer ${admin.accessToken}")
            contentType(ContentType.Application.Json)
            setBody("""{"newElectric":190,"newWater":27,"reason":"nhầm"}""")
        }
        assertEquals(HttpStatusCode.BadRequest, shortReasonEdit.status)

        val editRes = client.patch("/admin/invoices/${created.id}/readings") {
            header(HttpHeaders.Authorization, "Bearer ${admin.accessToken}")
            contentType(ContentType.Application.Json)
            setBody("""{"newElectric":190,"newWater":27,"reason":"Ghi nhầm chỉ số công tơ phòng 102"}""")
        }
        assertEquals(HttpStatusCode.OK, editRes.status)
        val edited = json.decodeFromString<InvoiceDto>(editRes.bodyAsText())
        assertEquals(190, edited.newElectric)
        assertEquals(130_000L, edited.electricCost) // 60 kWh -> 50*2000 + 10*3000 = 130_000
        assertEquals(27, edited.newWater)
        assertEquals(60_000L, edited.waterCost)     // 4 m3 * 15_000 = 60_000
        assertEquals(2_790_000L, edited.totalAmount) // 2_500_000 + 100_000 + 130_000 + 60_000

        // 8. Xác nhận thu tiền mặt -> chuyển isPaid=true, paymentMethod=MANUAL_CASH; chặn sửa/xóa 409 Conflict
        val confirmRes = client.post("/admin/invoices/${created.id}/manual-payment") {
            header(HttpHeaders.Authorization, "Bearer ${admin.accessToken}")
            contentType(ContentType.Application.Json)
            setBody("""{"reason":"Thu tiền mặt tại quầy"}""")
        }
        assertEquals(HttpStatusCode.OK, confirmRes.status)
        val paid = json.decodeFromString<InvoiceDto>(confirmRes.bodyAsText())
        assertTrue(paid.isPaid)
        assertEquals("MANUAL_CASH", paid.paymentMethod)
        assertNotNull(paid.paidAt)

        val confirmAgainRes = client.post("/admin/invoices/${created.id}/manual-payment") {
            header(HttpHeaders.Authorization, "Bearer ${admin.accessToken}")
            contentType(ContentType.Application.Json)
            setBody("""{"reason":"Xác nhận lặp lại"}""")
        }
        assertEquals(HttpStatusCode.Conflict, confirmAgainRes.status)

        val editPaidRes = client.patch("/admin/invoices/${created.id}/readings") {
            header(HttpHeaders.Authorization, "Bearer ${admin.accessToken}")
            contentType(ContentType.Application.Json)
            setBody("""{"newElectric":195,"newWater":27,"reason":"Cố sửa hóa đơn đã thanh toán"}""")
        }
        assertEquals(HttpStatusCode.Conflict, editPaidRes.status)

        val deletePaidRes = client.delete("/admin/invoices/${created.id}") {
            header(HttpHeaders.Authorization, "Bearer ${admin.accessToken}")
            contentType(ContentType.Application.Json)
            setBody("""{"reason":"Cố xóa hóa đơn đã thanh toán"}""")
        }
        assertEquals(HttpStatusCode.Conflict, deletePaidRes.status)

        // 9. Hủy xác nhận tiền mặt -> kiểm tra lý do >= 5 ký tự, chuyển về isPaid=false và ghi audit PAYMENT_MANUAL_REVERT
        val shortReasonRevert = client.post("/admin/invoices/${created.id}/revert-manual-payment") {
            header(HttpHeaders.Authorization, "Bearer ${admin.accessToken}")
            contentType(ContentType.Application.Json)
            setBody("""{"reason":"sai"}""")
        }
        assertEquals(HttpStatusCode.BadRequest, shortReasonRevert.status)

        val revertRes = client.post("/admin/invoices/${created.id}/revert-manual-payment") {
            header(HttpHeaders.Authorization, "Bearer ${admin.accessToken}")
            contentType(ContentType.Application.Json)
            setBody("""{"reason":"Nhập nhầm phòng 102"}""")
        }
        assertEquals(HttpStatusCode.OK, revertRes.status)
        val reverted = json.decodeFromString<InvoiceDto>(revertRes.bodyAsText())
        assertFalse(reverted.isPaid)
        assertNull(reverted.paymentMethod)
        assertNull(reverted.paidAt)

        // 10. Xóa hóa đơn sau khi đã hoàn tác về chưa thanh toán -> 204 No Content
        val deleteUnpaidRes = client.delete("/admin/invoices/${created.id}") {
            header(HttpHeaders.Authorization, "Bearer ${admin.accessToken}")
            contentType(ContentType.Application.Json)
            setBody("""{"reason":"Hủy hóa đơn lập nhầm kỳ 12/2026"}""")
        }
        assertEquals(HttpStatusCode.NoContent, deleteUnpaidRes.status)

        val invoicesAfterDelete = json.decodeFromString<List<InvoiceDto>>(
            client.get("/admin/invoices") { header(HttpHeaders.Authorization, "Bearer ${admin.accessToken}") }.bodyAsText()
        )
        assertTrue(invoicesAfterDelete.none { it.id == created.id })

        // 11. Xác minh nhật ký kiểm toán đầy đủ cho toàn bộ vòng đời hóa đơn
        val auditLogs = json.decodeFromString<List<AuditLogDto>>(
            client.get("/admin/audit-logs?limit=50") { header(HttpHeaders.Authorization, "Bearer ${admin.accessToken}") }.bodyAsText()
        )
        val invoiceLogs = auditLogs.filter { it.entity == "invoice" && it.entityId == created.id }
        assertTrue(invoiceLogs.any { it.action == "INVOICE_CREATE" })
        assertTrue(invoiceLogs.any { it.action == "INVOICE_UPDATE" && it.reason == "Ghi nhầm chỉ số công tơ phòng 102" })
        assertTrue(invoiceLogs.any { it.action == "PAYMENT_MANUAL_CONFIRM" && it.reason == "Thu tiền mặt tại quầy" })
        assertTrue(invoiceLogs.any { it.action == "PAYMENT_MANUAL_REVERT" && it.reason == "Nhập nhầm phòng 102" })
        assertTrue(invoiceLogs.any { it.action == "INVOICE_DELETE" && it.reason == "Hủy hóa đơn lập nhầm kỳ 12/2026" })
    }

    @Test
    fun `hmac webhook marks invoice paid idempotently and blocks manual revert on gateway payment`() = testApplication {
        TestDbSupport.configureApp(this)

        val admin = loginAndActivate("admin", "123456", "AdminSecure2026")
        val initialInvoices = json.decodeFromString<List<InvoiceDto>>(
            client.get("/admin/invoices") { header(HttpHeaders.Authorization, "Bearer ${admin.accessToken}") }.bodyAsText()
        )
        val inv102 = initialInvoices.first { it.roomName == "Phòng 102" && !it.isPaid }
        val inv201 = initialInvoices.first { it.roomName == "Phòng 201" && !it.isPaid }
        val nowEpoch = Instant.now().epochSecond

        // 1. Chữ ký sai -> 401 Unauthorized + ghi audit WEBHOOK_BAD_SIGNATURE
        val badSigBody = """{"transactionId":"TXN-BAD-SIG","orderCode":"INV-${inv102.id}","amount":${inv102.totalAmount},"status":"SUCCESS","paidAt":$nowEpoch}"""
        val badSigRes = client.post("/payments/webhook") {
            contentType(ContentType.Application.Json)
            header("X-Timestamp", nowEpoch.toString())
            header("X-Signature", "00".repeat(32))
            setBody(badSigBody)
        }
        assertEquals(HttpStatusCode.Unauthorized, badSigRes.status)

        // 2. Timestamp cũ hơn 5 phút -> 401 Unauthorized
        val staleTs = nowEpoch - 400
        val staleBody = """{"transactionId":"TXN-STALE","orderCode":"INV-${inv102.id}","amount":${inv102.totalAmount},"status":"SUCCESS","paidAt":$staleTs}"""
        val staleRes = client.post("/payments/webhook") {
            contentType(ContentType.Application.Json)
            header("X-Timestamp", staleTs.toString())
            header("X-Signature", signWebhook(staleTs, staleBody))
            setBody(staleBody)
        }
        assertEquals(HttpStatusCode.Unauthorized, staleRes.status)

        // 3. Hóa đơn không tồn tại (INV-99999) với chữ ký hợp lệ -> 404 Not Found (không được lỗi FK 500)
        val unknownBody = """{"transactionId":"TXN-UNKNOWN","orderCode":"INV-99999","amount":100000,"status":"SUCCESS","paidAt":$nowEpoch}"""
        val unknownRes = client.post("/payments/webhook") {
            contentType(ContentType.Application.Json)
            header("X-Timestamp", nowEpoch.toString())
            header("X-Signature", signWebhook(nowEpoch, unknownBody))
            setBody(unknownBody)
        }
        assertEquals(HttpStatusCode.NotFound, unknownRes.status)

        // 4. Lệch số tiền trên Phòng 201 -> 200 OK nhưng giữ nguyên isPaid = false + ghi audit WEBHOOK_AMOUNT_MISMATCH
        val mismatchBody = """{"transactionId":"TXN-MISMATCH-201","orderCode":"INV-${inv201.id}","amount":${inv201.totalAmount - 10_000},"status":"SUCCESS","paidAt":$nowEpoch}"""
        val mismatchRes = client.post("/payments/webhook") {
            contentType(ContentType.Application.Json)
            header("X-Timestamp", nowEpoch.toString())
            header("X-Signature", signWebhook(nowEpoch, mismatchBody))
            setBody(mismatchBody)
        }
        assertEquals(HttpStatusCode.OK, mismatchRes.status)

        val invoicesAfterMismatch = json.decodeFromString<List<InvoiceDto>>(
            client.get("/admin/invoices") { header(HttpHeaders.Authorization, "Bearer ${admin.accessToken}") }.bodyAsText()
        )
        assertFalse(invoicesAfterMismatch.first { it.id == inv201.id }.isPaid)

        // Hóa đơn Phòng 201 đã có bản ghi payment_transactions -> DELETE bị chặn 409 Conflict
        val deleteWithTxnRes = client.delete("/admin/invoices/${inv201.id}") {
            header(HttpHeaders.Authorization, "Bearer ${admin.accessToken}")
            contentType(ContentType.Application.Json)
            setBody("""{"reason":"Thử xóa hóa đơn có giao dịch cổng"}""")
        }
        assertEquals(HttpStatusCode.Conflict, deleteWithTxnRes.status)

        // 5. Webhook hợp lệ trên Phòng 102 -> chuyển isPaid = true, paymentMethod = GATEWAY_WEBHOOK
        val validBody = """{"transactionId":"TXN-PAYOS-102","orderCode":"INV-${inv102.id}","amount":${inv102.totalAmount},"status":"SUCCESS","paidAt":$nowEpoch}"""
        val validSig = signWebhook(nowEpoch, validBody)
        val validRes = client.post("/payments/webhook") {
            contentType(ContentType.Application.Json)
            header("X-Timestamp", nowEpoch.toString())
            header("X-Signature", validSig)
            setBody(validBody)
        }
        assertEquals(HttpStatusCode.OK, validRes.status)

        val afterPay = json.decodeFromString<List<InvoiceDto>>(
            client.get("/admin/invoices") { header(HttpHeaders.Authorization, "Bearer ${admin.accessToken}") }.bodyAsText()
        ).first { it.id == inv102.id }
        assertTrue(afterPay.isPaid)
        assertEquals("GATEWAY_WEBHOOK", afterPay.paymentMethod)
        assertNotNull(afterPay.paidAt)

        // 6. Bắn lặp lại cùng transactionId -> 200 OK (idempotent)
        val replayRes = client.post("/payments/webhook") {
            contentType(ContentType.Application.Json)
            header("X-Timestamp", nowEpoch.toString())
            header("X-Signature", validSig)
            setBody(validBody)
        }
        assertEquals(HttpStatusCode.OK, replayRes.status)

        // 7. Review Focus #5: Admin gọi /revert-manual-payment trên hóa đơn GATEWAY_WEBHOOK -> 409 Conflict, giữ nguyên PAID
        val revertGatewayRes = client.post("/admin/invoices/${inv102.id}/revert-manual-payment") {
            header(HttpHeaders.Authorization, "Bearer ${admin.accessToken}")
            contentType(ContentType.Application.Json)
            setBody("""{"reason":"Cố gắng hủy thanh toán từ cổng thanh toán"}""")
        }
        assertEquals(HttpStatusCode.Conflict, revertGatewayRes.status)

        val stillPaid = json.decodeFromString<List<InvoiceDto>>(
            client.get("/admin/invoices") { header(HttpHeaders.Authorization, "Bearer ${admin.accessToken}") }.bodyAsText()
        ).first { it.id == inv102.id }
        assertTrue(stillPaid.isPaid)
        assertEquals("GATEWAY_WEBHOOK", stillPaid.paymentMethod)

        // 8. Kiểm tra audit logs của webhook (bad signature, amount mismatch, confirm chỉ ghi đúng 1 lần dù replay)
        val logs = json.decodeFromString<List<AuditLogDto>>(
            client.get("/admin/audit-logs?limit=50") { header(HttpHeaders.Authorization, "Bearer ${admin.accessToken}") }.bodyAsText()
        )
        assertTrue(logs.any { it.action == "WEBHOOK_BAD_SIGNATURE" })
        assertTrue(logs.any { it.action == "WEBHOOK_AMOUNT_MISMATCH" && it.entityId == inv201.id })
        assertEquals(1, logs.count { it.action == "PAYMENT_WEBHOOK_CONFIRM" && it.entityId == inv102.id })
    }

    @Test
    fun `health endpoint is public and admin invoice routes return 404 for non-admin users`() = testApplication {
        TestDbSupport.configureApp(this)

        // GET /health không cần đăng nhập -> 200 {"status":"UP"}
        val healthRes = client.get("/health")
        assertEquals(HttpStatusCode.OK, healthRes.status)
        val healthMap = json.decodeFromString<Map<String, String>>(healthRes.bodyAsText())
        assertEquals("UP", healthMap["status"])

        // Chưa đăng nhập gọi /admin/invoices -> 401
        assertEquals(HttpStatusCode.Unauthorized, client.get("/admin/invoices").status)

        // User thường ('an') gọi mọi endpoint /admin/invoices* -> 404 Not Found
        val an = loginAndActivate("an", "123456", "AnSecure2026")
        assertEquals(
            HttpStatusCode.NotFound,
            client.get("/admin/invoices") { header(HttpHeaders.Authorization, "Bearer ${an.accessToken}") }.status
        )
        assertEquals(
            HttpStatusCode.NotFound,
            client.post("/admin/invoices/preview") {
                header(HttpHeaders.Authorization, "Bearer ${an.accessToken}")
                contentType(ContentType.Application.Json)
                setBody("""{"roomId":1,"newElectric":200,"newWater":40}""")
            }.status
        )
        assertEquals(
            HttpStatusCode.NotFound,
            client.post("/admin/invoices") {
                header(HttpHeaders.Authorization, "Bearer ${an.accessToken}")
                contentType(ContentType.Application.Json)
                setBody("""{"roomId":1,"monthYear":"12/2026","newElectric":200,"newWater":40}""")
            }.status
        )
        assertEquals(
            HttpStatusCode.NotFound,
            client.patch("/admin/invoices/1/readings") {
                header(HttpHeaders.Authorization, "Bearer ${an.accessToken}")
                contentType(ContentType.Application.Json)
                setBody("""{"newElectric":200,"newWater":40,"reason":"Người thuê cố sửa hóa đơn"}""")
            }.status
        )
        assertEquals(
            HttpStatusCode.NotFound,
            client.post("/admin/invoices/1/manual-payment") {
                header(HttpHeaders.Authorization, "Bearer ${an.accessToken}")
                contentType(ContentType.Application.Json)
                setBody("""{"reason":"Người thuê tự xác nhận thanh toán"}""")
            }.status
        )
        assertEquals(
            HttpStatusCode.NotFound,
            client.post("/admin/invoices/1/revert-manual-payment") {
                header(HttpHeaders.Authorization, "Bearer ${an.accessToken}")
                contentType(ContentType.Application.Json)
                setBody("""{"reason":"Người thuê tự hủy thanh toán"}""")
            }.status
        )
        assertEquals(
            HttpStatusCode.NotFound,
            client.delete("/admin/invoices/1") {
                header(HttpHeaders.Authorization, "Bearer ${an.accessToken}")
                contentType(ContentType.Application.Json)
                setBody("""{"reason":"Người thuê cố xóa hóa đơn"}""")
            }.status
        )

        // Admin kiểm tra thứ tự GET /admin/invoices: is_paid ASC, id DESC (chưa thu đứng trước đã thu)
        val admin = loginAndActivate("admin", "123456", "AdminSecure2026")
        val invoices = json.decodeFromString<List<InvoiceDto>>(
            client.get("/admin/invoices") { header(HttpHeaders.Authorization, "Bearer ${admin.accessToken}") }.bodyAsText()
        )
        assertEquals(3, invoices.size)
        assertFalse(invoices[0].isPaid)
        assertFalse(invoices[1].isPaid)
        assertTrue(invoices[0].id > invoices[1].id)
        assertTrue(invoices[2].isPaid)
    }
}
