# 🏠 Smart Nhà Trọ — Ứng Dụng Quản Lý Phòng Trọ (Android)

Ứng dụng Android hiện đại hỗ trợ **Chủ trọ (Admin)** và **Khách thuê (User)** quản lý phòng trọ, khách thuê, lập hóa đơn Điện - Nước - Tiền phòng hàng tháng, phân quyền tài khoản và tra cứu thông tin cư dân trực quan.

---

## 🔑 Tài khoản dùng thử (Khởi tạo sẵn)

Khi mở ứng dụng lần đầu, bạn có thể nhấn nút **Điền nhanh** ngay trên màn hình Đăng nhập hoặc nhập thông tin sau:

| Vai trò | Tên đăng nhập | Mật khẩu | Mô tả quyền hạn |
| :--- | :--- | :--- | :--- |
| **Quản trị viên (Admin)** | `admin` | `123456` | Toàn quyền quản lý Phòng, Khách thuê, Hóa đơn, Bảng điều khiển Admin & Tài khoản hệ thống |
| **Khách thuê mẫu 1** | `an` | `123456` | Cổng cư dân liên kết sẵn **Phòng 101** (xem thông tin phòng, tiền cọc & hóa đơn tháng) |
| **Khách thuê mẫu 2** | `binh` | `123456` | Cổng cư dân liên kết sẵn **Phòng 102** (xem hóa đơn chưa thanh toán & liên hệ chủ trọ) |

---

## ✨ Tính năng nổi bật

### 1. 🔐 Đăng nhập, Đăng ký & Bảo mật Phiên
- **Đăng nhập thông minh**: Đăng nhập bằng `username` hoặc `Số điện thoại`, hỗ trợ ẩn/hiện mật khẩu và **Ghi nhớ phiên đăng nhập**.
- **Đăng ký tài khoản mới**: Hỗ trợ tạo tài khoản **Khách thuê trọ** hoặc **Quản lý / Admin**. Tự động kiểm tra trùng tên đăng nhập và **tự động liên kết phòng ở** nếu số điện thoại đăng ký trùng với hồ sơ khách đang thuê phòng.
- **Bảo mật mật khẩu**: Băm mật khẩu chuẩn **SHA-256** (`SecurityUtils`), hỗ trợ người dùng tự đổi mật khẩu cá nhân.

### 2. 🛡 Giao diện Quản trị viên (Admin Panel)
- **Bảng điều khiển Doanh thu & Lấp đầy**:
  - Thanh tiến trình tỷ lệ lấp đầy phòng (`%` phòng đang cho thuê).
  - Thống kê **Tổng doanh thu đã thu**, **Công nợ chưa thu**, **Tổng tiền đặt cọc đang giữ**.
- **Quản lý Tài khoản Hệ thống**:
  - Tìm kiếm & lọc danh sách tài khoản theo vai trò (*Tất cả*, *Quản trị viên*, *Khách thuê*).
  - **Tạo tài khoản mới**, **Phân quyền** (`ADMIN` / `USER`), **Gắn phòng thuê** cho tài khoản khách.
  - **Khóa / Mở khóa tài khoản** (ngăn đăng nhập tức thì) và **Đặt lại mật khẩu** nhanh.
- **Cấu hình Hệ thống**: Tùy chỉnh đơn giá Điện ($\text{VNĐ/kWh}$), đơn giá Nước ($\text{VNĐ/m}^3$), Phí dịch vụ mặc định và Số điện thoại Hotline chủ trọ.

### 3. 🚪 Quản lý Phòng trọ, Khách thuê & Hóa đơn
- **Phòng trọ**: Thêm/Sửa/Xóa phòng, lọc trạng thái (*Phòng trống* / *Đang thuê*), nút 1 chạm **+ Cho thuê** hoặc **Lập hóa đơn** và **Trả phòng**.
- **Khách thuê**: Quản lý CCCD, SĐT, quê quán, ngày vào ở, tiền cọc; tự động đồng bộ trạng thái phòng và gọi điện trực tiếp.
- **Hóa đơn Điện - Nước**: Tự động lấy giá phòng, đơn giá cấu hình của Admin và chỉ số điện/nước kỳ trước; tự động tính tổng tiền theo thời gian thực:
  $$\text{Tổng cộng} = \text{Tiền phòng} + (\text{Điện mới} - \text{Điện cũ}) \times \text{Giá điện} + (\text{Nước mới} - \text{Nước cũ}) \times \text{Giá nước} + \text{Phí dịch vụ}$$

### 4. 📱 Cổng thông tin Khách thuê (`TenantPortalActivity`)
- Xem chi tiết phòng đang thuê, diện tích, tiện ích, tiền đặt cọc và danh sách hóa đơn hàng tháng của riêng phòng mình.
- Nếu tài khoản chưa thuê phòng: tự động hiển thị danh sách **Phòng đang trống** kèm nút gọi liên hệ trực tiếp với chủ trọ.

---

## 📂 Cấu trúc mã nguồn chính

```text
ATBM-main/
├── app/src/main/
│   ├── AndroidManifest.xml
│   ├── java/com/example/quanlyphongtro/
│   │   ├── LoginActivity.kt              # Màn hình Đăng nhập & điều hướng theo vai trò
│   │   ├── RegisterActivity.kt           # Màn hình Đăng ký tài khoản mới
│   │   ├── MainActivity.kt               # Giao diện chính cho Admin (Phòng, Khách, Hóa đơn, Quản trị)
│   │   ├── TenantPortalActivity.kt       # Cổng thông tin dành riêng cho Khách thuê
│   │   ├── adapter/
│   │   │   ├── RoomAdapter.kt            # Adapter thẻ Phòng trọ
│   │   │   ├── TenantAdapter.kt          # Adapter thẻ Khách thuê
│   │   │   ├── InvoiceAdapter.kt         # Adapter thẻ Hóa đơn
│   │   │   └── UserAdapter.kt            # Adapter quản lý Tài khoản (Admin)
│   │   ├── data/
│   │   │   └── DatabaseHelper.kt         # SQLite v2 (users, rooms, tenants, invoices)
│   │   ├── model/
│   │   │   └── Models.kt                 # UserAccount, Room, Tenant, Invoice, DashboardStats
│   │   └── util/
│   │       ├── CurrencyUtils.kt          # Định dạng tiền tệ VNĐ
│   │       ├── SecurityUtils.kt          # Mã hóa mật khẩu SHA-256
│   │       └── SessionManager.kt         # Lưu phiên đăng nhập & cấu hình đơn giá mặc định
│   └── res/
│       ├── drawable/                     # Header gradient, glass card, pill badges & icons
│       ├── layout/                       # Giao diện XML hiện đại (Login, Register, Admin, Portal...)
│       ├── menu/bottom_nav_menu.xml      # Thanh điều hướng 4 phân khu
│       └── values/                       # Bảng màu Royal Indigo & Theme Material
└── README.md
```

---

## 🚀 Hướng dẫn chạy dự án

1. Mở **Android Studio** $\rightarrow$ Chọn **Open** và trỏ tới thư mục `d:\02_Projects\ATBM-main\ATBM-main`.
2. Đợi Gradle Sync hoàn tất và nhấn **Run** (`Shift + F10`) trên máy ảo hoặc thiết bị thật.
