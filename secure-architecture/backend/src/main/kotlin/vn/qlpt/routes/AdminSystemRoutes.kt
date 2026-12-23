package vn.qlpt.routes

import at.favre.lib.crypto.bcrypt.BCrypt
import io.ktor.http.HttpStatusCode
import io.ktor.server.request.receive
import io.ktor.server.response.respond
import io.ktor.server.routing.Route
import io.ktor.server.routing.delete
import io.ktor.server.routing.get
import io.ktor.server.routing.patch
import io.ktor.server.routing.post
import io.ktor.server.routing.put
import io.ktor.server.routing.route
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import vn.qlpt.audit.AuditLogger
import vn.qlpt.auth.LoginGuard
import vn.qlpt.auth.RefreshTokenService
import vn.qlpt.config.Database
import vn.qlpt.config.PhoneNormalizer
import vn.qlpt.invoice.BillingCalculator
import vn.qlpt.invoice.readBankAccount
import vn.qlpt.model.AdminCreateUserRequest
import vn.qlpt.model.AdminResetPasswordRequest
import vn.qlpt.model.AdminUpdateUserRequest
import vn.qlpt.model.AuditLogDto
import vn.qlpt.model.BankAccountDto
import vn.qlpt.model.BillingSettingsDto
import vn.qlpt.model.BillingSettingsRequest
import vn.qlpt.model.DashboardStatsDto
import vn.qlpt.model.ToggleActiveRequest
import vn.qlpt.security.Authz
import vn.qlpt.security.DomainConflictException
import vn.qlpt.security.DomainValidationException
import vn.qlpt.security.NotFoundException
import vn.qlpt.security.PasswordPolicy
import vn.qlpt.security.UserStore
import vn.qlpt.security.checkDomain
import vn.qlpt.security.requireDomain
import java.sql.Connection
import java.sql.Types
import java.time.format.DateTimeFormatter

private const val ADMIN_BCRYPT_COST = 12

/**
 * API Quản trị Hệ thống (`/admin/users`, `/admin/settings`, `/admin/dashboard`, `/admin/audit-logs`).
 * Mọi route bắt buộc `Authz.requireAdmin(call)`:
 * - Chống phone-squatting đồng bộ với `/auth/register`.
 * - Cấm Admin tự khóa, tự hạ quyền, tự xóa tài khoản đang đăng nhập.
 * - Thu hồi toàn bộ Refresh Token khi khóa tài khoản, đổi vai trò hoặc đặt lại mật khẩu.
 */
