package com.example.quanlyphongtro.data

import android.content.ContentValues
import android.content.Context
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteOpenHelper
import com.example.quanlyphongtro.model.DashboardStats
import com.example.quanlyphongtro.model.Invoice
import com.example.quanlyphongtro.model.Room
import com.example.quanlyphongtro.model.Tenant
import com.example.quanlyphongtro.model.UserAccount
import com.example.quanlyphongtro.util.SecurityUtils
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

sealed class AuthResult {
    data class Success(val user: UserAccount) : AuthResult()
    object InvalidCredentials : AuthResult()
    object AccountLocked : AuthResult()
}

class DatabaseHelper(context: Context) :
    SQLiteOpenHelper(context, DATABASE_NAME, null, DATABASE_VERSION) {

    companion object {
        private const val DATABASE_NAME = "quan_ly_phong_tro.db"
        private const val DATABASE_VERSION = 2

        const val TABLE_USERS = "users"
        const val TABLE_ROOMS = "rooms"
        const val TABLE_TENANTS = "tenants"
        const val TABLE_INVOICES = "invoices"
    }

    override fun onCreate(db: SQLiteDatabase) {
        createUsersTable(db)

        db.execSQL(
            """
            CREATE TABLE $TABLE_ROOMS (
                id INTEGER PRIMARY KEY AUTOINCREMENT,
                name TEXT NOT NULL,
                price INTEGER NOT NULL,
                area REAL NOT NULL,
                status INTEGER NOT NULL DEFAULT 0,
                description TEXT
            )
            """.trimIndent()
        )

        db.execSQL(
            """
            CREATE TABLE $TABLE_TENANTS (
                id INTEGER PRIMARY KEY AUTOINCREMENT,
                full_name TEXT NOT NULL,
                phone TEXT NOT NULL,
                id_card TEXT,
                hometown TEXT,
                room_id INTEGER NOT NULL,
                start_date TEXT,
                deposit INTEGER NOT NULL DEFAULT 0,
                FOREIGN KEY(room_id) REFERENCES $TABLE_ROOMS(id) ON DELETE CASCADE
            )
            """.trimIndent()
        )

        db.execSQL(
            """
            CREATE TABLE $TABLE_INVOICES (
                id INTEGER PRIMARY KEY AUTOINCREMENT,
                room_id INTEGER NOT NULL,
                month_year TEXT NOT NULL,
                room_price INTEGER NOT NULL,
                old_electric INTEGER NOT NULL,
                new_electric INTEGER NOT NULL,
                electric_rate INTEGER NOT NULL,
                old_water INTEGER NOT NULL,
                new_water INTEGER NOT NULL,
                water_rate INTEGER NOT NULL,
                service_fee INTEGER NOT NULL,
                total_amount INTEGER NOT NULL,
                is_paid INTEGER NOT NULL DEFAULT 0,
                created_date TEXT,
                FOREIGN KEY(room_id) REFERENCES $TABLE_ROOMS(id) ON DELETE CASCADE
            )
            """.trimIndent()
        )

        seedSampleData(db)
    }

    private fun createUsersTable(db: SQLiteDatabase) {
        db.execSQL(
            """
            CREATE TABLE IF NOT EXISTS $TABLE_USERS (
                id INTEGER PRIMARY KEY AUTOINCREMENT,
                username TEXT NOT NULL UNIQUE,
                password_hash TEXT NOT NULL,
                full_name TEXT NOT NULL,
                phone TEXT,
                role TEXT NOT NULL DEFAULT 'USER',
                room_id INTEGER,
                is_active INTEGER NOT NULL DEFAULT 1,
                created_at TEXT
            )
            """.trimIndent()
        )
    }

    override fun onUpgrade(db: SQLiteDatabase, oldVersion: Int, newVersion: Int) {
        if (oldVersion < 2) {
            createUsersTable(db)
            seedDefaultUsersIfEmpty(db)
        }
    }

    private fun seedDefaultUsersIfEmpty(db: SQLiteDatabase, firstRoomId: Long? = null, secondRoomId: Long? = null) {
        var count = 0
        db.rawQuery("SELECT COUNT(*) FROM $TABLE_USERS", null).use { c ->
            if (c.moveToFirst()) count = c.getInt(0)
        }
        if (count > 0) return

        val today = SimpleDateFormat("dd/MM/yyyy", Locale.getDefault()).format(Date())
        val defaultPass = SecurityUtils.hashPassword("123456")

        var r1 = firstRoomId
        var r2 = secondRoomId
        if (r1 == null) {
            db.rawQuery("SELECT id FROM $TABLE_ROOMS ORDER BY id ASC LIMIT 2", null).use { c ->
                if (c.moveToNext()) r1 = c.getLong(0)
                if (c.moveToNext()) r2 = c.getLong(0)
            }
        }

        // Tài khoản Quản trị viên mặc định: admin / 123456
        db.insert(TABLE_USERS, null, ContentValues().apply {
            put("username", "admin")
            put("password_hash", defaultPass)
            put("full_name", "Quản Trị Viên")
            put("phone", "0909888999")
            put("role", UserAccount.ROLE_ADMIN)
            putNull("room_id")
            put("is_active", 1)
            put("created_at", today)
        })

        // Tài khoản Khách thuê mẫu 1: an / 123456
        db.insert(TABLE_USERS, null, ContentValues().apply {
            put("username", "an")
            put("password_hash", defaultPass)
            put("full_name", "Nguyễn Văn An")
            put("phone", "0901234567")
            put("role", UserAccount.ROLE_USER)
            if (r1 != null) put("room_id", r1) else putNull("room_id")
            put("is_active", 1)
            put("created_at", today)
        })

        // Tài khoản Khách thuê mẫu 2: binh / 123456
        db.insert(TABLE_USERS, null, ContentValues().apply {
            put("username", "binh")
            put("password_hash", defaultPass)
            put("full_name", "Trần Thị Bình")
            put("phone", "0912345678")
            put("role", UserAccount.ROLE_USER)
            if (r2 != null) put("room_id", r2) else putNull("room_id")
            put("is_active", 1)
            put("created_at", today)
        })
    }

    private fun seedSampleData(db: SQLiteDatabase) {
        val rooms = listOf(
            Room(name = "Phòng 101", price = 2500000, area = 20.0, status = 1, description = "Tầng 1, điều hòa Inverter, nóng lạnh, ban công thoáng"),
            Room(name = "Phòng 102", price = 2500000, area = 20.0, status = 1, description = "Tầng 1, điều hòa, nóng lạnh, kệ bếp riêng"),
            Room(name = "Phòng 103", price = 2200000, area = 18.0, status = 0, description = "Tầng 1, gác xép rộng, bình nóng lạnh"),
            Room(name = "Phòng 201", price = 2800000, area = 24.0, status = 1, description = "Tầng 2, full nội thất, cửa sổ lớn đón nắng"),
            Room(name = "Phòng 202", price = 2600000, area = 22.0, status = 0, description = "Tầng 2, điều hòa, kệ bếp, khóa vân tay")
        )

        val roomIds = mutableListOf<Long>()
        for (room in rooms) {
            val values = ContentValues().apply {
                put("name", room.name)
                put("price", room.price)
                put("area", room.area)
                put("status", room.status)
                put("description", room.description)
            }
            roomIds.add(db.insert(TABLE_ROOMS, null, values))
        }

        if (roomIds.size >= 4) {
            val sampleTenants = listOf(
                Tenant(
                    fullName = "Nguyễn Văn An",
                    phone = "0901234567",
                    idCard = "001099012345",
                    hometown = "Nam Định",
                    roomId = roomIds[0],
                    startDate = "01/08/2026",
                    deposit = 2500000
                ),
                Tenant(
                    fullName = "Trần Thị Bình",
                    phone = "0912345678",
                    idCard = "036198004567",
                    hometown = "Thái Bình",
                    roomId = roomIds[1],
                    startDate = "15/09/2026",
                    deposit = 2500000
                ),
                Tenant(
                    fullName = "Lê Hoàng Nam",
                    phone = "0987654321",
                    idCard = "040097008910",
                    hometown = "Nghệ An",
                    roomId = roomIds[3],
                    startDate = "01/10/2026",
                    deposit = 2800000
                )
            )

            for (tenant in sampleTenants) {
                val values = ContentValues().apply {
                    put("full_name", tenant.fullName)
                    put("phone", tenant.phone)
                    put("id_card", tenant.idCard)
                    put("hometown", tenant.hometown)
                    put("room_id", tenant.roomId)
                    put("start_date", tenant.startDate)
                    put("deposit", tenant.deposit)
                }
                db.insert(TABLE_TENANTS, null, values)
            }

            val sampleInvoices = listOf(
                Invoice(
                    roomId = roomIds[0],
                    monthYear = "11/2026",
                    roomPrice = 2500000,
                    oldElectric = 120,
                    newElectric = 185,
                    electricRate = 3500,
                    oldWater = 30,
                    newWater = 36,
                    waterRate = 15000,
                    serviceFee = 100000,
                    totalAmount = 2500000 + (65 * 3500L) + (6 * 15000L) + 100000,
                    isPaid = true,
                    createdDate = "05/11/2026"
                ),
                Invoice(
                    roomId = roomIds[1],
                    monthYear = "11/2026",
                    roomPrice = 2500000,
                    oldElectric = 80,
                    newElectric = 130,
                    electricRate = 3500,
                    oldWater = 18,
                    newWater = 23,
                    waterRate = 15000,
                    serviceFee = 100000,
                    totalAmount = 2500000 + (50 * 3500L) + (5 * 15000L) + 100000,
                    isPaid = false,
                    createdDate = "05/11/2026"
                ),
                Invoice(
                    roomId = roomIds[3],
                    monthYear = "11/2026",
                    roomPrice = 2800000,
                    oldElectric = 210,
                    newElectric = 290,
                    electricRate = 3500,
                    oldWater = 40,
                    newWater = 48,
                    waterRate = 15000,
                    serviceFee = 120000,
                    totalAmount = 2800000 + (80 * 3500L) + (8 * 15000L) + 120000,
                    isPaid = false,
                    createdDate = "06/11/2026"
                )
            )

            for (invoice in sampleInvoices) {
                val values = ContentValues().apply {
                    put("room_id", invoice.roomId)
                    put("month_year", invoice.monthYear)
                    put("room_price", invoice.roomPrice)
                    put("old_electric", invoice.oldElectric)
                    put("new_electric", invoice.newElectric)
                    put("electric_rate", invoice.electricRate)
                    put("old_water", invoice.oldWater)
                    put("new_water", invoice.newWater)
                    put("water_rate", invoice.waterRate)
                    put("service_fee", invoice.serviceFee)
                    put("total_amount", invoice.totalAmount)
                    put("is_paid", if (invoice.isPaid) 1 else 0)
                    put("created_date", invoice.createdDate)
                }
                db.insert(TABLE_INVOICES, null, values)
            }

            seedDefaultUsersIfEmpty(db, roomIds[0], roomIds[1])
        } else {
            seedDefaultUsersIfEmpty(db)
        }
    }

    // ==================== AUTH & USER MANAGEMENT ====================
    fun authenticate(usernameOrPhone: String, passwordPlain: String): AuthResult {
        val db = readableDatabase
        val hash = SecurityUtils.hashPassword(passwordPlain)
        val input = usernameOrPhone.trim()

        val query = """
            SELECT u.id, u.username, u.password_hash, u.full_name, u.phone,
                   u.role, u.room_id, r.name, u.is_active, u.created_at
            FROM $TABLE_USERS u
            LEFT JOIN $TABLE_ROOMS r ON u.room_id = r.id
            WHERE LOWER(u.username) = LOWER(?) OR (u.phone IS NOT NULL AND u.phone != '' AND u.phone = ?)
            LIMIT 1
        """.trimIndent()

        db.rawQuery(query, arrayOf(input, input)).use { c ->
            if (c.moveToFirst()) {
                val storedHash = c.getString(2)
                if (storedHash != hash) {
                    return AuthResult.InvalidCredentials
                }
                val isActive = c.getInt(8) == 1
                if (!isActive) {
                    return AuthResult.AccountLocked
                }
                val roomId = if (c.isNull(6)) null else c.getLong(6)
                val user = UserAccount(
                    id = c.getLong(0),
                    username = c.getString(1),
                    passwordHash = storedHash,
                    fullName = c.getString(3) ?: "",
                    phone = c.getString(4) ?: "",
                    role = c.getString(5) ?: UserAccount.ROLE_USER,
                    roomId = roomId,
                    roomName = c.getString(7),
                    isActive = true,
                    createdAt = c.getString(9) ?: ""
                )
                return AuthResult.Success(user)
            }
        }
        return AuthResult.InvalidCredentials
    }

    fun isUsernameTaken(username: String, excludeUserId: Long = -1L): Boolean {
        val db = readableDatabase
        db.rawQuery(
            "SELECT id FROM $TABLE_USERS WHERE LOWER(username) = LOWER(?) AND id != ?",
            arrayOf(username.trim(), excludeUserId.toString())
        ).use { c ->
            return c.moveToFirst()
        }
    }

    fun registerUser(
        username: String,
        passwordPlain: String,
        fullName: String,
        phone: String,
        role: String = UserAccount.ROLE_USER,
        roomId: Long? = null
    ): Long {
        val db = writableDatabase
        val cleanPhone = phone.trim()

        // Tự động tìm phòng nếu số điện thoại trùng với hồ sơ khách đang thuê
        var resolvedRoomId = roomId
        if (resolvedRoomId == null && cleanPhone.isNotEmpty() && role == UserAccount.ROLE_USER) {
            db.rawQuery(
                "SELECT room_id FROM $TABLE_TENANTS WHERE phone = ? LIMIT 1",
                arrayOf(cleanPhone)
            ).use { c ->
                if (c.moveToFirst()) {
                    resolvedRoomId = c.getLong(0)
                }
            }
        }

        val today = SimpleDateFormat("dd/MM/yyyy", Locale.getDefault()).format(Date())
        val values = ContentValues().apply {
            put("username", username.trim())
            put("password_hash", SecurityUtils.hashPassword(passwordPlain))
            put("full_name", fullName.trim())
            put("phone", cleanPhone)
            put("role", role)
            if (resolvedRoomId != null && resolvedRoomId!! > 0) {
                put("room_id", resolvedRoomId)
            } else {
                putNull("room_id")
            }
            put("is_active", 1)
            put("created_at", today)
        }
        return db.insert(TABLE_USERS, null, values)
    }

    fun getAllUsers(): List<UserAccount> {
        val list = mutableListOf<UserAccount>()
        val db = readableDatabase
        val query = """
            SELECT u.id, u.username, u.password_hash, u.full_name, u.phone,
                   u.role, u.room_id, r.name, u.is_active, u.created_at
            FROM $TABLE_USERS u
            LEFT JOIN $TABLE_ROOMS r ON u.room_id = r.id
            ORDER BY CASE WHEN u.role = 'ADMIN' THEN 0 ELSE 1 END, u.id ASC
        """.trimIndent()

        db.rawQuery(query, null).use { c ->
            while (c.moveToNext()) {
                val roomId = if (c.isNull(6)) null else c.getLong(6)
                list.add(
                    UserAccount(
                        id = c.getLong(0),
                        username = c.getString(1) ?: "",
                        passwordHash = c.getString(2) ?: "",
                        fullName = c.getString(3) ?: "",
                        phone = c.getString(4) ?: "",
                        role = c.getString(5) ?: UserAccount.ROLE_USER,
                        roomId = roomId,
                        roomName = c.getString(7),
                        isActive = c.getInt(8) == 1,
                        createdAt = c.getString(9) ?: ""
                    )
                )
            }
        }
        return list
    }

    fun getUserById(userId: Long): UserAccount? {
        return getAllUsers().firstOrNull { it.id == userId }
    }

    fun updateUserByAdmin(
        userId: Long,
        fullName: String,
        phone: String,
        role: String,
        roomId: Long?,
        isActive: Boolean
    ): Int {
        val db = writableDatabase
        val values = ContentValues().apply {
            put("full_name", fullName.trim())
            put("phone", phone.trim())
            put("role", role)
            if (roomId != null && roomId > 0) {
                put("room_id", roomId)
            } else {
                putNull("room_id")
            }
            put("is_active", if (isActive) 1 else 0)
        }
        return db.update(TABLE_USERS, values, "id = ?", arrayOf(userId.toString()))
    }

    fun resetPassword(userId: Long, newPasswordPlain: String): Int {
        val db = writableDatabase
        val values = ContentValues().apply {
            put("password_hash", SecurityUtils.hashPassword(newPasswordPlain))
        }
        return db.update(TABLE_USERS, values, "id = ?", arrayOf(userId.toString()))
    }

    fun changePassword(userId: Long, oldPasswordPlain: String, newPasswordPlain: String): Boolean {
        val db = writableDatabase
        val oldHash = SecurityUtils.hashPassword(oldPasswordPlain)
        db.rawQuery(
            "SELECT id FROM $TABLE_USERS WHERE id = ? AND password_hash = ?",
            arrayOf(userId.toString(), oldHash)
        ).use { c ->
            if (!c.moveToFirst()) return false
        }
        resetPassword(userId, newPasswordPlain)
        return true
    }

    fun toggleUserActive(userId: Long, isActive: Boolean): Int {
        val db = writableDatabase
        val values = ContentValues().apply {
            put("is_active", if (isActive) 1 else 0)
        }
        return db.update(TABLE_USERS, values, "id = ?", arrayOf(userId.toString()))
    }

    fun deleteUser(userId: Long): Int {
        val db = writableDatabase
        return db.delete(TABLE_USERS, "id = ?", arrayOf(userId.toString()))
    }

    // ==================== TENANT PORTAL QUERIES ====================
    fun getTenantProfileForUser(user: UserAccount): Tenant? {
        val allTenants = getAllTenants()
        if (user.phone.isNotBlank()) {
            allTenants.firstOrNull { it.phone == user.phone }?.let { return it }
        }
        if (user.roomId != null) {
            allTenants.firstOrNull { it.roomId == user.roomId }?.let { return it }
        }
        return null
    }

    fun getRoomForUser(user: UserAccount): Room? {
        val targetRoomId = user.roomId ?: getTenantProfileForUser(user)?.roomId ?: return null
        return getRoomById(targetRoomId)
    }

    fun getInvoicesForRoom(roomId: Long): List<Invoice> {
        return getAllInvoices().filter { it.roomId == roomId }
    }

    // ==================== DASHBOARD STATS ====================
    fun getDashboardStats(): DashboardStats {
        val db = readableDatabase
        var totalRooms = 0
        var availableRooms = 0
        var occupiedRooms = 0
        var totalTenants = 0
        var totalDeposit = 0L
        var unpaidInvoices = 0
        var paidInvoices = 0
        var unpaidAmount = 0L
        var paidAmount = 0L
        var totalUsers = 0
        var adminCount = 0
        var activeUsers = 0

        db.rawQuery("SELECT status, COUNT(*) FROM $TABLE_ROOMS GROUP BY status", null).use { c ->
            while (c.moveToNext()) {
                val status = c.getInt(0)
                val count = c.getInt(1)
                totalRooms += count
                if (status == Room.STATUS_OCCUPIED) {
                    occupiedRooms += count
                } else {
                    availableRooms += count
                }
            }
        }

        db.rawQuery("SELECT COUNT(*), IFNULL(SUM(deposit), 0) FROM $TABLE_TENANTS", null).use { c ->
            if (c.moveToFirst()) {
                totalTenants = c.getInt(0)
                totalDeposit = c.getLong(1)
            }
        }

        db.rawQuery(
            "SELECT is_paid, COUNT(*), IFNULL(SUM(total_amount), 0) FROM $TABLE_INVOICES GROUP BY is_paid",
            null
        ).use { c ->
            while (c.moveToNext()) {
                val isPaid = c.getInt(0) == 1
                val count = c.getInt(1)
                val sum = c.getLong(2)
                if (isPaid) {
                    paidInvoices += count
                    paidAmount += sum
                } else {
                    unpaidInvoices += count
                    unpaidAmount += sum
                }
            }
        }

        db.rawQuery("SELECT role, is_active, COUNT(*) FROM $TABLE_USERS GROUP BY role, is_active", null).use { c ->
            while (c.moveToNext()) {
                val role = c.getString(0) ?: ""
                val active = c.getInt(1) == 1
                val count = c.getInt(2)
                totalUsers += count
                if (role.equals(UserAccount.ROLE_ADMIN, ignoreCase = true)) {
                    adminCount += count
                }
                if (active) {
                    activeUsers += count
                }
            }
        }

        return DashboardStats(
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
    }

    // ==================== ROOM CRUD ====================
    fun getAllRooms(): List<Room> {
        val list = mutableListOf<Room>()
        val db = readableDatabase
        val query = """
            SELECT r.id, r.name, r.price, r.area, r.status, r.description,
                   GROUP_CONCAT(t.full_name, ', ') AS tenant_names
            FROM $TABLE_ROOMS r
            LEFT JOIN $TABLE_TENANTS t ON r.id = t.room_id
            GROUP BY r.id
            ORDER BY r.name ASC
        """.trimIndent()

        db.rawQuery(query, null).use { c ->
            while (c.moveToNext()) {
                list.add(
                    Room(
                        id = c.getLong(0),
                        name = c.getString(1),
                        price = c.getLong(2),
                        area = c.getDouble(3),
                        status = c.getInt(4),
                        description = c.getString(5) ?: "",
                        tenantName = c.getString(6)
                    )
                )
            }
        }
        return list
    }

    fun getRoomById(roomId: Long): Room? {
        return getAllRooms().find { it.id == roomId }
    }

    fun insertRoom(room: Room): Long {
        val db = writableDatabase
        val values = ContentValues().apply {
            put("name", room.name)
            put("price", room.price)
            put("area", room.area)
            put("status", room.status)
            put("description", room.description)
        }
        return db.insert(TABLE_ROOMS, null, values)
    }

    fun updateRoom(room: Room): Int {
        val db = writableDatabase
        val values = ContentValues().apply {
            put("name", room.name)
            put("price", room.price)
            put("area", room.area)
            put("status", room.status)
            put("description", room.description)
        }
        return db.update(TABLE_ROOMS, values, "id = ?", arrayOf(room.id.toString()))
    }

    fun deleteRoom(roomId: Long): Int {
        val db = writableDatabase
        val clearRoomValues = ContentValues().apply { putNull("room_id") }
        db.update(TABLE_USERS, clearRoomValues, "room_id = ?", arrayOf(roomId.toString()))
        db.delete(TABLE_TENANTS, "room_id = ?", arrayOf(roomId.toString()))
        db.delete(TABLE_INVOICES, "room_id = ?", arrayOf(roomId.toString()))
        return db.delete(TABLE_ROOMS, "id = ?", arrayOf(roomId.toString()))
    }

    fun checkoutRoom(roomId: Long) {
        val db = writableDatabase
        val clearRoomValues = ContentValues().apply { putNull("room_id") }
        db.update(TABLE_USERS, clearRoomValues, "room_id = ?", arrayOf(roomId.toString()))
        db.delete(TABLE_TENANTS, "room_id = ?", arrayOf(roomId.toString()))
        val values = ContentValues().apply {
            put("status", Room.STATUS_AVAILABLE)
        }
        db.update(TABLE_ROOMS, values, "id = ?", arrayOf(roomId.toString()))
    }

    private fun syncRoomStatus(db: SQLiteDatabase, roomId: Long) {
        var count = 0
        db.rawQuery(
            "SELECT COUNT(*) FROM $TABLE_TENANTS WHERE room_id = ?",
            arrayOf(roomId.toString())
        ).use { c ->
            if (c.moveToFirst()) {
                count = c.getInt(0)
            }
        }
        val values = ContentValues().apply {
            put("status", if (count > 0) Room.STATUS_OCCUPIED else Room.STATUS_AVAILABLE)
        }
        db.update(TABLE_ROOMS, values, "id = ?", arrayOf(roomId.toString()))
    }

    // ==================== TENANT CRUD ====================
    fun getAllTenants(): List<Tenant> {
        val list = mutableListOf<Tenant>()
        val db = readableDatabase
        val query = """
            SELECT t.id, t.full_name, t.phone, t.id_card, t.hometown,
                   t.room_id, IFNULL(r.name, 'Chưa xếp phòng'), t.start_date, t.deposit
            FROM $TABLE_TENANTS t
            LEFT JOIN $TABLE_ROOMS r ON t.room_id = r.id
            ORDER BY r.name ASC, t.full_name ASC
        """.trimIndent()

        db.rawQuery(query, null).use { c ->
            while (c.moveToNext()) {
                list.add(
                    Tenant(
                        id = c.getLong(0),
                        fullName = c.getString(1),
                        phone = c.getString(2),
                        idCard = c.getString(3) ?: "",
                        hometown = c.getString(4) ?: "",
                        roomId = c.getLong(5),
                        roomName = c.getString(6) ?: "",
                        startDate = c.getString(7) ?: "",
                        deposit = c.getLong(8)
                    )
                )
            }
        }
        return list
    }

    fun insertTenant(tenant: Tenant): Long {
        val db = writableDatabase
        val values = ContentValues().apply {
            put("full_name", tenant.fullName)
            put("phone", tenant.phone)
            put("id_card", tenant.idCard)
            put("hometown", tenant.hometown)
            put("room_id", tenant.roomId)
            put("start_date", tenant.startDate)
            put("deposit", tenant.deposit)
        }
        val id = db.insert(TABLE_TENANTS, null, values)
        syncRoomStatus(db, tenant.roomId)
        if (tenant.phone.isNotBlank()) {
            val linkValues = ContentValues().apply { put("room_id", tenant.roomId) }
            db.update(TABLE_USERS, linkValues, "phone = ? AND role = 'USER'", arrayOf(tenant.phone.trim()))
        }
        return id
    }

    fun updateTenant(tenant: Tenant, oldRoomId: Long): Int {
        val db = writableDatabase
        val values = ContentValues().apply {
            put("full_name", tenant.fullName)
            put("phone", tenant.phone)
            put("id_card", tenant.idCard)
            put("hometown", tenant.hometown)
            put("room_id", tenant.roomId)
            put("start_date", tenant.startDate)
            put("deposit", tenant.deposit)
        }
        val rows = db.update(TABLE_TENANTS, values, "id = ?", arrayOf(tenant.id.toString()))
        if (oldRoomId != tenant.roomId) {
            syncRoomStatus(db, oldRoomId)
        }
        syncRoomStatus(db, tenant.roomId)
        if (tenant.phone.isNotBlank()) {
            val linkValues = ContentValues().apply { put("room_id", tenant.roomId) }
            db.update(TABLE_USERS, linkValues, "phone = ? AND role = 'USER'", arrayOf(tenant.phone.trim()))
        }
        return rows
    }

    fun deleteTenant(tenant: Tenant): Int {
        val db = writableDatabase
        if (tenant.phone.isNotBlank()) {
            val clearValues = ContentValues().apply { putNull("room_id") }
            db.update(TABLE_USERS, clearValues, "phone = ? AND room_id = ?", arrayOf(tenant.phone.trim(), tenant.roomId.toString()))
        }
        val rows = db.delete(TABLE_TENANTS, "id = ?", arrayOf(tenant.id.toString()))
        syncRoomStatus(db, tenant.roomId)
        return rows
    }

    // ==================== INVOICE CRUD ====================
    fun getAllInvoices(): List<Invoice> {
        val list = mutableListOf<Invoice>()
        val db = readableDatabase
        val query = """
            SELECT i.id, i.room_id, IFNULL(r.name, 'Phòng đã xóa'),
                   IFNULL((SELECT GROUP_CONCAT(t.full_name, ', ') FROM $TABLE_TENANTS t WHERE t.room_id = i.room_id), 'Khách thuê'),
                   i.month_year, i.room_price,
                   i.old_electric, i.new_electric, i.electric_rate,
                   i.old_water, i.new_water, i.water_rate,
                   i.service_fee, i.total_amount, i.is_paid, i.created_date
            FROM $TABLE_INVOICES i
            LEFT JOIN $TABLE_ROOMS r ON i.room_id = r.id
            ORDER BY i.is_paid ASC, i.id DESC
        """.trimIndent()

        db.rawQuery(query, null).use { c ->
            while (c.moveToNext()) {
                list.add(
                    Invoice(
                        id = c.getLong(0),
                        roomId = c.getLong(1),
                        roomName = c.getString(2) ?: "",
                        tenantName = c.getString(3) ?: "",
                        monthYear = c.getString(4) ?: "",
                        roomPrice = c.getLong(5),
                        oldElectric = c.getInt(6),
                        newElectric = c.getInt(7),
                        electricRate = c.getLong(8),
                        oldWater = c.getInt(9),
                        newWater = c.getInt(10),
                        waterRate = c.getLong(11),
                        serviceFee = c.getLong(12),
                        totalAmount = c.getLong(13),
                        isPaid = c.getInt(14) == 1,
                        createdDate = c.getString(15) ?: ""
                    )
                )
            }
        }
        return list
    }

    fun getLastInvoiceForRoom(roomId: Long): Invoice? {
        return getAllInvoices().firstOrNull { it.roomId == roomId }
    }

    fun insertInvoice(invoice: Invoice): Long {
        val db = writableDatabase
        val values = ContentValues().apply {
            put("room_id", invoice.roomId)
            put("month_year", invoice.monthYear)
            put("room_price", invoice.roomPrice)
            put("old_electric", invoice.oldElectric)
            put("new_electric", invoice.newElectric)
            put("electric_rate", invoice.electricRate)
            put("old_water", invoice.oldWater)
            put("new_water", invoice.newWater)
            put("water_rate", invoice.waterRate)
            put("service_fee", invoice.serviceFee)
            put("total_amount", invoice.totalAmount)
            put("is_paid", if (invoice.isPaid) 1 else 0)
            put("created_date", invoice.createdDate)
        }
        return db.insert(TABLE_INVOICES, null, values)
    }

    fun updateInvoice(invoice: Invoice): Int {
        val db = writableDatabase
        val values = ContentValues().apply {
            put("room_id", invoice.roomId)
            put("month_year", invoice.monthYear)
            put("room_price", invoice.roomPrice)
            put("old_electric", invoice.oldElectric)
            put("new_electric", invoice.newElectric)
            put("electric_rate", invoice.electricRate)
            put("old_water", invoice.oldWater)
            put("new_water", invoice.newWater)
            put("water_rate", invoice.waterRate)
            put("service_fee", invoice.serviceFee)
            put("total_amount", invoice.totalAmount)
            put("is_paid", if (invoice.isPaid) 1 else 0)
            put("created_date", invoice.createdDate)
        }
        return db.update(TABLE_INVOICES, values, "id = ?", arrayOf(invoice.id.toString()))
    }

    fun toggleInvoicePaid(invoiceId: Long, isPaid: Boolean): Int {
        val db = writableDatabase
        val values = ContentValues().apply {
            put("is_paid", if (isPaid) 1 else 0)
        }
        return db.update(TABLE_INVOICES, values, "id = ?", arrayOf(invoiceId.toString()))
    }

    fun deleteInvoice(invoiceId: Long): Int {
        val db = writableDatabase
        return db.delete(TABLE_INVOICES, "id = ?", arrayOf(invoiceId.toString()))
    }
}
