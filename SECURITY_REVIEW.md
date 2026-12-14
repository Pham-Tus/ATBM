# Báo cáo rà soát bảo mật – Ứng dụng Quản lý phòng trọ (môn ATBM)

Vai trò: Mobile AppSec Engineer · Ngày rà soát: 08/12/2026
Phạm vi: toàn bộ mã nguồn Android trong `app/` (Kotlin, SQLite cục bộ, không có backend).

> **Lưu ý về kiến trúc.** Bản gốc là ứng dụng **offline**: mọi dữ liệu nằm trong SQLite trên máy, `DatabaseHelper` đóng vai "backend". Vì vậy:
> - **Mục tiêu A** vá trực tiếp trong `app/`: tầng dữ liệu (`DatabaseHelper`) được nâng thành "backend cục bộ" có kiểm tra quyền, tính tiền, audit log.
> - Các yêu cầu chỉ có nghĩa khi có server (JWT thật, webhook cổng thanh toán, Signed URL, TLS, sao lưu server) được hiện thực ở **Mục tiêu B** trong `secure-architecture/`.

---

## 1. Tổng hợp lỗ hổng tìm thấy

| # | Mức độ | YC | Vị trí (bản gốc) | Lỗ hổng | Trạng thái |
|---|---|---|---|---|---|
| 1 | **Nghiêm trọng** | 1 | `RegisterActivity.kt`, `activity_register.xml` | Ai cũng tự đăng ký được tài khoản **ADMIN** (radio "Quản lý / Admin") → leo thang đặc quyền, xem/sửa toàn bộ dữ liệu. | Đã vá |
| 2 | **Nghiêm trọng** | 1 | `SessionManager.kt` | Phiên lưu `user_id`, `role`, SĐT dạng rõ trong `SharedPreferences` thường. Sửa file XML (máy root / `adb backup`) đổi `user_id` → đăng nhập thành người khác. Không có hạn phiên. | Đã vá |
| 3 | **Nghiêm trọng** | 2 | `DatabaseHelper.kt` | DB SQLite **không mã hóa**: CCCD, SĐT, tiền cọc, hóa đơn đọc được bằng bất kỳ trình xem SQLite nào. | Đã vá (SQLCipher) |
| 4 | **Cao** | 2 | `DatabaseHelper.kt` (`id_card`) | Số CCCD lưu bản rõ, hiển thị đầy đủ trên danh sách. | Đã vá (AES-256-GCM + che số) |
| 5 | **Cao** | 1 | `DatabaseHelper.registerUser()` + `insertTenant()` | Tự gắn phòng theo số điện thoại: kẻ gian đăng ký bằng SĐT của khách thật → xem phòng, tiền cọc, hóa đơn của họ (**IDOR**). `getTenantProfileForUser()` khớp theo `roomId` đơn thuần → lộ hồ sơ người ở cùng phòng. | Đã vá |
| 6 | **Cao** | 1 | `SecurityUtils.kt` | Mật khẩu băm **SHA-256 một vòng, không salt** → tra rainbow table ra ngay. | Đã vá (PBKDF2 100k vòng + salt) |
| 7 | **Cao** | 1 | `DatabaseHelper.authenticate()` | **Không giới hạn số lần đăng nhập sai** → brute-force mật khẩu 6 ký tự. | Đã vá (5 lần → khóa 15 phút) |
| 8 | **Cao** | 1, 5 | `DatabaseHelper.seedDefaultUsersIfEmpty()`, `LoginActivity`, `README.md` | Tài khoản mặc định `admin/123456` công khai + nút "Điền nhanh" có trong cả bản release. Admin tạo/đặt lại mật khẩu được điền sẵn "123456". | Đã vá |
| 9 | **Cao** | 3 | `MainActivity.showInvoiceDialog()` | Tổng tiền tính ở **UI** rồi ghi thẳng vào DB; đơn giá, giá phòng, chỉ số cũ đều sửa tay được → lập hóa đơn sai số tiền. | Đã vá |
| 10 | **Cao** | 3 | `MainActivity` (`onTogglePaid`), `DatabaseHelper.toggleInvoicePaid()`, checkbox "Đã thanh toán" | Trạng thái thanh toán **bật/tắt tự do**, không lý do, không vết. Hóa đơn đã thu vẫn sửa/xóa được. | Đã vá |
| 11 | **Cao** | 3 | toàn bộ | **Không có Audit Log** cho sửa hóa đơn / xác nhận thanh toán. | Đã vá |
| 12 | Trung bình | 1 | `DatabaseHelper` (mọi hàm ghi) | Không kiểm tra quyền ở tầng dữ liệu; chỉ kiểm tra `isAdmin` một lần trong `MainActivity.onCreate`. Admin bị hạ quyền/khóa vẫn thao tác tiếp được đến khi thoát app. | Đã vá |
| 13 | Trung bình | 3 | `SessionManager` (đơn giá) | Đơn giá điện/nước lưu ở SharedPreferences bản rõ, sửa được ngoài app. | Đã vá (chuyển vào DB mã hóa) |
| 14 | Trung bình | 6, 2 | `AndroidManifest.xml` | `allowBackup="true"`, rule backup để trống → DB và prefs bản rõ bị đưa vào Google Drive / `adb backup`. Không có cơ chế sao lưu chủ động. | Đã vá |
| 15 | Trung bình | 5 | `app/build.gradle.kts` | Bản release **tắt R8** (`optimization.enable = false`) → APK dịch ngược ra nguyên mã. | Đã vá |
| 16 | Trung bình | 4 | `AndroidManifest.xml` | Chưa khai báo chính sách chặn HTTP (cleartext). Hiện chưa gọi mạng, nhưng khi thêm API sẽ không có lớp chặn. | Đã vá |
| 17 | Thấp | 2 | `MainActivity`, `TenantPortalActivity` | Màn hình có CCCD/SĐT chụp được, hiện ở màn đa nhiệm. | Đã vá (`FLAG_SECURE`) |
| 18 | Thấp | 1 | `RegisterActivity`, đổi mật khẩu | Chính sách mật khẩu yếu (≥ 6 ký tự). | Đã vá (≥ 8, có chữ + số) |

