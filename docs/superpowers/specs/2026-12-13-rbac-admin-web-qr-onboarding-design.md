# Thiết kế Kiến trúc Phân quyền 3 Vai trò, Website Admin, Đa Dãy trọ & QR Onboarding An toàn

- **Ngày:** 2026-12-13
- **Dự án:** Smart Nhà Trọ (`ATBM-main` — Môn An Toàn Bảo Mật Hệ Thống)
- **Trạng thái:** Bản thảo chờ phê duyệt (Design Spec)

---

## 1. Mục đích & Lý do (Intent & Why)

Hệ thống hiện tại mới chia 2 vai trò (`ADMIN` và `USER`), khiến một tài khoản `ADMIN` trên ứng dụng Android vừa nắm quyền vận hành nhà trọ (phòng, khách, hóa đơn) vừa nắm quyền quản trị hệ thống (quản lý toàn bộ tài khoản, nhật ký kiểm toán). Ngoài ra, cấu trúc dữ liệu hiện chỉ hỗ trợ một danh sách phòng phẳng với một bảng đơn giá duy nhất (`settings.id = 1`), và khách thuê tự đăng ký xong phải chờ gắn phòng thủ công qua trang quản trị tài khoản.

Thiết kế này tái cấu trúc hệ thống theo đúng nguyên lý **Phân tách đặc quyền (Separation of Duties)** và **Đặc quyền tối thiểu (Least Privilege)**:
1. **Admin hệ thống (`ADMIN`):** Tách hẳn sang **Website quản trị riêng** để quản lý vòng đời tài khoản (`ADMIN`, `LANDLORD`, `TENANT`), khóa/mở khóa, cấp tài khoản chủ trọ, đặt lại mật khẩu và giám sát `Audit Logs`. Không tham gia vận hành phòng/hóa đơn của chủ trọ.
2. **Chủ trọ (`LANDLORD`):** Sử dụng **Ứng dụng Android** để quản lý **nhiều Dãy trọ / Cơ sở** (mỗi dãy có địa chỉ, đơn giá điện/nước bậc thang và phí dịch vụ riêng), quản lý phòng, khách thuê, lập hóa đơn, sinh **mã QR mời vào phòng** và **duyệt** yêu cầu tham gia phòng của khách.
3. **Khách thuê (`TENANT`):** Tự đăng ký tài khoản an toàn trên **Ứng dụng Android**, quét **mã QR phòng** (hoặc nhập mã mời dự phòng trên máy ảo) để gửi yêu cầu vào phòng kèm thông tin CCCD được mã hóa, và chỉ xem được thông tin phòng/hóa đơn sau khi Chủ trọ duyệt.

---

## 2. Mục tiêu, Phi mục tiêu & Điều cần tránh (Goals, Non-Goals, Anti-Goals)

### Mục tiêu (Goals)
- **RBAC 3 vai trò độc lập (`ADMIN`, `LANDLORD`, `TENANT`)** đối chiếu trực tiếp từ PostgreSQL ở mỗi request (`Authz.kt`).
- **Tách bề mặt đăng nhập:** `ADMIN` chỉ sử dụng Website Admin (`/admin-web/`); `LANDLORD` và `TENANT` chỉ sử dụng App Android.
- **Đa Dãy trọ & Cô lập dữ liệu theo Chủ trọ:** Một `LANDLORD` tạo và quản lý nhiều `boarding_houses` (Dãy trọ); các dãy khác nhau được phép có phòng trùng tên (VD: cả Dãy A và Dãy B đều có *Phòng 101*) và bảng giá điện/nước/dịch vụ riêng. Chủ trọ A tuyệt đối không đọc/ghi được dãy, phòng, khách, hóa đơn hay yêu cầu QR của Chủ trọ B (chống IDOR chéo chủ trọ).
- **QR Onboarding 2 bước an toàn:** Chủ trọ tạo mã QR chứa token ngẫu nhiên 256-bit có thời hạn (DB chỉ lưu băm `SHA-256`), có thể làm mới/thu hồi tức thì; khách quét QR gửi yêu cầu kèm CCCD (mã hóa AES-256-GCM trên server); chủ trọ kiểm tra, nhập tiền cọc + ngày bắt đầu rồi bấm **Duyệt** mới chính thức gắn khách vào phòng.
- **Tăng cường bảo mật tự đăng ký cho Khách thuê:** Kiểm tra định dạng tài khoản chặt chẽ, mật khẩu không chứa tên đăng nhập/SĐT, chuẩn hóa SĐT chống đăng ký trùng (`phone_norm`), giới hạn tần suất theo IP (Rate Limit) và không bao giờ nhận vai trò hay `roomId` từ client.
- **Giữ nguyên các lớp bảo mật cốt lõi hiện có:** TLS 1.2/1.3 qua Nginx `:8443`, BCrypt cost 12 + dummy hash, JWT 15 phút + Refresh Token xoay vòng phát hiện reuse, mã hóa AES-256-GCM cho CCCD kèm Audit Log `*_VIEW_PII`, tính tiền hóa đơn chuẩn hóa trên Server, Webhook thanh toán HMAC-SHA256, trigger bất biến hóa đơn đã thu & `audit_logs` append-only, cache ngoại tuyến SQLCipher trên Android.
- **Bộ kiểm thử tự động đầy đủ:** Cập nhật và mở rộng kiểm thử Backend + Android (bao gồm cả file `AuthAndSecurityTest.kt`).

