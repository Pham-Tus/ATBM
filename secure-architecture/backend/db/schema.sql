-- =====================================================================
-- Schema PostgreSQL 16 – Smart Nhà Trọ (ATBM Client–Server Architecture)
-- Tương thích H2 (MODE=PostgreSQL) cho phần DDL chuẩn bên trên.
-- =====================================================================

CREATE TABLE IF NOT EXISTS rooms (
    id          BIGSERIAL PRIMARY KEY,
    name        TEXT NOT NULL UNIQUE,
    price       BIGINT NOT NULL CHECK (price > 0),
    area        DOUBLE PRECISION NOT NULL CHECK (area >= 0),
    status      INT NOT NULL DEFAULT 0 CHECK (status IN (0, 1)),
    description TEXT NOT NULL DEFAULT ''
);

CREATE TABLE IF NOT EXISTS users (
    id                   BIGSERIAL PRIMARY KEY,
    username             TEXT NOT NULL UNIQUE,
    password_hash        TEXT NOT NULL,
    full_name            TEXT NOT NULL,
    phone                TEXT NOT NULL,
    phone_norm           TEXT NOT NULL,
    role                 TEXT NOT NULL CHECK (role IN ('ADMIN', 'USER')),
    room_id              BIGINT REFERENCES rooms(id) ON DELETE SET NULL,
    is_active            BOOLEAN NOT NULL DEFAULT TRUE,
    must_change_password BOOLEAN NOT NULL DEFAULT FALSE,
    created_at           TIMESTAMP WITH TIME ZONE NOT NULL DEFAULT now()
);
CREATE INDEX IF NOT EXISTS idx_users_phone_norm ON users(phone_norm);
CREATE INDEX IF NOT EXISTS idx_users_room_id ON users(room_id);

CREATE TABLE IF NOT EXISTS login_attempts (
    attempt_key  TEXT PRIMARY KEY,
    fail_count   INT NOT NULL DEFAULT 0,
    lock_count   INT NOT NULL DEFAULT 0,
    locked_until TIMESTAMP WITH TIME ZONE
);

CREATE TABLE IF NOT EXISTS refresh_tokens (
    token_hash TEXT PRIMARY KEY,
    user_id    BIGINT NOT NULL REFERENCES users(id) ON DELETE CASCADE,
    family_id  UUID NOT NULL,
    expires_at TIMESTAMP WITH TIME ZONE NOT NULL,
    revoked_at TIMESTAMP WITH TIME ZONE,
    created_at TIMESTAMP WITH TIME ZONE NOT NULL DEFAULT now()
);
CREATE INDEX IF NOT EXISTS idx_refresh_tokens_family ON refresh_tokens(family_id);
CREATE INDEX IF NOT EXISTS idx_refresh_tokens_user ON refresh_tokens(user_id);

CREATE TABLE IF NOT EXISTS tenants (
    id             BIGSERIAL PRIMARY KEY,
    full_name      TEXT NOT NULL,
    phone          TEXT NOT NULL,
    phone_norm     TEXT NOT NULL,
    id_card_enc    TEXT NOT NULL,
    id_card_bidx   TEXT NOT NULL,
    id_card_masked TEXT NOT NULL,
    hometown       TEXT NOT NULL DEFAULT '',
    room_id        BIGINT NOT NULL REFERENCES rooms(id) ON DELETE CASCADE,
    start_date     TEXT NOT NULL,
    deposit        BIGINT NOT NULL DEFAULT 0 CHECK (deposit >= 0)
);
-- Khách trả phòng không bị xóa: ended_at ghi thời điểm kết thúc thuê, NULL = đang ở.
ALTER TABLE tenants ADD COLUMN IF NOT EXISTS ended_at TIMESTAMP WITH TIME ZONE;
-- Ngày đóng tiền phòng hàng tháng do chủ trọ và khách thỏa thuận; NULL = chưa thỏa thuận.
ALTER TABLE tenants ADD COLUMN IF NOT EXISTS payment_due_day INT CHECK (payment_due_day BETWEEN 1 AND 31);
CREATE INDEX IF NOT EXISTS idx_tenants_room_id ON tenants(room_id);
CREATE INDEX IF NOT EXISTS idx_tenants_phone_norm ON tenants(phone_norm);
CREATE INDEX IF NOT EXISTS idx_tenants_id_card_bidx ON tenants(id_card_bidx);

