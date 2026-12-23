package vn.qlpt.invoice

import vn.qlpt.routes.VN_DATE_FORMAT
import vn.qlpt.routes.VN_ZONE
import java.sql.Connection
import java.sql.ResultSet
import java.time.LocalDate
import java.time.temporal.ChronoUnit

internal fun todayInVietnam(): LocalDate = LocalDate.now(VN_ZONE)

/**
 * Ngày [dueDay] gần nhất tính từ [from] (kể cả chính ngày đó), nên hóa đơn không bao giờ quá hạn ngay khi lập.
 * Tháng không có ngày này (VD: 31 trong tháng 2) thì lấy ngày cuối tháng.
 */
internal fun nextDueDate(dueDay: Int, from: LocalDate): LocalDate {
    fun inMonthOf(date: LocalDate) = date.withDayOfMonth(minOf(dueDay, date.lengthOfMonth()))
    val thisMonth = inMonthOf(from)
    return if (thisMonth.isBefore(from)) inMonthOf(from.withDayOfMonth(1).plusMonths(1)) else thisMonth
}

/** Hạn đóng cho hóa đơn lập hôm nay; phòng có nhiều khách thì lấy hạn sớm nhất. Null nếu chưa ai thỏa thuận hạn. */
internal fun roomDueDate(c: Connection, roomId: Long, today: LocalDate = todayInVietnam()): LocalDate? =
    c.prepareStatement(
        "SELECT payment_due_day FROM tenants WHERE room_id = ? AND ended_at IS NULL AND payment_due_day IS NOT NULL"
    ).use { ps ->
        ps.setLong(1, roomId)
        ps.executeQuery().use { rs ->
            buildList { while (rs.next()) add(nextDueDate(rs.getInt(1), today)) }
        }
    }.minOrNull()

/** Số ngày đã quá hạn; 0 nếu đã thu, chưa có hạn hoặc chưa qua ngày đến hạn. */
internal fun overdueDays(dueDate: LocalDate?, isPaid: Boolean, today: LocalDate = todayInVietnam()): Int =
    if (isPaid || dueDate == null) 0 else ChronoUnit.DAYS.between(dueDate, today).coerceAtLeast(0).toInt()

internal fun ResultSet.dueDate(column: Int): LocalDate? = getObject(column, LocalDate::class.java)

internal fun LocalDate.toDisplayDate(): String = format(VN_DATE_FORMAT)