Không phát hiện: SQL Injection (bản gốc đã dùng tham số `?`), secret/API key hardcode (app chưa kết nối dịch vụ ngoài), Activity export sai (chỉ `LoginActivity` exported, đúng).

---

## 2. Chi tiết vá lỗi theo từng yêu cầu

### YC 1 – Xác thực & Phân quyền

**Trước (SessionManager.kt):**
```kotlin
prefs.edit().apply {
    putLong(KEY_USER_ID, userId)      // sửa giá trị này = trở thành người khác
    putString(KEY_ROLE, role)         // sửa thành "ADMIN"
```
**Sau:** `util/SessionManager.kt` + `security/SecurePrefs.kt` + `DatabaseHelper` (bảng `sessions`)
```kotlin
// Chỉ lưu 2 token ngẫu nhiên 256 bit, mã hóa AES-256-GCM bằng khóa Android Keystore
fun saveTokens(tokens: SessionTokens, remember: Boolean) {
    store.putString(KEY_ACCESS, tokens.accessToken)
    store.putString(KEY_REFRESH, tokens.refreshToken)
}
// user_id/role KHÔNG lưu ở client – luôn tra lại từ DB qua hash của token
fun currentUser(db: DatabaseHelper): UserAccount? {
    val resolution = db.resolveSession(access, refresh) ?: run { clearLocal(); return null }
    resolution.rotatedTokens?.let { saveTokens(it, isRememberMe()) }   // refresh token xoay vòng
    return resolution.user
}
```
- Access token 15 phút, refresh token 7 ngày (có "Ghi nhớ") hoặc 12 giờ. DB chỉ lưu SHA-256 của token.
- Refresh token xoay vòng mỗi lần dùng; token cũ bị dùng lại → thu hồi toàn bộ phiên + audit `REFRESH_TOKEN_REUSE`.
- Khóa/hạ quyền/đặt lại mật khẩu tài khoản → thu hồi mọi phiên của tài khoản đó.
- `SecurePrefs` tự hiện thực cơ chế của EncryptedSharedPreferences (thư viện `androidx.security:security-crypto` đã bị Google deprecate): giá trị mã hóa bằng khóa Keystore, tên khóa được băm.

**Chống IDOR (cổng khách thuê):**
```kotlin
// Trước: client tự đưa roomId vào truy vấn
val invoices = dbHelper.getInvoicesForRoom(myRoom.id)
// Sau: tầng dữ liệu suy ra phòng từ user_id của phiên đã xác thực
fun getMyInvoices(userId: Long): List<Invoice> {
    val user = requireActiveUser(db, userId)
    val roomId = user.roomId ?: return emptyList()
    return queryInvoices(db, "WHERE i.room_id = ?", roomId.toString())
}
```
- Bỏ tự gắn phòng theo SĐT khi đăng ký và khi thêm khách thuê; Admin gắn phòng trong tab Quản trị sau khi xác minh.
- Hồ sơ khách thuê phải khớp **cả** phòng được gán **và** SĐT của tài khoản.
- Mọi hàm ghi/đọc dữ liệu quản trị nhận `actorId` và gọi `requireAdmin()` (tra quyền từ DB). `MainActivity.onResume()` kiểm tra lại phiên mỗi lần quay lại màn hình.
- Tự đăng ký luôn là `USER`; ẩn lựa chọn vai trò. Admin không tự hạ quyền / tự khóa / tự xóa được.

