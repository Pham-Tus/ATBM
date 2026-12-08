package vn.qlpt.auth

import at.favre.lib.crypto.bcrypt.BCrypt
import io.ktor.http.HttpStatusCode
import io.ktor.server.application.ApplicationCall
import io.ktor.server.auth.jwt.JWTPrincipal
import io.ktor.server.auth.principal
import io.ktor.server.plugins.ratelimit.RateLimitName
import io.ktor.server.plugins.ratelimit.rateLimit
import io.ktor.server.request.receive
import io.ktor.server.response.respond
import io.ktor.server.routing.Route
import io.ktor.server.routing.post
import io.ktor.server.routing.route
import kotlinx.serialization.Serializable
import vn.qlpt.audit.AuditLogger
import vn.qlpt.config.Database

@Serializable data class LoginRequest(val username: String, val password: String)        // nằm trong BODY, không ở URL
@Serializable data class RefreshRequest(val refreshToken: String)
@Serializable data class TokenResponse(val accessToken: String, val refreshToken: String, val expiresInSeconds: Long, val role: String)
@Serializable data class ErrorResponse(val error: String, val retryAfterSeconds: Long? = null)

/** Hash giả để thời gian xử lý giống nhau khi username không tồn tại (chống dò tài khoản). */
private val DUMMY_HASH = BCrypt.withDefaults().hashToString(12, "dummy-password".toCharArray())

fun Route.authRoutes() {
    rateLimit(RateLimitName("auth")) {
        route("/auth") {
            post("/login") {
                val req = call.receive<LoginRequest>()
                val username = req.username.trim().lowercase()

                val locked = LoginGuard.lockedSeconds(username)
                if (locked > 0) {
                    call.response.headers.append("Retry-After", locked.toString())
                    return@post call.respond(HttpStatusCode.TooManyRequests, ErrorResponse("ACCOUNT_TEMPORARILY_LOCKED", locked))
                }

                val user = Database.tx { c ->
                    c.prepareStatement("SELECT id, password_hash, role, is_active FROM users WHERE lower(username) = ?").use { ps ->
                        ps.setString(1, username)
                        ps.executeQuery().use { rs -> if (rs.next()) Triple(rs.getLong(1), rs.getString(2), rs.getString(3) to rs.getBoolean(4)) else null }
                    }
                }
                val ok = BCrypt.verifyer().verify(req.password.toCharArray(), user?.second ?: DUMMY_HASH).verified && user != null
                if (!ok || user == null) {
                    LoginGuard.onFailure(username)
                    return@post call.respond(HttpStatusCode.Unauthorized, ErrorResponse("INVALID_CREDENTIALS")) // thông báo chung
                }
                val (role, active) = user.third
                if (!active) return@post call.respond(HttpStatusCode.Forbidden, ErrorResponse("ACCOUNT_DISABLED"))

                LoginGuard.onSuccess(username)
                AuditLogger.log(actorId = user.first, action = "LOGIN_SUCCESS", entity = "user", entityId = user.first)
                call.respond(
                    TokenResponse(
                        accessToken = JwtService.issueAccessToken(user.first, role),
                        refreshToken = RefreshTokenService.issue(user.first),
                        expiresInSeconds = 15 * 60,
                        role = role
                    )
                )
            }

            post("/refresh") {
                val req = call.receive<RefreshRequest>()
                val issued = RefreshTokenService.rotate(req.refreshToken)
                    ?: return@post call.respond(HttpStatusCode.Unauthorized, ErrorResponse("INVALID_REFRESH_TOKEN"))
                call.respond(TokenResponse(JwtService.issueAccessToken(issued.userId, issued.role), issued.token, 15 * 60, issued.role))
            }

            post("/logout") {
                val req = call.receive<RefreshRequest>()
                RefreshTokenService.revokeFamilyOf(req.refreshToken)
                call.respond(HttpStatusCode.NoContent)
            }
        }
    }
}

/** user_id LUÔN lấy từ JWT đã xác thực (claim `sub`), không bao giờ lấy từ tham số client gửi lên. */
fun ApplicationCall.currentUserId(): Long = principal<JWTPrincipal>()!!.payload.subject.toLong()
fun ApplicationCall.currentRole(): String = principal<JWTPrincipal>()!!.payload.getClaim("role").asString()
