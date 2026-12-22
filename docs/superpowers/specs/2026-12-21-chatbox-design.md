# Thiết kế Chatbox Chủ trọ – Khách thuê (REST + Polling)

- **Ngày:** 2026-12-21
- **Dự án:** Smart Nhà Trọ (`ATBM-main`)
- **Trạng thái:** Bản thảo chờ phê duyệt (Design Spec)

---

## 1. Mục đích & Lý do (Intent & Why)
Hiện tại, khách thuê trên `TenantPortalActivity` chỉ có nút **Liên hệ chủ trọ** mở trình gọi điện (`ACTION_DIAL`), chưa có kênh nhắn tin trong ứng dụng để trao đổi về hóa đơn, báo hỏng thiết bị hay hỏi đáp nhanh. Tính năng Chatbox giúp giao tiếp giữa Chủ trọ (`LANDLORD`) và Khách thuê (`TENANT`) diễn ra trực tiếp, lưu lịch sử theo đúng phòng/dãy trọ và đảm bảo cô lập dữ liệu (Anti-IDOR).

---

## 2. Mục tiêu, Phi mục tiêu & Điều cần tránh

### Mục tiêu (Goals)
- Giao tiếp 1–1 trực tiếp trong app giữa **Chủ trọ** và **Khách thuê** theo từng phòng/dãy trọ.
- Hoạt động ổn định qua **HTTPS REST API + Polling** (chu kỳ 4 giây khi đang mở màn hình chat) trên hạ tầng Nginx `:8443` + Ktor 3.2.3 hiện có.
- Hiển thị danh sách hội thoại kèm số tin nhắn chưa đọc (`unreadCount`) cho Chủ trọ, và nút mở nhanh khung chat cho Khách thuê.
- Đảm bảo bảo mật ATBM: kiểm tra quyền sở hữu thread ở mọi API (chống IDOR), rate-limit chống spam, không truyền token qua URL, giữ `FLAG_SECURE` trên màn hình nhạy cảm.
- Tương thích kép PostgreSQL 16 và H2 (`MODE=PostgreSQL`) cho bộ test.

### Phi mục tiêu (Non-Goals)
- Không triển khai WebSocket (`wss://`) hay Push Notification (FCM) trong giai đoạn này.
- Không hỗ trợ gửi ảnh/tệp đính kèm qua API chat (chỉ tin nhắn văn bản và loại tin nhắn ngữ cảnh).
- Không hỗ trợ chat nhóm nhiều người hoặc cho phép `ADMIN` đọc tin nhắn nghiệp vụ của chủ trọ/khách.

### Điều cần tránh (Anti-Goals)
- **Không** cho phép khách thuê nhắn tin tới chủ trọ không quản lý phòng của mình (hoặc phòng mình không có yêu cầu gia nhập `PENDING`).
- **Không** nhận `senderId` hay `landlordId` từ client — luôn suy diễn từ JWT `sub`.

---

## 3. Phương án Kiến trúc đã Cân nhắc (Approaches)
1. **Phương án 1 (Đã chọn): REST API + Polling**
   - *Mô tả:* Lưu trữ hội thoại và tin nhắn trong PostgreSQL (`chat_threads`, `chat_messages`). Android dùng Retrofit + `OkHttp` (`RESTRICTED_TLS` + `TokenRefreshAuthenticator`) gọi API lấy tin mới theo `afterId` mỗi 4 giây khi màn hình chat đang hiển thị.
   - *Đánh đổi:* Độ trễ 3–4 giây khi đang mở khung chat, nhưng không cần sửa cấu hình `Upgrade/Connection` của Nginx, không thêm dependency mới và dễ viết integration test trên Ktor + H2.
2. **Phương án 2: WebSocket (`ktor-server-websockets`)**
   - *Đánh đổi:* Real-time tức thì nhưng phức tạp hơn ở khâu proxy Nginx, reconnect và đồng bộ refresh JWT trên socket.

---

## 4. Thiết kế Chi tiết (Decided Design)

