package vn.qlpt.payment

import io.ktor.http.HttpStatusCode
import io.ktor.server.plugins.origin
import io.ktor.server.request.receiveText
import io.ktor.server.response.respond
import io.ktor.server.routing.Route
import io.ktor.server.routing.post
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import vn.qlpt.audit.AuditLogger
import vn.qlpt.config.AppConfig
import vn.qlpt.config.Database
import vn.qlpt.invoice.loadInvoice
import vn.qlpt.invoice.toJson
import java.security.MessageDigest
import java.time.Instant
import javax.crypto.Mac
import javax.crypto.spec.SecretKeySpec
import kotlin.math.abs

/** Payload mẫu theo kiểu cổng thanh toán VN (VNPay/MoMo/PayOS...). Tên trường điều chỉnh theo tài liệu cổng thật. */
@Serializable
data class PaymentWebhook(
    val transactionId: String,   // mã giao dịch phía cổng – dùng làm khóa idempotency
    val orderCode: String,       // "INV-<invoiceId>" do backend tạo khi khởi tạo thanh toán
    val amount: Long,
    val status: String,          // "SUCCESS" | "FAILED"
    val paidAt: Long             // epoch seconds
)

/**
 * [YC 3] Cách DUY NHẤT để hóa đơn chuyển "Đã thanh toán" khi thanh toán online.
 *
 * Kiểm tra theo thứ tự:
 *  1. Chữ ký HMAC-SHA256(secret, "<timestamp>.<rawBody>") ở header X-Signature, so sánh constant-time.
 *  2. Timestamp lệch ≤ 5 phút -> chống replay.
 *  3. Idempotency: transaction_id UNIQUE trong bảng payment_transactions -> webhook gửi lại không bị cộng 2 lần.
 *  4. Số tiền phải KHỚP total của hóa đơn (do server tính) -> chống sửa amount.
 *  5. Cập nhật trạng thái + ghi audit log trong cùng transaction.
 * Endpoint này KHÔNG dùng JWT người dùng; nên giới hạn thêm theo IP whitelist của cổng ở Nginx.
 */
fun Route.paymentWebhookRoutes() {
    post("/payments/webhook") {
        val rawBody = call.receiveText()
        val signature = call.request.headers["X-Signature"].orEmpty()
        val timestamp = call.request.headers["X-Timestamp"]?.toLongOrNull()

        if (timestamp == null || abs(Instant.now().epochSecond - timestamp) > 300) {
            return@post call.respond(HttpStatusCode.Unauthorized, "stale")
        }
        val mac = Mac.getInstance("HmacSHA256").apply { init(SecretKeySpec(AppConfig.paymentWebhookSecret, "HmacSHA256")) }
        val expected = mac.doFinal("$timestamp.$rawBody".toByteArray()).joinToString("") { "%02x".format(it) }
        if (!MessageDigest.isEqual(expected.toByteArray(), signature.lowercase().toByteArray())) {
            AuditLogger.log(null, "WEBHOOK_BAD_SIGNATURE", "payment", null, reason = "invalid HMAC", ip = call.request.origin.remoteHost)
            return@post call.respond(HttpStatusCode.Unauthorized, "bad signature")
        }

        val event = Json { ignoreUnknownKeys = true }.decodeFromString(PaymentWebhook.serializer(), rawBody)
        val invoiceId = event.orderCode.removePrefix("INV-").toLongOrNull()
            ?: return@post call.respond(HttpStatusCode.BadRequest, "unknown order")

        Database.tx { c ->
            // Idempotency: chèn trước, trùng transaction_id thì bỏ qua
            val inserted = c.prepareStatement(
                """INSERT INTO payment_transactions(transaction_id, invoice_id, amount, status, raw_payload)
                   VALUES (?, ?, ?, ?, ?::jsonb) ON CONFLICT (transaction_id) DO NOTHING"""
            ).use { ps ->
                ps.setString(1, event.transactionId); ps.setLong(2, invoiceId); ps.setLong(3, event.amount)
                ps.setString(4, event.status); ps.setString(5, rawBody); ps.executeUpdate()
            }
            if (inserted == 0 || event.status != "SUCCESS") return@tx

            val before = loadInvoice(c, invoiceId, forUpdate = true)
            if (before.status == "PAID") return@tx
            if (before.total != event.amount) {
                AuditLogger.log(null, "WEBHOOK_AMOUNT_MISMATCH", "invoice", invoiceId,
                    reason = "expected=${before.total} got=${event.amount}", conn = c)
                return@tx
            }
            c.prepareStatement(
                "UPDATE invoices SET status='PAID', payment_method='GATEWAY_WEBHOOK', paid_at=to_timestamp(?), payment_txn_id=? WHERE id=? AND status='UNPAID'"
            ).use { ps -> ps.setLong(1, event.paidAt); ps.setString(2, event.transactionId); ps.setLong(3, invoiceId); ps.executeUpdate() }
            AuditLogger.log(null, "PAYMENT_WEBHOOK_CONFIRM", "invoice", invoiceId,
                before.toJson(), loadInvoice(c, invoiceId).toJson(), "txn=${event.transactionId}", call.request.origin.remoteHost, c)
        }
        call.respond(HttpStatusCode.OK, "ok") // luôn 200 sau khi đã xác thực chữ ký để cổng không gửi lại vô hạn
    }
}
