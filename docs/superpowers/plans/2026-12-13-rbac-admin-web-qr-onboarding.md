# 3-Role RBAC, Admin Website, Multi-House & QR Onboarding Implementation Plan

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:subagent-driven-development (recommended) or superpowers:executing-plans to implement this plan task-by-task. Steps use checkbox (`- [ ]`) syntax for tracking.

**Goal:** Tái cấu trúc hệ thống Smart Nhà Trọ sang mô hình phân quyền 3 vai trò (`ADMIN` trên Website riêng, `LANDLORD` quản lý đa dãy trọ & sinh/duyệt mã QR phòng trên App Android, `TENANT` tự đăng ký an toàn & quét mã QR vào phòng trên App Android) kèm bộ kiểm thử bảo mật đầy đủ.

**Architecture:** Mở rộng lược đồ PostgreSQL/H2 với bảng `boarding_houses`, `room_invites` (chỉ lưu SHA-256 của token 256-bit) và `room_join_requests` (mã hóa CCCD bằng AES-256-GCM); tách rạch ròi các nhóm API Ktor `/admin/*`, `/landlord/*`, `/me/*` kèm kiểm tra kênh đăng nhập `X-Client-Platform`. Phục vụ Website Admin SPA thuần ES Module trực tiếp qua Nginx HTTPS (`:8443/admin-web/`) với CSP nghiêm ngặt, và tích hợp ZXing trên Android cho luồng sinh/quét QR phòng 2 bước.

**Tech Stack:** Kotlin 2.2, Ktor 3.2.3, PostgreSQL 16 / H2 (`MODE=PostgreSQL`), BCrypt, JWT HS256, AES-256-GCM, Nginx 1.27 TLS 1.2/1.3, Vanilla HTML5/CSS3/ES Modules, Android SDK 24–37 (Material 3, Retrofit 2.11, OkHttp 4.12, SQLCipher 4.19, ZXing `zxing-android-embedded:4.3.0` + `core:3.5.3`).

**Spec:** `docs/superpowers/specs/2026-12-13-rbac-admin-web-qr-onboarding-design.md`

## Global Constraints

- Mọi DDL chuẩn trong `secure-architecture/backend/db/schema.sql` phải chạy được trên cả PostgreSQL 16 và H2 (`MODE=PostgreSQL`); phần PL/pgSQL trigger giữ nguyên phía sau `-- === POSTGRESQL_TRIGGERS_START ===`.
- Vai trò hợp lệ duy nhất trong `users.role`: `'ADMIN'`, `'LANDLORD'`, `'TENANT'`; tự động nâng cấp dữ liệu `'USER'` cũ sang `'TENANT'` khi khởi động.
- Tách kênh đăng nhập qua header `X-Client-Platform`: giá trị `ANDROID` từ chối `ADMIN` với `403 ADMIN_MUST_USE_WEB`; giá trị `WEB_ADMIN` từ chối vai trò khác `ADMIN` với `403 USE_MOBILE_APP`; không gửi header thì giữ tương thích kiểm thử API chung.
- Mọi endpoint quản trị trả `404 NOT_FOUND` (không trả `403`) khi sai vai trò hoặc truy cập tài nguyên thuộc `LANDLORD` khác để chống dò cấu trúc API và chống IDOR.
- Mã QR phòng có dạng `qlpt://join?v=1&code=<32_CHAR_BASE64URL_TOKEN>`; DB chỉ lưu `SHA-256` hex của `<RAW_TOKEN>`, không bao giờ lưu token rõ và không bao giờ truyền mã mời/CCCD/SĐT trên URL query string.
- Website Admin tại `/admin-web/` tuân thủ `Content-Security-Policy: default-src 'self'; script-src 'self'; style-src 'self'; img-src 'self' data:; connect-src 'self'; frame-ancestors 'none'; base-uri 'self'` (không inline JS/CSS, không lưu token vào `localStorage`, không render dữ liệu user qua `innerHTML`).
- Ứng dụng Android (`minSdk = 24`) phải biên dịch sạch cả `assembleDebug` và `assembleRelease` (bật R8 obfuscation) và hỗ trợ nhập mã mời thủ công song song với quét Camera ZXing.

## Review Focus

1. **Hai khách cùng quét một mã QR 1-lượt (`maxUses = 1`) hoặc mã bị thu hồi trước lúc duyệt:** Khi gửi yêu cầu và khi Chủ trọ bấm Duyệt, Backend khóa dòng `room_invites` (`FOR UPDATE`), kiểm tra `revoked_at IS NULL` và `used_count < max_uses` để một mã 1-lượt không bao giờ duyệt quá 1 khách (kiểm thử ở Task 3).
2. **Khách quét nhầm QR lạ (URL web, Wi-Fi QR) hoặc dán chuỗi `qlpt://join?v=1&code=...` có khoảng trắng thừa:** Bộ phân tích mã mời ở cả Backend và Android tự cắt khoảng trắng, trích đúng `code` Base64URL 22–64 ký tự và trả `400` an toàn cho mọi chuỗi ngoài định dạng (kiểm thử ở Task 3 và Task 5).
3. **Khách từng vào phòng qua QR sau đó Trả phòng (`checkout`) hoặc bị xóa hồ sơ rồi quét QR vào phòng mới:** `checkout` và xóa `tenant` phải gỡ `users.room_id = NULL` theo `tenants.user_id` (ưu tiên) đồng thời fallback `(room_id, phone_norm)` để khách không bị kẹt lỗi `ALREADY_IN_ROOM` (kiểm thử ở Task 2 và Task 3).
4. **Admin xóa hoặc hạ quyền tài khoản `LANDLORD` đang sở hữu Dãy trọ có dữ liệu:** Backend chặn `409 Conflict` cho cả `DELETE /admin/users/{id}` và `PUT /admin/users/{id}` (khi đổi `role != LANDLORD`) nếu chủ trọ đang sở hữu ít nhất 1 `boarding_house`, hướng dẫn khóa tài khoản thay thế (kiểm thử ở Task 1).
5. **Đổi mật khẩu lần đầu hoặc tự đăng ký dùng mật khẩu chứa chính `username` hoặc số điện thoại:** `PasswordPolicy.validate(password, username, phoneNorm)` phải chặn mật khẩu chứa `username` (>= 3 ký tự, không phân biệt hoa thường) hoặc chuỗi số điện thoại chuẩn hóa ở cả `/auth/register`, `/auth/change-password`, `/admin/users` (kiểm thử ở Task 1 và Task 5).

---

## File Structure Map

