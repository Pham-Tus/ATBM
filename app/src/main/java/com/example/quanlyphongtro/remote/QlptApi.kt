package com.example.quanlyphongtro.remote

import com.example.quanlyphongtro.model.AuditLog
import com.example.quanlyphongtro.model.BillingSettings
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
import retrofit2.Call
import retrofit2.Response
import retrofit2.http.Body
import retrofit2.http.DELETE
import retrofit2.http.GET
import retrofit2.http.HTTP
import retrofit2.http.PATCH
import retrofit2.http.POST
import retrofit2.http.PUT
import retrofit2.http.Path
import retrofit2.http.Query

// ==================== RESPONSE DTOS ====================

data class UserDto(
    val id: Long = 0L,
    val username: String = "",
    val fullName: String = "",
    val phone: String = "",
    val role: String = UserAccount.ROLE_TENANT,
    val roomId: Long? = null,
    val roomName: String? = null,
    val houseName: String? = null,
    val isActive: Boolean = true,
    val createdAt: String = "",
    val mustChangePassword: Boolean = false
)

data class AuthResponse(
    val accessToken: String = "",
    val refreshToken: String = "",
    val expiresInSeconds: Long = 0L,
    val user: UserDto = UserDto()
)

data class ErrorResponse(
    val error: String? = null,
    val message: String? = null,
    val retryAfterSeconds: Long? = null
)

data class BoardingHouseDto(
    val id: Long = 0L,
    val landlordId: Long = 0L,
    val name: String = "",
    val address: String = "",
    val contactPhone: String = "",
    val electricRate: Long = 3500L,
    val waterRate: Long = 15000L,
    val serviceFee: Long = 100000L,
    val electricTiers: String = "",
    val waterTiers: String = "",
    val billingDay: Int = 1,
    val autoGenerateInvoices: Boolean = true,
    val bankName: String = "",
    val bankAccountNumber: String = "",
    val bankAccountName: String = "",
    val bankBin: String = "",
    val totalRooms: Int = 0,
    val occupiedRooms: Int = 0,
    val availableRooms: Int = 0,
    val createdAt: String = ""
)

data class RoomDto(
    val id: Long = 0L,
    val name: String = "",
    val price: Long = 0L,
    val area: Double = 0.0,
    val status: Int = Room.STATUS_AVAILABLE,
    val description: String = "",
    val tenantName: String? = null,
    val houseId: Long = 0L,
    val houseName: String = ""
)

data class TenantDto(
    val id: Long = 0L,
    val fullName: String = "",
    val phone: String = "",
    val idCard: String = "",
    val hometown: String = "",
    val roomId: Long = 0L,
    val roomName: String = "",
    val startDate: String = "",
    val deposit: Long = 0L,
    val houseId: Long = 0L,
    val houseName: String = "",
    val userId: Long? = null
)

data class InvoiceDto(
    val id: Long = 0L,
    val roomId: Long = 0L,
    val roomName: String = "",
    val tenantName: String = "",
    val monthYear: String = "",
    val roomPrice: Long = 0L,
    val oldElectric: Int = 0,
    val newElectric: Int = 0,
    val electricRate: Long = 0L,
    val oldWater: Int = 0,
    val newWater: Int = 0,
    val waterRate: Long = 0L,
    val serviceFee: Long = 0L,
    val electricCost: Long = 0L,
    val waterCost: Long = 0L,
    val totalAmount: Long = 0L,
    val status: String = Invoice.STATUS_PUBLISHED,
    val isPaid: Boolean = false,
    val createdDate: String = "",
    val paymentMethod: String? = null,
    val paidAt: String? = null,
    val houseId: Long = 0L,
    val houseName: String = ""
)

