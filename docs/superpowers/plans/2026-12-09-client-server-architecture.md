# Client–Server Architecture Implementation Plan

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:subagent-driven-development (recommended) or superpowers:executing-plans to implement this plan task-by-task. Steps use checkbox (`- [ ]`) syntax for tracking.

**Goal:** Chuyển đổi ứng dụng Android Quản lý Phòng trọ từ mô hình offline cục bộ sang kiến trúc Client–Server trực tuyến hoàn chỉnh chạy trên Docker (PostgreSQL 16 + Kotlin/Ktor + Nginx HTTPS TLS 1.2/1.3) kèm lớp Cache SQLCipher chỉ đọc trên Android.

**Architecture:** Backend Kotlin/Ktor trong `secure-architecture/backend/` là nguồn chân lý duy nhất xử lý xác thực JWT + xoay vòng Refresh Token, phân quyền RBAC/chống IDOR, mã hóa AES-256-GCM cho CCCD, tính tiền điện nước bậc thang, Webhook thanh toán HMAC-SHA256 và Audit Log bất biến trên PostgreSQL, đặt sau Nginx TLS 1.2/1.3 cổng `8443`. Ứng dụng Android `app/` gọi REST API bất đồng bộ qua Kotlin Coroutines + Retrofit/OkHttp (tin cậy Local Root CA ở bản `debug`, CA hệ thống ở bản `release`) và dùng SQLCipher làm bộ nhớ đệm chỉ đọc khi mất mạng.

**Tech Stack:** Kotlin 2.2 / Ktor 3.2.3, PostgreSQL 16, HikariCP, BCrypt, Auth0 Java-JWT, Nginx (TLS 1.2/1.3), Docker Compose, Android SDK (minSdk 24, targetSdk 36), Retrofit 2.11, OkHttp 4.12, Gson, Kotlin Coroutines (`lifecycleScope`), SQLCipher Android 4.19.1, Android Keystore.

**Spec:** `docs/superpowers/specs/2026-12-09-client-server-architecture-design.md`

## Global Constraints

- Không cho phép HTTP bản rõ từ Android: giữ `android:usesCleartextTraffic="false"` và `cleartextTrafficPermitted="false"` cho cả `debug` lẫn `release`; OkHttp chỉ dùng `ConnectionSpec.RESTRICTED_TLS` (TLS 1.2 / 1.3).
- Bản `release` Android bật R8 (`optimization { enable = true }`) và chỉ tin cậy CA hệ thống (`@system`); chứng chỉ Local Root CA (`qlpt_dev_ca.pem`) chỉ nằm trong source set `app/src/debug/`.
- Client không bao giờ gửi `totalAmount`, `electricRate`, `isPaid`, `actorId` hay `role` để Server tin trực tiếp; danh tính luôn lấy từ JWT `sub` và đối chiếu lại `is_active`, `role`, `must_change_password` trong DB ở mỗi request.
- Số CCCD luôn mã hóa AES-256-GCM trước khi lưu PostgreSQL; API danh sách luôn trả CCCD đã che (`********2345`); Cache SQLCipher trên Android tuyệt đối không lưu mật khẩu hay CCCD bản rõ và phải xóa sạch khi đăng xuất.
- Mọi secret của Backend đọc từ biến môi trường (fail-fast khi chạy production); tệp `.env` và private key chứng chỉ nằm trong `.gitignore`.
- Tương thích Android `minSdk = 24`, `targetSdk = 36`, giao diện XML hiện có giữ nguyên bố cục và luồng trải nghiệm.

## Review Focus

1. **Số điện thoại nhập có khoảng trắng, dấu chấm hoặc đầu `+84` khi đăng nhập** (VD: `0901 234 567`, `+84901234567`): Server chuẩn hóa về dạng `0901234567` trước khi tra `phone_norm` để người dùng đăng nhập bằng SĐT không bị báo sai mật khẩu oan (kiểm thử tại Task 2).
2. **Cố gọi API nghiệp vụ khi `must_change_password = true`**: Sau khi đăng nhập tài khoản mặc định (`admin/123456`), nếu client bỏ qua hộp thoại đổi mật khẩu để gọi thẳng `/admin/rooms` hoặc `/me/portal`, Server phải trả `403` với mã `PASSWORD_CHANGE_REQUIRED` (kiểm thử tại Task 2).
3. **Dùng JWT 15 phút còn hạn sau khi vừa bị Admin khóa tài khoản hoặc hạ quyền**: Request kế tiếp bằng JWT cũ phải bị từ chối ngay (`403 ACCOUNT_DISABLED` hoặc `404` khi vào route `/admin/*`) nhờ kiểm tra trạng thái thực trong DB (kiểm thử tại Task 2).
4. **Truy cập chéo hồ sơ người ở ghép & xóa phòng đã có hóa đơn đã thu**: Khách thuê được gán phòng nhưng SĐT không khớp hồ sơ khách khác cùng phòng không được thấy hồ sơ đó qua `/me/portal`; xóa phòng có hóa đơn `is_paid = true` phải trả `409 Conflict` thay vì làm mất lịch sử doanh thu (kiểm thử tại Task 3).
5. **Hủy nhầm thanh toán đến từ cổng Webhook (`GATEWAY_WEBHOOK`)**: Gọi `/admin/invoices/{id}/revert-manual-payment` trên hóa đơn thanh toán qua Webhook phải bị chặn (`409 Conflict`), trong khi hóa đơn thu tiền mặt (`MANUAL_CASH`) có lý do `>= 5` ký tự được phép hủy và ghi `audit_logs` (kiểm thử tại Task 4).

---

## File Structure Map

### Hạ tầng Docker & Scripts (Gốc dự án)
- `docker-compose.yml` — Khai báo 3 dịch vụ `postgres`, `backend`, `nginx` kèm healthcheck và volume `pgdata`.
- `.env.example` — Mẫu biến môi trường cho Docker Compose.
- `scripts/setup-dev-env.ps1` — Tự sinh `.env` ngẫu nhiên, sinh Local Root CA + Server TLS cert (SAN: `localhost`, `127.0.0.1`, `10.0.2.2`, IP LAN) và xuất `app/src/debug/res/raw/qlpt_dev_ca.pem`.
- `scripts/simulate-webhook.ps1` — Bắn request thanh toán mẫu ký HMAC-SHA256 thật vào `https://localhost:8443/payments/webhook`.

