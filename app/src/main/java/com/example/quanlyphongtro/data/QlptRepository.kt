package com.example.quanlyphongtro.data

import android.content.Context
import com.example.quanlyphongtro.backup.DatabaseBackupWorker
import com.example.quanlyphongtro.model.BoardingHouse
import com.example.quanlyphongtro.model.ChatMessage
import com.example.quanlyphongtro.model.ChatThread
import com.example.quanlyphongtro.model.DashboardStats
import com.example.quanlyphongtro.model.Invoice
import com.example.quanlyphongtro.model.JoinRequest
import com.example.quanlyphongtro.model.Room
import com.example.quanlyphongtro.model.RoomInvite
import com.example.quanlyphongtro.model.RoomInvitePreview
import com.example.quanlyphongtro.model.Tenant
import com.example.quanlyphongtro.model.UserAccount
import com.example.quanlyphongtro.remote.ApiClient
import com.example.quanlyphongtro.remote.ApiErrorParser
import com.example.quanlyphongtro.remote.AppResult
import com.example.quanlyphongtro.remote.ApproveJoinRequest
import com.example.quanlyphongtro.remote.BatchPublishInvoicesRequest
import com.example.quanlyphongtro.remote.BatchPublishItemRequest
import com.example.quanlyphongtro.remote.BoardingHouseDto
import com.example.quanlyphongtro.remote.BoardingHouseUpsertRequest
import com.example.quanlyphongtro.remote.ChangePasswordRequest
import com.example.quanlyphongtro.remote.CreateChatThreadRequest
import com.example.quanlyphongtro.remote.CreateInviteRequest
import com.example.quanlyphongtro.remote.CreateInvoiceRequest
import com.example.quanlyphongtro.remote.CreateJoinRequest
import com.example.quanlyphongtro.remote.DashboardStatsDto
import com.example.quanlyphongtro.remote.GenerateDraftInvoicesRequest
import com.example.quanlyphongtro.remote.GenerateDraftInvoicesResponseDto
import com.example.quanlyphongtro.remote.InviteCodeRequest
import com.example.quanlyphongtro.remote.InvoiceDto
import com.example.quanlyphongtro.remote.InvoicePreviewDto
import com.example.quanlyphongtro.remote.InvoicePreviewRequest
import com.example.quanlyphongtro.remote.JoinRequestDto
import com.example.quanlyphongtro.remote.LoginRequest
import com.example.quanlyphongtro.remote.PublishSingleInvoiceRequest
import com.example.quanlyphongtro.remote.ReasonRequest
import com.example.quanlyphongtro.remote.RefreshRequest
import com.example.quanlyphongtro.remote.RegisterRequest
import com.example.quanlyphongtro.remote.RejectJoinRequest
import com.example.quanlyphongtro.remote.RoomDto
import com.example.quanlyphongtro.remote.RoomUpsertRequest
import com.example.quanlyphongtro.remote.SendChatMessageRequest
import com.example.quanlyphongtro.remote.ServerConfig
import com.example.quanlyphongtro.remote.TenantDto
import com.example.quanlyphongtro.remote.TenantPortalData
import com.example.quanlyphongtro.remote.TenantPortalDto
import com.example.quanlyphongtro.remote.TenantUpsertRequest
import com.example.quanlyphongtro.remote.UpdateReadingsRequest
import com.example.quanlyphongtro.remote.UserDto
import com.example.quanlyphongtro.remote.toDomain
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
import java.io.IOException
import javax.net.ssl.SSLException

