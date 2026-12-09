# Thiết kế Kiến trúc Client–Server Hoàn chỉnh cho Ứng dụng Smart Nhà Trọ (ATBM)

- **Ngày lập:** 2026-12-09
- **Dự án:** Ứng dụng Quản lý Phòng trọ & Cổng thông tin Cư dân (`com.example.quanlyphongtro`)
- **Phạm vi:** Nâng cấp hệ thống từ ứng dụng Android chạy offline cục bộ sang hệ thống Client–Server trực tuyến hoàn chỉnh chạy trên Docker Desktop (PostgreSQL + Kotlin/Ktor + Nginx HTTPS) và tích hợp trực tiếp vào ứng dụng Android `app/`.

---

## 1. Mục đích & Lý do (Intent & Why)

Hiện tại, ứng dụng Android trong `app/` đang vận hành hoàn toàn offline với `DatabaseHelper` (SQLCipher cục bộ) đóng vai trò "backend giả lập", còn thư mục `secure-architecture/` mới chỉ là các đoạn mã mẫu rời rạc (chưa đủ API nghiệp vụ, chưa có môi trường chạy và chưa nối với app).

Thiết kế này chuyển ứng dụng sang **vận hành online thật**:
1. **Loại bỏ giới hạn của mô hình offline:** Dữ liệu không còn bị cô lập trên từng điện thoại riêng lẻ; Chủ trọ (Admin) và nhiều Khách thuê (User) trên các thiết bị/máy ảo khác nhau đăng nhập và làm việc trên **cùng một cơ sở dữ liệu PostgreSQL tập trung**.
2. **Đạt chuẩn bảo mật Client–Server thực tế (môn ATBM):** Mọi quyết định nhạy cảm (xác thực, phân quyền RBAC, chống IDOR, mã hóa CCCD, tính tiền điện/nước bậc thang, xác nhận thanh toán/webhook, nhật ký kiểm toán bất biến) đều do Backend nắm giữ và thực thi; thiết bị khách không còn tự tính tiền hay tự tra quyền trên DB cục bộ.
3. **Chủ động chạy, kiểm thử và thuyết trình trên máy cá nhân, sẵn sàng đẩy lên Cloud:** Đóng gói toàn bộ hạ tầng Server bằng Docker Compose ngay trên máy tính cá nhân (hỗ trợ cả Android Emulator lẫn điện thoại thật qua Wi-Fi/Hotspot), đồng thời giữ cấu trúc 12-factor (cấu hình qua biến môi trường) để có thể triển khai lên Render/Railway/VPS bất cứ lúc nào.

---

## 2. Mục tiêu, Phi mục tiêu & Điều cần tránh (Goals, Non-Goals & Anti-Goals)

### Mục tiêu (Goals)
- **Hạ tầng Docker chạy ngay bằng 1 lệnh (`docker compose up -d --build`):** Khởi chạy đầy đủ PostgreSQL 16, Backend Kotlin/Ktor và Nginx Reverse Proxy bọc TLS 1.2/1.3 (HTTPS cổng `8443`), tự động khởi tạo schema, trigger bảo mật và nạp dữ liệu mẫu (`admin`, `an`, `binh`, 5 phòng, 3 khách thuê, 3 hóa đơn mẫu).
- **Backend hoàn chỉnh 100% nghiệp vụ của ứng dụng:** Cung cấp đầy đủ REST API cho Đăng nhập (bằng `username` hoặc `phone`), Đăng ký khách thuê, Bắt buộc đổi mật khẩu lần đầu & Đổi mật khẩu, Xoay vòng Refresh Token, Quản lý Phòng (CRUD + Trả phòng), Quản lý Khách thuê (CRUD + mã hóa CCCD), Quản lý Hóa đơn (Xem trước, Lập hóa đơn, Sửa chỉ số kèm lý do, Xác nhận/Hủy thu tiền mặt kèm lý do, Xóa hóa đơn chưa thu, Webhook thanh toán HMAC-SHA256), Quản lý Tài khoản Admin, Cấu hình đơn giá & bậc thang, Thống kê Dashboard và Xem Audit Logs.
- **Ứng dụng Android `app/` chạy online bất đồng bộ mượt mà:** Toàn bộ 4 màn hình (`LoginActivity`, `RegisterActivity`, `MainActivity`, `TenantPortalActivity`) chuyển sang gọi REST API qua Kotlin Coroutines + Retrofit/OkHttp, lưu Access/Refresh Token mã hóa bằng Android Keystore, tự động làm mới token ngầm khi gặp `401 Unauthorized`.
- **Lớp Cache SQLCipher chỉ đọc (Read-only Offline Fallback):** Giữ SQLCipher + Android Keystore trên điện thoại để lưu bản sao tối giản (danh sách phòng, hóa đơn, thống kê cơ bản — không lưu mật khẩu hay CCCD đầy đủ) giúp xem lại dữ liệu gần nhất khi mất mạng.
- **Linh hoạt kết nối khi phát triển & demo:** Ở bản `debug`, màn hình Đăng nhập có hộp thoại **"Cấu hình máy chủ"** để đổi nhanh URL giữa Máy ảo (`https://10.0.2.2:8443/`) và Điện thoại thật cùng Wi-Fi (`https://<IP-LAN>:8443/`).