### Backend (`secure-architecture/backend/`)
- `Dockerfile` — Multi-stage build (Gradle JDK 17 -> Eclipse Temurin JRE 17).
- `build.gradle.kts` — Dependencies Ktor, PostgreSQL, HikariCP, BCrypt, S3 (optional), cộng thêm `ktor-server-test-host`, `kotlin-test-junit`, `h2` cho unit/integration test.
- `deploy/nginx.conf` — Reverse proxy HTTPS cổng `8443` (TLS 1.2/1.3, HSTS, ẩn query string trong log).
- `db/schema.sql` — Schema PostgreSQL hoàn chỉnh + trigger bảo vệ hóa đơn đã thu & `audit_logs` append-only.
- `src/main/kotlin/vn/qlpt/config/{AppConfig.kt, Database.kt, DatabaseSeeder.kt}` — Đọc biến môi trường, quản lý kết nối JDBC, tự khởi tạo bảng và nạp dữ liệu mẫu.
- `src/main/kotlin/vn/qlpt/model/ApiDtos.kt` — Toàn bộ `@Serializable` Request/Response DTO khớp với Android.
- `src/main/kotlin/vn/qlpt/security/{FieldEncryptor.kt, PasswordPolicy.kt, Authz.kt}` — Mã hóa CCCD AES-256-GCM, kiểm tra độ mạnh mật khẩu, xác thực user active/admin/mustChangePassword từ DB.
- `src/main/kotlin/vn/qlpt/auth/{JwtService.kt, RefreshTokenService.kt, LoginGuard.kt, AuthRoutes.kt}` — Đăng nhập username/phone, đăng ký, refresh rotation, logout, `/auth/me`, đổi mật khẩu.
- `src/main/kotlin/vn/qlpt/audit/AuditLogger.kt` — Ghi nhật ký kiểm toán kèm `actor_username` và IP.
- `src/main/kotlin/vn/qlpt/routes/{PortalRoutes.kt, AdminRoomRoutes.kt, AdminTenantRoutes.kt, AdminSystemRoutes.kt}` — API Cổng cư dân, Phòng, Khách thuê, Tài khoản, Cấu hình, Dashboard, Audit Logs.
- `src/main/kotlin/vn/qlpt/invoice/{BillingCalculator.kt, InvoiceRoutes.kt}` — Tính tiền bậc thang, xem trước, lập/sửa/xóa hóa đơn, xác nhận/hủy thu tiền mặt.
- `src/main/kotlin/vn/qlpt/payment/PaymentWebhookRoutes.kt` — Webhook thanh toán HMAC-SHA256 + idempotency.
- `src/main/kotlin/vn/qlpt/Application.kt` — Khởi chạy Ktor, `/health`, plugin bảo mật và định tuyến.

### Android Client (`app/`)
- `src/debug/res/xml/network_security_config.xml` & `src/debug/res/raw/qlpt_dev_ca.pem` — Cấu hình HTTPS tin cậy Local Root CA riêng cho bản `debug`.
- `src/main/java/com/example/quanlyphongtro/remote/ServerConfig.kt` — Quản lý URL máy chủ (bắt buộc `https://`, cho đổi ở bản `debug`, khóa cứng ở bản `release`).
- `src/main/java/com/example/quanlyphongtro/remote/QlptApi.kt` — Interface Retrofit + DTO mạng.
- `src/main/java/com/example/quanlyphongtro/remote/ApiClient.kt` — OkHttp TLS 1.2/1.3, `AuthHeaderInterceptor`, `TokenRefreshAuthenticator`, `ApiErrorParser` (`AppResult<T>`).
- `src/main/java/com/example/quanlyphongtro/data/OfflineCacheStore.kt` — Cache SQLCipher chỉ đọc (lưu snapshot JSON đã che PII, xóa khi logout).
- `src/main/java/com/example/quanlyphongtro/data/QlptRepository.kt` — Tầng Repository bất đồng bộ (`suspend`) kết nối `QlptApi`, `SessionManager` và `OfflineCacheStore`.
- `src/main/java/com/example/quanlyphongtro/{LoginActivity.kt, RegisterActivity.kt, MainActivity.kt, TenantPortalActivity.kt}` — Chuyển sang gọi `QlptRepository` bằng `lifecycleScope`.

---

### Task 1: Backend Schema, DTOs, Config, Database Seeder & Test Harness

**Files:**
- Modify: `secure-architecture/backend/build.gradle.kts`
- Modify: `secure-architecture/backend/src/main/kotlin/vn/qlpt/config/AppConfig.kt`
- Modify: `secure-architecture/backend/src/main/kotlin/vn/qlpt/config/Database.kt`
- Modify: `secure-architecture/backend/src/main/kotlin/vn/qlpt/security/FieldEncryptor.kt`
- Modify: `secure-architecture/backend/db/schema.sql`
- Create: `secure-architecture/backend/src/main/kotlin/vn/qlpt/model/ApiDtos.kt`
- Create: `secure-architecture/backend/src/main/kotlin/vn/qlpt/config/DatabaseSeeder.kt`
- Create: `secure-architecture/backend/src/test/kotlin/vn/qlpt/TestDbSupport.kt`
- Test: `secure-architecture/backend/src/test/kotlin/vn/qlpt/SchemaAndSeederTest.kt`

**Interfaces:**
- Produces:
  - `AppConfig` với `s3Bucket: String?` (tùy chọn) và hàm `PhoneNormalizer.normalize(raw: String): String` (`+84...` -> `0...`, bỏ ký tự không phải số).
  - `Database.tx { conn -> ... }` và `DatabaseSeeder.initAndSeed()` (idempotent).
  - Toàn bộ DTO trong `vn.qlpt.model`: `UserDto`, `RoomDto`, `TenantDto`, `InvoiceDto`, `InvoicePreviewDto`, `BillingSettingsDto`, `DashboardStatsDto`, `AuditLogDto`, `TenantPortalDto`, cùng các lớp `*Request`.

- [ ] **Step 1: Cài Gradle wrapper & dependencies kiểm thử cho `secure-architecture/backend`**

Sao chép `gradlew`, `gradlew.bat`, `gradle/` từ gốc dự án (hoặc gọi `..\..\gradlew.bat -p secure-architecture\backend test`) và cập nhật `secure-architecture/backend/build.gradle.kts` thêm:
`testImplementation("io.ktor:ktor-server-test-host:$ktor")`, `testImplementation("org.jetbrains.kotlin:kotlin-test-junit:2.2.0")`, `testImplementation("com.h2database:h2:2.3.232")`.

- [ ] **Step 2: Viết test thất bại `SchemaAndSeederTest.kt` kiểm tra khởi tạo bảng, mã hóa CCCD mẫu và idempotency**

