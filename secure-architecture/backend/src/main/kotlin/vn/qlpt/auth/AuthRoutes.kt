package vn.qlpt.auth

import at.favre.lib.crypto.bcrypt.BCrypt
import io.ktor.http.HttpStatusCode
import io.ktor.server.application.ApplicationCall
import io.ktor.server.auth.jwt.JWTPrincipal
import io.ktor.server.auth.principal
import io.ktor.server.plugins.origin
import io.ktor.server.plugins.ratelimit.RateLimitName
import io.ktor.server.plugins.ratelimit.rateLimit
import io.ktor.server.request.receive
import io.ktor.server.response.respond
import io.ktor.server.routing.Route
import io.ktor.server.routing.get
import io.ktor.server.routing.post
import io.ktor.server.routing.route
import vn.qlpt.audit.AuditLogger
import vn.qlpt.config.AppConfig
import vn.qlpt.config.Database
import vn.qlpt.config.PhoneNormalizer
import vn.qlpt.model.AuthResponse
import vn.qlpt.model.ChangePasswordRequest
import vn.qlpt.model.ErrorResponse
import vn.qlpt.model.LoginRequest
import vn.qlpt.model.RefreshRequest
import vn.qlpt.model.RegisterRequest
import vn.qlpt.security.Authz
import vn.qlpt.security.DomainValidationException
import vn.qlpt.security.PasswordPolicy
import vn.qlpt.security.UserStore
import vn.qlpt.security.checkDomain
import vn.qlpt.security.requireDomain
import java.sql.Statement

private const val BCRYPT_COST = 12

/** Hash giả để thời gian xử lý giống nhau khi tài khoản không tồn tại (chống dò tài khoản qua thời gian phản hồi). */
private val DUMMY_HASH = BCrypt.withDefaults().hashToString(BCRYPT_COST, "dummy-password".toCharArray())

private val ACCESS_TTL_SECONDS = AppConfig.ACCESS_TOKEN_MINUTES * 60

private const val HEADER_CLIENT_PLATFORM = "X-Client-Platform"
private const val PLATFORM_ANDROID = "ANDROID"
private const val PLATFORM_WEB_ADMIN = "WEB_ADMIN"

private fun ApplicationCall.ip(): String = request.origin.remoteHost

private fun authResponse(user: UserStore.Row, refreshToken: String) = AuthResponse(
    accessToken = JwtService.issueAccessToken(user.id, user.role),
    refreshToken = refreshToken,
    expiresInSeconds = ACCESS_TTL_SECONDS,
    user = user.toDto()
)

internal fun sanitizeDisplayName(raw: String): String =
    raw.trim().replace(Regex("[\\p{Cntrl}]"), "")

/** API công khai (không cần Bearer token), giới hạn tốc độ theo IP: login, register, refresh, logout. */
fun Route.authRoutes() {
    rateLimit(RateLimitName("auth")) {
        route("/auth") {
            post("/login") {
                val req = call.receive<LoginRequest>()
                val identifier = req.identifier.trim()
                val phoneNorm = if (PhoneNormalizer.isPhoneLike(identifier)) PhoneNormalizer.normalize(identifier) else ""

                val user = Database.tx { c -> UserStore.findForLogin(c, identifier, phoneNorm) }
                val attemptKey = user?.let { LoginGuard.userKey(it.id) } ?: LoginGuard.unknownKey(identifier)

                val locked = LoginGuard.lockedSeconds(attemptKey)
                if (locked > 0) {
                    call.response.headers.append("Retry-After", locked.toString())
                    return@post call.respond(
                        HttpStatusCode.TooManyRequests,
                        ErrorResponse("ACCOUNT_TEMPORARILY_LOCKED", retryAfterSeconds = locked)
                    )
                }

                val passwordOk = BCrypt.verifyer().verify(req.password.toCharArray(), user?.passwordHash ?: DUMMY_HASH).verified
                if (user == null || !passwordOk) {
                    LoginGuard.onFailure(attemptKey)
                    return@post call.respond(HttpStatusCode.Unauthorized, ErrorResponse("INVALID_CREDENTIALS"))
                }
                if (!user.isActive) return@post call.respond(HttpStatusCode.Forbidden, ErrorResponse("ACCOUNT_DISABLED"))

                // Tách bề mặt đăng nhập giữa Website Admin và Ứng dụng di động
                val platform = call.request.headers[HEADER_CLIENT_PLATFORM]?.trim()?.uppercase()
                if (platform == PLATFORM_ANDROID && user.role == "ADMIN") {
                    return@post call.respond(
                        HttpStatusCode.Forbidden,
                        ErrorResponse("ADMIN_MUST_USE_WEB", "Tài khoản Quản trị viên chỉ đăng nhập trên Website Admin (/admin-web/)")
                    )
                }
                if (platform == PLATFORM_WEB_ADMIN && user.role != "ADMIN") {
                    return@post call.respond(
                        HttpStatusCode.Forbidden,
                        ErrorResponse("USE_MOBILE_APP", "Chủ trọ và Khách thuê vui lòng đăng nhập trên Ứng dụng di động")
                    )
                }

                LoginGuard.onSuccess(attemptKey)
                val refresh = Database.tx { c ->
                    AuditLogger.log(user.id, "LOGIN_SUCCESS", "user", user.id, ip = call.ip(), conn = c, actorUsername = user.username)
                    RefreshTokenService.issue(user.id, req.rememberMe, c)
                }
                call.respond(authResponse(user, refresh))
            }

            post("/register") {
                val req = call.receive<RegisterRequest>()
                val username = req.username.trim()
                val fullName = sanitizeDisplayName(req.fullName)
                val phoneNorm = PhoneNormalizer.normalize(req.phone)

                PasswordPolicy.validateUsername(username)?.let { throw DomainValidationException(message = it) }
                requireDomain(fullName.isNotBlank() && fullName.length <= 100 && !fullName.contains('<') && !fullName.contains('>')) {
                    "Vui lòng nhập họ và tên hợp lệ"
                }
                requireDomain(PhoneNormalizer.isPhoneLike(req.phone) && phoneNorm.length >= 9) {
                    "Vui lòng nhập số điện thoại hợp lệ"
                }
                PasswordPolicy.validate(req.password, username, phoneNorm)?.let { throw DomainValidationException(message = it) }

                val passwordHash = BCrypt.withDefaults().hashToString(BCRYPT_COST, req.password.toCharArray())
                val (user, refresh) = Database.tx { c ->
                    checkDomain(!UserStore.usernameExists(c, username)) { "Tên đăng nhập này đã tồn tại" }
                    checkDomain(!UserStore.phoneNormExists(c, phoneNorm)) { "Số điện thoại này đã được đăng ký" }
                    // Tự đăng ký LUÔN là TENANT, không có phòng, bỏ qua mọi trường role/roomId client gửi lên
                    val id = c.prepareStatement(
                        """INSERT INTO users(username, password_hash, full_name, phone, phone_norm, role, room_id, is_active, must_change_password)
                           VALUES (?, ?, ?, ?, ?, 'TENANT', NULL, TRUE, FALSE)""",
                        Statement.RETURN_GENERATED_KEYS
                    ).use {
                        it.setString(1, username)
                        it.setString(2, passwordHash)
                        it.setString(3, fullName)
                        it.setString(4, req.phone.trim())
                        it.setString(5, phoneNorm)
                        it.executeUpdate()
                        it.generatedKeys.use { keys -> keys.next(); keys.getLong(1) }
                    }
                    AuditLogger.log(id, "USER_SELF_REGISTER", "user", id, ip = call.ip(), conn = c, actorUsername = username)
                    UserStore.findById(c, id)!! to RefreshTokenService.issue(id, false, c)
                }
                call.respond(HttpStatusCode.Created, authResponse(user, refresh))
            }

            post("/refresh") {
                val req = call.receive<RefreshRequest>()
                val issued = RefreshTokenService.rotate(req.refreshToken)
                    ?: return@post call.respond(HttpStatusCode.Unauthorized, ErrorResponse("INVALID_REFRESH_TOKEN"))
                val user = Database.tx { c -> UserStore.findById(c, issued.userId) }
                    ?: return@post call.respond(HttpStatusCode.Unauthorized, ErrorResponse("INVALID_REFRESH_TOKEN"))
                call.respond(authResponse(user, issued.token))
            }

            post("/logout") {
                val req = call.receive<RefreshRequest>()
                RefreshTokenService.revokeFamilyOf(req.refreshToken)
                call.respond(HttpStatusCode.NoContent)
            }
        }
    }
}