### Phi mục tiêu (Non-Goals)
- Không triển khai lên VPS/Cloud trả phí hoặc mua tên miền công cộng trong phạm vi đợt này (hệ thống chạy trên Docker cục bộ với chứng chỉ CA nội bộ).
- Không xây dựng giao diện chụp/tải ảnh công tơ hay ảnh CCCD mới trên Android UI (do UI hiện tại của `app/` không có luồng chụp ảnh); tuy nhiên vẫn giữ module API Presigned URL trên Backend ở chế độ tùy chọn khi cấu hình biến môi trường S3/MinIO.
- Không tích hợp tài khoản merchant thật của cổng thanh toán ngân hàng; thay bằng endpoint `/payments/webhook` chuẩn chữ ký HMAC-SHA256 kèm script mô phỏng bắn webhook thanh toán thật vào container để kiểm thử và demo.

### Điều tuyệt đối tránh (Anti-Goals — Làm sai coi như thất bại dù chạy được)
- **Không cho phép HTTP bản rõ (`http://`) từ Android tới hệ thống:** Không được tắt `usesCleartextTraffic="false"` để né cấu hình TLS. Kênh truyền từ Android vào Nginx bắt buộc đi qua HTTPS (TLS 1.2/1.3).
- **Không tin dữ liệu tính toán hay quyền hạn từ Client:** Client không bao giờ được gửi `totalAmount`, `electricRate`, `isPaid`, `actorId` hay `role` để Server ghi nhận trực tiếp; mọi danh tính phải trích xuất từ JWT `sub` và kiểm tra lại trạng thái `is_active` / `role` trong PostgreSQL.
- **Không lưu CCCD bản rõ trên PostgreSQL hoặc trong Cache SQLCipher của điện thoại.**
- **Không chạy gọi mạng đồng bộ trên Main Thread** hoặc dùng `allowMainThreadQueries` gây treo giao diện (ANR).

---

## 3. Ràng buộc kỹ thuật & Bảo mật (Constraints)

1. **Tương thích nền tảng hiện có:**
   - Android: `minSdk = 24`, `targetSdk = 36`, Kotlin + XML Views (`AppCompatActivity`, Material Components), bật R8 obfuscation ở bản `release` (`optimization.enable = true` kèm `rules.keep` cho Retrofit/Gson/SQLCipher).
   - Máy phát triển: Windows có sẵn Docker Desktop và Android SDK. Backend tự biên dịch bên trong multi-stage `Dockerfile` (Gradle + JDK 17) nên không phụ thuộc phiên bản JDK cài rời trên Windows.