### Phi mục tiêu (Non-Goals)
- Không tích hợp cổng SMS OTP trả phí bên thứ ba (sử dụng kiểm soát mật khẩu mạnh, chống brute-force/rate-limit, chuẩn hóa SĐT duy nhất và xác thực vật lý 2 bước qua QR + Chủ trọ duyệt để tránh phụ thuộc dịch vụ trả phí ngoài sandbox Docker).
- Không xây dựng cổng thanh toán trực tuyến mới trên Website Admin (giữ nguyên cơ chế `MANUAL_CASH` cho Chủ trọ và `GATEWAY_WEBHOOK` HMAC-SHA256 hiện có).
- Không cho phép một tài khoản `TENANT` thuê đồng thời nhiều phòng cùng lúc (`users.room_id` giữ quan hệ 1 phòng đang ở hiện tại; một phòng vẫn có thể có nhiều người ở ghép).

### Điều cần tránh (Anti-Goals)
- **Không** nhúng `roomId` trần vào mã QR hoặc tự động gắn khách vào phòng ngay khi quét QR mà không qua bước Chủ trọ duyệt.
- **Không** lưu token mời QR dạng bản rõ trong cơ sở dữ liệu hoặc truyền token/CCCD/SĐT trên URL query string.
- **Không** để tài khoản `ADMIN` xem CCCD bản rõ hay sửa/xóa hóa đơn nghiệp vụ của Chủ trọ, và không để `LANDLORD` quản lý/khóa tài khoản hệ thống của người dùng khác.
- **Không** lưu JWT dài hạn không bảo vệ hoặc tắt CSP trên Website Admin.

---

## 3. Ràng buộc Kỹ thuật (Constraints)

- **Tương thích kép PostgreSQL 16 & H2 (`MODE=PostgreSQL`):** Mọi câu lệnh DDL chuẩn trong `schema.sql` phải chạy được trên cả PostgreSQL (production/Docker) và H2 in-memory (bộ test Ktor), phần PL/pgSQL trigger giữ sau marker `-- === POSTGRESQL_TRIGGERS_START ===`.
- **Triển khai gói gọn trong `docker-compose.yml` hiện có:** Không yêu cầu người chạy cài thêm Node.js trên máy host; `docker compose up -d --build` phải dựng đủ PostgreSQL + Ktor Backend + Nginx HTTPS (phục vụ cả REST API lẫn Website Admin trên cổng `8443`).
- **Tương thích Android Emulator & Máy thật (`minSdk = 24`):** Tính năng quét QR của Khách thuê phải hoạt động được cả bằng Camera thật (ZXing) lẫn nhập/dán mã mời dự phòng khi demo trên máy ảo không có camera vật lý.
- **Không làm hỏng quy tắc R8 (`assembleRelease`):** Thư viện mới thêm trên Android (ZXing) và các DTO mới của Gson/Retrofit phải kèm keep rules đầy đủ để build được cả `debug` lẫn `release`.

---

## 4. Các Phương án Kiến trúc đã Cân nhắc (Approaches)

1. **Phương án 1 (Đã chọn): Web Admin SPA nhẹ chạy trực tiếp trên Nginx HTTPS `:8443` + Ktor tách `/admin` & `/landlord` + ZXing QR trên Android**
   - *Mô tả:* Website Admin viết bằng HTML5, CSS hiện đại và Vanilla JS (ES Modules), mount thẳng vào container `nginx` tại đường dẫn `https://localhost:8443/admin-web/` với header `Content-Security-Policy` nghiêm ngặt, gọi trực tiếp REST API cùng origin (`/auth/*`, `/admin/*`). Backend Ktor tách biệt middleware `requireAdmin` và `requireLandlord`. App Android dùng `zxing-android-embedded` + `zxing:core` để vẽ và quét QR.
   - *Đánh đổi:* Phù hợp hoàn hảo cho quy mô 3 màn hình quản trị của Admin (Tổng quan, Tài khoản, Nhật ký kiểm toán), không tốn RAM/thời gian build Node container, ZXing chạy offline 100% trên mọi máy ảo AOSP không cần Google Play Services.
2. **Phương án 2: Tách container React/Vite riêng + Google ML Kit Barcode Scanner**
   - *Đánh đổi:* Dễ mở rộng nếu Web có hàng chục trang phức tạp, nhưng làm nặng pipeline Docker và ML Kit thường lỗi thiếu Play Services trên Android Emulator.
