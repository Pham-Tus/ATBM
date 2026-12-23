package vn.qlpt.config

import at.favre.lib.crypto.bcrypt.BCrypt
import org.slf4j.LoggerFactory
import vn.qlpt.invoice.BillingCalculator
import vn.qlpt.invoice.backfillInvoiceTenants
import vn.qlpt.security.FieldEncryptor
import java.security.SecureRandom
import java.sql.Connection
import java.sql.Timestamp
import java.sql.Types
import java.time.Instant

/**
 * Khởi tạo lược đồ từ `schema.sql` trên classpath và nạp dữ liệu mẫu idempotent:
 * - Phần DDL chuẩn chạy trên cả PostgreSQL 16 và H2 (`MODE=PostgreSQL`).
 * - Phần PL/pgSQL trigger (`trg_protect_paid_invoice`, `trg_audit_append_only`) chỉ chạy khi
 *   `conn.metaData.databaseProductName` chứa `"PostgreSQL"`.
 * - Nếu DB chưa có người dùng / phòng: nạp `settings` mặc định, 5 phòng, 3 tài khoản mẫu
 *   (`admin`, `an`, `binh` — mật khẩu từ `QLPT_INITIAL_PASSWORD` hoặc tự sinh,
 *   BCrypt cost 12, `must_change_password = true`),
 *   3 khách thuê (CCCD mã hóa AES-256-GCM với AAD `tenants.id_card`) và 3 hóa đơn kỳ `11/2026`.
 */
object DatabaseSeeder {
    private const val PG_TRIGGER_MARKER = "-- === POSTGRESQL_TRIGGERS_START ==="
    private const val BCRYPT_COST = 12
    private const val INITIAL_PASSWORD_LENGTH = 14
    private val log = LoggerFactory.getLogger(DatabaseSeeder::class.java)

    fun initAndSeed() {
        val rawSchema = loadSchemaSql()
        val parts = rawSchema.split(PG_TRIGGER_MARKER, limit = 2)
        val standardDdl = parts[0]
        val pgTriggersDdl = parts.getOrNull(1).orEmpty()

        Database.tx { conn ->
            for (sql in splitSqlStatements(standardDdl)) {
                conn.createStatement().use { it.execute(sql) }
            }

            val isPostgres = conn.metaData.databaseProductName.contains("PostgreSQL", ignoreCase = true)
            if (isPostgres && pgTriggersDdl.isNotBlank()) {
                for (sql in splitSqlStatements(pgTriggersDdl)) {
                    conn.createStatement().use { it.execute(sql) }
                }
            }

            ensureDefaultSettings(conn)
            seedSampleDataIfEmpty(conn)
            backfillInvoiceTenants(conn)
        }
    }

    private fun loadSchemaSql(): String =
        DatabaseSeeder::class.java.classLoader.getResourceAsStream("schema.sql")
            ?.bufferedReader(Charsets.UTF_8)
            ?.use { it.readText() }
            ?: error("Không tìm thấy schema.sql trên classpath")

    private fun ensureDefaultSettings(conn: Connection) {
        val count = countRows(conn, "settings")
        if (count == 0) {
            conn.prepareStatement(
                """
                INSERT INTO settings(id, electric_rate, water_rate, service_fee, landlord_phone, electric_tiers, water_tiers)
                VALUES (1, 3500, 15000, 100000, '0909888999', '', '')
                """.trimIndent()
            ).use { it.executeUpdate() }
        }
    }

