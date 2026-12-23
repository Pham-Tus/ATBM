package com.example.quanlyphongtro.data

import android.content.Context
import com.example.quanlyphongtro.InvoiceActivity
import com.example.quanlyphongtro.backup.DatabaseBackupWorker
import com.example.quanlyphongtro.model.AuditLog
import com.example.quanlyphongtro.model.BankAccount
import com.example.quanlyphongtro.model.BillingSettings
import com.example.quanlyphongtro.model.ChatMessage
import com.example.quanlyphongtro.model.ChatPage
import com.example.quanlyphongtro.model.DashboardStats
import com.example.quanlyphongtro.model.Invoice
import com.example.quanlyphongtro.model.IssuedInvoice
import com.example.quanlyphongtro.model.Room
import com.example.quanlyphongtro.model.Tenant
import com.example.quanlyphongtro.model.UserAccount
import com.example.quanlyphongtro.reminder.InvoiceNotifier
import com.example.quanlyphongtro.reminder.OverdueNotifier
import com.example.quanlyphongtro.remote.AdminCreateUserRequest
import com.example.quanlyphongtro.remote.AdminResetPasswordRequest
import com.example.quanlyphongtro.remote.AdminUpdateUserRequest
import com.example.quanlyphongtro.remote.ApiClient
import com.example.quanlyphongtro.remote.ApiErrorParser
import com.example.quanlyphongtro.remote.AppResult
import com.example.quanlyphongtro.remote.BankAccountDto
import com.example.quanlyphongtro.remote.BillingSettingsDto
import com.example.quanlyphongtro.remote.ChangePasswordRequest
import com.example.quanlyphongtro.remote.ChatReadRequest
import com.example.quanlyphongtro.remote.CreateInvoiceRequest
import com.example.quanlyphongtro.remote.DashboardStatsDto
import com.example.quanlyphongtro.remote.InvoiceDto
import com.example.quanlyphongtro.remote.InvoicePreviewDto
import com.example.quanlyphongtro.remote.InvoicePreviewRequest
import com.example.quanlyphongtro.remote.LoginRequest
import com.example.quanlyphongtro.remote.ReasonRequest
import com.example.quanlyphongtro.remote.RefreshRequest
import com.example.quanlyphongtro.remote.RegisterRequest
import com.example.quanlyphongtro.remote.RoomDto
import com.example.quanlyphongtro.remote.RoomUpsertRequest
import com.example.quanlyphongtro.remote.SendChatRequest
import com.example.quanlyphongtro.remote.ServerConfig
import com.example.quanlyphongtro.remote.TenantDto
import com.example.quanlyphongtro.remote.TenantPortalData
import com.example.quanlyphongtro.remote.TenantPortalDto
import com.example.quanlyphongtro.remote.TenantUpsertRequest
import com.example.quanlyphongtro.remote.ToggleActiveRequest
import com.example.quanlyphongtro.remote.UpdateReadingsRequest
import com.example.quanlyphongtro.remote.UserDto
import com.example.quanlyphongtro.remote.toDomain
import com.example.quanlyphongtro.remote.toDto
import com.example.quanlyphongtro.util.SessionManager
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import retrofit2.HttpException
import retrofit2.Response
import java.io.File
import java.io.IOException
import javax.net.ssl.SSLException

/**
 * Kho dữ liệu trung tâm của ứng dụng Android:
 * - Gọi toàn bộ REST API qua HTTPS trên [Dispatchers.IO].
 * - Các hàm đọc chính (`getRooms`, `getTenants`, `getInvoices`, `getDashboardStats`, `getSettings`,
 *   `getTenantPortal`) tự lưu snapshot đã làm sạch vào [OfflineCacheStore] và chỉ fallback sang cache
 *   khi mất kết nối mạng (`IOException` không phải lỗi TLS) — tuyệt đối không fallback khi gặp 401/403.
 * - Các hàm ghi không bao giờ giả lập thành công ngoại tuyến.
 * - Khi gặp `401` (kể cả sau retry refresh) hoặc `403 ACCOUNT_DISABLED`, xóa ngay phiên và cache.
 */
class QlptRepository private constructor(context: Context) {

    private val appContext = context.applicationContext
    val serverConfig: ServerConfig = ServerConfig(appContext)
    val sessionManager: SessionManager = SessionManager(appContext)
    val offlineCache: OfflineCacheStore = OfflineCacheStore(appContext)

