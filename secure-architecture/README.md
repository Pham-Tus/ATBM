# Kiến trúc Client–Server An Toàn (`secure-architecture/backend`)

Thư mục `secure-architecture/backend/` là **Backend Ktor + PostgreSQL chạy thực tế** của hệ thống **Smart Nhà Trọ**, được đóng gói trong Docker Compose (`docker-compose.yml` ở thư mục gốc) đứng sau **Nginx TLS 1.2/1.3** và kết nối trực tiếp với ứng dụng Android tại `app/`.

*(Các lớp Android client như `QlptApi`, `ApiClient`, `TokenRefreshAuthenticator`, `ServerConfig`, `QlptRepository`, `OfflineCacheStore`, `SessionManager` đã được tích hợp hoàn chỉnh vào `app/src/main/java/com/example/quanlyphongtro/`, thay thế hoàn toàn thư mục snippet cũ.)*

---

## Cấu trúc Backend

```text
secure-architecture/backend/
├── build.gradle.kts                           # Kotlin + Ktor 3 + PostgreSQL JDBC + HikariCP + BCrypt + JWT + JUnit 5
├── Dockerfile                                 # Multi-stage build (Gradle -> Temurin 17 JRE non-root)
├── db/
│   └── schema.sql                             # Bảng, ràng buộc CHECK/UNIQUE, trigger khóa hóa đơn đã thu & audit append-only
├── deploy/
│   └── nginx.conf                             # TLS 1.2/1.3, HSTS, ẩn query string khỏi access log, proxy -> backend:8080
├── scripts/
│   └── backup_db.sh                           # Sao lưu PostgreSQL hằng ngày (pg_dump + GPG + checksum + xoay vòng)
└── src/
    ├── main/
    │   ├── resources/application.conf         # Không chứa secret; cấu hình port nội bộ 8080
    │   └── kotlin/vn/qlpt/
    │       ├── Application.kt                 # Plugin bảo mật, RateLimit, JWT, chặn dữ liệu nhạy cảm trên URL, /health
    │       ├── config/
    │       │   ├── AppConfig.kt               # Đọc secret từ biến môi trường (fail-fast khi thiếu/yếu)
    │       │   ├── Database.kt                # HikariCP, transaction, PreparedStatement, chạy schema.sql tự động
    │       │   └── DatabaseSeeder.kt          # Khởi tạo dữ liệu mẫu idempotent (admin, an, binh, phòng, hóa đơn)
    │       ├── auth/
    │       │   ├── JwtService.kt              # Access token JWT HS256 (15 phút, chỉ chứa sub + role)
    │       │   ├── RefreshTokenService.kt     # Refresh token 256-bit xoay vòng + phát hiện tái sử dụng
    │       │   ├── LoginGuard.kt              # Khóa tài khoản lũy tiến theo user_id sau 5 lần đăng nhập sai
    │       │   └── AuthRoutes.kt              # /auth/login, /auth/register, /auth/refresh, /auth/logout, /auth/me, /auth/change-password
    │       ├── security/
    │       │   ├── Authz.kt                   # Kiểm tra quyền ADMIN / trạng thái active / mustChangePassword / chống IDOR
    │       │   ├── FieldEncryptor.kt          # AES-256-GCM (kèm AAD) cho CCCD + blind index HMAC + che hiển thị
    │       │   ├── PasswordPolicy.kt          # Chính sách mật khẩu mạnh (>= 8 ký tự, chữ + số)
    │       │   └── UserStore.kt               # Truy vấn tài khoản chuẩn hóa theo username hoặc SĐT
    │       ├── routes/
    │       │   ├── PortalRoutes.kt            # GET /me/portal (chống IDOR), /rooms/available, /settings/public
    │       │   ├── ChatRoutes.kt              # Chat: /me/chat (khách), /admin/tenants/{id}/chat (chủ trọ), nội dung mã hóa
    │       │   ├── AdminRoomRoutes.kt         # CRUD phòng trọ & trả phòng (/admin/rooms)
    │       │   ├── AdminTenantRoutes.kt       # CRUD khách thuê; danh sách luôn che CCCD, xem chi tiết ghi TENANT_VIEW_PII
    │       │   └── AdminSystemRoutes.kt       # Quản trị Users, Settings, DashboardStats, AuditLogs
    │       ├── invoice/
    │       │   ├── BillingCalculator.kt       # Logic tính tiền bậc thang duy nhất ở Server
    │       │   ├── InvoicePayment.kt          # Tài khoản nhận tiền và chuỗi VietQR của hóa đơn
    │       │   └── InvoiceRoutes.kt           # /admin/invoices (preview, lập, xuất cho khách, sửa chỉ số có lý do, xác nhận/hủy thu tiền mặt, xóa)
    │       ├── payment/
    │       │   └── PaymentWebhookRoutes.kt    # POST /payments/webhook (HMAC-SHA256, chống replay 5 phút, idempotency)
    │       ├── storage/
    │       │   └── SignedUrlRoutes.kt         # Presigned URL 5 phút cho ảnh CCCD / công tơ (khi cấu hình S3)
    │       ├── audit/
    │       │   └── AuditLogger.kt             # Ghi nhật ký kiểm toán append-only trong cùng transaction
    │       └── model/
    │           └── ApiDtos.kt                 # Toàn bộ Request / Response DTO (`kotlinx.serialization`)
    └── test/kotlin/vn/qlpt/
        ├── AuthAndSecurityTest.kt             # Kiểm thử auth, brute-force, xoay vòng refresh token, chặn secret trên URL
        ├── ChatTest.kt                        # Kiểm thử chat: tách riêng từng khách, mã hóa, đánh dấu đã đọc
        ├── DomainAndIdorTest.kt               # Kiểm thử CRUD, mã hóa/giải mã CCCD, chống IDOR cổng cư dân
        ├── InvoiceAndWebhookTest.kt           # Kiểm thử tính tiền bậc thang, khóa hóa đơn đã thu, chữ ký HMAC webhook
        ├── InvoiceIssueTest.kt                # Kiểm thử xuất hóa đơn, chuỗi VietQR, khách nào nhận được
        └── SchemaAndSeederTest.kt             # Kiểm thử khởi tạo schema & seeder idempotent
```