data class InvoicePreviewDto(
    val roomId: Long = 0L,
    val roomPrice: Long = 0L,
    val oldElectric: Int = 0,
    val newElectric: Int = 0,
    val electricUsage: Int = 0,
    val electricRate: Long = 0L,
    val electricCost: Long = 0L,
    val oldWater: Int = 0,
    val newWater: Int = 0,
    val waterUsage: Int = 0,
    val waterRate: Long = 0L,
    val waterCost: Long = 0L,
    val serviceFee: Long = 0L,
    val totalAmount: Long = 0L,
    val hasPreviousInvoice: Boolean = false
)

data class BillingSettingsDto(
    val electricRate: Long = 0L,
    val waterRate: Long = 0L,
    val serviceFee: Long = 0L,
    val landlordPhone: String = "",
    val electricTiers: String = "",
    val waterTiers: String = "",
    val billingDay: Int = 1,
    val autoGenerateInvoices: Boolean = true,
    val bankName: String = "",
    val bankAccountNumber: String = "",
    val bankAccountName: String = "",
    val bankBin: String = ""
)

data class DashboardStatsDto(
    val totalRooms: Int = 0,
    val availableRooms: Int = 0,
    val occupiedRooms: Int = 0,
    val totalTenants: Int = 0,
    val unpaidInvoices: Int = 0,
    val paidInvoices: Int = 0,
    val unpaidAmount: Long = 0L,
    val paidAmount: Long = 0L,
    val totalDeposit: Long = 0L,
    val totalUsers: Int = 0,
    val adminCount: Int = 0,
    val landlordCount: Int = 0,
    val tenantCount: Int = 0,
    val activeUsers: Int = 0,
    val lockedUsers: Int = 0,
    val totalHouses: Int = 0,
    val pendingJoinRequests: Int = 0
)

data class AuditLogDto(
    val id: Long = 0L,
    val actorId: Long? = null,
    val actorUsername: String = "",
    val action: String = "",
    val entity: String = "",
    val entityId: Long? = null,
    val oldValue: String? = null,
    val newValue: String? = null,
    val reason: String? = null,
    val ip: String? = null,
    val createdAt: String = ""
)

data class RoomInviteCreatedDto(
    val inviteId: Long = 0L,
    val roomId: Long = 0L,
    val roomName: String = "",
    val houseName: String = "",
    val qrPayload: String = "",
    val inviteCode: String = "",
    val codeHint: String = "",
    val expiresAt: String = "",
    val maxUses: Int = 1
)

data class RoomInvitePreviewDto(
    val roomId: Long = 0L,
    val houseId: Long = 0L,
    val houseName: String = "",
    val houseAddress: String = "",
    val roomName: String = "",
    val roomPrice: Long = 0L,
    val roomArea: Double = 0.0,
    val electricRate: Long = 0L,
    val waterRate: Long = 0L,
    val serviceFee: Long = 0L,
    val landlordName: String = "",
    val landlordPhone: String = "",
    val expiresAt: String = ""
)

data class JoinRequestDto(
    val id: Long = 0L,
    val roomId: Long = 0L,
    val roomName: String = "",
    val houseId: Long = 0L,
    val houseName: String = "",
    val tenantUserId: Long = 0L,
    val tenantUsername: String = "",
    val tenantFullName: String = "",
    val tenantPhone: String = "",
    val idCard: String = "",
    val hometown: String = "",
    val note: String = "",
    val status: String = "",
    val rejectionReason: String? = null,
    val createdAt: String = "",
    val reviewedAt: String? = null
)

data class TenantPortalDto(
    val user: UserDto = UserDto(),
    val myHouse: BoardingHouseDto? = null,
    val myRoom: RoomDto? = null,
    val myTenantProfile: TenantDto? = null,
    val myInvoices: List<InvoiceDto> = emptyList(),
    val pendingJoinRequest: JoinRequestDto? = null,
    val availableRooms: List<RoomDto> = emptyList(),
    val landlordPhone: String = ""
)

