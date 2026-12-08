-- =====================================================================
-- Schema PostgreSQL – Quản lý phòng trọ (bản an toàn, môn ATBM)
-- =====================================================================

CREATE TABLE users (
    id              BIGSERIAL PRIMARY KEY,
    username        TEXT NOT NULL UNIQUE,
    password_hash   TEXT NOT NULL,                       -- bcrypt cost 12
    full_name       TEXT NOT NULL,
    phone_enc       TEXT,                                -- [YC 2] AES-256-GCM
    phone_bidx      TEXT,                                -- HMAC blind index để tìm theo SĐT
    role            TEXT NOT NULL CHECK (role IN ('LANDLORD','TENANT','SYSADMIN')),
    is_active       BOOLEAN NOT NULL DEFAULT TRUE,
    created_at      TIMESTAMPTZ NOT NULL DEFAULT now()
);

CREATE TABLE login_attempts (                            -- [YC 1] khóa tài khoản khi sai nhiều lần
    username     TEXT PRIMARY KEY,
    fail_count   INT NOT NULL DEFAULT 0,
    lock_count   INT NOT NULL DEFAULT 0,
    locked_until TIMESTAMPTZ
);

CREATE TABLE refresh_tokens (                            -- [YC 1] chỉ lưu SHA-256 của refresh token
    token_hash  TEXT PRIMARY KEY,
    user_id     BIGINT NOT NULL REFERENCES users(id) ON DELETE CASCADE,
    family_id   UUID NOT NULL,
    expires_at  TIMESTAMPTZ NOT NULL,
    revoked_at  TIMESTAMPTZ,
    created_at  TIMESTAMPTZ NOT NULL DEFAULT now()
);
CREATE INDEX ON refresh_tokens(family_id);

CREATE TABLE buildings (
    id        BIGSERIAL PRIMARY KEY,
    owner_id  BIGINT NOT NULL REFERENCES users(id),      -- chủ trọ sở hữu -> dùng để kiểm tra IDOR
    name      TEXT NOT NULL,
    address   TEXT
);

CREATE TABLE building_rates (                            -- [YC 3] đơn giá bậc thang do chủ trọ cấu hình
    building_id     BIGINT PRIMARY KEY REFERENCES buildings(id),
    electric_tiers  TEXT NOT NULL DEFAULT '-:3500',      -- VD: '50:1984,100:2050,200:2380,-:2998'
    water_tiers     TEXT NOT NULL DEFAULT '-:15000',
    service_fee     BIGINT NOT NULL DEFAULT 100000 CHECK (service_fee >= 0)
);

CREATE TABLE rooms (
    id           BIGSERIAL PRIMARY KEY,
    building_id  BIGINT NOT NULL REFERENCES buildings(id),
    name         TEXT NOT NULL,
    price        BIGINT NOT NULL CHECK (price > 0),
    area         NUMERIC(6,2),
    description  TEXT
);

CREATE TABLE tenants_profile (                           -- [YC 2] dữ liệu định danh khách thuê
    id                BIGSERIAL PRIMARY KEY,
    user_id           BIGINT UNIQUE REFERENCES users(id),
    full_name         TEXT NOT NULL,
    id_card_enc       TEXT NOT NULL,                     -- CCCD: AES-256-GCM, AAD = 'tenants_profile.id_card:<id>'
    id_card_bidx      TEXT NOT NULL UNIQUE,              -- HMAC-SHA256 để tra trùng CCCD
    bank_account_enc  TEXT,                              -- STK ngân hàng: AES-256-GCM
    id_card_photo_key TEXT                               -- object key trên bucket PRIVATE (không phải URL)
);

CREATE TABLE contracts (
    id              BIGSERIAL PRIMARY KEY,
    room_id         BIGINT NOT NULL REFERENCES rooms(id),
    tenant_user_id  BIGINT NOT NULL REFERENCES users(id),
    start_date      DATE NOT NULL,
    end_date        DATE,
    deposit         BIGINT NOT NULL DEFAULT 0,
    status          TEXT NOT NULL CHECK (status IN ('ACTIVE','ENDED'))
);
CREATE INDEX ON contracts(room_id, tenant_user_id, status);

