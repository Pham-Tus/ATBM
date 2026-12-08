# Mục tiêu B – Kiến trúc client–server an toàn (code mẫu)

Thư mục này là **code mẫu** cho phiên bản online của ứng dụng Quản lý phòng trọ. Nó **không** được biên dịch cùng app Android hiện tại (app hiện tại chạy offline, các bản vá của Mục tiêu A nằm trong `app/`).

Stack chọn để khớp với dự án: **Kotlin** ở cả hai phía. Backend dùng Ktor + PostgreSQL, client dùng OkHttp/Retrofit + Room/SQLCipher.

## Cấu trúc thư mục

```text
secure-architecture/
├── backend/                                   # Kotlin + Ktor + PostgreSQL
│   ├── build.gradle.kts
│   ├── src/main/resources/application.conf    # không chứa secret; chỉ nghe 127.0.0.1
│   ├── src/main/kotlin/vn/qlpt/
│   │   ├── Application.kt                     # plugin bảo mật, rate limit, JWT, chặn dữ liệu nhạy cảm trên URL
│   │   ├── config/AppConfig.kt                # secret đọc từ biến môi trường (fail-fast)
│   │   ├── config/Database.kt                 # HikariCP, transaction, PreparedStatement
│   │   ├── auth/                              # ── AUTHENTICATION ──
│   │   │   ├── JwtService.kt                  # Access token JWT 15 phút
│   │   │   ├── RefreshTokenService.kt         # Refresh token xoay vòng + phát hiện tái sử dụng
│   │   │   ├── LoginGuard.kt                  # khóa tài khoản theo số lần sai (lũy tiến)
│   │   │   └── AuthRoutes.kt                  # /auth/login, /auth/refresh, /auth/logout
│   │   ├── security/
│   │   │   ├── Authz.kt                       # kiểm tra sở hữu/thuê (chống IDOR)
│   │   │   └── FieldEncryptor.kt              # AES-256-GCM cho CCCD, STK + blind index
│   │   ├── invoice/                           # ── API HÓA ĐƠN ──
│   │   │   ├── BillingCalculator.kt           # tính tiền bậc thang (chỉ ở server)
│   │   │   └── InvoiceRoutes.kt               # ghi chỉ số, sửa chỉ số (có lý do), xác nhận thủ công
│   │   ├── payment/PaymentWebhookRoutes.kt    # "Đã thanh toán" chỉ qua webhook HMAC
│   │   ├── storage/SignedUrlRoutes.kt         # ảnh CCCD/công tơ: presigned URL 5 phút
│   │   └── audit/AuditLogger.kt               # audit log append-only
│   ├── db/schema.sql                          # bảng, ràng buộc, trigger bất biến
│   ├── scripts/backup_db.sh                   # sao lưu tự động (cron) + mã hóa GPG + offsite
│   └── deploy/nginx.conf                      # TLS 1.2/1.3, HSTS, chuyển hướng HTTP → HTTPS
└── android-client/                            # ── LƯU TRỮ CỤC BỘ + gọi API ──
    ├── build.gradle.snippet.kts               # dependency + BuildConfig (không chứa secret)
    └── src/main/java/com/example/quanlyphongtro/remote/
        ├── auth/TokenStore.kt                 # token mã hóa bằng Android Keystore
        ├── network/ApiClient.kt               # TLS 1.2/1.3, pinning, header Bearer, tự refresh
        ├── api/Apis.kt                        # Retrofit: dữ liệu nhạy cảm chỉ ở body/header
        ├── local/SecureCacheDatabase.kt       # Room + SQLCipher cho chế độ offline
        └── repository/InvoiceRepository.kt    # upload ảnh bằng presigned URL rồi gửi chỉ số
```

## Giải thích ngắn theo 3 phần

### 1. Authentication
- **Đăng nhập** `POST /auth/login`: username và mật khẩu nằm trong body JSON. Mật khẩu được kiểm tra bằng bcrypt (cost 12). Khi username không tồn tại, server vẫn chạy bcrypt với một hash giả để thời gian phản hồi giống nhau, nên kẻ tấn công không dò được tài khoản nào tồn tại.
- **Chống brute-force**: có hai lớp. Plugin `RateLimit` giới hạn 10 request mỗi phút cho mỗi IP. `LoginGuard` khóa tài khoản 15 phút sau 5 lần sai, các lần khóa sau tăng gấp đôi (tối đa 24 giờ), nên đổi IP cũng không lách được.
- **Token**: access token là JWT HS256 sống 15 phút, chỉ chứa `sub` và `role`. Refresh token là chuỗi ngẫu nhiên 256 bit, DB chỉ lưu SHA-256 của nó. Mỗi lần refresh thì token cũ bị thu hồi. Nếu một token đã thu hồi bị dùng lại, server thu hồi cả "họ" token đó.
- **Client**: `TokenStore` mã hóa token bằng khóa AES-256-GCM nằm trong Android Keystore. `TokenRefreshAuthenticator` tự làm mới token khi server trả 401.
- **Chống IDOR**: `Authz.roomAccess(userId, roomId)` với `userId` lấy từ JWT. Chủ trọ phải sở hữu tòa nhà chứa phòng. Khách thuê phải có hợp đồng `ACTIVE` với phòng đó. Khi không có quyền, API trả 404 để không lộ id nào tồn tại.

