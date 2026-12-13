// Smart Nhà Trọ — Cổng Quản Trị Hệ Thống (ADMIN SPA)
// Bảo mật: Access Token chỉ giữ trong biến cục bộ trên RAM; Refresh Token giữ trong sessionStorage (tự hủy khi đóng tab);
// mọi dữ liệu hiển thị qua textContent / createElement (tuyệt đối không gán dữ liệu động qua innerHTML).

const SESSION_RT_KEY = "qlpt_admin_session_rt";
const CLIENT_PLATFORM = "WEB_ADMIN";

let accessToken = null;
let currentUser = null;
let allUsers = [];
let selectedRoleFilter = "ALL";
let selectedAuditAction = "";
let isForcedPasswordChange = false;

const el = (id) => document.getElementById(id);

function showElement(node, visible) {
  if (!node) return;
  node.classList.toggle("hidden", !visible);
}

function showBanner(node, message, isError = true) {
  if (!node) return;
  node.textContent = message || "";
  node.classList.remove("hidden", "alert-error", "alert-success");
  node.classList.add(isError ? "alert-error" : "alert-success");
}

function hideBanner(node) {
  if (!node) return;
  node.textContent = "";
  node.classList.add("hidden");
}

function showToast(message, isError = false) {
  const toast = el("global-toast");
  showBanner(toast, message, isError);
  window.clearTimeout(showToast._timer);
  showToast._timer = window.setTimeout(() => hideBanner(toast), 4500);
}

function getRefreshToken() {
  return window.sessionStorage.getItem(SESSION_RT_KEY);
}

function setSession(authPayload) {
  accessToken = authPayload.accessToken;
  currentUser = authPayload.user;
  if (authPayload.refreshToken) {
    window.sessionStorage.setItem(SESSION_RT_KEY, authPayload.refreshToken);
  }
}

function clearSessionLocal() {
  accessToken = null;
  currentUser = null;
  window.sessionStorage.removeItem(SESSION_RT_KEY);
}

const ERROR_MESSAGES_VI = {
  INVALID_CREDENTIALS: "Tên đăng nhập/SĐT hoặc mật khẩu không đúng.",
  ACCOUNT_DISABLED: "Tài khoản này đã bị khóa.",
  ACCOUNT_TEMPORARILY_LOCKED: "Tài khoản tạm khóa do đăng nhập sai nhiều lần. Vui lòng thử lại sau.",
  USE_MOBILE_APP: "Tài khoản Chủ trọ và Khách thuê vui lòng đăng nhập trên Ứng dụng di động.",
  PASSWORD_CHANGE_REQUIRED: "Bạn phải đổi mật khẩu mặc định trước khi tiếp tục.",
  TOKEN_INVALID_OR_EXPIRED: "Phiên đăng nhập đã hết hạn, vui lòng đăng nhập lại."
};

async function tryRotateRefreshToken() {
  const rt = getRefreshToken();
  if (!rt) return false;
  try {
    const res = await window.fetch("/auth/refresh", {
      method: "POST",
      headers: {
        "Content-Type": "application/json",
        "X-Client-Platform": CLIENT_PLATFORM
      },
      body: JSON.stringify({ refreshToken: rt })
    });
    if (!res.ok) {
      clearSessionLocal();
      return false;
    }
    const data = await res.json();
    if (!data.user || data.user.role !== "ADMIN") {
      clearSessionLocal();
      return false;
    }
    setSession(data);
    return true;
  } catch (_err) {
    return false;
  }
}

async function apiRequest(path, options = {}, allowRetry = true) {
  const headers = Object.assign(
    { "X-Client-Platform": CLIENT_PLATFORM },
    options.headers || {}
  );
  if (options.body && !headers["Content-Type"]) {
    headers["Content-Type"] = "application/json";
  }
  if (accessToken) {
    headers["Authorization"] = `Bearer ${accessToken}`;
  }

  const res = await window.fetch(path, Object.assign({}, options, { headers }));
  if (res.status === 401 && allowRetry && path !== "/auth/login" && path !== "/auth/refresh") {
    const refreshed = await tryRotateRefreshToken();
    if (refreshed) {
      return apiRequest(path, options, false);
    }
    forceBackToLogin("Phiên quản trị đã hết hạn. Vui lòng đăng nhập lại.");
    throw new Error("Phiên quản trị đã hết hạn.");
  }

  if (res.status === 204) {
    return null;
  }

  const text = await res.text();
  let payload = null;
  if (text) {
    try {
      payload = JSON.parse(text);
    } catch (_e) {
      payload = null;
    }
  }

  if (!res.ok) {
    const code = payload && payload.error ? payload.error : "";
    const msg = (payload && payload.message) || ERROR_MESSAGES_VI[code] || `Yêu cầu thất bại (HTTP ${res.status})`;
    const err = new Error(msg);
    err.code = code;
    err.status = res.status;
    throw err;
  }

  return payload;
}