```kotlin
class SchemaAndSeederTest {
    @Test
    fun `seeder creates sample rooms encrypted tenants invoices and forces password change`() {
        TestDbSupport.resetAndSeed()
        Database.tx { c ->
            c.prepareStatement("SELECT username, role, must_change_password FROM users ORDER BY id").use { ps ->
                ps.executeQuery().use { rs ->
                    assertTrue(rs.next())
                    assertEquals("admin", rs.getString("username"))
                    assertEquals("ADMIN", rs.getString("role"))
                    assertTrue(rs.getBoolean("must_change_password"))
                }
            }
            c.prepareStatement("SELECT id_card_enc, id_card_masked FROM tenants WHERE full_name = 'Nguyễn Văn An'").use { ps ->
                ps.executeQuery().use { rs ->
                    assertTrue(rs.next())
                    assertTrue(rs.getString("id_card_enc").startsWith("v1:"))
                    assertEquals("********2345", rs.getString("id_card_masked"))
                }
            }
        }
        // Gọi lần 2 không nhân đôi dữ liệu
        DatabaseSeeder.initAndSeed()
        val roomCount = Database.tx { c ->
            c.prepareStatement("SELECT COUNT(*) FROM rooms").use { it.executeQuery().run { next(); getInt(1) } }
        }
        assertEquals(5, roomCount)
    }
}
```

- [ ] **Step 3: Chạy test để xác nhận thất bại (chưa có `DatabaseSeeder` và `TestDbSupport`)**

Run: `.\gradlew.bat -p secure-architecture\backend test --tests vn.qlpt.SchemaAndSeederTest`
Expected: FAIL (compilation error: unresolved reference `DatabaseSeeder` / `TestDbSupport`).

- [ ] **Step 4: Cập nhật `schema.sql`, `AppConfig.kt`, `Database.kt`, `ApiDtos.kt`, `DatabaseSeeder.kt` và `TestDbSupport.kt`**

- Trong `db/schema.sql`: Định nghĩa các bảng `rooms`, `users` (`phone_norm`, `room_id`, `must_change_password`), `login_attempts` (`attempt_key`), `refresh_tokens`, `tenants` (`id_card_enc`, `id_card_bidx`, `id_card_masked`), `settings` (1 dòng `id = 1`), `invoices` (`month_year VARCHAR(7)`, `is_paid BOOLEAN`, `payment_method`, `UNIQUE(room_id, month_year)`), `payment_transactions`, `audit_logs` (`actor_username`), cùng 2 trigger PostgreSQL `trg_protect_paid_invoice` và `trg_audit_append_only`.
- Trong `AppConfig.kt`: Đọc cấu hình qua `System.getProperty(name) ?: System.getenv(name)` để `TestDbSupport` đặt thuộc tính H2 (`jdbc:h2:mem:qlpt;MODE=PostgreSQL;DATABASE_TO_LOWER=TRUE`) khi chạy unit test; cho phép `s3Bucket: String? = optional("QLPT_S3_BUCKET")`.
- Trong `DatabaseSeeder.kt`: Đọc `schema.sql` từ classpath (tách phần `CREATE FUNCTION / CREATE TRIGGER` chỉ chạy khi `conn.metaData.databaseProductName == "PostgreSQL"` để H2 test vẫn chạy mượt phần SQL chuẩn), rồi seed 5 phòng, 3 khách thuê, 3 hóa đơn `11/2026`, `settings` mặc định và 3 tài khoản (`admin`, `an`, `binh`, mật khẩu `123456` băm `BCrypt` cost 12, `must_change_password = true`).

- [ ] **Step 5: Chạy lại test xác nhận PASS**

Run: `.\gradlew.bat -p secure-architecture\backend test --tests vn.qlpt.SchemaAndSeederTest`
Expected: PASS (BUILD SUCCESSFUL).

- [ ] **Step 6: Commit Task 1**

```powershell
git add secure-architecture/backend
git commit -m "feat(backend): add unified PostgreSQL schema, DTOs, and idempotent seeder"
```

---

### Task 2: Backend Auth, Session Rotation, Progressive Lockout & Active/Password-Change Gate

**Files:**
- Create: `secure-architecture/backend/src/main/kotlin/vn/qlpt/security/PasswordPolicy.kt`
- Modify: `secure-architecture/backend/src/main/kotlin/vn/qlpt/auth/LoginGuard.kt`
- Modify: `secure-architecture/backend/src/main/kotlin/vn/qlpt/auth/RefreshTokenService.kt`
- Modify: `secure-architecture/backend/src/main/kotlin/vn/qlpt/security/Authz.kt`
- Modify: `secure-architecture/backend/src/main/kotlin/vn/qlpt/audit/AuditLogger.kt`
- Modify: `secure-architecture/backend/src/main/kotlin/vn/qlpt/auth/AuthRoutes.kt`
- Test: `secure-architecture/backend/src/test/kotlin/vn/qlpt/AuthAndSecurityTest.kt`

**Interfaces:**
- Consumes: `Database.tx`, `DatabaseSeeder`, `JwtService`, `ApiDtos` từ Task 1.
- Produces:
  - `PasswordPolicy.validate(password: String): String?` (null nếu hợp lệ; thông báo lỗi tiếng Việt nếu `< 8` ký tự, thiếu chữ/số hoặc thuộc danh sách yếu).
  - `ActivePrincipal(val id: Long, val username: String, val role: String, val roomId: Long?, val phoneNorm: String, val mustChangePassword: Boolean)`
  - `Authz.requireActiveUser(call: ApplicationCall, allowMustChangePassword: Boolean = false): ActivePrincipal`
  - `Authz.requireAdmin(call: ApplicationCall): ActivePrincipal`
  - `RefreshTokenService.issue(userId: Long, rememberMe: Boolean): String`, `rotate(presented: String): Issued?`, `revokeAllForUser(userId: Long, conn: Connection? = null)`
  - Routes: `POST /auth/login`, `POST /auth/register`, `POST /auth/refresh`, `POST /auth/logout`, `GET /auth/me`, `POST /auth/change-password`.

- [ ] **Step 1: Viết bộ test thất bại `AuthAndSecurityTest.kt` bao phủ cả 3 điểm Review Focus #1, #2, #3**