**Rate limiting:** `DatabaseHelper.authenticate()`
```kotlin
val attemptKey = found?.let { "user:${it.id}" } ?: "id:${input.lowercase()}"   // đếm theo tài khoản
if (lockedUntil > now) return AuthResult.RateLimited(...)                       // 5 lần sai → khóa 15 phút
val passwordOk = if (found != null) PasswordHasher.verify(...) else { PasswordHasher.verify(pw, dummyHash); false }
```
Đếm theo tài khoản nên đổi giữa username và SĐT không lách được; chạy PBKDF2 với hash giả khi username không tồn tại để không dò được tài khoản qua thời gian phản hồi. Đổi mật khẩu sai cũng tính vào bộ đếm.

**Mật khẩu:** `security/PasswordHasher.kt` – PBKDF2-HMAC-SHA256, salt 16 byte, 100.000 vòng, so sánh constant-time. Hash SHA-256 cũ vẫn đăng nhập được và **tự nâng cấp** lên PBKDF2 ngay lần đăng nhập đúng đầu tiên. Tài khoản mẫu và tài khoản do Admin tạo/đặt lại bị **buộc đổi mật khẩu** ở lần đăng nhập kế tiếp.

### YC 2 – Bảo vệ PII
- **SQLCipher** (`net.zetetic:sqlcipher-android`): toàn bộ file DB mã hóa AES-256. Passphrase 256 bit sinh ngẫu nhiên, bọc bằng khóa Keystore (`security/DatabaseKeyProvider.kt`). DB cũ bản rõ được chuyển đổi một lần bằng `ATTACH ... KEY` + `sqlcipher_export()` rồi **xóa file bản rõ** (`QuanLyPhongTroApp`).
- **Mã hóa cấp trường** CCCD: `security/FieldCrypto.kt` (AES-256-GCM, khóa Keystore, tiền tố `enc:v1:` để xoay khóa). Dữ liệu cũ được mã hóa khi nâng cấp DB lên v3. Danh sách chỉ hiển thị `********2345`.
- Ứng dụng hiện **không có trường số tài khoản ngân hàng** và **không lưu ảnh**. Phần mã hóa STK ngân hàng và ảnh CCCD/công tơ qua Signed URL được hiện thực trong `secure-architecture/backend` (`FieldEncryptor`, `SignedUrlRoutes`).
- `FLAG_SECURE` cho màn Admin và Cổng khách thuê.

### YC 3 – Toàn vẹn hóa đơn & thanh toán
**Trước:** UI tính `total` rồi gọi `insertInvoice(Invoice(..., totalAmount = total, isPaid = cbPaid.isChecked))`.
**Sau:**
```kotlin
// UI chỉ gửi: phòng, kỳ, chỉ số mới (và chỉ số đầu kỳ nếu phòng chưa từng có hóa đơn)
dbHelper.createInvoice(actorId = adminId, roomId, monthYear, newElectric = newE, newWater = newW, ...)

// Tầng dữ liệu tự lấy giá phòng, đơn giá (bảng settings), chỉ số cũ (kỳ trước) rồi tính
val b = BillingCalculator.calculate(oldE, newElectric, oldW, newWater, roomPrice, s.serviceFee,
        parseTiers(s.electricTiers, s.electricRate), parseTiers(s.waterTiers, s.waterRate))
put("is_paid", 0)   // hóa đơn mới luôn CHƯA thanh toán
```
- `data/BillingCalculator.kt` hỗ trợ **đơn giá bậc thang**, chặn số âm, số tiêu thụ bất thường, tràn số (`Math.addExact`).
- Ô giá phòng/đơn giá/phí dịch vụ/chỉ số cũ trên form chỉ để xem; tổng tiền trên form chỉ là "Tạm tính". Không cho trùng kỳ (`UNIQUE(room_id, month_year)`).
- Bỏ checkbox "Đã thanh toán" và hàm `toggleInvoicePaid`. App offline không có cổng thanh toán nên giữ **xác nhận thủ công có kiểm soát**: `confirmManualPayment()` / `revertManualPayment()` chỉ Admin, bắt buộc ghi chú ≥ 5 ký tự, ghi audit log. Hóa đơn đã thanh toán **không sửa, không xóa** được; phòng có hóa đơn đã thu không xóa được.
- Ở bản online, trạng thái "Đã thanh toán" **chỉ** đến từ webhook có HMAC: xem `secure-architecture/backend/.../payment/PaymentWebhookRoutes.kt`.
- **Audit Log**: bảng `audit_logs` (người thực hiện, thời gian ISO-8601, hành động, giá trị cũ/mới dạng JSON, lý do). Trigger SQLite chặn `UPDATE`/`DELETE` → append-only. Ghi cho: tạo/sửa/xóa hóa đơn, xác nhận/hủy thanh toán, đổi đơn giá, quản lý tài khoản, đăng nhập, sao lưu. Hàm đọc: `DatabaseHelper.getAuditLogs(actorId)` (chưa có màn hình hiển thị).