    private val gson = ApiClient.gson
    private val backgroundScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val apiClient = ApiClient(
        serverConfig = serverConfig,
        sessionManager = sessionManager,
        onSessionInvalidated = { clearLocalState() }
    )

    private fun clearCacheAndBackupsSync() {
        runCatching { offlineCache.clearAll() }
        runCatching { DatabaseBackupWorker.clearBackups(appContext) }
        runCatching { OverdueNotifier.clear(appContext) }
        runCatching { InvoiceNotifier.clear(appContext) }
        runCatching { File(appContext.cacheDir, InvoiceActivity.EXPORT_DIR).deleteRecursively() }
    }

    private fun clearLocalState() {
        sessionManager.clearSession()
        clearCacheAndBackupsSync()
    }

    /** Xóa sạch toàn bộ cache SQLCipher và các tệp sao lưu cục bộ (dùng khi hạ quyền hoặc chuyển vai trò). */
    suspend fun clearCacheAndBackups() = withContext(Dispatchers.IO + NonCancellable) {
        clearCacheAndBackupsSync()
    }

    // ==================== AUTH ====================

    suspend fun login(identifier: String, password: String, rememberMe: Boolean): AppResult<UserAccount> =
        executePublicCall {
            val response = apiClient.publicApi().login(
                LoginRequest(identifier = identifier.trim(), password = password, rememberMe = rememberMe)
            )
            val user = response.user.toDomain()
            clearCacheAndBackupsSync()
            sessionManager.saveSession(
                accessToken = response.accessToken,
                refreshToken = response.refreshToken,
                remember = rememberMe,
                user = user
            )
            user
        }

    suspend fun register(
        username: String,
        password: String,
        fullName: String,
        phone: String
    ): AppResult<UserAccount> = executePublicCall {
        val response = apiClient.publicApi().register(
            RegisterRequest(
                username = username.trim(),
                password = password,
                fullName = fullName.trim(),
                phone = phone.trim()
            )
        )
        val user = response.user.toDomain()
        clearCacheAndBackupsSync()
        sessionManager.saveSession(
            accessToken = response.accessToken,
            refreshToken = response.refreshToken,
            remember = false,
            user = user
        )
        user
    }

    suspend fun fetchCurrentUser(): AppResult<UserAccount> = executeAuthenticatedCall {
        val user = apiClient.authedApi().me().toDomain()
        sessionManager.updateCachedUser(user)
        user
    }

    /**
     * Gọi `GET /auth/me` trước (được phép kể cả khi `mustChangePassword = true`) để
     * [com.example.quanlyphongtro.remote.TokenRefreshAuthenticator] xoay vòng xong token nếu access token
     * đã hết hạn, rồi mới đọc `refreshToken` mới nhất gửi vào `POST /auth/change-password` để Backend
     * chỉ thu hồi các phiên khác mà vẫn giữ lại phiên hiện tại.
     */
    suspend fun changePassword(oldPassword: String, newPassword: String): AppResult<UserAccount> =
        executeAuthenticatedCall {
            val api = apiClient.authedApi()
            performChangePassword(
                ensureFreshSession = { api.me() },
                readRefreshToken = { sessionManager.getRefreshToken() },
                submitChangePassword = { req -> api.changePassword(req) },
                onUserUpdated = { sessionManager.updateCachedUser(it) },
                oldPassword = oldPassword,
                newPassword = newPassword
            )
        }

    /**
     * Đăng xuất không chặn UI: xóa ngay phiên, cache SQLCipher và tệp backup cục bộ trong vài mili-giây,
     * đồng thời gửi yêu cầu thu hồi refresh token lên Backend bất đồng bộ trên [backgroundScope].
     */
    suspend fun logout() {
        performLogout(
            readRefreshToken = { sessionManager.getRefreshToken() },
            clearLocal = { clearLocalState() },
            backgroundScope = backgroundScope,
            revokeRemote = { refresh -> apiClient.publicApi().logout(RefreshRequest(refresh)) }
        )
    }

    // ==================== PORTAL & SHARED ====================