data class TenantPortalData(
    val user: UserAccount,
    val myHouse: BoardingHouse? = null,
    val myRoom: Room?,
    val myTenantProfile: Tenant?,
    val myInvoices: List<Invoice>,
    val pendingJoinRequest: JoinRequest? = null,
    val availableRooms: List<Room>,
    val landlordPhone: String
)

// ==================== REQUEST DTOS ====================

data class LoginRequest(
    val identifier: String,
    val password: String,
    val rememberMe: Boolean = false
)

data class RegisterRequest(
    val username: String,
    val password: String,
    val fullName: String,
    val phone: String
)

data class RefreshRequest(
    val refreshToken: String
)

data class ChangePasswordRequest(
    val oldPassword: String,
    val newPassword: String,
    val refreshToken: String? = null
)

data class BoardingHouseUpsertRequest(
    val name: String,
    val address: String = "",
    val contactPhone: String = "",
    val electricRate: Long = 3500L,
    val waterRate: Long = 15000L,
    val serviceFee: Long = 100000L,
    val electricTiers: String = "",
    val waterTiers: String = "",
    val billingDay: Int = 1,
    val autoGenerateInvoices: Boolean = true,
    val bankName: String = "",
    val bankAccountNumber: String = "",
    val bankAccountName: String = "",
    val bankBin: String = ""
)

data class RoomUpsertRequest(
    val name: String,
    val price: Long,
    val area: Double,
    val status: Int = Room.STATUS_AVAILABLE,
    val description: String = "",
    val houseId: Long = 0L
)

data class TenantUpsertRequest(
    val fullName: String,
    val phone: String,
    val idCard: String,
    val hometown: String = "",
    val roomId: Long,
    val startDate: String,
    val deposit: Long = 0L
)

data class InvoicePreviewRequest(
    val roomId: Long,
    val newElectric: Int,
    val newWater: Int,
    val initialOldElectric: Int? = null,
    val initialOldWater: Int? = null
)

data class CreateInvoiceRequest(
    val roomId: Long,
    val monthYear: String,
    val newElectric: Int,
    val newWater: Int,
    val initialOldElectric: Int? = null,
    val initialOldWater: Int? = null
)

data class UpdateReadingsRequest(
    val newElectric: Int,
    val newWater: Int,
    val reason: String
)

data class ReasonRequest(
    val reason: String
)

data class CreateInviteRequest(
    val ttlMinutes: Int = 1440,
    val maxUses: Int = 1
)

data class InviteCodeRequest(
    val inviteCode: String
)

data class CreateJoinRequest(
    val inviteCode: String,
    val idCard: String,
    val hometown: String = "",
    val note: String = ""
)

data class ApproveJoinRequest(
    val startDate: String,
    val deposit: Long = 0L
)

data class RejectJoinRequest(
    val reason: String = ""
)

data class ChatThreadDto(
    val id: Long = 0L,
    val houseId: Long = 0L,
    val houseName: String = "",
    val roomId: Long = 0L,
    val roomName: String = "",
    val landlordId: Long = 0L,
    val landlordName: String = "",
    val tenantUserId: Long = 0L,
    val tenantName: String = "",
    val lastMessage: String = "",
    val lastMessageAt: String = "",
    val unreadCount: Int = 0
)

data class ChatMessageDto(
    val id: Long = 0L,
    val threadId: Long = 0L,
    val senderId: Long = 0L,
    val senderRole: String = "",
    val senderName: String = "",
    val messageType: String = "TEXT",
    val content: String = "",
    val isRead: Boolean = false,
    val createdAt: String = ""
)

data class CreateChatThreadRequest(
    val roomId: Long? = null,
    val tenantUserId: Long? = null
)

data class SendChatMessageRequest(
    val content: String,
    val messageType: String = "TEXT"
)

data class GenerateDraftInvoicesRequest(
    val monthYear: String = "",
    val houseId: Long? = null
)

