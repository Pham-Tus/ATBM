package vn.qlpt.security

import io.ktor.server.application.ApplicationCall
import io.ktor.server.auth.jwt.JWTPrincipal
import io.ktor.server.auth.principal
import vn.qlpt.config.Database

class ForbiddenException(message: String = "FORBIDDEN") : RuntimeException(message)
class NotFoundException(message: String = "NOT_FOUND") : RuntimeException(message)

/** Tài khoản bị khóa (hoặc bị vô hiệu hóa) -> 403 ACCOUNT_DISABLED. */
class AccountDisabledException(message: String = "Tài khoản đã bị khóa") : RuntimeException(message)

/** Tài khoản còn dùng mật khẩu mặc định -> 403 PASSWORD_CHANGE_REQUIRED cho mọi API nghiệp vụ. */
class PasswordChangeRequiredException(message: String = "Bạn phải đổi mật khẩu trước khi tiếp tục") : RuntimeException(message)

/** JWT hợp lệ nhưng tài khoản không còn tồn tại -> 401. */
class SessionInvalidException(message: String = "TOKEN_INVALID_OR_EXPIRED") : RuntimeException(message)

/** Danh tính đã được đối chiếu lại với DB ở request hiện tại (không tin claim trong JWT). */
data class ActivePrincipal(
    val id: Long,
    val username: String,
    val role: String,
    val roomId: Long?,
    val phoneNorm: String,
    val mustChangePassword: Boolean
) {
    val isAdmin: Boolean get() = role == "ADMIN"
}

/**
 * [YC 1] Phân quyền: user_id lấy từ JWT `sub`, còn is_active / role / must_change_password luôn tra lại
 * từ DB ở MỖI request, nên khóa tài khoản hoặc hạ quyền có hiệu lực tức thì dù JWT 15 phút chưa hết hạn.
 */
object Authz {

    fun requireActiveUser(call: ApplicationCall, allowMustChangePassword: Boolean = false): ActivePrincipal {
        val subject = call.principal<JWTPrincipal>()?.payload?.subject?.toLongOrNull()
            ?: throw SessionInvalidException()
        val row = Database.tx { c -> UserStore.findById(c, subject) } ?: throw SessionInvalidException()
        if (!row.isActive) throw AccountDisabledException()
        if (!allowMustChangePassword && row.mustChangePassword) throw PasswordChangeRequiredException()
        return ActivePrincipal(row.id, row.username, row.role, row.roomId, row.phoneNorm, row.mustChangePassword)
    }

    /** Trả 404 (không phải 403) cho người không phải Admin để không lộ cấu trúc API quản trị. */
    fun requireAdmin(call: ApplicationCall): ActivePrincipal {
        val principal = requireActiveUser(call)
        if (!principal.isAdmin) throw NotFoundException()
        return principal
    }

    // ---- LEGACY (mô hình LANDLORD/TENANT cũ; bảng buildings/contracts không còn trong schema).
    // ---- Chỉ giữ để InvoiceRoutes/SignedUrlRoutes biên dịch; Task 4 chuyển sang requireAdmin và xóa khối này.
    enum class Access { OWNER, TENANT }

    fun roomAccess(userId: Long, roomId: Long): Access = throw NotFoundException()

    fun requireRoomOwner(userId: Long, roomId: Long): Unit = throw NotFoundException()

    fun invoiceAccess(userId: Long, invoiceId: Long): Access = throw NotFoundException()

    fun requireInvoiceOwner(userId: Long, invoiceId: Long): Unit = throw NotFoundException()
}
