package vn.qlpt.config

import at.favre.lib.crypto.bcrypt.BCrypt
import vn.qlpt.invoice.BillingCalculator
import vn.qlpt.security.FieldEncryptor
import java.sql.Connection
import java.sql.Timestamp
import java.sql.Types
import java.time.Instant

/**
 * Khởi tạo lược đồ từ `schema.sql` trên classpath, tự di trú dữ liệu cũ idempotent và nạp dữ liệu mẫu:
 * - Phần DDL chuẩn chạy trên cả PostgreSQL 16 và H2 (`MODE=PostgreSQL`).
 * - Phần PL/pgSQL trigger (`trg_protect_paid_invoice`, `trg_audit_append_only`) chỉ chạy khi
 *   `conn.metaData.databaseProductName` chứa `"PostgreSQL"`.
 * - Nếu DB chưa có dữ liệu: nạp 5 tài khoản mẫu 3 vai trò (`admin`, `chutro`, `an`, `binh`, `khachmoi`
 *   — mật khẩu `123456`, BCrypt cost 12, `must_change_password = true`), 2 dãy trọ mẫu thuộc `chutro`
 *   (Dãy A và Dãy B đều có `"Phòng 101"` và bảng giá điện/nước/dịch vụ riêng), 3 khách thuê (CCCD AES-256-GCM)
 *   và 3 hóa đơn kỳ `11/2026`.
 */
object DatabaseSeeder {
    private const val PG_TRIGGER_MARKER = "-- === POSTGRESQL_TRIGGERS_START ==="
    private const val BCRYPT_COST = 12

    fun initAndSeed() {
        val rawSchema = loadSchemaSql()
        val parts = rawSchema.split(PG_TRIGGER_MARKER, limit = 2)
        val standardDdl = parts[0]
        val pgTriggersDdl = parts.getOrNull(1).orEmpty()

        Database.tx { conn ->
            val isPostgres = conn.metaData.databaseProductName.contains("PostgreSQL", ignoreCase = true)
            migrateLegacySchemaIfPresent(conn, isPostgres)

            for (sql in splitSqlStatements(standardDdl)) {
                conn.createStatement().use { it.execute(sql) }
            }

            ensureUsersRoomForeignKey(conn)

            if (isPostgres && pgTriggersDdl.isNotBlank()) {
                for (sql in splitSqlStatements(pgTriggersDdl)) {
                    conn.createStatement().use { it.execute(sql) }
                }
            }

            ensureDefaultSettings(conn)
            seedSampleDataIfEmpty(conn)
        }
    }