---

## Tóm tắt kiểm soát bảo mật theo 6 yêu cầu (ATBM)

1. **Xác thực & Phân quyền (YC 1)**:
   - BCrypt (cost 12) kèm dummy hash chống user enumeration; RateLimit theo IP + `LoginGuard` khóa lũy tiến theo tài khoản (tối đa 24 giờ).
   - JWT HS256 15 phút + Refresh Token xoay vòng (lưu SHA-256 trong DB, phát hiện reuse thu hồi cả family).
   - `GET /me/portal` luôn suy ra phòng và hóa đơn từ `sub` trong JWT; mọi route `/admin/**` kiểm tra lại trạng thái `is_active`, `role = 'ADMIN'`, `must_change_password = FALSE` trực tiếp từ PostgreSQL.
2. **Bảo vệ dữ liệu định danh (YC 2)**:
   - Số CCCD mã hóa **AES-256-GCM** (AAD `tenants.id_card`) + blind index trong PostgreSQL.
   - `GET /admin/tenants` chỉ trả `id_card_masked`; chỉ `GET /admin/tenants/{id}` giải mã và ghi nhật ký `TENANT_VIEW_PII` (không bao giờ ghi CCCD bản rõ vào `audit_logs`).
   - Phía Android chỉ cache bản đã che CCCD trong SQLCipher (`OfflineCacheStore`) và xóa sạch khi đăng xuất.
3. **Toàn vẹn hóa đơn & thanh toán (YC 3)**:
   - Server tự lấy giá phòng, chỉ số cũ và đơn giá bậc thang từ PostgreSQL để tính tổng bằng `BillingCalculator`.
   - Ràng buộc `CHECK` + trigger DB chặn sửa/xóa hóa đơn đã thanh toán; `POST /payments/webhook` xác thực HMAC-SHA256 constant-time, cửa sổ timestamp $\le 5$ phút, `transaction_id` duy nhất và khớp tổng tiền.
   - Thanh toán thủ công tiền mặt (`MANUAL_CASH`) bắt buộc nhập lý do và ghi Audit Log; thanh toán từ cổng (`GATEWAY_WEBHOOK`) tuyệt đối không thể hủy.
4. **Kênh truyền an toàn (YC 4)**:
   - Nginx (`deploy/nginx.conf`) chỉ bật TLS 1.2/1.3, HSTS, không ghi query string vào log; Backend từ chối tham số nhạy cảm trên URL (`SENSITIVE_DATA_IN_URL`).
   - Android client dùng `ConnectionSpec.RESTRICTED_TLS` và `ServerConfig.normalizeHttpsUrl` từ chối mọi URL `http://`.
5. **Quản lý Secret & Build Release (YC 5)**:
   - Toàn bộ khóa đọc từ biến môi trường (`.env` sinh bởi `scripts/setup-dev-env.ps1`, không commit), ứng dụng fail-fast nếu thiếu.
   - Bản Android `release` bật R8 (`keepRules/rules.keep`) và không nhúng chứng chỉ Dev CA.
6. **Sao lưu (YC 6)**:
   - Phía Server: `scripts/backup_db.sh` (`pg_dump` + mã hóa GPG + checksum + xoay vòng).
   - Phía Android: `DatabaseBackupWorker` sao lưu định kỳ kho cache mã hóa SQLCipher (`sqlcipher_export`).

---

## Khởi chạy & Kiểm thử

```powershell
# Từ thư mục gốc dự án:
powershell -ExecutionPolicy Bypass -File .\scripts\setup-dev-env.ps1
docker compose up -d --build

# Chạy toàn bộ kiểm thử tự động Backend:
.\secure-architecture\backend\gradlew.bat -p secure-architecture\backend test --rerun-tasks
```

## Biến môi trường bắt buộc của Backend
`QLPT_DB_URL`, `QLPT_DB_USER`, `QLPT_DB_PASSWORD`, `QLPT_JWT_SECRET_B64` ($\ge 32$ byte), `QLPT_PII_KEY_B64` (đúng 32 byte), `QLPT_PII_INDEX_KEY_B64` ($\ge 32$ byte), `QLPT_PAYMENT_WEBHOOK_SECRET`. Tùy chọn cho S3: `QLPT_S3_BUCKET`, `QLPT_S3_REGION`.