data class GenerateDraftInvoicesResponseDto(
    val monthYear: String = "",
    val createdCount: Int = 0,
    val skippedCount: Int = 0,
    val drafts: List<InvoiceDto> = emptyList()
)

data class BatchPublishItemRequest(
    val invoiceId: Long,
    val newElectric: Int,
    val newWater: Int
)

data class BatchPublishInvoicesRequest(
    val items: List<BatchPublishItemRequest>
)

data class PublishSingleInvoiceRequest(
    val newElectric: Int? = null,
    val newWater: Int? = null
)

// ==================== DTO -> DOMAIN MAPPERS ====================

private fun safeString(value: String?): String = value ?: ""

fun UserDto.toDomain(): UserAccount = UserAccount(
    id = id,
    username = safeString(username),
    passwordHash = "",
    fullName = safeString(fullName),
    phone = safeString(phone),
    role = safeString(role).ifBlank { UserAccount.ROLE_TENANT },
    roomId = roomId,
    roomName = roomName,
    houseName = houseName,
    isActive = isActive,
    createdAt = safeString(createdAt),
    mustChangePassword = mustChangePassword
)

fun BoardingHouseDto.toDomain(): BoardingHouse = BoardingHouse(
    id = id,
    landlordId = landlordId,
    name = safeString(name),
    address = safeString(address),
    contactPhone = safeString(contactPhone),
    electricRate = electricRate,
    waterRate = waterRate,
    serviceFee = serviceFee,
    electricTiers = safeString(electricTiers),
    waterTiers = safeString(waterTiers),
    billingDay = billingDay,
    autoGenerateInvoices = autoGenerateInvoices,
    bankName = safeString(bankName),
    bankAccountNumber = safeString(bankAccountNumber),
    bankAccountName = safeString(bankAccountName),
    bankBin = safeString(bankBin),
    totalRooms = totalRooms,
    occupiedRooms = occupiedRooms,
    availableRooms = availableRooms,
    createdAt = safeString(createdAt)
)

fun RoomDto.toDomain(): Room = Room(
    id = id,
    name = safeString(name),
    price = price,
    area = area,
    status = status,
    description = safeString(description),
    tenantName = tenantName,
    houseId = houseId,
    houseName = safeString(houseName)
)

fun TenantDto.toDomain(): Tenant = Tenant(
    id = id,
    fullName = safeString(fullName),
    phone = safeString(phone),
    idCard = safeString(idCard),
    hometown = safeString(hometown),
    roomId = roomId,
    roomName = safeString(roomName),
    startDate = safeString(startDate),
    deposit = deposit,
    houseId = houseId,
    houseName = safeString(houseName),
    userId = userId
)

fun InvoiceDto.toDomain(): Invoice = Invoice(
    id = id,
    roomId = roomId,
    roomName = safeString(roomName),
    tenantName = safeString(tenantName),
    monthYear = safeString(monthYear),
    roomPrice = roomPrice,
    oldElectric = oldElectric,
    newElectric = newElectric,
    electricRate = electricRate,
    oldWater = oldWater,
    newWater = newWater,
    waterRate = waterRate,
    serviceFee = serviceFee,
    electricCost = electricCost,
    waterCost = waterCost,
    totalAmount = totalAmount,
    status = safeString(status).ifBlank { Invoice.STATUS_PUBLISHED },
    isPaid = isPaid,
    createdDate = safeString(createdDate),
    paymentMethod = paymentMethod,
    paidAt = paidAt,
    houseId = houseId,
    houseName = safeString(houseName)
)

fun BillingSettingsDto.toDomain(): BillingSettings = BillingSettings(
    electricRate = electricRate,
    waterRate = waterRate,
    serviceFee = serviceFee,
    landlordPhone = safeString(landlordPhone),
    electricTiers = safeString(electricTiers),
    waterTiers = safeString(waterTiers)
)