```kotlin
class AuthAndSecurityTest {
    @Test
    fun `login works with formatted phone +84 and blocks business endpoints until password changed`() = testApplication {
        TestDbSupport.configureApp(this)
        // Review Focus #1: đăng nhập bằng SĐT có khoảng trắng / +84 của tài khoản 'an' (0901234567)
        val loginRes = client.post("/auth/login") {
            contentType(ContentType.Application.Json)
            setBody("""{"identifier":"+84 901 234 567","password":"123456","rememberMe":true}""")
        }
        assertEquals(HttpStatusCode.OK, loginRes.status)
        val auth = Json.decodeFromString<AuthResponse>(loginRes.bodyAsText())
        assertTrue(auth.user.mustChangePassword)

        // Review Focus #2: chưa đổi mật khẩu mặc định mà gọi /me/portal phải bị chặn 403
        val blocked = client.get("/me/portal") { header(HttpHeaders.Authorization, "Bearer ${auth.accessToken}") }
        assertEquals(HttpStatusCode.Forbidden, blocked.status)
        assertTrue(blocked.bodyAsText().contains("PASSWORD_CHANGE_REQUIRED"))

        // Đổi mật khẩu thành công -> cờ mustChangePassword tắt
        val changed = client.post("/auth/change-password") {
            header(HttpHeaders.Authorization, "Bearer ${auth.accessToken}")
            contentType(ContentType.Application.Json)
            setBody("""{"oldPassword":"123456","newPassword":"AnSecure2026"}""")
        }
        assertEquals(HttpStatusCode.OK, changed.status)
    }

    @Test
    fun `self registration forces USER role and refresh token reuse revokes entire family`() = testApplication { /* assert role == USER, roomId == null; reuse old refreshToken -> 401 on new refreshToken too */ }

    @Test
    fun `five failed logins lock account even when switching between username and phone`() = testApplication { /* 4 fails via username + 1 fail via phone -> 6th attempt returns 429 ACCOUNT_TEMPORARILY_LOCKED */ }

    @Test
    fun `disabling user immediately invalidates still unexpired JWT`() = testApplication { /* Review Focus #3: disable user in DB -> GET /auth/me with existing JWT returns 403 ACCOUNT_DISABLED */ }
}
```

- [ ] **Step 2: Chạy test xác nhận FAIL**

Run: `.\gradlew.bat -p secure-architecture\backend test --tests vn.qlpt.AuthAndSecurityTest`
Expected: FAIL.

- [ ] **Step 3: Cài đặt `PasswordPolicy.kt`, `LoginGuard.kt`, `RefreshTokenService.kt`, `Authz.kt`, `AuditLogger.kt` và `AuthRoutes.kt`**

- `LoginGuard`: Khóa theo `attempt_key = "user:${user.id}"` (nếu tìm thấy user theo username hoặc `phone_norm`) hoặc `"id:${input.lowercase()}"` (nếu không tồn tại), đảm bảo đổi qua lại giữa username và SĐT vẫn chung một bộ đếm.
- `Authz.requireActiveUser`: Truy vấn `SELECT id, username, role, room_id, phone_norm, is_active, must_change_password FROM users WHERE id = ?` theo `JWTPrincipal.subject`. Nếu `!is_active` ném `AccountDisabledException` (`403 ACCOUNT_DISABLED`); nếu `!allowMustChangePassword && must_change_password` ném `PasswordChangeRequiredException` (`403 PASSWORD_CHANGE_REQUIRED`).
- `Authz.requireAdmin`: Gọi `requireActiveUser(call)` và nếu `role != "ADMIN"` ném `NotFoundException()` (`404 NOT_FOUND` để không lộ cấu trúc endpoint quản trị).
- `AuthRoutes`: `/auth/me` và `/auth/change-password` truyền `allowMustChangePassword = true` để người dùng đang bị bắt đổi mật khẩu gọi được.

- [ ] **Step 4: Chạy lại test xác nhận PASS**

Run: `.\gradlew.bat -p secure-architecture\backend test --tests vn.qlpt.AuthAndSecurityTest`
Expected: PASS.

- [ ] **Step 5: Commit Task 2**

```powershell
git add secure-architecture/backend
git commit -m "feat(backend): implement auth routes, phone login, refresh rotation, and active DB gate"
```

---

### Task 3: Backend Domain Routes — Portal (Zero-IDOR), Rooms, Encrypted Tenants, Users, Settings, Dashboard & Audit

**Files:**
- Create: `secure-architecture/backend/src/main/kotlin/vn/qlpt/routes/PortalRoutes.kt`
- Create: `secure-architecture/backend/src/main/kotlin/vn/qlpt/routes/AdminRoomRoutes.kt`
- Create: `secure-architecture/backend/src/main/kotlin/vn/qlpt/routes/AdminTenantRoutes.kt`
- Create: `secure-architecture/backend/src/main/kotlin/vn/qlpt/routes/AdminSystemRoutes.kt`
- Test: `secure-architecture/backend/src/test/kotlin/vn/qlpt/DomainAndIdorTest.kt`

**Interfaces:**
- Consumes: `Authz.requireActiveUser`, `Authz.requireAdmin`, `FieldEncryptor`, `AuditLogger`, `RefreshTokenService.revokeAllForUser`, `ApiDtos` từ Task 1 & 2.
- Produces:
  - `Route.portalRoutes()`: `GET /me/portal`, `GET /rooms/available`, `GET /settings/public`
  - `Route.adminRoomRoutes()`: `GET /admin/rooms`, `POST /admin/rooms`, `PUT /admin/rooms/{id}`, `DELETE /admin/rooms/{id}`, `POST /admin/rooms/{id}/checkout`
  - `Route.adminTenantRoutes()`: `GET /admin/tenants` (CCCD che `********2345`), `GET /admin/tenants/{id}` (CCCD giải mã), `POST /admin/tenants`, `PUT /admin/tenants/{id}`, `DELETE /admin/tenants/{id}`
  - `Route.adminSystemRoutes()`: `GET/POST /admin/users`, `PUT /admin/users/{id}`, `POST /admin/users/{id}/reset-password`, `PATCH /admin/users/{id}/active`, `DELETE /admin/users/{id}`, `GET/PUT /admin/settings`, `GET /admin/dashboard`, `GET /admin/audit-logs`.

- [ ] **Step 1: Viết bộ test thất bại `DomainAndIdorTest.kt` bao phủ Review Focus #4 và các luật quản trị**

```kotlin
class DomainAndIdorTest {
    @Test
    fun `tenant portal derives room strictly from JWT and hides roommate profile when phone differs`() = testApplication {
        // User mới được Admin gắn vào Phòng 101 nhưng có SĐT khác Nguyễn Văn An:
        // GET /me/portal trả myRoom = Phòng 101, nhưng myTenantProfile = null (không lộ tiền cọc/CCCD của An)
        // và gọi GET /admin/tenants bị trả 404
    }

    @Test
    fun `admin tenant list masks idCard while detail endpoint returns decrypted idCard`() = testApplication {
        // GET /admin/tenants -> idCard == "********2345"
        // GET /admin/tenants/{id} -> idCard == "001099012345"
    }

    @Test
    fun `deleting room with paid invoice fails with 409 while checkout clears tenants and user links`() = testApplication {
        // DELETE /admin/rooms/{room101Id} -> 409 Conflict (Review Focus #4)
        // POST /admin/rooms/{room102Id}/checkout -> 200 OK, room status = 0, user 'binh' roomId = null
    }

    @Test
    fun `admin cannot lock demote or delete own active account`() = testApplication {
        // PATCH /admin/users/{adminId}/active {isActive:false} -> 400/409
    }
}
```