    suspend fun getTenantPortal(): AppResult<TenantPortalData> = executeCachedRead(
        cacheKey = OfflineCacheStore.KEY_PORTAL,
        networkCall = {
            val dto = apiClient.authedApi().getTenantPortal()
            val sanitized = sanitizePortalForCache(dto)
            val domain = sanitized.toDomain()
            sessionManager.updateCachedUser(domain.user)
            sanitized to domain
        },
        serialize = { gson.toJson(it) },
        deserialize = { json -> gson.fromJson(json, TenantPortalDto::class.java)?.toDomain() }
    )

    suspend fun getAvailableRooms(): AppResult<List<Room>> = executeAuthenticatedCall {
        apiClient.authedApi().getAvailableRooms().map { it.toDomain() }
    }

    suspend fun getPublicSettings(): AppResult<BillingSettings> = executeAuthenticatedCall {
        apiClient.authedApi().getPublicSettings().toDomain()
    }

    // ==================== CHAT ====================
    // [tenantId] = null: khách thuê đang đăng nhập; khác null: chủ trọ xem cuộc trò chuyện của khách đó.

    suspend fun getChat(tenantId: Long?, after: Long? = null, before: Long? = null): AppResult<ChatPage> =
        executeAuthenticatedCall {
            val api = apiClient.authedApi()
            (if (tenantId == null) api.getMyChat(after, before) else api.getTenantChat(tenantId, after, before)).toDomain()
        }

    suspend fun sendChat(tenantId: Long?, body: String): AppResult<ChatMessage> = executeAuthenticatedCall {
        val api = apiClient.authedApi()
        val request = SendChatRequest(body)
        (if (tenantId == null) api.sendMyChat(request) else api.sendTenantChat(tenantId, request)).toDomain()
    }

    suspend fun markChatRead(tenantId: Long?, upToId: Long): AppResult<Unit> = executeAuthenticatedCall {
        val api = apiClient.authedApi()
        val request = ChatReadRequest(upToId)
        ensureSuccess(if (tenantId == null) api.markMyChatRead(request) else api.markTenantChatRead(tenantId, request))
    }

    // ==================== ADMIN ROOMS ====================

    suspend fun getRooms(): AppResult<List<Room>> = executeCachedRead(
        cacheKey = OfflineCacheStore.KEY_ROOMS,
        networkCall = {
            val dtos = apiClient.authedApi().getRooms()
            dtos to dtos.map { it.toDomain() }
        },
        serialize = { gson.toJson(it) },
        deserialize = { json ->
            gson.fromJson(json, Array<RoomDto>::class.java)?.map { it.toDomain() }
        }
    )

    suspend fun createRoom(
        name: String,
        price: Long,
        area: Double,
        status: Int = Room.STATUS_AVAILABLE,
        description: String = ""
    ): AppResult<Room> = executeAuthenticatedCall {
        apiClient.authedApi().createRoom(
            RoomUpsertRequest(name = name, price = price, area = area, status = status, description = description)
        ).toDomain()
    }

    suspend fun updateRoom(
        id: Long,
        name: String,
        price: Long,
        area: Double,
        status: Int,
        description: String = ""
    ): AppResult<Room> = executeAuthenticatedCall {
        apiClient.authedApi().updateRoom(
            id = id,
            request = RoomUpsertRequest(name = name, price = price, area = area, status = status, description = description)
        ).toDomain()
    }

    suspend fun deleteRoom(id: Long): AppResult<Unit> = executeAuthenticatedCall {
        ensureSuccess(apiClient.authedApi().deleteRoom(id))
    }

    suspend fun checkoutRoom(id: Long): AppResult<Room> = executeAuthenticatedCall {
        apiClient.authedApi().checkoutRoom(id).toDomain()
    }

    // ==================== ADMIN TENANTS ====================

    suspend fun getTenants(): AppResult<List<Tenant>> = executeCachedRead(
        cacheKey = OfflineCacheStore.KEY_TENANTS_MASKED,
        networkCall = {
            val dtos = apiClient.authedApi().getTenants().map { sanitizeTenantForCache(it) }
            dtos to dtos.map { it.toDomain() }
        },
        serialize = { gson.toJson(it) },
        deserialize = { json ->
            gson.fromJson(json, Array<TenantDto>::class.java)?.map { it.toDomain() }
        }
    )

    /** Khách đã trả phòng (CCCD đã che); không lưu cache ngoại tuyến. */
    suspend fun getFormerTenants(): AppResult<List<Tenant>> = executeAuthenticatedCall {
        apiClient.authedApi().getFormerTenants().map { it.toDomain() }
    }