    /**
     * Nâng cấp an toàn cho volume PostgreSQL cũ (nếu từng chạy bản 2 vai trò trước đó):
     * chuyển role `'USER'` -> `'TENANT'`, thêm `boarding_houses` mặc định, gắn `rooms.house_id` và `tenants.user_id`.
     */
    private fun migrateLegacySchemaIfPresent(conn: Connection, isPostgres: Boolean) {
        if (!tableExists(conn, "users")) return

        if (isPostgres) {
            conn.createStatement().use { st ->
                st.execute("ALTER TABLE users DROP CONSTRAINT IF EXISTS users_role_check")
            }
        }
        conn.prepareStatement("UPDATE users SET role = 'TENANT' WHERE role = 'USER'").use { it.executeUpdate() }
        if (isPostgres) {
            conn.createStatement().use { st ->
                st.execute("ALTER TABLE users ADD CONSTRAINT users_role_check CHECK (role IN ('ADMIN', 'LANDLORD', 'TENANT'))")
            }
        }

        if (tableExists(conn, "rooms") && !columnExists(conn, "rooms", "house_id")) {
            conn.createStatement().use { st ->
                st.execute(
                    """
                    CREATE TABLE IF NOT EXISTS boarding_houses (
                        id             BIGSERIAL PRIMARY KEY,
                        landlord_id    BIGINT NOT NULL REFERENCES users(id) ON DELETE RESTRICT,
                        name           TEXT NOT NULL,
                        address        TEXT NOT NULL DEFAULT '',
                        contact_phone  TEXT NOT NULL DEFAULT '',
                        electric_rate  BIGINT NOT NULL DEFAULT 3500 CHECK (electric_rate >= 0),
                        water_rate     BIGINT NOT NULL DEFAULT 15000 CHECK (water_rate >= 0),
                        service_fee    BIGINT NOT NULL DEFAULT 100000 CHECK (service_fee >= 0),
                        electric_tiers TEXT NOT NULL DEFAULT '',
                        water_tiers    TEXT NOT NULL DEFAULT '',
                        created_at     TIMESTAMP WITH TIME ZONE NOT NULL DEFAULT now(),
                        UNIQUE (landlord_id, name)
                    )
                    """.trimIndent()
                )
            }
            val landlordId = ensureDefaultLandlordForLegacyDb(conn)
            val houseId = conn.prepareStatement(
                "INSERT INTO boarding_houses(landlord_id, name, address, contact_phone) VALUES (?, 'Dãy A - Cơ sở chính', '', '0909888999')",
                arrayOf("id")
            ).use { ps ->
                ps.setLong(1, landlordId)
                ps.executeUpdate()
                ps.generatedKeys.use { rs -> rs.next(); rs.getLong(1) }
            }
            conn.createStatement().use { st ->
                if (isPostgres) {
                    st.execute("ALTER TABLE rooms DROP CONSTRAINT IF EXISTS rooms_name_key")
                }
                st.execute("ALTER TABLE rooms ADD COLUMN house_id BIGINT")
                st.execute("UPDATE rooms SET house_id = $houseId WHERE house_id IS NULL")
                st.execute("ALTER TABLE rooms ALTER COLUMN house_id SET NOT NULL")
                st.execute("ALTER TABLE rooms ADD CONSTRAINT fk_rooms_house FOREIGN KEY (house_id) REFERENCES boarding_houses(id) ON DELETE RESTRICT")
                st.execute("ALTER TABLE rooms ADD CONSTRAINT uq_rooms_house_name UNIQUE (house_id, name)")
            }
        }

        if (tableExists(conn, "tenants") && !columnExists(conn, "tenants", "user_id")) {
            conn.createStatement().use { st ->
                st.execute("ALTER TABLE tenants ADD COLUMN user_id BIGINT REFERENCES users(id) ON DELETE SET NULL")
            }
        }

        if (tableExists(conn, "boarding_houses") && !columnExists(conn, "boarding_houses", "billing_day")) {
            conn.createStatement().use { st ->
                st.execute("ALTER TABLE boarding_houses ADD COLUMN billing_day INT NOT NULL DEFAULT 1")
                st.execute("ALTER TABLE boarding_houses ADD COLUMN auto_generate_invoices BOOLEAN NOT NULL DEFAULT TRUE")
                st.execute("ALTER TABLE boarding_houses ADD COLUMN bank_name TEXT NOT NULL DEFAULT ''")
                st.execute("ALTER TABLE boarding_houses ADD COLUMN bank_account_number TEXT NOT NULL DEFAULT ''")
                st.execute("ALTER TABLE boarding_houses ADD COLUMN bank_account_name TEXT NOT NULL DEFAULT ''")
                st.execute("ALTER TABLE boarding_houses ADD COLUMN bank_bin TEXT NOT NULL DEFAULT ''")
            }
        }

        if (tableExists(conn, "invoices") && !columnExists(conn, "invoices", "status")) {
            conn.createStatement().use { st ->
                st.execute("ALTER TABLE invoices ADD COLUMN status TEXT NOT NULL DEFAULT 'PUBLISHED'")
            }
        }
    }

    private fun ensureDefaultLandlordForLegacyDb(conn: Connection): Long {
        conn.prepareStatement("SELECT id FROM users WHERE role = 'LANDLORD' ORDER BY id LIMIT 1").use { ps ->
            ps.executeQuery().use { rs -> if (rs.next()) return rs.getLong(1) }
        }
        val hash = BCrypt.withDefaults().hashToString(BCRYPT_COST, "123456".toCharArray())
        return conn.prepareStatement(
            """
            INSERT INTO users(username, password_hash, full_name, phone, phone_norm, role, room_id, is_active, must_change_password)
            VALUES ('chutro', ?, 'Chủ Trọ Mẫu', '0908888999', '0908888999', 'LANDLORD', NULL, TRUE, TRUE)
            """.trimIndent(),
            arrayOf("id")
        ).use { ps ->
            ps.setString(1, hash)
            ps.executeUpdate()
            ps.generatedKeys.use { rs -> rs.next(); rs.getLong(1) }
        }
    }

