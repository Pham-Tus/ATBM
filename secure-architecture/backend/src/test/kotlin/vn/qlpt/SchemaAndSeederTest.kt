package vn.qlpt

import at.favre.lib.crypto.bcrypt.BCrypt
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import vn.qlpt.config.AppConfig
import vn.qlpt.config.Database
import vn.qlpt.config.DatabaseSeeder
import vn.qlpt.config.PhoneNormalizer
import vn.qlpt.model.AuthResponse
import vn.qlpt.model.ErrorResponse
import vn.qlpt.model.LoginRequest
import vn.qlpt.model.TenantPortalDto
import vn.qlpt.model.UserDto
import vn.qlpt.security.FieldEncryptor
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

class SchemaAndSeederTest {

    @Test
    fun `seeder creates 3-role accounts two boarding houses with duplicate room name and forces password change`() {
        TestDbSupport.resetAndSeed()
        Database.tx { c ->
            c.prepareStatement(
                "SELECT username, password_hash, role, must_change_password, phone_norm, room_id FROM users ORDER BY id"
            ).use { ps ->
                ps.executeQuery().use { rs ->
                    assertTrue(rs.next())
                    assertEquals("admin", rs.getString("username"))
                    assertEquals("ADMIN", rs.getString("role"))
                    assertTrue(rs.getBoolean("must_change_password"))
                    assertEquals("0909000000", rs.getString("phone_norm"))
                    assertTrue(BCrypt.verifyer().verify("123456".toCharArray(), rs.getString("password_hash")).verified)

                    assertTrue(rs.next())
                    assertEquals("chutro", rs.getString("username"))
                    assertEquals("LANDLORD", rs.getString("role"))
                    assertTrue(rs.getBoolean("must_change_password"))
                    assertEquals("0909888999", rs.getString("phone_norm"))

                    assertTrue(rs.next())
                    assertEquals("an", rs.getString("username"))
                    assertEquals("TENANT", rs.getString("role"))
                    assertTrue(rs.getBoolean("must_change_password"))
                    assertTrue(rs.getLong("room_id") > 0L)

                    assertTrue(rs.next())
                    assertEquals("binh", rs.getString("username"))
                    assertEquals("TENANT", rs.getString("role"))
                    assertTrue(rs.getBoolean("must_change_password"))
                    assertTrue(rs.getLong("room_id") > 0L)

                    assertTrue(rs.next())
                    assertEquals("khachmoi", rs.getString("username"))
                    assertEquals("TENANT", rs.getString("role"))
                    assertTrue(rs.getBoolean("must_change_password"))
                    rs.getLong("room_id")
                    assertTrue(rs.wasNull(), "khachmoi phải ở trạng thái chưa gắn phòng để demo quét QR")
                }
            }

            // 2 dãy trọ thuộc chủ trọ 'chutro', mỗi dãy có bảng giá riêng và cả 2 dãy đều có 'Phòng 101'
            c.prepareStatement(
                "SELECT id, name, electric_rate, water_rate, service_fee FROM boarding_houses ORDER BY id"
            ).use { ps ->
                ps.executeQuery().use { rs ->
                    assertTrue(rs.next())
                    assertTrue(rs.getString("name").contains("Dãy A"))
                    assertEquals(3500L, rs.getLong("electric_rate"))
                    assertEquals(15000L, rs.getLong("water_rate"))
                    assertEquals(100000L, rs.getLong("service_fee"))

                    assertTrue(rs.next())
                    assertTrue(rs.getString("name").contains("Dãy B"))
                    assertEquals(3800L, rs.getLong("electric_rate"))
                    assertEquals(18000L, rs.getLong("water_rate"))
                    assertEquals(120000L, rs.getLong("service_fee"))
                }
            }

            c.prepareStatement("SELECT COUNT(*) FROM rooms WHERE name = 'Phòng 101'").use { ps ->
                ps.executeQuery().use { rs ->
                    assertTrue(rs.next())
                    assertEquals(2, rs.getInt(1), "Phòng 101 phải tồn tại hợp lệ ở cả Dãy A và Dãy B")
                }
            }

            c.prepareStatement("SELECT id_card_enc, id_card_bidx, id_card_masked, phone_norm FROM tenants WHERE full_name = 'Nguyễn Văn An'").use { ps ->
                ps.executeQuery().use { rs ->
                    assertTrue(rs.next())
                    val enc = rs.getString("id_card_enc")
                    assertTrue(enc.startsWith("v1:"))
                    assertEquals("001099012345", FieldEncryptor.decrypt(enc, FieldEncryptor.TENANT_ID_CARD_AAD))
                    assertEquals(FieldEncryptor.blindIndex("001099012345"), rs.getString("id_card_bidx"))
                    assertEquals("********2345", rs.getString("id_card_masked"))
                    assertEquals("0901234567", rs.getString("phone_norm"))
                }
            }

            c.prepareStatement("SELECT COUNT(*) FROM invoices WHERE month_year = '11/2026'").use { ps ->
                ps.executeQuery().use { rs ->
                    assertTrue(rs.next())
                    assertEquals(3, rs.getInt(1))
                }
            }
        }

        // Gọi lần 2 không nhân đôi dữ liệu
        DatabaseSeeder.initAndSeed()
        val houseCount = Database.tx { c ->
            c.prepareStatement("SELECT COUNT(*) FROM boarding_houses").use { it.executeQuery().run { next(); getInt(1) } }
        }
        val roomCount = Database.tx { c ->
            c.prepareStatement("SELECT COUNT(*) FROM rooms").use { it.executeQuery().run { next(); getInt(1) } }
        }
        val userCount = Database.tx { c ->
            c.prepareStatement("SELECT COUNT(*) FROM users").use { it.executeQuery().run { next(); getInt(1) } }
        }
        val tenantCount = Database.tx { c ->
            c.prepareStatement("SELECT COUNT(*) FROM tenants").use { it.executeQuery().run { next(); getInt(1) } }
        }
        assertEquals(2, houseCount)
        assertEquals(5, roomCount)
        assertEquals(5, userCount)
        assertEquals(3, tenantCount)
        assertNull(AppConfig.s3Bucket)
    }