function forceBackToLogin(alertMessage = "") {
  clearSessionLocal();
  showElement(el("app-view"), false);
  showElement(el("password-modal"), false);
  showElement(el("user-modal"), false);
  showElement(el("reset-pw-modal"), false);
  showElement(el("login-view"), true);
  if (alertMessage) {
    showBanner(el("login-alert"), alertMessage, true);
  } else {
    hideBanner(el("login-alert"));
  }
}

function openPasswordModal(forced) {
  isForcedPasswordChange = forced;
  hideBanner(el("pw-modal-error"));
  el("password-form").reset();
  el("pw-modal-title").textContent = forced
    ? "Bắt buộc đổi mật khẩu lần đầu"
    : "Đổi mật khẩu quản trị";
  el("pw-modal-desc").textContent = forced
    ? "Tài khoản đang dùng mật khẩu khởi tạo. Vui lòng đặt mật khẩu mới (>= 8 ký tự, có chữ và số, không chứa username/SĐT) để mở khóa Cổng Quản Trị."
    : "Mật khẩu mới phải từ 8 ký tự, gồm cả chữ và số, không chứa tên đăng nhập hoặc SĐT.";
  showElement(el("pw-cancel-btn"), !forced);
  showElement(el("password-modal"), true);
}

async function enterAdminConsole() {
  if (!currentUser || currentUser.role !== "ADMIN") {
    forceBackToLogin(ERROR_MESSAGES_VI.USE_MOBILE_APP);
    return;
  }

  el("admin-display-name").textContent = currentUser.fullName || "Quản trị viên";
  el("admin-display-username").textContent = `@${currentUser.username} • ${currentUser.phone || ""}`;

  showElement(el("login-view"), false);
  showElement(el("app-view"), true);

  if (currentUser.mustChangePassword) {
    openPasswordModal(true);
    return;
  }

  await refreshAllAdminData();
}

async function refreshAllAdminData() {
  try {
    const limit = el("audit-limit-select").value || "200";
    const actionQuery = selectedAuditAction ? `&action=${encodeURIComponent(selectedAuditAction)}` : "";
    const [stats, users, logs] = await Promise.all([
      apiRequest("/admin/dashboard"),
      apiRequest("/admin/users"),
      apiRequest(`/admin/audit-logs?limit=${encodeURIComponent(limit)}${actionQuery}`)
    ]);
    renderDashboard(stats, logs.slice(0, 8));
    allUsers = Array.isArray(users) ? users : [];
    renderUsersTable();
    renderAuditTable(Array.isArray(logs) ? logs : []);
  } catch (err) {
    if (err.code === "PASSWORD_CHANGE_REQUIRED") {
      openPasswordModal(true);
      return;
    }
    showToast(err.message, true);
  }
}

function createBadge(text, cssClass) {
  const span = document.createElement("span");
  span.className = `badge ${cssClass}`;
  span.textContent = text;
  return span;
}

function roleBadge(role) {
  switch (role) {
    case "ADMIN":
      return createBadge("ADMIN", "badge-admin");
    case "LANDLORD":
      return createBadge("CHỦ TRỌ", "badge-landlord");
    default:
      return createBadge("KHÁCH THUÊ", "badge-tenant");
  }
}

function tdText(value) {
  const td = document.createElement("td");
  td.textContent = value == null || value === "" ? "—" : String(value);
  return td;
}

