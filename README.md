# 🏠 Smart Nhà Trọ — Hệ Thống Quản Lý Phòng Trọ (Client–Server An Toàn)

Hệ thống quản lý phòng trọ **Client–Server** gồm ứng dụng **Android (Kotlin)** kết nối trực tiếp qua **HTTPS (TLS 1.2/1.3)** tới **Backend Ktor + PostgreSQL 16** chạy trong **Docker Compose** (đứng sau **Nginx Reverse Proxy**). Hỗ trợ **Chủ trọ (Admin)** và **Khách thuê (User)** quản lý phòng, khách thuê, lập hóa đơn Điện – Nước bậc thang, thanh toán qua Webhook ký số HMAC-SHA256 và xem dữ liệu ngoại tuyến chỉ đọc qua **SQLCipher**.

---

## 🔑 Tài khoản dùng thử (Seed sẵn trong PostgreSQL)

Khi khởi chạy hệ thống lần đầu, Backend tự khởi tạo dữ liệu mẫu vào PostgreSQL (`DatabaseSeeder`). Ở bản **debug**, màn hình đăng nhập có nút **Điền nhanh** chỉ điền tên đăng nhập (tự ẩn hoàn toàn ở bản **release**). **Lần đăng nhập đầu tiên bắt buộc đổi mật khẩu** ($\ge 8$ ký tự, gồm chữ và số).

| Vai trò | Tên đăng nhập | Mật khẩu ban đầu | Mô tả quyền hạn |
| :--- | :--- | :--- | :--- |
| **Quản trị viên (Admin)** | `admin` | Xem bên dưới | Toàn quyền quản lý Phòng, Khách thuê (giải mã CCCD có Audit Log), Hóa đơn, Cấu hình đơn giá & Tài khoản |
| **Khách thuê mẫu 1** | `an` | Xem bên dưới | Cổng cư dân `/me/portal` liên kết sẵn **Phòng 101** (xem thông tin phòng, tiền cọc & hóa đơn tháng) |
| **Khách thuê mẫu 2** | `binh` | Xem bên dưới | Cổng cư dân `/me/portal` liên kết sẵn **Phòng 102** (xem hóa đơn chưa thanh toán & gọi chủ trọ) |

**Mật khẩu ban đầu** dùng chung cho cả 3 tài khoản, lấy từ biến `QLPT_INITIAL_PASSWORD` trong tệp `.env`:

- Tệp `.env` mới do `setup-dev-env` tạo đã có sẵn một giá trị ngẫu nhiên. Xem bằng `Select-String QLPT_INITIAL_PASSWORD .env` (Windows) hoặc `grep QLPT_INITIAL_PASSWORD .env` (macOS / Linux).
- Nếu biến này để trống hoặc không có, máy chủ tự sinh mật khẩu và ghi vào log ở lần khởi tạo đầu tiên. Xem bằng `docker compose logs backend`.

> Biến này **chỉ có tác dụng khi database còn trống**. Database đang có không bị ảnh hưởng: mọi tài khoản giữ nguyên mật khẩu hiện tại (kể cả `123456` nếu tài khoản mẫu cũ chưa đổi).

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
1. Sinh tệp `.env` (không commit vào Git) chứa các khóa ngẫu nhiên 256-bit: `QLPT_DB_PASSWORD`, `QLPT_JWT_SECRET_B64`, `QLPT_PII_KEY_B64`, `QLPT_PII_INDEX_KEY_B64`, `QLPT_PAYMENT_WEBHOOK_SECRET`, cùng mật khẩu ban đầu `QLPT_INITIAL_PASSWORD` của các tài khoản mẫu.
2. Sinh Local Dev Root CA và chứng chỉ TLS Server (`certs/server.crt`, `certs/server.key`) kèm SAN cho `localhost`, `127.0.0.1`, `10.0.2.2` và các IP LAN của máy.
3. Chép **riêng chứng chỉ công khai Root CA** sang `app/src/debug/res/raw/qlpt_dev_ca.pem` (chỉ có trong bản `debug`, tuyệt đối không đóng gói vào bản `release`).

### Bước 3: Khởi động Backend + PostgreSQL + Nginx HTTPS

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

Khi cả 3 container (`qlpt-postgres`, `qlpt-backend`, `qlpt-nginx`) đều ở trạng thái `healthy` và `/health` trả về `{"status":"UP"}`, Backend đã sẵn sàng phục vụ tại cổng **8443 (HTTPS)**.