    @Test
    fun `phone normalizer converts plus84 prefix and strips non digits`() {
        assertEquals("0901234567", PhoneNormalizer.normalize("+84 901-234.567"))
        assertEquals("0901234567", PhoneNormalizer.normalize("+84901234567"))
        assertEquals("0901234567", PhoneNormalizer.normalize("0901 234 567"))
    }

    @Test
    fun `api dtos roundtrip cleanly with kotlinx serialization`() {
        val json = Json { encodeDefaults = true }
        val user = UserDto(
            id = 1L,
            username = "an",
            fullName = "Nguyễn Văn An",
            phone = "0901234567",
            role = "TENANT",
            roomId = 101L,
            roomName = "Phòng 101",
            isActive = true,
            createdAt = "2026-12-09T00:00:00Z",
            mustChangePassword = true
        )
        val authPayload = json.encodeToString(AuthResponse("acc", "ref", 900L, user))
        val decodedAuth = json.decodeFromString<AuthResponse>(authPayload)
        assertEquals("an", decodedAuth.user.username)
        assertEquals("TENANT", decodedAuth.user.role)
        assertTrue(decodedAuth.user.mustChangePassword)

        val loginReq = json.decodeFromString<LoginRequest>("""{"identifier":"0901234567","password":"secret"}""")
        assertEquals(false, loginReq.rememberMe)

        val portal = TenantPortalDto(
            user = user,
            myRoom = null,
            myTenantProfile = null,
            myInvoices = emptyList(),
            landlordPhone = "0909888999"
        )
        assertEquals("0909888999", json.decodeFromString<TenantPortalDto>(json.encodeToString(portal)).landlordPhone)

        val err = json.decodeFromString<ErrorResponse>(json.encodeToString(ErrorResponse("ACCOUNT_LOCKED", "Tài khoản tạm khóa", 900L)))
        assertEquals(900L, err.retryAfterSeconds)
    }

    @Test
    fun `postgresql trigger statements in schema sql split without breaking dollar quoted functions`() {
        val raw = DatabaseSeeder::class.java.classLoader.getResourceAsStream("schema.sql")!!
            .bufferedReader(Charsets.UTF_8).use { it.readText() }
        val pgPart = raw.substringAfter("-- === POSTGRESQL_TRIGGERS_START ===")
        val stmts = DatabaseSeeder.splitSqlStatements(pgPart)
        assertEquals(6, stmts.size)
        assertTrue(stmts[0].startsWith("CREATE OR REPLACE FUNCTION protect_paid_invoice()"))
        assertTrue(stmts[2].contains("trg_protect_paid_invoice"))
        assertTrue(stmts[3].startsWith("CREATE OR REPLACE FUNCTION forbid_audit_change()"))
        assertTrue(stmts[5].contains("trg_audit_append_only"))
    }
}
