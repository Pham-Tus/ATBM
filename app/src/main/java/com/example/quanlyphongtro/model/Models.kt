package com.example.quanlyphongtro.model

data class UserAccount(
    val id: Long = 0,
    val username: String,
    val passwordHash: String = "", // không bao giờ đưa hash ra UI; chỉ dùng nội bộ tầng dữ liệu
    val fullName: String,
    val phone: String,
    val role: String, // "ADMIN" hoặc "USER"
    val roomId: Long? = null,
    val roomName: String? = null,
    val isActive: Boolean = true,
    val createdAt: String = "",
    val mustChangePassword: Boolean = false
) {
    val isAdmin: Boolean
        get() = role.equals(ROLE_ADMIN, ignoreCase = true)

    companion object {
        const val ROLE_ADMIN = "ADMIN"
        const val ROLE_USER = "USER"
    }
}

data class Room(
    val id: Long = 0,
    val name: String,
    val price: Long,
    val area: Double,
    val status: Int, // 0: Phòng trống, 1: Đang thuê
    val description: String,
    val tenantName: String? = null
) {
    val isOccupied: Boolean
        get() = status == STATUS_OCCUPIED

    companion object {
        const val STATUS_AVAILABLE = 0
        const val STATUS_OCCUPIED = 1
    }
}

/** idCard luôn là bản rõ ở tầng UI; tầng dữ liệu tự mã hóa AES-256-GCM trước khi ghi DB. */
data class Tenant(
    val id: Long = 0,
    val fullName: String,
    val phone: String,
    val idCard: String,
    val hometown: String,
    val roomId: Long,
    val roomName: String = "",
    val startDate: String,
    val deposit: Long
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
    val isPaid: Boolean,
    val createdDate: String,
    val paymentMethod: String? = null,
    val paidAt: String? = null
) {
    val electricUsage: Int
        get() = (newElectric - oldElectric).coerceAtLeast(0)

    val waterUsage: Int
        get() = (newWater - oldWater).coerceAtLeast(0)

    companion object {
        const val PAYMENT_MANUAL = "MANUAL_CASH"
        const val PAYMENT_GATEWAY = "GATEWAY_WEBHOOK"
    }
}

/** Đơn giá do Admin cấu hình, lưu trong DB mã hóa (bảng settings), không lưu ở SharedPreferences. */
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
    val activeUsers: Int = 0
) {
    val occupancyPercent: Int
        get() = if (totalRooms > 0) (occupiedRooms * 100) / totalRooms else 0
}
