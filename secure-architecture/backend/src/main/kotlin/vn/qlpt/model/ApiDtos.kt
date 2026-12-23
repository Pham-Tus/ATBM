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
data class RoomDto(
    val id: Long,
    val name: String,
    val price: Long,
    val area: Double,
    val status: Int,
    val description: String = "",
    val tenantName: String? = null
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
    /** Ngày trả phòng (dd/MM/yyyy); null khi khách đang ở. */
    val endedDate: String? = null,
    /** Ngày đóng tiền phòng hàng tháng đã thỏa thuận (1-31); null khi chưa thỏa thuận. */
    val paymentDueDay: Int? = null,
    /** Số tin nhắn của khách mà chủ trọ chưa đọc; chỉ có ở danh sách khách đang ở của Admin. */
    val unreadMessages: Int = 0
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
    val isPaid: Boolean,
    val createdDate: String = "",
    val paymentMethod: String? = null,
    val paidAt: String? = null,
    /** Hạn đóng tiền (dd/MM/yyyy); null khi lập hóa đơn mà chưa thỏa thuận hạn. */
    val dueDate: String? = null,
    /** Số ngày quá hạn tính theo giờ Việt Nam; 0 khi chưa quá hạn hoặc đã thu. */
    val overdueDays: Int = 0,
    /** Lần gần nhất chủ trọ xuất hóa đơn gửi khách (ISO-8601); null khi chưa xuất. */
    val issuedAt: String? = null,
    /** Thông tin chuyển khoản; null khi đã thu, chưa cấu hình tài khoản, hoặc khách xem hóa đơn chưa xuất. */
    val payment: InvoicePaymentDto? = null
)

@Serializable
data class InvoicePaymentDto(
    val bankBin: String,
    val accountNumber: String,
    val accountName: String,
    val transferNote: String,
    /** Chuỗi VietQR để app vẽ thành ảnh mã QR. */
    val qrPayload: String
)

/** Tài khoản ngân hàng nhận tiền phòng; các trường rỗng khi chưa cấu hình. */
@Serializable
data class BankAccountDto(
    /** Mã ngân hàng 6 số theo NAPAS, VD 970436. */
    val bankBin: String,
    val accountNumber: String,
    val accountName: String
)

@Serializable
data class IssueInvoiceResponse(
    val invoice: InvoiceDto,
    /** Khách nhận được thông báo trong app. */
    val notified: List<String>,
    /** Khách chưa có tài khoản khớp hồ sơ hoặc đã trả phòng, nên không nhận được. */
    val notNotified: List<String>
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
    val hasPreviousInvoice: Boolean = false,
    val dueDate: String? = null
)

@Serializable
data class BillingSettingsDto(
    val electricRate: Long,
    val waterRate: Long,
    val serviceFee: Long,
    val landlordPhone: String,
    val electricTiers: String = "",
    val waterTiers: String = ""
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
    val activeUsers: Int = 0
)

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
data class TenantPortalDto(
    val user: UserDto,
    val myRoom: RoomDto? = null,
    val myTenantProfile: TenantDto? = null,
    val myInvoices: List<InvoiceDto> = emptyList(),
    val availableRooms: List<RoomDto> = emptyList(),
    val landlordPhone: String,
    val unreadMessages: Int = 0
)

@Serializable
data class ChatMessageDto(
    val id: Long,
    val fromLandlord: Boolean,
    val body: String,
    /** ISO-8601 theo giờ Việt Nam. */
    val sentAt: String
)

@Serializable
data class ChatPageDto(
    val messages: List<ChatMessageDto>,
    /** false khi khách đã trả phòng: chỉ đọc lại, không gửi được nữa. */
    val canSend: Boolean,
    /** false khi khách chưa có tài khoản khớp hồ sơ nên chưa thể đọc tin nhắn trong app. */
    val tenantHasAccount: Boolean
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
    /** Refresh token của phiên hiện tại: phiên này được giữ lại, mọi phiên khác bị thu hồi. */
    val refreshToken: String? = null
)

@Serializable
data class RoomUpsertRequest(
    val name: String,
    val price: Long,
    val area: Double,
    val status: Int = 0,
    val description: String = ""
)

@Serializable
data class TenantUpsertRequest(
    val fullName: String,
    val phone: String,
    val idCard: String,
    val hometown: String = "",
    val roomId: Long,
    val startDate: String,
    val deposit: Long = 0L,
    /** Bỏ trống khi sửa hồ sơ thì giữ nguyên hạn đã lưu. */
    val paymentDueDay: Int? = null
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
    val role: String = "USER",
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
data class SendChatRequest(
    val body: String
)

@Serializable
data class ChatReadRequest(
    /** Tin nhắn mới nhất đã hiển thị; các tin đến sau đó vẫn là chưa đọc. */
    val upToId: Long
)