- [ ] **Step 2: Chạy test xác nhận FAIL**

Run: `.\gradlew.bat -p secure-architecture\backend test --tests vn.qlpt.DomainAndIdorTest`
Expected: FAIL.

- [ ] **Step 3: Cài đặt `PortalRoutes.kt`, `AdminRoomRoutes.kt`, `AdminTenantRoutes.kt`, `AdminSystemRoutes.kt`**

- Trong `PortalRoutes`: Hồ sơ cư dân chỉ khớp khi `t.room_id = principal.roomId AND regexp_replace(t.phone, '\D', '', 'g') = principal.phoneNorm`, và CCCD trả về luôn dùng `id_card_masked`.
- Trong `AdminTenantRoutes`: Mã hóa CCCD bằng `FieldEncryptor.encrypt(plain, "tenants.id_card")`, lưu kèm `id_card_bidx` và `id_card_masked = FieldEncryptor.mask(plain)`. Mỗi khi thêm/chuyển/xóa khách thuê, gọi hàm `syncRoomStatus(conn, roomId)` cập nhật `rooms.status` (`1` nếu còn khách, `0` nếu trống); khi khách chuyển phòng hoặc bị xóa, gỡ `users.room_id = NULL` của tài khoản có cùng SĐT ở phòng cũ.
- Trong `AdminSystemRoutes`: Chặn `targetUserId == admin.id` khi hạ quyền, khóa hoặc xóa; tự động gọi `RefreshTokenService.revokeAllForUser(targetUserId, conn)` khi khóa, đổi vai trò hoặc đặt lại mật khẩu.

- [ ] **Step 4: Chạy lại test xác nhận PASS**

Run: `.\gradlew.bat -p secure-architecture\backend test --tests vn.qlpt.DomainAndIdorTest`
Expected: PASS.

- [ ] **Step 5: Commit Task 3**

```powershell
git add secure-architecture/backend
git commit -m "feat(backend): add portal, rooms, encrypted tenants, users, settings, and dashboard APIs"
```

---

### Task 4: Backend Invoices, Tiered Billing, Webhook HMAC & Full `Application.kt` Wiring

**Files:**
- Modify: `secure-architecture/backend/src/main/kotlin/vn/qlpt/invoice/InvoiceRoutes.kt`
- Modify: `secure-architecture/backend/src/main/kotlin/vn/qlpt/payment/PaymentWebhookRoutes.kt`
- Modify: `secure-architecture/backend/src/main/kotlin/vn/qlpt/storage/SignedUrlRoutes.kt`
- Modify: `secure-architecture/backend/src/main/kotlin/vn/qlpt/Application.kt`
- Test: `secure-architecture/backend/src/test/kotlin/vn/qlpt/InvoiceAndWebhookTest.kt`

**Interfaces:**
- Consumes: `BillingCalculator`, `Authz.requireAdmin`, `AuditLogger`, `ApiDtos` từ Task 1–3.
- Produces:
  - `GET /health` -> `200 {"status":"UP"}`
  - `GET /admin/invoices`
  - `POST /admin/invoices/preview` (`InvoicePreviewRequest` -> `InvoicePreviewDto`)
  - `POST /admin/invoices` (`CreateInvoiceRequest` -> `InvoiceDto`)
  - `PATCH /admin/invoices/{id}/readings` (`UpdateReadingsRequest` -> `InvoiceDto`)
  - `POST /admin/invoices/{id}/manual-payment` (`ReasonRequest` -> `InvoiceDto`)
  - `POST /admin/invoices/{id}/revert-manual-payment` (`ReasonRequest` -> `InvoiceDto`)
  - `DELETE /admin/invoices/{id}` (query/body `ReasonRequest` -> `204 No Content`)
  - `POST /payments/webhook` (HMAC-SHA256 ở `X-Signature` + `X-Timestamp`).

- [ ] **Step 1: Viết bộ test thất bại `InvoiceAndWebhookTest.kt` bao phủ Review Focus #5, bậc thang và Webhook HMAC**

```kotlin
class InvoiceAndWebhookTest {
    @Test
    fun `server calculates tiered billing ignores client tampering and locks paid invoices`() = testApplication {
        // Cập nhật bậc thang điện '50:2000,-:3000', tạo hóa đơn kỳ '12/2026' cho Phòng 102 (tiêu thụ 70 kWh -> 50*2000 + 20*3000 = 160000)
        // Xác nhận thu tiền mặt (reason = "Thu tiền mặt tại quầy") -> sửa/xóa bị chặn 409 Conflict
        // Hủy xác nhận tiền mặt (reason = "Nhập nhầm phòng 102") -> chuyển về isPaid = false và ghi audit PAYMENT_MANUAL_REVERT
    }

    @Test
    fun `hmac webhook marks invoice paid idempotently and blocks manual revert on gateway payment`() = testApplication {
        // Bắn POST /payments/webhook với chữ ký HMAC-SHA256 hợp lệ -> hóa đơn chuyển isPaid = true, paymentMethod = GATEWAY_WEBHOOK
        // Bắn lặp lại cùng transactionId -> 200 OK (idempotent)
        // Review Focus #5: Admin gọi /revert-manual-payment trên hóa đơn GATEWAY_WEBHOOK -> 409 Conflict
    }
}
```

- [ ] **Step 2: Chạy test xác nhận FAIL**

Run: `.\gradlew.bat -p secure-architecture\backend test --tests vn.qlpt.InvoiceAndWebhookTest`
Expected: FAIL.

- [ ] **Step 3: Cài đặt `InvoiceRoutes.kt`, `PaymentWebhookRoutes.kt`, `SignedUrlRoutes.kt` và nối toàn bộ trong `Application.kt`**