2. **Đáp ứng đủ 6 nhóm yêu cầu bảo mật môn ATBM:**
   - **YC 1 (Xác thực & Phân quyền):** Mật khẩu băm `bcrypt` (cost 12) + dummy hash chống dò user; Rate Limit 2 lớp (theo IP trên Ktor + khóa lũy tiến theo tài khoản từ 15 phút đến 24 giờ sau 5 lần sai); JWT HS256 sống 15 phút + Refresh Token ngẫu nhiên 256-bit (DB chỉ lưu SHA-256) xoay vòng và thu hồi cả họ (`family_id`) nếu phát hiện tái sử dụng; chống IDOR trả `404` khi truy cập trái phép.
   - **YC 2 (Bảo vệ PII):** Số CCCD mã hóa cấp trường AES-256-GCM kèm AAD ràng buộc bản ghi + HMAC-SHA256 blind index; số điện thoại có blind index để hỗ trợ đăng nhập bằng SĐT; danh sách khách thuê trả CCCD đã che (`********2345`), chỉ trả bản giải mã khi Admin mở form chi tiết/chỉnh sửa khách thuê; giữ `FLAG_SECURE` trên Android.
   - **YC 3 (Toàn vẹn hóa đơn & Audit Log):** Server tính tiền bậc thang bằng `BillingCalculator`; PostgreSQL có `CHECK` constraint kiểm tra tổng tiền và trigger bảo vệ hóa đơn đã thu + trigger chặn `UPDATE`/`DELETE` trên bảng `audit_logs`.
   - **YC 4 (Kênh truyền):** Nginx chỉ bật TLS 1.2/1.3, HSTS, không log query string; Backend có plugin `RejectSensitiveQueryParams` trả `400` nếu URL chứa tham số nhạy cảm; OkHttp chỉ dùng `ConnectionSpec.RESTRICTED_TLS` (không có `CLEARTEXT`).
   - **YC 5 (Mã nguồn & Secret):** Mọi khóa bí mật (`QLPT_DB_PASSWORD`, `QLPT_JWT_SECRET_B64`, `QLPT_PII_KEY_B64`, `QLPT_PII_INDEX_KEY_B64`, `QLPT_PAYMENT_WEBHOOK_SECRET`) truyền qua biến môi trường (`.env` sinh tự động bởi script khởi tạo, nằm trong `.gitignore`, kèm `.env.example` mẫu); Backend fail-fast nếu thiếu biến bắt buộc.
   - **YC 6 (Sao lưu):** Tắt Android Auto Backup; giữ script sao lưu PostgreSQL mã hóa GPG (`backup_db.sh`) cho phía Server.

---

## 4. Các phương án đã cân nhắc (Approaches)

| Phương án | Mô tả | Đánh đổi | Quyết định |
| :--- | :--- | :--- | :--- |
| **Cách 1: Server làm trung tâm + Client bất đồng bộ kèm Cache SQLCipher chỉ đọc** | Docker (PostgreSQL + Ktor + Nginx HTTPS) xử lý 100% nghiệp vụ. Android gọi Retrofit + Coroutines; SQLCipher dưới máy chỉ giữ cache đọc tạm (không lưu PII nhạy cảm) khi rớt mạng. | Cần chuyển luồng dữ liệu ở 4 Activity sang Coroutines, bù lại kiến trúc chuẩn, mượt và giữ đủ điểm bảo mật cả Server lẫn Client SQLCipher. | **Đã chọn** (theo thống nhất với người dùng). |
| **Cách 2: Thin-Client thuần Online (bỏ hẳn SQLCipher trên Android)** | Xóa toàn bộ SQLCipher/SQLite cục bộ, chỉ gọi Retrofit trực tiếp. | Gọn code Android hơn nhưng mất khả năng xem lại hóa đơn khi mất mạng và bỏ phí lớp mã hóa SQLCipher + Keystore ở phía thiết bị. | Loại. |
| **Cách 3: Offline-First đồng bộ 2 chiều (ghi cục bộ trước, sync ngầm sau)** | Vẫn ghi vào `DatabaseHelper` trên máy rồi đẩy ngầm lên Server bằng `WorkManager`. | Dễ xung đột dữ liệu giữa nhiều máy và vi phạm nguyên tắc bảo mật "Server là nguồn chân lý duy nhất". | Loại. |

---

## 5. Thiết kế chi tiết hệ thống (System Design)

### 5.1. Kiến trúc hạ tầng Docker & TLS nội bộ