fun Route.adminSystemRoutes() {
    route("/admin") {
        route("/users") {
            get {
                Authz.requireAdmin(call)
                val users = Database.tx { c -> UserStore.findAll(c).map { it.toDto() } }
                call.respond(users)
            }

            post {
                val admin = Authz.requireAdmin(call)
                val req = call.receive<AdminCreateUserRequest>()
                val username = req.username.trim()
                val fullName = req.fullName.trim()
                val phone = req.phone.trim()
                val phoneNorm = PhoneNormalizer.normalize(phone)
                val role = req.role.trim().uppercase()

                requireDomain(username.length >= 3 && username.none { it.isWhitespace() }) {
                    "Tên đăng nhập tối thiểu 3 ký tự, không chứa khoảng trắng"
                }
                requireDomain(!PhoneNormalizer.isPhoneLike(username)) {
                    "Tên đăng nhập không được giống số điện thoại"
                }
                requireDomain(fullName.isNotBlank()) { "Vui lòng nhập họ và tên" }
                requireDomain(PhoneNormalizer.isPhoneLike(phone) && phoneNorm.length >= 9) {
                    "Vui lòng nhập số điện thoại hợp lệ"
                }
                requireDomain(role == "ADMIN" || role == "USER") { "Vai trò không hợp lệ" }
                PasswordPolicy.validate(req.password)?.let { throw DomainValidationException(message = it) }

                val roomId = req.roomId?.takeIf { it > 0 }
                if (req.roomId != null && req.roomId <= 0) {
                    throw DomainValidationException(message = "Phòng không hợp lệ")
                }

                val passwordHash = BCrypt.withDefaults().hashToString(ADMIN_BCRYPT_COST, req.password.toCharArray())

                val created = Database.tx { c ->
                    checkDomain(!UserStore.usernameExists(c, username)) { "Tên đăng nhập này đã tồn tại" }
                    checkDomain(!UserStore.phoneNormExists(c, phoneNorm)) { "Số điện thoại này đã được đăng ký" }
                    if (roomId != null) {
                        requireDomain(roomExists(c, roomId)) { "Phòng không tồn tại" }
                    }

                    val id = c.prepareStatement(
                        """
                        INSERT INTO users(
                            username, password_hash, full_name, phone, phone_norm,
                            role, room_id, is_active, must_change_password
                        ) VALUES (?, ?, ?, ?, ?, ?, ?, ?, TRUE)
                        """.trimIndent(),
                        arrayOf("id")
                    ).use { ps ->
                        ps.setString(1, username)
                        ps.setString(2, passwordHash)
                        ps.setString(3, fullName)
                        ps.setString(4, phone)
                        ps.setString(5, phoneNorm)
                        ps.setString(6, role)
                        if (roomId != null) ps.setLong(7, roomId) else ps.setNull(7, Types.BIGINT)
                        ps.setBoolean(8, req.isActive)
                        ps.executeUpdate()
                        ps.generatedKeys.use { rs ->
                            check(rs.next()) { "Không lấy được mã tài khoản vừa tạo" }
                            rs.getLong(1)
                        }
                    }

                    AuditLogger.log(
                        actorId = admin.id,
                        action = "USER_CREATE",
                        entity = "user",
                        entityId = id,
                        newValue = buildJsonObject {
                            put("username", username)
                            put("role", role)
                            if (roomId != null) put("roomId", roomId) else put("roomId", JsonNull)
                            put("isActive", req.isActive)
                        }.toString(),
                        ip = call.clientIp(),
                        conn = c,
                        actorUsername = admin.username
                    )
                    UserStore.findById(c, id)!!.toDto()
                }
                call.respond(HttpStatusCode.Created, created)
            }

            put("/{id}") {
                val admin = Authz.requireAdmin(call)
                val targetId = call.requirePathId()
                val req = call.receive<AdminUpdateUserRequest>()
                val fullName = req.fullName.trim()
                val phone = req.phone.trim()
                val phoneNorm = PhoneNormalizer.normalize(phone)
                val role = req.role.trim().uppercase()

                requireDomain(fullName.isNotBlank()) { "Vui lòng nhập họ và tên" }
                requireDomain(PhoneNormalizer.isPhoneLike(phone) && phoneNorm.length >= 9) {
                    "Vui lòng nhập số điện thoại hợp lệ"
                }
                requireDomain(role == "ADMIN" || role == "USER") { "Vai trò không hợp lệ" }
                if (req.roomId != null && req.roomId <= 0) {
                    throw DomainValidationException(message = "Phòng không hợp lệ")
                }
                if (targetId == admin.id && (role != "ADMIN" || !req.isActive)) {
                    throw DomainConflictException(message = "Không thể tự hạ quyền hoặc tự khóa tài khoản đang đăng nhập")
                }

                val roomId = req.roomId?.takeIf { it > 0 }
                val updated = Database.tx { c ->
                    val before = UserStore.findById(c, targetId) ?: throw NotFoundException()
                    checkDomain(!UserStore.phoneNormExists(c, phoneNorm, excludeUserId = targetId)) {
                        "Số điện thoại này đã được đăng ký"
                    }
                    if (roomId != null) {
                        requireDomain(roomExists(c, roomId)) { "Phòng không tồn tại" }
                    }

                    c.prepareStatement(
                        """
                        UPDATE users
                        SET full_name = ?, phone = ?, phone_norm = ?, role = ?, room_id = ?, is_active = ?
                        WHERE id = ?
                        """.trimIndent()
                    ).use { ps ->
                        ps.setString(1, fullName)
                        ps.setString(2, phone)
                        ps.setString(3, phoneNorm)
                        ps.setString(4, role)
                        if (roomId != null) ps.setLong(5, roomId) else ps.setNull(5, Types.BIGINT)
                        ps.setBoolean(6, req.isActive)
                        ps.setLong(7, targetId)
                        ps.executeUpdate()
                    }

                    if (!req.isActive || before.role != role) {
                        RefreshTokenService.revokeAllForUser(targetId, c)
                    }

                    AuditLogger.log(
                        actorId = admin.id,
                        action = "USER_UPDATE",
                        entity = "user",
                        entityId = targetId,
                        oldValue = buildJsonObject {
                            put("role", before.role)
                            if (before.roomId != null) put("roomId", before.roomId) else put("roomId", JsonNull)
                            put("isActive", before.isActive)
                        }.toString(),
                        newValue = buildJsonObject {
                            put("role", role)
                            if (roomId != null) put("roomId", roomId) else put("roomId", JsonNull)
                            put("isActive", req.isActive)
                        }.toString(),
                        ip = call.clientIp(),
                        conn = c,
                        actorUsername = admin.username
                    )
                    UserStore.findById(c, targetId)!!.toDto()
                }
                call.respond(updated)
            }

            post("/{id}/reset-password") {
                val admin = Authz.requireAdmin(call)
                val targetId = call.requirePathId()
                val req = call.receive<AdminResetPasswordRequest>()
                PasswordPolicy.validate(req.newPassword)?.let { throw DomainValidationException(message = it) }

                val newHash = BCrypt.withDefaults().hashToString(ADMIN_BCRYPT_COST, req.newPassword.toCharArray())
                val updated = Database.tx { c ->
                    UserStore.findById(c, targetId) ?: throw NotFoundException()
                    c.prepareStatement(
                        "UPDATE users SET password_hash = ?, must_change_password = TRUE WHERE id = ?"
                    ).use { ps ->
                        ps.setString(1, newHash)
                        ps.setLong(2, targetId)
                        ps.executeUpdate()
                    }
                    RefreshTokenService.revokeAllForUser(targetId, c)
                    AuditLogger.log(
                        actorId = admin.id,
                        action = "USER_RESET_PASSWORD",
                        entity = "user",
                        entityId = targetId,
                        ip = call.clientIp(),
                        conn = c,
                        actorUsername = admin.username
                    )
                    UserStore.findById(c, targetId)!!.toDto()
                }
                LoginGuard.onSuccess(LoginGuard.userKey(targetId))
                call.respond(updated)
            }

            patch("/{id}/active") {
                val admin = Authz.requireAdmin(call)
                val targetId = call.requirePathId()
                val req = call.receive<ToggleActiveRequest>()

                if (targetId == admin.id) {
                    throw DomainConflictException(message = "Không thể tự khóa tài khoản đang đăng nhập")
                }

                val updated = Database.tx { c ->
                    val before = UserStore.findById(c, targetId) ?: throw NotFoundException()
                    c.prepareStatement("UPDATE users SET is_active = ? WHERE id = ?").use { ps ->
                        ps.setBoolean(1, req.isActive)
                        ps.setLong(2, targetId)
                        ps.executeUpdate()
                    }
                    if (!req.isActive) {
                        RefreshTokenService.revokeAllForUser(targetId, c)
                    }
                    AuditLogger.log(
                        actorId = admin.id,
                        action = if (req.isActive) "USER_UNLOCK" else "USER_LOCK",
                        entity = "user",
                        entityId = targetId,
                        oldValue = buildJsonObject { put("isActive", before.isActive) }.toString(),
                        newValue = buildJsonObject { put("isActive", req.isActive) }.toString(),
                        ip = call.clientIp(),
                        conn = c,
                        actorUsername = admin.username
                    )
                    UserStore.findById(c, targetId)!!.toDto()
                }
                call.respond(updated)
            }

            delete("/{id}") {
                val admin = Authz.requireAdmin(call)
                val targetId = call.requirePathId()

                if (targetId == admin.id) {
                    throw DomainConflictException(message = "Không thể tự xóa tài khoản đang đăng nhập")
                }

                Database.tx { c ->
                    val before = UserStore.findById(c, targetId) ?: throw NotFoundException()
                    RefreshTokenService.revokeAllForUser(targetId, c)
                    c.prepareStatement("DELETE FROM login_attempts WHERE attempt_key = ?").use { ps ->
                        ps.setString(1, LoginGuard.userKey(targetId))
                        ps.executeUpdate()
                    }
                    c.prepareStatement("DELETE FROM users WHERE id = ?").use { ps ->
                        ps.setLong(1, targetId)
                        ps.executeUpdate()
                    }
                    AuditLogger.log(
                        actorId = admin.id,
                        action = "USER_DELETE",
                        entity = "user",
                        entityId = targetId,
                        oldValue = buildJsonObject {
                            put("username", before.username)
                            put("role", before.role)
                        }.toString(),
                        ip = call.clientIp(),
                        conn = c,
                        actorUsername = admin.username
                    )
                }
                call.respond(HttpStatusCode.NoContent)
            }
        }

        route("/settings") {
            get {
                Authz.requireAdmin(call)
                call.respond(Database.tx { c -> readBillingSettings(c) })
            }

            put {
                val admin = Authz.requireAdmin(call)
                val req = call.receive<BillingSettingsRequest>()
                val landlordPhone = req.landlordPhone.trim()
                val electricTiers = req.electricTiers.trim()
                val waterTiers = req.waterTiers.trim()

                requireDomain(req.electricRate in 0L..1_000_000L) { "Đơn giá điện không hợp lệ" }
                requireDomain(req.waterRate in 0L..1_000_000L) { "Đơn giá nước không hợp lệ" }
                requireDomain(req.serviceFee in 0L..100_000_000L) { "Phí dịch vụ không hợp lệ" }
                requireDomain(landlordPhone.isNotBlank()) { "Vui lòng nhập số điện thoại chủ trọ" }
                validateTiersSyntax(electricTiers, req.electricRate, "điện")
                validateTiersSyntax(waterTiers, req.waterRate, "nước")

                val target = BillingSettingsDto(
                    electricRate = req.electricRate,
                    waterRate = req.waterRate,
                    serviceFee = req.serviceFee,
                    landlordPhone = landlordPhone,
                    electricTiers = electricTiers,
                    waterTiers = waterTiers
                )

                val saved = Database.tx { c ->
                    val before = readBillingSettings(c)
                    val updatedRows = c.prepareStatement(
                        """
                        UPDATE settings
                        SET electric_rate = ?, water_rate = ?, service_fee = ?,
                            landlord_phone = ?, electric_tiers = ?, water_tiers = ?
                        WHERE id = 1
                        """.trimIndent()
                    ).use { ps ->
                        ps.setLong(1, target.electricRate)
                        ps.setLong(2, target.waterRate)
                        ps.setLong(3, target.serviceFee)
                        ps.setString(4, target.landlordPhone)
                        ps.setString(5, target.electricTiers)
                        ps.setString(6, target.waterTiers)
                        ps.executeUpdate()
                    }
                    if (updatedRows == 0) {
                        c.prepareStatement(
                            """
                            INSERT INTO settings(id, electric_rate, water_rate, service_fee, landlord_phone, electric_tiers, water_tiers)
                            VALUES (1, ?, ?, ?, ?, ?, ?)
                            """.trimIndent()
                        ).use { ps ->
                            ps.setLong(1, target.electricRate)
                            ps.setLong(2, target.waterRate)
                            ps.setLong(3, target.serviceFee)
                            ps.setString(4, target.landlordPhone)
                            ps.setString(5, target.electricTiers)
                            ps.setString(6, target.waterTiers)
                            ps.executeUpdate()
                        }
                    }
                    AuditLogger.log(
                        actorId = admin.id,
                        action = "SETTINGS_UPDATE",
                        entity = "settings",
                        entityId = 1L,
                        oldValue = settingsAuditJson(before),
                        newValue = settingsAuditJson(target),
                        ip = call.clientIp(),
                        conn = c,
                        actorUsername = admin.username
                    )
                    target
                }
                call.respond(saved)
            }

            // Tách khỏi PUT /settings để app bản cũ lưu đơn giá không xóa mất tài khoản ngân hàng,
            // và để GET /settings/public không lộ số tài khoản cho người chưa thuê phòng.
            route("/bank-account") {
                get {
                    Authz.requireAdmin(call)
                    call.respond(Database.tx { c -> readBankAccount(c) } ?: BankAccountDto("", "", ""))
                }

                put {
                    val admin = Authz.requireAdmin(call)
                    val req = call.receive<BankAccountDto>()
                    val target = BankAccountDto(
                        bankBin = req.bankBin.trim(),
                        accountNumber = req.accountNumber.filterNot { it.isWhitespace() },
                        accountName = req.accountName.trim()
                    )
                    requireDomain(BANK_BIN_REGEX.matches(target.bankBin)) { "Vui lòng chọn ngân hàng" }
                    requireDomain(BANK_ACCOUNT_REGEX.matches(target.accountNumber)) { "Số tài khoản gồm 6 đến 19 chữ số hoặc chữ cái không dấu" }
                    requireDomain(target.accountName.length in 2..100) { "Vui lòng nhập tên chủ tài khoản" }

                    Database.tx { c ->
                        val before = readBankAccount(c)
                        val updatedRows = c.prepareStatement(
                            "UPDATE settings SET bank_bin = ?, bank_account_number = ?, bank_account_name = ? WHERE id = 1"
                        ).use { ps ->
                            ps.setString(1, target.bankBin)
                            ps.setString(2, target.accountNumber)
                            ps.setString(3, target.accountName)
                            ps.executeUpdate()
                        }
                        check(updatedRows == 1) { "Thiếu dòng cấu hình settings" }
                        AuditLogger.log(
                            actorId = admin.id,
                            action = "BANK_ACCOUNT_UPDATE",
                            entity = "settings",
                            entityId = 1L,
                            oldValue = before?.let { Json.encodeToString(BankAccountDto.serializer(), it) },
                            newValue = Json.encodeToString(BankAccountDto.serializer(), target),
                            ip = call.clientIp(),
                            conn = c,
                            actorUsername = admin.username
                        )
                    }
                    call.respond(target)
                }
            }
        }

        get("/dashboard") {
            Authz.requireAdmin(call)
            val stats = Database.tx { c -> computeDashboardStats(c) }
            call.respond(stats)
        }

        get("/audit-logs") {
            Authz.requireAdmin(call)
            val limit = call.request.queryParameters["limit"]?.toIntOrNull()?.coerceIn(1, 500) ?: 200
            val logs = Database.tx { c -> queryAuditLogs(c, limit) }
            call.respond(logs)
        }
    }
}

