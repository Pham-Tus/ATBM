package vn.qlpt.model

import kotlinx.serialization.Serializable

// ==================== CORE ENTITY DTOS ====================

@Serializable
data class UserDto(
    val id: Long,
    val username: String,
    val fullName: String,
    val phone: String,
    val role: String,
    val roomId: Long? = null,
    val roomName: String? = null,
    val houseName: String? = null,
    val isActive: Boolean = true,
    val createdAt: String = "",
    val mustChangePassword: Boolean = false
)

@Serializable
data class AuthResponse(
    val accessToken: String,
    val refreshToken: String,
    val expiresInSeconds: Long,
    val user: UserDto
)

@Serializable
data class ErrorResponse(
    val error: String,
    val message: String? = null,
    val retryAfterSeconds: Long? = null
)

@Serializable
data class BoardingHouseDto(
    val id: Long,
    val landlordId: Long,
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
    val bankBin: String = "",
    val totalRooms: Int = 0,
    val occupiedRooms: Int = 0,
    val availableRooms: Int = 0,
    val createdAt: String = ""
)

@Serializable
data class RoomDto(
    val id: Long,
    val name: String,
    val price: Long,
    val area: Double,
    val status: Int,
    val description: String = "",
    val tenantName: String? = null,
    val houseId: Long = 0L,
    val houseName: String = ""
)

@Serializable
data class TenantDto(
    val id: Long,
    val fullName: String,
    val phone: String,
    val idCard: String,
    val hometown: String = "",
    val roomId: Long,
    val roomName: String = "",
    val startDate: String,
    val deposit: Long = 0L,
    val houseId: Long = 0L,
    val houseName: String = "",
    val userId: Long? = null
)

@Serializable
data class InvoiceDto(
    val id: Long,
    val roomId: Long,
    val roomName: String = "",
    val tenantName: String = "",
    val monthYear: String,
    val roomPrice: Long,
    val oldElectric: Int,
    val newElectric: Int,
    val electricRate: Long,
    val oldWater: Int,
    val newWater: Int,
    val waterRate: Long,
    val serviceFee: Long,
    val electricCost: Long,
    val waterCost: Long,
    val totalAmount: Long,
    val status: String = "PUBLISHED",
    val isPaid: Boolean,
    val createdDate: String = "",
    val paymentMethod: String? = null,
    val paidAt: String? = null,
    val houseId: Long = 0L,
    val houseName: String = ""
)

@Serializable
data class InvoicePreviewDto(
    val roomId: Long,
    val roomPrice: Long,
    val oldElectric: Int,
    val newElectric: Int,
    val electricUsage: Int,
    val electricRate: Long,
    val electricCost: Long,
    val oldWater: Int,
    val newWater: Int,
    val waterUsage: Int,
    val waterRate: Long,
    val waterCost: Long,
    val serviceFee: Long,
    val totalAmount: Long,
    val hasPreviousInvoice: Boolean = false
)

@Serializable
data class BillingSettingsDto(
    val electricRate: Long,
    val waterRate: Long,
    val serviceFee: Long,
    val landlordPhone: String,
    val electricTiers: String = "",
    val waterTiers: String = "",
    val billingDay: Int = 1,
    val autoGenerateInvoices: Boolean = true,
    val bankName: String = "",
    val bankAccountNumber: String = "",
    val bankAccountName: String = "",
    val bankBin: String = ""
)

typealias BillingSettingsRequest = BillingSettingsDto

@Serializable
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
    val pendingJoinRequests: Int = 0,
    val totalAuditLogs: Int = 0
)

typealias AdminDashboardStatsDto = DashboardStatsDto
typealias LandlordDashboardStatsDto = DashboardStatsDto

@Serializable
data class AuditLogDto(
    val id: Long,
    val actorId: Long? = null,
    val actorUsername: String,
    val action: String,
    val entity: String,
    val entityId: Long? = null,
    val oldValue: String? = null,
    val newValue: String? = null,
    val reason: String? = null,
    val ip: String? = null,
    val createdAt: String
)

@Serializable
data class RoomInviteCreatedDto(
    val inviteId: Long,
    val roomId: Long,
    val roomName: String,
    val houseName: String,
    val qrPayload: String,
    val inviteCode: String,
    val codeHint: String,
    val expiresAt: String,
    val maxUses: Int
)

@Serializable
data class RoomInvitePreviewDto(
    val roomId: Long,
    val houseId: Long,
    val houseName: String,
    val houseAddress: String,
    val roomName: String,
    val roomPrice: Long,
    val roomArea: Double,
    val electricRate: Long,
    val waterRate: Long,
    val serviceFee: Long,
    val landlordName: String,
    val landlordPhone: String,
    val expiresAt: String
)

@Serializable
data class JoinRequestDto(
    val id: Long,
    val roomId: Long,
    val roomName: String,
    val houseId: Long,
    val houseName: String,
    val tenantUserId: Long,
    val tenantUsername: String,
    val tenantFullName: String,
    val tenantPhone: String,
    val idCard: String,
    val hometown: String = "",
    val note: String = "",
    val status: String,
    val rejectionReason: String? = null,
    val createdAt: String,
    val reviewedAt: String? = null
)