/**
 * Hai API yêu cầu Bearer token (mount trong authenticate("access") ở Application.kt);
 * vẫn gọi được khi tài khoản đang bị buộc đổi mật khẩu.
 */
fun Route.authSessionRoutes() {
    route("/auth") {
        get("/me") {
            val principal = Authz.requireActiveUser(call, allowMustChangePassword = true)
            call.respond(Database.tx { c -> UserStore.findById(c, principal.id)!!.toDto() })
        }

        post("/change-password") {
            val principal = Authz.requireActiveUser(call, allowMustChangePassword = true)
            val req = call.receive<ChangePasswordRequest>()
            val attemptKey = LoginGuard.userKey(principal.id)

            val locked = LoginGuard.lockedSeconds(attemptKey)
            if (locked > 0) {
                call.response.headers.append("Retry-After", locked.toString())
                return@post call.respond(
                    HttpStatusCode.TooManyRequests,
                    ErrorResponse("ACCOUNT_TEMPORARILY_LOCKED", retryAfterSeconds = locked)
                )
            }
            val current = Database.tx { c -> UserStore.findById(c, principal.id) }!!
            if (!BCrypt.verifyer().verify(req.oldPassword.toCharArray(), current.passwordHash).verified) {
                LoginGuard.onFailure(attemptKey)
                return@post call.respond(HttpStatusCode.BadRequest, ErrorResponse("INVALID_OLD_PASSWORD", "Mật khẩu hiện tại không đúng"))
            }
            requireDomain(req.newPassword != req.oldPassword) { "Mật khẩu mới phải khác mật khẩu hiện tại" }
            PasswordPolicy.validate(req.newPassword, current.username, current.phoneNorm)
                ?.let { throw DomainValidationException(message = it) }

            val newHash = BCrypt.withDefaults().hashToString(BCRYPT_COST, req.newPassword.toCharArray())
            val updated = Database.tx { c ->
                c.prepareStatement("UPDATE users SET password_hash = ?, must_change_password = FALSE WHERE id = ?").use {
                    it.setString(1, newHash)
                    it.setLong(2, principal.id)
                    it.executeUpdate()
                }
                RefreshTokenService.revokeAllForUserExcept(principal.id, req.refreshToken, c)
                AuditLogger.log(principal.id, "USER_CHANGE_PASSWORD", "user", principal.id, ip = call.ip(), conn = c, actorUsername = current.username)
                UserStore.findById(c, principal.id)!!.toDto()
            }
            LoginGuard.onSuccess(attemptKey)
            call.respond(updated)
        }
    }
}

fun ApplicationCall.currentUserId(): Long = principal<JWTPrincipal>()!!.payload.subject.toLong()
fun ApplicationCall.currentRole(): String = principal<JWTPrincipal>()!!.payload.getClaim("role").asString()
