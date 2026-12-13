package com.example.quanlyphongtro.remote

import com.example.quanlyphongtro.util.SessionManager
import com.google.gson.Gson
import okhttp3.Authenticator
import okhttp3.ConnectionSpec
import okhttp3.Interceptor
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import okhttp3.Route
import okhttp3.TlsVersion
import retrofit2.HttpException
import retrofit2.Retrofit
import retrofit2.converter.gson.GsonConverterFactory
import java.io.IOException
import java.util.concurrent.TimeUnit
import javax.net.ssl.SSLException

sealed class AppResult<out T> {
    data class Success<T>(
        val data: T,
        val fromOfflineCache: Boolean = false
    ) : AppResult<T>()

    data class Error(
        val message: String,
        val code: String? = null,
        val unauthorized: Boolean = false,
        val passwordChangeRequired: Boolean = false,
        val retryAfterSeconds: Long? = null
    ) : AppResult<Nothing>()
}

/**
 * Chuẩn hóa mã lỗi HTTP và ngoại lệ mạng thành thông báo tiếng Việt thân thiện cho tầng UI.
 */
object ApiErrorParser {

    const val NETWORK_UNREACHABLE_MESSAGE =
        "Không kết nối được máy chủ. Vui lòng kiểm tra mạng hoặc cấu hình Server."

    fun parseHttpError(httpCode: Int, rawBody: String?): AppResult.Error {
        val parsed = rawBody?.takeIf { it.isNotBlank() }?.let {
            try {
                ApiClient.gson.fromJson(it, ErrorResponse::class.java)
            } catch (_: Exception) {
                null
            }
        }
        val errCode = parsed?.error?.takeIf { it.isNotBlank() }
        val serverMsg = parsed?.message?.takeIf { it.isNotBlank() }
        val retryAfter = parsed?.retryAfterSeconds

        return when (httpCode) {
            400 -> {
                val msg = when {
                    serverMsg != null -> serverMsg
                    errCode == "INVALID_OLD_PASSWORD" -> "Mật khẩu hiện tại không đúng"
                    errCode == "INVALID_OR_EXPIRED_INVITE" -> "Mã QR hoặc mã mời không hợp lệ hoặc đã hết hạn"
                    errCode == "SENSITIVE_DATA_IN_URL" -> "Yêu cầu không hợp lệ (không gửi dữ liệu nhạy cảm qua URL)"
                    else -> "Dữ liệu gửi lên không hợp lệ"
                }
                AppResult.Error(message = msg, code = errCode ?: "BAD_REQUEST")
            }
            401 -> {
                val msg = when {
                    serverMsg != null -> serverMsg
                    errCode == "INVALID_CREDENTIALS" -> "Sai tên đăng nhập hoặc mật khẩu!"
                    else -> "Phiên đăng nhập đã hết hạn. Vui lòng đăng nhập lại."
                }
                AppResult.Error(
                    message = msg,
                    code = errCode ?: "UNAUTHORIZED",
                    unauthorized = true
                )
            }
            403 -> when (errCode) {
                "ACCOUNT_DISABLED" -> AppResult.Error(
                    message = serverMsg ?: "Tài khoản của bạn đã bị khóa bởi Quản trị viên!",
                    code = "ACCOUNT_DISABLED",
                    unauthorized = true
                )
                "PASSWORD_CHANGE_REQUIRED" -> AppResult.Error(
                    message = serverMsg ?: "Bạn phải đổi mật khẩu trước khi tiếp tục",
                    code = "PASSWORD_CHANGE_REQUIRED",
                    passwordChangeRequired = true
                )
                "ADMIN_MUST_USE_WEB" -> AppResult.Error(
                    message = serverMsg ?: "Tài khoản Quản trị viên chỉ đăng nhập trên Website Admin (/admin-web/)",
                    code = "ADMIN_MUST_USE_WEB"
                )
                else -> AppResult.Error(
                    message = serverMsg ?: "Bạn không có quyền thực hiện thao tác này",
                    code = errCode ?: "FORBIDDEN"
                )
            }
            404 -> AppResult.Error(
                message = serverMsg ?: "Không tìm thấy dữ liệu hoặc bạn không có quyền truy cập",
                code = errCode ?: "NOT_FOUND"
            )
            409 -> {
                val msg = when {
                    serverMsg != null -> serverMsg
                    errCode == "INVITE_EXHAUSTED" -> "Mã QR này đã hết lượt sử dụng"
                    errCode == "INVITE_REVOKED" -> "Mã QR này đã bị chủ trọ thu hồi"
                    errCode == "PENDING_REQUEST_EXISTS" -> "Bạn đang có một yêu cầu vào phòng chờ chủ trọ duyệt"
                    errCode == "ALREADY_IN_ROOM" -> "Tài khoản của bạn đã được gắn vào một phòng thuê"
                    else -> "Thao tác bị xung đột với trạng thái dữ liệu hiện tại"
                }
                AppResult.Error(
                    message = msg,
                    code = errCode ?: "CONFLICT"
                )
            }
            429 -> {
                if (errCode == "ACCOUNT_TEMPORARILY_LOCKED" || (retryAfter != null && retryAfter > 0L)) {
                    val seconds = (retryAfter ?: 60L).coerceAtLeast(1L)
                    val minutes = (seconds + 59L) / 60L
                    AppResult.Error(
                        message = serverMsg ?: "Tài khoản tạm bị khóa do nhập sai nhiều lần. Vui lòng thử lại sau $minutes phút.",
                        code = errCode ?: "ACCOUNT_TEMPORARILY_LOCKED",
                        retryAfterSeconds = retryAfter
                    )
                } else {
                    AppResult.Error(
                        message = serverMsg ?: "Bạn gửi yêu cầu quá nhanh. Vui lòng chờ một lát rồi thử lại.",
                        code = errCode ?: "RATE_LIMITED",
                        retryAfterSeconds = retryAfter
                    )
                }
            }
            in 500..599 -> AppResult.Error(
                message = "Máy chủ đang gặp sự cố ($httpCode). Vui lòng thử lại sau.",
                code = "SERVER_ERROR"
            )
            else -> AppResult.Error(
                message = serverMsg ?: "Lỗi phản hồi từ máy chủ (HTTP $httpCode)",
                code = errCode ?: "HTTP_$httpCode"
            )
        }
    }