    private fun seedSampleDataIfEmpty(conn: Connection) {
        if (countRows(conn, "users") > 0 || countRows(conn, "rooms") > 0) return

        data class SeedRoom(val name: String, val price: Long, val area: Double, val status: Int, val description: String)
        val rooms = listOf(
            SeedRoom("Phòng 101", 2_500_000L, 20.0, 1, "Tầng 1, điều hòa Inverter, nóng lạnh, ban công thoáng"),
            SeedRoom("Phòng 102", 2_500_000L, 20.0, 1, "Tầng 1, điều hòa, nóng lạnh, kệ bếp riêng"),
            SeedRoom("Phòng 103", 2_200_000L, 18.0, 0, "Tầng 1, gác xép rộng, bình nóng lạnh"),
            SeedRoom("Phòng 201", 2_800_000L, 24.0, 1, "Tầng 2, full nội thất, cửa sổ lớn đón nắng"),
            SeedRoom("Phòng 202", 2_600_000L, 22.0, 0, "Tầng 2, điều hòa, kệ bếp, khóa vân tay")
        )

        val roomIds = rooms.map { r ->
            conn.prepareStatement(
                "INSERT INTO rooms(name, price, area, status, description) VALUES (?, ?, ?, ?, ?)",
                arrayOf("id")
            ).use { ps ->
                ps.setString(1, r.name)
                ps.setLong(2, r.price)
                ps.setDouble(3, r.area)
                ps.setInt(4, r.status)
                ps.setString(5, r.description)
                ps.executeUpdate()
                ps.generatedKeys.use { rs ->
                    check(rs.next()) { "Không lấy được id phòng vừa chèn" }
                    rs.getLong(1)
                }
            }
        }

        data class SeedUser(val username: String, val fullName: String, val phone: String, val role: String, val roomId: Long?)
        val users = listOf(
            SeedUser("admin", "Quản Trị Viên", "0909888999", "ADMIN", null),
            SeedUser("an", "Nguyễn Văn An", "0901234567", "USER", roomIds[0]),
            SeedUser("binh", "Trần Thị Bình", "0912345678", "USER", roomIds[1])
        )
        val initialPassword = AppConfig.initialPassword ?: generateInitialPassword().also {
            log.warn("Mật khẩu ban đầu của admin, an, binh (phải đổi ở lần đăng nhập đầu): {}", it)
        }
        val userIds = users.map { u ->
            val passwordHash = BCrypt.withDefaults().hashToString(BCRYPT_COST, initialPassword.toCharArray())
            conn.prepareStatement(
                """
                INSERT INTO users(username, password_hash, full_name, phone, phone_norm, role, room_id, is_active, must_change_password)
                VALUES (?, ?, ?, ?, ?, ?, ?, TRUE, TRUE)
                """.trimIndent(),
                arrayOf("id")
            ).use { ps ->
                ps.setString(1, u.username)
                ps.setString(2, passwordHash)
                ps.setString(3, u.fullName)
                ps.setString(4, u.phone)
                ps.setString(5, PhoneNormalizer.normalize(u.phone))
                ps.setString(6, u.role)
                if (u.roomId != null) ps.setLong(7, u.roomId) else ps.setNull(7, Types.BIGINT)
                ps.executeUpdate()
                ps.generatedKeys.use { rs ->
                    check(rs.next()) { "Không lấy được id người dùng vừa chèn" }
                    rs.getLong(1)
                }
            }
        }
        val adminId = userIds[0]

        data class SeedTenant(
            val fullName: String,
            val phone: String,
            val idCard: String,
            val hometown: String,
            val roomId: Long,
            val startDate: String,
            val deposit: Long
        )
        val tenants = listOf(
            SeedTenant("Nguyễn Văn An", "0901234567", "001099012345", "Nam Định", roomIds[0], "01/08/2026", 2_500_000L),
            SeedTenant("Trần Thị Bình", "0912345678", "036198004567", "Thái Bình", roomIds[1], "15/09/2026", 2_500_000L),
            SeedTenant("Lê Hoàng Nam", "0987654321", "040097008910", "Nghệ An", roomIds[3], "01/10/2026", 2_800_000L)
        )
        for (t in tenants) {
            conn.prepareStatement(
                """
                INSERT INTO tenants(full_name, phone, phone_norm, id_card_enc, id_card_bidx, id_card_masked, hometown, room_id, start_date, deposit)
                VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?)
                """.trimIndent()
            ).use { ps ->
                ps.setString(1, t.fullName)
                ps.setString(2, t.phone)
                ps.setString(3, PhoneNormalizer.normalize(t.phone))
                ps.setString(4, FieldEncryptor.encrypt(t.idCard, FieldEncryptor.TENANT_ID_CARD_AAD))
                ps.setString(5, FieldEncryptor.blindIndex(t.idCard))
                ps.setString(6, FieldEncryptor.mask(t.idCard))
                ps.setString(7, t.hometown)
                ps.setLong(8, t.roomId)
                ps.setString(9, t.startDate)
                ps.setLong(10, t.deposit)
                ps.executeUpdate()
            }
        }

        data class SeedInvoice(
            val roomId: Long,
            val roomPrice: Long,
            val oldE: Int,
            val newE: Int,
            val oldW: Int,
            val newW: Int,
            val fee: Long,
            val paid: Boolean,
            val createdAtIso: String
        )
        val invoices = listOf(
            SeedInvoice(roomIds[0], 2_500_000L, 120, 185, 30, 36, 100_000L, true, "2026-11-05T08:00:00Z"),
            SeedInvoice(roomIds[1], 2_500_000L, 80, 130, 18, 23, 100_000L, false, "2026-11-05T08:00:00Z"),
            SeedInvoice(roomIds[3], 2_800_000L, 210, 290, 40, 48, 120_000L, false, "2026-11-06T08:00:00Z")
        )
        val eTiers = BillingCalculator.parseTiers(null, 3500L)
        val wTiers = BillingCalculator.parseTiers(null, 15000L)
        for (inv in invoices) {
            val breakdown = BillingCalculator.calculate(
                oldElectric = inv.oldE.toLong(),
                newElectric = inv.newE.toLong(),
                oldWater = inv.oldW.toLong(),
                newWater = inv.newW.toLong(),
                roomPrice = inv.roomPrice,
                serviceFee = inv.fee,
                electricTiers = eTiers,
                waterTiers = wTiers
            )
            val createdTs = Timestamp.from(Instant.parse(inv.createdAtIso))
            conn.prepareStatement(
                """
                INSERT INTO invoices(
                    room_id, month_year, room_price,
                    old_electric, new_electric, electric_rate,
                    old_water, new_water, water_rate,
                    service_fee, electric_cost, water_cost,
                    electric_tiers, water_tiers, total_amount,
                    is_paid, payment_method, paid_at, paid_by,
                    created_by, created_at
                ) VALUES (?, '11/2026', ?, ?, ?, 3500, ?, ?, 15000, ?, ?, ?, '', '', ?, ?, ?, ?, ?, ?, ?)
                """.trimIndent()
            ).use { ps ->
                ps.setLong(1, inv.roomId)
                ps.setLong(2, inv.roomPrice)
                ps.setInt(3, inv.oldE)
                ps.setInt(4, inv.newE)
                ps.setInt(5, inv.oldW)
                ps.setInt(6, inv.newW)
                ps.setLong(7, inv.fee)
                ps.setLong(8, breakdown.electricCost)
                ps.setLong(9, breakdown.waterCost)
                ps.setLong(10, breakdown.total)
                ps.setBoolean(11, inv.paid)
                if (inv.paid) {
                    ps.setString(12, "MANUAL_CASH")
                    ps.setTimestamp(13, createdTs)
                    ps.setLong(14, adminId)
                } else {
                    ps.setNull(12, Types.VARCHAR)
                    ps.setNull(13, Types.TIMESTAMP)
                    ps.setNull(14, Types.BIGINT)
                }
                ps.setLong(15, adminId)
                ps.setTimestamp(16, createdTs)
                ps.executeUpdate()
            }
        }
    }