function renderDashboard(stats, recentLogs) {
  if (!stats) return;
  el("stat-total-users").textContent = String(stats.totalUsers ?? 0);
  el("stat-active-locked").textContent = `${stats.activeUsers ?? 0} hoạt động • ${stats.lockedUsers ?? 0} đang khóa`;
  el("stat-landlords").textContent = String(stats.landlordCount ?? 0);
  el("stat-tenants").textContent = String(stats.tenantCount ?? 0);
  el("stat-admins").textContent = String(stats.adminCount ?? 0);
  el("stat-houses-rooms").textContent = `${stats.totalHouses ?? 0} dãy / ${stats.totalRooms ?? 0} phòng`;
  el("stat-room-occupancy").textContent = `${stats.occupiedRooms ?? 0} đang thuê • ${stats.availableRooms ?? 0} phòng trống`;
  el("stat-audit-count").textContent = String(stats.totalAuditLogs ?? 0);

  const tbody = el("recent-audit-tbody");
  const rows = (recentLogs || []).map((log) => {
    const tr = document.createElement("tr");
    tr.append(
      tdText(`#${log.id}`),
      tdText(formatTimestamp(log.createdAt)),
      tdText(log.actorUsername),
      tdText(log.action),
      tdText(log.entityId ? `${log.entity} #${log.entityId}` : log.entity),
      tdText(log.ip || "—")
    );
    return tr;
  });
  tbody.replaceChildren(...rows);
}

function renderUsersTable() {
  const keyword = (el("user-search-input").value || "").trim().toLowerCase();
  const filtered = allUsers.filter((u) => {
    if (selectedRoleFilter !== "ALL" && u.role !== selectedRoleFilter) return false;
    if (!keyword) return true;
    return (
      (u.username || "").toLowerCase().includes(keyword) ||
      (u.fullName || "").toLowerCase().includes(keyword) ||
      (u.phone || "").toLowerCase().includes(keyword)
    );
  });

  const tbody = el("users-tbody");
  if (filtered.length === 0) {
    const tr = document.createElement("tr");
    const td = document.createElement("td");
    td.colSpan = 8;
    td.textContent = "Không tìm thấy tài khoản phù hợp.";
    tr.appendChild(td);
    tbody.replaceChildren(tr);
    return;
  }

  const rows = filtered.map((u) => {
    const tr = document.createElement("tr");
    const tdRole = document.createElement("td");
    tdRole.appendChild(roleBadge(u.role));

    const roomLocation = u.roomName
      ? (u.houseName ? `${u.houseName} • ${u.roomName}` : u.roomName)
      : "—";

    const tdStatus = document.createElement("td");
    tdStatus.appendChild(
      u.isActive
        ? createBadge("Hoạt động", "badge-active")
        : createBadge("Đã khóa", "badge-locked")
    );

    const tdActions = document.createElement("td");
    const actionWrap = document.createElement("div");
    actionWrap.className = "row-actions";

    const btnEdit = document.createElement("button");
    btnEdit.type = "button";
    btnEdit.className = "btn btn-secondary btn-sm";
    btnEdit.textContent = "Sửa";
    btnEdit.addEventListener("click", () => openEditUserModal(u));
    actionWrap.appendChild(btnEdit);

    const btnReset = document.createElement("button");
    btnReset.type = "button";
    btnReset.className = "btn btn-secondary btn-sm";
    btnReset.textContent = "Đặt lại MK";
    btnReset.addEventListener("click", () => openResetPasswordModal(u));
    actionWrap.appendChild(btnReset);

    const isSelf = currentUser && u.id === currentUser.id;
    if (!isSelf) {
      const btnToggle = document.createElement("button");
      btnToggle.type = "button";
      btnToggle.className = "btn btn-secondary btn-sm";
      btnToggle.textContent = u.isActive ? "Khóa" : "Mở khóa";
      btnToggle.addEventListener("click", () => handleToggleUserActive(u));
      actionWrap.appendChild(btnToggle);

      const btnDel = document.createElement("button");
      btnDel.type = "button";
      btnDel.className = "btn btn-danger btn-sm";
      btnDel.textContent = "Xóa";
      btnDel.addEventListener("click", () => handleDeleteUser(u));
      actionWrap.appendChild(btnDel);
    }

    tdActions.appendChild(actionWrap);

    tr.append(
      tdText(u.id),
      tdText(`@${u.username}`),
      tdText(u.fullName),
      tdText(u.phone),
      tdRole,
      tdText(roomLocation),
      tdStatus,
      tdActions
    );
    return tr;
  });

  tbody.replaceChildren(...rows);
}