### 2. API Hóa đơn
- **Client chỉ gửi** chỉ số mới và object key của ảnh minh chứng (`MeterReadingRequest`). Server tự lấy chỉ số cũ từ kỳ trước, giá phòng và đơn giá bậc thang từ DB, rồi tính tổng bằng `BillingCalculator`. Đơn giá được "chốt" vào hóa đơn lúc lập.
- **Ràng buộc ở DB**: `CHECK (total = room_price + service_fee + electric_cost + water_cost)`, `UNIQUE(room_id, period)`, và trigger chặn sửa/xóa hóa đơn đã thanh toán.
- **Trạng thái "Đã thanh toán"** chỉ được đặt qua `POST /payments/webhook`. Webhook phải có chữ ký HMAC-SHA256 so sánh constant-time, timestamp lệch không quá 5 phút, `transaction_id` không trùng (idempotency) và số tiền khớp tổng của hóa đơn. Client không có API nào đổi trạng thái thanh toán.
- **Xác nhận thủ công** (thu tiền mặt) là ngoại lệ có kiểm soát: chỉ chủ trọ của phòng, bắt buộc ghi lý do, ghi audit log.
- **Audit log** ghi người thực hiện, thời gian, giá trị cũ/mới (JSONB), lý do và IP, trong cùng transaction với thay đổi. Bảng này append-only nhờ trigger và quyền DB.

### 3. Lưu trữ cục bộ
- `SecureCacheDatabase`: Room dùng `SupportOpenHelperFactory` của SQLCipher, nên cả file DB được mã hóa AES-256. Passphrase sinh ngẫu nhiên và được bọc bằng khóa Keystore (`DatabaseKeyProvider`), không hardcode.
- Cache chỉ giữ dữ liệu cần để xem offline (kỳ, tổng tiền, trạng thái), không cache CCCD hay số tài khoản (nguyên tắc tối thiểu hóa dữ liệu).
- Ảnh CCCD và ảnh công tơ không bao giờ có link public. Client xin presigned PUT URL sống 5 phút, server tự sinh object key, bucket private có SSE-KMS. Khi xem ảnh, server kiểm tra quyền rồi mới trả presigned GET URL sống 5 phút.

## Các yêu cầu còn lại
- **Kênh truyền (YC 4)**: Nginx chỉ bật TLS 1.2/1.3, có HSTS, chuyển HTTP sang HTTPS và không ghi query string vào log. Client dùng `ConnectionSpec.RESTRICTED_TLS` không kèm `CLEARTEXT`, có certificate pinning. Backend từ chối request có tham số nhạy cảm trên URL.
- **Secret (YC 5)**: mọi khóa nằm trong biến môi trường hoặc secret manager, ứng dụng không khởi động nếu thiếu. Client chỉ có URL công khai trong `BuildConfig`. Bản release bật R8.
- **Sao lưu (YC 6)**: `scripts/backup_db.sh` chạy hằng ngày bằng cron: `pg_dump`, mã hóa GPG ngay trên luồng dữ liệu, kiểm tra checksum, đẩy lên bucket khác region có Object Lock, xóa bản cũ sau 30 ngày. Nên kết hợp WAL archiving để khôi phục tới một thời điểm bất kỳ, và thử khôi phục hằng tuần.

## Biến môi trường cần có khi chạy backend
`QLPT_DB_URL`, `QLPT_DB_USER`, `QLPT_DB_PASSWORD`, `QLPT_JWT_SECRET_B64` (≥ 32 byte), `QLPT_PII_KEY_B64` (đúng 32 byte), `QLPT_PII_INDEX_KEY_B64`, `QLPT_PAYMENT_WEBHOOK_SECRET`, `QLPT_S3_BUCKET`, `QLPT_S3_REGION`.

Tạo khóa ngẫu nhiên: `openssl rand -base64 32`.
