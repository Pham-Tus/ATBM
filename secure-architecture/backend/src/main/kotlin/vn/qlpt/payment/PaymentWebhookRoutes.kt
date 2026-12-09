package vn.qlpt.payment

import io.ktor.http.HttpStatusCode
import io.ktor.server.request.receiveText
import io.ktor.server.response.respond
import io.ktor.server.routing.Route
import io.ktor.server.routing.post
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import vn.qlpt.audit.AuditLogger
import vn.qlpt.config.AppConfig
import vn.qlpt.config.Database
import vn.qlpt.invoice.findStoredInvoice
import vn.qlpt.invoice.loadStoredInvoice
import vn.qlpt.invoice.toAuditJson
import vn.qlpt.model.ErrorResponse
import vn.qlpt.routes.clientIp
import vn.qlpt.security.NotFoundException
import java.security.MessageDigest
import java.sql.Timestamp
import java.time.Instant
import javax.crypto.Mac
import javax.crypto.spec.SecretKeySpec
import kotlin.math.abs

private val webhookJson = Json { ignoreUnknownKeys = true }

/** Payload chuẩn cho cổng thanh toán (VNPay/MoMo/PayOS hoặc script mô phỏng). */
@Serializable
data class PaymentWebhook(
    val transactionId: String,   // mã giao dịch phía cổng – dùng làm khóa idempotency
    val orderCode: String,       // "INV-<invoiceId>" do backend quy ước
    val amount: Long,
    val status: String,          // "SUCCESS" | "FAILED"
    val paidAt: Long             // epoch seconds
)

/**
 * [YC 3] Cách DUY NHẤT để hóa đơn chuyển "Đã thanh toán" khi thanh toán online (`GATEWAY_WEBHOOK`).
 *
 * Kiểm tra theo thứ tự:
 *  1. Timestamp ở header `X-Timestamp` lệch ≤ 5 phút (±300s) -> chống replay.
 *  2. Chữ ký HMAC-SHA256(secret, "<timestamp>.<rawBody>") ở header `X-Signature`, so sánh constant-time.
 *  3. Idempotency: `transaction_id` là PRIMARY KEY trong `payment_transactions` -> gửi lại vẫn 200 OK.
 *  4. Khớp chính xác `totalAmount` do Server tính -> lệch số tiền giữ nguyên chưa thanh toán và ghi audit.
 *  5. Cập nhật `is_paid = TRUE`, `payment_method = 'GATEWAY_WEBHOOK'` + ghi audit trong cùng transaction.
 */