3. **Phương án 3: Server-Side Rendering (Ktor HTML DSL + Cookie Session)**
   - *Đánh đổi:* Phải duy trì song song xác thực Cookie + CSRF bên cạnh hệ thống Bearer JWT + Refresh Token xoay vòng hiện có, làm phình bề mặt tấn công.

**Quyết định:** Chọn **Phương án 1**.

---

## 5. Thiết kế Chi tiết Hệ thống (Decided Design)

### 5.1. Ma trận Phân quyền & Tách kênh Đăng nhập

| Tác nhân | Kênh sử dụng | Quyền hạn được phép | Quyền bị cấm (Trả `404` hoặc `403`) |
| :--- | :--- | :--- | :--- |
| **`ADMIN`** | Website Admin (`/admin-web/`) | Đăng nhập Web; xem thống kê hệ thống (`/admin/dashboard`); xem/tạo/sửa/khóa/mở khóa/xóa/đặt lại mật khẩu tài khoản `ADMIN`, `LANDLORD`, `TENANT` (`/admin/users`); tra cứu `Audit Logs` (`/admin/audit-logs`). | Cấm đăng nhập App Android; không gọi được `/landlord/*` (không tạo phòng, không xem CCCD khách, không lập/thu tiền hóa đơn). |
| **`LANDLORD`** | App Android (`MainActivity`) | Đăng nhập App; tạo/sửa/xóa **Dãy trọ** của mình (kèm địa chỉ, SĐT liên hệ, đơn giá điện/nước bậc thang, phí dịch vụ); CRUD Phòng, Khách thuê (giải mã CCCD phòng mình có ghi Audit Log), Hóa đơn; tạo/thu hồi **QR Invite** cho phòng mình; xem & **Duyệt/Từ chối** yêu cầu vào phòng. | Cấm đăng nhập Web Admin; không gọi được `/admin/*`; không truy cập được Dãy/Phòng/Khách/Hóa đơn của `LANDLORD` khác (trả `404`). |
| **`TENANT`** | App Android (`RegisterActivity`, `TenantPortalActivity`) | Tự đăng ký trên App (`role = TENANT`, `room_id = NULL`); xem trạng thái cổng cư dân (`/me/portal`); quét QR / nhập mã mời để xem trước tên dãy - tên phòng - giá phòng và gửi yêu cầu vào phòng (kèm CCCD + quê quán); hủy yêu cầu đang chờ; khi đã được duyệt vào phòng thì xem thông tin dãy/phòng, hợp đồng/tiền cọc (CCCD che), danh sách hóa đơn của phòng mình và gọi chủ trọ. | Cấm đăng nhập Web Admin; không gọi được `/admin/*` hay `/landlord/*`; không xem được phòng hay hóa đơn của phòng khác. |

**Cơ chế tách kênh đăng nhập (`X-Client-Platform`):** *(Đề xuất kỹ thuật của builder)*
- App Android gửi header `X-Client-Platform: ANDROID` trên `POST /auth/login`: nếu tài khoản xác thực đúng mật khẩu nhưng có `role == "ADMIN"`, Backend từ chối cấp token ngay lập tức với `403 Forbidden` (`error = "ADMIN_MUST_USE_WEB"`, *"Tài khoản Quản trị viên chỉ đăng nhập trên Website Admin"*).
- Website Admin gửi header `X-Client-Platform: WEB_ADMIN` trên `POST /auth/login`: nếu tài khoản không phải `ADMIN`, Backend từ chối cấp token ngay lập tức với `403 Forbidden` (`error = "USE_MOBILE_APP"`, *"Chủ trọ và Khách thuê vui lòng đăng nhập trên Ứng dụng di động"*).
- Nếu header không gửi (trong các bài test tích hợp API chung), `/auth/login` vẫn trả token bình thường và việc phân quyền vẫn được chặn tuyệt đối ở tầng `Authz.requireAdmin` / `Authz.requireLandlord` / `Authz.requireTenant`.

---

### 5.2. Lược đồ Cơ sở dữ liệu & Di trú (`schema.sql` & `DatabaseSeeder.kt`)

1. **Cập nhật bảng `users`:**
   - Mở rộng ràng buộc vai trò: `role TEXT NOT NULL CHECK (role IN ('ADMIN', 'LANDLORD', 'TENANT'))`.
   - Hỗ trợ nâng cấp DB cũ idempotent trong `DatabaseSeeder`: tự động chuyển các bản ghi `'USER'` cũ (nếu có trong volume cũ) sang `'TENANT'` và cập nhật constraint.

2. **Bảng mới `boarding_houses` (Dãy trọ / Cơ sở):**
   ```sql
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
   );
   CREATE INDEX IF NOT EXISTS idx_boarding_houses_landlord ON boarding_houses(landlord_id);
   ```
   - Không cho xóa `boarding_house` nếu bên trong vẫn còn phòng đã phát sinh hóa đơn đã thanh toán; khi xóa dãy trống hoặc chỉ có phòng trống chưa thu tiền thì dọn phòng theo đúng quy tắc bảo toàn lịch sử công nợ.