fun BillingSettings.toDto(): BillingSettingsDto = BillingSettingsDto(
    electricRate = electricRate,
    waterRate = waterRate,
    serviceFee = serviceFee,
    landlordPhone = landlordPhone,
    electricTiers = electricTiers,
    waterTiers = waterTiers
)

fun DashboardStatsDto.toDomain(): DashboardStats = DashboardStats(
    totalRooms = totalRooms,
    availableRooms = availableRooms,
    occupiedRooms = occupiedRooms,
    totalTenants = totalTenants,
    unpaidInvoices = unpaidInvoices,
    paidInvoices = paidInvoices,
    unpaidAmount = unpaidAmount,
    paidAmount = paidAmount,
    totalDeposit = totalDeposit,
    totalUsers = totalUsers,
    adminCount = adminCount,
    landlordCount = landlordCount,
    tenantCount = tenantCount,
    activeUsers = activeUsers,
    lockedUsers = lockedUsers,
    totalHouses = totalHouses,
    pendingJoinRequests = pendingJoinRequests
)

fun AuditLogDto.toDomain(): AuditLog = AuditLog(
    id = id,
    actorId = actorId,
    actorUsername = safeString(actorUsername),
    action = safeString(action),
    entity = safeString(entity),
    entityId = entityId,
    oldValue = oldValue,
    newValue = newValue,
    reason = reason,
    createdAt = safeString(createdAt)
)

fun RoomInviteCreatedDto.toDomain(): RoomInvite = RoomInvite(
    inviteId = inviteId,
    roomId = roomId,
    roomName = safeString(roomName),
    houseName = safeString(houseName),
    qrPayload = safeString(qrPayload),
    inviteCode = safeString(inviteCode),
    codeHint = safeString(codeHint),
    expiresAt = safeString(expiresAt),
    maxUses = maxUses
)

fun RoomInvitePreviewDto.toDomain(): RoomInvitePreview = RoomInvitePreview(
    roomId = roomId,
    houseId = houseId,
    houseName = safeString(houseName),
    houseAddress = safeString(houseAddress),
    roomName = safeString(roomName),
    roomPrice = roomPrice,
    roomArea = roomArea,
    electricRate = electricRate,
    waterRate = waterRate,
    serviceFee = serviceFee,
    landlordName = safeString(landlordName),
    landlordPhone = safeString(landlordPhone),
    expiresAt = safeString(expiresAt)
)

fun JoinRequestDto.toDomain(): JoinRequest = JoinRequest(
    id = id,
    roomId = roomId,
    roomName = safeString(roomName),
    houseId = houseId,
    houseName = safeString(houseName),
    tenantUserId = tenantUserId,
    tenantUsername = safeString(tenantUsername),
    tenantFullName = safeString(tenantFullName),
    tenantPhone = safeString(tenantPhone),
    idCard = safeString(idCard),
    hometown = safeString(hometown),
    note = safeString(note),
    status = safeString(status),
    rejectionReason = rejectionReason,
    createdAt = safeString(createdAt),
    reviewedAt = reviewedAt
)

fun TenantPortalDto.toDomain(): TenantPortalData {
    val invoices: List<InvoiceDto>? = myInvoices
    val rooms: List<RoomDto>? = availableRooms
    return TenantPortalData(
        user = (user as UserDto?)?.toDomain() ?: UserDto().toDomain(),
        myHouse = myHouse?.toDomain(),
        myRoom = myRoom?.toDomain(),
        myTenantProfile = myTenantProfile?.toDomain(),
        myInvoices = invoices.orEmpty().map { it.toDomain() },
        pendingJoinRequest = pendingJoinRequest?.toDomain(),
        availableRooms = rooms.orEmpty().map { it.toDomain() },
        landlordPhone = safeString(landlordPhone)
    )
}

