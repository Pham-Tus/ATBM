package com.example.quanlyphongtro.remote.repository

import com.example.quanlyphongtro.remote.api.InvoiceApi
import com.example.quanlyphongtro.remote.api.InvoiceDto
import com.example.quanlyphongtro.remote.api.MeterReadingRequest
import com.example.quanlyphongtro.remote.api.UploadUrlRequest
import com.example.quanlyphongtro.remote.local.CachedInvoice
import com.example.quanlyphongtro.remote.local.SecureCacheDatabase
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody

/**
 * Luồng ghi chỉ số an toàn:
 *  1. Xin presigned PUT URL (5 phút) cho từng ảnh công tơ -> server tự sinh object key.
 *  2. PUT ảnh thẳng lên bucket PRIVATE bằng URL đó (HTTPS).
 *  3. Gửi chỉ số mới + object key. Server tính tiền, trả về hóa đơn.
 */
class InvoiceRepository(
    private val api: InvoiceApi,
    private val cache: SecureCacheDatabase,
    private val uploadClient: OkHttpClient   // client HTTPS-only, KHÔNG gắn Authorization (URL đã có chữ ký)
) {
    suspend fun submitMeterReading(
        roomId: Long, period: String, newElectric: Long, newWater: Long,
        electricJpeg: ByteArray, waterJpeg: ByteArray
    ): InvoiceDto {
        val eKey = upload(roomId, electricJpeg)
        val wKey = upload(roomId, waterJpeg)
        return api.submitReadings(roomId, MeterReadingRequest(period, newElectric, newWater, eKey, wKey))
    }

    private suspend fun upload(roomId: Long, jpeg: ByteArray): String {
        val signed = api.meterPhotoUploadUrl(roomId, UploadUrlRequest("image/jpeg"))
        require(signed.url.startsWith("https://")) { "Upload URL phải là HTTPS" }
        val request = Request.Builder().url(signed.url)
            .put(jpeg.toRequestBody("image/jpeg".toMediaType()))
            .build()
        withContext(Dispatchers.IO) {
            uploadClient.newCall(request).execute().use { check(it.isSuccessful) { "Tải ảnh thất bại: ${it.code}" } }
        }
        return signed.objectKey
    }

    /** Lấy hóa đơn: online thì đồng bộ vào cache mã hóa; offline thì đọc cache. */
    suspend fun myInvoices(): List<CachedInvoice> = try {
        val now = System.currentTimeMillis()
        val remote = api.myInvoices().map { CachedInvoice(it.id, it.roomId, it.period, it.total, it.status, now) }
        cache.invoices().clear()
        cache.invoices().upsert(remote)
        remote
    } catch (e: java.io.IOException) {
        cache.invoices().all()
    }
}