3. **Cập nhật bảng `rooms` & `tenants`:**
   - `rooms`: thêm `house_id BIGINT NOT NULL REFERENCES boarding_houses(id) ON DELETE RESTRICT`, bỏ `UNIQUE(name)` toàn cục và thay bằng `UNIQUE(house_id, name)`.
   - `tenants`: thêm cột tùy chọn `user_id BIGINT REFERENCES users(id) ON DELETE SET NULL` để liên kết chính xác tài khoản `TENANT` đã được duyệt qua QR (vẫn giữ tương thích khớp theo `(room_id, phone_norm)` cho trường hợp chủ trọ thêm hồ sơ khách trực tiếp).

4. **Bảng mới `room_invites` (Mã QR mời vào phòng):**
   ```sql
   CREATE TABLE IF NOT EXISTS room_invites (
       id          BIGSERIAL PRIMARY KEY,
       room_id     BIGINT NOT NULL REFERENCES rooms(id) ON DELETE CASCADE,
       token_hash  TEXT NOT NULL UNIQUE,
       code_hint   TEXT NOT NULL,
       created_by  BIGINT NOT NULL REFERENCES users(id) ON DELETE CASCADE,
       expires_at  TIMESTAMP WITH TIME ZONE NOT NULL,
       max_uses    INT NOT NULL DEFAULT 1 CHECK (max_uses >= 1),
       used_count  INT NOT NULL DEFAULT 0 CHECK (used_count >= 0),
       revoked_at  TIMESTAMP WITH TIME ZONE,
       created_at  TIMESTAMP WITH TIME ZONE NOT NULL DEFAULT now()
   );
   CREATE INDEX IF NOT EXISTS idx_room_invites_room ON room_invites(room_id);
   ```
   - Token gốc là 24 byte ngẫu nhiên từ `SecureRandom` mã hóa Base64URL không padding (32 ký tự chữ-số an toàn, dễ dán khi nhập tay). Nội dung mã QR: `qlpt://join?v=1&code=<RAW_TOKEN>`.
   - DB **chỉ lưu `SHA-256(RAW_TOKEN)`** vào `token_hash`. Khi chủ trọ bấm **"Tạo mới / Làm mới mã QR"** trên một phòng, mọi mã đang hiệu lực trước đó của phòng đó tự động bị đặt `revoked_at = now()`.
   - Thời hạn mặc định do Chủ trọ chọn khi sinh mã: **15 phút** hoặc **24 giờ** (`ttlMinutes` giới hạn trong `5..1440`), `maxUses` mặc định `1` (hoặc tối đa `4` cho phòng ở ghép).

5. **Bảng mới `room_join_requests` (Yêu cầu xin vào phòng chờ duyệt):**
   ```sql
   CREATE TABLE IF NOT EXISTS room_join_requests (
       id               BIGSERIAL PRIMARY KEY,
       room_id          BIGINT NOT NULL REFERENCES rooms(id) ON DELETE CASCADE,
       invite_id        BIGINT REFERENCES room_invites(id) ON DELETE SET NULL,
       tenant_user_id   BIGINT NOT NULL REFERENCES users(id) ON DELETE CASCADE,
       id_card_enc      TEXT NOT NULL,
       id_card_bidx     TEXT NOT NULL,
       id_card_masked   TEXT NOT NULL,
       hometown         TEXT NOT NULL DEFAULT '',
       note             TEXT NOT NULL DEFAULT '',
       status           TEXT NOT NULL DEFAULT 'PENDING'
                        CHECK (status IN ('PENDING', 'APPROVED', 'REJECTED', 'CANCELLED')),
       rejection_reason TEXT,
       reviewed_by      BIGINT REFERENCES users(id) ON DELETE SET NULL,
       reviewed_at      TIMESTAMP WITH TIME ZONE,
       created_at       TIMESTAMP WITH TIME ZONE NOT NULL DEFAULT now()
   );
   CREATE INDEX IF NOT EXISTS idx_join_req_room_status ON room_join_requests(room_id, status);
   CREATE INDEX IF NOT EXISTS idx_join_req_user_status ON room_join_requests(tenant_user_id, status);
   ```
   - `id_card_enc` dùng `FieldEncryptor.encrypt(cccd, "room_join_requests.id_card")`.

6. **Dữ liệu mẫu (`DatabaseSeeder.kt`):**
   - `admin` (`role = ADMIN`, SĐT `0909000000`, mật khẩu `123456`, `must_change_password = true`) — Quản trị hệ thống trên Website.
   - `chutro` (`role = LANDLORD`, SĐT `0909888999`, mật khẩu `123456`, `must_change_password = true`) — Chủ trọ sở hữu **2 dãy trọ mẫu**:
     - *Dãy A - Cơ sở Cầu Giấy* (Phòng 101, Phòng 102, Phòng 103; điện 3.500đ, nước 15.000đ, dịch vụ 100.000đ).
     - *Dãy B - Cơ sở Đống Đa* (Phòng 101, Phòng 201 — chứng minh 2 dãy cùng có *Phòng 101*; điện 3.800đ, nước 18.000đ, dịch vụ 120.000đ).
   - `an` (`role = TENANT`, gắn Phòng 101 - Dãy A), `binh` (`role = TENANT`, gắn Phòng 102 - Dãy A), và `khachmoi` (`role = TENANT`, `room_id = NULL`, để demo quét QR ngay).