@Serializable
data class TenantPortalDto(
    val user: UserDto,
    val myHouse: BoardingHouseDto? = null,
    val myRoom: RoomDto? = null,
    val myTenantProfile: TenantDto? = null,
    val myInvoices: List<InvoiceDto> = emptyList(),
    val pendingJoinRequest: JoinRequestDto? = null,
    val availableRooms: List<RoomDto> = emptyList(),
    val landlordPhone: String
)

// ==================== REQUEST DTOS ====================

@Serializable
data class LoginRequest(
    val identifier: String,
    val password: String,
    val rememberMe: Boolean = false
)

@Serializable
data class RegisterRequest(
    val username: String,
    val password: String,
    val fullName: String,
    val phone: String
)

@Serializable
data class RefreshRequest(
    val refreshToken: String
)

@Serializable
data class ChangePasswordRequest(
    val oldPassword: String,
    val newPassword: String,
    val refreshToken: String? = null
)

@Serializable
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

@Serializable
data class RoomUpsertRequest(
    val name: String,
    val price: Long,
    val area: Double,
    val status: Int = 0,
    val description: String = "",
    val houseId: Long = 0L
)

@Serializable
data class TenantUpsertRequest(
    val fullName: String,
    val phone: String,
    val idCard: String,
    val hometown: String = "",
    val roomId: Long,
    val startDate: String,
    val deposit: Long = 0L
)

@Serializable
data class InvoicePreviewRequest(
    val roomId: Long,
    val newElectric: Int,
    val newWater: Int,
    val initialOldElectric: Int? = null,
    val initialOldWater: Int? = null
)

@Serializable
data class CreateInvoiceRequest(
    val roomId: Long,
    val monthYear: String,
    val newElectric: Int,
    val newWater: Int,
    val initialOldElectric: Int? = null,
    val initialOldWater: Int? = null
)

@Serializable
data class UpdateReadingsRequest(
    val newElectric: Int,
    val newWater: Int,
    val reason: String
)

@Serializable
data class ReasonRequest(
    val reason: String
)

@Serializable
data class AdminCreateUserRequest(
    val username: String,
    val password: String,
    val fullName: String,
    val phone: String,
    val role: String = "TENANT",
    val roomId: Long? = null,
    val isActive: Boolean = true
)

@Serializable
data class AdminUpdateUserRequest(
    val fullName: String,
    val phone: String,
    val role: String,
    val roomId: Long? = null,
    val isActive: Boolean = true
)

@Serializable
data class AdminResetPasswordRequest(
    val newPassword: String
)

@Serializable
data class ToggleActiveRequest(
    val isActive: Boolean
)

@Serializable
data class CreateInviteRequest(
    val ttlMinutes: Int = 1440,
    val maxUses: Int = 1
)

@Serializable
data class InviteCodeRequest(
    val inviteCode: String
)

@Serializable
data class CreateJoinRequest(
    val inviteCode: String,
    val idCard: String,
    val hometown: String = "",
    val note: String = ""
)

@Serializable
data class ApproveJoinRequest(
    val startDate: String,
    val deposit: Long = 0L
)

@Serializable
data class RejectJoinRequest(
    val reason: String = ""
)

// ==================== CHAT DTOS ====================

@Serializable
data class ChatThreadDto(
    val id: Long,
    val houseId: Long,
    val houseName: String,
    val roomId: Long,
    val roomName: String,
    val landlordId: Long,
    val landlordName: String,
    val tenantUserId: Long,
    val tenantName: String,
    val lastMessage: String = "",
    val lastMessageAt: String = "",
    val unreadCount: Int = 0
)

@Serializable
data class ChatMessageDto(
    val id: Long,
    val threadId: Long,
    val senderId: Long,
    val senderRole: String,
    val senderName: String,
    val messageType: String = "TEXT",
    val content: String,
    val isRead: Boolean = false,
    val createdAt: String = ""
)

@Serializable
data class CreateChatThreadRequest(
    val roomId: Long? = null,
    val tenantUserId: Long? = null
)

@Serializable
data class SendChatMessageRequest(
    val content: String,
    val messageType: String = "TEXT"
)

// ==================== AUTO-BILLING & BATCH PUBLISH DTOS ====================

@Serializable
data class GenerateDraftInvoicesRequest(
    val monthYear: String = "",
    val houseId: Long? = null
)

@Serializable
data class GenerateDraftInvoicesResponse(
    val monthYear: String,
    val createdCount: Int,
    val skippedCount: Int,
    val drafts: List<InvoiceDto> = emptyList()
)

@Serializable
data class BatchPublishItem(
    val invoiceId: Long,
    val newElectric: Int,
    val newWater: Int
)

@Serializable
data class BatchPublishInvoicesRequest(
    val items: List<BatchPublishItem>
)

@Serializable
data class PublishSingleInvoiceRequest(
    val newElectric: Int? = null,
    val newWater: Int? = null
)
