package vn.qlpt

import io.ktor.http.HttpStatusCode
import io.ktor.serialization.kotlinx.json.json
import io.ktor.server.application.Application
import io.ktor.server.application.createApplicationPlugin
import io.ktor.server.application.install
import io.ktor.server.auth.Authentication
import io.ktor.server.auth.authenticate
import io.ktor.server.auth.jwt.JWTPrincipal
import io.ktor.server.auth.jwt.jwt
import io.ktor.server.netty.EngineMain
import io.ktor.server.plugins.contentnegotiation.ContentNegotiation
import io.ktor.server.plugins.defaultheaders.DefaultHeaders
import io.ktor.server.plugins.forwardedheaders.XForwardedHeaders
import io.ktor.server.plugins.origin
import io.ktor.server.plugins.ratelimit.RateLimit
import io.ktor.server.plugins.ratelimit.RateLimitName
import io.ktor.server.plugins.statuspages.StatusPages
import io.ktor.server.request.uri
import io.ktor.server.response.respond
import io.ktor.server.routing.routing
import vn.qlpt.auth.ErrorResponse
import vn.qlpt.auth.JwtService
import vn.qlpt.auth.authRoutes
import vn.qlpt.invoice.invoiceRoutes
import vn.qlpt.payment.paymentWebhookRoutes
import vn.qlpt.security.ForbiddenException
import vn.qlpt.security.NotFoundException
import vn.qlpt.storage.storageRoutes
import kotlin.time.Duration.Companion.minutes

fun main(args: Array<String>) = EngineMain.main(args)

private val SENSITIVE_QUERY_KEYS = setOf("token", "access_token", "refresh_token", "password", "cccd", "id_card", "phone")

val RejectSensitiveQueryParams = createApplicationPlugin("RejectSensitiveQueryParams") {
    onCall { call ->
        if (call.request.queryParameters.names().any { it.lowercase() in SENSITIVE_QUERY_KEYS }) {
            throw IllegalArgumentException("SENSITIVE_DATA_IN_URL") // StatusPages trả 400
        }
    }
}

fun Application.module() {
    install(XForwardedHeaders)       // lấy IP thật của client phía sau Nginx (dùng cho rate limit, audit)
    install(DefaultHeaders) {
        header("Strict-Transport-Security", "max-age=31536000; includeSubDomains") // [YC 4] HSTS
        header("X-Content-Type-Options", "nosniff")
        header("Cache-Control", "no-store")
    }
    install(ContentNegotiation) { json() }

    // [YC 4] Không chấp nhận dữ liệu nhạy cảm trên URL: từ chối request có query chứa token/cccd/phone/password
    install(RejectSensitiveQueryParams)

    // [YC 1] Rate limit theo IP cho nhóm /auth
    install(RateLimit) {
        register(RateLimitName("auth")) {
            rateLimiter(limit = 10, refillPeriod = 1.minutes)
            requestKey { call -> call.request.origin.remoteHost }
        }
    }

    install(Authentication) {
        jwt("access") {
            verifier(JwtService.verifier)
            validate { cred -> if (cred.payload.subject != null) JWTPrincipal(cred.payload) else null }
            challenge { _, _ -> call.respond(HttpStatusCode.Unauthorized, ErrorResponse("TOKEN_INVALID_OR_EXPIRED")) }
        }
    }

    install(StatusPages) {
        exception<NotFoundException> { call, _ -> call.respond(HttpStatusCode.NotFound, ErrorResponse("NOT_FOUND")) }
        exception<ForbiddenException> { call, _ -> call.respond(HttpStatusCode.NotFound, ErrorResponse("NOT_FOUND")) }
        exception<IllegalArgumentException> { call, e -> call.respond(HttpStatusCode.BadRequest, ErrorResponse(e.message ?: "BAD_REQUEST")) }
        exception<IllegalStateException> { call, e -> call.respond(HttpStatusCode.Conflict, ErrorResponse(e.message ?: "CONFLICT")) }
        // Không trả stack trace / thông điệp nội bộ ra ngoài
        exception<Throwable> { call, e ->
            call.application.environment.log.error("Unhandled error at ${call.request.uri}", e)
            call.respond(HttpStatusCode.InternalServerError, ErrorResponse("INTERNAL_ERROR"))
        }
    }

    routing {
        authRoutes()               // /auth/login, /auth/refresh, /auth/logout (có rate limit)
        paymentWebhookRoutes()     // /payments/webhook (xác thực bằng chữ ký HMAC, không dùng JWT)
        authenticate("access") {   // mọi API nghiệp vụ bắt buộc Bearer token trong header Authorization
            invoiceRoutes()
            storageRoutes()
        }
    }
}