    private fun ensureUsersRoomForeignKey(conn: Connection) {
        val exists = conn.prepareStatement(
            """
            SELECT COUNT(*) FROM information_schema.table_constraints
            WHERE lower(table_schema) = 'public'
              AND lower(table_name) = 'users'
              AND lower(constraint_name) = 'fk_users_room'
            """.trimIndent()
        ).use { ps ->
            ps.executeQuery().use { rs -> rs.next() && rs.getInt(1) > 0 }
        }
        if (!exists) {
            conn.createStatement().use { st ->
                st.execute("ALTER TABLE users ADD CONSTRAINT fk_users_room FOREIGN KEY (room_id) REFERENCES rooms(id) ON DELETE SET NULL")
            }
        }
    }

    private fun tableExists(conn: Connection, table: String): Boolean =
        conn.prepareStatement(
            "SELECT COUNT(*) FROM information_schema.tables WHERE lower(table_schema) = 'public' AND lower(table_name) = ?"
        ).use { ps ->
            ps.setString(1, table.lowercase())
            ps.executeQuery().use { rs -> rs.next() && rs.getInt(1) > 0 }
        }

    private fun columnExists(conn: Connection, table: String, column: String): Boolean =
        conn.prepareStatement(
            "SELECT COUNT(*) FROM information_schema.columns WHERE lower(table_schema) = 'public' AND lower(table_name) = ? AND lower(column_name) = ?"
        ).use { ps ->
            ps.setString(1, table.lowercase())
            ps.setString(2, column.lowercase())
            ps.executeQuery().use { rs -> rs.next() && rs.getInt(1) > 0 }
        }

    private fun loadSchemaSql(): String =
        DatabaseSeeder::class.java.classLoader.getResourceAsStream("schema.sql")
            ?.bufferedReader(Charsets.UTF_8)
            ?.use { it.readText() }
            ?: error("Không tìm thấy schema.sql trên classpath")

    private fun ensureDefaultSettings(conn: Connection) {
        if (countRows(conn, "settings") == 0) {
            conn.prepareStatement(
                """
                INSERT INTO settings(id, electric_rate, water_rate, service_fee, landlord_phone, electric_tiers, water_tiers)
                VALUES (1, 3500, 15000, 100000, '0909888999', '', '')
                """.trimIndent()
            ).use { it.executeUpdate() }
        }
    }

    private fun insertUser(
        conn: Connection,
        username: String,
        fullName: String,
        phone: String,
        role: String,
        roomId: Long?
    ): Long {
        val passwordHash = BCrypt.withDefaults().hashToString(BCRYPT_COST, "123456".toCharArray())
        return conn.prepareStatement(
            """
            INSERT INTO users(username, password_hash, full_name, phone, phone_norm, role, room_id, is_active, must_change_password)
            VALUES (?, ?, ?, ?, ?, ?, ?, TRUE, TRUE)
            """.trimIndent(),
            arrayOf("id")
        ).use { ps ->
            ps.setString(1, username)
            ps.setString(2, passwordHash)
            ps.setString(3, fullName)
            ps.setString(4, phone)
            ps.setString(5, PhoneNormalizer.normalize(phone))
            ps.setString(6, role)
            if (roomId != null) ps.setLong(7, roomId) else ps.setNull(7, Types.BIGINT)
            ps.executeUpdate()
            ps.generatedKeys.use { rs ->
                check(rs.next()) { "Không lấy được id người dùng vừa chèn" }
                rs.getLong(1)
            }
        }
    }

