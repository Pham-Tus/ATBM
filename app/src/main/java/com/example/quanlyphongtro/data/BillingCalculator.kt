package com.example.quanlyphongtro.data

/**
 * [ATBM - YC 3] Logic tính tiền điện nước DUY NHẤT của hệ thống.
 *
 * Chỉ được gọi từ tầng dữ liệu ([DatabaseHelper.createInvoice] / [DatabaseHelper.updateInvoiceReadings]),
 * với đơn giá đọc từ bảng `settings` và giá phòng đọc từ bảng `rooms`, KHÔNG nhận tổng tiền
 * hay đơn giá từ giao diện. Ở kiến trúc client-server, lớp này nằm ở Backend
 * (xem secure-architecture/backend/.../billing/BillingCalculator.kt).
 *
 * Hỗ trợ đơn giá bậc thang: chuỗi cấu hình "50:1984,100:2050,200:2380,-:2998"
 * nghĩa là 50 số đầu giá 1.984đ, 50 số tiếp theo (51-100) giá 2.050đ, ..., phần còn lại 2.998đ.
 * Nếu chuỗi bậc thang rỗng thì dùng một đơn giá cố định.
 */
object BillingCalculator {

    data class Tier(val upTo: Long?, val price: Long) // upTo = null: bậc cuối, không giới hạn

    data class Breakdown(
        val electricUsage: Long,
        val electricCost: Long,
        val waterUsage: Long,
        val waterCost: Long,
        val roomPrice: Long,
        val serviceFee: Long,
        val total: Long
    )

    /** Giới hạn hợp lý để chặn dữ liệu bất thường (nhập nhầm / cố tình tạo hóa đơn khổng lồ). */
    const val MAX_USAGE_PER_PERIOD = 100_000L

    fun parseTiers(config: String?, flatPrice: Long): List<Tier> {
        if (config.isNullOrBlank()) return listOf(Tier(null, flatPrice))
        val tiers = config.split(",").map { part ->
            val (limit, price) = part.trim().split(":").let { it[0].trim() to it[1].trim().toLong() }
            Tier(if (limit == "-") null else limit.toLong(), price)
        }
        require(tiers.isNotEmpty() && tiers.last().upTo == null) { "Bậc cuối phải là '-:<giá>'" }
        require(tiers.all { it.price >= 0 }) { "Đơn giá không được âm" }
        return tiers
    }

    fun tieredCost(usage: Long, tiers: List<Tier>): Long {
        var remaining = usage
        var previousLimit = 0L
        var cost = 0L
        for (tier in tiers) {
            if (remaining <= 0) break
            val span = tier.upTo?.let { it - previousLimit } ?: remaining
            val used = minOf(remaining, span)
            cost = Math.addExact(cost, Math.multiplyExact(used, tier.price))
            remaining -= used
            previousLimit = tier.upTo ?: previousLimit
        }
        return cost
    }

    fun calculate(
        oldElectric: Long,
        newElectric: Long,
        oldWater: Long,
        newWater: Long,
        roomPrice: Long,
        serviceFee: Long,
        electricTiers: List<Tier>,
        waterTiers: List<Tier>
    ): Breakdown {
        require(oldElectric >= 0 && oldWater >= 0) { "Chỉ số không được âm" }
        require(newElectric >= oldElectric) { "Chỉ số điện mới phải >= chỉ số cũ" }
        require(newWater >= oldWater) { "Chỉ số nước mới phải >= chỉ số cũ" }
        val eUsage = newElectric - oldElectric
        val wUsage = newWater - oldWater
        require(eUsage <= MAX_USAGE_PER_PERIOD && wUsage <= MAX_USAGE_PER_PERIOD) { "Số tiêu thụ bất thường" }
        require(roomPrice >= 0 && serviceFee >= 0) { "Giá không hợp lệ" }

        val eCost = tieredCost(eUsage, electricTiers)
        val wCost = tieredCost(wUsage, waterTiers)
        val total = Math.addExact(Math.addExact(roomPrice, serviceFee), Math.addExact(eCost, wCost))
        return Breakdown(eUsage, eCost, wUsage, wCost, roomPrice, serviceFee, total)
    }
}