**[Đề xuất kỹ thuật / Builder's Call — Tổ chức thư mục]:** Nâng cấp trực tiếp thư mục `secure-architecture/backend/` thành dự án Backend chính thức chạy thật (giữ đường dẫn `secure-architecture/backend/` để tương thích với các báo cáo `.docx` và `SECURITY_REVIEW.md` hiện có, đồng thời đặt `docker-compose.yml`, `.env.example` và script khởi tạo ở thư mục gốc `ATBM-main/`). Xóa thư mục snippet rời `secure-architecture/android-client/` sau khi đã tích hợp hoàn chỉnh code mạng & cache thật vào `app/` (hoặc cập nhật `secure-architecture/README.md` trỏ thẳng sang mã thật trong `app/`).

```text
[Android App (Emulator / Điện thoại thật)]
       │  HTTPS (TLS 1.2 / 1.3) — Cổng 8443
       ▼
┌─────────────────────────────────────────────────────────┐
│ Docker Compose Network (qlpt_internal)                  │
│                                                         │
│  ┌──────────────────────┐                               │
│  │ nginx (TLS Proxy)    │  Cổng ngoài 8443 -> nội bộ    │
│  │ TLS 1.2/1.3 + HSTS   │──────────────┐                │
│  └──────────────────────┘              ▼                │
│                              ┌──────────────────────┐   │
│                              │ backend (Ktor JVM)   │   │
│                              │ Cổng nội bộ 8080     │   │
│                              └─────────┬────────────┘   │
│                                        │ JDBC :5432     │
│                                        ▼                │
│                              ┌──────────────────────┐   │
│                              │ postgres:16-alpine   │   │
│                              │ Volume: pgdata       │   │
│                              └──────────────────────┘   │
└─────────────────────────────────────────────────────────┘
```

**[Đề xuất kỹ thuật / Builder's Call — Chứng chỉ HTTPS cho Docker cục bộ]:**
- Cung cấp script `scripts/setup-dev-env.ps1` (Windows PowerShell) và `scripts/setup-dev-env.sh` thực hiện tự động:
  1. Sinh tệp `.env` chứa các khóa ngẫu nhiên 256-bit an toàn (nếu chưa có).
  2. Sinh một **Local Root CA (`qlpt-dev-ca.crt`)** và chứng chỉ Server (`server.crt` + `server.key`) có Subject Alternative Name (SAN) bao gồm: `localhost`, `127.0.0.1`, `10.0.2.2` (Android Emulator) và địa chỉ IP Wi-Fi LAN hiện tại của máy tính (ví dụ `192.168.1.x`).
  3. Chép chứng chỉ `qlpt_dev_ca.pem` (chỉ phần public certificate của Root CA, tuyệt đối không chứa private key) vào `app/src/debug/res/raw/qlpt_dev_ca.pem`.
- Cấu hình `network_security_config.xml`:
  - Bản `release` (`app/src/main/res/xml/network_security_config.xml`): Giữ nguyên `cleartextTrafficPermitted="false"`, **chỉ tin CA hệ thống (`@system`)**, không tin CA tự ký.
  - Bản `debug` (`app/src/debug/res/xml/network_security_config.xml` hoặc thẻ `<debug-overrides>`): Vẫn ép `cleartextTrafficPermitted="false"` (bắt buộc HTTPS), nhưng tin cậy thêm `@raw/qlpt_dev_ca` để kết nối TLS 1.2/1.3 tới Nginx Docker qua `10.0.2.2` hoặc IP LAN mà không cần tắt kiểm tra SSL trong OkHttp.

---

### 5.2. Thiết kế Cơ sở dữ liệu PostgreSQL (`schema.sql`)

**[Đề xuất kỹ thuật / Builder's Call — Đồng bộ mô hình dữ liệu với `app/`]:** Điều chỉnh `schema.sql` khớp 100% với các thực thể và quy tắc nghiệp vụ đang chạy trên giao diện Android (`ADMIN` / `USER`, kỳ hóa đơn `MM/yyyy`, gán phòng trực tiếp kèm đối chiếu SĐT, hỗ trợ hủy xác nhận tiền mặt có kiểm soát nhưng khóa cứng thanh toán cổng Webhook):

1. **`users`**:
   - `id BIGSERIAL PRIMARY KEY`, `username TEXT UNIQUE NOT NULL`, `password_hash TEXT NOT NULL` (bcrypt cost 12), `full_name TEXT NOT NULL`, `phone TEXT NOT NULL`, `phone_norm TEXT NOT NULL` (chuẩn hóa chữ số để đăng nhập bằng username hoặc SĐT), `role TEXT NOT NULL CHECK (role IN ('ADMIN', 'USER'))`, `room_id BIGINT REFERENCES rooms(id) ON DELETE SET NULL`, `is_active BOOLEAN NOT NULL DEFAULT TRUE`, `must_change_password BOOLEAN NOT NULL DEFAULT FALSE`, `created_at TIMESTAMPTZ NOT NULL DEFAULT now()`.
2. **`login_attempts`**:
   - `attempt_key TEXT PRIMARY KEY` (`user:<id>` hoặc `id:<input>`), `fail_count INT NOT NULL DEFAULT 0`, `lock_count INT NOT NULL DEFAULT 0`, `locked_until TIMESTAMPTZ`.
3. **`refresh_tokens`**:
   - `token_hash TEXT PRIMARY KEY` (SHA-256), `user_id BIGINT NOT NULL REFERENCES users(id) ON DELETE CASCADE`, `family_id UUID NOT NULL`, `expires_at TIMESTAMPTZ NOT NULL`, `revoked_at TIMESTAMPTZ`, `created_at TIMESTAMPTZ NOT NULL DEFAULT now()`.
4. **`rooms`**:
   - `id BIGSERIAL PRIMARY KEY`, `name TEXT NOT NULL UNIQUE`, `price BIGINT NOT NULL CHECK (price > 0)`, `area DOUBLE PRECISION NOT NULL CHECK (area >= 0)`, `status INT NOT NULL DEFAULT 0 CHECK (status IN (0, 1))`, `description TEXT NOT NULL DEFAULT ''`.
5. **`tenants`**:
   - `id BIGSERIAL PRIMARY KEY`, `full_name TEXT NOT NULL`, `phone TEXT NOT NULL`, `id_card_enc TEXT NOT NULL` (AES-256-GCM với AAD `tenants.id_card`), `id_card_bidx TEXT NOT NULL` (HMAC-SHA256 blind index), `id_card_masked TEXT NOT NULL` (ví dụ `********2345`), `hometown TEXT NOT NULL DEFAULT ''`, `room_id BIGINT NOT NULL REFERENCES rooms(id)`, `start_date TEXT NOT NULL`, `deposit BIGINT NOT NULL DEFAULT 0 CHECK (deposit >= 0)`.
6. **`settings`**:
   - Bảng cấu hình đơn dòng (`id INT PRIMARY KEY DEFAULT 1 CHECK (id = 1)`): `electric_rate BIGINT NOT NULL DEFAULT 3500`, `water_rate BIGINT NOT NULL DEFAULT 15000`, `service_fee BIGINT NOT NULL DEFAULT 100000`, `landlord_phone TEXT NOT NULL DEFAULT '0909888999'`, `electric_tiers TEXT NOT NULL DEFAULT ''`, `water_tiers TEXT NOT NULL DEFAULT ''`.
7. **`invoices`**:
   - `id BIGSERIAL PRIMARY KEY`, `room_id BIGINT NOT NULL REFERENCES rooms(id)`, `month_year VARCHAR(7) NOT NULL` (`MM/yyyy`), `room_price BIGINT NOT NULL`, `old_electric INT NOT NULL`, `new_electric INT NOT NULL CHECK (new_electric >= old_electric)`, `electric_rate BIGINT NOT NULL`, `old_water INT NOT NULL`, `new_water INT NOT NULL CHECK (new_water >= old_water)`, `water_rate BIGINT NOT NULL`, `service_fee BIGINT NOT NULL`, `electric_cost BIGINT NOT NULL`, `water_cost BIGINT NOT NULL`, `electric_tiers TEXT NOT NULL DEFAULT ''`, `water_tiers TEXT NOT NULL DEFAULT ''`, `total_amount BIGINT NOT NULL CHECK (total_amount = room_price + service_fee + electric_cost + water_cost)`, `is_paid BOOLEAN NOT NULL DEFAULT FALSE`, `payment_method TEXT CHECK (payment_method IN ('MANUAL_CASH', 'GATEWAY_WEBHOOK'))`, `payment_txn_id TEXT`, `paid_at TIMESTAMPTZ`, `paid_by BIGINT REFERENCES users(id)`, `electric_photo_key TEXT`, `water_photo_key TEXT`, `created_by BIGINT REFERENCES users(id)`, `created_at TIMESTAMPTZ NOT NULL DEFAULT now()`, `updated_at TIMESTAMPTZ`, `UNIQUE (room_id, month_year)`.
   - **Trigger bảo vệ hóa đơn đã thu (`trg_protect_paid_invoice`):**
     - Chặn mọi lệnh `DELETE` nếu `OLD.is_paid = TRUE`.
     - Chặn mọi lệnh `UPDATE` nếu `OLD.payment_method = 'GATEWAY_WEBHOOK'` (thanh toán online là bất biến tuyệt đối).
     - Nếu `OLD.is_paid = TRUE` và `OLD.payment_method = 'MANUAL_CASH'`, chặn sửa mọi cột số tiền/chỉ số/phòng/kỳ; chỉ cho phép chuyển trạng thái về `is_paid = FALSE` (hủy xác nhận tiền mặt khi bấm nhầm, thực hiện qua API Admin có bắt buộc ghi lý do vào `audit_logs`).
8. **`payment_transactions`**:
   - Lưu `transaction_id PRIMARY KEY` để chống xử lý trùng (idempotency) cho `/payments/webhook`.
9. **`audit_logs`**:
   - `id BIGSERIAL PRIMARY KEY`, `actor_id BIGINT`, `actor_username TEXT NOT NULL`, `action TEXT NOT NULL`, `entity TEXT NOT NULL`, `entity_id BIGINT`, `old_value JSONB`, `new_value JSONB`, `reason TEXT`, `ip TEXT`, `created_at TIMESTAMPTZ NOT NULL DEFAULT now()`.
   - Trigger `trg_audit_append_only` chặn tuyệt đối `UPDATE` và `DELETE`.

**Khởi tạo & Seed dữ liệu tự động (`DatabaseSeeder`):**
Khi Backend Ktor khởi động, tự động chạy migration `schema.sql` (nếu bảng chưa tồn tại) và nếu `users` đang rỗng thì nạp sẵn bộ dữ liệu mẫu y hệt `README.md`:
- 5 phòng (`Phòng 101`..`Phòng 202`), 3 khách thuê (CCCD mã hóa AES-256-GCM bằng `QLPT_PII_KEY_B64`), 3 hóa đơn kỳ `11/2026`, cấu hình đơn giá mặc định, và 3 tài khoản (`admin/123456`, `an/123456` gắn Phòng 101, `binh/123456` gắn Phòng 102 — đều đặt `must_change_password = TRUE` và băm `bcrypt` cost 12).

---

### 5.3. Thiết kế REST API & Quy tắc phân quyền trên Backend Ktor

Tất cả API (trừ `/health`, `/auth/login`, `/auth/register`, `/auth/refresh`, `/payments/webhook`) đều yêu cầu header `Authorization: Bearer <JWT>`. Ở mọi request có JWT, Backend kiểm tra lại `users.is_active = TRUE` và vai trò hiện tại trong DB (để việc khóa tài khoản hoặc hạ quyền Admin có hiệu lực **tức thì** ngay cả khi JWT 15 phút chưa hết hạn).

1. **Nhóm Xác thực & Phiên (`/auth`) — Có Rate Limit theo IP + `LoginGuard`:**
   - `POST /auth/login`: Nhận `{ identifier, password, rememberMe }`. Hỗ trợ đăng nhập bằng `username` hoặc `phone`. Trả `{ accessToken, refreshToken, expiresInSeconds, user }`. Nếu `user.mustChangePassword == true`, vẫn cấp phiên nhưng mọi API nghiệp vụ khác sẽ chặn (`403 PASSWORD_CHANGE_REQUIRED`) cho tới khi gọi `/auth/change-password` thành công! *(Chặn lách hộp thoại bắt buộc đổi mật khẩu ở phía API).*
   - `POST /auth/register`: Tự đăng ký tài khoản mới — Server luôn gán cứng `role = "USER"`, `roomId = null`, kiểm tra `PasswordPolicy` (>= 8 ký tự, chữ + số), trả cặp token và thông tin `user`.
   - `POST /auth/refresh`: Xoay vòng Refresh Token; phát hiện reuse thì thu hồi cả `family_id`.
   - `POST /auth/logout`: Thu hồi họ Refresh Token hiện tại.
   - `GET /auth/me`: Trả thông tin `UserAccount` hiện tại (dùng để kiểm tra phiên khi mở lại app).
   - `POST /auth/change-password`: Nhận `{ oldPassword, newPassword }`, kiểm tra mật khẩu cũ (sai tính vào `LoginGuard`), kiểm tra `PasswordPolicy`, cập nhật hash `bcrypt` mới, xóa cờ `must_change_password = false`.

2. **Nhóm Cổng Khách thuê & Chung (Chống IDOR tuyệt đối — suy diễn từ JWT `sub`):**
   - `GET /me/portal`: Trả trọn gói dữ liệu Cổng khách thuê cho user hiện tại gồm `{ user, myRoom, myTenantProfile (đã che CCCD), myInvoices, availableRooms, landlordPhone }` — giúp `TenantPortalActivity` tải nhanh trong 1 request và không nhận bất kỳ `roomId` hay `userId` nào từ tham số client.
   - `GET /rooms/available` & `GET /settings/public` (chỉ trả hotline/đơn giá hiển thị).

3. **Nhóm Quản trị Phòng (`/admin/rooms` — bắt buộc `requireAdmin`):**
   - `GET /admin/rooms`: Danh sách toàn bộ phòng kèm tên khách đang ở.
   - `POST /admin/rooms`, `PUT /admin/rooms/{id}`, `DELETE /admin/rooms/{id}` (chặn xóa nếu phòng đã có hóa đơn đã thanh toán), `POST /admin/rooms/{id}/checkout` (trả phòng: gỡ khách, gỡ `room_id` của user, chuyển phòng về trống).

4. **Nhóm Quản trị Khách thuê (`/admin/tenants` — bắt buộc `requireAdmin`):**
   - `GET /admin/tenants`: Trả danh sách khách thuê với CCCD **đã che** (`********2345`) để hiển thị danh sách an toàn.
   - `GET /admin/tenants/{id}`: Trả chi tiết 1 khách thuê với CCCD đã giải mã (chỉ khi Admin mở hộp thoại Sửa khách thuê) và ghi nhận truy cập.
   - `POST /admin/tenants`, `PUT /admin/tenants/{id}` (nếu đổi phòng thì tự đồng bộ trạng thái phòng cũ/mới và gỡ liên kết phòng cũ của tài khoản user), `DELETE /admin/tenants/{id}`.

5. **Nhóm Quản trị Hóa đơn & Thanh toán (`/admin/invoices` & `/payments/webhook`):**
   - `GET /admin/invoices`: Danh sách toàn bộ hóa đơn.
   - `POST /admin/invoices/preview`: Nhận `{ roomId, newElectric, newWater, initialOldElectric?, initialOldWater? }` -> trả kết quả tạm tính từ `BillingCalculator` và chỉ số cũ trên Server để hiển thị trên hộp thoại lập hóa đơn.
   - `POST /admin/invoices`: Nhận `{ roomId, monthYear, newElectric, newWater, initialOldElectric?, initialOldWater? }` -> Server tự lấy giá phòng, đơn giá từ `settings`, chỉ số kỳ trước, tính tiền và tạo hóa đơn `isPaid = false`.
   - `PATCH /admin/invoices/{id}/readings`: Nhận `{ newElectric, newWater, reason }` (chỉ hóa đơn chưa thu, `reason >= 5` ký tự, tính lại theo đơn giá đã chốt lúc lập, ghi `audit_logs`).
   - `POST /admin/invoices/{id}/manual-payment`: Nhận `{ reason }` -> xác nhận thu tiền mặt, ghi `audit_logs`.
   - `POST /admin/invoices/{id}/revert-manual-payment`: Nhận `{ reason }` -> hủy xác nhận tiền mặt (chặn tuyệt đối nếu `paymentMethod == GATEWAY_WEBHOOK`), ghi `audit_logs`.
   - `DELETE /admin/invoices/{id}`: Nhận `{ reason }` (hoặc header/body lý do) -> chỉ xóa được hóa đơn chưa thanh toán, ghi `audit_logs`.
   - `POST /payments/webhook`: Xác thực chữ ký `HMAC-SHA256` + chống replay 5 phút + chống trùng `transaction_id` + khớp `total_amount` -> tự động chuyển hóa đơn sang `PAID` (`GATEWAY_WEBHOOK`). Cung cấp kèm script `scripts/simulate-webhook.ps1` để bạn dễ dàng bắn thử thanh toán online cho bất kỳ mã hóa đơn nào khi demo.

6. **Nhóm Quản trị Tài khoản, Cấu hình, Thống kê & Audit (`/admin/...` — bắt buộc `requireAdmin`):**
   - `GET /admin/users`, `POST /admin/users` (luôn bật `must_change_password = true`), `PUT /admin/users/{id}` (chặn tự khóa/tự hạ quyền chính mình; thu hồi mọi Refresh Token nếu bị khóa hoặc đổi quyền), `POST /admin/users/{id}/reset-password`, `PATCH /admin/users/{id}/active`, `DELETE /admin/users/{id}`.
   - `GET /admin/settings`, `PUT /admin/settings` (kiểm tra cú pháp bậc thang, ghi `audit_logs`).
   - `GET /admin/dashboard`: Trả `DashboardStats`.
   - `GET /admin/audit-logs`: Trả danh sách nhật ký kiểm toán mới nhất.

---

### 5.4. Thiết kế phía Ứng dụng Android (`app/`)

1. **Quản lý kết nối & Token (`app/src/main/java/com/example/quanlyphongtro/remote/`):**
   - Khai báo `<uses-permission android:name="android.permission.INTERNET" />` trong `AndroidManifest.xml`.
   - `ServerConfig`: Mặc định trỏ tới `BuildConfig.API_BASE_URL` (`https://10.0.2.2:8443/`). Ở bản `debug`, cho phép Admin/Tester chỉnh lại URL HTTPS (ví dụ `https://192.168.1.15:8443/`) ngay từ biểu tượng/nút nhỏ **"Máy chủ"** trên màn hình `LoginActivity` (bắt buộc tiền tố `https://`). Ở bản `release`, khóa cứng URL production và ẩn nút chỉnh URL.
   - `SessionManager` + `SecurePrefs` (Android Keystore AES-256-GCM): Lưu `accessToken`, `refreshToken`, cờ `rememberMe` và thông tin cơ bản không nhạy cảm để hiển thị nhanh header; khi `rememberMe = false` thì xóa phiên khi đăng xuất/khởi động mới theo đúng hành vi hiện tại.
   - `ApiClient` (OkHttp + Retrofit):
     - Ép `ConnectionSpec.RESTRICTED_TLS` (TLS 1.2 / 1.3, không có `CLEARTEXT`), tắt tự động redirect sang host lạ.
     - `AuthHeaderInterceptor`: Tự gắn `Authorization: Bearer <accessToken>`.
     - `TokenRefreshAuthenticator`: Khi gặp `401`, đồng bộ gọi `/auth/refresh` để xoay vòng cặp token mới và tự gửi lại request vừa thất bại; nếu refresh cũng hết hạn/bị thu hồi thì xóa token và phát sự kiện đẩy người dùng về `LoginActivity`.
   - Chuẩn hóa bộ chuyển đổi lỗi API (`ApiResult<T>` / `ApiException`): Dịch các mã lỗi HTTP (`400` thông điệp nghiệp vụ, `401` hết phiên, `403` khóa tài khoản / cần đổi mật khẩu, `409` trùng dữ liệu / hóa đơn đã thu, `429` quá số lần đăng nhập kèm số phút chờ, hoặc mất kết nối mạng) thành thông báo tiếng Việt rõ ràng trên UI.

2. **Lớp Cache SQLCipher chỉ đọc (`OfflineCacheStore`):**
   - Dùng SQLCipher với khóa bọc bởi `DatabaseKeyProvider` (Android Keystore) sẵn có trong dự án (không cần kéo thêm KSP/KAPT annotation processor phức tạp vào Gradle), lưu bảng cache JSON đã mã hóa cho: danh sách phòng, hóa đơn, thống kê Dashboard và dữ liệu cổng khách thuê (trong đó CCCD chỉ có bản đã che `********2345`, không bao giờ lưu mật khẩu hay CCCD bản rõ).
   - Khi gọi API đọc danh sách thành công -> cập nhật lại Cache SQLCipher.
   - Khi mất kết nối tới Server -> hiển thị dữ liệu từ Cache SQLCipher kèm thông báo *"Đang xem dữ liệu ngoại tuyến (chỉ đọc) — Không kết nối được máy chủ"*, đồng thời chặn các thao tác ghi (Thêm/Sửa/Xóa/Thu tiền) với thông báo yêu cầu kết nối mạng.
   - Dọn sạch Cache SQLCipher ngay khi người dùng Đăng xuất để tài khoản sau đăng nhập trên cùng máy không bao giờ nhìn thấy cache của tài khoản trước.

3. **Cập nhật 4 Activity sang Kotlin Coroutines (`lifecycleScope`):**
   - Thêm `androidx.lifecycle:lifecycle-runtime-ktx`, `retrofit2`, `converter-gson` (hoặc `kotlinx-serialization`) và `okhttp3` vào `app/build.gradle.kts`.
   - Giữ nguyên toàn bộ file giao diện XML, màu sắc, bộ lọc tìm kiếm, chip lọc và trải nghiệm sử dụng hiện tại; vô hiệu hóa nút bấm trong lúc đang gửi request để chống bấm đúp tạo trùng bản ghi.

---

## 6. Những phần để Builder chủ động quyết định khi lập kế hoạch & cài đặt

- Chi tiết thư viện JSON phía Android (`Retrofit + Gson` hoặc `kotlinx.serialization`) và quy tắc ProGuard/R8 tương ứng trong `keepRules/rules.keep` sao cho bản `assembleRelease` vẫn build sạch và không bị lỗi phản chiếu (reflection) khi làm rối tên lớp.
- Cấu trúc chia package nội bộ trong `vn.qlpt.*` (Backend) và `com.example.quanlyphongtro.data/remote/*` (Android).
- Câu lệnh chi tiết trong `Dockerfile` multi-stage của Backend Ktor và cấu hình healthcheck giữa `postgres`, `backend`, `nginx` trong `docker-compose.yml`.
- Viết bộ kiểm thử tự động cho Backend (kiểm thử luồng Auth, chống IDOR, tính tiền bậc thang, khóa hóa đơn đã thu, chữ ký Webhook) và kiểm tra build cả `assembleDebug` lẫn `assembleRelease` cho Android.