### Backend (`secure-architecture/backend/`)
- Modify: `db/schema.sql` — Mở rộng `users.role`, thêm `boarding_houses`, `rooms.house_id` (`UNIQUE(house_id, name)`), `tenants.user_id`, `room_invites`, `room_join_requests`.
- Modify: `src/main/kotlin/vn/qlpt/config/DatabaseSeeder.kt` — Di trú idempotent `'USER' -> 'TENANT'` và seed mẫu 3 vai trò (`admin`, `chutro` với 2 dãy trọ Dãy A & Dãy B cùng có *Phòng 101*, `an`, `binh`, `khachmoi`).
- Modify: `src/main/kotlin/vn/qlpt/model/ApiDtos.kt` — DTO cho Dãy trọ, Phòng kèm `houseId`/`houseName`, Thống kê Admin vs Landlord, QR Invite & Join Request.
- Modify: `src/main/kotlin/vn/qlpt/security/Authz.kt` — `requireAdmin`, `requireLandlord`, `requireTenant`, `ActivePrincipal` helpers.
- Modify: `src/main/kotlin/vn/qlpt/security/PasswordPolicy.kt` — Kiểm tra cấm chứa `username` / `phoneNorm` và hàm `validateUsername`.
- Modify: `src/main/kotlin/vn/qlpt/security/FieldEncryptor.kt` — Thêm hằng AAD `JOIN_REQUEST_ID_CARD_AAD = "room_join_requests.id_card"`.
- Modify: `src/main/kotlin/vn/qlpt/security/UserStore.kt` — Hỗ trợ đọc thêm tên dãy + phòng và đếm `boarding_houses` theo `landlord_id`.
- Modify: `src/main/kotlin/vn/qlpt/auth/AuthRoutes.kt` — Kiểm tra `X-Client-Platform`, đăng ký cứng `TENANT`, kiểm tra `username` allowlist & mật khẩu chống chứa định danh.
- Modify: `src/main/kotlin/vn/qlpt/routes/AdminSystemRoutes.kt` — Quản trị tài khoản 3 vai trò cho Website Admin, thống kê nền tảng `/admin/dashboard`, bảo vệ không xóa/hạ quyền `LANDLORD` đang có dãy trọ.
- Create: `src/main/kotlin/vn/qlpt/routes/LandlordHouseRoutes.kt` — CRUD `/landlord/houses`, `/landlord/dashboard`, và các hàm kiểm tra quyền sở hữu dãy/phòng chống IDOR.
- Rename/Replace: `src/main/kotlin/vn/qlpt/routes/AdminRoomRoutes.kt` -> `LandlordRoomRoutes.kt` — CRUD `/landlord/rooms` + `checkout` gắn `house_id` và kiểm tra `landlord_id`.
- Rename/Replace: `src/main/kotlin/vn/qlpt/routes/AdminTenantRoutes.kt` -> `LandlordTenantRoutes.kt` — CRUD `/landlord/tenants` + giải mã CCCD phòng mình + gỡ `users.room_id` theo `user_id` & `phone_norm`.
- Modify: `src/main/kotlin/vn/qlpt/invoice/InvoiceRoutes.kt` — Chuyển sang `/landlord/invoices`, lấy đơn giá điện/nước/dịch vụ từ `boarding_houses` của phòng đó.
- Create: `src/main/kotlin/vn/qlpt/routes/QrInviteAndJoinRoutes.kt` — Sinh/thu hồi mã QR phòng, xem trước mã mời, gửi/hủy yêu cầu vào phòng, xem CCCD yêu cầu và duyệt/từ chối yêu cầu trong 1 transaction.
- Modify: `src/main/kotlin/vn/qlpt/routes/PortalRoutes.kt` — `/me/portal` trả thêm `myHouse` và `pendingJoinRequest`, bỏ lộ danh sách phòng trống toàn hệ thống.
- Modify: `src/main/kotlin/vn/qlpt/Application.kt` — Đăng ký `RateLimitName("qr-join")` và mount đầy đủ `/admin/*`, `/landlord/*`, `/me/*`.
- Tests: `src/test/kotlin/vn/qlpt/{SchemaAndSeederTest,AuthAndSecurityTest,DomainAndIdorTest,InvoiceAndWebhookTest,QrOnboardingSecurityTest,AdminWebSecurityTest}.kt` + đồng bộ bản sao `d:\02_Projects\ATBM-main\AuthAndSecurityTest.kt`.

### Website Admin & Docker (`secure-architecture/admin-web/`, `deploy/`, root)
- Create: `secure-architecture/admin-web/index.html` — Khung giao diện SPA quản trị hệ thống (Đăng nhập, Đổi mật khẩu bắt buộc, Tổng quan, Tài khoản, Audit Logs).
- Create: `secure-architecture/admin-web/styles.css` — Giao diện bảng điều khiển responsive, rõ ràng, không dùng inline style.
- Create: `secure-architecture/admin-web/app.js` — Quản lý phiên (`accessToken` trên RAM, `refreshToken` trong `sessionStorage`, header `X-Client-Platform: WEB_ADMIN`), CRUD tài khoản 3 vai trò và lọc Audit Logs an toàn bằng `textContent`.
- Modify: `secure-architecture/backend/deploy/nginx.conf` — Location `/admin-web/` với CSP chặt chẽ.
- Modify: `docker-compose.yml` — Mount `./secure-architecture/admin-web:/usr/share/nginx/html/admin-web:ro`.

### Android App (`app/`)
- Modify: `gradle/libs.versions.toml`, `app/build.gradle.kts`, `app/src/main/keepRules/rules.keep`, `app/src/main/AndroidManifest.xml` — Tích hợp ZXing và cấu hình Camera không bắt buộc phần cứng cho Emulator.
- Modify: `app/src/main/java/com/example/quanlyphongtro/model/Models.kt` — 3 vai trò `UserAccount`, `BoardingHouse`, `Room` kèm `houseId`/`houseName`, `RoomInvite`, `RoomInvitePreview`, `JoinRequest`, `LandlordDashboardStats`.
- Create: `app/src/main/java/com/example/quanlyphongtro/util/QrPayloadParser.kt` — Trích xuất mã mời từ chuỗi QR hoặc mã nhập tay.
- Modify: `app/src/main/java/com/example/quanlyphongtro/util/PasswordPolicy.kt` — Kiểm tra `username` allowlist và cấm mật khẩu chứa `username`/SĐT.
- Modify: `app/src/main/java/com/example/quanlyphongtro/remote/{ApiClient,QlptApi}.kt` & `data/{OfflineCacheStore,QlptRepository}.kt` — Gửi `X-Client-Platform: ANDROID`, gọi `/landlord/*` và `/me/join-requests*`, cập nhật cache ngoại tuyến.
- Modify: `LoginActivity.kt`, `RegisterActivity.kt`, `MainActivity.kt`, `TenantPortalActivity.kt`, `adapter/RoomAdapter.kt` + XML layouts (`activity_login.xml`, `activity_main.xml`, `activity_tenant_portal.xml`, `item_room.xml`, `bottom_nav_menu.xml`, `dialog_house.xml`, `dialog_room_qr.xml`, `dialog_join_requests.xml`, `dialog_scan_join.xml`).
- Tests & Docs: `app/src/test/java/com/example/quanlyphongtro/{QrAndAuthPolicyTest,RemoteErrorAndConfigTest}.kt`, `README.md`.