    /** Bỏ các ký tự dễ nhìn nhầm (0/O, 1/l/I) vì người dùng phải gõ lại mật khẩu này từ log. */
    private fun generateInitialPassword(): String {
        val alphabet = "ABCDEFGHJKLMNPQRSTUVWXYZabcdefghijkmnpqrstuvwxyz23456789"
        val random = SecureRandom()
        return String(CharArray(INITIAL_PASSWORD_LENGTH) { alphabet[random.nextInt(alphabet.length)] })
    }

    private fun countRows(conn: Connection, table: String): Int =
        conn.prepareStatement("SELECT COUNT(*) FROM $table").use { ps ->
            ps.executeQuery().use { rs ->
                rs.next()
                rs.getInt(1)
            }
        }

    /**
     * Tách danh sách câu lệnh SQL theo dấu `;` ở ngoài chuỗi `'...'` và khối PL/pgSQL `$$...$$`,
     * đồng thời bỏ qua chú thích dòng `-- ...`.
     */
    internal fun splitSqlStatements(script: String): List<String> {
        val statements = mutableListOf<String>()
        val current = StringBuilder()
        var inSingleQuote = false
        var inDollarQuote = false
        var i = 0
        while (i < script.length) {
            val ch = script[i]
            val next = if (i + 1 < script.length) script[i + 1] else '\u0000'

            if (!inSingleQuote && !inDollarQuote && ch == '-' && next == '-') {
                while (i < script.length && script[i] != '\n') i++
                continue
            }
            if (!inSingleQuote && ch == '$' && next == '$') {
                inDollarQuote = !inDollarQuote
                current.append("$$")
                i += 2
                continue
            }
            if (!inDollarQuote && ch == '\'') {
                inSingleQuote = !inSingleQuote
                current.append(ch)
                i++
                continue
            }
            if (!inSingleQuote && !inDollarQuote && ch == ';') {
                val stmt = current.toString().trim()
                if (stmt.isNotEmpty()) statements += stmt
                current.setLength(0)
                i++
                continue
            }
            current.append(ch)
            i++
        }
        val trailing = current.toString().trim()
        if (trailing.isNotEmpty()) statements += trailing
        return statements
    }
}