fun Route.paymentWebhookRoutes() {
    post("/payments/webhook") {
        val rawBody = call.receiveText()
        val signature = call.request.headers["X-Signature"].orEmpty().trim()
        val timestamp = call.request.headers["X-Timestamp"]?.trim()?.toLongOrNull()

        if (timestamp == null || abs(Instant.now().epochSecond - timestamp) > 300) {
            AuditLogger.log(
                actorId = null,
                action = "WEBHOOK_BAD_SIGNATURE",
                entity = "payment",
                entityId = null,
                reason = "stale or missing timestamp",
                ip = call.clientIp(),
                actorUsername = "SYSTEM"
            )
            return@post call.respond(
                HttpStatusCode.Unauthorized,
                ErrorResponse("WEBHOOK_TIMESTAMP_INVALID", "Timestamp không hợp lệ hoặc đã quá hạn")
            )
        }

        val mac = Mac.getInstance("HmacSHA256").apply {
            init(SecretKeySpec(AppConfig.paymentWebhookSecret, "HmacSHA256"))
        }
        val expected = mac.doFinal("$timestamp.$rawBody".toByteArray(Charsets.UTF_8))
            .joinToString("") { "%02x".format(it) }
        if (!MessageDigest.isEqual(
                expected.toByteArray(Charsets.UTF_8),
                signature.lowercase().toByteArray(Charsets.UTF_8)
            )
        ) {
            AuditLogger.log(
                actorId = null,
                action = "WEBHOOK_BAD_SIGNATURE",
                entity = "payment",
                entityId = null,
                reason = "invalid HMAC",
                ip = call.clientIp(),
                actorUsername = "SYSTEM"
            )
            return@post call.respond(
                HttpStatusCode.Unauthorized,
                ErrorResponse("WEBHOOK_BAD_SIGNATURE", "Chữ ký webhook không hợp lệ")
            )
        }

        val event = try {
            webhookJson.decodeFromString(PaymentWebhook.serializer(), rawBody)
        } catch (_: Exception) {
            return@post call.respond(
                HttpStatusCode.BadRequest,
                ErrorResponse("INVALID_PAYLOAD", "Payload webhook không hợp lệ")
            )
        }

        val txnId = event.transactionId.trim()
        if (txnId.isEmpty()) {
            return@post call.respond(
                HttpStatusCode.BadRequest,
                ErrorResponse("INVALID_PAYLOAD", "Thiếu mã giao dịch")
            )
        }
        if (event.paidAt !in 1L..4_102_444_800L) {
            return@post call.respond(
                HttpStatusCode.BadRequest,
                ErrorResponse("INVALID_PAYLOAD", "Thời gian thanh toán không hợp lệ")
            )
        }

        val invoiceId = if (event.orderCode.startsWith("INV-")) {
            event.orderCode.removePrefix("INV-").toLongOrNull()?.takeIf { it > 0 }
        } else {
            null
        } ?: return@post call.respond(
            HttpStatusCode.BadRequest,
            ErrorResponse("UNKNOWN_ORDER", "Mã đơn hàng không hợp lệ")
        )

        Database.tx { c ->
            // Kiểm tra idempotency trước để replay cùng transaction_id luôn trả 200 nhanh gọn
            val alreadyProcessed = c.prepareStatement(
                "SELECT 1 FROM payment_transactions WHERE transaction_id = ?"
            ).use { ps ->
                ps.setString(1, txnId)
                ps.executeQuery().use { it.next() }
            }
            if (alreadyProcessed) return@tx

            // Xác minh hóa đơn tồn tại và khóa hàng FOR UPDATE trước khi chèn payment_transactions (FK invoices.id)
            val before = findStoredInvoice(c, invoiceId, forUpdate = true) ?: throw NotFoundException()

            val inserted = c.prepareStatement(
                """
                INSERT INTO payment_transactions(transaction_id, invoice_id, amount, status, raw_payload)
                VALUES (?, ?, ?, ?, ?)
                ON CONFLICT DO NOTHING
                """.trimIndent()
            ).use { ps ->
                ps.setString(1, txnId)
                ps.setLong(2, invoiceId)
                ps.setLong(3, event.amount)
                ps.setString(4, event.status)
                ps.setString(5, rawBody)
                ps.executeUpdate()
            }
            if (inserted == 0 || event.status != "SUCCESS") return@tx
            if (before.dto.isPaid) return@tx

            if (before.dto.totalAmount != event.amount) {
                AuditLogger.log(
                    actorId = null,
                    action = "WEBHOOK_AMOUNT_MISMATCH",
                    entity = "invoice",
                    entityId = invoiceId,
                    reason = "expected=${before.dto.totalAmount} got=${event.amount} txn=$txnId",
                    ip = call.clientIp(),
                    conn = c,
                    actorUsername = "SYSTEM"
                )
                return@tx
            }

            c.prepareStatement(
                """
                UPDATE invoices
                SET is_paid = TRUE,
                    payment_method = 'GATEWAY_WEBHOOK',
                    paid_at = ?,
                    payment_txn_id = ?,
                    updated_at = now()
                WHERE id = ? AND is_paid = FALSE
                """.trimIndent()
            ).use { ps ->
                ps.setTimestamp(1, Timestamp.from(Instant.ofEpochSecond(event.paidAt)))
                ps.setString(2, txnId)
                ps.setLong(3, invoiceId)
                ps.executeUpdate()
            }

            val after = loadStoredInvoice(c, invoiceId).dto
            AuditLogger.log(
                actorId = null,
                action = "PAYMENT_WEBHOOK_CONFIRM",
                entity = "invoice",
                entityId = invoiceId,
                oldValue = before.dto.toAuditJson(),
                newValue = after.toAuditJson(),
                reason = "txn=$txnId",
                ip = call.clientIp(),
                conn = c,
                actorUsername = "SYSTEM"
            )
        }
        call.respond(HttpStatusCode.OK, mapOf("status" to "ok"))
    }
}