function renderAuditTable(logs) {
  const tbody = el("audit-tbody");
  if (!logs || logs.length === 0) {
    const tr = document.createElement("tr");
    const td = document.createElement("td");
    td.colSpan = 7;
    td.textContent = "Chưa có bản ghi kiểm toán nào khớp bộ lọc.";
    tr.appendChild(td);
    tbody.replaceChildren(tr);
    return;
  }

  const rows = logs.map((log) => {
    const tr = document.createElement("tr");
    const tdDetail = document.createElement("td");
    const btnView = document.createElement("button");
    btnView.type = "button";
    btnView.className = "btn btn-secondary btn-sm";
    btnView.textContent = log.reason ? `Xem (${log.reason.slice(0, 18)})` : "Xem JSON";
    btnView.addEventListener("click", () => openAuditDetailModal(log));
    tdDetail.appendChild(btnView);

    tr.append(
      tdText(`#${log.id}`),
      tdText(formatTimestamp(log.createdAt)),
      tdText(log.actorUsername),
      tdText(log.action),
      tdText(log.entityId ? `${log.entity} #${log.entityId}` : log.entity),
      tdText(log.ip || "—"),
      tdDetail
    );
    return tr;
  });
  tbody.replaceChildren(...rows);
}

function formatTimestamp(iso) {
  if (!iso) return "—";
  const d = new Date(iso);
  if (Number.isNaN(d.getTime())) return iso;
  return d.toLocaleString("vi-VN");
}

function switchTab(tabName) {
  document.querySelectorAll(".nav-btn").forEach((btn) => {
    btn.classList.toggle("active", btn.dataset.tab === tabName);
  });
  showElement(el("tab-dashboard"), tabName === "dashboard");
  showElement(el("tab-users"), tabName === "users");
  showElement(el("tab-audit"), tabName === "audit");

  const titles = {
    dashboard: ["Tổng quan hệ thống", "Giám sát tài khoản Chủ trọ, Khách thuê và nhật ký kiểm toán toàn nền tảng"],
    users: ["Quản lý Tài khoản (3 Vai trò)", "Cấp tài khoản Chủ trọ (LANDLORD), hỗ trợ Khách thuê (TENANT) và Quản trị viên (ADMIN)"],
    audit: ["Nhật ký Bảo mật (Audit Logs)", "Lịch sử thao tác bất biến phục vụ hậu kiểm an toàn thông tin"]
  };
  const [title, sub] = titles[tabName] || titles.dashboard;
  el("page-title").textContent = title;
  el("page-subtitle").textContent = sub;
}

function openCreateUserModal(defaultRole = "LANDLORD") {
  hideBanner(el("user-modal-error"));
  el("user-form").reset();
  el("user-form-id").value = "";
  el("user-modal-title").textContent = defaultRole === "LANDLORD"
    ? "Cấp tài khoản Chủ trọ mới"
    : "Tạo tài khoản người dùng";
  el("user-role").value = defaultRole;
  el("user-active").checked = true;
  el("user-username").required = true;
  el("user-password").required = true;
  showElement(el("user-username-wrap"), true);
  showElement(el("user-password-wrap"), true);
  showElement(el("user-modal"), true);
}

function openEditUserModal(user) {
  hideBanner(el("user-modal-error"));
  el("user-form").reset();
  el("user-form-id").value = String(user.id);
  el("user-modal-title").textContent = `Cập nhật tài khoản @${user.username}`;
  el("user-fullname").value = user.fullName || "";
  el("user-phone").value = user.phone || "";
  el("user-role").value = user.role || "TENANT";
  el("user-active").checked = Boolean(user.isActive);
  el("user-username").required = false;
  el("user-password").required = false;
  showElement(el("user-username-wrap"), false);
  showElement(el("user-password-wrap"), false);
  showElement(el("user-modal"), true);
}

function openResetPasswordModal(user) {
  hideBanner(el("reset-pw-error"));
  el("reset-pw-form").reset();
  el("reset-pw-user-id").value = String(user.id);
  el("reset-pw-title").textContent = `Đặt lại mật khẩu cho @${user.username}`;
  showElement(el("reset-pw-modal"), true);
}

