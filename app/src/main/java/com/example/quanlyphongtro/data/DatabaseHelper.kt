package com.example.quanlyphongtro.data

import android.content.ContentValues
import android.content.Context
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteOpenHelper
import com.example.quanlyphongtro.model.DashboardStats
import com.example.quanlyphongtro.model.Invoice
import com.example.quanlyphongtro.model.Room
import com.example.quanlyphongtro.model.Tenant

class DatabaseHelper(context: Context) :
    SQLiteOpenHelper(context, DATABASE_NAME, null, DATABASE_VERSION) {

    companion object {
        private const val DATABASE_NAME = "quan_ly_phong_tro.db"
        private const val DATABASE_VERSION = 1

        const val TABLE_ROOMS = "rooms"
        const val TABLE_TENANTS = "tenants"
        const val TABLE_INVOICES = "invoices"
    }

    override fun onCreate(db: SQLiteDatabase) {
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

    override fun onUpgrade(db: SQLiteDatabase, oldVersion: Int, newVersion: Int) {
        db.execSQL("DROP TABLE IF EXISTS $TABLE_INVOICES")
        db.execSQL("DROP TABLE IF EXISTS $TABLE_TENANTS")
        db.execSQL("DROP TABLE IF EXISTS $TABLE_ROOMS")
        onCreate(db)
    }

    private fun seedSampleData(db: SQLiteDatabase) {
        val rooms = listOf(
            Room(name = "Phòng 101", price = 2500000, area = 20.0, status = 1, description = "Tầng 1, có điều hòa, nóng lạnh, ban công"),
            Room(name = "Phòng 102", price = 2500000, area = 20.0, status = 1, description = "Tầng 1, có điều hòa, nóng lạnh"),
            Room(name = "Phòng 103", price = 2200000, area = 18.0, status = 0, description = "Tầng 1, có gác xép, nóng lạnh"),
            Room(name = "Phòng 201", price = 2800000, area = 24.0, status = 1, description = "Tầng 2, full nội thất, cửa sổ thoáng"),
            Room(name = "Phòng 202", price = 2600000, area = 22.0, status = 0, description = "Tầng 2, có điều hòa, kệ bếp")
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

            // Hóa đơn mẫu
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
        }
    }

    // ==================== DASHBOARD STATS ====================
    fun getDashboardStats(): DashboardStats {
        val db = readableDatabase
        var totalRooms = 0
        var availableRooms = 0
        var occupiedRooms = 0
        var totalTenants = 0
        var unpaidInvoices = 0
        var unpaidAmount = 0L
        var paidAmount = 0L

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

        db.rawQuery("SELECT COUNT(*) FROM $TABLE_TENANTS", null).use { c ->
            if (c.moveToFirst()) {
                totalTenants = c.getInt(0)
            }
        }

        db.rawQuery(
            "SELECT is_paid, COUNT(*), SUM(total_amount) FROM $TABLE_INVOICES GROUP BY is_paid",
            null
        ).use { c ->
            while (c.moveToNext()) {
                val isPaid = c.getInt(0) == 1
                val count = c.getInt(1)
                val sum = c.getLong(2)
                if (isPaid) {
                    paidAmount += sum
                } else {
                    unpaidInvoices += count
                    unpaidAmount += sum
                }
            }
        }

        return DashboardStats(
            totalRooms = totalRooms,
            availableRooms = availableRooms,
            occupiedRooms = occupiedRooms,
            totalTenants = totalTenants,
            unpaidInvoices = unpaidInvoices,
            unpaidAmount = unpaidAmount,
            paidAmount = paidAmount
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
        db.delete(TABLE_TENANTS, "room_id = ?", arrayOf(roomId.toString()))
        db.delete(TABLE_INVOICES, "room_id = ?", arrayOf(roomId.toString()))
        return db.delete(TABLE_ROOMS, "id = ?", arrayOf(roomId.toString()))
    }

    fun checkoutRoom(roomId: Long) {
        val db = writableDatabase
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
        return rows
    }

    fun deleteTenant(tenant: Tenant): Int {
        val db = writableDatabase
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