---

### 5.3. Thiết kế API & Luồng Bảo mật Backend (Ktor)

#### A. Nhóm `/auth/*` (Tăng cường bảo mật tự đăng ký)
- `POST /auth/register`:
  - Luôn gán cứng `role = 'TENANT'`, `room_id = NULL`, `is_active = TRUE`, `must_change_password = FALSE`.
  - Kiểm tra `username` khớp `^[a-zA-Z0-9._-]{3,32}$` (chặn ký tự điều khiển / HTML tag trong username & làm sạch `fullName`), không giống SĐT.
  - Mở rộng `PasswordPolicy.validate(password, username, phoneNorm)`: tối thiểu 8 ký tự, có chữ và số, không nằm trong danh sách mật khẩu yếu, và **không chứa `username` hay SĐT của người dùng**.
  - Giới hạn tốc độ đăng ký qua `RateLimitName("auth")` + kiểm tra chống trùng `username` (case-insensitive) và `phone_norm`.

#### B. Nhóm `/admin/*` (Chỉ `ADMIN` — phục vụ Website Admin)
- `GET /admin/dashboard`: Thống kê cấp hệ thống (tổng tài khoản theo từng vai trò `ADMIN` / `LANDLORD` / `TENANT`, số tài khoản đang hoạt động/bị khóa, tổng số dãy trọ, tổng số phòng, tổng số sự kiện audit gần đây).
- `GET /admin/users`, `POST /admin/users`, `PUT /admin/users/{id}`, `POST /admin/users/{id}/reset-password`, `PATCH /admin/users/{id}/active`, `DELETE /admin/users/{id}`:
  - Hỗ trợ đầy đủ 3 vai trò `ADMIN`, `LANDLORD`, `TENANT`.
  - Admin **không** gán `roomId` tùy tiện vượt quyền chủ trọ trên form tạo tài khoản (việc nhận khách vào phòng thuộc quyền Chủ trọ; tuy nhiên Admin có thể gỡ liên kết phòng hoặc khóa tài khoản khi xử lý vi phạm, tự động thu hồi mọi Refresh Token của user đó).
  - Không cho phép xóa tài khoản `LANDLORD` nếu chủ trọ đó đang sở hữu dãy trọ có dữ liệu phòng/hóa đơn (trả `409 Conflict`, hướng dẫn khóa tài khoản `isActive = false` để bảo toàn dấu vết kiểm toán).
- `GET /admin/audit-logs?limit=200&action=...`: Xem nhật ký kiểm toán toàn hệ thống (append-only).

#### C. Nhóm `/landlord/*` (Chỉ `LANDLORD` — phục vụ App Chủ trọ)
Mọi truy vấn đều lọc hoặc đối chiếu `boarding_houses.landlord_id = principal.id`; nếu truy cập ID của chủ trọ khác → trả `404 NotFoundException` (chống dò ID / IDOR).
- **Dãy trọ:**
  - `GET /landlord/houses` — Danh sách dãy trọ của chủ trọ hiện tại (kèm số phòng trống / đang thuê).
  - `POST /landlord/houses` — Tạo dãy trọ mới (tên, địa chỉ, SĐT liên hệ, đơn giá điện/nước/dịch vụ, bậc thang).
  - `PUT /landlord/houses/{id}` — Cập nhật thông tin & đơn giá của dãy trọ.
  - `DELETE /landlord/houses/{id}` — Xóa dãy trọ (chặn `409` nếu dãy đang có phòng có khách hoặc có hóa đơn đã thanh toán).
- **Phòng, Khách thuê, Hóa đơn & Thống kê chủ trọ:**
  - `GET /landlord/dashboard?houseId=...` — Thống kê doanh thu, công nợ, tỷ lệ lấp đầy và **số yêu cầu QR chờ duyệt** của chủ trọ (tất cả dãy hoặc lọc theo 1 dãy).
  - `GET /landlord/rooms?houseId=...`, `POST /landlord/rooms`, `PUT /landlord/rooms/{id}`, `DELETE /landlord/rooms/{id}`, `POST /landlord/rooms/{id}/checkout`.
  - `GET /landlord/tenants?houseId=...`, `GET /landlord/tenants/{id}` (giải mã CCCD + ghi `TENANT_VIEW_PII`), `POST /landlord/tenants`, `PUT /landlord/tenants/{id}`, `DELETE /landlord/tenants/{id}`.
  - `GET /landlord/invoices?houseId=...`, `POST /landlord/invoices/preview`, `POST /landlord/invoices`, `PATCH /landlord/invoices/{id}/readings`, `DELETE /landlord/invoices/{id}`, `POST /landlord/invoices/{id}/manual-payment`, `POST /landlord/invoices/{id}/revert-payment` — `BillingCalculator` luôn lấy đơn giá từ `boarding_house` chứa phòng đó.