---

### Task 1: Backend Schema, 3-Role Authz, Channel Separation & Hardened Self-Registration

**Files:**
- Modify: `secure-architecture/backend/db/schema.sql`
- Modify: `secure-architecture/backend/src/main/kotlin/vn/qlpt/config/DatabaseSeeder.kt`
- Modify: `secure-architecture/backend/src/main/kotlin/vn/qlpt/model/ApiDtos.kt`
- Modify: `secure-architecture/backend/src/main/kotlin/vn/qlpt/security/FieldEncryptor.kt`
- Modify: `secure-architecture/backend/src/main/kotlin/vn/qlpt/security/PasswordPolicy.kt`
- Modify: `secure-architecture/backend/src/main/kotlin/vn/qlpt/security/UserStore.kt`
- Modify: `secure-architecture/backend/src/main/kotlin/vn/qlpt/security/Authz.kt`
- Modify: `secure-architecture/backend/src/main/kotlin/vn/qlpt/auth/AuthRoutes.kt`
- Modify: `secure-architecture/backend/src/main/kotlin/vn/qlpt/routes/AdminSystemRoutes.kt`
- Test: `secure-architecture/backend/src/test/kotlin/vn/qlpt/SchemaAndSeederTest.kt`
- Test: `secure-architecture/backend/src/test/kotlin/vn/qlpt/AuthAndSecurityTest.kt`

**Interfaces:**
- Produces:
  - `FieldEncryptor.JOIN_REQUEST_ID_CARD_AAD = "room_join_requests.id_card"`
  - `PasswordPolicy.validate(password: String, username: String? = null, phoneNorm: String? = null): String?`
  - `PasswordPolicy.validateUsername(username: String): String?` (regex `^[a-zA-Z0-9._-]{3,32}$`, không giống SĐT)
  - `Authz.requireAdmin(call: ApplicationCall): ActivePrincipal` (`role == "ADMIN"`, ngược lại ném `NotFoundException`)
  - `Authz.requireLandlord(call: ApplicationCall): ActivePrincipal` (`role == "LANDLORD"`, ngược lại ném `NotFoundException`)
  - `Authz.requireTenant(call: ApplicationCall): ActivePrincipal` (`role == "TENANT"`, ngược lại ném `NotFoundException`)
  - DTOs trong `vn.qlpt.model`: `BoardingHouseDto`, `BoardingHouseUpsertRequest`, `RoomDto` (có `houseId: Long = 0L`, `houseName: String = ""`), `RoomUpsertRequest` (có `houseId: Long`), `AdminDashboardStatsDto`, `LandlordDashboardStatsDto`, `CreateInviteRequest`, `RoomInviteCreatedDto`, `InviteCodeRequest`, `RoomInvitePreviewDto`, `CreateJoinRequest`, `JoinRequestDto`, `ApproveJoinRequest`, `RejectJoinRequest`, `TenantPortalDto` (có `myHouse: BoardingHouseDto? = null`, `pendingJoinRequest: JoinRequestDto? = null`).

- [ ] **Step 1: Write failing tests in `SchemaAndSeederTest.kt` and `AuthAndSecurityTest.kt`**

Cập nhật `SchemaAndSeederTest.kt` và thêm các test bảo mật mới trong `AuthAndSecurityTest.kt`:
- Seed tạo đúng 5 tài khoản: `admin` (`ADMIN`), `chutro` (`LANDLORD`), `an` (`TENANT`), `binh` (`TENANT`), `khachmoi` (`TENANT`, `room_id IS NULL`); 2 dãy trọ thuộc `chutro` (*Dãy A - Cơ sở Cầu Giấy* và *Dãy B - Cơ sở Đống Đa*) cùng chứa phòng tên `"Phòng 101"`.
- `POST /auth/login` với header `X-Client-Platform: ANDROID` cho `admin` trả `403` (`error == "ADMIN_MUST_USE_WEB"`); với `X-Client-Platform: WEB_ADMIN` cho `chutro` và `an` trả `403` (`error == "USE_MOBILE_APP"`).
- `POST /auth/register` luôn tạo `role == "TENANT"`, từ chối `username` chứa `<script>` hoặc khoảng trắng, từ chối mật khẩu chứa `username` hoặc SĐT (`"KhachMoi123"` cho user `khachmoi`, `"Ab0901999888"` cho SĐT `0901999888`), và `POST /auth/change-password` cũng chặn mật khẩu mới chứa `username`/SĐT.
- `DELETE /admin/users/{chutroId}` và `PUT /admin/users/{chutroId}` (đổi `role` sang `"TENANT"`) trả `409 Conflict` khi `chutro` đang sở hữu `boarding_houses`.

- [ ] **Step 2: Run backend tests to verify failure**

Run: `.\secure-architecture\backend\gradlew.bat -p secure-architecture\backend test --tests "vn.qlpt.SchemaAndSeederTest" --tests "vn.qlpt.AuthAndSecurityTest"`
Expected: FAIL (compile/assertion failure do chưa có vai trò `LANDLORD`/`TENANT`, bảng mới và kiểm tra `X-Client-Platform`).

- [ ] **Step 3: Implement schema, seeder, DTOs, `Authz`, `PasswordPolicy`, `AuthRoutes`, and `AdminSystemRoutes`**