    /** Trả chi tiết khách thuê kèm CCCD đã giải mã — tuyệt đối KHÔNG lưu vào [OfflineCacheStore]. */
    suspend fun getTenantDetail(id: Long): AppResult<Tenant> = executeAuthenticatedCall {
        apiClient.authedApi().getTenantDetail(id).toDomain()
    }

    suspend fun createTenant(
        fullName: String,
        phone: String,
        idCard: String,
        hometown: String,
        roomId: Long,
        startDate: String,
        deposit: Long,
        paymentDueDay: Int?
    ): AppResult<Tenant> = executeAuthenticatedCall {
        apiClient.authedApi().createTenant(
            TenantUpsertRequest(
                fullName = fullName,
                phone = phone,
                idCard = idCard,
                hometown = hometown,
                roomId = roomId,
                startDate = startDate,
                deposit = deposit,
                paymentDueDay = paymentDueDay
            )
        ).toDomain()
    }

    suspend fun updateTenant(
        id: Long,
        fullName: String,
        phone: String,
        idCard: String,
        hometown: String,
        roomId: Long,
        startDate: String,
        deposit: Long,
        paymentDueDay: Int?
    ): AppResult<Tenant> = executeAuthenticatedCall {
        apiClient.authedApi().updateTenant(
            id = id,
            request = TenantUpsertRequest(
                fullName = fullName,
                phone = phone,
                idCard = idCard,
                hometown = hometown,
                roomId = roomId,
                startDate = startDate,
                deposit = deposit,
                paymentDueDay = paymentDueDay
            )
        ).toDomain()
    }

    suspend fun deleteTenant(id: Long): AppResult<Unit> = executeAuthenticatedCall {
        ensureSuccess(apiClient.authedApi().deleteTenant(id))
    }

    // ==================== ADMIN INVOICES ====================

    suspend fun getInvoices(): AppResult<List<Invoice>> = executeCachedRead(
        cacheKey = OfflineCacheStore.KEY_INVOICES,
        networkCall = {
            val dtos = apiClient.authedApi().getInvoices()
            dtos to dtos.map { it.toDomain() }
        },
        serialize = { gson.toJson(it) },
        deserialize = { json ->
            gson.fromJson(json, Array<InvoiceDto>::class.java)?.map { it.toDomain() }
        }
    )

    suspend fun previewInvoice(
        roomId: Long,
        newElectric: Int,
        newWater: Int,
        initialOldElectric: Int? = null,
        initialOldWater: Int? = null
    ): AppResult<InvoicePreviewDto> = executeAuthenticatedCall {
        apiClient.authedApi().previewInvoice(
            InvoicePreviewRequest(
                roomId = roomId,
                newElectric = newElectric,
                newWater = newWater,
                initialOldElectric = initialOldElectric,
                initialOldWater = initialOldWater
            )
        )
    }

    suspend fun createInvoice(
        roomId: Long,
        monthYear: String,
        newElectric: Int,
        newWater: Int,
        initialOldElectric: Int? = null,
        initialOldWater: Int? = null
    ): AppResult<Invoice> = executeAuthenticatedCall {
        apiClient.authedApi().createInvoice(
            CreateInvoiceRequest(
                roomId = roomId,
                monthYear = monthYear,
                newElectric = newElectric,
                newWater = newWater,
                initialOldElectric = initialOldElectric,
                initialOldWater = initialOldWater
            )
        ).toDomain()
    }

    suspend fun updateInvoiceReadings(
        invoiceId: Long,
        newElectric: Int,
        newWater: Int,
        reason: String
    ): AppResult<Invoice> = executeAuthenticatedCall {
        apiClient.authedApi().updateInvoiceReadings(
            id = invoiceId,
            request = UpdateReadingsRequest(
                newElectric = newElectric,
                newWater = newWater,
                reason = reason
            )
        ).toDomain()
    }

    /** Xuất hóa đơn và báo cho khách thuê; gọi lại để báo lại. */
    suspend fun issueInvoice(invoiceId: Long): AppResult<IssuedInvoice> = executeAuthenticatedCall {
        apiClient.authedApi().issueInvoice(invoiceId).toDomain()
    }

    suspend fun confirmManualPayment(invoiceId: Long, reason: String): AppResult<Invoice> =
        executeAuthenticatedCall {
            apiClient.authedApi().confirmManualPayment(invoiceId, ReasonRequest(reason)).toDomain()
        }