CREATE TABLE IF NOT EXISTS settings (
    id             INT DEFAULT 1 PRIMARY KEY CHECK (id = 1),
    electric_rate  BIGINT NOT NULL DEFAULT 3500 CHECK (electric_rate >= 0),
    water_rate     BIGINT NOT NULL DEFAULT 15000 CHECK (water_rate >= 0),
    service_fee    BIGINT NOT NULL DEFAULT 100000 CHECK (service_fee >= 0),
    landlord_phone TEXT NOT NULL DEFAULT '0909888999',
    electric_tiers TEXT NOT NULL DEFAULT '',
    water_tiers    TEXT NOT NULL DEFAULT ''
);
-- Tài khoản ngân hàng nhận tiền phòng, dùng để tạo mã QR trên hóa đơn; '' = chưa cấu hình.
ALTER TABLE settings ADD COLUMN IF NOT EXISTS bank_bin TEXT NOT NULL DEFAULT '';
ALTER TABLE settings ADD COLUMN IF NOT EXISTS bank_account_number TEXT NOT NULL DEFAULT '';
ALTER TABLE settings ADD COLUMN IF NOT EXISTS bank_account_name TEXT NOT NULL DEFAULT '';

CREATE TABLE IF NOT EXISTS invoices (
    id                 BIGSERIAL PRIMARY KEY,
    room_id            BIGINT NOT NULL REFERENCES rooms(id),
    month_year         VARCHAR(7) NOT NULL,
    room_price         BIGINT NOT NULL CHECK (room_price >= 0),
    old_electric       INT NOT NULL CHECK (old_electric >= 0),
    new_electric       INT NOT NULL CHECK (new_electric >= old_electric),
    electric_rate      BIGINT NOT NULL CHECK (electric_rate >= 0),
    old_water          INT NOT NULL CHECK (old_water >= 0),
    new_water          INT NOT NULL CHECK (new_water >= old_water),
    water_rate         BIGINT NOT NULL CHECK (water_rate >= 0),
    service_fee        BIGINT NOT NULL CHECK (service_fee >= 0),
    electric_cost      BIGINT NOT NULL CHECK (electric_cost >= 0),
    water_cost         BIGINT NOT NULL CHECK (water_cost >= 0),
    electric_tiers     TEXT NOT NULL DEFAULT '',
    water_tiers        TEXT NOT NULL DEFAULT '',
    total_amount       BIGINT NOT NULL CHECK (total_amount = room_price + service_fee + electric_cost + water_cost),
    is_paid            BOOLEAN NOT NULL DEFAULT FALSE,
    payment_method     TEXT CHECK (payment_method IN ('MANUAL_CASH', 'GATEWAY_WEBHOOK')),
    payment_txn_id     TEXT,
    paid_at            TIMESTAMP WITH TIME ZONE,
    paid_by            BIGINT REFERENCES users(id) ON DELETE SET NULL,
    electric_photo_key TEXT,
    water_photo_key    TEXT,
    created_by         BIGINT REFERENCES users(id) ON DELETE SET NULL,
    created_at         TIMESTAMP WITH TIME ZONE NOT NULL DEFAULT now(),
    updated_at         TIMESTAMP WITH TIME ZONE,
    UNIQUE (room_id, month_year)
);
CREATE INDEX IF NOT EXISTS idx_invoices_room_id ON invoices(room_id);
-- Hạn đóng được chốt lúc lập hóa đơn; đổi thỏa thuận sau đó không làm thay đổi hóa đơn cũ.
ALTER TABLE invoices ADD COLUMN IF NOT EXISTS due_date DATE;
-- Lần gần nhất chủ trọ xuất hóa đơn gửi khách; NULL = chưa xuất, hoặc đã sửa chỉ số nên phải xuất lại.
ALTER TABLE invoices ADD COLUMN IF NOT EXISTS issued_at TIMESTAMP WITH TIME ZONE;

-- Khách thuê tại thời điểm lập hóa đơn. Tên được chụp lại nên không đổi khi phòng có khách mới;
-- cổng cư dân chỉ hiển thị hóa đơn có gắn với khách đang ở.
CREATE TABLE IF NOT EXISTS invoice_tenants (
    id          BIGSERIAL PRIMARY KEY,
    invoice_id  BIGINT NOT NULL REFERENCES invoices(id) ON DELETE CASCADE,
    tenant_id   BIGINT REFERENCES tenants(id) ON DELETE SET NULL,
    tenant_name TEXT NOT NULL
);
CREATE INDEX IF NOT EXISTS idx_invoice_tenants_invoice ON invoice_tenants(invoice_id);
CREATE INDEX IF NOT EXISTS idx_invoice_tenants_tenant ON invoice_tenants(tenant_id);

CREATE TABLE IF NOT EXISTS payment_transactions (
    transaction_id TEXT PRIMARY KEY,
    invoice_id     BIGINT NOT NULL REFERENCES invoices(id),
    amount         BIGINT NOT NULL,
    status         TEXT NOT NULL,
    raw_payload    TEXT NOT NULL,
    received_at    TIMESTAMP WITH TIME ZONE NOT NULL DEFAULT now()
);