### YC 4 – Kênh truyền
- `res/xml/network_security_config.xml`: `cleartextTrafficPermitted="false"`, chỉ tin CA hệ thống, có khối mẫu certificate pinning. Manifest: `usesCleartextTraffic="false"`.
- App hiện không gọi mạng nên không có dữ liệu nào trên query string. Bản online: OkHttp chỉ TLS 1.2/1.3, token đi trong header `Authorization`, backend từ chối request có `token/password/cccd/phone` trên URL, Nginx không log query string (Mục tiêu B).

### YC 5 – Mã nguồn & Secret
- Không có secret hardcode; passphrase DB và khóa mã hóa sinh trong Keystore lúc chạy. Nút "Điền nhanh" tài khoản mẫu chỉ hiện ở bản debug.
- Bật R8 cho release (`optimization { enable = true }`) + `keepRules/rules.keep`: giữ lớp JNI của SQLCipher, xóa `Log.v/d/i` khỏi bản release.

### YC 6 – Sao lưu
- `backup/DatabaseBackupWorker.kt` (WorkManager, mỗi 24 giờ, khi pin không yếu): snapshot nhất quán bằng `sqlcipher_export`, **vẫn mã hóa**, giữ 7 bản gần nhất trong `filesDir/backups`.
- Tắt Android Auto Backup (`allowBackup="false"` + rule loại trừ) vì khóa Keystore không đi theo bản backup, nên bản backup cloud vừa không khôi phục được vừa làm lộ dữ liệu.
- Sao lưu chống mất thiết bị phải làm ở server: `secure-architecture/backend/scripts/backup_db.sh` (cron hằng ngày, `pg_dump` → GPG → bucket khác region, xoay vòng 30 ngày, nhắc thử khôi phục hằng tuần).

---

## 3. Danh sách file thay đổi

**Thêm mới:** `security/{KeystoreCipher, SecurePrefs, PasswordHasher, FieldCrypto, DatabaseKeyProvider}.kt`, `data/BillingCalculator.kt`, `backup/DatabaseBackupWorker.kt`, `QuanLyPhongTroApp.kt`, `util/{PasswordPolicy, UiSecurity}.kt`, `res/xml/network_security_config.xml`, thư mục `secure-architecture/`.

**Sửa:** `DatabaseHelper.kt` (viết lại), `SessionManager.kt` (viết lại), `SecurityUtils.kt`, `Models.kt`, `LoginActivity.kt`, `RegisterActivity.kt`, `MainActivity.kt`, `TenantPortalActivity.kt`, `InvoiceAdapter.kt`, `TenantAdapter.kt`, `AndroidManifest.xml`, `res/xml/{backup_rules, data_extraction_rules}.xml`, `activity_register.xml`, `app/build.gradle.kts`, `gradle/libs.versions.toml`, `keepRules/rules.keep`.

**Thư viện thêm:** `net.zetetic:sqlcipher-android:4.19.1`, `androidx.sqlite:sqlite:2.7.0`, `androidx.work:work-runtime-ktx:2.10.0`.

## 4. Thay đổi hành vi người dùng cần biết
- Đăng nhập lần đầu bằng `admin/123456`, `an/123456`, `binh/123456` sẽ bị **bắt đổi mật khẩu** (≥ 8 ký tự, có chữ và số).
- Đăng ký mới luôn là Khách thuê và **không** tự có phòng: Admin vào tab Quản trị → sửa tài khoản → chọn phòng.
- Sửa hóa đơn chỉ còn sửa **chỉ số mới**, phải nhập lý do. Xác nhận/hủy "Đã thu" phải nhập ghi chú.
- Dữ liệu cũ trên máy được tự động chuyển sang DB mã hóa ở lần mở app đầu tiên sau khi cập nhật.

## 5. Kiểm thử đề xuất (trên máy thật/emulator)
1. Đăng nhập sai 5 lần → thông báo khóa 15 phút.
2. `adb shell run-as com.example.quanlyphongtro cat databases/quan_ly_phong_tro_secure.db | head -c 16` → không thấy chuỗi `SQLite format 3` (file đã mã hóa).
3. `run-as ... cat shared_prefs/qlpt_secure_session.xml` → chỉ thấy ciphertext.
4. Đăng ký tài khoản mới bằng SĐT `0901234567` → không thấy phòng 101.
5. Lập hóa đơn, xác nhận đã thu → nút Sửa/Xóa biến mất.
6. Build `assembleRelease` → APK đã được R8 làm rối (mở bằng jadx thấy tên lớp `a.b.c`).
