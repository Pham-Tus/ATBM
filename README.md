# 🏠 Smart Nhà Trọ — Hệ Thống Quản Lý Phòng Trọ Đa Dãy (3 Vai Trò An Toàn)

Hệ thống quản lý phòng trọ **Client–Server** tách bạch **3 vai trò (`ADMIN`, `LANDLORD`, `TENANT`)** trên **2 kênh chuyên biệt**:
1. **Website Quản Trị Hệ Thống (`ADMIN` — `https://localhost:8443/admin-web/`)**: Quản lý tài khoản hệ thống (tạo tài khoản Chủ trọ, khóa/mở khóa, đặt lại mật khẩu, xóa tài khoản), theo dõi chỉ số tổng quan toàn hệ thống và tra cứu **Audit Logs** (append-only). `ADMIN` không can thiệp dữ liệu nghiệp vụ nhà trọ và bị chặn đăng nhập trên ứng dụng Android (`403 ADMIN_MUST_USE_WEB`).
2. **Ứng dụng Android cho Chủ trọ (`LANDLORD` — Kotlin)**: Quản lý **nhiều dãy trọ / cơ sở (`boarding_houses`)** độc lập đơn giá Điện – Nước – Dịch vụ, quản lý Phòng trọ (`UNIQUE(house_id, name)`), Khách thuê (che CCCD ở danh sách, giải mã AES-256-GCM có ghi `TENANT_VIEW_PII` khi xem chi tiết), Hóa đơn bậc thang, **phát hành mã QR mời vào phòng có thời hạn (`SHA-256`)** và **duyệt yêu cầu gia nhập 2 bước** (đối chiếu CCCD, nhập ngày vào ở & tiền cọc). Cô lập dữ liệu tuyệt đối chống IDOR giữa các chủ trọ.
3. **Ứng dụng Android cho Khách thuê (`TENANT` — Kotlin)**: Tự đăng ký tài khoản an toàn (luôn gán `TENANT`, `room_id = NULL`, kiểm soát chính sách mật khẩu & chống trùng SĐT chuẩn hóa), **quét mã QR phòng bằng Camera (ZXing) hoặc nhập mã mời dự phòng** để gửi yêu cầu vào phòng kèm CCCD mã hóa, hủy yêu cầu đang chờ duyệt, xem thông tin phòng/dãy trọ/hóa đơn và chế độ ngoại tuyến chỉ đọc qua **SQLCipher**.

---

## 🔑 Tài khoản dùng thử (Seed sẵn trong PostgreSQL)

Khi khởi chạy hệ thống lần đầu, Backend tự khởi tạo dữ liệu mẫu vào PostgreSQL (`DatabaseSeeder`). Ở bản **debug** của Android, màn hình đăng nhập có nút **Điền nhanh** cho Chủ trọ & Khách thuê (tự ẩn hoàn toàn ở bản **release**). **Lần đăng nhập đầu tiên bắt buộc đổi mật khẩu** ($\ge 8$ ký tự, gồm chữ và số, không chứa tên đăng nhập hoặc SĐT).

| Vai trò | Kênh sử dụng | Tên đăng nhập | Mật khẩu mặc định | Mô tả quyền hạn & dữ liệu mẫu |
| :--- | :--- | :--- | :--- | :--- |
| **Quản trị hệ thống (`ADMIN`)** | **Website Admin** (`https://localhost:8443/admin-web/`) | `admin` | `123456` | Quản lý tài khoản 3 vai trò (cấp mới tài khoản `LANDLORD`, khóa/mở, reset mật khẩu) & xem Audit Logs |
| **Chủ trọ mẫu (`LANDLORD`)** | **Android App** | `chutro` | `123456` | Sở hữu **2 dãy trọ** (*Dãy A - Cơ sở Cầu Giấy* & *Dãy B - Cơ sở Đống Đa*, mỗi dãy đều có `Phòng 101` độc lập đơn giá), phát mã QR phòng, duyệt khách & lập hóa đơn |
| **Khách thuê mẫu 1 (`TENANT`)** | **Android App** | `an` | `123456` | Cổng cư dân `/me/portal` liên kết sẵn **Phòng 101 — Dãy A** (xem thông tin phòng, tiền cọc & hóa đơn tháng) |
| **Khách thuê mẫu 2 (`TENANT`)** | **Android App** | `binh` | `123456` | Cổng cư dân `/me/portal` liên kết sẵn **Phòng 102 — Dãy A** (xem hóa đơn chưa thanh toán & gọi SĐT riêng của dãy trọ) |
| **Khách mới chưa có phòng (`TENANT`)** | **Android App** | `khachmoi` | `123456` | Tài khoản `TENANT` chưa gắn phòng (`room_id = NULL`) dùng để demo **Quét QR / Nhập mã mời vào phòng** và chờ Chủ trọ duyệt |