- **QR Invite & Duyệt yêu cầu vào phòng:**
  - `POST /landlord/rooms/{id}/invites` (body: `{ "ttlMinutes": 1440, "maxUses": 1 }`) → Thu hồi mã cũ của phòng, sinh token 256-bit mới, lưu `SHA-256`, trả về `{ inviteId, qrPayload, inviteCode, codeHint, expiresAt, maxUses }` (token gốc chỉ trả đúng 1 lần này). Ghi audit `ROOM_INVITE_CREATE`.
  - `DELETE /landlord/rooms/{id}/invites` → Thu hồi ngay mọi mã QR đang hiệu lực của phòng (`ROOM_INVITE_REVOKE`).
  - `GET /landlord/join-requests?houseId=...&status=PENDING` → Danh sách yêu cầu vào phòng gửi tới các dãy của chủ trọ (CCCD luôn ở dạng che `********2345`).
  - `GET /landlord/join-requests/{id}` → Xem chi tiết yêu cầu kèm giải mã CCCD để chủ trọ đối chiếu giấy tờ thật trước khi duyệt (ghi audit `JOIN_REQUEST_VIEW_PII`).
  - `POST /landlord/join-requests/{id}/approve` (body: `{ "startDate": "13/12/2026", "deposit": 2500000 }`) → Trong 1 DB transaction: kiểm tra khách chưa thuộc phòng khác, kiểm tra `invite` (nếu còn tham chiếu) hoặc cho phép duyệt yêu cầu đã tạo hợp lệ trước khi hết hạn, tăng `used_count` trên `room_invites`, tạo bản ghi `tenants` gắn `user_id = tenant_user_id`, cập nhật `users.room_id`, đổi `rooms.status = 1`, cập nhật `status = 'APPROVED'`, tự hủy các yêu cầu `PENDING` khác (nếu có) của user đó, ghi audit `JOIN_REQUEST_APPROVE`.
  - `POST /landlord/join-requests/{id}/reject` (body: `{ "reason": "..." }`) → Đổi `status = 'REJECTED'`, ghi audit `JOIN_REQUEST_REJECT`.

#### D. Nhóm `/me/*` (Cho `TENANT` trên Cổng cư dân)
- `GET /me/portal` → Trả về `{ user, myHouse, myRoom, myTenantProfile (CCCD che), myInvoices, pendingJoinRequest, landlordPhone }`. Tuyệt đối không lộ danh sách phòng trống của toàn bộ các chủ trọ lạ nếu chưa có mã QR.
- `POST /me/join-requests/preview` (RateLimit `"qr-join"` 10 req/phút/IP; body `{ "inviteCode": "..." }`):
  - Chấp nhận cả chuỗi QR đầy đủ `qlpt://join?v=1&code=...` lẫn mã `RAW_TOKEN` rời.
  - Băm `SHA-256`, tra `room_invites` còn hiệu lực (`revoked_at IS NULL`, `expires_at > now()`, `used_count < max_uses`). Nếu sai/hết hạn → trả `400 INVALID_OR_EXPIRED_INVITE` (thông báo thống nhất để chống dò trạng thái mã).
  - Trả thông tin xem trước an toàn: `{ houseName, houseAddress, roomName, roomPrice, roomArea, electricRate, waterRate, serviceFee, landlordName }`.
- `POST /me/join-requests` (RateLimit `"qr-join"`; body `{ "inviteCode": "...", "idCard": "001099...", "hometown": "...", "note": "..." }`):
  - Bắt buộc `principal.role == "TENANT"` và `principal.roomId == null` (nếu đã có phòng → `409 ALREADY_IN_ROOM`).
  - Nếu đang có 1 yêu cầu `PENDING` chưa xử lý → `409 PENDING_REQUEST_EXISTS`.
  - Kiểm tra CCCD đúng 9 hoặc 12 chữ số (`^\d{9}(\d{3})?$`), mã hóa ngay bằng `FieldEncryptor` (AAD `room_join_requests.id_card`), lưu bản ghi `PENDING`, ghi audit `JOIN_REQUEST_CREATE`.
- `DELETE /me/join-requests/{id}` → Cho phép chính `tenant_user_id` hủy yêu cầu `PENDING` của mình (`status = 'CANCELLED'`).

---

### 5.4. Thiết kế Website Admin (`secure-architecture/admin-web/` & Nginx)

- **Triển khai qua Nginx (`deploy/nginx.conf` & `docker-compose.yml`):**
  - Mount thư mục `./secure-architecture/admin-web` vào `/usr/share/nginx/html/admin-web:ro`.
  - Thêm block `location /admin-web/` trong `nginx.conf` phục vụ file tĩnh kèm các security headers:
    - `Content-Security-Policy: default-src 'self'; script-src 'self'; style-src 'self'; img-src 'self' data:; connect-src 'self'; frame-ancestors 'none'; base-uri 'self'`
    - `X-Frame-Options: DENY`
    - `Referrer-Policy: no-referrer`