- Hỗ trợ `initialOldElectric` / `initialOldWater` khi phòng chưa từng có hóa đơn kỳ trước (nếu đã có hóa đơn trước đó, Server luôn lấy `new_electric`, `new_water` của hóa đơn gần nhất, phớt lờ giá trị đầu kỳ client gửi).
- Kiểm tra `MONTH_YEAR_REGEX = Regex("^(0[1-9]|1[0-2])/\\d{4}$")` và chặn trùng `(room_id, month_year)` với mã `409 Conflict`.
- Trong `SignedUrlRoutes.kt`: Khởi tạo `S3Presigner`แบบ `by lazy` và chỉ đăng ký `storageRoutes()` khi `AppConfig.s3Bucket != null`, giúp container chạy ngay không cần AWS credentials.
- Trong `Application.kt`: Gọi `DatabaseSeeder.initAndSeed()` khi khởi động (có cờ tắt khi test tự quản lý), mở `GET /health`, gắn đầy đủ tất cả route và ánh xạ ngoại lệ sang thông báo lỗi rõ ràng (`ErrorResponse(error, message, retryAfterSeconds)`).

- [ ] **Step 4: Chạy toàn bộ test suite của Backend xác nhận 100% PASS**

Run: `.\gradlew.bat -p secure-architecture\backend test`
Expected: PASS (tất cả 4 lớp test đều xanh).

- [ ] **Step 5: Commit Task 4**

```powershell
git add secure-architecture/backend
git commit -m "feat(backend): complete invoice billing routes, HMAC webhook, and application wiring"
```

---

### Task 5: Docker Compose, Nginx TLS 1.2/1.3, Local Root CA Script & Live E2E Verification

**Files:**
- Create: `secure-architecture/backend/Dockerfile`
- Modify: `secure-architecture/backend/src/main/resources/application.conf`
- Modify: `secure-architecture/backend/deploy/nginx.conf`
- Create: `docker-compose.yml`
- Create: `.env.example`
- Modify: `.gitignore`
- Create: `scripts/setup-dev-env.ps1`
- Create: `scripts/simulate-webhook.ps1`

**Interfaces:**
- Consumes: Ứng dụng Ktor hoàn chỉnh từ Task 1–4.
- Produces:
  - Stack Docker đang chạy thật tại `https://localhost:8443/` (và `https://10.0.2.2:8443/` cho Emulator, `https://<LAN_IP>:8443/` cho điện thoại Wi-Fi).
  - Chứng chỉ public Root CA tại `app/src/debug/res/raw/qlpt_dev_ca.pem` để Task 6 nhúng vào Android debug build.

- [ ] **Step 1: Tạo `Dockerfile`, cập nhật `application.conf`, `nginx.conf`, `.env.example`, `.gitignore` và `docker-compose.yml`**

- `Dockerfile`: Stage 1 `gradle:8.12-jdk17` build `installDist`; Stage 2 `eclipse-temurin:17-jre-alpine` chạy bằng non-root user `qlpt`, cổng nội bộ `8080`.
- `application.conf`: Nghe `0.0.0.0:8080` bên trong mạng nội bộ Docker (`backend` không publish cổng `8080` ra host, chỉ đi qua `nginx:8443`).
- `nginx.conf`: Nghe `8443 ssl` (`http2 on;`), dùng `/etc/nginx/certs/server.crt` & `/etc/nginx/certs/server.key`, `ssl_protocols TLSv1.2 TLSv1.3;`, HSTS, `log_format no_query`, `proxy_pass http://backend:8080`.
- `docker-compose.yml`:
  - `postgres` (`postgres:16-alpine`, volume `qlpt_pgdata`, `pg_isready` healthcheck)
  - `backend` (build `./secure-architecture/backend`, nhận biến từ `.env`, đợi `postgres` healthy)
  - `nginx` (`nginx:1.27-alpine`, publish `8443:8443`, mount `nginx.conf` và `./certs:/etc/nginx/certs:ro`, đợi `backend` healthy).

- [ ] **Step 2: Viết `scripts/setup-dev-env.ps1` và `scripts/simulate-webhook.ps1`**

- `setup-dev-env.ps1`:
  1. Sinh `.env` từ số ngẫu nhiên mật mã (`RNGCryptoServiceProvider` / `RandomNumberGenerator`) nếu `.env` chưa tồn tại.
  2. Tự phát hiện IP Wi-Fi/LAN IPv4 của máy Windows và dùng container `alpine/openssl` (hoặc `openssl` sẵn có trong Git for Windows) sinh `certs/qlpt-dev-ca.crt`, `certs/server.key`, `certs/server.crt` có `subjectAltName = DNS:localhost,IP:127.0.0.1,IP:10.0.2.2,IP:<LAN_IP>` và `basicConstraints = CA:TRUE` chuẩn X.509 v3 cho Android TrustManager.
  3. Copy `certs/qlpt-dev-ca.crt` sang `app/src/debug/res/raw/qlpt_dev_ca.pem`.
- `simulate-webhook.ps1`: Nhận tham số `-InvoiceId` và `-Amount`, đọc `QLPT_PAYMENT_WEBHOOK_SECRET` từ `.env`, tính HMAC-SHA256 `<timestamp>.<jsonBody>` và gọi `POST https://localhost:8443/payments/webhook`.

- [ ] **Step 3: Chạy `setup-dev-env.ps1` và khởi chạy Docker Compose**

Run (outside sandbox if Docker socket requires elevation):
`powershell -ExecutionPolicy Bypass -File .\scripts\setup-dev-env.ps1`
`docker compose up -d --build`
Expected: Cả 3 container `postgres`, `backend`, `nginx` đạt trạng thái `Up (healthy)` và tệp `app/src/debug/res/raw/qlpt_dev_ca.pem` được tạo.

- [ ] **Step 4: Kiểm thử đầu-cuối (E2E) trực tiếp vào Server HTTPS thật đang chạy trên PostgreSQL**

Chạy script kiểm chứng nhanh qua `curl.exe --cacert certs/qlpt-dev-ca.crt https://localhost:8443/...`:
1. `GET /health` -> `200 {"status":"UP"}`.
2. `GET /auth/me?token=leak` -> `400 SENSITIVE_DATA_IN_URL` (chứng minh plugin chặn rò rỉ query string).
3. `POST /auth/login` (`admin` / `123456`) -> nhận JWT + `mustChangePassword: true`.
4. Kiểm tra trigger PostgreSQL thật bằng `docker compose exec postgres psql`: thử `DELETE FROM audit_logs;` phải bị PostgreSQL trigger từ chối `audit_logs is append-only`.

- [ ] **Step 5: Commit Task 5**

```powershell
git add docker-compose.yml .env.example .gitignore scripts secure-architecture/backend app/src/debug/res/raw/qlpt_dev_ca.pem
git commit -m "feat(infra): add Docker Compose stack, Nginx TLS 1.2/1.3, and local CA setup scripts"
```

---