    fun parseException(e: Throwable): AppResult.Error = when (e) {
        is HttpException -> {
            val rawBody = try {
                e.response()?.errorBody()?.string()
            } catch (_: Exception) {
                null
            }
            parseHttpError(e.code(), rawBody)
        }
        is SSLException -> AppResult.Error(
            message = "Lỗi xác thực chứng chỉ HTTPS (TLS). Kiểm tra địa chỉ máy chủ hoặc chứng chỉ CA.",
            code = "TLS_ERROR"
        )
        is IOException -> AppResult.Error(
            message = NETWORK_UNREACHABLE_MESSAGE,
            code = "NETWORK_ERROR"
        )
        else -> AppResult.Error(
            message = e.message?.takeIf { it.isNotBlank() } ?: "Đã xảy ra lỗi không xác định",
            code = "UNEXPECTED_ERROR"
        )
    }
}

/**
 * [ATBM - YC 4] Gắn `Authorization: Bearer <accessToken>` vào header (không bao giờ qua query string),
 * bỏ qua các đường dẫn xác thực công khai (`/auth/login`, `/auth/register`, `/auth/refresh`, `/auth/logout`).
 */
class AuthHeaderInterceptor(
    private val sessionManager: SessionManager
) : Interceptor {

    override fun intercept(chain: Interceptor.Chain): Response {
        val request = chain.request()
        if (isPublicAuthPath(request.url.encodedPath)) {
            return chain.proceed(request)
        }
        val token = sessionManager.getAccessToken()
        if (token.isNullOrBlank()) {
            return chain.proceed(request)
        }
        val authed = request.newBuilder()
            .header("Authorization", "Bearer $token")
            .build()
        return chain.proceed(authed)
    }

    companion object {
        internal fun isPublicAuthPath(encodedPath: String): Boolean {
            return encodedPath.endsWith("/auth/login") ||
                encodedPath.endsWith("/auth/register") ||
                encodedPath.endsWith("/auth/refresh") ||
                encodedPath.endsWith("/auth/logout")
        }
    }
}

