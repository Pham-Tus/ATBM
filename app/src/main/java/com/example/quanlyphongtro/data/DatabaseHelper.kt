package com.example.quanlyphongtro.data

import android.content.ContentValues
import android.content.Context
import android.database.Cursor
import android.util.Base64
import com.example.quanlyphongtro.model.AuditLog
import com.example.quanlyphongtro.model.BillingSettings
import com.example.quanlyphongtro.model.DashboardStats
import com.example.quanlyphongtro.model.Invoice
import com.example.quanlyphongtro.model.Room
import com.example.quanlyphongtro.model.Tenant
import com.example.quanlyphongtro.model.UserAccount
import com.example.quanlyphongtro.security.DatabaseKeyProvider
import com.example.quanlyphongtro.security.FieldCrypto
import com.example.quanlyphongtro.security.PasswordHasher
import net.zetetic.database.sqlcipher.SQLiteDatabase
import net.zetetic.database.sqlcipher.SQLiteOpenHelper
import org.json.JSONObject
import java.io.File
import java.security.SecureRandom
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.UUID

sealed class AuthResult {
    data class Success(val user: UserAccount) : AuthResult()
    object InvalidCredentials : AuthResult()
    object AccountLocked : AuthResult()
    /** [ATBM - YC 1] Bị chặn tạm thời do nhập sai quá nhiều lần (chống brute-force). */
    data class RateLimited(val retryAfterSeconds: Long) : AuthResult()
}

data class SessionTokens(val accessToken: String, val refreshToken: String)

data class SessionResolution(val user: UserAccount, val rotatedTokens: SessionTokens?)

/**
 * Tầng dữ liệu của ứng dụng (đóng vai "backend cục bộ" trong bản offline).
 *
 * Các thay đổi bảo mật chính so với bản gốc:
 * - [YC 2] Toàn bộ file DB được mã hóa bằng SQLCipher (AES-256), passphrase lấy từ Android Keystore.
 * - [YC 2] Số CCCD mã hóa thêm ở cấp trường bằng AES-256-GCM ([FieldCrypto]).
 * - [YC 1] Mật khẩu băm PBKDF2 + salt, giới hạn đăng nhập sai, phiên Access/Refresh token.
 * - [YC 1] Mọi thao tác ghi/đọc nhạy cảm nhận `actorId` và tự kiểm tra quyền ([requireAdmin]);
 *          khách thuê chỉ đọc được dữ liệu suy ra từ chính `user_id` của mình (chống IDOR).
 * - [YC 3] Tổng tiền hóa đơn tính tại đây ([BillingCalculator]); UI không gửi tổng tiền/đơn giá/trạng thái.
 * - [YC 3] Bảng audit_logs chỉ cho phép INSERT (trigger chặn UPDATE/DELETE).
 */