- Cập nhật `db/schema.sql` với các bảng `boarding_houses`, `rooms` (`house_id`, `UNIQUE(house_id, name)`), `users` (`role IN ('ADMIN', 'LANDLORD', 'TENANT')`), `tenants` (`user_id`), `room_invites`, `room_join_requests`.
- Cập nhật `DatabaseSeeder.kt` chạy migration idempotent cho DB cũ (`UPDATE users SET role = 'TENANT' WHERE role = 'USER'`) và nạp dữ liệu mẫu 2 dãy trọ + 5 tài khoản.
- Cập nhật `ApiDtos.kt`, `FieldEncryptor.kt`, `PasswordPolicy.kt`, `UserStore.kt`, `Authz.kt`, `AuthRoutes.kt` (`X-Client-Platform` + hardened `/auth/register` & `/auth/change-password`) và `AdminSystemRoutes.kt` (`/admin/users` cho 3 vai trò, chặn `409` khi xóa/hạ quyền `LANDLORD` đang có dãy trọ, `/admin/dashboard` trả `AdminDashboardStatsDto`). Cập nhật tạm tham số `houseId` ở `AdminRoomRoutes.kt` để toàn project compile sạch.

- [ ] **Step 4: Run tests for Task 1 to verify they pass**

Run: `.\secure-architecture\backend\gradlew.bat -p secure-architecture\backend test --tests "vn.qlpt.SchemaAndSeederTest" --tests "vn.qlpt.AuthAndSecurityTest"`
Expected: PASS (0 failures).

- [ ] **Step 5: Commit Task 1**

```powershell
git -C d:\02_Projects\ATBM-main\ATBM-main add secure-architecture/backend/db/schema.sql secure-architecture/backend/src/
git -C d:\02_Projects\ATBM-main\ATBM-main commit --only -m "feat(backend): add 3-role RBAC schema, multi-house seeder, channel guard and registration hardening" -- secure-architecture/backend/db/schema.sql secure-architecture/backend/src/
```

---

### Task 2: Backend Multi-House Landlord Routes (`/landlord/*`) & Anti-IDOR Isolation

**Files:**
- Create: `secure-architecture/backend/src/main/kotlin/vn/qlpt/routes/LandlordHouseRoutes.kt`
- Create: `secure-architecture/backend/src/main/kotlin/vn/qlpt/routes/LandlordRoomRoutes.kt`
- Create: `secure-architecture/backend/src/main/kotlin/vn/qlpt/routes/LandlordTenantRoutes.kt`
- Delete: `secure-architecture/backend/src/main/kotlin/vn/qlpt/routes/AdminRoomRoutes.kt`
- Delete: `secure-architecture/backend/src/main/kotlin/vn/qlpt/routes/AdminTenantRoutes.kt`
- Modify: `secure-architecture/backend/src/main/kotlin/vn/qlpt/invoice/InvoiceRoutes.kt`
- Modify: `secure-architecture/backend/src/main/kotlin/vn/qlpt/Application.kt`
- Test: `secure-architecture/backend/src/test/kotlin/vn/qlpt/DomainAndIdorTest.kt`
- Test: `secure-architecture/backend/src/test/kotlin/vn/qlpt/InvoiceAndWebhookTest.kt`

**Interfaces:**
- Consumes: `Authz.requireLandlord`, `BoardingHouseDto`, `BoardingHouseUpsertRequest`, `LandlordDashboardStatsDto`, `RoomDto`, `TenantDto`, `InvoiceDto`.
- Produces:
  - `fun Route.landlordHouseRoutes()` (`/landlord/houses` GET/POST/PUT/DELETE, `/landlord/dashboard` GET với `?houseId=` tùy chọn)
  - `fun Route.landlordRoomRoutes()` (`/landlord/rooms` GET `?houseId=` / POST / PUT `/{id}` / DELETE `/{id}` / POST `/{id}/checkout`)
  - `fun Route.landlordTenantRoutes()` (`/landlord/tenants` GET `?houseId=` / GET `/{id}` / POST / PUT `/{id}` / DELETE `/{id}`)
  - `fun Route.invoiceRoutes()` chuyển sang `/landlord/invoices` (GET `?houseId=`, POST `/preview`, POST, PATCH `/{id}/readings`, DELETE `/{id}`, POST `/{id}/manual-payment`, POST `/{id}/revert-payment`)
  - Helpers nội bộ trong package `vn.qlpt.routes`: `requireOwnedHouse(c: Connection, houseId: Long, landlordId: Long): BoardingHouseDto`, `requireOwnedRoom(c: Connection, roomId: Long, landlordId: Long): OwnedRoomInfo`, `syncRoomStatus(c: Connection, roomId: Long)`, `unlinkTenantUsersFromRoom(c: Connection, roomId: Long, tenantUserId: Long?, phoneNorm: String)`.

- [ ] **Step 1: Update and add failing multi-house & cross-landlord IDOR tests in `DomainAndIdorTest.kt` and `InvoiceAndWebhookTest.kt`**

Kiểm tra các bất biến:
- `ADMIN` gọi bất kỳ `/landlord/*` đều nhận `404`; `LANDLORD` (`chutro`) gọi `/admin/*` đều nhận `404`; `TENANT` (`an`) gọi `/admin/*` hoặc `/landlord/*` đều nhận `404`.
- Admin tạo thêm `chutro2` (`LANDLORD`); `chutro2` tạo dãy trọ riêng; `chutro2` gọi GET/PUT/DELETE/checkout/invoice lên `houseId`, `roomId`, `tenantId`, `invoiceId` của `chutro` đều nhận `404` (chống IDOR chéo chủ trọ).
- Trong cùng Dãy A, tạo thêm `"Phòng 101"` bị chặn `409`, nhưng ở Dãy B tạo `"Phòng 102"` (trùng tên với Dãy A) thành công `201`.
- Lập hóa đơn cho phòng thuộc Dãy A dùng đơn giá Dãy A (`3500 / 15000 / 100000`), còn phòng thuộc Dãy B tự động tính theo đơn giá Dãy B (`3800 / 18000 / 120000`); webhook HMAC-SHA256 `/payments/webhook` vẫn chốt thanh toán bất biến chính xác.
- Xóa dãy trọ đang có phòng hoặc hóa đơn đã thu bị chặn `409`.

- [ ] **Step 2: Run `DomainAndIdorTest` and `InvoiceAndWebhookTest` to verify failure**

Run: `.\secure-architecture\backend\gradlew.bat -p secure-architecture\backend test --tests "vn.qlpt.DomainAndIdorTest" --tests "vn.qlpt.InvoiceAndWebhookTest"`
Expected: FAIL (chưa có `/landlord/*` routes).

- [ ] **Step 3: Implement `LandlordHouseRoutes`, `LandlordRoomRoutes`, `LandlordTenantRoutes`, and multi-house `InvoiceRoutes`**