- **Giao diện & Tính năng SPA (`index.html`, `styles.css`, `app.js`):**
  - **Màn hình Đăng nhập Admin:** Gửi `X-Client-Platform: WEB_ADMIN`. Nếu tài khoản có `mustChangePassword = true` (như `admin/123456` lần đầu), bật hộp thoại bắt buộc đổi mật khẩu ngay trước khi vào Dashboard.
  - **Quản lý Phiên an toàn trên trình duyệt:** Access Token chỉ giữ trong biến đóng gói trên RAM (JS module scope); Refresh Token lưu trong `sessionStorage` (tự xóa khi đóng tab trình duyệt, không lưu `localStorage` vĩnh viễn) và gọi `POST /auth/logout` thu hồi family token khi bấm Đăng xuất. Mọi dữ liệu hiển thị qua `textContent` (tuyệt đối không nối chuỗi `innerHTML` với dữ liệu user để chặn DOM XSS).
  - **3 Phân mục chính:**
    1. **Tổng quan hệ thống:** Các thẻ chỉ số (Tổng người dùng, Số Chủ trọ, Số Khách thuê, Tài khoản đang khóa, Tổng số Dãy trọ & Phòng trên nền tảng).
    2. **Quản lý Tài khoản:** Tìm kiếm theo tên/SĐT, lọc theo vai trò (`Tất cả`, `Chủ trọ`, `Khách thuê`, `Admin`), nút **"+ Tạo tài khoản"** (chọn vai trò `LANDLORD` / `TENANT` / `ADMIN`, tự ép đổi mật khẩu lần đầu), sửa họ tên/SĐT/vai trò, Khóa/Mở khóa tức thì, Đặt lại mật khẩu, Xóa tài khoản.
    3. **Nhật ký Kiểm toán (Audit Logs):** Bảng tra cứu sự kiện bảo mật thời gian thực (lọc theo loại hành động: đăng nhập, tạo/khóa tài khoản, giải mã CCCD `*_VIEW_PII`, tạo/duyệt QR, hóa đơn/webhook).

---

### 5.5. Thiết kế Ứng dụng Android (`app/`)

1. **Mô hình & Tầng mạng (`Models.kt`, `QlptApi.kt`, `QlptRepository.kt`, `OfflineCacheStore.kt`):**
   - Cập nhật `UserAccount` với 3 hằng vai trò `ROLE_ADMIN`, `ROLE_LANDLORD`, `ROLE_TENANT` (`isLandlord`, `isTenant`, `isAdmin`).
   - Bổ sung model `BoardingHouse`, `RoomInvite`, `RoomInvitePreview`, `JoinRequest`.
   - `ApiClient` đính kèm header `X-Client-Platform: ANDROID`.
   - `OfflineCacheStore` lưu snapshot theo ngữ cảnh dãy trọ / cổng cư dân (vẫn chỉ lưu dữ liệu đã che CCCD trong SQLCipher).

2. **Màn hình Đăng nhập & Đăng ký (`LoginActivity.kt`, `RegisterActivity.kt`):**
   - `LoginActivity`:
     - Nếu user là `LANDLORD` → mở `MainActivity`.
     - Nếu user là `TENANT` → mở `TenantPortalActivity`.
     - Nếu user là `ADMIN` (phòng trường hợp cache cũ) → xóa phiên cục bộ và hiển thị thông báo dẫn sang Website Admin (`/admin-web/`).
     - Bản `debug`: nút Điền nhanh cập nhật thành **Chủ trọ (`chutro`)** và **Khách thuê (`an` / `khachmoi`)**.
   - `RegisterActivity`: Kiểm tra ngay trên client đồng bộ với Server (username hợp lệ, mật khẩu mạnh không chứa username/SĐT) và chuyển thẳng sang `TenantPortalActivity` ở trạng thái chờ quét QR.

3. **Giao diện Chủ trọ (`MainActivity.kt`):**
   - **Thanh chọn Dãy trọ** trên đầu màn hình: Spinner/Chip chọn *Tất cả dãy* hoặc từng *Dãy trọ* cụ thể, kèm nút **Quản lý / Thêm Dãy trọ** (nhập tên dãy, địa chỉ, SĐT liên hệ, đơn giá điện/nước/dịch vụ & bậc thang của dãy đó).
   - **Bottom Navigation tinh gọn còn 3 tab nghiệp vụ:** `Phòng`, `Khách thuê`, `Hóa đơn` (loại bỏ hoàn toàn tab Quản trị tài khoản hệ thống).
   - **Nút / Thẻ "Yêu cầu vào phòng chờ duyệt (N)":** Hiển thị nổi bật trên bảng điều khiển chủ trọ; bấm vào mở danh sách yêu cầu `PENDING` → Chủ trọ có thể bấm *Xem CCCD* (có ghi Audit Log), bấm **Duyệt** (nhập Ngày bắt đầu & Tiền cọc) hoặc **Từ chối** (nhập lý do).
   - **Tạo & Chia sẻ Mã QR trên từng Phòng:** Trên thẻ Phòng (hoặc menu thao tác phòng), thêm nút **"Mã QR mời khách"** → chọn thời hạn (15 phút / 24 giờ) → hiển thị Dialog chứa **ảnh Bitmap mã QR** (sinh bằng `ZXing BarcodeEncoder`), thời gian hết hạn, mã chữ dự phòng kèm nút **Sao chép mã** và nút **Làm mới / Thu hồi mã**.