    suspend fun revertManualPayment(invoiceId: Long, reason: String): AppResult<Invoice> =
        executeAuthenticatedCall {
            apiClient.authedApi().revertManualPayment(invoiceId, ReasonRequest(reason)).toDomain()
        }

    suspend fun deleteInvoice(invoiceId: Long, reason: String): AppResult<Unit> =
        executeAuthenticatedCall {
            ensureSuccess(apiClient.authedApi().deleteInvoice(invoiceId, ReasonRequest(reason)))
        }

    // ==================== ADMIN USERS / SETTINGS / DASHBOARD / AUDIT ====================

    suspend fun getUsers(): AppResult<List<UserAccount>> = executeAuthenticatedCall {
        apiClient.authedApi().getUsers().map { it.toDomain() }
    }

    suspend fun createUser(
        username: String,
        password: String,
        fullName: String,
        phone: String,
        role: String = UserAccount.ROLE_USER,
        roomId: Long? = null,
        isActive: Boolean = true
    ): AppResult<UserAccount> = executeAuthenticatedCall {
        apiClient.authedApi().createUser(
            AdminCreateUserRequest(
                username = username,
                password = password,
                fullName = fullName,
                phone = phone,
                role = role,
                roomId = roomId,
                isActive = isActive
            )
        ).toDomain()
    }

    suspend fun updateUser(
        id: Long,
        fullName: String,
        phone: String,
        role: String,
        roomId: Long? = null,
        isActive: Boolean = true
    ): AppResult<UserAccount> = executeAuthenticatedCall {
        apiClient.authedApi().updateUser(
            id = id,
            request = AdminUpdateUserRequest(
                fullName = fullName,
                phone = phone,
                role = role,
                roomId = roomId,
                isActive = isActive
            )
        ).toDomain()
    }

    suspend fun resetUserPassword(id: Long, newPassword: String): AppResult<UserAccount> =
        executeAuthenticatedCall {
            apiClient.authedApi().resetUserPassword(id, AdminResetPasswordRequest(newPassword)).toDomain()
        }

    suspend fun toggleUserActive(id: Long, isActive: Boolean): AppResult<UserAccount> =
        executeAuthenticatedCall {
            apiClient.authedApi().toggleUserActive(id, ToggleActiveRequest(isActive)).toDomain()
        }

    suspend fun deleteUser(id: Long): AppResult<Unit> = executeAuthenticatedCall {
        ensureSuccess(apiClient.authedApi().deleteUser(id))
    }

    suspend fun getSettings(): AppResult<BillingSettings> = executeCachedRead(
        cacheKey = OfflineCacheStore.KEY_SETTINGS,
        networkCall = {
            val dto = apiClient.authedApi().getSettings()
            dto to dto.toDomain()
        },
        serialize = { gson.toJson(it) },
        deserialize = { json -> gson.fromJson(json, BillingSettingsDto::class.java)?.toDomain() }
    )

    suspend fun updateSettings(settings: BillingSettings): AppResult<BillingSettings> =
        executeAuthenticatedCall {
            val updated = apiClient.authedApi().updateSettings(settings.toDto())
            runCatching { offlineCache.put(OfflineCacheStore.KEY_SETTINGS, gson.toJson(updated)) }
            updated.toDomain()
        }

    suspend fun getBankAccount(): AppResult<BankAccount> = executeAuthenticatedCall {
        apiClient.authedApi().getBankAccount().toDomain()
    }

    suspend fun updateBankAccount(account: BankAccount): AppResult<BankAccount> = executeAuthenticatedCall {
        apiClient.authedApi().updateBankAccount(
            BankAccountDto(account.bankBin, account.accountNumber, account.accountName)
        ).toDomain()
    }

    suspend fun getDashboardStats(): AppResult<DashboardStats> = executeCachedRead(
        cacheKey = OfflineCacheStore.KEY_DASHBOARD,
        networkCall = {
            val dto = apiClient.authedApi().getDashboardStats()
            dto to dto.toDomain()
        },
        serialize = { gson.toJson(it) },
        deserialize = { json -> gson.fromJson(json, DashboardStatsDto::class.java)?.toDomain() }
    )

    suspend fun getAuditLogs(limit: Int = 200): AppResult<List<AuditLog>> = executeAuthenticatedCall {
        apiClient.authedApi().getAuditLogs(limit).map { it.toDomain() }
    }

