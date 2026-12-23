package com.example.quanlyphongtro.remote

import com.example.quanlyphongtro.model.AuditLog
import com.example.quanlyphongtro.model.BankAccount
import com.example.quanlyphongtro.model.BillingSettings
import com.example.quanlyphongtro.model.ChatMessage
import com.example.quanlyphongtro.model.ChatPage
import com.example.quanlyphongtro.model.DashboardStats
import com.example.quanlyphongtro.model.Invoice
import com.example.quanlyphongtro.model.InvoicePayment
import com.example.quanlyphongtro.model.IssuedInvoice
import com.example.quanlyphongtro.model.Room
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
// Mọi tham số đều có giá trị mặc định để Kotlin sinh constructor không tham số cho Gson,
// đảm bảo tương thích khi Backend (kotlinx.serialization encodeDefaults = false) bỏ qua trường mặc định.

data class UserDto(
    val id: Long = 0L,
    val username: String = "",
    val fullName: String = "",
    val phone: String = "",
    val role: String = UserAccount.ROLE_USER,
    val roomId: Long? = null,
    val roomName: String? = null,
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

data class RoomDto(
    val id: Long = 0L,
    val name: String = "",
    val price: Long = 0L,
    val area: Double = 0.0,
    val status: Int = Room.STATUS_AVAILABLE,
    val description: String = "",
    val tenantName: String? = null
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
    val endedDate: String? = null,
    val paymentDueDay: Int? = null,
    val unreadMessages: Int = 0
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
    val isPaid: Boolean = false,
    val createdDate: String = "",
    val paymentMethod: String? = null,
    val paidAt: String? = null,
    val dueDate: String? = null,
    val overdueDays: Int = 0,
    val issuedAt: String? = null,
    val payment: InvoicePaymentDto? = null
)

data class InvoicePaymentDto(
    val bankBin: String = "",
    val accountNumber: String = "",
    val accountName: String = "",
    val transferNote: String = "",
    val qrPayload: String = ""
)

data class BankAccountDto(
    val bankBin: String = "",
    val accountNumber: String = "",
    val accountName: String = ""
)

data class IssueInvoiceResponse(
    val invoice: InvoiceDto = InvoiceDto(),
    val notified: List<String> = emptyList(),
    val notNotified: List<String> = emptyList()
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
    val hasPreviousInvoice: Boolean = false,
    val dueDate: String? = null
)

data class BillingSettingsDto(
    val electricRate: Long = 0L,
    val waterRate: Long = 0L,
    val serviceFee: Long = 0L,
    val landlordPhone: String = "",
    val electricTiers: String = "",
    val waterTiers: String = ""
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
    val activeUsers: Int = 0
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

data class TenantPortalDto(
    val user: UserDto = UserDto(),
    val myRoom: RoomDto? = null,
    val myTenantProfile: TenantDto? = null,
    val myInvoices: List<InvoiceDto> = emptyList(),
    val availableRooms: List<RoomDto> = emptyList(),
    val landlordPhone: String = "",
    val unreadMessages: Int = 0
)

data class TenantPortalData(
    val user: UserAccount,
    val myRoom: Room?,
    val myTenantProfile: Tenant?,
    val myInvoices: List<Invoice>,
    val availableRooms: List<Room>,
    val landlordPhone: String,
    val unreadMessages: Int = 0
)

data class ChatMessageDto(
    val id: Long = 0L,
    val fromLandlord: Boolean = false,
    val body: String = "",
    val sentAt: String = ""
)

data class ChatPageDto(
    val messages: List<ChatMessageDto> = emptyList(),
    val canSend: Boolean = false,
    val tenantHasAccount: Boolean = false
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

data class RoomUpsertRequest(
    val name: String,
    val price: Long,
    val area: Double,
    val status: Int = Room.STATUS_AVAILABLE,
    val description: String = ""
)

data class TenantUpsertRequest(
    val fullName: String,
    val phone: String,
    val idCard: String,
    val hometown: String = "",
    val roomId: Long,
    val startDate: String,
    val deposit: Long = 0L,
    val paymentDueDay: Int? = null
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

data class AdminCreateUserRequest(
    val username: String,
    val password: String,
    val fullName: String,
    val phone: String,
    val role: String = UserAccount.ROLE_USER,
    val roomId: Long? = null,
    val isActive: Boolean = true
)

data class AdminUpdateUserRequest(
    val fullName: String,
    val phone: String,
    val role: String,
    val roomId: Long? = null,
    val isActive: Boolean = true
)

data class AdminResetPasswordRequest(
    val newPassword: String
)

data class ToggleActiveRequest(
    val isActive: Boolean
)

data class SendChatRequest(
    val body: String
)

data class ChatReadRequest(
    val upToId: Long
)

// ==================== DTO -> DOMAIN MAPPERS ====================

private fun safeString(value: String?): String = value ?: ""

fun UserDto.toDomain(): UserAccount = UserAccount(
    id = id,
    username = safeString(username),
    passwordHash = "",
    fullName = safeString(fullName),
    phone = safeString(phone),
    role = safeString(role).ifBlank { UserAccount.ROLE_USER },
    roomId = roomId,
    roomName = roomName,
    isActive = isActive,
    createdAt = safeString(createdAt),
    mustChangePassword = mustChangePassword
)

fun RoomDto.toDomain(): Room = Room(
    id = id,
    name = safeString(name),
    price = price,
    area = area,
    status = status,
    description = safeString(description),
    tenantName = tenantName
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
    endedDate = endedDate,
    paymentDueDay = paymentDueDay,
    unreadMessages = unreadMessages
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
    isPaid = isPaid,
    createdDate = safeString(createdDate),
    paymentMethod = paymentMethod,
    paidAt = paidAt,
    dueDate = dueDate,
    overdueDays = overdueDays,
    issuedAt = issuedAt,
    payment = payment?.toDomain()
)

fun InvoicePaymentDto.toDomain(): InvoicePayment = InvoicePayment(
    bankBin = safeString(bankBin),
    accountNumber = safeString(accountNumber),
    accountName = safeString(accountName),
    transferNote = safeString(transferNote),
    qrPayload = safeString(qrPayload)
)

fun BankAccountDto.toDomain(): BankAccount = BankAccount(
    bankBin = safeString(bankBin),
    accountNumber = safeString(accountNumber),
    accountName = safeString(accountName)
)

fun IssueInvoiceResponse.toDomain(): IssuedInvoice = IssuedInvoice(
    invoice = invoice.toDomain(),
    notified = (notified as List<String>?).orEmpty(),
    notNotified = (notNotified as List<String>?).orEmpty()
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
    activeUsers = activeUsers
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

fun TenantPortalDto.toDomain(): TenantPortalData {
    val invoices: List<InvoiceDto>? = myInvoices
    val rooms: List<RoomDto>? = availableRooms
    return TenantPortalData(
        user = (user as UserDto?)?.toDomain() ?: UserDto().toDomain(),
        myRoom = myRoom?.toDomain(),
        myTenantProfile = myTenantProfile?.toDomain(),
        myInvoices = invoices.orEmpty().map { it.toDomain() },
        availableRooms = rooms.orEmpty().map { it.toDomain() },
        landlordPhone = safeString(landlordPhone),
        unreadMessages = unreadMessages
    )
}

fun ChatMessageDto.toDomain(): ChatMessage = ChatMessage(
    id = id,
    fromLandlord = fromLandlord,
    body = safeString(body),
    sentAt = safeString(sentAt)
)

fun ChatPageDto.toDomain(): ChatPage = ChatPage(
    messages = (messages as List<ChatMessageDto>?).orEmpty().map { it.toDomain() },
    canSend = canSend,
    tenantHasAccount = tenantHasAccount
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

    // ---- Portal & Shared ----
    @GET("me/portal")
    suspend fun getTenantPortal(): TenantPortalDto

    @GET("rooms/available")
    suspend fun getAvailableRooms(): List<RoomDto>

    @GET("settings/public")
    suspend fun getPublicSettings(): BillingSettingsDto

    // ---- Chat ----
    @GET("me/chat")
    suspend fun getMyChat(@Query("after") after: Long?, @Query("before") before: Long?): ChatPageDto

    @POST("me/chat")
    suspend fun sendMyChat(@Body request: SendChatRequest): ChatMessageDto

    @POST("me/chat/read")
    suspend fun markMyChatRead(@Body request: ChatReadRequest): Response<Unit>

    @GET("admin/tenants/{id}/chat")
    suspend fun getTenantChat(@Path("id") tenantId: Long, @Query("after") after: Long?, @Query("before") before: Long?): ChatPageDto

    @POST("admin/tenants/{id}/chat")
    suspend fun sendTenantChat(@Path("id") tenantId: Long, @Body request: SendChatRequest): ChatMessageDto

    @POST("admin/tenants/{id}/chat/read")
    suspend fun markTenantChatRead(@Path("id") tenantId: Long, @Body request: ChatReadRequest): Response<Unit>

    // ---- Admin Rooms ----
    @GET("admin/rooms")
    suspend fun getRooms(): List<RoomDto>

    @POST("admin/rooms")
    suspend fun createRoom(@Body request: RoomUpsertRequest): RoomDto

    @PUT("admin/rooms/{id}")
    suspend fun updateRoom(@Path("id") id: Long, @Body request: RoomUpsertRequest): RoomDto

    @DELETE("admin/rooms/{id}")
    suspend fun deleteRoom(@Path("id") id: Long): Response<Unit>

    @POST("admin/rooms/{id}/checkout")
    suspend fun checkoutRoom(@Path("id") id: Long): RoomDto

    // ---- Admin Tenants ----
    @GET("admin/tenants")
    suspend fun getTenants(): List<TenantDto>

    @GET("admin/tenants/former")
    suspend fun getFormerTenants(): List<TenantDto>

    @GET("admin/tenants/{id}")
    suspend fun getTenantDetail(@Path("id") id: Long): TenantDto

    @POST("admin/tenants")
    suspend fun createTenant(@Body request: TenantUpsertRequest): TenantDto

    @PUT("admin/tenants/{id}")
    suspend fun updateTenant(@Path("id") id: Long, @Body request: TenantUpsertRequest): TenantDto

    @DELETE("admin/tenants/{id}")
    suspend fun deleteTenant(@Path("id") id: Long): Response<Unit>

    // ---- Admin Invoices ----
    @GET("admin/invoices")
    suspend fun getInvoices(): List<InvoiceDto>

    @POST("admin/invoices/preview")
    suspend fun previewInvoice(@Body request: InvoicePreviewRequest): InvoicePreviewDto

    @POST("admin/invoices")
    suspend fun createInvoice(@Body request: CreateInvoiceRequest): InvoiceDto

    @PATCH("admin/invoices/{id}/readings")
    suspend fun updateInvoiceReadings(@Path("id") id: Long, @Body request: UpdateReadingsRequest): InvoiceDto

    @POST("admin/invoices/{id}/issue")
    suspend fun issueInvoice(@Path("id") id: Long): IssueInvoiceResponse

    @POST("admin/invoices/{id}/manual-payment")
    suspend fun confirmManualPayment(@Path("id") id: Long, @Body request: ReasonRequest): InvoiceDto

    @POST("admin/invoices/{id}/revert-manual-payment")
    suspend fun revertManualPayment(@Path("id") id: Long, @Body request: ReasonRequest): InvoiceDto

    @HTTP(method = "DELETE", path = "admin/invoices/{id}", hasBody = true)
    suspend fun deleteInvoice(@Path("id") id: Long, @Body request: ReasonRequest): Response<Unit>

    // ---- Admin Users / Settings / Dashboard / Audit ----
    @GET("admin/users")
    suspend fun getUsers(): List<UserDto>

    @POST("admin/users")
    suspend fun createUser(@Body request: AdminCreateUserRequest): UserDto

    @PUT("admin/users/{id}")
    suspend fun updateUser(@Path("id") id: Long, @Body request: AdminUpdateUserRequest): UserDto

    @POST("admin/users/{id}/reset-password")
    suspend fun resetUserPassword(@Path("id") id: Long, @Body request: AdminResetPasswordRequest): UserDto

    @PATCH("admin/users/{id}/active")
    suspend fun toggleUserActive(@Path("id") id: Long, @Body request: ToggleActiveRequest): UserDto

    @DELETE("admin/users/{id}")
    suspend fun deleteUser(@Path("id") id: Long): Response<Unit>

    @GET("admin/settings")
    suspend fun getSettings(): BillingSettingsDto

    @PUT("admin/settings")
    suspend fun updateSettings(@Body request: BillingSettingsDto): BillingSettingsDto

    @GET("admin/settings/bank-account")
    suspend fun getBankAccount(): BankAccountDto

    @PUT("admin/settings/bank-account")
    suspend fun updateBankAccount(@Body request: BankAccountDto): BankAccountDto

    @GET("admin/dashboard")
    suspend fun getDashboardStats(): DashboardStatsDto

    @GET("admin/audit-logs")
    suspend fun getAuditLogs(@Query("limit") limit: Int = 200): List<AuditLogDto>
}