4. **Giao diện Khách thuê (`TenantPortalActivity.kt`):**
   - **Trạng thái 1 — Chưa có phòng & Chưa gửi yêu cầu:** Hiển thị thẻ hướng dẫn rõ ràng cùng 2 nút: **"📷 Quét mã QR phòng"** (mở Camera ZXing `ScanContract`) và **"⌨ Nhập mã mời"** (dùng trên máy ảo hoặc khi chủ trọ gửi mã qua tin nhắn). Sau khi quét/nhập mã → gọi `/me/join-requests/preview` hiển thị tên Dãy, Địa chỉ, Phòng, Giá thuê, Giá điện/nước để khách xác nhận → khách nhập **Số CCCD** & **Quê quán** → bấm **Gửi yêu cầu**.
   - **Trạng thái 2 — Đang chờ Chủ trọ duyệt (`pendingJoinRequest != null`):** Hiển thị thẻ trạng thái *"Đang chờ chủ trọ duyệt vào [Tên dãy] - [Tên phòng]"*, thời gian gửi và nút **"Hủy yêu cầu"**.
   - **Trạng thái 3 — Đã vào phòng (`myRoom != null`):** Hiển thị đầy đủ tên Dãy trọ + Địa chỉ, thông tin Phòng, Tiền cọc, CCCD đã che, danh sách Hóa đơn hàng tháng và nút Gọi chủ trọ (theo `contact_phone` của dãy trọ).

---

### 5.6. Chiến lược Kiểm thử Bảo mật & Nghiệp vụ

1. **Backend Integration & Security Tests (`secure-architecture/backend/src/test/kotlin/vn/qlpt/`):**
   - Cập nhật 4 file test hiện có theo mô hình 3 vai trò + `boarding_houses` và bổ sung bộ test chuyên sâu kiểm tra:
     - Tách kênh đăng nhập `X-Client-Platform` (`ADMIN` bị chặn trên `ANDROID`, `LANDLORD`/`TENANT` bị chặn trên `WEB_ADMIN`).
     - Cô lập đa vai trò: `ADMIN` gọi `/landlord/*` → `404`; `LANDLORD` gọi `/admin/*` → `404`; `TENANT` gọi `/admin/*` hoặc `/landlord/*` → `404`.
     - Chống IDOR chéo Chủ trọ: Chủ trọ B không thể xem/sửa/xóa dãy trọ, phòng, khách thuê, hóa đơn hay duyệt yêu cầu QR thuộc dãy của Chủ trọ A.
     - Trùng tên phòng khác dãy hợp lệ (*Dãy A - Phòng 101* và *Dãy B - Phòng 101*), nhưng trùng tên phòng cùng dãy bị chặn `409`. Hóa đơn tính đúng theo bảng giá riêng của từng dãy.
     - Vòng đời bảo mật QR Invite: DB không chứa token rõ; mã hết hạn / đã thu hồi / vượt `max_uses` bị từ chối; khách đang ở phòng hoặc đang có yêu cầu `PENDING` không thể spam yêu cầu mới; CCCD trong yêu cầu QR được mã hóa AES-256-GCM và khi duyệt chuyển sang bảng `tenants` + ghi `Audit Logs` đầy đủ.
     - Chống đăng ký mật khẩu yếu chứa username/SĐT.
2. **Android Unit Tests & Root Test File (`app/src/test/...` & `AuthAndSecurityTest.kt`):**
   - Kiểm thử `PasswordPolicy` mở rộng, bộ phân tích cú pháp payload QR (`QrPayloadParser`), ánh xạ 3 vai trò `UserAccount`, `BillingCalculator`, và đồng bộ nội dung kiểm thử bảo mật cho `AuthAndSecurityTest.kt` để không còn file rỗng.

---

## 6. Phần Giao cho Người Triển khai (What's Left to the Builder)

- Bố cục CSS chi tiết, bảng màu và icon SVG nội tuyến của Website Admin (miễn rõ ràng, responsive, tuân thủ nghiêm CSP không dùng inline script/style vi phạm).
- Thiết kế XML chi tiết của các Dialog trên Android (Dialog Tạo/Sửa Dãy trọ, Dialog Hiển thị QR Phòng, Dialog Xem & Duyệt Yêu cầu vào phòng, Dialog Xem trước Phòng & Gửi CCCD của Khách).
- Cú pháp di trú SQL `ALTER TABLE` an toàn trong `DatabaseSeeder` để tương thích ngược nếu container PostgreSQL còn lưu volume cũ.
