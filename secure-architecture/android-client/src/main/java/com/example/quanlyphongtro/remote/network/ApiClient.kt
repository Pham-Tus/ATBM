package com.example.quanlyphongtro.remote.network

import com.example.quanlyphongtro.BuildConfig
import com.example.quanlyphongtro.remote.api.AuthApi
import com.example.quanlyphongtro.remote.api.InvoiceApi
import com.example.quanlyphongtro.remote.api.RefreshRequest
import com.example.quanlyphongtro.remote.auth.TokenStore
import okhttp3.Authenticator
import okhttp3.CertificatePinner
import okhttp3.ConnectionSpec
import okhttp3.Interceptor
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import okhttp3.Route
import okhttp3.TlsVersion
import retrofit2.Retrofit
import retrofit2.converter.gson.GsonConverterFactory
import java.util.concurrent.TimeUnit

/**
 * [YC 4] Kênh truyền an toàn:
 *  - ConnectionSpec chỉ cho TLS 1.3 / 1.2 với cipher suite mạnh; KHÔNG có ConnectionSpec.CLEARTEXT
 *    nên OkHttp từ chối mọi URL http:// (lớp chặn thứ 2 bên cạnh network_security_config.xml).
 *  - Certificate pinning (pin public key + 1 pin dự phòng) chống MITM bằng CA giả.
 *  - Token gửi qua header Authorization: Bearer ..., không bao giờ qua query string.
 * [YC 1] Tự làm mới access token (15 phút) bằng refresh token khi server trả 401.
 */
object ApiClient {

    private const val HOST = "api.quanlyphongtro.vn"

    private val tlsSpec = ConnectionSpec.Builder(ConnectionSpec.RESTRICTED_TLS)
        .tlsVersions(TlsVersion.TLS_1_3, TlsVersion.TLS_1_2)
        .build()

    private val pinner = CertificatePinner.Builder()
        .add(HOST, "sha256/AAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAA=") // pin chính (thay bằng giá trị thật)
        .add(HOST, "sha256/BBBBBBBBBBBBBBBBBBBBBBBBBBBBBBBBBBBBBBBBBBB=") // pin dự phòng
        .build()

    private fun baseClient(): OkHttpClient.Builder = OkHttpClient.Builder()
        .connectionSpecs(listOf(tlsSpec))
        .certificatePinner(pinner)
        .connectTimeout(15, TimeUnit.SECONDS)
        .readTimeout(30, TimeUnit.SECONDS)
        .followSslRedirects(true)
        .followRedirects(false)            // không tự đi theo redirect (tránh bị dẫn sang http/host lạ)

    fun create(tokenStore: TokenStore): Pair<AuthApi, InvoiceApi> {
        require(BuildConfig.API_BASE_URL.startsWith("https://")) { "API phải dùng HTTPS" }

        val authApi = Retrofit.Builder()
            .baseUrl(BuildConfig.API_BASE_URL)
            .client(baseClient().build())
            .addConverterFactory(GsonConverterFactory.create())
            .build()
            .create(AuthApi::class.java)

        val client = baseClient()
            .addInterceptor(AuthHeaderInterceptor(tokenStore))
            .authenticator(TokenRefreshAuthenticator(tokenStore, authApi))
            .build()

        val invoiceApi = Retrofit.Builder()
            .baseUrl(BuildConfig.API_BASE_URL)
            .client(client)
            .addConverterFactory(GsonConverterFactory.create())
            .build()
            .create(InvoiceApi::class.java)
        return authApi to invoiceApi
    }
}

/** Gắn access token vào HEADER (không phải URL). */
class AuthHeaderInterceptor(private val tokens: TokenStore) : Interceptor {
    override fun intercept(chain: Interceptor.Chain): Response {
        val token = tokens.accessToken ?: return chain.proceed(chain.request())
        return chain.proceed(chain.request().newBuilder().header("Authorization", "Bearer $token").build())
    }
}

/** Khi gặp 401: dùng refresh token (xoay vòng) để lấy cặp token mới rồi thử lại 1 lần. */
class TokenRefreshAuthenticator(
    private val tokens: TokenStore,
    private val authApi: AuthApi
) : Authenticator {
    override fun authenticate(route: Route?, response: Response): Request? {
        if (response.request.header("X-Retry-After-Refresh") != null) return null // đã thử rồi -> dừng
        synchronized(this) {
            val current = tokens.accessToken
            val sentToken = response.request.header("Authorization")?.removePrefix("Bearer ")
            if (current != null && current != sentToken) {
                // Luồng khác vừa refresh xong
                return response.request.newBuilder().header("Authorization", "Bearer $current").build()
            }
            val refresh = tokens.refreshToken ?: return null
            val result = authApi.refreshBlocking(RefreshRequest(refresh)).execute()
            val body = result.body()
            if (!result.isSuccessful || body == null) {
                tokens.clear() // refresh hết hạn / bị thu hồi -> buộc đăng nhập lại
                return null
            }
            tokens.accessToken = body.accessToken
            tokens.refreshToken = body.refreshToken
            return response.request.newBuilder()
                .header("Authorization", "Bearer ${body.accessToken}")
                .header("X-Retry-After-Refresh", "1")
                .build()
        }
    }
}