### Task 6: Android Networking, Debug CA Config, Retrofit Client, Repository & SQLCipher Read-Only Cache

**Files:**
- Modify: `gradle/libs.versions.toml`
- Modify: `app/build.gradle.kts`
- Modify: `app/src/main/AndroidManifest.xml`
- Create: `app/src/debug/res/xml/network_security_config.xml`
- Modify: `app/src/main/keepRules/rules.keep`
- Create: `app/src/main/java/com/example/quanlyphongtro/remote/ServerConfig.kt`
- Modify: `app/src/main/java/com/example/quanlyphongtro/util/SessionManager.kt`
- Create: `app/src/main/java/com/example/quanlyphongtro/remote/QlptApi.kt`
- Create: `app/src/main/java/com/example/quanlyphongtro/remote/ApiClient.kt`
- Create: `app/src/main/java/com/example/quanlyphongtro/data/OfflineCacheStore.kt`
- Create: `app/src/main/java/com/example/quanlyphongtro/data/QlptRepository.kt`
- Test: `app/src/test/java/com/example/quanlyphongtro/RemoteErrorAndConfigTest.kt`

**Interfaces:**
- Consumes: REST API contract từ Task 1–4 và chứng chỉ `qlpt_dev_ca.pem` từ Task 5.
- Produces:
  - `sealed class AppResult<out T>` (`Success<T>(val data: T, val fromOfflineCache: Boolean = false)`, `Error(val message: String, val code: String? = null, val unauthorized: Boolean = false)`)
  - `ServerConfig(context)` (`getBaseUrl(): String`, `setDebugBaseUrl(url: String)`, `resetDefault()`)
  - `SessionManager(context)` (`saveSession(accessToken, refreshToken, remember, user)`, `getAccessToken()`, `getRefreshToken()`, `updateTokens(access, refresh)`, `getCachedUser()`, `clearSession()`)
  - `QlptRepository.getInstance(context)` với đầy đủ hàm `suspend` cho cả 4 Activity (`login`, `register`, `fetchCurrentUser`, `changePassword`, `logout`, `getTenantPortal`, `getRooms`, `createRoom`, `updateRoom`, `deleteRoom`, `checkoutRoom`, `getTenants`, `getTenantDetail`, `createTenant`, `updateTenant`, `deleteTenant`, `getInvoices`, `previewInvoice`, `createInvoice`, `updateInvoiceReadings`, `confirmManualPayment`, `revertManualPayment`, `deleteInvoice`, `getUsers`, `createUser`, `updateUser`, `resetUserPassword`, `toggleUserActive`, `deleteUser`, `getSettings`, `updateSettings`, `getDashboardStats`).

- [ ] **Step 1: Cập nhật Gradle dependencies, `BuildConfig.API_BASE_URL`, `AndroidManifest.xml`, `network_security_config.xml` (debug) và `rules.keep`**

- Thêm vào `libs.versions.toml` & `app/build.gradle.kts`: `com.squareup.retrofit2:retrofit:2.11.0`, `com.squareup.retrofit2:converter-gson:2.11.0`, `com.squareup.okhttp3:okhttp:4.12.0`, `androidx.lifecycle:lifecycle-runtime-ktx:2.8.7`, `org.jetbrains.kotlinx:kotlinx-coroutines-android:1.9.0`.
- Bật `buildFeatures { buildConfig = true }` và đặt `buildConfigField("String", "API_BASE_URL", "\"https://10.0.2.2:8443/\"")` trong `defaultConfig`.
- Thêm `<uses-permission android:name="android.permission.INTERNET" />` vào `AndroidManifest.xml`.
- Tạo `app/src/debug/res/xml/network_security_config.xml`: `cleartextTrafficPermitted="false"`, `<trust-anchors>` gồm `@system` và `@raw/qlpt_dev_ca`.
- Cập nhật `rules.keep`: giữ model/DTO cho Gson & Retrofit ở bản R8 release.

- [ ] **Step 2: Viết unit test thất bại `RemoteErrorAndConfigTest.kt` cho `ServerConfig` và `ApiErrorParser`**

```kotlin
class RemoteErrorAndConfigTest {
    @Test
    fun `normalizeHttpsUrl rejects cleartext http and ensures trailing slash`() {
        assertFailsWith<IllegalArgumentException> { ServerConfig.normalizeHttpsUrl("http://192.168.1.5:8443") }
        assertEquals("https://192.168.1.5:8443/", ServerConfig.normalizeHttpsUrl("https://192.168.1.5:8443"))
    }

    @Test
    fun `error parser maps 429 lockout and 409 conflict to clear Vietnamese messages`() {
        val rateErr = ApiErrorParser.parseHttpError(429, """{"error":"ACCOUNT_TEMPORARILY_LOCKED","retryAfterSeconds":900}""")
        assertTrue(rateErr.message.contains("15 phút"))
        val conflict = ApiErrorParser.parseHttpError(409, """{"error":"CONFLICT","message":"Phòng đã có hóa đơn đã thanh toán"}""")
        assertEquals("Phòng đã có hóa đơn đã thanh toán", conflict.message)
    }
}
```

- [ ] **Step 3: Chạy unit test Android xác nhận FAIL**

Run: `.\gradlew.bat testDebugUnitTest --tests com.example.quanlyphongtro.RemoteErrorAndConfigTest`
Expected: FAIL.

- [ ] **Step 4: Cài đặt `ServerConfig.kt`, `SessionManager.kt`, `QlptApi.kt`, `ApiClient.kt`, `OfflineCacheStore.kt` và `QlptRepository.kt`**

- `ApiClient`: Khởi tạo lại Retrofit tự động khi `ServerConfig.getBaseUrl()` thay đổi (ở bản debug); dùng `ConnectionSpec.RESTRICTED_TLS`; `AuthHeaderInterceptor` gắn Bearer token; `TokenRefreshAuthenticator` đồng bộ xoay vòng `/auth/refresh` khi gặp `401`.
- `OfflineCacheStore`: Bảng SQLCipher `encrypted_cache(cache_key TEXT PRIMARY KEY, json_payload TEXT NOT NULL, updated_at INTEGER NOT NULL)` trong file `qlpt_online_cache.db` mã hóa bằng `DatabaseKeyProvider.getPassphraseBytes(context)`. Chỉ cache dữ liệu đọc (`rooms`, `invoices`, `dashboard`, `portal`, `settings`, `tenants_masked`), có `clearAll()` gọi khi đăng xuất và `backupTo(target: File)` cho `DatabaseBackupWorker`.
- `QlptRepository`: Khi các hàm đọc (`getRooms`, `getInvoices`, `getDashboardStats`, `getTenantPortal`, `getTenants`, `getSettings`) gặp `IOException` (mất kết nối tới Server), tự đọc từ `OfflineCacheStore` và trả `AppResult.Success(cached, fromOfflineCache = true)`; các hàm ghi khi gặp `IOException` trả `AppResult.Error("Không kết nối được máy chủ. Vui lòng kiểm tra mạng hoặc cấu hình Server.")`.