- Triển khai kiểm tra quyền sở hữu `bh.landlord_id = landlord.id` ở mọi truy vấn đọc/ghi.
- Khi `checkout` phòng hoặc xóa/chuyển phòng một `tenant`, gọi `unlinkTenantUsersFromRoom` gỡ `users.room_id = NULL` cho cả `id = tenant.user_id` lẫn `(room_id = ? AND phone_norm = ?)`.
- Trong `InvoiceRoutes.kt`, truy vấn `rooms JOIN boarding_houses` theo `(roomId, landlord.id)` để lấy `roomPrice` và cấu hình đơn giá/bậc thang của chính dãy trọ đó.
- Mount `landlordHouseRoutes()`, `landlordRoomRoutes()`, `landlordTenantRoutes()`, `invoiceRoutes()` trong `Application.kt` và xóa 2 file `AdminRoomRoutes.kt`, `AdminTenantRoutes.kt`.

- [ ] **Step 4: Run backend tests to verify pass**

Run: `.\secure-architecture\backend\gradlew.bat -p secure-architecture\backend test`
Expected: PASS trên toàn bộ test hiện có.

- [ ] **Step 5: Commit Task 2**

```powershell
git -C d:\02_Projects\ATBM-main\ATBM-main add -A secure-architecture/backend/src/
git -C d:\02_Projects\ATBM-main\ATBM-main commit --only -m "feat(backend): isolate landlord multi-house CRUD, rooms, tenants and per-house billing" -- secure-architecture/backend/src/
```

---

### Task 3: Backend Secure QR Invites & Two-Step Join Request Approval

**Files:**
- Create: `secure-architecture/backend/src/main/kotlin/vn/qlpt/routes/QrInviteAndJoinRoutes.kt`
- Modify: `secure-architecture/backend/src/main/kotlin/vn/qlpt/routes/PortalRoutes.kt`
- Modify: `secure-architecture/backend/src/main/kotlin/vn/qlpt/Application.kt`
- Create: `secure-architecture/backend/src/test/kotlin/vn/qlpt/QrOnboardingSecurityTest.kt`
- Modify: `d:\02_Projects\ATBM-main\AuthAndSecurityTest.kt`

**Interfaces:**
- Consumes: `Authz.requireLandlord`, `Authz.requireTenant`, `Authz.requireActiveUser`, `FieldEncryptor.JOIN_REQUEST_ID_CARD_AAD`, `FieldEncryptor.TENANT_ID_CARD_AAD`, `requireOwnedRoom`, `syncRoomStatus`.
- Produces:
  - `QrTokenCodec.extractRawCode(input: String): String?` (chấp nhận `qlpt://join?v=1&code=<CODE>` hoặc `<CODE>` thuần khớp `^[A-Za-z0-9_-]{22,64}$`)
  - `QrTokenCodec.sha256Hex(rawCode: String): String`
  - Endpoints Chủ trọ (`requireLandlord`):
    - `POST /landlord/rooms/{id}/invites` -> `201 RoomInviteCreatedDto` (tự thu hồi mã cũ của phòng đó)
    - `DELETE /landlord/rooms/{id}/invites` -> `204`
    - `GET /landlord/join-requests` (`?houseId=&status=`) -> `List<JoinRequestDto>` (CCCD luôn che)
    - `GET /landlord/join-requests/{id}` -> `JoinRequestDto` (CCCD giải mã + ghi audit `JOIN_REQUEST_VIEW_PII`)
    - `POST /landlord/join-requests/{id}/approve` -> `TenantDto` (khóa `FOR UPDATE` trên `room_join_requests` và `room_invites`, kiểm tra `used_count < max_uses` và `revoked_at IS NULL`, tăng `used_count`, chèn `tenants` có `user_id`, gán `users.room_id`, cập nhật `rooms.status = 1`, audit `JOIN_REQUEST_APPROVE`)
    - `POST /landlord/join-requests/{id}/reject` -> `JoinRequestDto` (audit `JOIN_REQUEST_REJECT`)
  - Endpoints Khách thuê (`requireTenant`, bọc trong `rateLimit(RateLimitName("qr-join"))` 10 req/phút/IP):
    - `POST /me/join-requests/preview` -> `RoomInvitePreviewDto`
    - `POST /me/join-requests` -> `201 JoinRequestDto` (kiểm tra `^\d{9}(\d{3})?$` cho CCCD, chặn nếu `room_id != null` hoặc đã có yêu cầu `PENDING`)
    - `DELETE /me/join-requests/{id}` -> `204` (chỉ chính chủ hủy khi còn `PENDING`)
  - `GET /me/portal` trả `TenantPortalDto` kèm `myHouse` và `pendingJoinRequest` đang `PENDING` (nếu có).

- [ ] **Step 1: Write comprehensive security & edge-case tests in `QrOnboardingSecurityTest.kt`**

Bao phủ đầy đủ:
- Sinh mã QR phòng: DB `room_invites` chỉ lưu `token_hash` 64 ký tự hex (không trùng `inviteCode` gốc); bấm sinh mã mới tự thu hồi mã cũ (`400 INVALID_OR_EXPIRED_INVITE` khi dùng mã cũ).
- Khách `khachmoi` gửi chuỗi QR đầy đủ `  qlpt://join?v=1&code=...  ` (có khoảng trắng thừa) -> `preview` trả đúng tên dãy, địa chỉ, tên phòng, giá thuê, giá điện/nước; chuỗi QR lạ (`https://evil.example/qr`, `WIFI:S:Home;;`) -> `400`.
- Khách gửi yêu cầu kèm CCCD `001200012345`: DB `room_join_requests.id_card_enc` được mã hóa `v1:...`, danh sách của chủ trọ chỉ thấy `********2345`, gọi chi tiết `GET /landlord/join-requests/{id}` giải mã đúng và ghi `JOIN_REQUEST_VIEW_PII`.
- Hai khách (`khachmoi` và một khách mới tự đăng ký `khach2`) cùng quét 1 mã QR có `maxUses = 1`: khi Chủ trọ duyệt `khachmoi` thành công, việc duyệt tiếp `khach2` trên cùng mã đó bị chặn `409` (`INVITE_EXHAUSTED`) và `khach2` cũng không quét mới được mã đó nữa.
- Chủ trọ khác (`chutro2`) cố xem hoặc duyệt yêu cầu QR của `chutro` nhận `404`.
- Sau khi `khachmoi` được duyệt rồi Chủ trọ bấm `POST /landlord/rooms/{id}/checkout`, `khachmoi` có `roomId == null` trở lại và có thể quét mã QR mới để xin vào phòng khác bình thường.

- [ ] **Step 2: Run `QrOnboardingSecurityTest` to verify failure**

Run: `.\secure-architecture\backend\gradlew.bat -p secure-architecture\backend test --tests "vn.qlpt.QrOnboardingSecurityTest"`
Expected: FAIL (404 / compile error do chưa có `QrInviteAndJoinRoutes`).