fun ChatThreadDto.toDomain(): ChatThread = ChatThread(
    id = id,
    houseId = houseId,
    houseName = safeString(houseName),
    roomId = roomId,
    roomName = safeString(roomName),
    landlordId = landlordId,
    landlordName = safeString(landlordName),
    tenantUserId = tenantUserId,
    tenantName = safeString(tenantName),
    lastMessage = safeString(lastMessage),
    lastMessageAt = safeString(lastMessageAt),
    unreadCount = unreadCount
)

fun ChatMessageDto.toDomain(): ChatMessage = ChatMessage(
    id = id,
    threadId = threadId,
    senderId = senderId,
    senderRole = safeString(senderRole),
    senderName = safeString(senderName),
    messageType = safeString(messageType).ifBlank { "TEXT" },
    content = safeString(content),
    isRead = isRead,
    createdAt = safeString(createdAt)
)

// ==================== RETROFIT API INTERFACE ====================

interface QlptApi {

    // ---- Auth ----
    @POST("auth/login")
    suspend fun login(@Body request: LoginRequest): AuthResponse

    @POST("auth/register")
    suspend fun register(@Body request: RegisterRequest): AuthResponse

    @POST("auth/refresh")
    fun refreshBlocking(@Body request: RefreshRequest): Call<AuthResponse>

    @POST("auth/logout")
    suspend fun logout(@Body request: RefreshRequest): Response<Unit>

    @GET("auth/me")
    suspend fun me(): UserDto

    @POST("auth/change-password")
    suspend fun changePassword(@Body request: ChangePasswordRequest): UserDto

    // ---- Tenant Portal & QR Join ----
    @GET("me/portal")
    suspend fun getTenantPortal(): TenantPortalDto

    @POST("me/join-requests/preview")
    suspend fun previewRoomInvite(@Body request: InviteCodeRequest): RoomInvitePreviewDto

    @POST("me/join-requests")
    suspend fun submitJoinRequest(@Body request: CreateJoinRequest): JoinRequestDto

    @DELETE("me/join-requests/{id}")
    suspend fun cancelJoinRequest(@Path("id") id: Long): Response<Unit>

    // ---- Landlord Boarding Houses & Dashboard ----
    @GET("landlord/houses")
    suspend fun getHouses(): List<BoardingHouseDto>

    @POST("landlord/houses")
    suspend fun createHouse(@Body request: BoardingHouseUpsertRequest): BoardingHouseDto

    @PUT("landlord/houses/{id}")
    suspend fun updateHouse(@Path("id") id: Long, @Body request: BoardingHouseUpsertRequest): BoardingHouseDto

    @DELETE("landlord/houses/{id}")
    suspend fun deleteHouse(@Path("id") id: Long): Response<Unit>

    @GET("landlord/dashboard")
    suspend fun getLandlordDashboard(@Query("houseId") houseId: Long? = null): DashboardStatsDto

    // ---- Landlord Rooms & QR Invites ----
    @GET("landlord/rooms")
    suspend fun getRooms(@Query("houseId") houseId: Long? = null): List<RoomDto>

    @POST("landlord/rooms")
    suspend fun createRoom(@Body request: RoomUpsertRequest): RoomDto

    @PUT("landlord/rooms/{id}")
    suspend fun updateRoom(@Path("id") id: Long, @Body request: RoomUpsertRequest): RoomDto

    @DELETE("landlord/rooms/{id}")
    suspend fun deleteRoom(@Path("id") id: Long): Response<Unit>

    @POST("landlord/rooms/{id}/checkout")
    suspend fun checkoutRoom(@Path("id") id: Long): RoomDto

    @POST("landlord/rooms/{id}/invites")
    suspend fun createRoomInvite(@Path("id") roomId: Long, @Body request: CreateInviteRequest): RoomInviteCreatedDto

    @DELETE("landlord/rooms/{id}/invites")
    suspend fun revokeRoomInvites(@Path("id") roomId: Long): Response<Unit>

    // ---- Landlord Join Requests ----
    @GET("landlord/join-requests")
    suspend fun getJoinRequests(
        @Query("houseId") houseId: Long? = null,
        @Query("status") status: String? = "PENDING"
    ): List<JoinRequestDto>

