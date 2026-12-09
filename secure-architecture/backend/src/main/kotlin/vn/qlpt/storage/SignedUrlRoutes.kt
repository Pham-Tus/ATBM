package vn.qlpt.storage

import io.ktor.server.request.receive
import io.ktor.server.response.respond
import io.ktor.server.routing.Route
import io.ktor.server.routing.get
import io.ktor.server.routing.post
import kotlinx.serialization.Serializable
import software.amazon.awssdk.regions.Region
import software.amazon.awssdk.services.s3.model.GetObjectRequest
import software.amazon.awssdk.services.s3.model.PutObjectRequest
import software.amazon.awssdk.services.s3.model.ServerSideEncryption
import software.amazon.awssdk.services.s3.presigner.S3Presigner
import software.amazon.awssdk.services.s3.presigner.model.GetObjectPresignRequest
import software.amazon.awssdk.services.s3.presigner.model.PutObjectPresignRequest
import vn.qlpt.config.AppConfig
import vn.qlpt.config.Database
import vn.qlpt.routes.requirePathId
import vn.qlpt.security.Authz
import vn.qlpt.security.DomainConflictException
import vn.qlpt.security.NotFoundException
import vn.qlpt.security.requireDomain
import java.time.Duration
import java.util.UUID

@Serializable data class UploadUrlRequest(val contentType: String)
@Serializable data class SignedUrlResponse(val objectKey: String, val url: String, val expiresInSeconds: Long)

/**
 * [YC 2] Ảnh CCCD và ảnh công tơ KHÔNG BAO GIỜ có link public:
 *  - Bucket private (Block Public Access), mã hóa phía server SSE-KMS.
 *  - Client xin "upload URL" -> server kiểm tra quyền, TỰ SINH object key (client không chọn đường dẫn),
 *    trả Presigned PUT URL sống 5 phút, khóa content-type.
 *  - Muốn xem ảnh -> server kiểm tra quyền rồi trả Presigned GET URL sống 5 phút.
 *  - DB chỉ lưu object key, không lưu URL.
 *  - `S3Presigner` khởi tạo `by lazy` và route chỉ được gắn khi cấu hình `QLPT_S3_BUCKET`.
 */
object SignedUrlService {
    private val presigner: S3Presigner by lazy { S3Presigner.builder().region(Region.of(AppConfig.s3Region)).build() }
    private val TTL: Duration = Duration.ofMinutes(5)
    private val ALLOWED_TYPES = setOf("image/jpeg", "image/png", "image/webp")

    private fun requireBucket(): String =
        AppConfig.s3Bucket ?: throw DomainConflictException(code = "S3_NOT_CONFIGURED")

    fun uploadUrl(objectKey: String, contentType: String): SignedUrlResponse {
        requireDomain(contentType in ALLOWED_TYPES) { "Định dạng ảnh không hợp lệ" }
        val put = PutObjectRequest.builder()
            .bucket(requireBucket()).key(objectKey).contentType(contentType)
            .serverSideEncryption(ServerSideEncryption.AWS_KMS)
            .build()
        val signed = presigner.presignPutObject(PutObjectPresignRequest.builder().signatureDuration(TTL).putObjectRequest(put).build())
        return SignedUrlResponse(objectKey, signed.url().toString(), TTL.seconds)
    }

    fun downloadUrl(objectKey: String): SignedUrlResponse {
        val get = GetObjectRequest.builder().bucket(requireBucket()).key(objectKey).build()
        val signed = presigner.presignGetObject(GetObjectPresignRequest.builder().signatureDuration(TTL).getObjectRequest(get).build())
        return SignedUrlResponse(objectKey, signed.url().toString(), TTL.seconds)
    }
}

fun Route.storageRoutes() {
    // Admin xin Presigned PUT URL để tải ảnh công tơ cho phòng
    post("/admin/rooms/{roomId}/meter-photos/upload-url") {
        Authz.requireAdmin(call)
        val roomId = call.requirePathId("roomId")
        val exists = Database.tx { c ->
            c.prepareStatement("SELECT 1 FROM rooms WHERE id = ?").use { ps ->
                ps.setLong(1, roomId)
                ps.executeQuery().use { it.next() }
            }
        }
        if (!exists) throw NotFoundException()
        val req = call.receive<UploadUrlRequest>()
        call.respond(SignedUrlService.uploadUrl("meter/$roomId/${UUID.randomUUID()}", req.contentType))
    }

    // Admin xin Presigned PUT URL để tải ảnh CCCD cho khách thuê
    post("/admin/tenants/{tenantId}/id-card-photo/upload-url") {
        Authz.requireAdmin(call)
        val tenantId = call.requirePathId("tenantId")
        val exists = Database.tx { c ->
            c.prepareStatement("SELECT 1 FROM tenants WHERE id = ?").use { ps ->
                ps.setLong(1, tenantId)
                ps.executeQuery().use { it.next() }
            }
        }
        if (!exists) throw NotFoundException()
        val req = call.receive<UploadUrlRequest>()
        call.respond(SignedUrlService.uploadUrl("idcard/$tenantId/${UUID.randomUUID()}", req.contentType))
    }

    // Xem ảnh công tơ của hóa đơn: chỉ Admin hoặc khách thuê thuộc đúng phòng của hóa đơn (chống IDOR -> 404)
    get("/invoices/{id}/meter-photos") {
        val principal = Authz.requireActiveUser(call)
        val invoiceId = call.requirePathId()
        val keys = Database.tx { c ->
            c.prepareStatement("SELECT room_id, electric_photo_key, water_photo_key FROM invoices WHERE id = ?").use { ps ->
                ps.setLong(1, invoiceId)
                ps.executeQuery().use { rs ->
                    if (!rs.next()) throw NotFoundException()
                    val roomId = rs.getLong(1)
                    if (!principal.isAdmin && principal.roomId != roomId) throw NotFoundException()
                    listOfNotNull(rs.getString(2), rs.getString(3))
                }
            }
        }
        call.respond(keys.map { SignedUrlService.downloadUrl(it) })
    }
}