- [ ] **Step 3: Implement `QrInviteAndJoinRoutes.kt`, update `PortalRoutes.kt` and `Application.kt`, and sync root `AuthAndSecurityTest.kt`**

- Đăng ký `RateLimitName("qr-join")` (10 requests / 1 minute theo IP) trong `Application.kt` và mount `qrInviteAndJoinRoutes()`.
- Cài đặt đầy đủ `QrTokenCodec`, các route mời/xem trước/gửi yêu cầu/hủy/duyệt/từ chối với khóa `FOR UPDATE` trong transaction khi duyệt và cập nhật `/me/portal` trong `PortalRoutes.kt`.
- Cập nhật bản sao tổng hợp kiểm thử bảo mật vào `d:\02_Projects\ATBM-main\AuthAndSecurityTest.kt` khớp với `secure-architecture/backend/src/test/kotlin/vn/qlpt/AuthAndSecurityTest.kt` để file ở workspace root có đầy đủ nội dung kiểm thử.

- [ ] **Step 4: Run full backend test suite**

Run: `.\secure-architecture\backend\gradlew.bat -p secure-architecture\backend test`
Expected: PASS toàn bộ 5 test class trên Backend.

- [ ] **Step 5: Commit Task 3**

```powershell
git -C d:\02_Projects\ATBM-main\ATBM-main add secure-architecture/backend/src/
git -C d:\02_Projects\ATBM-main\ATBM-main commit --only -m "feat(backend): implement hashed QR room invites and two-step join approval flow" -- secure-architecture/backend/src/
```

---

### Task 4: Website Admin SPA (`secure-architecture/admin-web/`) & Nginx Hardening

**Files:**
- Create: `secure-architecture/admin-web/index.html`
- Create: `secure-architecture/admin-web/styles.css`
- Create: `secure-architecture/admin-web/app.js`
- Modify: `secure-architecture/backend/deploy/nginx.conf`
- Modify: `docker-compose.yml`
- Create: `secure-architecture/backend/src/test/kotlin/vn/qlpt/AdminWebSecurityTest.kt`

**Interfaces:**
- Consumes:
  - `POST /auth/login` (với header `X-Client-Platform: WEB_ADMIN`), `POST /auth/refresh`, `POST /auth/logout`, `POST /auth/change-password`, `GET /auth/me`
  - `GET /admin/dashboard` -> `AdminDashboardStatsDto`
  - `GET /admin/users`, `POST /admin/users`, `PUT /admin/users/{id}`, `POST /admin/users/{id}/reset-password`, `PATCH /admin/users/{id}/active`, `DELETE /admin/users/{id}`
  - `GET /admin/audit-logs?limit=200`
- Produces:
  - Giao diện quản trị tại `https://<host>:8443/admin-web/` phục vụ tĩnh qua Nginx với CSP chặt.

- [ ] **Step 1: Write failing static security & contract test `AdminWebSecurityTest.kt`**

Viết bài test đọc trực tiếp `admin-web/{index.html,styles.css,app.js}`, `deploy/nginx.conf` và `../../docker-compose.yml` để khóa các bất biến bảo mật:
- `index.html` tồn tại, nhúng `./styles.css` và `<script type="module" src="./app.js"></script>`, **không** chứa `<script>` nội tuyến hay thuộc tính `onclick=`/`onload=`/`style=`.
- `app.js` gửi header `X-Client-Platform` giá trị `WEB_ADMIN`, **không** dùng `localStorage`, **không** dùng `eval(` hay gán dữ liệu động qua `innerHTML =`, và hỗ trợ đủ 3 vai trò `ADMIN`, `LANDLORD`, `TENANT` cùng luồng đổi mật khẩu bắt buộc `/auth/change-password`.
- `nginx.conf` có `location /admin-web/` kèm `Content-Security-Policy` chứa `script-src 'self'`, `frame-ancestors 'none'` và `X-Frame-Options "DENY"`.
- `docker-compose.yml` mount `./secure-architecture/admin-web:/usr/share/nginx/html/admin-web:ro`.

- [ ] **Step 2: Run `AdminWebSecurityTest` to verify failure**

Run: `.\secure-architecture\backend\gradlew.bat -p secure-architecture\backend test --tests "vn.qlpt.AdminWebSecurityTest"`
Expected: FAIL (`index.html` chưa tồn tại và `nginx.conf` chưa có `/admin-web/`).

- [ ] **Step 3: Build `admin-web/{index.html,styles.css,app.js}` and update `nginx.conf` & `docker-compose.yml`**

- Xây dựng SPA quản trị rõ ràng, tiếng Việt chuẩn:
  - Màn hình đăng nhập Admin + Modal bắt buộc đổi mật khẩu lần đầu khi `user.mustChangePassword === true`.
  - Thanh điều hướng 3 mục: **Tổng quan hệ thống** (6 thẻ thống kê người dùng/chủ trọ/khách/dãy/phòng/audit), **Quản lý Tài khoản** (bộ lọc vai trò `Tất cả | Chủ trọ | Khách thuê | Admin`, ô tìm kiếm, bảng danh sách render hoàn toàn bằng `document.createElement` + `textContent`, modal Tạo tài khoản mới — mặc định chọn nhanh `LANDLORD` để cấp tài khoản chủ trọ — Sửa thông tin/vai trò, Khóa/Mở khóa, Đặt lại mật khẩu, Xóa tài khoản), và **Nhật ký Bảo mật** (lọc theo nhóm hành động, xem chi tiết JSON cũ/mới).
- Cập nhật `nginx.conf` (thêm `location = /admin-web` redirect sang `/admin-web/` và `location /admin-web/` với `alias /usr/share/nginx/html/admin-web/;` + CSP headers) và `docker-compose.yml`.

- [ ] **Step 4: Run backend tests including `AdminWebSecurityTest`**

Run: `.\secure-architecture\backend\gradlew.bat -p secure-architecture\backend test`
Expected: PASS toàn bộ.

- [ ] **Step 5: Commit Task 4**

```powershell
git -C d:\02_Projects\ATBM-main\ATBM-main add secure-architecture/admin-web/ secure-architecture/backend/deploy/nginx.conf secure-architecture/backend/src/test/ docker-compose.yml
git -C d:\02_Projects\ATBM-main\ATBM-main commit --only -m "feat(admin-web): add CSP-hardened Admin Website SPA served via Nginx TLS" -- secure-architecture/admin-web/ secure-architecture/backend/deploy/nginx.conf secure-architecture/backend/src/test/ docker-compose.yml
```