private val BANK_BIN_REGEX = Regex("^\\d{6}$")
private val BANK_ACCOUNT_REGEX = Regex("^[A-Za-z0-9]{6,19}$")

internal fun readBillingSettings(c: Connection): BillingSettingsDto =
    c.prepareStatement(
        "SELECT electric_rate, water_rate, service_fee, landlord_phone, electric_tiers, water_tiers FROM settings WHERE id = 1"
    ).use { ps ->
        ps.executeQuery().use { rs ->
            if (rs.next()) {
                BillingSettingsDto(
                    electricRate = rs.getLong(1),
                    waterRate = rs.getLong(2),
                    serviceFee = rs.getLong(3),
                    landlordPhone = rs.getString(4) ?: "0909888999",
                    electricTiers = rs.getString(5) ?: "",
                    waterTiers = rs.getString(6) ?: ""
                )
            } else {
                BillingSettingsDto(3500L, 15000L, 100000L, "0909888999", "", "")
            }
        }
    }

private fun validateTiersSyntax(config: String, flatPrice: Long, label: String) {
    if (config.isBlank()) return
    val tiers = try {
        BillingCalculator.parseTiers(config, flatPrice)
    } catch (e: DomainValidationException) {
        throw DomainValidationException(message = "Cấu hình bậc thang $label không hợp lệ: ${e.message}")
    }
    var prevLimit = 0L
    for (i in 0 until tiers.size - 1) {
        val limit = tiers[i].upTo
            ?: throw DomainValidationException(message = "Chỉ bậc cuối của $label mới được dùng '-'")
        requireDomain(limit > prevLimit) { "Ngưỡng bậc thang $label phải tăng dần và lớn hơn 0" }
        prevLimit = limit
    }
}