/**
 * [ATBM - YC 1] Khi gặp HTTP 401: đồng bộ xoay vòng Refresh Token qua `/auth/refresh`
 * trên một OkHttpClient riêng không gắn authenticator (tránh đệ quy), rồi thử lại request đúng 1 lần.
 * - Chỉ xóa phiên + cache ngoại tuyến khi `/auth/refresh` từ chối xác thực (`401`/`403`) hoặc thiếu refresh token.
 * - Lỗi mạng/TLS (`IOException`) và lỗi tạm thời (`429`/`5xx`) được ném dưới dạng [IOException] để giữ nguyên
 *   phiên cục bộ và cho phép fallback cache ngoại tuyến trên các thao tác đọc.
 */
class TokenRefreshAuthenticator internal constructor(
    private val accessTokenProvider: () -> String?,
    private val refreshTokenProvider: () -> String?,
    private val onTokensRefreshed: (accessToken: String, refreshToken: String, user: com.example.quanlyphongtro.model.UserAccount) -> Unit,
    private val refreshCall: (RefreshRequest) -> retrofit2.Response<AuthResponse>,
    private val onSessionInvalidated: () -> Unit
) : Authenticator {

    constructor(
        sessionManager: SessionManager,
        refreshApi: QlptApi,
        onSessionInvalidated: () -> Unit
    ) : this(
        accessTokenProvider = { sessionManager.getAccessToken() },
        refreshTokenProvider = { sessionManager.getRefreshToken() },
        onTokensRefreshed = { access, refresh, user ->
            sessionManager.updateTokens(access, refresh)
            sessionManager.updateCachedUser(user)
        },
        refreshCall = { req -> refreshApi.refreshBlocking(req).execute() },
        onSessionInvalidated = onSessionInvalidated
    )

    @Throws(IOException::class)
    override fun authenticate(route: Route?, response: Response): Request? {
        if (AuthHeaderInterceptor.isPublicAuthPath(response.request.url.encodedPath)) {
            return null
        }
        if (response.request.header(HEADER_RETRY) != null || responseCount(response) >= 2) {
            return null
        }

        synchronized(this) {
            val currentAccess = accessTokenProvider()
            val sentToken = response.request.header("Authorization")?.removePrefix("Bearer ")
            if (!currentAccess.isNullOrBlank() && currentAccess != sentToken) {
                // Luồng khác vừa hoàn tất xoay vòng token -> dùng ngay token mới
                return response.request.newBuilder()
                    .header("Authorization", "Bearer $currentAccess")
                    .header(HEADER_RETRY, "1")
                    .build()
            }

            val refreshToken = refreshTokenProvider()
            if (refreshToken.isNullOrBlank()) {
                onSessionInvalidated()
                return null
            }

            // Không bắt IOException/SSLException để OkHttp trả lỗi mạng về QlptRepository thay vì 401 giả
            val result = refreshCall(RefreshRequest(refreshToken))
            val code = result.code()
            if (code == 401 || code == 403) {
                onSessionInvalidated()
                return null
            }
            if (code == 429 || code in 500..599) {
                throw IOException("Máy chủ tạm thời quá tải ($code)")
            }

            val body = result.body()
            if (!result.isSuccessful || body == null || body.accessToken.isBlank() || body.refreshToken.isBlank()) {
                throw IOException("Không thể làm mới phiên (HTTP $code)")
            }

            onTokensRefreshed(body.accessToken, body.refreshToken, body.user.toDomain())

            return response.request.newBuilder()
                .header("Authorization", "Bearer ${body.accessToken}")
                .header(HEADER_RETRY, "1")
                .build()
        }
    }

    private fun responseCount(response: Response): Int {
        var count = 1
        var prior = response.priorResponse
        while (prior != null) {
            count++
            prior = prior.priorResponse
        }
        return count
    }

    companion object {
        const val HEADER_RETRY = "X-Retry-After-Refresh"
    }
}