---

### Task 5: Android Data Layer, 3-Role Models, QR Payload Parser & ZXing Dependencies

**Files:**
- Modify: `gradle/libs.versions.toml`
- Modify: `app/build.gradle.kts`
- Modify: `app/src/main/keepRules/rules.keep`
- Modify: `app/src/main/AndroidManifest.xml`
- Modify: `app/src/main/java/com/example/quanlyphongtro/model/Models.kt`
- Create: `app/src/main/java/com/example/quanlyphongtro/util/QrPayloadParser.kt`
- Modify: `app/src/main/java/com/example/quanlyphongtro/util/PasswordPolicy.kt`
- Modify: `app/src/main/java/com/example/quanlyphongtro/remote/ApiClient.kt`
- Modify: `app/src/main/java/com/example/quanlyphongtro/remote/QlptApi.kt`
- Modify: `app/src/main/java/com/example/quanlyphongtro/data/OfflineCacheStore.kt`
- Modify: `app/src/main/java/com/example/quanlyphongtro/data/QlptRepository.kt`
- Create: `app/src/test/java/com/example/quanlyphongtro/QrAndAuthPolicyTest.kt`
- Modify: `app/src/test/java/com/example/quanlyphongtro/RemoteErrorAndConfigTest.kt`

**Interfaces:**
- Consumes: REST API mới từ Tasks 1–3.
- Produces:
  - `UserAccount.ROLE_ADMIN = "ADMIN"`, `ROLE_LANDLORD = "LANDLORD"`, `ROLE_TENANT = "TENANT"`, `isLandlord`, `isTenant`, `isAdmin`
  - Domain models: `BoardingHouse`, `Room` (có `houseId`, `houseName`), `RoomInvite`, `RoomInvitePreview`, `JoinRequest`, `LandlordDashboardStats`, `TenantPortalData` (có `myHouse: BoardingHouse?`, `pendingJoinRequest: JoinRequest?`)
  - `QrPayloadParser.extractInviteCode(raw: String): String?`
  - `PasswordPolicy.validate(password: String, username: String? = null, phone: String? = null): String?` & `PasswordPolicy.validateUsername(username: String): String?`
  - `QlptRepository` methods cho Chủ trọ (`getHouses`, `createHouse`, `updateHouse`, `deleteHouse`, `getLandlordDashboard`, `getRooms(houseId)`, `getTenants(houseId)`, `getInvoices(houseId)`, `createRoomInvite`, `revokeRoomInvites`, `getJoinRequests`, `getJoinRequestDetail`, `approveJoinRequest`, `rejectJoinRequest`) và Khách thuê (`previewRoomInvite`, `submitJoinRequest`, `cancelJoinRequest`, `getTenantPortal`).

- [ ] **Step 1: Write failing Android unit tests in `QrAndAuthPolicyTest.kt` and `RemoteErrorAndConfigTest.kt`**

Kiểm tra:
- `QrPayloadParser.extractInviteCode` trích đúng mã từ `qlpt://join?v=1&code=AbCdEf1234567890_ZYXWVUTSRQPONML`, từ chuỗi có khoảng trắng đầu/cuối, từ mã 32 ký tự dán trực tiếp; trả `null` cho `https://google.com`, `WIFI:S:Test;;`, chuỗi ngắn `< 22` ký tự hoặc chứa ký tự đặc biệt.
- `PasswordPolicy.validate` chặn mật khẩu chứa `username` hoặc SĐT đã chuẩn hóa (`+84 901 234 567` -> chặn `"Ab0901234567"`), `validateUsername` chặn khoảng trắng/ký tự `<script>`/chuỗi giống SĐT.
- `UserAccount` phân biệt chính xác `isAdmin`, `isLandlord`, `isTenant` (kể cả tương thích ngược `"USER"` -> `isTenant == true`).
- Ánh xạ mã lỗi Backend mới (`ADMIN_MUST_USE_WEB`, `INVALID_OR_EXPIRED_INVITE`, `INVITE_EXHAUSTED`, `PENDING_REQUEST_EXISTS`, `ALREADY_IN_ROOM`) sang thông báo tiếng Việt rõ ràng.

- [ ] **Step 2: Run Android unit tests to verify failure**

Run: `.\gradlew.bat testDebugUnitTest`
Expected: FAIL (`QrPayloadParser` và các model/hàm mới chưa tồn tại).

- [ ] **Step 3: Add ZXing dependencies, update Android models, parsers, Retrofit API, SQLCipher cache keys, and Repository**

- Thêm `zxing-android-embedded = "4.3.0"` và `zxing-core = "3.5.3"` vào `libs.versions.toml` & `app/build.gradle.kts`; bổ sung keep rules cho `com.google.zxing.**` và các DTO mới trong `rules.keep`; thêm `<uses-permission android:name="android.permission.CAMERA" />` và `<uses-feature android:name="android.hardware.camera" android:required="false" />` vào `AndroidManifest.xml`.
- Cập nhật `ApiClient.kt` gắn header `X-Client-Platform: ANDROID` trong `AuthHeaderInterceptor`.
- Cập nhật `Models.kt`, `QrPayloadParser.kt`, `PasswordPolicy.kt`, `QlptApi.kt`, `OfflineCacheStore.kt` (thêm khóa `houses`), và `QlptRepository.kt` (tạm thời cập nhật lời gọi tương ứng ở `MainActivity.kt` / `TenantPortalActivity.kt` nếu đổi chữ ký hàm để `testDebugUnitTest` compile sạch).

- [ ] **Step 4: Run Android unit tests to verify pass**

Run: `.\gradlew.bat testDebugUnitTest`
Expected: PASS.

- [ ] **Step 5: Commit Task 5**

```powershell
git -C d:\02_Projects\ATBM-main\ATBM-main add gradle/libs.versions.toml app/build.gradle.kts app/src/main/AndroidManifest.xml app/src/main/keepRules/rules.keep app/src/main/java/ app/src/test/
git -C d:\02_Projects\ATBM-main\ATBM-main commit --only -m "feat(android): update data layer for 3-role RBAC, multi-house APIs and ZXing QR support" -- gradle/libs.versions.toml app/build.gradle.kts app/src/main/AndroidManifest.xml app/src/main/keepRules/rules.keep app/src/main/java/ app/src/test/
```

---

### Task 6: Android UI (Landlord Multi-House + QR Dialogs, Tenant QR Scanner + Join Flow), Full Verification & Docs