### Bước 4: Chạy ứng dụng Android

#### 1. Trên Android Emulator
1. Mở **Android Studio** -> **File -> Open** và chọn thư mục dự án vừa clone (`ATBM`).
2. Đợi **Gradle Sync** hoàn tất, chọn build variant là `debug` và máy ảo Emulator rồi nhấn **Run** (`Shift + F10`).
3. Ứng dụng mặc định trỏ sẵn tới `https://10.0.2.2:8443/` (địa chỉ của Android Emulator trỏ về `localhost:8443` trên laptop).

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
- **Xóa sạch database và nạp lại dữ liệu mẫu ban đầu (`admin`, `an`, `binh`, 5 phòng, 3 khách thuê, 3 hóa đơn):**
  ```bash
  docker compose down -v
  docker compose up -d
  ```

---

## 🛠 Xử lý lỗi thường gặp (Troubleshooting)

- **Docker báo lỗi kết nối daemon / lỗi EOF khi build lần đầu:** Đảm bảo Docker Desktop đã mở và hiển thị **Engine running**; nếu lần build đầu bị ngắt giữa chừng do tải Gradle/thư viện, chạy lại `docker compose up -d --build` là tiếp tục bình thường.
- **`curl.exe` trên Windows báo `schannel: the revocation status is unknown`:** Thêm cờ `--ssl-no-revoke` khi gọi `curl.exe` từ Windows (do chứng chỉ tự ký cục bộ không có máy chủ CRL/OCSP); ứng dụng Android không bị ảnh hưởng bởi lỗi này.
- **App Android báo lỗi chứng chỉ TLS / SSLHandshakeException:** Thường xảy ra khi clone về máy mới hoặc đổi mạng Wi-Fi mà chưa đồng bộ chứng chỉ CA. Chạy lại `setup-dev-env` (thêm `-ForceCerts` / `--force-certs` nếu cần), chạy `docker compose restart nginx`, rồi **Build/Run lại bản `debug`** trong Android Studio để nạp `qlpt_dev_ca.pem` mới.
- **Không đổi được mật khẩu ở lần đăng nhập đầu:** Mật khẩu mới bắt buộc dài **$\ge 8$ ký tự**, chứa **cả chữ cái và chữ số**, không trùng mật khẩu hiện tại hoặc các mật khẩu phổ biến (như `matkhau123`, `admin123`), và không quá dài (tối đa 72 byte UTF-8).

---

## 💳 Demo thanh toán tự động qua Webhook HMAC-SHA256

Trạng thái **Đã thanh toán** từ cổng thanh toán (`GATEWAY_WEBHOOK`) chỉ có thể được cập nhật qua `POST /payments/webhook` với chữ ký **HMAC-SHA256**, kiểm tra chống phát lại timestamp ($\le 5$ phút), chống trùng `transactionId` (idempotency) và khớp đúng tổng tiền hóa đơn.

Chạy script mô phỏng cổng thanh toán cho hóa đơn chưa thanh toán (ví dụ hóa đơn `#2` số tiền `2850000`):

```powershell
powershell -ExecutionPolicy Bypass -File .\scripts\simulate-webhook.ps1 -InvoiceId 2 -Amount 2850000
```

Script tự đọc `QLPT_PAYMENT_WEBHOOK_SECRET` từ `.env`, tính chữ ký `HMAC-SHA256(timestamp + "." + rawBody)` và gửi qua HTTPS kèm chứng chỉ Root CA. Mở lại tab **Hóa đơn** trên app Android để thấy trạng thái hóa đơn chuyển sang **Đã thu** và bị khóa không thể sửa/xóa/hủy thu.

---

## ✨ Tính năng & Kiến trúc Bảo mật

### 1. 🔐 Xác thực, Phân quyền & Chống Brute-Force
- **BCrypt (cost 12)** + dummy hash chống dò tên tài khoản qua thời gian phản hồi.
- **JWT HS256 (15 phút)** kết hợp **Refresh Token 256-bit xoay vòng** (DB chỉ lưu SHA-256) và phát hiện tái sử dụng token (tự thu hồi cả họ phiên).
- **Chống brute-force 2 lớp**: giới hạn tần suất theo IP (Ktor RateLimit) + khóa tài khoản lũy tiến (`LoginGuard`) theo `user_id` sau 5 lần sai.
- **Chống IDOR & Leo thang đặc quyền**: tự đăng ký luôn là `USER`; cổng cư dân `GET /me/portal` luôn suy ra phòng và hóa đơn trực tiếp từ `sub` trong JWT đã xác thực.