class DatabaseHelper(context: Context) : SQLiteOpenHelper(
    context.applicationContext,
    DATABASE_NAME,
    DatabaseKeyProvider.getPassphraseBytes(context),
    null,
    DATABASE_VERSION,
    0,
    null,
    null,
    false
) {

    private val appContext = context.applicationContext

    companion object {
        init {
            System.loadLibrary("sqlcipher")
        }

        /** DB cũ (bản rõ) – chỉ dùng để chuyển đổi một lần sang DB mã hóa. */
        const val LEGACY_PLAINTEXT_DB_NAME = "quan_ly_phong_tro.db"
        const val DATABASE_NAME = "quan_ly_phong_tro_secure.db"
        const val DATABASE_VERSION = 3

        const val TABLE_USERS = "users"
        const val TABLE_ROOMS = "rooms"
        const val TABLE_TENANTS = "tenants"
        const val TABLE_INVOICES = "invoices"
        const val TABLE_SETTINGS = "settings"
        const val TABLE_SESSIONS = "sessions"
        const val TABLE_LOGIN_ATTEMPTS = "login_attempts"
        const val TABLE_AUDIT = "audit_logs"

        // ---- Chính sách xác thực ----
        const val ACCESS_TOKEN_TTL_MS = 15 * 60 * 1000L                 // 15 phút
        const val REFRESH_TOKEN_TTL_REMEMBER_MS = 7 * 24 * 3600 * 1000L // 7 ngày
        const val REFRESH_TOKEN_TTL_SESSION_MS = 12 * 3600 * 1000L      // 12 giờ
        const val MAX_FAILED_ATTEMPTS = 5
        const val LOCKOUT_MS = 15 * 60 * 1000L

        private val MONTH_YEAR_REGEX = Regex("^(0[1-9]|1[0-2])/\\d{4}$")
        private val secureRandom = SecureRandom()

        /**
         * Chuyển DB cũ dạng bản rõ sang DB SQLCipher (gọi 1 lần ở Application.onCreate).
         * Dùng cơ chế chính thức của SQLCipher: ATTACH ... KEY + sqlcipher_export().
         */
        fun migrateLegacyPlaintextDatabase(context: Context) {
            val legacy = context.getDatabasePath(LEGACY_PLAINTEXT_DB_NAME)
            val secure = context.getDatabasePath(DATABASE_NAME)
            if (!legacy.exists() || secure.exists()) return

            val passphrase = DatabaseKeyProvider.getPassphrase(context)
            val plain = SQLiteDatabase.openDatabase(legacy.absolutePath, "", null, SQLiteDatabase.OPEN_READWRITE, null)
            try {
                val version = plain.version
                plain.rawExecSQL("ATTACH DATABASE '${secure.absolutePath.replace("'", "''")}' AS encrypted KEY '$passphrase'")
                plain.rawExecSQL("SELECT sqlcipher_export('encrypted')")
                plain.rawExecSQL("PRAGMA encrypted.user_version = $version")
                plain.rawExecSQL("DETACH DATABASE encrypted")
            } finally {
                plain.close()
            }
            // Xóa bản rõ (kèm journal/wal) để dữ liệu PII không còn nằm trên đĩa
            listOf("", "-journal", "-wal", "-shm").forEach { File(legacy.absolutePath + it).delete() }
        }
    }

    private fun nowIso(): String =
        SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ssZ", Locale.US).format(Date())

    private fun today(): String = SimpleDateFormat("dd/MM/yyyy", Locale.getDefault()).format(Date())

    /** Luôn truyền mảng String (kể cả rỗng) để tránh nhập nhằng overload rawQuery của SQLCipher. */
    private fun SQLiteDatabase.select(sql: String, vararg args: String): Cursor =
        rawQuery(sql, arrayOf(*args))

    private inline fun <T> SQLiteDatabase.inTx(block: SQLiteDatabase.() -> T): T {
        beginTransaction()
        try {
            val result = block()
            setTransactionSuccessful()
            return result
        } finally {
            endTransaction()
        }
    }

    override fun onConfigure(db: SQLiteDatabase) {
        super.onConfigure(db)
        db.setForeignKeyConstraintsEnabled(true)
    }

    // ==================== SCHEMA ====================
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
                electric_cost INTEGER NOT NULL DEFAULT 0,
                water_cost INTEGER NOT NULL DEFAULT 0,
                electric_tiers TEXT,
                water_tiers TEXT,
                payment_method TEXT,
                paid_at TEXT,
                paid_by INTEGER,
                FOREIGN KEY(room_id) REFERENCES $TABLE_ROOMS(id) ON DELETE CASCADE
            )
            """.trimIndent()
        )
        createSecurityTables(db)
        seedDefaultSettings(db)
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
                created_at TEXT,
                must_change_password INTEGER NOT NULL DEFAULT 0
            )
            """.trimIndent()
        )
    }

    private fun createSecurityTables(db: SQLiteDatabase) {
        db.execSQL("CREATE TABLE IF NOT EXISTS $TABLE_SETTINGS (key TEXT PRIMARY KEY, value TEXT NOT NULL)")
        db.execSQL(
            """
            CREATE TABLE IF NOT EXISTS $TABLE_SESSIONS (
                id INTEGER PRIMARY KEY AUTOINCREMENT,
                user_id INTEGER NOT NULL,
                token_hash TEXT NOT NULL UNIQUE,
                token_type TEXT NOT NULL,
                family_id TEXT NOT NULL,
                expires_at INTEGER NOT NULL,
                revoked INTEGER NOT NULL DEFAULT 0,
                created_at INTEGER NOT NULL
            )
            """.trimIndent()
        )
        db.execSQL("CREATE INDEX IF NOT EXISTS idx_sessions_family ON $TABLE_SESSIONS(family_id)")
        db.execSQL(
            """
            CREATE TABLE IF NOT EXISTS $TABLE_LOGIN_ATTEMPTS (
                identifier TEXT PRIMARY KEY,
                fail_count INTEGER NOT NULL DEFAULT 0,
                locked_until INTEGER NOT NULL DEFAULT 0
            )
            """.trimIndent()
        )
        db.execSQL(
            """
            CREATE TABLE IF NOT EXISTS $TABLE_AUDIT (
                id INTEGER PRIMARY KEY AUTOINCREMENT,
                actor_id INTEGER,
                actor_username TEXT NOT NULL,
                action TEXT NOT NULL,
                entity TEXT NOT NULL,
                entity_id INTEGER,
                old_value TEXT,
                new_value TEXT,
                reason TEXT,
                created_at TEXT NOT NULL
            )
            """.trimIndent()
        )
        // Audit log là append-only: chặn sửa/xóa ngay ở tầng DB
        db.execSQL(
            """
            CREATE TRIGGER IF NOT EXISTS trg_audit_no_update BEFORE UPDATE ON $TABLE_AUDIT
            BEGIN SELECT RAISE(ABORT, 'audit_logs is append-only'); END
            """.trimIndent()
        )
        db.execSQL(
            """
            CREATE TRIGGER IF NOT EXISTS trg_audit_no_delete BEFORE DELETE ON $TABLE_AUDIT
            BEGIN SELECT RAISE(ABORT, 'audit_logs is append-only'); END
            """.trimIndent()
        )
        try {
            db.execSQL("CREATE UNIQUE INDEX IF NOT EXISTS idx_invoice_room_month ON $TABLE_INVOICES(room_id, month_year)")
        } catch (e: Exception) {
            // DB cũ có thể đã chứa hóa đơn trùng kỳ; vẫn được chặn ở tầng ứng dụng trong createInvoice()
        }
    }

    override fun onUpgrade(db: SQLiteDatabase, oldVersion: Int, newVersion: Int) {
        if (oldVersion < 2) {
            createUsersTable(db)
        }
        if (oldVersion < 3) {
            if (!columnExists(db, TABLE_USERS, "must_change_password")) {
                db.execSQL("ALTER TABLE $TABLE_USERS ADD COLUMN must_change_password INTEGER NOT NULL DEFAULT 0")
            }
            listOf(
                "electric_cost" to "INTEGER NOT NULL DEFAULT 0",
                "water_cost" to "INTEGER NOT NULL DEFAULT 0",
                "electric_tiers" to "TEXT",
                "water_tiers" to "TEXT",
                "payment_method" to "TEXT",
                "paid_at" to "TEXT",
                "paid_by" to "INTEGER"
            ).forEach { (col, type) ->
                if (!columnExists(db, TABLE_INVOICES, col)) db.execSQL("ALTER TABLE $TABLE_INVOICES ADD COLUMN $col $type")
            }
            db.execSQL(
                """
                UPDATE $TABLE_INVOICES SET
                    electric_cost = MAX(new_electric - old_electric, 0) * electric_rate,
                    water_cost = MAX(new_water - old_water, 0) * water_rate,
                    payment_method = CASE WHEN is_paid = 1 THEN '${Invoice.PAYMENT_MANUAL}' ELSE NULL END
                """.trimIndent()
            )
            createSecurityTables(db)
            seedDefaultSettings(db)
            encryptExistingIdCards(db)
            // Tài khoản mẫu còn dùng mật khẩu mặc định -> bắt buộc đổi ở lần đăng nhập tới
            db.execSQL("UPDATE $TABLE_USERS SET must_change_password = 1 WHERE username IN ('admin','an','binh')")
            audit(db, null, "SYSTEM", "DB_MIGRATION", "database", null, null, "v$oldVersion -> v$newVersion", null)
        }
        seedDefaultUsersIfEmpty(db)
    }

    private fun columnExists(db: SQLiteDatabase, table: String, column: String): Boolean {
        db.select("PRAGMA table_info($table)").use { c ->
            while (c.moveToNext()) if (c.getString(1) == column) return true
        }
        return false
    }

    private fun encryptExistingIdCards(db: SQLiteDatabase) {
        val pending = mutableListOf<Pair<Long, String>>()
        db.select("SELECT id, id_card FROM $TABLE_TENANTS WHERE id_card IS NOT NULL AND id_card != ''").use { c ->
            while (c.moveToNext()) {
                val value = c.getString(1)
                if (!FieldCrypto.isEncrypted(value)) pending += c.getLong(0) to value
            }
        }
        pending.forEach { (id, plain) ->
            db.update(TABLE_TENANTS, ContentValues().apply { put("id_card", FieldCrypto.encrypt(plain)) }, "id = ?", arrayOf(id.toString()))
        }
    }

    private fun seedDefaultSettings(db: SQLiteDatabase) {
        mapOf(
            "electric_rate" to "3500",
            "water_rate" to "15000",
            "service_fee" to "100000",
            "landlord_phone" to "0909888999",
            "electric_tiers" to "",
            "water_tiers" to ""
        ).forEach { (k, v) ->
            db.execSQL("INSERT OR IGNORE INTO $TABLE_SETTINGS(key, value) VALUES (?, ?)", arrayOf<Any>(k, v))
        }
    }

    /**
     * Tài khoản mẫu phục vụ demo môn học. Mật khẩu mặc định "123456" được đánh dấu
     * must_change_password = 1 nên người dùng BẮT BUỘC đổi ngay ở lần đăng nhập đầu tiên.
     */
    private fun seedDefaultUsersIfEmpty(db: SQLiteDatabase, firstRoomId: Long? = null, secondRoomId: Long? = null) {
        var count = 0
        db.select("SELECT COUNT(*) FROM $TABLE_USERS").use { c -> if (c.moveToFirst()) count = c.getInt(0) }
        if (count > 0) return

        var r1 = firstRoomId
        var r2 = secondRoomId
        if (r1 == null) {
            db.select("SELECT id FROM $TABLE_ROOMS ORDER BY id ASC LIMIT 2").use { c ->
                if (c.moveToNext()) r1 = c.getLong(0)
                if (c.moveToNext()) r2 = c.getLong(0)
            }
        }

        fun seed(username: String, fullName: String, phone: String, role: String, roomId: Long?) {
            db.insert(TABLE_USERS, null, ContentValues().apply {
                put("username", username)
                put("password_hash", PasswordHasher.hash("123456"))
                put("full_name", fullName)
                put("phone", phone)
                put("role", role)
                if (roomId != null) put("room_id", roomId) else putNull("room_id")
                put("is_active", 1)
                put("created_at", today())
                put("must_change_password", 1)
            })
        }
        seed("admin", "Quản Trị Viên", "0909888999", UserAccount.ROLE_ADMIN, null)
        seed("an", "Nguyễn Văn An", "0901234567", UserAccount.ROLE_USER, r1)
        seed("binh", "Trần Thị Bình", "0912345678", UserAccount.ROLE_USER, r2)
    }

    private fun seedSampleData(db: SQLiteDatabase) {
        val rooms = listOf(
            Room(name = "Phòng 101", price = 2500000, area = 20.0, status = 1, description = "Tầng 1, điều hòa Inverter, nóng lạnh, ban công thoáng"),
            Room(name = "Phòng 102", price = 2500000, area = 20.0, status = 1, description = "Tầng 1, điều hòa, nóng lạnh, kệ bếp riêng"),
            Room(name = "Phòng 103", price = 2200000, area = 18.0, status = 0, description = "Tầng 1, gác xép rộng, bình nóng lạnh"),
            Room(name = "Phòng 201", price = 2800000, area = 24.0, status = 1, description = "Tầng 2, full nội thất, cửa sổ lớn đón nắng"),
            Room(name = "Phòng 202", price = 2600000, area = 22.0, status = 0, description = "Tầng 2, điều hòa, kệ bếp, khóa vân tay")
        )
        val roomIds = rooms.map { db.insert(TABLE_ROOMS, null, roomValues(it)) }

        listOf(
            Tenant(fullName = "Nguyễn Văn An", phone = "0901234567", idCard = "001099012345", hometown = "Nam Định", roomId = roomIds[0], startDate = "01/08/2026", deposit = 2500000),
            Tenant(fullName = "Trần Thị Bình", phone = "0912345678", idCard = "036198004567", hometown = "Thái Bình", roomId = roomIds[1], startDate = "15/09/2026", deposit = 2500000),
            Tenant(fullName = "Lê Hoàng Nam", phone = "0987654321", idCard = "040097008910", hometown = "Nghệ An", roomId = roomIds[3], startDate = "01/10/2026", deposit = 2800000)
        ).forEach { db.insert(TABLE_TENANTS, null, tenantValues(it)) }

        data class SeedInvoice(val roomIdx: Int, val roomPrice: Long, val oldE: Int, val newE: Int, val oldW: Int, val newW: Int, val fee: Long, val paid: Boolean, val date: String)
        listOf(
            SeedInvoice(0, 2500000, 120, 185, 30, 36, 100000, true, "05/11/2026"),
            SeedInvoice(1, 2500000, 80, 130, 18, 23, 100000, false, "05/11/2026"),
            SeedInvoice(3, 2800000, 210, 290, 40, 48, 120000, false, "06/11/2026")
        ).forEach { s ->
            val b = BillingCalculator.calculate(
                s.oldE.toLong(), s.newE.toLong(), s.oldW.toLong(), s.newW.toLong(), s.roomPrice, s.fee,
                BillingCalculator.parseTiers(null, 3500), BillingCalculator.parseTiers(null, 15000)
            )
            db.insert(TABLE_INVOICES, null, ContentValues().apply {
                put("room_id", roomIds[s.roomIdx]); put("month_year", "11/2026"); put("room_price", s.roomPrice)
                put("old_electric", s.oldE); put("new_electric", s.newE); put("electric_rate", 3500L)
                put("old_water", s.oldW); put("new_water", s.newW); put("water_rate", 15000L)
                put("service_fee", s.fee); put("electric_cost", b.electricCost); put("water_cost", b.waterCost)
                put("total_amount", b.total); put("is_paid", if (s.paid) 1 else 0); put("created_date", s.date)
                if (s.paid) put("payment_method", Invoice.PAYMENT_MANUAL)
            })
        }
        seedDefaultUsersIfEmpty(db, roomIds[0], roomIds[1])
    }

    // ==================== AUDIT LOG [YC 3] ====================
    private fun audit(
        db: SQLiteDatabase,
        actorId: Long?,
        actorUsername: String,
        action: String,
        entity: String,
        entityId: Long?,
        oldValue: String?,
        newValue: String?,
        reason: String?
    ) {
        db.insert(TABLE_AUDIT, null, ContentValues().apply {
            if (actorId != null) put("actor_id", actorId) else putNull("actor_id")
            put("actor_username", actorUsername)
            put("action", action)
            put("entity", entity)
            if (entityId != null) put("entity_id", entityId) else putNull("entity_id")
            put("old_value", oldValue)
            put("new_value", newValue)
            put("reason", reason)
            put("created_at", nowIso())
        })
    }

    private fun Invoice.toAuditJson(): String = JSONObject().apply {
        put("room_id", roomId); put("month_year", monthYear); put("room_price", roomPrice)
        put("old_electric", oldElectric); put("new_electric", newElectric)
        put("old_water", oldWater); put("new_water", newWater)
        put("electric_cost", electricCost); put("water_cost", waterCost); put("service_fee", serviceFee)
        put("total_amount", totalAmount); put("is_paid", isPaid); put("payment_method", paymentMethod ?: JSONObject.NULL)
    }.toString()

    fun getAuditLogs(actorId: Long, limit: Int = 200): List<AuditLog> {
        val db = readableDatabase
        requireAdmin(db, actorId)
        val list = mutableListOf<AuditLog>()
        db.select(
            "SELECT id, actor_id, actor_username, action, entity, entity_id, old_value, new_value, reason, created_at FROM $TABLE_AUDIT ORDER BY id DESC LIMIT ?",
            limit.toString()
        ).use { c ->
            while (c.moveToNext()) {
                list += AuditLog(
                    id = c.getLong(0),
                    actorId = if (c.isNull(1)) null else c.getLong(1),
                    actorUsername = c.getString(2),
                    action = c.getString(3),
                    entity = c.getString(4),
                    entityId = if (c.isNull(5)) null else c.getLong(5),
                    oldValue = c.getString(6),
                    newValue = c.getString(7),
                    reason = c.getString(8),
                    createdAt = c.getString(9)
                )
            }
        }
        return list
    }

    // ==================== PHÂN QUYỀN [YC 1] ====================
    private fun findUserById(db: SQLiteDatabase, userId: Long): UserAccount? {
        db.select(
            """
            SELECT u.id, u.username, u.password_hash, u.full_name, u.phone, u.role, u.room_id, r.name,
                   u.is_active, u.created_at, u.must_change_password
            FROM $TABLE_USERS u LEFT JOIN $TABLE_ROOMS r ON u.room_id = r.id
            WHERE u.id = ?
            """.trimIndent(),
            userId.toString()
        ).use { c -> return if (c.moveToFirst()) readUser(c, includeHash = true) else null }
    }

    private fun readUser(c: Cursor, includeHash: Boolean = false) = UserAccount(
        id = c.getLong(0),
        username = c.getString(1) ?: "",
        passwordHash = if (includeHash) c.getString(2) ?: "" else "",
        fullName = c.getString(3) ?: "",
        phone = c.getString(4) ?: "",
        role = c.getString(5) ?: UserAccount.ROLE_USER,
        roomId = if (c.isNull(6)) null else c.getLong(6),
        roomName = c.getString(7),
        isActive = c.getInt(8) == 1,
        createdAt = c.getString(9) ?: "",
        mustChangePassword = c.getInt(10) == 1
    )

    /** Mọi thao tác quản trị phải đi qua hàm này; tra quyền từ DB chứ không tin dữ liệu UI/prefs. */
    private fun requireAdmin(db: SQLiteDatabase, actorId: Long): UserAccount {
        val actor = findUserById(db, actorId)
        if (actor == null || !actor.isActive || !actor.isAdmin) {
            throw SecurityException("Không có quyền thực hiện thao tác quản trị")
        }
        return actor
    }

    private fun requireActiveUser(db: SQLiteDatabase, userId: Long): UserAccount {
        val user = findUserById(db, userId)
        if (user == null || !user.isActive) throw SecurityException("Phiên không hợp lệ")
        return user
    }

    // ==================== XÁC THỰC + RATE LIMIT [YC 1] ====================
    private val dummyHash: String by lazy { PasswordHasher.hash(UUID.randomUUID().toString()) }

    fun authenticate(usernameOrPhone: String, passwordPlain: String): AuthResult {
        val db = writableDatabase
        val input = usernameOrPhone.trim()
        val now = System.currentTimeMillis()

        var user: UserAccount? = null
        db.select(
            """
            SELECT u.id FROM $TABLE_USERS u
            WHERE LOWER(u.username) = LOWER(?) OR (u.phone IS NOT NULL AND u.phone != '' AND u.phone = ?)
            ORDER BY CASE WHEN LOWER(u.username) = LOWER(?) THEN 0 ELSE 1 END
            LIMIT 1
            """.trimIndent(),
            input, input, input
        ).use { c -> if (c.moveToFirst()) user = findUserById(db, c.getLong(0)) }

        // Đếm sai theo tài khoản (dù nhập username hay SĐT) để không lách được bằng cách đổi định danh
        val found = user
        val attemptKey = found?.let { "user:${it.id}" } ?: "id:${input.lowercase(Locale.ROOT)}"

        db.select("SELECT locked_until FROM $TABLE_LOGIN_ATTEMPTS WHERE identifier = ?", attemptKey).use { c ->
            if (c.moveToFirst()) {
                val lockedUntil = c.getLong(0)
                if (lockedUntil > now) return AuthResult.RateLimited((lockedUntil - now + 999) / 1000)
            }
        }

        // Luôn chạy PBKDF2 kể cả khi không có user để thời gian phản hồi giống nhau (chống dò username)
        val passwordOk = if (found != null) {
            PasswordHasher.verify(passwordPlain, found.passwordHash)
        } else {
            PasswordHasher.verify(passwordPlain, dummyHash)
            false
        }

        if (found == null || !passwordOk) {
            registerFailedAttempt(db, attemptKey, now)
            if (found != null) audit(db, found.id, found.username, "LOGIN_FAILED", "user", found.id, null, null, null)
            return AuthResult.InvalidCredentials
        }

        db.delete(TABLE_LOGIN_ATTEMPTS, "identifier = ?", arrayOf(attemptKey))
        if (!found.isActive) return AuthResult.AccountLocked

        // Nâng cấp hash cũ (SHA-256 không salt) lên PBKDF2 ngay khi biết mật khẩu đúng
        if (PasswordHasher.needsRehash(found.passwordHash)) {
            db.update(TABLE_USERS, ContentValues().apply { put("password_hash", PasswordHasher.hash(passwordPlain)) }, "id = ?", arrayOf(found.id.toString()))
        }
        audit(db, found.id, found.username, "LOGIN_SUCCESS", "user", found.id, null, null, null)
        return AuthResult.Success(found.copy(passwordHash = ""))
    }

    private fun registerFailedAttempt(db: SQLiteDatabase, key: String, now: Long) {
        var fails = 0
        db.select("SELECT fail_count FROM $TABLE_LOGIN_ATTEMPTS WHERE identifier = ?", key).use { c ->
            if (c.moveToFirst()) fails = c.getInt(0)
        }
        fails += 1
        val lockedUntil = if (fails >= MAX_FAILED_ATTEMPTS) now + LOCKOUT_MS else 0L
        db.execSQL(
            "INSERT OR REPLACE INTO $TABLE_LOGIN_ATTEMPTS(identifier, fail_count, locked_until) VALUES (?, ?, ?)",
            arrayOf<Any>(key, if (lockedUntil > 0) 0 else fails, lockedUntil)
        )
    }

    // ==================== PHIÊN: ACCESS + REFRESH TOKEN [YC 1] ====================
    private fun newToken(): String {
        val bytes = ByteArray(32).also { secureRandom.nextBytes(it) }
        return Base64.encodeToString(bytes, Base64.URL_SAFE or Base64.NO_WRAP or Base64.NO_PADDING)
    }

    private fun insertToken(db: SQLiteDatabase, userId: Long, type: String, family: String, expiresAt: Long): String {
        val token = newToken()
        db.insert(TABLE_SESSIONS, null, ContentValues().apply {
            put("user_id", userId)
            put("token_hash", PasswordHasher.sha256Hex(token)) // chỉ lưu hash của token
            put("token_type", type)
            put("family_id", family)
            put("expires_at", expiresAt)
            put("revoked", 0)
            put("created_at", System.currentTimeMillis())
        })
        return token
    }

    fun createSession(userId: Long, remember: Boolean): SessionTokens {
        return writableDatabase.inTx {
            val now = System.currentTimeMillis()
            delete(TABLE_SESSIONS, "expires_at < ?", arrayOf((now - 24 * 3600 * 1000L).toString()))
            val family = UUID.randomUUID().toString()
            val refreshTtl = if (remember) REFRESH_TOKEN_TTL_REMEMBER_MS else REFRESH_TOKEN_TTL_SESSION_MS
            SessionTokens(
                accessToken = insertToken(this, userId, "ACCESS", family, now + ACCESS_TOKEN_TTL_MS),
                refreshToken = insertToken(this, userId, "REFRESH", family, now + refreshTtl)
            )
        }
    }

    fun resolveSession(accessToken: String?, refreshToken: String?): SessionResolution? {
        val db = writableDatabase
        val now = System.currentTimeMillis()

        if (accessToken != null) {
            var userId = -1L
            db.select(
                "SELECT user_id, expires_at, revoked FROM $TABLE_SESSIONS WHERE token_hash = ? AND token_type = 'ACCESS'",
                PasswordHasher.sha256Hex(accessToken)
            ).use { c ->
                if (c.moveToFirst() && c.getInt(2) == 0 && c.getLong(1) > now) userId = c.getLong(0)
            }
            if (userId > 0) {
                val user = findUserById(db, userId)
                if (user != null && user.isActive) return SessionResolution(user.copy(passwordHash = ""), null)
            }
        }
        if (refreshToken == null) return null

        var userId = -1L
        var family = ""
        var expiresAt = 0L
        var revoked = true
        db.select(
            "SELECT user_id, family_id, expires_at, revoked FROM $TABLE_SESSIONS WHERE token_hash = ? AND token_type = 'REFRESH'",
            PasswordHasher.sha256Hex(refreshToken)
        ).use { c ->
            if (!c.moveToFirst()) return null
            userId = c.getLong(0); family = c.getString(1); expiresAt = c.getLong(2); revoked = c.getInt(3) == 1
        }

        return db.inTx {
            val revokeFamily = ContentValues().apply { put("revoked", 1) }
            if (revoked) {
                // Refresh token đã dùng rồi mà bị dùng lại -> nghi bị đánh cắp: thu hồi cả "họ" token
                update(TABLE_SESSIONS, revokeFamily, "family_id = ?", arrayOf(family))
                audit(this, userId, "user#$userId", "REFRESH_TOKEN_REUSE", "session", null, null, null, "Thu hồi toàn bộ phiên")
                null
            } else {
                val user = findUserById(this, userId)
                update(TABLE_SESSIONS, revokeFamily, "family_id = ?", arrayOf(family))
                if (expiresAt <= now || user == null || !user.isActive) {
                    null
                } else {
                    // Rotation: thu hồi token cũ, phát hành cặp mới (giữ nguyên hạn tuyệt đối của refresh)
                    val tokens = SessionTokens(
                        accessToken = insertToken(this, userId, "ACCESS", family, now + ACCESS_TOKEN_TTL_MS),
                        refreshToken = insertToken(this, userId, "REFRESH", family, expiresAt)
                    )
                    SessionResolution(user.copy(passwordHash = ""), tokens)
                }
            }
        }
    }

    fun revokeSession(accessToken: String?, refreshToken: String?) {
        val db = writableDatabase
        listOfNotNull(accessToken, refreshToken).forEach { token ->
            var family: String? = null
            db.select("SELECT family_id FROM $TABLE_SESSIONS WHERE token_hash = ?", PasswordHasher.sha256Hex(token)).use { c ->
                if (c.moveToFirst()) family = c.getString(0)
            }
            family?.let {
                db.update(TABLE_SESSIONS, ContentValues().apply { put("revoked", 1) }, "family_id = ?", arrayOf(it))
            }
        }
    }

    private fun revokeAllSessionsForUser(db: SQLiteDatabase, userId: Long) {
        db.update(TABLE_SESSIONS, ContentValues().apply { put("revoked", 1) }, "user_id = ?", arrayOf(userId.toString()))
    }

    // ==================== QUẢN LÝ TÀI KHOẢN ====================
    fun isUsernameTaken(username: String, excludeUserId: Long = -1L): Boolean {
        readableDatabase.select(
            "SELECT id FROM $TABLE_USERS WHERE LOWER(username) = LOWER(?) AND id != ?",
            username.trim(), excludeUserId.toString()
        ).use { c -> return c.moveToFirst() }
    }

    /**
     * Tự đăng ký: LUÔN là khách thuê (USER) và KHÔNG tự liên kết phòng theo SĐT.
     * Bản cũ cho phép tự chọn ADMIN (leo thang đặc quyền) và tự gắn phòng nếu SĐT trùng hồ sơ
     * khách thuê (kẻ gian đăng ký bằng SĐT của người khác để xem phòng, tiền cọc, hóa đơn của họ).
     * Việc gắn phòng do Admin thực hiện sau khi xác minh.
     */
    fun registerSelfServiceUser(username: String, passwordPlain: String, fullName: String, phone: String): Long {
        return writableDatabase.inTx {
            val id = insert(TABLE_USERS, null, ContentValues().apply {
                put("username", username.trim())
                put("password_hash", PasswordHasher.hash(passwordPlain))
                put("full_name", fullName.trim())
                put("phone", phone.trim())
                put("role", UserAccount.ROLE_USER)
                putNull("room_id")
                put("is_active", 1)
                put("created_at", today())
                put("must_change_password", 0)
            })
            if (id > 0) audit(this, id, username.trim(), "USER_SELF_REGISTER", "user", id, null, null, null)
            id
        }
    }

    fun createUserByAdmin(
        actorId: Long, username: String, passwordPlain: String, fullName: String,
        phone: String, role: String, roomId: Long?, isActive: Boolean
    ): Long {
        require(role == UserAccount.ROLE_ADMIN || role == UserAccount.ROLE_USER) { "Vai trò không hợp lệ" }
        return writableDatabase.inTx {
            val actor = requireAdmin(this, actorId)
            val id = insert(TABLE_USERS, null, ContentValues().apply {
                put("username", username.trim())
                put("password_hash", PasswordHasher.hash(passwordPlain))
                put("full_name", fullName.trim())
                put("phone", phone.trim())
                put("role", role)
                if (roomId != null && roomId > 0) put("room_id", roomId) else putNull("room_id")
                put("is_active", if (isActive) 1 else 0)
                put("created_at", today())
                put("must_change_password", 1) // mật khẩu do admin đặt -> người dùng phải đổi
            })
            audit(this, actor.id, actor.username, "USER_CREATE", "user", id, null,
                JSONObject().put("username", username.trim()).put("role", role).put("room_id", roomId ?: JSONObject.NULL).toString(), null)
            id
        }
    }

    fun getAllUsers(actorId: Long): List<UserAccount> {
        val db = readableDatabase
        requireAdmin(db, actorId)
        val list = mutableListOf<UserAccount>()
        db.select(
            """
            SELECT u.id, u.username, '', u.full_name, u.phone, u.role, u.room_id, r.name,
                   u.is_active, u.created_at, u.must_change_password
            FROM $TABLE_USERS u LEFT JOIN $TABLE_ROOMS r ON u.room_id = r.id
            ORDER BY CASE WHEN u.role = 'ADMIN' THEN 0 ELSE 1 END, u.id ASC
            """.trimIndent()
        ).use { c -> while (c.moveToNext()) list += readUser(c) }
        return list
    }

    fun updateUserByAdmin(actorId: Long, userId: Long, fullName: String, phone: String, role: String, roomId: Long?, isActive: Boolean): Int {
        require(role == UserAccount.ROLE_ADMIN || role == UserAccount.ROLE_USER) { "Vai trò không hợp lệ" }
        return writableDatabase.inTx {
            val actor = requireAdmin(this, actorId)
            if (userId == actorId && (role != UserAccount.ROLE_ADMIN || !isActive)) {
                throw SecurityException("Không thể tự hạ quyền hoặc tự khóa tài khoản đang đăng nhập")
            }
            val before = findUserById(this, userId) ?: throw IllegalArgumentException("Tài khoản không tồn tại")
            val rows = update(TABLE_USERS, ContentValues().apply {
                put("full_name", fullName.trim())
                put("phone", phone.trim())
                put("role", role)
                if (roomId != null && roomId > 0) put("room_id", roomId) else putNull("room_id")
                put("is_active", if (isActive) 1 else 0)
            }, "id = ?", arrayOf(userId.toString()))
            if (!isActive || before.role != role) revokeAllSessionsForUser(this, userId)
            audit(this, actor.id, actor.username, "USER_UPDATE", "user", userId,
                JSONObject().put("role", before.role).put("room_id", before.roomId ?: JSONObject.NULL).put("is_active", before.isActive).toString(),
                JSONObject().put("role", role).put("room_id", roomId ?: JSONObject.NULL).put("is_active", isActive).toString(), null)
            rows
        }
    }

    fun resetPasswordByAdmin(actorId: Long, userId: Long, newPasswordPlain: String): Int {
        return writableDatabase.inTx {
            val actor = requireAdmin(this, actorId)
            val rows = update(TABLE_USERS, ContentValues().apply {
                put("password_hash", PasswordHasher.hash(newPasswordPlain))
                put("must_change_password", 1)
            }, "id = ?", arrayOf(userId.toString()))
            revokeAllSessionsForUser(this, userId)
            delete(TABLE_LOGIN_ATTEMPTS, "identifier = ?", arrayOf("user:$userId"))
            audit(this, actor.id, actor.username, "USER_RESET_PASSWORD", "user", userId, null, null, null)
            rows
        }
    }

    fun changePassword(userId: Long, oldPasswordPlain: String, newPasswordPlain: String): Boolean {
        val db = writableDatabase
        val user = findUserById(db, userId) ?: return false
        if (!PasswordHasher.verify(oldPasswordPlain, user.passwordHash)) {
            registerFailedAttempt(db, "user:$userId", System.currentTimeMillis())
            return false
        }
        db.inTx {
            update(TABLE_USERS, ContentValues().apply {
                put("password_hash", PasswordHasher.hash(newPasswordPlain))
                put("must_change_password", 0)
            }, "id = ?", arrayOf(userId.toString()))
            audit(this, user.id, user.username, "USER_CHANGE_PASSWORD", "user", userId, null, null, null)
        }
        return true
    }

    fun toggleUserActive(actorId: Long, userId: Long, isActive: Boolean): Int {
        return writableDatabase.inTx {
            val actor = requireAdmin(this, actorId)
            if (userId == actorId) throw SecurityException("Không thể tự khóa tài khoản đang đăng nhập")
            val rows = update(TABLE_USERS, ContentValues().apply { put("is_active", if (isActive) 1 else 0) }, "id = ?", arrayOf(userId.toString()))
            if (!isActive) revokeAllSessionsForUser(this, userId)
            audit(this, actor.id, actor.username, if (isActive) "USER_UNLOCK" else "USER_LOCK", "user", userId, null, null, null)
            rows
        }
    }

    fun deleteUser(actorId: Long, userId: Long): Int {
        return writableDatabase.inTx {
            val actor = requireAdmin(this, actorId)
            if (userId == actorId) throw SecurityException("Không thể tự xóa tài khoản đang đăng nhập")
            val before = findUserById(this, userId)
            revokeAllSessionsForUser(this, userId)
            val rows = delete(TABLE_USERS, "id = ?", arrayOf(userId.toString()))
            audit(this, actor.id, actor.username, "USER_DELETE", "user", userId, before?.username, null, null)
            rows
        }
    }

    // ==================== CỔNG KHÁCH THUÊ: CHỐNG IDOR [YC 1] ====================
    /*
     * Khách thuê KHÔNG truyền room_id / invoice_id vào các hàm dưới đây. Phòng được suy ra
     * từ chính user_id đã xác thực (giống backend lấy `sub` trong JWT), nên không thể đổi
     * tham số để xem dữ liệu phòng khác.
     */
    fun getMyRoom(userId: Long): Room? {
        val db = readableDatabase
        val user = requireActiveUser(db, userId)
        val roomId = user.roomId ?: return null
        db.select("SELECT id, name, price, area, status, description FROM $TABLE_ROOMS WHERE id = ?", roomId.toString()).use { c ->
            if (!c.moveToFirst()) return null
            return Room(c.getLong(0), c.getString(1), c.getLong(2), c.getDouble(3), c.getInt(4), c.getString(5) ?: "")
        }
    }

    /** Hồ sơ khách thuê phải khớp CẢ phòng được gán VÀ số điện thoại của tài khoản. */
    fun getMyTenantProfile(userId: Long): Tenant? {
        val db = readableDatabase
        val user = requireActiveUser(db, userId)
        val roomId = user.roomId ?: return null
        if (user.phone.isBlank()) return null
        return queryTenants(db, "WHERE t.room_id = ? AND t.phone = ?", roomId.toString(), user.phone).firstOrNull()
    }

    fun getMyInvoices(userId: Long): List<Invoice> {
        val db = readableDatabase
        val user = requireActiveUser(db, userId)
        val roomId = user.roomId ?: return emptyList()
        return queryInvoices(db, "WHERE i.room_id = ?", roomId.toString())
    }

    /** Danh sách phòng trống cho khách chưa có phòng: không kèm tên khách thuê. */
    fun getAvailableRooms(): List<Room> {
        val list = mutableListOf<Room>()
        readableDatabase.select(
            "SELECT id, name, price, area, status, description FROM $TABLE_ROOMS WHERE status = ? ORDER BY name ASC",
            Room.STATUS_AVAILABLE.toString()
        ).use { c ->
            while (c.moveToNext()) list += Room(c.getLong(0), c.getString(1), c.getLong(2), c.getDouble(3), c.getInt(4), c.getString(5) ?: "")
        }
        return list
    }

    // ==================== CẤU HÌNH ĐƠN GIÁ [YC 3] ====================
    private fun getSetting(db: SQLiteDatabase, key: String, default: String): String {
        db.select("SELECT value FROM $TABLE_SETTINGS WHERE key = ?", key).use { c ->
            return if (c.moveToFirst()) c.getString(0) else default
        }
    }

    fun getBillingSettings(): BillingSettings {
        val db = readableDatabase
        return BillingSettings(
            electricRate = getSetting(db, "electric_rate", "3500").toLong(),
            waterRate = getSetting(db, "water_rate", "15000").toLong(),
            serviceFee = getSetting(db, "service_fee", "100000").toLong(),
            landlordPhone = getSetting(db, "landlord_phone", "0909888999"),
            electricTiers = getSetting(db, "electric_tiers", ""),
            waterTiers = getSetting(db, "water_tiers", "")
        )
    }

    fun updateBillingSettings(actorId: Long, newSettings: BillingSettings) {
        require(newSettings.electricRate in 0..1_000_000 && newSettings.waterRate in 0..1_000_000) { "Đơn giá không hợp lệ" }
        require(newSettings.serviceFee in 0..100_000_000) { "Phí dịch vụ không hợp lệ" }
        BillingCalculator.parseTiers(newSettings.electricTiers, newSettings.electricRate) // kiểm tra cú pháp bậc thang
        BillingCalculator.parseTiers(newSettings.waterTiers, newSettings.waterRate)
        writableDatabase.inTx {
            val actor = requireAdmin(this, actorId)
            val before = getBillingSettings()
            mapOf(
                "electric_rate" to newSettings.electricRate.toString(),
                "water_rate" to newSettings.waterRate.toString(),
                "service_fee" to newSettings.serviceFee.toString(),
                "landlord_phone" to newSettings.landlordPhone,
                "electric_tiers" to newSettings.electricTiers,
                "water_tiers" to newSettings.waterTiers
            ).forEach { (k, v) ->
                execSQL("INSERT OR REPLACE INTO $TABLE_SETTINGS(key, value) VALUES (?, ?)", arrayOf<Any>(k, v))
            }
            audit(this, actor.id, actor.username, "SETTINGS_UPDATE", "settings", null, before.toString(), newSettings.toString(), null)
        }
    }

    /** Dùng một lần khi nâng cấp: chuyển đơn giá từng lưu ở SharedPreferences (bản rõ) vào DB. */
    fun importLegacySettings(electricRate: Long?, waterRate: Long?, serviceFee: Long?, landlordPhone: String?) {
        val db = writableDatabase
        db.inTx {
            electricRate?.let { execSQL("INSERT OR REPLACE INTO $TABLE_SETTINGS(key, value) VALUES ('electric_rate', ?)", arrayOf<Any>(it.toString())) }
            waterRate?.let { execSQL("INSERT OR REPLACE INTO $TABLE_SETTINGS(key, value) VALUES ('water_rate', ?)", arrayOf<Any>(it.toString())) }
            serviceFee?.let { execSQL("INSERT OR REPLACE INTO $TABLE_SETTINGS(key, value) VALUES ('service_fee', ?)", arrayOf<Any>(it.toString())) }
            landlordPhone?.let { execSQL("INSERT OR REPLACE INTO $TABLE_SETTINGS(key, value) VALUES ('landlord_phone', ?)", arrayOf<Any>(it)) }
        }
    }

    // ==================== THỐNG KÊ ====================
    fun getDashboardStats(): DashboardStats {
        val db = readableDatabase
        var totalRooms = 0; var availableRooms = 0; var occupiedRooms = 0
        var totalTenants = 0; var totalDeposit = 0L
        var unpaidInvoices = 0; var paidInvoices = 0; var unpaidAmount = 0L; var paidAmount = 0L
        var totalUsers = 0; var adminCount = 0; var activeUsers = 0

        db.select("SELECT status, COUNT(*) FROM $TABLE_ROOMS GROUP BY status").use { c ->
            while (c.moveToNext()) {
                val count = c.getInt(1)
                totalRooms += count
                if (c.getInt(0) == Room.STATUS_OCCUPIED) occupiedRooms += count else availableRooms += count
            }
        }
        db.select("SELECT COUNT(*), IFNULL(SUM(deposit), 0) FROM $TABLE_TENANTS").use { c ->
            if (c.moveToFirst()) { totalTenants = c.getInt(0); totalDeposit = c.getLong(1) }
        }
        db.select("SELECT is_paid, COUNT(*), IFNULL(SUM(total_amount), 0) FROM $TABLE_INVOICES GROUP BY is_paid").use { c ->
            while (c.moveToNext()) {
                if (c.getInt(0) == 1) { paidInvoices += c.getInt(1); paidAmount += c.getLong(2) }
                else { unpaidInvoices += c.getInt(1); unpaidAmount += c.getLong(2) }
            }
        }
        db.select("SELECT role, is_active, COUNT(*) FROM $TABLE_USERS GROUP BY role, is_active").use { c ->
            while (c.moveToNext()) {
                val count = c.getInt(2)
                totalUsers += count
                if ((c.getString(0) ?: "").equals(UserAccount.ROLE_ADMIN, ignoreCase = true)) adminCount += count
                if (c.getInt(1) == 1) activeUsers += count
            }
        }
        return DashboardStats(totalRooms, availableRooms, occupiedRooms, totalTenants, unpaidInvoices, paidInvoices,
            unpaidAmount, paidAmount, totalDeposit, totalUsers, adminCount, activeUsers)
    }

    // ==================== PHÒNG (chỉ Admin) ====================
    fun getAllRooms(): List<Room> {
        val list = mutableListOf<Room>()
        readableDatabase.select(
            """
            SELECT r.id, r.name, r.price, r.area, r.status, r.description,
                   GROUP_CONCAT(t.full_name, ', ') AS tenant_names
            FROM $TABLE_ROOMS r LEFT JOIN $TABLE_TENANTS t ON r.id = t.room_id
            GROUP BY r.id ORDER BY r.name ASC
            """.trimIndent()
        ).use { c ->
            while (c.moveToNext()) {
                list += Room(c.getLong(0), c.getString(1), c.getLong(2), c.getDouble(3), c.getInt(4), c.getString(5) ?: "", c.getString(6))
            }
        }
        return list
    }

    private fun roomValues(room: Room) = ContentValues().apply {
        put("name", room.name); put("price", room.price); put("area", room.area)
        put("status", room.status); put("description", room.description)
    }

    fun insertRoom(actorId: Long, room: Room): Long {
        require(room.price > 0 && room.area >= 0) { "Thông tin phòng không hợp lệ" }
        return writableDatabase.inTx {
            val actor = requireAdmin(this, actorId)
            val id = insert(TABLE_ROOMS, null, roomValues(room))
            audit(this, actor.id, actor.username, "ROOM_CREATE", "room", id, null, room.toString(), null)
            id
        }
    }

    fun updateRoom(actorId: Long, room: Room): Int {
        require(room.price > 0 && room.area >= 0) { "Thông tin phòng không hợp lệ" }
        return writableDatabase.inTx {
            val actor = requireAdmin(this, actorId)
            val rows = update(TABLE_ROOMS, roomValues(room), "id = ?", arrayOf(room.id.toString()))
            audit(this, actor.id, actor.username, "ROOM_UPDATE", "room", room.id, null, room.toString(), null)
            rows
        }
    }

    fun deleteRoom(actorId: Long, roomId: Long): Int {
        return writableDatabase.inTx {
            val actor = requireAdmin(this, actorId)
            var paidCount = 0
            select("SELECT COUNT(*) FROM $TABLE_INVOICES WHERE room_id = ? AND is_paid = 1", roomId.toString()).use { c ->
                if (c.moveToFirst()) paidCount = c.getInt(0)
            }
            // Không cho xóa mất lịch sử công nợ đã thu
            if (paidCount > 0) throw IllegalStateException("Phòng đã có hóa đơn đã thanh toán, không thể xóa (cần giữ lịch sử công nợ). Hãy dùng Trả phòng.")
            update(TABLE_USERS, ContentValues().apply { putNull("room_id") }, "room_id = ?", arrayOf(roomId.toString()))
            delete(TABLE_TENANTS, "room_id = ?", arrayOf(roomId.toString()))
            delete(TABLE_INVOICES, "room_id = ?", arrayOf(roomId.toString()))
            val rows = delete(TABLE_ROOMS, "id = ?", arrayOf(roomId.toString()))
            audit(this, actor.id, actor.username, "ROOM_DELETE", "room", roomId, null, null, null)
            rows
        }
    }

    fun checkoutRoom(actorId: Long, roomId: Long) {
        writableDatabase.inTx {
            val actor = requireAdmin(this, actorId)
            update(TABLE_USERS, ContentValues().apply { putNull("room_id") }, "room_id = ?", arrayOf(roomId.toString()))
            delete(TABLE_TENANTS, "room_id = ?", arrayOf(roomId.toString()))
            update(TABLE_ROOMS, ContentValues().apply { put("status", Room.STATUS_AVAILABLE) }, "id = ?", arrayOf(roomId.toString()))
            audit(this, actor.id, actor.username, "ROOM_CHECKOUT", "room", roomId, null, null, null)
        }
    }

    private fun syncRoomStatus(db: SQLiteDatabase, roomId: Long) {
        var count = 0
        db.select("SELECT COUNT(*) FROM $TABLE_TENANTS WHERE room_id = ?", roomId.toString()).use { c ->
            if (c.moveToFirst()) count = c.getInt(0)
        }
        db.update(TABLE_ROOMS, ContentValues().apply {
            put("status", if (count > 0) Room.STATUS_OCCUPIED else Room.STATUS_AVAILABLE)
        }, "id = ?", arrayOf(roomId.toString()))
    }

    // ==================== KHÁCH THUÊ (chỉ Admin) – CCCD mã hóa [YC 2] ====================
    private fun tenantValues(t: Tenant) = ContentValues().apply {
        put("full_name", t.fullName)
        put("phone", t.phone)
        put("id_card", FieldCrypto.encrypt(t.idCard)) // AES-256-GCM trước khi ghi DB
        put("hometown", t.hometown)
        put("room_id", t.roomId)
        put("start_date", t.startDate)
        put("deposit", t.deposit)
    }

    private fun queryTenants(db: SQLiteDatabase, where: String, vararg args: String): List<Tenant> {
        val list = mutableListOf<Tenant>()
        db.select(
            """
            SELECT t.id, t.full_name, t.phone, t.id_card, t.hometown,
                   t.room_id, IFNULL(r.name, 'Chưa xếp phòng'), t.start_date, t.deposit
            FROM $TABLE_TENANTS t LEFT JOIN $TABLE_ROOMS r ON t.room_id = r.id
            $where
            ORDER BY r.name ASC, t.full_name ASC
            """.trimIndent(),
            *args
        ).use { c ->
            while (c.moveToNext()) {
                list += Tenant(
                    id = c.getLong(0),
                    fullName = c.getString(1),
                    phone = c.getString(2),
                    idCard = FieldCrypto.decrypt(c.getString(3)),
                    hometown = c.getString(4) ?: "",
                    roomId = c.getLong(5),
                    roomName = c.getString(6) ?: "",
                    startDate = c.getString(7) ?: "",
                    deposit = c.getLong(8)
                )
            }
        }
        return list
    }

    fun getAllTenants(actorId: Long): List<Tenant> {
        val db = readableDatabase
        requireAdmin(db, actorId)
        return queryTenants(db, "")
    }

    /*
     * Không còn tự động gắn tài khoản USER vào phòng theo số điện thoại khi thêm khách thuê:
     * kẻ gian có thể đăng ký trước bằng SĐT của khách thật để được tự gắn vào phòng.
     * Admin gắn phòng cho tài khoản trong tab Quản trị sau khi xác minh.
     */
    fun insertTenant(actorId: Long, tenant: Tenant): Long {
        return writableDatabase.inTx {
            val actor = requireAdmin(this, actorId)
            val id = insert(TABLE_TENANTS, null, tenantValues(tenant))
            syncRoomStatus(this, tenant.roomId)
            audit(this, actor.id, actor.username, "TENANT_CREATE", "tenant", id, null,
                JSONObject().put("room_id", tenant.roomId).put("full_name", tenant.fullName).toString(), null)
            id
        }
    }

    fun updateTenant(actorId: Long, tenant: Tenant, oldRoomId: Long): Int {
        return writableDatabase.inTx {
            val actor = requireAdmin(this, actorId)
            val rows = update(TABLE_TENANTS, tenantValues(tenant), "id = ?", arrayOf(tenant.id.toString()))
            if (oldRoomId != tenant.roomId) {
                syncRoomStatus(this, oldRoomId)
                // Khách chuyển phòng -> gỡ liên kết tài khoản khỏi phòng cũ
                update(TABLE_USERS, ContentValues().apply { putNull("room_id") }, "phone = ? AND room_id = ?", arrayOf(tenant.phone.trim(), oldRoomId.toString()))
            }
            syncRoomStatus(this, tenant.roomId)
            audit(this, actor.id, actor.username, "TENANT_UPDATE", "tenant", tenant.id,
                JSONObject().put("room_id", oldRoomId).toString(), JSONObject().put("room_id", tenant.roomId).toString(), null)
            rows
        }
    }

    fun deleteTenant(actorId: Long, tenant: Tenant): Int {
        return writableDatabase.inTx {
            val actor = requireAdmin(this, actorId)
            if (tenant.phone.isNotBlank()) {
                update(TABLE_USERS, ContentValues().apply { putNull("room_id") }, "phone = ? AND room_id = ?", arrayOf(tenant.phone.trim(), tenant.roomId.toString()))
            }
            val rows = delete(TABLE_TENANTS, "id = ?", arrayOf(tenant.id.toString()))
            syncRoomStatus(this, tenant.roomId)
            audit(this, actor.id, actor.username, "TENANT_DELETE", "tenant", tenant.id, tenant.fullName, null, null)
            rows
        }
    }

    // ==================== HÓA ĐƠN [YC 3] ====================
    private fun queryInvoices(db: SQLiteDatabase, where: String, vararg args: String): List<Invoice> {
        val list = mutableListOf<Invoice>()
        db.select(
            """
            SELECT i.id, i.room_id, IFNULL(r.name, 'Phòng đã xóa'),
                   IFNULL((SELECT GROUP_CONCAT(t.full_name, ', ') FROM $TABLE_TENANTS t WHERE t.room_id = i.room_id), 'Khách thuê'),
                   i.month_year, i.room_price, i.old_electric, i.new_electric, i.electric_rate,
                   i.old_water, i.new_water, i.water_rate, i.service_fee, i.electric_cost, i.water_cost,
                   i.total_amount, i.is_paid, i.created_date, i.payment_method, i.paid_at
            FROM $TABLE_INVOICES i LEFT JOIN $TABLE_ROOMS r ON i.room_id = r.id
            $where
            ORDER BY i.is_paid ASC, i.id DESC
            """.trimIndent(),
            *args
        ).use { c ->
            while (c.moveToNext()) {
                list += Invoice(
                    id = c.getLong(0), roomId = c.getLong(1), roomName = c.getString(2) ?: "", tenantName = c.getString(3) ?: "",
                    monthYear = c.getString(4) ?: "", roomPrice = c.getLong(5),
                    oldElectric = c.getInt(6), newElectric = c.getInt(7), electricRate = c.getLong(8),
                    oldWater = c.getInt(9), newWater = c.getInt(10), waterRate = c.getLong(11),
                    serviceFee = c.getLong(12), electricCost = c.getLong(13), waterCost = c.getLong(14),
                    totalAmount = c.getLong(15), isPaid = c.getInt(16) == 1, createdDate = c.getString(17) ?: "",
                    paymentMethod = c.getString(18), paidAt = c.getString(19)
                )
            }
        }
        return list
    }

    fun getAllInvoices(actorId: Long): List<Invoice> {
        val db = readableDatabase
        requireAdmin(db, actorId)
        return queryInvoices(db, "")
    }

    private fun getInvoiceById(db: SQLiteDatabase, invoiceId: Long): Invoice? =
        queryInvoices(db, "WHERE i.id = ?", invoiceId.toString()).firstOrNull()

    /** Chỉ số cuối của phòng (để hiển thị "chỉ số cũ"); null nếu phòng chưa có hóa đơn. */
    fun getLastReadingsForRoom(roomId: Long): Pair<Int, Int>? {
        readableDatabase.select(
            "SELECT new_electric, new_water FROM $TABLE_INVOICES WHERE room_id = ? ORDER BY id DESC LIMIT 1",
            roomId.toString()
        ).use { c -> return if (c.moveToFirst()) c.getInt(0) to c.getInt(1) else null }
    }

    fun getRoomPrice(roomId: Long): Long? {
        readableDatabase.select("SELECT price FROM $TABLE_ROOMS WHERE id = ?", roomId.toString()).use { c ->
            return if (c.moveToFirst()) c.getLong(0) else null
        }
    }

    /** Xem trước số tiền – cùng công thức với lúc lưu, nhưng KẾT QUẢ KHÔNG BAO GIỜ được gửi ngược lại để lưu. */
    fun previewInvoice(roomId: Long, newElectric: Int, newWater: Int, initialOldElectric: Int?, initialOldWater: Int?): BillingCalculator.Breakdown? {
        val roomPrice = getRoomPrice(roomId) ?: return null
        val last = getLastReadingsForRoom(roomId)
        val oldE = last?.first ?: initialOldElectric ?: 0
        val oldW = last?.second ?: initialOldWater ?: 0
        val s = getBillingSettings()
        return try {
            BillingCalculator.calculate(oldE.toLong(), newElectric.toLong(), oldW.toLong(), newWater.toLong(), roomPrice, s.serviceFee,
                BillingCalculator.parseTiers(s.electricTiers, s.electricRate), BillingCalculator.parseTiers(s.waterTiers, s.waterRate))
        } catch (e: Exception) {
            null
        }
    }

    /**
     * Tạo hóa đơn: client CHỈ gửi phòng, kỳ, chỉ số mới (và chỉ số đầu kỳ nếu phòng chưa từng có hóa đơn).
     * Giá phòng, đơn giá, chỉ số cũ, tổng tiền đều lấy/tính tại đây. Hóa đơn mới luôn ở trạng thái CHƯA THANH TOÁN.
     */
    fun createInvoice(
        actorId: Long,
        roomId: Long,
        monthYear: String,
        newElectric: Int,
        newWater: Int,
        initialOldElectric: Int? = null,
        initialOldWater: Int? = null
    ): Long {
        require(MONTH_YEAR_REGEX.matches(monthYear)) { "Kỳ hóa đơn phải có dạng MM/yyyy" }
        return writableDatabase.inTx {
            val actor = requireAdmin(this, actorId)
            val roomPrice = getRoomPrice(roomId) ?: throw IllegalArgumentException("Phòng không tồn tại")
            var duplicated = false
            select("SELECT id FROM $TABLE_INVOICES WHERE room_id = ? AND month_year = ?", roomId.toString(), monthYear).use { c ->
                duplicated = c.moveToFirst()
            }
            require(!duplicated) { "Phòng này đã có hóa đơn kỳ $monthYear" }
            val last = getLastReadingsForRoom(roomId)
            val oldE = last?.first ?: (initialOldElectric ?: 0)
            val oldW = last?.second ?: (initialOldWater ?: 0)
            val s = getBillingSettings()
            val b = BillingCalculator.calculate(
                oldE.toLong(), newElectric.toLong(), oldW.toLong(), newWater.toLong(), roomPrice, s.serviceFee,
                BillingCalculator.parseTiers(s.electricTiers, s.electricRate), BillingCalculator.parseTiers(s.waterTiers, s.waterRate)
            )
            val id = insert(TABLE_INVOICES, null, ContentValues().apply {
                put("room_id", roomId); put("month_year", monthYear); put("room_price", roomPrice)
                put("old_electric", oldE); put("new_electric", newElectric); put("electric_rate", s.electricRate)
                put("old_water", oldW); put("new_water", newWater); put("water_rate", s.waterRate)
                put("service_fee", s.serviceFee); put("electric_cost", b.electricCost); put("water_cost", b.waterCost)
                put("electric_tiers", s.electricTiers); put("water_tiers", s.waterTiers)
                put("total_amount", b.total); put("is_paid", 0); put("created_date", today())
            })
            audit(this, actor.id, actor.username, "INVOICE_CREATE", "invoice", id, null, getInvoiceById(this, id)?.toAuditJson(), null)
            id
        }
    }

    /**
     * Sửa chỉ số của hóa đơn CHƯA thanh toán. Tổng tiền được tính lại bằng đơn giá đã "chốt"
     * trong hóa đơn. Bắt buộc ghi lý do; lưu giá trị cũ/mới vào audit log.
     */
    fun updateInvoiceReadings(actorId: Long, invoiceId: Long, newElectric: Int, newWater: Int, reason: String): Int {
        require(reason.trim().length >= 5) { "Vui lòng nhập lý do chỉnh sửa (tối thiểu 5 ký tự)" }
        return writableDatabase.inTx {
            val actor = requireAdmin(this, actorId)
            val before = getInvoiceById(this, invoiceId) ?: throw IllegalArgumentException("Hóa đơn không tồn tại")
            if (before.isPaid) throw IllegalStateException("Không thể sửa hóa đơn đã thanh toán")
            var eTiers = ""
            var wTiers = ""
            select("SELECT IFNULL(electric_tiers,''), IFNULL(water_tiers,'') FROM $TABLE_INVOICES WHERE id = ?", invoiceId.toString()).use { c ->
                if (c.moveToFirst()) { eTiers = c.getString(0); wTiers = c.getString(1) }
            }
            val b = BillingCalculator.calculate(
                before.oldElectric.toLong(), newElectric.toLong(), before.oldWater.toLong(), newWater.toLong(),
                before.roomPrice, before.serviceFee,
                BillingCalculator.parseTiers(eTiers, before.electricRate), BillingCalculator.parseTiers(wTiers, before.waterRate)
            )
            val rows = update(TABLE_INVOICES, ContentValues().apply {
                put("new_electric", newElectric); put("new_water", newWater)
                put("electric_cost", b.electricCost); put("water_cost", b.waterCost); put("total_amount", b.total)
            }, "id = ? AND is_paid = 0", arrayOf(invoiceId.toString()))
            audit(this, actor.id, actor.username, "INVOICE_UPDATE", "invoice", invoiceId,
                before.toAuditJson(), getInvoiceById(this, invoiceId)?.toAuditJson(), reason.trim())
            rows
        }
    }

    /**
     * Xác nhận THỦ CÔNG đã thu tiền mặt (chủ trọ trực tiếp nhận tiền).
     * Bản offline không có cổng thanh toán; ở kiến trúc online, trạng thái "Đã thanh toán" chỉ được
     * cập nhật qua webhook có chữ ký HMAC (xem secure-architecture/backend). Thao tác thủ công này:
     * chỉ Admin, bắt buộc ghi chú, ghi audit log đầy đủ người thực hiện / thời gian / giá trị cũ-mới.
     */
    fun confirmManualPayment(actorId: Long, invoiceId: Long, reason: String): Int {
        require(reason.trim().length >= 5) { "Vui lòng nhập ghi chú xác nhận (tối thiểu 5 ký tự)" }
        return writableDatabase.inTx {
            val actor = requireAdmin(this, actorId)
            val before = getInvoiceById(this, invoiceId) ?: throw IllegalArgumentException("Hóa đơn không tồn tại")
            if (before.isPaid) throw IllegalStateException("Hóa đơn đã được thanh toán")
            val rows = update(TABLE_INVOICES, ContentValues().apply {
                put("is_paid", 1); put("payment_method", Invoice.PAYMENT_MANUAL)
                put("paid_at", nowIso()); put("paid_by", actor.id)
            }, "id = ? AND is_paid = 0", arrayOf(invoiceId.toString()))
            audit(this, actor.id, actor.username, "PAYMENT_MANUAL_CONFIRM", "invoice", invoiceId,
                before.toAuditJson(), getInvoiceById(this, invoiceId)?.toAuditJson(), reason.trim())
            rows
        }
    }

    /** Hủy xác nhận thủ công (khi nhầm lẫn). Không áp dụng cho thanh toán đến từ cổng thanh toán. */
    fun revertManualPayment(actorId: Long, invoiceId: Long, reason: String): Int {
        require(reason.trim().length >= 5) { "Vui lòng nhập lý do hủy xác nhận (tối thiểu 5 ký tự)" }
        return writableDatabase.inTx {
            val actor = requireAdmin(this, actorId)
            val before = getInvoiceById(this, invoiceId) ?: throw IllegalArgumentException("Hóa đơn không tồn tại")
            if (!before.isPaid) throw IllegalStateException("Hóa đơn chưa thanh toán")
            if (before.paymentMethod == Invoice.PAYMENT_GATEWAY) throw SecurityException("Không thể hủy thanh toán đến từ cổng thanh toán")
            val rows = update(TABLE_INVOICES, ContentValues().apply {
                put("is_paid", 0); putNull("payment_method"); putNull("paid_at"); putNull("paid_by")
            }, "id = ?", arrayOf(invoiceId.toString()))
            audit(this, actor.id, actor.username, "PAYMENT_MANUAL_REVERT", "invoice", invoiceId,
                before.toAuditJson(), getInvoiceById(this, invoiceId)?.toAuditJson(), reason.trim())
            rows
        }
    }

    fun deleteInvoice(actorId: Long, invoiceId: Long, reason: String): Int {
        return writableDatabase.inTx {
            val actor = requireAdmin(this, actorId)
            val before = getInvoiceById(this, invoiceId) ?: throw IllegalArgumentException("Hóa đơn không tồn tại")
            if (before.isPaid) throw IllegalStateException("Không thể xóa hóa đơn đã thanh toán")
            val rows = delete(TABLE_INVOICES, "id = ? AND is_paid = 0", arrayOf(invoiceId.toString()))
            audit(this, actor.id, actor.username, "INVOICE_DELETE", "invoice", invoiceId, before.toAuditJson(), null, reason)
            rows
        }
    }

    // ==================== SAO LƯU [YC 6] ====================
    /**
     * Xuất bản sao nhất quán (consistent snapshot) của DB sang [target], vẫn được mã hóa SQLCipher
     * bằng cùng passphrase. Dùng ATTACH + sqlcipher_export thay vì copy file đang mở (tránh file hỏng).
     */
    @Synchronized
    fun backupTo(target: File) {
        if (target.exists()) target.delete()
        val db = writableDatabase
        val passphrase = DatabaseKeyProvider.getPassphrase(appContext)
        val path = target.absolutePath.replace("'", "''")
        db.rawExecSQL("ATTACH DATABASE '$path' AS backup KEY '$passphrase'")
        try {
            db.rawExecSQL("SELECT sqlcipher_export('backup')")
            db.rawExecSQL("PRAGMA backup.user_version = $DATABASE_VERSION")
        } finally {
            db.rawExecSQL("DETACH DATABASE backup")
        }
        audit(db, null, "SYSTEM", "DB_BACKUP", "database", null, null, target.name, null)
    }
}