- [ ] **Step 5: Chạy unit test Android xác nhận PASS**

Run: `.\gradlew.bat testDebugUnitTest`
Expected: PASS.

- [ ] **Step 6: Commit Task 6**

```powershell
git add gradle/libs.versions.toml app
git commit -m "feat(android): add HTTPS Retrofit client, token auto-refresh, and SQLCipher offline cache"
```

---

### Task 7: Chuyển đổi 4 Activity sang Coroutines Online, Hoàn thiện Tài liệu & Kiểm chứng Build Release

**Files:**
- Modify: `app/src/main/res/layout/activity_login.xml`
- Modify: `app/src/main/java/com/example/quanlyphongtro/LoginActivity.kt`
- Modify: `app/src/main/java/com/example/quanlyphongtro/RegisterActivity.kt`
- Modify: `app/src/main/java/com/example/quanlyphongtro/TenantPortalActivity.kt`
- Modify: `app/src/main/java/com/example/quanlyphongtro/MainActivity.kt`
- Modify: `app/src/main/java/com/example/quanlyphongtro/QuanLyPhongTroApp.kt`
- Modify: `app/src/main/java/com/example/quanlyphongtro/backup/DatabaseBackupWorker.kt`
- Delete: `app/src/main/java/com/example/quanlyphongtro/data/DatabaseHelper.kt`
- Delete: `secure-architecture/android-client/` (đã tích hợp thật vào `app/`)
- Modify: `README.md`
- Modify: `secure-architecture/README.md`

**Interfaces:**
- Consumes: `QlptRepository`, `ServerConfig`, `SessionManager`, `AppResult` từ Task 6.
- Produces: Ứng dụng Android `app-debug.apk` và `app-release-unsigned.apk` biên dịch sạch, kết nối online 100% tới Docker Backend.

- [ ] **Step 1: Cập nhật `activity_login.xml`, `LoginActivity.kt` và `RegisterActivity.kt`**

- Thêm nút `btnServerConfig` ("⚙ Cấu hình máy chủ") dưới khung tài khoản mẫu trên `activity_login.xml` (chỉ hiện khi `UiSecurity.isDebugBuild(this)`, ẩn ở bản `release`), cho phép chọn nhanh preset Máy ảo (`https://10.0.2.2:8443/`) hoặc nhập IP LAN (`https://192.168.x.x:8443/`).
- Trong `LoginActivity`: Kiểm tra tự đăng nhập bằng `lifecycleScope.launch { repository.fetchCurrentUser() }` khi `sessionManager.isRememberMe()`; xử lý đăng nhập, khóa tạm thời (`429`), bắt buộc đổi mật khẩu lần đầu (`mustChangePassword`) qua `repository.changePassword(...)`.
- Trong `RegisterActivity`: Gọi `lifecycleScope.launch { repository.register(...) }`, khóa nút trong lúc chờ phản hồi để chống bấm đúp.

- [ ] **Step 2: Cập nhật `TenantPortalActivity.kt` sang gọi `repository.getTenantPortal()`**

- Tải dữ liệu cổng cư dân từ `/me/portal` qua `lifecycleScope`; nếu `result.fromOfflineCache == true`, hiển thị Toast thông báo chế độ xem ngoại tuyến chỉ đọc; nếu `result.unauthorized == true`, tự đưa về `LoginActivity`.
- Chuyển nút Đổi mật khẩu và Đăng xuất sang gọi `repository.changePassword(...)` và `repository.logout()`.

- [ ] **Step 3: Cập nhật `MainActivity.kt`, `QuanLyPhongTroApp.kt`, `DatabaseBackupWorker.kt` và dọn bỏ `DatabaseHelper.kt` cũ**

- Trong `MainActivity`:
  - Lưu bộ nhớ tạm trên RAM của màn hình (`roomsList`, `tenantsList`, `invoicesList`, `usersList`, `currentSettings`, `dashboardStats`) để tìm kiếm và lọc chip tức thì trên UI sau khi `reloadAllData()` tải bất đồng bộ từ `QlptRepository`.
  - Khi Admin bấm **Sửa khách thuê**, gọi `repository.getTenantDetail(tenant.id)` để lấy số CCCD đã giải mã từ Server điền vào ô nhập, còn danh sách bên ngoài luôn hiển thị CCCD đã che.
  - Khi Admin mở hộp thoại **Lập hóa đơn**, gọi `repository.previewInvoice(...)` (hoặc tính nháp để hiển thị tức thì và Server tính chính thức khi bấm Lưu); mọi thao tác Thêm/Sửa/Xóa/Trả phòng/Thu tiền mặt/Hủy thu tiền/Cấu hình/Quản lý User đều gọi `QlptRepository` trong `lifecycleScope.launch`, vô hiệu hóa nút Lưu khi đang gửi request và tự gọi `reloadAllData()` khi thành công.
- Cập nhật `QuanLyPhongTroApp` và `DatabaseBackupWorker` sang dùng `OfflineCacheStore` (xóa tệp DB offline cũ nếu còn để không giữ PII cũ trên máy), rồi xóa `DatabaseHelper.kt` và thư mục snippet cũ `secure-architecture/android-client/`.

- [ ] **Step 4: Cập nhật `README.md` & `secure-architecture/README.md`, chạy kiểm tra biên dịch Debug + Release R8 + Backend Tests**

- Cập nhật hướng dẫn chạy hệ thống 2 bước (`setup-dev-env.ps1` + `docker compose up -d --build`, cách kết nối từ Máy ảo & Điện thoại thật, cách chạy `simulate-webhook.ps1`).
- Chạy kiểm chứng toàn bộ:
  1. `.\gradlew.bat -p secure-architecture\backend test`
  2. `.\gradlew.bat testDebugUnitTest assembleDebug assembleRelease`
  3. Kiểm tra lại `docker compose ps` và gọi API xác thực end-to-end.
Expected: Toàn bộ lệnh `BUILD SUCCESSFUL`, tạo ra cả APK debug lẫn APK release đã qua R8 obfuscation.

- [ ] **Step 5: Commit Task 7**

```powershell
git add README.md secure-architecture app
git commit -m "feat(android): migrate all screens to live Client-Server API with SQLCipher offline cache"
```
