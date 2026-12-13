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
    val isLandlord: Boolean get() = role == "LANDLORD"
    val isTenant: Boolean get() = role == "TENANT"
}

/**
 * [YC 1] Phân quyền 3 vai trò (ADMIN, LANDLORD, TENANT):
 * user_id lấy từ JWT `sub`, còn is_active / role / room_id / must_change_password luôn tra lại
 * từ DB ở MỖI request. Sai vai trò luôn trả 404 NotFound để ẩn cấu trúc API quản trị.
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

    fun requireAdmin(call: ApplicationCall): ActivePrincipal {
        val principal = requireActiveUser(call)
        if (!principal.isAdmin) throw NotFoundException()
        return principal
    }

    fun requireLandlord(call: ApplicationCall): ActivePrincipal {
        val principal = requireActiveUser(call)
        if (!principal.isLandlord) throw NotFoundException()
        return principal
    }

    fun requireTenant(call: ApplicationCall): ActivePrincipal {
        val principal = requireActiveUser(call)
        if (!principal.isTenant) throw NotFoundException()
        return principal
    }
}