---

## 🚀 Hướng dẫn cài đặt & khởi chạy trên laptop

### Yêu cầu cài đặt ban đầu
1. **Git**: Cài Git (trên Windows nên dùng [Git for Windows](https://git-scm.com/download/win), đã kèm sẵn `OpenSSL`).
2. **Docker Desktop**: Cài [Docker Desktop](https://www.docker.com/products/docker-desktop/) (hỗ trợ `docker compose`; trên Windows cần bật **WSL 2**). Mở Docker Desktop và đợi biểu tượng Docker báo **Engine running** trước khi chạy lệnh.
3. **Android Studio**: Cài [Android Studio](https://developer.android.com/studio) (kèm JDK 17+ và Android SDK). Tạo sẵn một máy ảo trong **Device Manager** (VD: Pixel) hoặc chuẩn bị điện thoại Android bật **USB Debugging** / kết nối cùng mạng Wi-Fi.

### Bước 1: Clone dự án từ GitHub

```bash
git clone https://github.com/Pham-Tus/ATBM.git
cd ATBM
```

### Bước 2: Sinh khóa bí mật `.env` & chứng chỉ TLS cục bộ

> **Quan trọng:** Luôn chạy bước này **trước** khi build/chạy app Android để `app/src/debug/res/raw/qlpt_dev_ca.pem` khớp đúng với chứng chỉ TLS Server vừa tạo trên laptop của bạn.

- **Windows (PowerShell):**
  ```powershell
  powershell -ExecutionPolicy Bypass -File .\scripts\setup-dev-env.ps1
  ```
- **macOS / Linux:**
  ```bash
  chmod +x ./scripts/setup-dev-env.sh
  ./scripts/setup-dev-env.sh
  ```

Script tự động thực hiện 3 việc (idempotent):
1. Sinh tệp `.env` (không commit vào Git) chứa các khóa ngẫu nhiên 256-bit: `QLPT_DB_PASSWORD`, `QLPT_JWT_SECRET_B64`, `QLPT_PII_KEY_B64`, `QLPT_PII_INDEX_KEY_B64`, `QLPT_PAYMENT_WEBHOOK_SECRET`.
2. Sinh Local Dev Root CA và chứng chỉ TLS Server (`certs/server.crt`, `certs/server.key`) kèm SAN cho `localhost`, `127.0.0.1`, `10.0.2.2` và các IP LAN của máy.
3. Chép **riêng chứng chỉ công khai Root CA** sang `app/src/debug/res/raw/qlpt_dev_ca.pem` (chỉ có trong bản `debug`, tuyệt đối không đóng gói vào bản `release`).

### Bước 3: Khởi động Backend + PostgreSQL + Nginx HTTPS (kèm Admin Website)

```bash
docker compose up -d --build
```

*(Lần đầu build sẽ tải Gradle và thư viện Kotlin/Ktor nên có thể mất vài phút.)*

Kiểm tra trạng thái các container và kết nối HTTPS:

- **Windows (PowerShell):**
  ```powershell
  docker compose ps
  curl.exe --ssl-no-revoke --cacert certs\qlpt-dev-ca.crt https://localhost:8443/health
  ```
- **macOS / Linux:**
  ```bash
  docker compose ps
  curl --cacert certs/qlpt-dev-ca.crt https://localhost:8443/health
  ```

Khi cả 3 container (`qlpt-postgres`, `qlpt-backend`, `qlpt-nginx`) đều ở trạng thái `healthy` và `/health` trả về `{"status":"UP"}`:
- **API Backend HTTPS**: `https://localhost:8443/`
- **Website Quản Trị Hệ Thống (`ADMIN`)**: Mở trình duyệt truy cập `https://localhost:8443/admin-web/` và đăng nhập bằng `admin` / `123456` *(trên môi trường dev dùng chứng chỉ tự ký cục bộ, chọn Advanced -> Proceed to localhost nếu trình duyệt chưa cài `certs/qlpt-dev-ca.crt`)*.

### Bước 4: Chạy ứng dụng Android & Demo luồng QR Phòng

#### 1. Trên Android Emulator
1. Mở **Android Studio** -> **File -> Open** và chọn thư mục dự án vừa clone (`ATBM`).
2. Đợi **Gradle Sync** hoàn tất, chọn build variant là `debug` và máy ảo Emulator rồi nhấn **Run** (`Shift + F10`).
3. Ứng dụng mặc định trỏ sẵn tới `https://10.0.2.2:8443/`.
4. **Demo luồng Chủ trọ tạo QR & Khách thuê gia nhập phòng:**
   - Đăng nhập bằng `chutro` / `123456` -> chọn dãy trọ trên thanh lọc -> nhấn nút **Mã QR** trên một phòng trống (VD: `Phòng 103` ở Dãy A hoặc `Phòng 201` ở Dãy B) -> nhấn **Sao chép mã mời** (hoặc giữ màn hình QR để điện thoại khác quét).
   - Đăng xuất và đăng nhập bằng `khachmoi` / `123456` (hoặc nhấn **Đăng ký tài khoản mới**) -> tại màn hình Cổng cư dân chưa có phòng, nhấn **Quét mã QR** (Camera) hoặc **Nhập mã mời** (tiện cho Emulator không có camera thật) -> kiểm tra thông tin phòng/dãy/giá tiền hiển thị từ Server -> nhập số CCCD & quê quán -> **Gửi yêu cầu**.
   - Quay lại tài khoản `chutro` -> bấm biểu tượng **Yêu cầu vào phòng chờ duyệt** -> có thể bấm **Xem CCCD** (ghi Audit Log `JOIN_REQUEST_VIEW_PII`) -> bấm **Duyệt vào phòng**, nhập ngày bắt đầu thuê & tiền cọc -> tài khoản `khachmoi` tự động được gắn vào phòng và hồ sơ cư dân được khởi tạo trong cùng một transaction.

#### 2. Trên điện thoại thật (cùng mạng Wi-Fi / Hotspot)
1. Kiểm tra IP LAN của laptop đang chạy Docker (được in sẵn khi chạy `setup-dev-env`). Nếu laptop vừa đổi sang mạng Wi-Fi mới, cấp lại chứng chỉ Server kèm IP đó và khởi động lại Nginx:
   ```powershell
   powershell -ExecutionPolicy Bypass -File .\scripts\setup-dev-env.ps1 -ExtraIps 192.168.1.50 -ForceCerts
   docker compose restart nginx
   ```
   *(Linux/macOS: `./scripts/setup-dev-env.sh --extra-ip 192.168.1.50 --force-certs` rồi `docker compose restart nginx`.)*
   Sau đó nhấn **Run** cài lại bản `debug` lên điện thoại (vì chứng chỉ Root CA vừa được cập nhật).
2. Mở cổng TCP **8443** trên Firewall cho mạng Private/LAN nếu điện thoại không kết nối được.
3. Trên màn hình Đăng nhập của ứng dụng (bản `debug`), bấm nút **⚙ Cấu hình máy chủ**, nhập `https://<IP-LAN>:8443/` rồi bấm **Lưu**. *(Nút này chỉ cho phép `https://`, từ chối `http://` và tự động ẩn hoàn toàn trong bản `release`.)*

### Bước 5: Tắt server hoặc reset dữ liệu mẫu

- **Tắt tạm (giữ nguyên dữ liệu PostgreSQL):**
  ```bash
  docker compose down
  ```
- **Xóa sạch database và nạp lại dữ liệu mẫu ban đầu (`admin`, `chutro`, `an`, `binh`, `khachmoi`, 2 dãy trọ, 6 phòng, 3 hóa đơn):**
  ```bash
  docker compose down -v
  docker compose up -d --build
  ```

---

## 🛠 Xử lý lỗi thường gặp (Troubleshooting)

- **Đăng nhập `admin` trên App Android báo lỗi:** Theo thiết kế tách kênh đặc quyền, tài khoản `ADMIN` chỉ được phép đăng nhập trên Website Quản Trị (`https://localhost:8443/admin-web/`). Ngược lại, tài khoản `LANDLORD` và `TENANT` bị chặn đăng nhập trên Website Admin (`403 USE_MOBILE_APP`).
- **Docker báo lỗi kết nối daemon / lỗi EOF khi build lần đầu:** Đảm bảo Docker Desktop đã mở và hiển thị **Engine running**; nếu lần build đầu bị ngắt giữa chừng do tải Gradle/thư viện, chạy lại `docker compose up -d --build` là tiếp tục bình thường.
- **`curl.exe` trên Windows báo `schannel: the revocation status is unknown`:** Thêm cờ `--ssl-no-revoke` khi gọi `curl.exe` từ Windows (do chứng chỉ tự ký cục bộ không có máy chủ CRL/OCSP); ứng dụng Android không bị ảnh hưởng bởi lỗi này.
- **App Android báo lỗi chứng chỉ TLS / SSLHandshakeException:** Thường xảy ra khi clone về máy mới hoặc đổi mạng Wi-Fi mà chưa đồng bộ chứng chỉ CA. Chạy lại `setup-dev-env` (thêm `-ForceCerts` / `--force-certs` nếu cần), chạy `docker compose restart nginx`, rồi **Build/Run lại bản `debug`** trong Android Studio để nạp `qlpt_dev_ca.pem` mới.
- **Không đăng ký hoặc không đổi được mật khẩu:** Tên đăng nhập phải theo định dạng `^[a-z0-9_]{4,30}$` (không dùng các từ khóa nhạy cảm như `admin`, `root`, `support`); mật khẩu bắt buộc dài **$\ge 8$ ký tự**, chứa **cả chữ cái và chữ số**, không trùng mật khẩu phổ biến và không chứa tên đăng nhập hay số điện thoại.

---

## 💳 Demo thanh toán tự động qua Webhook HMAC-SHA256

Trạng thái **Đã thanh toán** từ cổng thanh toán (`GATEWAY_WEBHOOK`) chỉ có thể được cập nhật qua `POST /payments/webhook` với chữ ký **HMAC-SHA256**, kiểm tra chống phát lại timestamp ($\le 5$ phút), chống trùng `transactionId` (idempotency) và khớp đúng tổng tiền hóa đơn.

Chạy script mô phỏng cổng thanh toán cho hóa đơn chưa thanh toán (ví dụ hóa đơn `#2` số tiền `2850000`):

```powershell
powershell -ExecutionPolicy Bypass -File .\scripts\simulate-webhook.ps1 -InvoiceId 2 -Amount 2850000
```

Script tự đọc `QLPT_PAYMENT_WEBHOOK_SECRET` từ `.env`, tính chữ ký `HMAC-SHA256(timestamp + "." + rawBody)` và gửi qua HTTPS kèm chứng chỉ Root CA. Mở lại tab **Hóa đơn** trên app Android (tài khoản `chutro`) để thấy trạng thái hóa đơn chuyển sang **Đã thu** và bị khóa không thể sửa/xóa/hủy thu.

---

## ✨ Tính năng & Kiến trúc Bảo mật

### 1. 🔐 Phân quyền 3 Vai trò (RBAC), Tách kênh & Tự đăng ký an toàn
- **Tách kênh theo `X-Client-Platform`**: `ADMIN` bắt buộc dùng `WEB_ADMIN`; `LANDLORD` & `TENANT` bắt buộc dùng `ANDROID`. Tài khoản `LANDLORD` chỉ do `ADMIN` cấp trên Website với `must_change_password = true`.
- **Tự đăng ký Khách thuê (`POST /auth/register`)**: Luôn cố định `role = TENANT` và `room_id = NULL` ở phía Server; kiểm tra allowlist username, chuẩn hóa số điện thoại VN chống trùng lặp, kiểm tra mật khẩu không chứa username/SĐT và giới hạn tần suất theo IP.
- **BCrypt (cost 12)** + dummy hash chống dò tài khoản qua timing attack; **JWT HS256 (15 phút)** + **Refresh Token 256-bit xoay vòng** (DB chỉ lưu `SHA-256`) và thu hồi toàn bộ họ phiên khi phát hiện reuse; khóa tài khoản lũy tiến (`LoginGuard`).
- **Cô lập dữ liệu Đa Chủ trọ & Đa Dãy trọ (Anti-IDOR)**: Mọi truy vấn `/landlord/*` đều kiểm tra `boarding_houses.landlord_id = principal.userId`; cổng cư dân `/me/portal` luôn suy ra phòng, dãy trọ và hóa đơn trực tiếp từ `sub` trong JWT.

### 2. 📲 Mã QR Mời Vào Phòng & Duyệt Gia Nhập 2 Bước
- **Token QR không chứa thông tin nhạy cảm (`qlpt://join?v=1&code=<160-bit Base32>`)**: Database chỉ lưu băm **`SHA-256(code)`** trong bảng `room_invites`, có thời hạn ngắn (15 phút hoặc 24 giờ), giới hạn số lượt dùng (`max_uses`) và tự động thu hồi mã cũ khi làm mới hoặc hủy.
- **Quy trình duyệt 2 bước chống chiếm phòng**: Quét mã QR chỉ tạo `room_join_requests (PENDING)` (rate-limit riêng `qr-join`, mỗi khách tối đa 1 yêu cầu `PENDING`, chặn khách đã có phòng). Số CCCD trong yêu cầu được mã hóa **AES-256-GCM** với AAD riêng (`JOIN_REQUEST_ID_CARD_AAD`), chỉ giải mã khi chủ trọ bấm xem kèm Audit Log `JOIN_REQUEST_VIEW_PII`. Khi chủ trọ duyệt (`SELECT ... FOR UPDATE`), hệ thống chuyển mã hóa sang `TENANT_ID_CARD_AAD`, tạo hồ sơ `tenants`, gán `users.room_id` và cập nhật trạng thái phòng trong 1 transaction.

### 3. 🛡 Bảo mật Website Admin, Mobile Client & Kênh truyền
- **Website Admin chống XSS & Clickjacking**: Phục vụ qua Nginx TLS với `Content-Security-Policy` nghiêm ngặt (`default-src 'self'; script-src 'self'; object-src 'none'; frame-ancestors 'none'`), `X-Frame-Options: DENY`, render toàn bộ dữ liệu bằng `textContent`, giữ `accessToken` trong RAM (closure) và `refreshToken` trong `sessionStorage`.
- **Android Client**: Token lưu trong `SecurePrefs` (Android Keystore AES-256-GCM); màn hình nhạy cảm bật `FLAG_SECURE`; hỗ trợ **chế độ ngoại tuyến chỉ đọc** bằng **SQLCipher** (`qlpt_online_cache.db`, chỉ lưu snapshot đã che CCCD, tự xóa sạch khi đăng xuất hoặc thu hồi phiên).
- **HTTPS bắt buộc**: Nginx chỉ mở **TLS 1.2/1.3** + HSTS; OkHttp dùng `ConnectionSpec.RESTRICTED_TLS` (cấm `CLEARTEXT`, tắt redirect); bản `release` bật **R8 obfuscation** và không đóng gói `qlpt_dev_ca.pem`.

### 4. 🧾 Hóa đơn Đa Dãy chuẩn hóa Server & Nhật ký Kiểm toán
- Mỗi dãy trọ (`boarding_houses`) có cấu hình đơn giá Điện/Nước bậc thang và phí dịch vụ riêng. Client chỉ gửi phòng, kỳ và chỉ số mới; **Backend** tự tra đơn giá của đúng dãy trọ chứa phòng đó để tính tổng tiền:
  $$\text{Tổng cộng} = \text{Tiền phòng} + \text{Tiền điện bậc thang} + \text{Tiền nước bậc thang} + \text{Phí dịch vụ}$$
- Trigger PostgreSQL chặn sửa/xóa hóa đơn đã thanh toán; bảng `audit_logs` chỉ cho phép thêm mới (append-only).

---

## 📂 Cấu trúc dự án

```text
ATBM-main/
├── docker-compose.yml                            # Khởi chạy PostgreSQL 16 + Ktor Backend + Nginx TLS (mount Admin Web)
├── .env.example                                  # Mẫu biến môi trường (tệp .env thật sinh tự động, không commit)
├── scripts/
│   ├── setup-dev-env.ps1 / setup-dev-env.sh      # Sinh .env, Local Dev Root CA, server cert SAN & chép CA cho Android debug
│   └── simulate-webhook.ps1                      # Gửi webhook thanh toán ký HMAC-SHA256 hợp lệ
├── app/                                          # Ứng dụng Android (Kotlin — dành cho LANDLORD & TENANT)
│   └── src/
│       ├── debug/res/                            # network_security_config.xml + raw/qlpt_dev_ca.pem (CHỈ bản debug)
│       └── main/
│           ├── keepRules/rules.keep              # Quy tắc R8 cho Retrofit, Gson, OkHttp, SQLCipher, ZXing (bản release)
│           └── java/com/example/quanlyphongtro/
│               ├── QuanLyPhongTroApp.kt          # Nạp SQLCipher, dọn DB offline cũ, lên lịch backup
│               ├── LoginActivity.kt              # Đăng nhập LANDLORD / TENANT (X-Client-Platform: ANDROID)
│               ├── RegisterActivity.kt           # Tự đăng ký tài khoản TENANT an toàn qua POST /auth/register
│               ├── MainActivity.kt               # Giao diện Chủ trọ: Đa dãy trọ, Phòng + phát QR, Duyệt khách, Hóa đơn
│               ├── TenantPortalActivity.kt       # Cổng cư dân: Quét QR ZXing / nhập mã mời, theo dõi chờ duyệt, xem hóa đơn
│               ├── remote/                       # QlptApi, ApiClient (RESTRICTED_TLS + X-Client-Platform), ServerConfig
│               ├── data/                         # QlptRepository, OfflineCacheStore (SQLCipher), BillingCalculator
│               ├── adapter/                      # RoomAdapter (kèm tên dãy & nút QR), TenantAdapter, InvoiceAdapter
│               ├── model/Models.kt               # BoardingHouse, Room, RoomInviteCreated, JoinRequest, TenantPortalSnapshot...
│               ├── security/                     # KeystoreCipher, SecurePrefs, DatabaseKeyProvider, FieldCrypto
│               ├── backup/DatabaseBackupWorker.kt# Sao lưu định kỳ kho cache SQLCipher (WorkManager)
│               └── util/                         # QrPayloadParser, PasswordPolicy, SessionManager, CurrencyUtils, UiSecurity
├── secure-architecture/
│   ├── admin-web/                                # Website Quản Trị Hệ Thống (ADMIN SPA: index.html, styles.css, app.js)
│   ├── README.md                                 # Tài liệu chi tiết kiến trúc Backend an toàn
│   └── backend/                                  # Backend Ktor + PostgreSQL + Nginx CSP/TLS
└── SECURITY_REVIEW.md                            # Báo cáo rà soát bảo mật
```

---

## 🧪 Kiểm thử & Biên dịch

```powershell
# 1. Chạy bộ kiểm thử bảo mật & tích hợp Backend (Ktor + H2 PostgreSQL-mode)
.\secure-architecture\backend\gradlew.bat -p secure-architecture\backend test

# 2. Chạy unit test Android và biên dịch cả bản Debug + Release (R8)
.\gradlew.bat testDebugUnitTest assembleDebug assembleRelease
```
