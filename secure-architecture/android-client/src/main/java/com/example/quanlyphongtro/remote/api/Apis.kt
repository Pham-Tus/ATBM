package com.example.quanlyphongtro.remote.api

import retrofit2.Call
import retrofit2.Response
import retrofit2.http.Body
import retrofit2.http.GET
import retrofit2.http.PATCH
import retrofit2.http.POST
import retrofit2.http.Path

// [YC 4] Mọi dữ liệu nhạy cảm (mật khẩu, token, CCCD, SĐT) đi trong BODY hoặc HEADER.
// Không có @Query nào mang dữ liệu nhạy cảm; @Path chỉ chứa id số (đã được backend kiểm tra quyền).

data class LoginRequest(val username: String, val password: String)
data class RefreshRequest(val refreshToken: String)
data class TokenResponse(val accessToken: String, val refreshToken: String, val expiresInSeconds: Long, val role: String)

interface AuthApi {
    @POST("auth/login") suspend fun login(@Body body: LoginRequest): Response<TokenResponse>
    @POST("auth/refresh") fun refreshBlocking(@Body body: RefreshRequest): Call<TokenResponse>
    @POST("auth/logout") suspend fun logout(@Body body: RefreshRequest): Response<Unit>
}

/** Client chỉ gửi chỉ số mới + object key của ảnh minh chứng. Không gửi tổng tiền, đơn giá hay trạng thái. */
data class MeterReadingRequest(
    val period: String,
    val newElectric: Long,
    val newWater: Long,
    val electricPhotoKey: String,
    val waterPhotoKey: String
)
data class UpdateReadingsRequest(val newElectric: Long, val newWater: Long, val reason: String)
data class ManualPaymentRequest(val reason: String)
data class InvoiceDto(
    val id: Long, val roomId: Long, val period: String,
    val oldElectric: Long, val newElectric: Long, val electricCost: Long,
    val oldWater: Long, val newWater: Long, val waterCost: Long,
    val roomPrice: Long, val serviceFee: Long, val total: Long,
    val status: String, val paymentMethod: String?
)
data class UploadUrlRequest(val contentType: String)
data class SignedUrlResponse(val objectKey: String, val url: String, val expiresInSeconds: Long)

interface InvoiceApi {
    @GET("me/invoices") suspend fun myInvoices(): List<InvoiceDto>          // không truyền user_id: server lấy từ JWT
    @GET("invoices/{id}") suspend fun invoice(@Path("id") id: Long): InvoiceDto
    @POST("rooms/{roomId}/meter-readings")
    suspend fun submitReadings(@Path("roomId") roomId: Long, @Body body: MeterReadingRequest): InvoiceDto
    @PATCH("invoices/{id}/readings")
    suspend fun updateReadings(@Path("id") id: Long, @Body body: UpdateReadingsRequest): InvoiceDto
    @POST("invoices/{id}/manual-payment")
    suspend fun confirmManualPayment(@Path("id") id: Long, @Body body: ManualPaymentRequest): InvoiceDto
    // KHÔNG có API kiểu PUT /invoices/{id}/status cho client: "Đã thanh toán" chỉ đến từ webhook cổng thanh toán.

    @POST("rooms/{roomId}/meter-photos/upload-url")
    suspend fun meterPhotoUploadUrl(@Path("roomId") roomId: Long, @Body body: UploadUrlRequest): SignedUrlResponse
    @GET("invoices/{id}/meter-photos") suspend fun meterPhotos(@Path("id") id: Long): List<SignedUrlResponse>
}