CREATE TABLE invoices (
    id                 BIGSERIAL PRIMARY KEY,
    room_id            BIGINT NOT NULL REFERENCES rooms(id),
    period             CHAR(7) NOT NULL,                 -- 'yyyy-MM'
    old_electric       BIGINT NOT NULL, new_electric BIGINT NOT NULL CHECK (new_electric >= old_electric),
    old_water          BIGINT NOT NULL, new_water    BIGINT NOT NULL CHECK (new_water >= old_water),
    electric_cost      BIGINT NOT NULL, water_cost   BIGINT NOT NULL,
    room_price         BIGINT NOT NULL, service_fee  BIGINT NOT NULL,
    total              BIGINT NOT NULL CHECK (total = room_price + service_fee + electric_cost + water_cost),
    electric_tiers     TEXT NOT NULL, water_tiers TEXT NOT NULL,   -- đơn giá "chốt" tại thời điểm lập
    status             TEXT NOT NULL DEFAULT 'UNPAID' CHECK (status IN ('UNPAID','PAID')),
    payment_method     TEXT CHECK (payment_method IN ('MANUAL_CASH','GATEWAY_WEBHOOK')),
    payment_txn_id     TEXT,
    paid_at            TIMESTAMPTZ,
    paid_confirmed_by  BIGINT REFERENCES users(id),
    electric_photo_key TEXT NOT NULL, water_photo_key TEXT NOT NULL,
    created_by         BIGINT NOT NULL REFERENCES users(id),
    created_at         TIMESTAMPTZ NOT NULL DEFAULT now(),
    updated_at         TIMESTAMPTZ,
    UNIQUE (room_id, period)
);

-- Hóa đơn đã thanh toán là bất biến: chặn mọi UPDATE/DELETE ở tầng DB
CREATE FUNCTION forbid_paid_invoice_change() RETURNS trigger AS $$
BEGIN
  IF OLD.status = 'PAID' THEN
    RAISE EXCEPTION 'Paid invoice % is immutable', OLD.id;
  END IF;
  RETURN CASE WHEN TG_OP = 'DELETE' THEN OLD ELSE NEW END;
END $$ LANGUAGE plpgsql;
CREATE TRIGGER trg_paid_invoice_immutable BEFORE UPDATE OR DELETE ON invoices
  FOR EACH ROW EXECUTE FUNCTION forbid_paid_invoice_change();

CREATE TABLE payment_transactions (                      -- [YC 3] idempotency cho webhook
    transaction_id TEXT PRIMARY KEY,
    invoice_id     BIGINT NOT NULL REFERENCES invoices(id),
    amount         BIGINT NOT NULL,
    status         TEXT NOT NULL,
    raw_payload    JSONB NOT NULL,
    received_at    TIMESTAMPTZ NOT NULL DEFAULT now()
);

CREATE TABLE audit_logs (                                -- [YC 3] nhật ký kiểm toán append-only
    id          BIGSERIAL PRIMARY KEY,
    actor_id    BIGINT,                                  -- NULL = hệ thống / cổng thanh toán
    action      TEXT NOT NULL,
    entity      TEXT NOT NULL,
    entity_id   BIGINT,
    old_value   JSONB,
    new_value   JSONB,
    reason      TEXT,
    ip          INET,
    created_at  TIMESTAMPTZ NOT NULL DEFAULT now()
);
CREATE FUNCTION forbid_audit_change() RETURNS trigger AS $$
BEGIN RAISE EXCEPTION 'audit_logs is append-only'; END $$ LANGUAGE plpgsql;
CREATE TRIGGER trg_audit_append_only BEFORE UPDATE OR DELETE ON audit_logs
  FOR EACH ROW EXECUTE FUNCTION forbid_audit_change();

-- Phân quyền DB theo nguyên tắc đặc quyền tối thiểu: user của ứng dụng không phải owner schema
-- CREATE ROLE qlpt_app LOGIN PASSWORD '<từ secret manager>';
-- GRANT SELECT, INSERT, UPDATE, DELETE ON ALL TABLES IN SCHEMA public TO qlpt_app;
-- REVOKE UPDATE, DELETE, TRUNCATE ON audit_logs FROM qlpt_app;
-- GRANT USAGE ON ALL SEQUENCES IN SCHEMA public TO qlpt_app;