function openAuditDetailModal(log) {
  el("audit-detail-title").textContent = `Sự kiện #${log.id} — ${log.action}`;
  const detailObj = {
    id: log.id,
    createdAt: log.createdAt,
    actorId: log.actorId,
    actorUsername: log.actorUsername,
    action: log.action,
    entity: log.entity,
    entityId: log.entityId,
    reason: log.reason,
    ip: log.ip,
    oldValue: parseMaybeJson(log.oldValue),
    newValue: parseMaybeJson(log.newValue)
  };
  el("audit-detail-pre").textContent = JSON.stringify(detailObj, null, 2);
  showElement(el("audit-detail-modal"), true);
}

function parseMaybeJson(raw) {
  if (!raw) return null;
  try {
    return JSON.parse(raw);
  } catch (_e) {
    return raw;
  }
}

async function handleToggleUserActive(user) {
  const nextActive = !user.isActive;
  const actionLabel = nextActive ? "Mở khóa" : "Khóa";
  if (!window.confirm(`${actionLabel} tài khoản @${user.username}?`)) return;
  try {
    await apiRequest(`/admin/users/${user.id}/active`, {
      method: "PATCH",
      body: JSON.stringify({ isActive: nextActive })
    });
    showToast(`Đã ${actionLabel.toLowerCase()} tài khoản @${user.username}.`);
    await refreshAllAdminData();
  } catch (err) {
    showToast(err.message, true);
  }
}

async function handleDeleteUser(user) {
  if (!window.confirm(`Xóa vĩnh viễn tài khoản @${user.username}? Thao tác này không thể hoàn tác.`)) return;
  try {
    await apiRequest(`/admin/users/${user.id}`, { method: "DELETE" });
    showToast(`Đã xóa tài khoản @${user.username}.`);
    await refreshAllAdminData();
  } catch (err) {
    showToast(err.message, true);
  }
}

// ==================== GẮN SỰ KIỆN UI ====================

