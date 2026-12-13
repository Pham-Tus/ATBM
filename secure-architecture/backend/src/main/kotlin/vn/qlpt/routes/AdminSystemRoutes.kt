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
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import vn.qlpt.audit.AuditLogger
import vn.qlpt.auth.LoginGuard
import vn.qlpt.auth.RefreshTokenService
import vn.qlpt.auth.sanitizeDisplayName
import vn.qlpt.config.Database
import vn.qlpt.config.PhoneNormalizer
import vn.qlpt.invoice.BillingCalculator
import vn.qlpt.model.AdminCreateUserRequest
import vn.qlpt.model.AdminResetPasswordRequest
import vn.qlpt.model.AdminUpdateUserRequest
import vn.qlpt.model.AuditLogDto
import vn.qlpt.model.BillingSettingsDto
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

private fun normalizeRoleInput(rawRole: String): String {
    val upper = rawRole.trim().uppercase()
    return if (upper == "USER") "TENANT" else upper
}

/**
 * API Quản trị Hệ thống cho Website Admin (`/admin/users`, `/admin/dashboard`, `/admin/audit-logs`).
 * Mọi route bắt buộc `Authz.requireAdmin(call)` (`role == ADMIN`):
 * - Hỗ trợ 3 vai trò `ADMIN`, `LANDLORD`, `TENANT`.
 * - Cấm Admin tự khóa, tự hạ quyền, tự xóa tài khoản đang đăng nhập.
 * - Cấm xóa hoặc hạ quyền tài khoản `LANDLORD` đang sở hữu Dãy trọ có dữ liệu (409 Conflict).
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
                val fullName = sanitizeDisplayName(req.fullName)
                val phone = req.phone.trim()
                val phoneNorm = PhoneNormalizer.normalize(phone)
                val role = normalizeRoleInput(req.role)

                PasswordPolicy.validateUsername(username)?.let { throw DomainValidationException(message = it) }
                requireDomain(fullName.isNotBlank() && fullName.length <= 100 && !fullName.contains('<') && !fullName.contains('>')) {
                    "Vui lòng nhập họ và tên hợp lệ"
                }
                requireDomain(PhoneNormalizer.isPhoneLike(phone) && phoneNorm.length >= 9) {
                    "Vui lòng nhập số điện thoại hợp lệ"
                }
                requireDomain(role in UserStore.VALID_ROLES) { "Vai trò không hợp lệ (chỉ chấp nhận ADMIN, LANDLORD, TENANT)" }
                PasswordPolicy.validate(req.password, username, phoneNorm)
                    ?.let { throw DomainValidationException(message = it) }

                if (req.roomId != null && req.roomId <= 0) {
                    throw DomainValidationException(message = "Phòng không hợp lệ")
                }
                val roomId = if (role == "TENANT") req.roomId?.takeIf { it > 0 } else null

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
                val fullName = sanitizeDisplayName(req.fullName)
                val phone = req.phone.trim()
                val phoneNorm = PhoneNormalizer.normalize(phone)
                val role = normalizeRoleInput(req.role)

                requireDomain(fullName.isNotBlank() && fullName.length <= 100 && !fullName.contains('<') && !fullName.contains('>')) {
                    "Vui lòng nhập họ và tên hợp lệ"
                }
                requireDomain(PhoneNormalizer.isPhoneLike(phone) && phoneNorm.length >= 9) {
                    "Vui lòng nhập số điện thoại hợp lệ"
                }
                requireDomain(role in UserStore.VALID_ROLES) { "Vai trò không hợp lệ" }
                if (req.roomId != null && req.roomId <= 0) {
                    throw DomainValidationException(message = "Phòng không hợp lệ")
                }
                if (targetId == admin.id && (role != "ADMIN" || !req.isActive)) {
                    throw DomainConflictException(message = "Không thể tự hạ quyền hoặc tự khóa tài khoản đang đăng nhập")
                }

                val roomId = if (role == "TENANT") req.roomId?.takeIf { it > 0 } else null
                val updated = Database.tx { c ->
                    val before = UserStore.findById(c, targetId) ?: throw NotFoundException()
                    if (before.role == "LANDLORD" && role != "LANDLORD" && UserStore.countHousesOwnedBy(c, targetId) > 0) {
                        throw DomainConflictException(
                            message = "Chủ trọ này đang sở hữu dãy trọ có dữ liệu, không thể hạ quyền hoặc đổi vai trò. Vui lòng dùng Khóa tài khoản nếu cần ngừng quyền truy cập."
                        )
                    }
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

                val updated = Database.tx { c ->
                    val target = UserStore.findById(c, targetId) ?: throw NotFoundException()
                    PasswordPolicy.validate(req.newPassword, target.username, target.phoneNorm)
                        ?.let { throw DomainValidationException(message = it) }
                    val newHash = BCrypt.withDefaults().hashToString(ADMIN_BCRYPT_COST, req.newPassword.toCharArray())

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
                    if (UserStore.countHousesOwnedBy(c, targetId) > 0) {
                        throw DomainConflictException(
                            message = "Chủ trọ này đang sở hữu dãy trọ có dữ liệu, không thể xóa. Vui lòng dùng Khóa tài khoản để bảo toàn lịch sử."
                        )
                    }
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

        get("/dashboard") {
            Authz.requireAdmin(call)
            val stats = Database.tx { c -> computeAdminDashboardStats(c) }
            call.respond(stats)
        }

        get("/audit-logs") {
            Authz.requireAdmin(call)
            val limit = call.request.queryParameters["limit"]?.toIntOrNull()?.coerceIn(1, 500) ?: 200
            val actionFilter = call.request.queryParameters["action"]?.trim()?.takeIf { it.isNotEmpty() }
            val logs = Database.tx { c -> queryAuditLogs(c, limit, actionFilter) }
            call.respond(logs)
        }
    }
}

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

internal fun validateTiersSyntax(config: String, flatPrice: Long, label: String) {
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

private fun computeAdminDashboardStats(c: Connection): DashboardStatsDto {
    var totalHouses = 0
    var totalRooms = 0
    var availableRooms = 0
    var occupiedRooms = 0
    var totalTenants = 0
    var totalUsers = 0
    var adminCount = 0
    var landlordCount = 0
    var tenantCount = 0
    var activeUsers = 0
    var lockedUsers = 0
    var totalAuditLogs = 0

    c.prepareStatement("SELECT COUNT(*) FROM boarding_houses").use { ps ->
        ps.executeQuery().use { rs -> if (rs.next()) totalHouses = rs.getInt(1) }
    }
    c.prepareStatement("SELECT status, COUNT(*) FROM rooms GROUP BY status").use { ps ->
        ps.executeQuery().use { rs ->
            while (rs.next()) {
                val count = rs.getInt(2)
                totalRooms += count
                if (rs.getInt(1) == 1) occupiedRooms += count else availableRooms += count
            }
        }
    }
    c.prepareStatement("SELECT COUNT(*) FROM tenants").use { ps ->
        ps.executeQuery().use { rs -> if (rs.next()) totalTenants = rs.getInt(1) }
    }
    c.prepareStatement("SELECT role, is_active, COUNT(*) FROM users GROUP BY role, is_active").use { ps ->
        ps.executeQuery().use { rs ->
            while (rs.next()) {
                val role = rs.getString(1)?.uppercase().orEmpty()
                val active = rs.getBoolean(2)
                val count = rs.getInt(3)
                totalUsers += count
                when (role) {
                    "ADMIN" -> adminCount += count
                    "LANDLORD" -> landlordCount += count
                    else -> tenantCount += count
                }
                if (active) activeUsers += count else lockedUsers += count
            }
        }
    }
    c.prepareStatement("SELECT COUNT(*) FROM audit_logs").use { ps ->
        ps.executeQuery().use { rs -> if (rs.next()) totalAuditLogs = rs.getInt(1) }
    }

    return DashboardStatsDto(
        totalHouses = totalHouses,
        totalRooms = totalRooms,
        availableRooms = availableRooms,
        occupiedRooms = occupiedRooms,
        totalTenants = totalTenants,
        totalUsers = totalUsers,
        adminCount = adminCount,
        landlordCount = landlordCount,
        tenantCount = tenantCount,
        activeUsers = activeUsers,
        lockedUsers = lockedUsers,
        totalAuditLogs = totalAuditLogs
    )
}

private fun queryAuditLogs(c: Connection, limit: Int, actionFilter: String?): List<AuditLogDto> {
    val sql = if (actionFilter == null) {
        """
        SELECT id, actor_id, actor_username, action, entity, entity_id,
               old_value, new_value, reason, ip, created_at
        FROM audit_logs
        ORDER BY id DESC
        LIMIT ?
        """.trimIndent()
    } else {
        """
        SELECT id, actor_id, actor_username, action, entity, entity_id,
               old_value, new_value, reason, ip, created_at
        FROM audit_logs
        WHERE upper(action) LIKE ?
        ORDER BY id DESC
        LIMIT ?
        """.trimIndent()
    }
    return c.prepareStatement(sql).use { ps ->
        if (actionFilter == null) {
            ps.setInt(1, limit)
        } else {
            ps.setString(1, "%${actionFilter.uppercase()}%")
            ps.setInt(2, limit)
        }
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
}
