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
import io.ktor.server.plugins.BadRequestException
import io.ktor.server.plugins.contentnegotiation.ContentNegotiation
import io.ktor.server.plugins.defaultheaders.DefaultHeaders
import io.ktor.server.plugins.forwardedheaders.XForwardedHeaders
import io.ktor.server.plugins.origin
import io.ktor.server.plugins.ratelimit.RateLimit
import io.ktor.server.plugins.ratelimit.RateLimitName
import io.ktor.server.plugins.statuspages.StatusPages
import io.ktor.server.request.uri
import io.ktor.server.response.respond
import io.ktor.server.routing.get
import io.ktor.server.routing.routing
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.serialization.json.Json
import vn.qlpt.auth.JwtService
import vn.qlpt.auth.authRoutes
import vn.qlpt.auth.authSessionRoutes
import vn.qlpt.config.AppConfig
import vn.qlpt.config.DatabaseSeeder
import vn.qlpt.invoice.MonthlyInvoiceGenerator
import vn.qlpt.invoice.invoiceRoutes
import vn.qlpt.model.ErrorResponse
import vn.qlpt.payment.paymentWebhookRoutes
import vn.qlpt.routes.adminSystemRoutes
import vn.qlpt.routes.chatRoutes
import vn.qlpt.routes.landlordHouseRoutes
import vn.qlpt.routes.landlordRoomRoutes
import vn.qlpt.routes.landlordTenantRoutes
import vn.qlpt.routes.portalRoutes
import vn.qlpt.routes.qrInviteAndJoinRoutes
import vn.qlpt.security.AccountDisabledException
import vn.qlpt.security.DomainConflictException
import vn.qlpt.security.DomainValidationException
import vn.qlpt.security.ForbiddenException
import vn.qlpt.security.NotFoundException
import vn.qlpt.security.PasswordChangeRequiredException
import vn.qlpt.security.SessionInvalidException
import vn.qlpt.storage.storageRoutes
import kotlin.time.Duration.Companion.minutes

fun main(args: Array<String>) = EngineMain.main(args)

private val SENSITIVE_QUERY_KEYS = setOf("token", "access_token", "refresh_token", "password", "cccd", "id_card", "phone")

val RejectSensitiveQueryParams = createApplicationPlugin("RejectSensitiveQueryParams") {
    onCall { call ->
        if (call.request.queryParameters.names().any { it.lowercase() in SENSITIVE_QUERY_KEYS }) {
            throw DomainValidationException(code = "SENSITIVE_DATA_IN_URL") // StatusPages trả 400
        }
    }
}

@JvmOverloads
fun Application.module(seedDatabase: Boolean = true) {
    AppConfig.validateRequired()          // fail-fast: thiếu secret thì không khởi động
    if (seedDatabase) {
        DatabaseSeeder.initAndSeed()      // tạo bảng / trigger và nạp dữ liệu mẫu (idempotent)
    }

    // Chạy lịch tự động sinh hóa đơn nháp hàng tháng khi vận hành trên PostgreSQL thực tế
    if (AppConfig.dbUrl.startsWith("jdbc:postgresql", ignoreCase = true)) {
        launch {
            while (isActive) {
                runCatching { MonthlyInvoiceGenerator.runScheduledCheck() }
                    .onFailure { e -> environment.log.warn("Auto monthly invoice check failed", e) }
                delay(60.minutes)
            }
        }
    }

    install(XForwardedHeaders)       // lấy IP thật của client phía sau Nginx (dùng cho rate limit, audit)
    install(DefaultHeaders) {
        header("Strict-Transport-Security", "max-age=31536000; includeSubDomains") // [YC 4] HSTS
        header("X-Content-Type-Options", "nosniff")
        header("Cache-Control", "no-store")
    }
    // DTO không có trường role/roomId/isPaid..., nên bỏ qua khóa lạ nghĩa là client không thể ép giá trị đó
    install(ContentNegotiation) { json(Json { ignoreUnknownKeys = true }) }

    // [YC 4] Không chấp nhận dữ liệu nhạy cảm trên URL: từ chối request có query chứa token/cccd/phone/password
    install(RejectSensitiveQueryParams)

    // [YC 1] Rate limit theo IP cho nhóm /auth và nhóm quét mã QR /me/join-requests
    install(RateLimit) {
        register(RateLimitName("auth")) {
            rateLimiter(limit = 10, refillPeriod = 1.minutes)
            requestKey { call -> call.request.origin.remoteHost }
        }
        register(RateLimitName("qr-join")) {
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
        exception<SessionInvalidException> { call, _ -> call.respond(HttpStatusCode.Unauthorized, ErrorResponse("TOKEN_INVALID_OR_EXPIRED")) }
        exception<AccountDisabledException> { call, e -> call.respond(HttpStatusCode.Forbidden, ErrorResponse("ACCOUNT_DISABLED", e.message)) }
        exception<PasswordChangeRequiredException> { call, e ->
            call.respond(HttpStatusCode.Forbidden, ErrorResponse("PASSWORD_CHANGE_REQUIRED", e.message))
        }
        exception<DomainValidationException> { call, e ->
            call.respond(HttpStatusCode.BadRequest, ErrorResponse(e.code, e.message.takeUnless { it == e.code }))
        }
        exception<DomainConflictException> { call, e ->
            call.respond(HttpStatusCode.Conflict, ErrorResponse(e.code, e.message.takeUnless { it == e.code }))
        }
        exception<BadRequestException> { call, _ ->
            call.respond(HttpStatusCode.BadRequest, ErrorResponse("BAD_REQUEST", "Dữ liệu gửi lên không hợp lệ"))
        }
        // Không ánh xạ IllegalArgumentException / IllegalStateException thô; mọi ngoại lệ ngoài dự kiến trả 500 INTERNAL_ERROR
        exception<Throwable> { call, e ->
            call.application.environment.log.error("Unhandled error at ${call.request.uri}", e)
            call.respond(HttpStatusCode.InternalServerError, ErrorResponse("INTERNAL_ERROR"))
        }
    }

    routing {
        get("/health") {
            call.respond(HttpStatusCode.OK, mapOf("status" to "UP"))
        }
        authRoutes()               // /auth/login, /register, /refresh, /logout (có rate limit)
        paymentWebhookRoutes()     // /payments/webhook (xác thực chữ ký HMAC-SHA256, không dùng JWT)
        authenticate("access") {   // mọi API còn lại bắt buộc Bearer token trong header Authorization
            authSessionRoutes()    // /auth/me, /auth/change-password
            portalRoutes()         // /me/portal
            adminSystemRoutes()    // /admin/users, /admin/dashboard, /admin/audit-logs (CHỈ ADMIN)
            landlordHouseRoutes()  // /landlord/houses, /landlord/dashboard (CHỈ LANDLORD)
            landlordRoomRoutes()   // /landlord/rooms (+ checkout) (CHỈ LANDLORD)
            landlordTenantRoutes() // /landlord/tenants (CCCD che ở list, giải mã ở detail) (CHỈ LANDLORD)
            invoiceRoutes()        // /landlord/invoices (+ preview, readings, manual-payment, revert) (CHỈ LANDLORD)
            qrInviteAndJoinRoutes()// /landlord/rooms/{id}/invites, /landlord/join-requests, /me/join-requests
            chatRoutes()           // /chat/threads (CHỈ LANDLORD & TENANT)
            if (AppConfig.s3Bucket != null) {
                storageRoutes()    // Presigned URL S3/MinIO (tùy chọn khi có QLPT_S3_BUCKET)
            }
        }
    }
}