**Files:**
- Modify: `app/src/main/java/com/example/quanlyphongtro/LoginActivity.kt`
- Modify: `app/src/main/java/com/example/quanlyphongtro/RegisterActivity.kt`
- Modify: `app/src/main/java/com/example/quanlyphongtro/MainActivity.kt`
- Modify: `app/src/main/java/com/example/quanlyphongtro/TenantPortalActivity.kt`
- Modify: `app/src/main/java/com/example/quanlyphongtro/adapter/RoomAdapter.kt`
- Modify: `app/src/main/res/menu/bottom_nav_menu.xml`
- Modify: `app/src/main/res/layout/activity_login.xml`
- Modify: `app/src/main/res/layout/activity_main.xml`
- Modify: `app/src/main/res/layout/activity_tenant_portal.xml`
- Modify: `app/src/main/res/layout/dialog_room.xml`
- Modify: `app/src/main/res/layout/item_room.xml`
- Create: `app/src/main/res/layout/dialog_house.xml`
- Create: `app/src/main/res/layout/dialog_room_qr.xml`
- Create: `app/src/main/res/layout/dialog_join_requests.xml`
- Create: `app/src/main/res/layout/dialog_scan_join.xml`
- Modify: `README.md`

**Interfaces:**
- Consumes: Toàn bộ `QlptRepository`, `QrPayloadParser`, `PasswordPolicy`, ZXing `ScanContract` / `ScanOptions` / `BarcodeEncoder`.
- Produces: Luồng UI hoàn chỉnh trên Android cho `LANDLORD` và `TENANT`, APK `debug` + `release` (R8), và tài liệu hướng dẫn cập nhật trong `README.md`.

- [ ] **Step 1: Update `LoginActivity` & `RegisterActivity` for 3-role routing and hardened validation**

- `LoginActivity`: Điều hướng `user.isLandlord -> MainActivity`, `user.isTenant -> TenantPortalActivity`; nếu `user.isAdmin` (từ phiên cũ) thì đăng xuất cục bộ và báo dùng Website Admin (`/admin-web/`). Ở bản `debug`, đổi 2 nút điền nhanh thành **Chủ trọ (`chutro`)** và **Khách mới (`khachmoi`)**.
- `RegisterActivity`: Áp dụng `PasswordPolicy.validateUsername(username)` và `PasswordPolicy.validate(password, username, phone)` trước khi gọi `repository.register(...)`.

- [ ] **Step 2: Refactor `MainActivity` & `RoomAdapter` for Landlord Multi-House, QR Invite & Join Request Approval**

- Bỏ tab Quản trị tài khoản khỏi `bottom_nav_menu.xml` (còn 3 tab: `Phòng`, `Khách thuê`, `Hóa đơn`) và gỡ `UserAdapter` khỏi `MainActivity`.
- Thêm thanh chọn **Dãy trọ** (`Spinner` *Tất cả dãy trọ* + danh sách `housesList`, kèm nút **+ Dãy / Sửa Dãy** mở `dialog_house.xml` chỉnh tên, địa chỉ, SĐT liên hệ, đơn giá điện/nước/phí dịch vụ/bậc thang của dãy đang chọn).
- Trên `dialog_room.xml` cho phép chọn Dãy trọ khi tạo phòng; trên `item_room.xml` hiển thị tên Dãy trọ kèm nút **"Mã QR"** mở `dialog_room_qr.xml`: chọn thời hạn (15 phút / 24 giờ), vẽ ảnh QR `512x512` bằng `BarcodeEncoder().encodeBitmap(qrPayload, BarcodeFormat.QR_CODE, 512, 512)`, nút **Sao chép mã**, nút **Làm mới mã** và nút **Thu hồi mã**.
- Hiển thị nút nổi bật **"Yêu cầu vào phòng chờ duyệt (N)"** trên thẻ điều khiển Chủ trọ -> mở `dialog_join_requests.xml` liệt kê các yêu cầu `PENDING` với các thao tác: **Xem CCCD** (gọi `getJoinRequestDetail` có Audit Log), **Duyệt vào phòng** (nhập Ngày bắt đầu & Tiền cọc -> gọi `approveJoinRequest`), **Từ chối** (nhập lý do -> gọi `rejectJoinRequest`).

- [ ] **Step 3: Upgrade `TenantPortalActivity` with ZXing QR Scanner, Manual Code Fallback & Pending Request State**

- Đăng ký `ActivityResultLauncher<ScanOptions>` với `ScanContract()` của ZXing trong `TenantPortalActivity`.
- Khi `portal.myRoom == null`:
  - Nếu `portal.pendingJoinRequest == null`: hiện khu vực hướng dẫn kèm 2 nút **"📷 Quét mã QR phòng"** và **"⌨ Nhập mã mời"** -> phân tích qua `QrPayloadParser.extractInviteCode` -> gọi `previewRoomInvite` -> mở `dialog_scan_join.xml` hiển thị tên Dãy, Địa chỉ, Phòng, Giá phòng, Giá điện/nước và ô nhập **Số CCCD (9/12 số)** + **Quê quán** + **Ghi chú** -> bấm **Gửi yêu cầu tham gia**.
  - Nếu `portal.pendingJoinRequest != null`: hiện thẻ trạng thái *"Đang chờ chủ trọ duyệt"* kèm tên Dãy - Phòng, CCCD đã che, ngày gửi và nút **"Hủy yêu cầu"**.
- Khi `portal.myRoom != null`: hiển thị đầy đủ Tên Dãy trọ + Địa chỉ, thông tin Phòng, Tiền cọc, Hóa đơn hàng tháng và gọi SĐT liên hệ của Dãy trọ.

- [ ] **Step 4: Update `README.md` and run full Backend + Android Debug/Release verification**

Cập nhật `README.md` (bảng tài khoản mẫu 3 vai trò `admin`, `chutro`, `an`, `binh`, `khachmoi`; đường dẫn Website Admin `https://localhost:8443/admin-web/`; hướng dẫn tạo Dãy trọ & quét QR phòng).

Run:
1. `.\secure-architecture\backend\gradlew.bat -p secure-architecture\backend test`
2. `.\gradlew.bat testDebugUnitTest assembleDebug assembleRelease`

Expected: Cả 2 lệnh đều `BUILD SUCCESSFUL`, toàn bộ test Backend + Android đều PASS, R8 build bản `release` thành công không lỗi.

- [ ] **Step 5: Commit Task 6**

```powershell
git -C d:\02_Projects\ATBM-main\ATBM-main add app/src/ README.md
git -C d:\02_Projects\ATBM-main\ATBM-main commit --only -m "feat(android): add landlord multi-house UI, QR room onboarding flow and updated docs" -- app/src/ README.md
```