/**
 * Kho dữ liệu trung tâm của ứng dụng Android (phục vụ Chủ trọ `LANDLORD` và Khách thuê `TENANT`):
 * - Gọi toàn bộ REST API qua HTTPS kèm header `X-Client-Platform: ANDROID` trên [Dispatchers.IO].
 * - Các hàm đọc chính tự lưu snapshot đã che CCCD vào [OfflineCacheStore] (SQLCipher AES-256) và chỉ
 *   fallback sang cache khi mất kết nối mạng (`IOException` không phải lỗi TLS).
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
    }

    private fun clearLocalState() {
        sessionManager.clearSession()
        clearCacheAndBackupsSync()
    }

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

    suspend fun logout() {
        performLogout(
            readRefreshToken = { sessionManager.getRefreshToken() },
            clearLocal = { clearLocalState() },
            backgroundScope = backgroundScope,
            revokeRemote = { refresh -> apiClient.publicApi().logout(RefreshRequest(refresh)) }
        )
    }

    // ==================== TENANT PORTAL & QR JOIN ====================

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

    suspend fun previewRoomInvite(inviteCode: String): AppResult<RoomInvitePreview> =
        executeAuthenticatedCall {
            apiClient.authedApi().previewRoomInvite(InviteCodeRequest(inviteCode.trim())).toDomain()
        }

    suspend fun submitJoinRequest(
        inviteCode: String,
        idCard: String,
        hometown: String,
        note: String = ""
    ): AppResult<JoinRequest> = executeAuthenticatedCall {
        apiClient.authedApi().submitJoinRequest(
            CreateJoinRequest(
                inviteCode = inviteCode.trim(),
                idCard = idCard.trim(),
                hometown = hometown.trim(),
                note = note.trim()
            )
        ).toDomain()
    }

    suspend fun cancelJoinRequest(requestId: Long): AppResult<Unit> = executeAuthenticatedCall {
        ensureSuccess(apiClient.authedApi().cancelJoinRequest(requestId))
    }

    // ==================== LANDLORD BOARDING HOUSES & DASHBOARD ====================

    suspend fun getHouses(): AppResult<List<BoardingHouse>> = executeCachedRead(
        cacheKey = OfflineCacheStore.KEY_HOUSES,
        networkCall = {
            val dtos = apiClient.authedApi().getHouses()
            dtos to dtos.map { it.toDomain() }
        },
        serialize = { gson.toJson(it) },
        deserialize = { json ->
            gson.fromJson(json, Array<BoardingHouseDto>::class.java)?.map { it.toDomain() }
        }
    )

    suspend fun createHouse(
        name: String,
        address: String,
        contactPhone: String,
        electricRate: Long,
        waterRate: Long,
        serviceFee: Long,
        electricTiers: String = "",
        waterTiers: String = "",
        billingDay: Int = 1,
        autoGenerateInvoices: Boolean = true,
        bankName: String = "",
        bankAccountNumber: String = "",
        bankAccountName: String = ""
    ): AppResult<BoardingHouse> = executeAuthenticatedCall {
        apiClient.authedApi().createHouse(
            BoardingHouseUpsertRequest(
                name = name,
                address = address,
                contactPhone = contactPhone,
                electricRate = electricRate,
                waterRate = waterRate,
                serviceFee = serviceFee,
                electricTiers = electricTiers,
                waterTiers = waterTiers,
                billingDay = billingDay,
                autoGenerateInvoices = autoGenerateInvoices,
                bankName = bankName,
                bankAccountNumber = bankAccountNumber,
                bankAccountName = bankAccountName
            )
        ).toDomain()
    }

    suspend fun updateHouse(
        id: Long,
        name: String,
        address: String,
        contactPhone: String,
        electricRate: Long,
        waterRate: Long,
        serviceFee: Long,
        electricTiers: String = "",
        waterTiers: String = "",
        billingDay: Int = 1,
        autoGenerateInvoices: Boolean = true,
        bankName: String = "",
        bankAccountNumber: String = "",
        bankAccountName: String = ""
    ): AppResult<BoardingHouse> = executeAuthenticatedCall {
        apiClient.authedApi().updateHouse(
            id = id,
            request = BoardingHouseUpsertRequest(
                name = name,
                address = address,
                contactPhone = contactPhone,
                electricRate = electricRate,
                waterRate = waterRate,
                serviceFee = serviceFee,
                electricTiers = electricTiers,
                waterTiers = waterTiers,
                billingDay = billingDay,
                autoGenerateInvoices = autoGenerateInvoices,
                bankName = bankName,
                bankAccountNumber = bankAccountNumber,
                bankAccountName = bankAccountName
            )
        ).toDomain()
    }

    suspend fun deleteHouse(id: Long): AppResult<Unit> = executeAuthenticatedCall {
        ensureSuccess(apiClient.authedApi().deleteHouse(id))
    }

    suspend fun getDashboardStats(houseId: Long? = null): AppResult<DashboardStats> = executeCachedRead(
        cacheKey = OfflineCacheStore.KEY_DASHBOARD,
        networkCall = {
            val dto = apiClient.authedApi().getLandlordDashboard(houseId)
            dto to dto.toDomain()
        },
        serialize = { gson.toJson(it) },
        deserialize = { json -> gson.fromJson(json, DashboardStatsDto::class.java)?.toDomain() }
    )

    // ==================== LANDLORD ROOMS & QR INVITES ====================

    suspend fun getRooms(houseId: Long? = null): AppResult<List<Room>> = executeCachedRead(
        cacheKey = OfflineCacheStore.KEY_ROOMS,
        networkCall = {
            val dtos = apiClient.authedApi().getRooms(houseId)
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
        description: String = "",
        houseId: Long = 0L
    ): AppResult<Room> = executeAuthenticatedCall {
        apiClient.authedApi().createRoom(
            RoomUpsertRequest(
                name = name,
                price = price,
                area = area,
                status = status,
                description = description,
                houseId = houseId
            )
        ).toDomain()
    }

    suspend fun updateRoom(
        id: Long,
        name: String,
        price: Long,
        area: Double,
        status: Int,
        description: String = "",
        houseId: Long = 0L
    ): AppResult<Room> = executeAuthenticatedCall {
        apiClient.authedApi().updateRoom(
            id = id,
            request = RoomUpsertRequest(
                name = name,
                price = price,
                area = area,
                status = status,
                description = description,
                houseId = houseId
            )
        ).toDomain()
    }

    suspend fun deleteRoom(id: Long): AppResult<Unit> = executeAuthenticatedCall {
        ensureSuccess(apiClient.authedApi().deleteRoom(id))
    }

    suspend fun checkoutRoom(id: Long): AppResult<Room> = executeAuthenticatedCall {
        apiClient.authedApi().checkoutRoom(id).toDomain()
    }

    suspend fun createRoomInvite(
        roomId: Long,
        ttlMinutes: Int = 1440,
        maxUses: Int = 1
    ): AppResult<RoomInvite> = executeAuthenticatedCall {
        apiClient.authedApi().createRoomInvite(
            roomId = roomId,
            request = CreateInviteRequest(ttlMinutes = ttlMinutes, maxUses = maxUses)
        ).toDomain()
    }

    suspend fun revokeRoomInvites(roomId: Long): AppResult<Unit> = executeAuthenticatedCall {
        ensureSuccess(apiClient.authedApi().revokeRoomInvites(roomId))
    }

    suspend fun getJoinRequests(
        houseId: Long? = null,
        status: String? = "PENDING"
    ): AppResult<List<JoinRequest>> = executeAuthenticatedCall {
        apiClient.authedApi().getJoinRequests(houseId = houseId, status = status).map { it.toDomain() }
    }

    /** Giải mã CCCD của yêu cầu vào phòng — tuyệt đối không lưu cache cục bộ. */
    suspend fun getJoinRequestDetail(id: Long): AppResult<JoinRequest> = executeAuthenticatedCall {
        apiClient.authedApi().getJoinRequestDetail(id).toDomain()
    }

    suspend fun approveJoinRequest(
        id: Long,
        startDate: String,
        deposit: Long
    ): AppResult<Tenant> = executeAuthenticatedCall {
        apiClient.authedApi().approveJoinRequest(
            id = id,
            request = ApproveJoinRequest(startDate = startDate.trim(), deposit = deposit)
        ).toDomain()
    }

    suspend fun rejectJoinRequest(id: Long, reason: String): AppResult<JoinRequest> =
        executeAuthenticatedCall {
            apiClient.authedApi().rejectJoinRequest(id, RejectJoinRequest(reason.trim())).toDomain()
        }

    // ==================== LANDLORD TENANTS ====================

    suspend fun getTenants(houseId: Long? = null): AppResult<List<Tenant>> = executeCachedRead(
        cacheKey = OfflineCacheStore.KEY_TENANTS_MASKED,
        networkCall = {
            val dtos = apiClient.authedApi().getTenants(houseId).map { sanitizeTenantForCache(it) }
            dtos to dtos.map { it.toDomain() }
        },
        serialize = { gson.toJson(it) },
        deserialize = { json ->
            gson.fromJson(json, Array<TenantDto>::class.java)?.map { it.toDomain() }
        }
    )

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
        deposit: Long
    ): AppResult<Tenant> = executeAuthenticatedCall {
        apiClient.authedApi().createTenant(
            TenantUpsertRequest(
                fullName = fullName,
                phone = phone,
                idCard = idCard,
                hometown = hometown,
                roomId = roomId,
                startDate = startDate,
                deposit = deposit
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
        deposit: Long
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
                deposit = deposit
            )
        ).toDomain()
    }

    suspend fun deleteTenant(id: Long): AppResult<Unit> = executeAuthenticatedCall {
        ensureSuccess(apiClient.authedApi().deleteTenant(id))
    }

    // ==================== LANDLORD INVOICES ====================

    suspend fun getInvoices(houseId: Long? = null): AppResult<List<Invoice>> = executeCachedRead(
        cacheKey = OfflineCacheStore.KEY_INVOICES,
        networkCall = {
            val dtos = apiClient.authedApi().getInvoices(houseId)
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

    suspend fun generateDraftInvoices(
        monthYear: String = "",
        houseId: Long? = null
    ): AppResult<GenerateDraftInvoicesResponseDto> =
        executeAuthenticatedCall {
            apiClient.authedApi().generateDraftInvoices(GenerateDraftInvoicesRequest(monthYear, houseId))
        }

    suspend fun batchPublishInvoices(items: List<BatchPublishItemRequest>): AppResult<List<Invoice>> =
        executeAuthenticatedCall {
            apiClient.authedApi().batchPublishInvoices(BatchPublishInvoicesRequest(items)).map { it.toDomain() }
        }

    suspend fun publishSingleInvoice(
        invoiceId: Long,
        newElectric: Int? = null,
        newWater: Int? = null
    ): AppResult<Invoice> =
        executeAuthenticatedCall {
            apiClient.authedApi().publishSingleInvoice(
                id = invoiceId,
                request = PublishSingleInvoiceRequest(newElectric, newWater)
            ).toDomain()
        }

    // ==================== INTERNAL EXECUTION HELPERS ====================

    private fun ensureSuccess(response: Response<Unit>) {
        if (!response.isSuccessful) {
            throw HttpException(response)
        }
    }

    // ==================== CHATBOX ====================

    suspend fun getChatThreads(): AppResult<List<ChatThread>> =
        executeAuthenticatedCall { apiClient.authedApi().getChatThreads().map { it.toDomain() } }

    suspend fun createOrGetChatThread(
        roomId: Long? = null,
        tenantUserId: Long? = null
    ): AppResult<ChatThread> =
        executeAuthenticatedCall {
            apiClient.authedApi().createOrGetChatThread(CreateChatThreadRequest(roomId, tenantUserId)).toDomain()
        }

    suspend fun getChatMessages(threadId: Long, afterId: Long = 0L): AppResult<List<ChatMessage>> =
        executeAuthenticatedCall {
            apiClient.authedApi().getChatMessages(threadId, afterId).map { it.toDomain() }
        }

    suspend fun sendChatMessage(
        threadId: Long,
        content: String,
        messageType: String = "TEXT"
    ): AppResult<ChatMessage> =
        executeAuthenticatedCall {
            apiClient.authedApi().sendChatMessage(threadId, SendChatMessageRequest(content, messageType)).toDomain()
        }

    suspend fun markChatThreadRead(threadId: Long): AppResult<Unit> =
        executeAuthenticatedCall {
            ensureSuccess(apiClient.authedApi().markChatThreadRead(threadId))
        }

    private fun sanitizeTenantForCache(dto: TenantDto): TenantDto =
        dto.copy(idCard = OfflineCacheStore.maskIdCardForCache(dto.idCard))

    private fun sanitizeJoinRequestForCache(dto: JoinRequestDto): JoinRequestDto =
        dto.copy(idCard = OfflineCacheStore.maskIdCardForCache(dto.idCard))

    private fun sanitizePortalForCache(dto: TenantPortalDto): TenantPortalDto =
        dto.copy(
            myTenantProfile = dto.myTenantProfile?.let { sanitizeTenantForCache(it) },
            pendingJoinRequest = dto.pendingJoinRequest?.let { sanitizeJoinRequestForCache(it) }
        )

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
            err
        } catch (e: SSLException) {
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
