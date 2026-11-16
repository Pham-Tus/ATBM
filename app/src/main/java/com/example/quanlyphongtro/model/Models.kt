package com.example.quanlyphongtro.model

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
    val totalAmount: Long,
    val isPaid: Boolean,
    val createdDate: String
) {
    val electricUsage: Int
        get() = (newElectric - oldElectric).coerceAtLeast(0)

    val electricCost: Long
        get() = electricUsage * electricRate

    val waterUsage: Int
        get() = (newWater - oldWater).coerceAtLeast(0)

    val waterCost: Long
        get() = waterUsage * waterRate
}

data class DashboardStats(
    val totalRooms: Int = 0,
    val availableRooms: Int = 0,
    val occupiedRooms: Int = 0,
    val totalTenants: Int = 0,
    val unpaidInvoices: Int = 0,
    val unpaidAmount: Long = 0L,
    val paidAmount: Long = 0L
)