function bindEvents() {
  el("login-form").addEventListener("submit", async (e) => {
    e.preventDefault();
    hideBanner(el("login-alert"));
    const submitBtn = el("login-submit");
    submitBtn.disabled = true;
    try {
      const identifier = el("login-identifier").value.trim();
      const password = el("login-password").value;
      const auth = await apiRequest("/auth/login", {
        method: "POST",
        body: JSON.stringify({ identifier, password, rememberMe: false })
      }, false);
      if (!auth.user || auth.user.role !== "ADMIN") {
        showBanner(el("login-alert"), ERROR_MESSAGES_VI.USE_MOBILE_APP, true);
        return;
      }
      setSession(auth);
      el("login-form").reset();
      await enterAdminConsole();
    } catch (err) {
      showBanner(el("login-alert"), err.message, true);
    } finally {
      submitBtn.disabled = false;
    }
  });

  document.querySelectorAll(".nav-btn").forEach((btn) => {
    btn.addEventListener("click", () => switchTab(btn.dataset.tab));
  });

  el("btn-goto-audit").addEventListener("click", () => switchTab("audit"));
  el("btn-refresh-all").addEventListener("click", () => refreshAllAdminData());
  el("btn-quick-create-landlord").addEventListener("click", () => {
    switchTab("users");
    openCreateUserModal("LANDLORD");
  });
  el("btn-create-user").addEventListener("click", () => openCreateUserModal("LANDLORD"));
  el("btn-open-change-pw").addEventListener("click", () => openPasswordModal(false));

  el("btn-logout").addEventListener("click", async () => {
    const rt = getRefreshToken();
    clearSessionLocal();
    if (rt) {
      try {
        await window.fetch("/auth/logout", {
          method: "POST",
          headers: { "Content-Type": "application/json", "X-Client-Platform": CLIENT_PLATFORM },
          body: JSON.stringify({ refreshToken: rt })
        });
      } catch (_e) {
        // Bỏ qua lỗi mạng khi đăng xuất cục bộ
      }
    }
    forceBackToLogin();
  });

  el("pw-cancel-btn").addEventListener("click", () => {
    if (!isForcedPasswordChange) showElement(el("password-modal"), false);
  });

  el("password-form").addEventListener("submit", async (e) => {
    e.preventDefault();
    hideBanner(el("pw-modal-error"));
    const oldPassword = el("pw-old").value;
    const newPassword = el("pw-new").value;
    const confirmPw = el("pw-confirm").value;
    if (newPassword !== confirmPw) {
      showBanner(el("pw-modal-error"), "Mật khẩu nhập lại không khớp.", true);
      return;
    }
    try {
      const updatedUser = await apiRequest("/auth/change-password", {
        method: "POST",
        body: JSON.stringify({
          oldPassword,
          newPassword,
          refreshToken: getRefreshToken()
        })
      });
      currentUser = updatedUser;
      isForcedPasswordChange = false;
      showElement(el("password-modal"), false);
      showToast("Đổi mật khẩu thành công.");
      await refreshAllAdminData();
    } catch (err) {
      showBanner(el("pw-modal-error"), err.message, true);
    }
  });

  el("user-cancel-btn").addEventListener("click", () => showElement(el("user-modal"), false));

  el("user-form").addEventListener("submit", async (e) => {
    e.preventDefault();
    hideBanner(el("user-modal-error"));
    const editId = el("user-form-id").value.trim();
    const fullName = el("user-fullname").value.trim();
    const phone = el("user-phone").value.trim();
    const role = el("user-role").value;
    const isActive = el("user-active").checked;

    try {
      if (!editId) {
        const username = el("user-username").value.trim();
        const password = el("user-password").value;
        await apiRequest("/admin/users", {
          method: "POST",
          body: JSON.stringify({ username, password, fullName, phone, role, isActive })
        });
        showToast(`Đã tạo tài khoản @${username} (${role}).`);
      } else {
        const existing = allUsers.find((u) => String(u.id) === editId);
        await apiRequest(`/admin/users/${editId}`, {
          method: "PUT",
          body: JSON.stringify({
            fullName,
            phone,
            role,
            roomId: role === "TENANT" && existing ? existing.roomId : null,
            isActive
          })
        });
        showToast("Đã cập nhật thông tin tài khoản.");
      }
      showElement(el("user-modal"), false);
      await refreshAllAdminData();
    } catch (err) {
      showBanner(el("user-modal-error"), err.message, true);
    }
  });

  el("reset-pw-cancel").addEventListener("click", () => showElement(el("reset-pw-modal"), false));

  el("reset-pw-form").addEventListener("submit", async (e) => {
    e.preventDefault();
    hideBanner(el("reset-pw-error"));
    const userId = el("reset-pw-user-id").value;
    const newPassword = el("reset-pw-input").value;
    try {
      await apiRequest(`/admin/users/${userId}/reset-password`, {
        method: "POST",
        body: JSON.stringify({ newPassword })
      });
      showElement(el("reset-pw-modal"), false);
      showToast("Đã đặt lại mật khẩu và thu hồi toàn bộ phiên cũ.");
      await refreshAllAdminData();
    } catch (err) {
      showBanner(el("reset-pw-error"), err.message, true);
    }
  });

  el("audit-detail-close").addEventListener("click", () => showElement(el("audit-detail-modal"), false));

  el("user-role-filters").addEventListener("click", (e) => {
    const btn = e.target.closest("button[data-role]");
    if (!btn) return;
    selectedRoleFilter = btn.dataset.role;
    el("user-role-filters").querySelectorAll(".pill").forEach((p) => p.classList.toggle("active", p === btn));
    renderUsersTable();
  });

  el("user-search-input").addEventListener("input", () => renderUsersTable());

  el("audit-action-filters").addEventListener("click", async (e) => {
    const btn = e.target.closest("button[data-action]");
    if (!btn) return;
    selectedAuditAction = btn.dataset.action || "";
    el("audit-action-filters").querySelectorAll(".pill").forEach((p) => p.classList.toggle("active", p === btn));
    await refreshAllAdminData();
  });

  el("audit-limit-select").addEventListener("change", () => refreshAllAdminData());
}

async function bootstrap() {
  bindEvents();
  const restored = await tryRotateRefreshToken();
  if (restored) {
    await enterAdminConsole();
  } else {
    forceBackToLogin();
  }
}

bootstrap();
