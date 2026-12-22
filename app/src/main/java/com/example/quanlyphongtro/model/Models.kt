package com.example.quanlyphongtro.model

data class UserAccount(
    val id: Long = 0,
    val username: String,
    val passwordHash: String = "",
    val fullName: String,
    val phone: String,
    val role: String, // "ADMIN", "LANDLORD", "TENANT"
    val roomId: Long? = null,
    val roomName: String? = null,
    val houseName: String? = null,
    val isActive: Boolean = true,
    val createdAt: String = "",
    val mustChangePassword: Boolean = false
) {
    val isAdmin: Boolean
        get() = role.equals(ROLE_ADMIN, ignoreCase = true)

    val isLandlord: Boolean
        get() = role.equals(ROLE_LANDLORD, ignoreCase = true)

    val isTenant: Boolean
        get() = role.equals(ROLE_TENANT, ignoreCase = true) || role.equals(ROLE_USER, ignoreCase = true)

    companion object {
        const val ROLE_ADMIN = "ADMIN"
        const val ROLE_LANDLORD = "LANDLORD"
        const val ROLE_TENANT = "TENANT"
        const val ROLE_USER = "USER" // tương thích ngược với dữ liệu/test cũ
    }
}

data class BoardingHouse(
    val id: Long = 0,
    val landlordId: Long = 0,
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

data class Room(
    val id: Long = 0,
    val name: String,
    val price: Long,
    val area: Double,
    val status: Int, // 0: Phòng trống, 1: Đang thuê
    val description: String,
    val tenantName: String? = null,
    val houseId: Long = 0L,
    val houseName: String = ""
) {
    val isOccupied: Boolean
        get() = status == STATUS_OCCUPIED

    companion object {
        const val STATUS_AVAILABLE = 0
        const val STATUS_OCCUPIED = 1
    }
}

data class Tenant(
    val id: Long = 0,
    val fullName: String,
    val phone: String,
    val idCard: String,
    val hometown: String,
    val roomId: Long,
    val roomName: String = "",
    val startDate: String,
    val deposit: Long,
    val houseId: Long = 0L,
    val houseName: String = "",
    val userId: Long? = null
)

data class Invoice(
    val id: Long = 0,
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
    val status: String = STATUS_PUBLISHED,
    val isPaid: Boolean,
    val createdDate: String,
    val paymentMethod: String? = null,
    val paidAt: String? = null,
    val houseId: Long = 0L,
    val houseName: String = ""
) {
    val electricUsage: Int
        get() = (newElectric - oldElectric).coerceAtLeast(0)

    val waterUsage: Int
        get() = (newWater - oldWater).coerceAtLeast(0)

    val isDraft: Boolean
        get() = status.equals(STATUS_DRAFT, ignoreCase = true)

    companion object {
        const val STATUS_DRAFT = "DRAFT"
        const val STATUS_PUBLISHED = "PUBLISHED"
        const val PAYMENT_MANUAL = "MANUAL_CASH"
        const val PAYMENT_GATEWAY = "GATEWAY_WEBHOOK"
    }
}

data class BillingSettings(
    val electricRate: Long,
    val waterRate: Long,
    val serviceFee: Long,
    val landlordPhone: String,
    val electricTiers: String = "",
    val waterTiers: String = ""
)

data class AuditLog(
    val id: Long,
    val actorId: Long?,
    val actorUsername: String,
    val action: String,
    val entity: String,
    val entityId: Long?,
    val oldValue: String?,
    val newValue: String?,
    val reason: String?,
    val createdAt: String
)

data class RoomInvite(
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

data class RoomInvitePreview(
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

data class JoinRequest(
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

data class DashboardStats(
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
) {
    val occupancyPercent: Int
        get() = if (totalRooms > 0) (occupiedRooms * 100) / totalRooms else 0
}

data class ChatThread(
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

data class ChatMessage(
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