### 4.1. Cơ sở dữ liệu (`schema.sql`)
- **`chat_threads`**:
  - `id BIGSERIAL PRIMARY KEY`
  - `house_id BIGINT NOT NULL REFERENCES boarding_houses(id) ON DELETE CASCADE`
  - `room_id BIGINT NOT NULL REFERENCES rooms(id) ON DELETE CASCADE`
  - `landlord_id BIGINT NOT NULL REFERENCES users(id) ON DELETE CASCADE`
  - `tenant_user_id BIGINT NOT NULL REFERENCES users(id) ON DELETE CASCADE`
  - `updated_at TIMESTAMP WITH TIME ZONE NOT NULL DEFAULT now()`
  - `created_at TIMESTAMP WITH TIME ZONE NOT NULL DEFAULT now()`
  - `UNIQUE (room_id, tenant_user_id)`
- **`chat_messages`**:
  - `id BIGSERIAL PRIMARY KEY`
  - `thread_id BIGINT NOT NULL REFERENCES chat_threads(id) ON DELETE CASCADE`
  - `sender_id BIGINT NOT NULL REFERENCES users(id) ON DELETE CASCADE`
  - `sender_role TEXT NOT NULL CHECK (sender_role IN ('LANDLORD', 'TENANT'))`
  - `message_type TEXT NOT NULL DEFAULT 'TEXT' CHECK (message_type IN ('TEXT', 'INVOICE_REMINDER', 'ISSUE_REPORT'))`
  - `content TEXT NOT NULL`
  - `is_read BOOLEAN NOT NULL DEFAULT FALSE`
  - `created_at TIMESTAMP WITH TIME ZONE NOT NULL DEFAULT now()`

### 4.2. Backend API (`ChatRoutes.kt`)
- `GET /chat/threads` — Trả danh sách hội thoại của user hiện tại (kèm tên phòng, tên dãy, tên đối phương, tin nhắn cuối, `unreadCount`).
- `POST /chat/threads` — Khách thuê (đã có phòng hoặc có `PENDING` join request) hoặc Chủ trọ (truyền `roomId` + `tenantUserId` thuộc phòng mình) tạo/lấy thread.
- `GET /chat/threads/{id}/messages?afterId=...` — Lấy danh sách tin nhắn (tối đa 50 tin/lần). Chặn truy cập nếu `principal.id` không phải `landlord_id` hoặc `tenant_user_id` của thread (trả `404`).
- `POST /chat/threads/{id}/messages` — Gửi tin nhắn (`content` 1..1000 ký tự, `messageType`), cập nhật `chat_threads.updated_at`.
- `POST /chat/threads/{id}/read` — Đánh dấu đã đọc toàn bộ tin nhắn của đối phương trong thread.

### 4.3. Giao diện Android
- **`ChatActivity`**: Màn hình chat dùng chung cho cả Chủ trọ và Khách thuê, hiển thị tiêu đề phòng/dãy + tên người nhận, `RecyclerView` bong bóng chat trái/phải, ô nhập tin + nút gửi, tự động poll mỗi 4 giây trong `onResume` và dừng trong `onPause`.
- **Chủ trọ (`MainActivity`)**: Thêm tab **Tin nhắn** vào `bottom_nav_menu.xml` (4 tab), hiển thị danh sách `chat_threads` kèm số tin chưa đọc.
- **Khách thuê (`TenantPortalActivity`)**: Thêm nút **Nhắn tin** cạnh nút **Liên hệ chủ trọ** để mở thẳng `ChatActivity`.

---

## 5. Phần còn lại cho Builder
- Thiết kế chi tiết layout XML (`activity_chat.xml`, `item_chat_message.xml`, `item_chat_thread.xml`).
- Viết `ChatRoutesTest.kt` kiểm thử gửi/nhận tin, đánh dấu đã đọc và chống IDOR chéo chủ trọ/khách thuê.
- Cập nhật `rules.keep` nếu cần cho các DTO mới của Gson/Retrofit.