    @GET("landlord/join-requests/{id}")
    suspend fun getJoinRequestDetail(@Path("id") id: Long): JoinRequestDto

    @POST("landlord/join-requests/{id}/approve")
    suspend fun approveJoinRequest(@Path("id") id: Long, @Body request: ApproveJoinRequest): TenantDto

    @POST("landlord/join-requests/{id}/reject")
    suspend fun rejectJoinRequest(@Path("id") id: Long, @Body request: RejectJoinRequest): JoinRequestDto

    // ---- Landlord Tenants ----
    @GET("landlord/tenants")
    suspend fun getTenants(@Query("houseId") houseId: Long? = null): List<TenantDto>

    @GET("landlord/tenants/{id}")
    suspend fun getTenantDetail(@Path("id") id: Long): TenantDto

    @POST("landlord/tenants")
    suspend fun createTenant(@Body request: TenantUpsertRequest): TenantDto

    @PUT("landlord/tenants/{id}")
    suspend fun updateTenant(@Path("id") id: Long, @Body request: TenantUpsertRequest): TenantDto

    @DELETE("landlord/tenants/{id}")
    suspend fun deleteTenant(@Path("id") id: Long): Response<Unit>

    // ---- Landlord Invoices ----
    @GET("landlord/invoices")
    suspend fun getInvoices(@Query("houseId") houseId: Long? = null): List<InvoiceDto>

    @POST("landlord/invoices/preview")
    suspend fun previewInvoice(@Body request: InvoicePreviewRequest): InvoicePreviewDto

    @POST("landlord/invoices")
    suspend fun createInvoice(@Body request: CreateInvoiceRequest): InvoiceDto

    @POST("landlord/invoices/generate-drafts")
    suspend fun generateDraftInvoices(@Body request: GenerateDraftInvoicesRequest): GenerateDraftInvoicesResponseDto

    @POST("landlord/invoices/batch-publish")
    suspend fun batchPublishInvoices(@Body request: BatchPublishInvoicesRequest): List<InvoiceDto>

    @POST("landlord/invoices/{id}/publish")
    suspend fun publishSingleInvoice(
        @Path("id") id: Long,
        @Body request: PublishSingleInvoiceRequest
    ): InvoiceDto

    @PATCH("landlord/invoices/{id}/readings")
    suspend fun updateInvoiceReadings(@Path("id") id: Long, @Body request: UpdateReadingsRequest): InvoiceDto

    @POST("landlord/invoices/{id}/manual-payment")
    suspend fun confirmManualPayment(@Path("id") id: Long, @Body request: ReasonRequest): InvoiceDto

    @POST("landlord/invoices/{id}/revert-manual-payment")
    suspend fun revertManualPayment(@Path("id") id: Long, @Body request: ReasonRequest): InvoiceDto

    @HTTP(method = "DELETE", path = "landlord/invoices/{id}", hasBody = true)
    suspend fun deleteInvoice(@Path("id") id: Long, @Body request: ReasonRequest): Response<Unit>

    // ---- Chatbox ----
    @GET("chat/threads")
    suspend fun getChatThreads(): List<ChatThreadDto>

    @POST("chat/threads")
    suspend fun createOrGetChatThread(@Body request: CreateChatThreadRequest): ChatThreadDto

    @GET("chat/threads/{id}/messages")
    suspend fun getChatMessages(
        @Path("id") threadId: Long,
        @Query("afterId") afterId: Long = 0L
    ): List<ChatMessageDto>

    @POST("chat/threads/{id}/messages")
    suspend fun sendChatMessage(
        @Path("id") threadId: Long,
        @Body request: SendChatMessageRequest
    ): ChatMessageDto

    @POST("chat/threads/{id}/read")
    suspend fun markChatThreadRead(@Path("id") threadId: Long): Response<Unit>
}
