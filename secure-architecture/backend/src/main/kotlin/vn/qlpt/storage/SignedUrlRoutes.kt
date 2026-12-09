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
import vn.qlpt.auth.currentUserId
import vn.qlpt.config.AppConfig
import vn.qlpt.config.Database
import vn.qlpt.security.Authz
import vn.qlpt.security.NotFoundException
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
 */
object SignedUrlService {
    private val presigner: S3Presigner by lazy { S3Presigner.builder().region(Region.of(AppConfig.s3Region)).build() }
    private val TTL: Duration = Duration.ofMinutes(5)
    private val ALLOWED_TYPES = setOf("image/jpeg", "image/png", "image/webp")

    private fun requireBucket(): String =
        AppConfig.s3Bucket ?: throw IllegalStateException("S3_NOT_CONFIGURED")

    fun uploadUrl(objectKey: String, contentType: String): SignedUrlResponse {
        require(contentType in ALLOWED_TYPES) { "Định dạng ảnh không hợp lệ" }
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
    // Chủ trọ xin URL để tải ảnh công tơ của phòng mình
    post("/rooms/{roomId}/meter-photos/upload-url") {
        val uid = call.currentUserId()
        val roomId = call.parameters["roomId"]?.toLongOrNull() ?: throw NotFoundException()
        Authz.requireRoomOwner(uid, roomId)
        val req = call.receive<UploadUrlRequest>()
        call.respond(SignedUrlService.uploadUrl("meter/$roomId/${UUID.randomUUID()}", req.contentType))
    }

    // Chủ trọ tải ảnh CCCD của khách thuê thuộc phòng mình (prefix riêng, quyền IAM riêng)
    post("/contracts/{contractId}/id-card-photo/upload-url") {
        val uid = call.currentUserId()
        val contractId = call.parameters["contractId"]?.toLongOrNull() ?: throw NotFoundException()
        val roomId = Database.tx { c ->
            c.prepareStatement("SELECT room_id FROM contracts WHERE id = ?").use { ps ->
                ps.setLong(1, contractId); ps.executeQuery().use { rs -> if (rs.next()) rs.getLong(1) else throw NotFoundException() }
            }
        }
        Authz.requireRoomOwner(uid, roomId)
        val req = call.receive<UploadUrlRequest>()
        call.respond(SignedUrlService.uploadUrl("idcard/$contractId/${UUID.randomUUID()}", req.contentType))
    }

    // Xem ảnh công tơ của hóa đơn: chủ trọ hoặc người thuê của phòng đó
    get("/invoices/{id}/meter-photos") {
        val uid = call.currentUserId()
        val id = call.parameters["id"]?.toLongOrNull() ?: throw NotFoundException()
        Authz.invoiceAccess(uid, id)
        val keys = Database.tx { c ->
            c.prepareStatement("SELECT electric_photo_key, water_photo_key FROM invoices WHERE id = ?").use { ps ->
                ps.setLong(1, id); ps.executeQuery().use { rs -> rs.next(); listOfNotNull(rs.getString(1), rs.getString(2)) }
            }
        }
        call.respond(keys.map { SignedUrlService.downloadUrl(it) })
    }
}