    private fun seedSampleDataIfEmpty(conn: Connection) {
        if (countRows(conn, "users") > 0 || countRows(conn, "rooms") > 0) return

        // 1. Tạo Admin hệ thống và Chủ trọ mẫu trước
        insertUser(conn, "admin", "Quản Trị Hệ Thống", "0909000000", "ADMIN", null)
        val landlordId = insertUser(conn, "chutro", "Nguyễn Chủ Trọ", "0909888999", "LANDLORD", null)

        // 2. Tạo 2 Dãy trọ mẫu thuộc Chủ trọ 'chutro' (bảng giá điện/nước/dịch vụ riêng biệt)
        data class SeedHouse(
            val name: String,
            val address: String,
            val contactPhone: String,
            val electricRate: Long,
            val waterRate: Long,
            val serviceFee: Long
        )
        val houses = listOf(
            SeedHouse("Dãy A - Cơ sở Cầu Giấy", "Ngõ 165 Xuân Thủy, Cầu Giấy, Hà Nội", "0909888999", 3500L, 15000L, 100_000L),
            SeedHouse("Dãy B - Cơ sở Đống Đa", "Ngõ 41 Thái Hà, Đống Đa, Hà Nội", "0909888999", 3800L, 18000L, 120_000L)
        )
        val houseIds = houses.map { h ->
            conn.prepareStatement(
                """
                INSERT INTO boarding_houses(
                    landlord_id, name, address, contact_phone,
                    electric_rate, water_rate, service_fee, electric_tiers, water_tiers,
                    billing_day, auto_generate_invoices, bank_name, bank_account_number, bank_account_name, bank_bin
                )
                VALUES (?, ?, ?, ?, ?, ?, ?, '', '', 1, TRUE, 'Vietcombank', '0011001932418', 'NGUYEN CHU TRO', '970436')
                """.trimIndent(),
                arrayOf("id")
            ).use { ps ->
                ps.setLong(1, landlordId)
                ps.setString(2, h.name)
                ps.setString(3, h.address)
                ps.setString(4, h.contactPhone)
                ps.setLong(5, h.electricRate)
                ps.setLong(6, h.waterRate)
                ps.setLong(7, h.serviceFee)
                ps.executeUpdate()
                ps.generatedKeys.use { rs ->
                    check(rs.next()) { "Không lấy được id dãy trọ vừa chèn" }
                    rs.getLong(1)
                }
            }
        }
        val houseA = houseIds[0]
        val houseB = houseIds[1]

        // 3. Tạo 5 phòng mẫu (cả Dãy A và Dãy B đều có "Phòng 101" để kiểm chứng UNIQUE(house_id, name))
        data class SeedRoom(val houseId: Long, val name: String, val price: Long, val area: Double, val status: Int, val description: String)
        val rooms = listOf(
            SeedRoom(houseA, "Phòng 101", 2_500_000L, 20.0, 1, "Tầng 1 Dãy A, điều hòa Inverter, nóng lạnh, ban công thoáng"),
            SeedRoom(houseA, "Phòng 102", 2_500_000L, 20.0, 1, "Tầng 1 Dãy A, điều hòa, nóng lạnh, kệ bếp riêng"),
            SeedRoom(houseA, "Phòng 103", 2_200_000L, 18.0, 0, "Tầng 1 Dãy A, gác xép rộng, bình nóng lạnh"),
            SeedRoom(houseB, "Phòng 101", 2_600_000L, 22.0, 0, "Tầng 1 Dãy B, điều hòa, kệ bếp, khóa vân tay"),
            SeedRoom(houseB, "Phòng 201", 2_800_000L, 24.0, 1, "Tầng 2 Dãy B, full nội thất, cửa sổ lớn đón nắng")
        )

        val roomIds = rooms.map { r ->
            conn.prepareStatement(
                "INSERT INTO rooms(house_id, name, price, area, status, description) VALUES (?, ?, ?, ?, ?, ?)",
                arrayOf("id")
            ).use { ps ->
                ps.setLong(1, r.houseId)
                ps.setString(2, r.name)
                ps.setLong(3, r.price)
                ps.setDouble(4, r.area)
                ps.setInt(5, r.status)
                ps.setString(6, r.description)
                ps.executeUpdate()
                ps.generatedKeys.use { rs ->
                    check(rs.next()) { "Không lấy được id phòng vừa chèn" }
                    rs.getLong(1)
                }
            }
        }

        // 4. Tạo 3 tài khoản Khách thuê mẫu: 'an' (Dãy A - P.101), 'binh' (Dãy A - P.102), 'khachmoi' (chưa có phòng để demo QR)
        val anUserId = insertUser(conn, "an", "Nguyễn Văn An", "0901234567", "TENANT", roomIds[0])
        val binhUserId = insertUser(conn, "binh", "Trần Thị Bình", "0912345678", "TENANT", roomIds[1])
        insertUser(conn, "khachmoi", "Lê Khách Mới", "0922333444", "TENANT", null)

        // 5. Tạo 3 hồ sơ khách thuê (CCCD mã hóa AES-256-GCM)
        data class SeedTenant(
            val userId: Long?,
            val fullName: String,
            val phone: String,
            val idCard: String,
            val hometown: String,
            val roomId: Long,
            val startDate: String,
            val deposit: Long
        )
        val tenants = listOf(
            SeedTenant(anUserId, "Nguyễn Văn An", "0901234567", "001099012345", "Nam Định", roomIds[0], "01/08/2026", 2_500_000L),
            SeedTenant(binhUserId, "Trần Thị Bình", "0912345678", "036198004567", "Thái Bình", roomIds[1], "15/09/2026", 2_500_000L),
            SeedTenant(null, "Lê Hoàng Nam", "0987654321", "040097008910", "Nghệ An", roomIds[4], "01/10/2026", 2_800_000L)
        )
        for (t in tenants) {
            conn.prepareStatement(
                """
                INSERT INTO tenants(user_id, full_name, phone, phone_norm, id_card_enc, id_card_bidx, id_card_masked, hometown, room_id, start_date, deposit)
                VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)
                """.trimIndent()
            ).use { ps ->
                if (t.userId != null) ps.setLong(1, t.userId) else ps.setNull(1, Types.BIGINT)
                ps.setString(2, t.fullName)
                ps.setString(3, t.phone)
                ps.setString(4, PhoneNormalizer.normalize(t.phone))
                ps.setString(5, FieldEncryptor.encrypt(t.idCard, FieldEncryptor.TENANT_ID_CARD_AAD))
                ps.setString(6, FieldEncryptor.blindIndex(t.idCard))
                ps.setString(7, FieldEncryptor.mask(t.idCard))
                ps.setString(8, t.hometown)
                ps.setLong(9, t.roomId)
                ps.setString(10, t.startDate)
                ps.setLong(11, t.deposit)
                ps.executeUpdate()
            }
        }

        // 6. Tạo 3 hóa đơn kỳ 11/2026 đúng theo đơn giá từng dãy trọ
        data class SeedInvoice(
            val roomId: Long,
            val roomPrice: Long,
            val oldE: Int,
            val newE: Int,
            val eRate: Long,
            val oldW: Int,
            val newW: Int,
            val wRate: Long,
            val fee: Long,
            val paid: Boolean,
            val createdAtIso: String
        )
        val invoices = listOf(
            SeedInvoice(roomIds[0], 2_500_000L, 120, 185, 3500L, 30, 36, 15000L, 100_000L, true, "2026-11-05T08:00:00Z"),
            SeedInvoice(roomIds[1], 2_500_000L, 80, 130, 3500L, 18, 23, 15000L, 100_000L, false, "2026-11-05T08:00:00Z"),
            SeedInvoice(roomIds[4], 2_800_000L, 210, 290, 3800L, 40, 48, 18000L, 120_000L, false, "2026-11-06T08:00:00Z")
        )
        for (inv in invoices) {
            val eTiers = BillingCalculator.parseTiers(null, inv.eRate)
            val wTiers = BillingCalculator.parseTiers(null, inv.wRate)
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
                ) VALUES (?, '11/2026', ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, '', '', ?, ?, ?, ?, ?, ?, ?)
                """.trimIndent()
            ).use { ps ->
                ps.setLong(1, inv.roomId)
                ps.setLong(2, inv.roomPrice)
                ps.setInt(3, inv.oldE)
                ps.setInt(4, inv.newE)
                ps.setLong(5, inv.eRate)
                ps.setInt(6, inv.oldW)
                ps.setInt(7, inv.newW)
                ps.setLong(8, inv.wRate)
                ps.setLong(9, inv.fee)
                ps.setLong(10, breakdown.electricCost)
                ps.setLong(11, breakdown.waterCost)
                ps.setLong(12, breakdown.total)
                ps.setBoolean(13, inv.paid)
                if (inv.paid) {
                    ps.setString(14, "MANUAL_CASH")
                    ps.setTimestamp(15, createdTs)
                    ps.setLong(16, landlordId)
                } else {
                    ps.setNull(14, Types.VARCHAR)
                    ps.setNull(15, Types.TIMESTAMP)
                    ps.setNull(16, Types.BIGINT)
                }
                ps.setLong(17, landlordId)
                ps.setTimestamp(18, createdTs)
                ps.executeUpdate()
            }
        }
    }

    private fun countRows(conn: Connection, table: String): Int =
        conn.prepareStatement("SELECT COUNT(*) FROM $table").use { ps ->
            ps.executeQuery().use { rs ->
                rs.next()
                rs.getInt(1)
            }
        }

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