/**
 * [ATBM - YC 4] Khởi tạo Retrofit + OkHttp chỉ cho phép TLS 1.3 / 1.2 (`RESTRICTED_TLS`, không có `CLEARTEXT`),
 * tự động xây lại client an toàn đa luồng khi [ServerConfig.getBaseUrl] thay đổi lúc chạy (chế độ debug).
 */
class ApiClient(
    private val serverConfig: ServerConfig,
    private val sessionManager: SessionManager,
    private val onSessionInvalidated: () -> Unit
) {

    private data class ClientBundle(
        val publicApi: QlptApi,
        val authedApi: QlptApi
    )

    private val lock = Any()

    @Volatile
    private var cachedBaseUrl: String? = null

    @Volatile
    private var cachedBundle: ClientBundle? = null

    fun publicApi(): QlptApi = getOrCreateBundle().publicApi

    fun authedApi(): QlptApi = getOrCreateBundle().authedApi

    private fun getOrCreateBundle(): ClientBundle {
        val currentUrl = serverConfig.getBaseUrl()
        val existing = cachedBundle
        if (existing != null && cachedBaseUrl == currentUrl) {
            return existing
        }

        return synchronized(lock) {
            val latestUrl = serverConfig.getBaseUrl()
            val inside = cachedBundle
            if (inside != null && cachedBaseUrl == latestUrl) {
                return@synchronized inside
            }

            val normalizedUrl = ServerConfig.normalizeHttpsUrl(latestUrl)

            val publicClient = baseOkHttpBuilder().build()
            val publicApi = Retrofit.Builder()
                .baseUrl(normalizedUrl)
                .client(publicClient)
                .addConverterFactory(GsonConverterFactory.create(gson))
                .build()
                .create(QlptApi::class.java)

            val authedClient = baseOkHttpBuilder()
                .addInterceptor(AuthHeaderInterceptor(sessionManager))
                .authenticator(TokenRefreshAuthenticator(sessionManager, publicApi, onSessionInvalidated))
                .build()

            val authedApi = Retrofit.Builder()
                .baseUrl(normalizedUrl)
                .client(authedClient)
                .addConverterFactory(GsonConverterFactory.create(gson))
                .build()
                .create(QlptApi::class.java)

            ClientBundle(publicApi = publicApi, authedApi = authedApi).also {
                cachedBaseUrl = latestUrl
                cachedBundle = it
            }
        }
    }

    private fun baseOkHttpBuilder(): OkHttpClient.Builder = createBaseOkHttpBuilder()

    companion object {
        val gson: Gson = Gson()

        const val HEADER_CLIENT_PLATFORM = "X-Client-Platform"
        const val CLIENT_PLATFORM_ANDROID = "ANDROID"

        private val TLS_SPEC: ConnectionSpec = ConnectionSpec.Builder(ConnectionSpec.RESTRICTED_TLS)
            .tlsVersions(TlsVersion.TLS_1_3, TlsVersion.TLS_1_2)
            .build()

        internal fun createBaseOkHttpBuilder(): OkHttpClient.Builder = OkHttpClient.Builder()
            .connectionSpecs(listOf(TLS_SPEC))
            .addInterceptor { chain ->
                val req = chain.request().newBuilder()
                    .header(HEADER_CLIENT_PLATFORM, CLIENT_PLATFORM_ANDROID)
                    .build()
                chain.proceed(req)
            }
            .connectTimeout(15, TimeUnit.SECONDS)
            .readTimeout(30, TimeUnit.SECONDS)
            .writeTimeout(30, TimeUnit.SECONDS)
            .followSslRedirects(false)
            .followRedirects(false)
    }
}