### 2. 🛡 Bảo mật Dữ liệu & Kênh truyền
- **Mã hóa PII trên Backend**: Số CCCD được mã hóa **AES-256-GCM** kèm AAD và blind index trong PostgreSQL; danh sách `GET /admin/tenants` luôn trả CCCD đã che (`********2345`), chỉ giải mã khi Admin mở chi tiết `GET /admin/tenants/{id}` và ghi Audit Log `TENANT_VIEW_PII`.
- **Android Client**: Token lưu trong `SecurePrefs` (mã hóa AES-256-GCM bằng Android Keystore); màn hình nhạy cảm bật `FLAG_SECURE`; hỗ trợ **chế độ ngoại tuyến chỉ đọc** bằng **SQLCipher** (`qlpt_online_cache.db`, chỉ lưu snapshot đã che CCCD, tự xóa sạch khi đăng xuất hoặc bị thu hồi phiên) và sao lưu định kỳ qua `WorkManager`.
- **HTTPS bắt buộc**: Nginx chỉ mở **TLS 1.2/1.3** + HSTS, ẩn query string khỏi access log; OkHttp dùng `ConnectionSpec.RESTRICTED_TLS` (không cho phép `CLEARTEXT`, tắt redirect); bản `release` bật **R8 obfuscation** và không kèm `qlpt_dev_ca.pem`.

### 3. 🧾 Hóa đơn chuẩn hóa Server & Nhật ký Kiểm toán
- Client chỉ gửi phòng, kỳ và chỉ số mới; **Backend** tự lấy giá phòng, chỉ số kỳ trước và đơn giá bậc thang để tính tổng tiền:
  $$\text{Tổng cộng} = \text{Tiền phòng} + \text{Tiền điện bậc thang} + \text{Tiền nước bậc thang} + \text{Phí dịch vụ}$$
- **Hạn đóng tiền phòng** (ngày 1–31 hàng tháng) lưu theo từng khách thuê. Khi lập hóa đơn, Backend chốt `due_date` là ngày hạn gần nhất tính từ ngày lập (phòng nhiều khách lấy hạn sớm nhất); đổi thỏa thuận sau đó không ảnh hưởng hóa đơn đã lập. Qua hạn mà chưa thu, chủ trọ và khách thuê đều thấy cảnh báo trong app và nhận thông báo trên điện thoại (`OverdueReminderWorker`, khoảng 6 giờ kiểm tra một lần, tối đa một thông báo mỗi ngày).
- **Xuất hóa đơn kèm mã QR**: chủ trọ nhập tài khoản ngân hàng một lần (`PUT /admin/settings/bank-account`), sau đó bấm **Xuất hóa đơn** (`POST /admin/invoices/{id}/issue`). Backend tạo chuỗi **VietQR** có sẵn số tiền và nội dung chuyển khoản, app tự vẽ mã QR trên máy nên số tài khoản không gửi cho dịch vụ bên ngoài. Khách chỉ thấy mã QR của hóa đơn đã xuất; sửa chỉ số thì phải xuất lại. App của khách kiểm tra hóa đơn mới khoảng 15 phút một lần (`InvoiceNoticeWorker`). Chuyển khoản không tự đánh dấu đã thu: chủ trọ vẫn xác nhận thủ công.
- Ràng buộc PostgreSQL `CHECK` + trigger chặn sửa/xóa hóa đơn đã thanh toán; bảng `audit_logs` chỉ cho phép thêm mới (append-only).

### 4. 💬 Chat giữa chủ trọ và khách thuê
- Mỗi khách thuê có một cuộc trò chuyện riêng gắn với hồ sơ khách (`tenant_id`), không gắn với phòng, nên khách mới không đọc được tin của khách cũ. Khách trả phòng rồi thì hai bên không gửi thêm được.
- Khách gọi `/me/chat`, Backend tự suy ra hồ sơ từ `sub` trong JWT; chủ trọ dùng `/admin/tenants/{id}/chat`. Nội dung tin nhắn được mã hóa **AES-256-GCM** kèm AAD theo từng khách.
- App hỏi tin mới 4 giây một lần khi màn hình chat đang mở; chưa có thông báo điện thoại cho tin nhắn.