private fun roomExists(c: Connection, roomId: Long): Boolean =
    c.prepareStatement("SELECT 1 FROM rooms WHERE id = ?").use { ps ->
        ps.setLong(1, roomId)
        ps.executeQuery().use { it.next() }
    }

private fun computeDashboardStats(c: Connection): DashboardStatsDto {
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

    c.prepareStatement("SELECT status, COUNT(*) FROM rooms GROUP BY status").use { ps ->
        ps.executeQuery().use { rs ->
            while (rs.next()) {
                val count = rs.getInt(2)
                totalRooms += count
                if (rs.getInt(1) == 1) occupiedRooms += count else availableRooms += count
            }
        }
    }
    c.prepareStatement("SELECT COUNT(*), COALESCE(SUM(deposit), 0) FROM tenants WHERE ended_at IS NULL").use { ps ->
        ps.executeQuery().use { rs ->
            if (rs.next()) {
                totalTenants = rs.getInt(1)
                totalDeposit = rs.getLong(2)
            }
        }
    }
    c.prepareStatement("SELECT is_paid, COUNT(*), COALESCE(SUM(total_amount), 0) FROM invoices GROUP BY is_paid").use { ps ->
        ps.executeQuery().use { rs ->
            while (rs.next()) {
                if (rs.getBoolean(1)) {
                    paidInvoices += rs.getInt(2)
                    paidAmount += rs.getLong(3)
                } else {
                    unpaidInvoices += rs.getInt(2)
                    unpaidAmount += rs.getLong(3)
                }
            }
        }
    }
    c.prepareStatement("SELECT role, is_active, COUNT(*) FROM users GROUP BY role, is_active").use { ps ->
        ps.executeQuery().use { rs ->
            while (rs.next()) {
                val count = rs.getInt(3)
                totalUsers += count
                if ("ADMIN".equals(rs.getString(1), ignoreCase = true)) adminCount += count
                if (rs.getBoolean(2)) activeUsers += count
            }
        }
    }

    return DashboardStatsDto(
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

private fun queryAuditLogs(c: Connection, limit: Int): List<AuditLogDto> =
    c.prepareStatement(
        """
        SELECT id, actor_id, actor_username, action, entity, entity_id,
               old_value, new_value, reason, ip, created_at
        FROM audit_logs
        ORDER BY id DESC
        LIMIT ?
        """.trimIndent()
    ).use { ps ->
        ps.setInt(1, limit)
        ps.executeQuery().use { rs ->
            buildList {
                while (rs.next()) {
                    val actorId = rs.getLong(2).takeUnless { rs.wasNull() }
                    val entityId = rs.getLong(6).takeUnless { rs.wasNull() }
                    add(
                        AuditLogDto(
                            id = rs.getLong(1),
                            actorId = actorId,
                            actorUsername = rs.getString(3) ?: "SYSTEM",
                            action = rs.getString(4),
                            entity = rs.getString(5),
                            entityId = entityId,
                            oldValue = rs.getString(7),
                            newValue = rs.getString(8),
                            reason = rs.getString(9),
                            ip = rs.getString(10),
                            createdAt = rs.getTimestamp(11)?.toInstant()?.atZone(VN_ZONE)
                                ?.format(DateTimeFormatter.ISO_OFFSET_DATE_TIME) ?: ""
                        )
                    )
                }
            }
        }
    }

private fun settingsAuditJson(s: BillingSettingsDto): String = buildJsonObject {
    put("electricRate", s.electricRate)
    put("waterRate", s.waterRate)
    put("serviceFee", s.serviceFee)
    put("landlordPhone", s.landlordPhone)
    put("electricTiers", s.electricTiers)
    put("waterTiers", s.waterTiers)
}.toString()