CREATE TABLE IF NOT EXISTS audit_logs (
    id             BIGSERIAL PRIMARY KEY,
    actor_id       BIGINT,
    actor_username TEXT NOT NULL DEFAULT 'SYSTEM',
    action         TEXT NOT NULL,
    entity         TEXT NOT NULL,
    entity_id      BIGINT,
    old_value      TEXT,
    new_value      TEXT,
    reason         TEXT,
    ip             TEXT,
    created_at     TIMESTAMP WITH TIME ZONE NOT NULL DEFAULT now()
);

-- Chat giữa chủ trọ và từng khách thuê. Gắn với hồ sơ khách (không gắn với phòng) nên khách mới của phòng
-- không đọc được tin nhắn của khách trước. body_enc: AES-256-GCM, AAD chứa mã khách.
CREATE TABLE IF NOT EXISTS chat_messages (
    id            BIGSERIAL PRIMARY KEY,
    tenant_id     BIGINT NOT NULL REFERENCES tenants(id) ON DELETE CASCADE,
    sender_id     BIGINT REFERENCES users(id) ON DELETE SET NULL,
    from_landlord BOOLEAN NOT NULL,
    body_enc      TEXT NOT NULL,
    created_at    TIMESTAMP WITH TIME ZONE NOT NULL DEFAULT now(),
    read_at       TIMESTAMP WITH TIME ZONE
);
CREATE INDEX IF NOT EXISTS idx_chat_messages_tenant ON chat_messages(tenant_id, id);

-- === POSTGRESQL_TRIGGERS_START ===

CREATE OR REPLACE FUNCTION protect_paid_invoice() RETURNS trigger AS $$
BEGIN
    IF TG_OP = 'DELETE' THEN
        IF OLD.is_paid = TRUE THEN
            RAISE EXCEPTION 'Paid invoice % cannot be deleted', OLD.id;
        END IF;
        RETURN OLD;
    END IF;

    -- Xóa tài khoản quản trị: khóa ngoại chỉ gỡ created_by / paid_by về NULL, mọi cột khác giữ nguyên
    IF (to_jsonb(NEW) - 'created_by' - 'paid_by') = (to_jsonb(OLD) - 'created_by' - 'paid_by')
       AND (NEW.created_by IS NULL OR NEW.created_by = OLD.created_by)
       AND (NEW.paid_by IS NULL OR NEW.paid_by = OLD.paid_by) THEN
        RETURN NEW;
    END IF;

    IF TG_OP = 'UPDATE' AND OLD.is_paid = TRUE THEN
        IF OLD.payment_method = 'GATEWAY_WEBHOOK' THEN
            RAISE EXCEPTION 'Gateway-paid invoice % is strictly immutable', OLD.id;
        END IF;
        IF NEW.is_paid = TRUE
           OR NEW.room_id <> OLD.room_id
           OR NEW.month_year <> OLD.month_year
           OR NEW.room_price <> OLD.room_price
           OR NEW.old_electric <> OLD.old_electric
           OR NEW.new_electric <> OLD.new_electric
           OR NEW.electric_rate <> OLD.electric_rate
           OR NEW.old_water <> OLD.old_water
           OR NEW.new_water <> OLD.new_water
           OR NEW.water_rate <> OLD.water_rate
           OR NEW.service_fee <> OLD.service_fee
           OR NEW.electric_cost <> OLD.electric_cost
           OR NEW.water_cost <> OLD.water_cost
           OR NEW.total_amount <> OLD.total_amount THEN
            RAISE EXCEPTION 'Paid invoice % billing fields are immutable', OLD.id;
        END IF;
    END IF;

    RETURN NEW;
END;
$$ LANGUAGE plpgsql;

DROP TRIGGER IF EXISTS trg_protect_paid_invoice ON invoices;
CREATE TRIGGER trg_protect_paid_invoice
    BEFORE UPDATE OR DELETE ON invoices
    FOR EACH ROW EXECUTE FUNCTION protect_paid_invoice();

CREATE OR REPLACE FUNCTION forbid_audit_change() RETURNS trigger AS $$
BEGIN
    RAISE EXCEPTION 'audit_logs is append-only';
END;
$$ LANGUAGE plpgsql;

DROP TRIGGER IF EXISTS trg_audit_append_only ON audit_logs;
CREATE TRIGGER trg_audit_append_only
    BEFORE UPDATE OR DELETE ON audit_logs
    FOR EACH ROW EXECUTE FUNCTION forbid_audit_change();