---

## 📂 Cấu trúc dự án

```text
ATBM-main/
├── docker-compose.yml                            # Khởi chạy PostgreSQL 16 + Ktor Backend + Nginx TLS
├── .env.example                                  # Mẫu biến môi trường (tệp .env thật sinh tự động, không commit)
├── scripts/
│   ├── setup-dev-env.ps1 / setup-dev-env.sh      # Sinh .env, Local Dev Root CA, server cert SAN & chép CA cho Android debug
│   └── simulate-webhook.ps1                      # Gửi webhook thanh toán ký HMAC-SHA256 hợp lệ
├── app/                                          # Ứng dụng Android (Kotlin)
│   └── src/
│       ├── debug/res/                            # network_security_config.xml + raw/qlpt_dev_ca.pem (CHỈ bản debug)
│       └── main/
│           ├── keepRules/rules.keep              # Quy tắc R8 cho Retrofit, Gson, OkHttp, SQLCipher (bản release)
│           └── java/com/example/quanlyphongtro/
│               ├── QuanLyPhongTroApp.kt          # Nạp SQLCipher, dọn DB offline cũ, lên lịch backup
│               ├── LoginActivity.kt              # Đăng nhập online, tự khôi phục phiên, cấu hình Server (debug)
│               ├── RegisterActivity.kt           # Tự đăng ký tài khoản cư dân qua POST /auth/register
│               ├── MainActivity.kt               # Giao diện quản trị Admin (Coroutines + lọc/tìm kiếm tức thì)
│               ├── RoomSheet.kt                  # Mục con của phòng: Hóa đơn, Chat với khách thuê, Thông tin phòng
│               ├── ChatActivity.kt               # Màn hình chat dùng chung cho chủ trọ và khách thuê
│               ├── InvoiceActivity.kt            # Bảng hóa đơn kèm mã QR: xuất cho khách, lưu ảnh, chia sẻ
│               ├── TenantPortalActivity.kt       # Cổng cư dân (/me/portal + xem ngoại tuyến chỉ đọc)
│               ├── remote/
│               │   ├── QlptApi.kt                # Retrofit interface & DTO <-> Domain mappers
│               │   ├── ApiClient.kt              # OkHttp RESTRICTED_TLS, AuthHeaderInterceptor, TokenRefreshAuthenticator
│               │   └── ServerConfig.kt           # Cấu hình URL HTTPS (cứng theo BuildConfig ở release)
│               ├── data/
│               │   ├── QlptRepository.kt         # Trung tâm gọi REST API + fallback SQLCipher cache khi mất mạng
│               │   ├── OfflineCacheStore.kt      # SQLCipher AES-256 chỉ đọc (snapshot đã che CCCD)
│               │   └── BillingCalculator.kt      # Tạm tính trên UI (Server luôn tính và chốt chính thức)
│               ├── adapter/                      # RoomAdapter, TenantAdapter, InvoiceAdapter, UserAdapter
│               ├── model/Models.kt               # UserAccount, Room, Tenant, Invoice, BillingSettings, DashboardStats, AuditLog
│               ├── security/                     # KeystoreCipher, SecurePrefs, DatabaseKeyProvider, FieldCrypto, PasswordHasher
│               ├── backup/DatabaseBackupWorker.kt# Sao lưu định kỳ kho cache SQLCipher (WorkManager)
│               └── util/                         # SessionManager, PasswordPolicy, CurrencyUtils, UiSecurity
├── secure-architecture/
│   ├── README.md                                 # Tài liệu chi tiết kiến trúc Backend an toàn
│   └── backend/                                  # Backend Ktor + PostgreSQL (chạy thực tế trong Docker)
└── SECURITY_REVIEW.md                            # Báo cáo rà soát bảo mật
```

---

## 🧪 Kiểm thử & Biên dịch

```powershell
# 1. Chạy bộ kiểm thử tự động Backend (Ktor + PostgreSQL / H2)
.\secure-architecture\backend\gradlew.bat -p secure-architecture\backend test

# 2. Chạy unit test Android và biên dịch cả bản Debug + Release (R8)
.\gradlew.bat testDebugUnitTest assembleDebug assembleRelease
```