    // ==================== INTERNAL EXECUTION HELPERS ====================

    private fun ensureSuccess(response: Response<Unit>) {
        if (!response.isSuccessful) {
            throw HttpException(response)
        }
    }

    private fun sanitizeTenantForCache(dto: TenantDto): TenantDto =
        dto.copy(idCard = OfflineCacheStore.maskIdCardForCache(dto.idCard))

    private fun sanitizePortalForCache(dto: TenantPortalDto): TenantPortalDto =
        dto.copy(myTenantProfile = dto.myTenantProfile?.let { sanitizeTenantForCache(it) })

    private suspend fun <T> executePublicCall(block: suspend () -> T): AppResult<T> =
        withContext(Dispatchers.IO) {
            try {
                AppResult.Success(block())
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                ApiErrorParser.parseException(e)
            }
        }

    private suspend fun <T> executeAuthenticatedCall(block: suspend () -> T): AppResult<T> =
        withContext(Dispatchers.IO) {
            try {
                AppResult.Success(block())
            } catch (e: CancellationException) {
                throw e
            } catch (e: HttpException) {
                val err = ApiErrorParser.parseException(e)
                if (err.unauthorized) {
                    clearLocalState()
                }
                err
            } catch (e: Exception) {
                ApiErrorParser.parseException(e)
            }
        }

    private suspend fun <Dto, Domain> executeCachedRead(
        cacheKey: String,
        networkCall: suspend () -> Pair<Dto, Domain>,
        serialize: (Dto) -> String,
        deserialize: (String) -> Domain?
    ): AppResult<Domain> = withContext(Dispatchers.IO) {
        try {
            val (dto, domain) = networkCall()
            runCatching { offlineCache.put(cacheKey, serialize(dto)) }
            AppResult.Success(domain, fromOfflineCache = false)
        } catch (e: CancellationException) {
            throw e
        } catch (e: HttpException) {
            val err = ApiErrorParser.parseException(e)
            if (err.unauthorized) {
                clearLocalState()
            }
            // Không bao giờ fallback sang cache khi Server từ chối truy cập hoặc báo lỗi HTTP
            err
        } catch (e: SSLException) {
            // Không ẩn lỗi chứng chỉ HTTPS/TLS bằng dữ liệu ngoại tuyến
            ApiErrorParser.parseException(e)
        } catch (e: IOException) {
            val cached = runCatching {
                offlineCache.get(cacheKey)?.let(deserialize)
            }.getOrNull()
            if (cached != null) {
                AppResult.Success(cached, fromOfflineCache = true)
            } else {
                ApiErrorParser.parseException(e)
            }
        } catch (e: Exception) {
            ApiErrorParser.parseException(e)
        }
    }

    companion object {
        /** Số tin nhắn tối đa máy chủ trả về mỗi lần. */
        const val CHAT_PAGE_SIZE = 50

        @Volatile
        private var instance: QlptRepository? = null

        fun getInstance(context: Context): QlptRepository =
            instance ?: synchronized(this) {
                instance ?: QlptRepository(context.applicationContext).also { instance = it }
            }

        internal suspend fun performLogout(
            readRefreshToken: () -> String?,
            clearLocal: () -> Unit,
            backgroundScope: CoroutineScope,
            revokeRemote: suspend (String) -> Unit
        ) {
            val refresh = withContext(Dispatchers.IO + NonCancellable) {
                val token = readRefreshToken()
                clearLocal()
                token
            }
            if (!refresh.isNullOrBlank()) {
                backgroundScope.launch {
                    runCatching { revokeRemote(refresh) }
                }
            }
        }

        internal suspend fun performChangePassword(
            ensureFreshSession: suspend () -> UserDto,
            readRefreshToken: () -> String?,
            submitChangePassword: suspend (ChangePasswordRequest) -> UserDto,
            onUserUpdated: (UserAccount) -> Unit,
            oldPassword: String,
            newPassword: String
        ): UserAccount {
            ensureFreshSession()
            val freshRefresh = readRefreshToken()
            val updated = submitChangePassword(
                ChangePasswordRequest(
                    oldPassword = oldPassword,
                    newPassword = newPassword,
                    refreshToken = freshRefresh
                )
            ).toDomain()
            onUserUpdated(updated)
            return updated
        }
    }
}
