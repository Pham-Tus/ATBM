-- =====================================================================
-- Schema PostgreSQL 16 – Smart Nhà Trọ (ATBM Client–Server Architecture)
-- Tương thích H2 (MODE=PostgreSQL) cho phần DDL chuẩn bên trên.
-- =====================================================================

CREATE TABLE IF NOT EXISTS users (
    id                   BIGSERIAL PRIMARY KEY,
    username             TEXT NOT NULL UNIQUE,
    password_hash        TEXT NOT NULL,
    full_name            TEXT NOT NULL,
    phone                TEXT NOT NULL,
    phone_norm           TEXT NOT NULL,
    role                 TEXT NOT NULL CHECK (role IN ('ADMIN', 'LANDLORD', 'TENANT')),
    room_id              BIGINT,
    is_active            BOOLEAN NOT NULL DEFAULT TRUE,
    must_change_password BOOLEAN NOT NULL DEFAULT FALSE,
    created_at           TIMESTAMP WITH TIME ZONE NOT NULL DEFAULT now()
);
CREATE INDEX IF NOT EXISTS idx_users_phone_norm ON users(phone_norm);
CREATE INDEX IF NOT EXISTS idx_users_room_id ON users(room_id);
CREATE INDEX IF NOT EXISTS idx_users_role ON users(role);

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
    billing_day    INT NOT NULL DEFAULT 1 CHECK (billing_day BETWEEN 1 AND 28),
    auto_generate_invoices BOOLEAN NOT NULL DEFAULT TRUE,
    bank_name      TEXT NOT NULL DEFAULT '',
    bank_account_number TEXT NOT NULL DEFAULT '',
    bank_account_name TEXT NOT NULL DEFAULT '',
    bank_bin       TEXT NOT NULL DEFAULT '',
    created_at     TIMESTAMP WITH TIME ZONE NOT NULL DEFAULT now(),
    UNIQUE (landlord_id, name)
);
CREATE INDEX IF NOT EXISTS idx_boarding_houses_landlord ON boarding_houses(landlord_id);

CREATE TABLE IF NOT EXISTS rooms (
    id          BIGSERIAL PRIMARY KEY,
    house_id    BIGINT NOT NULL REFERENCES boarding_houses(id) ON DELETE RESTRICT,
    name        TEXT NOT NULL,
    price       BIGINT NOT NULL CHECK (price > 0),
    area        DOUBLE PRECISION NOT NULL CHECK (area >= 0),
    status      INT NOT NULL DEFAULT 0 CHECK (status IN (0, 1)),
    description TEXT NOT NULL DEFAULT '',
    UNIQUE (house_id, name)
);
CREATE INDEX IF NOT EXISTS idx_rooms_house_id ON rooms(house_id);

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
    user_id        BIGINT REFERENCES users(id) ON DELETE SET NULL,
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
CREATE INDEX IF NOT EXISTS idx_tenants_room_id ON tenants(room_id);
CREATE INDEX IF NOT EXISTS idx_tenants_user_id ON tenants(user_id);
CREATE INDEX IF NOT EXISTS idx_tenants_phone_norm ON tenants(phone_norm);
CREATE INDEX IF NOT EXISTS idx_tenants_id_card_bidx ON tenants(id_card_bidx);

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

CREATE TABLE IF NOT EXISTS settings (
    id             INT DEFAULT 1 PRIMARY KEY CHECK (id = 1),
    electric_rate  BIGINT NOT NULL DEFAULT 3500 CHECK (electric_rate >= 0),
    water_rate     BIGINT NOT NULL DEFAULT 15000 CHECK (water_rate >= 0),
    service_fee    BIGINT NOT NULL DEFAULT 100000 CHECK (service_fee >= 0),
    landlord_phone TEXT NOT NULL DEFAULT '0909888999',
    electric_tiers TEXT NOT NULL DEFAULT '',
    water_tiers    TEXT NOT NULL DEFAULT ''
);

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
    status             TEXT NOT NULL DEFAULT 'PUBLISHED' CHECK (status IN ('DRAFT', 'PUBLISHED')),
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

CREATE TABLE IF NOT EXISTS chat_threads (
    id             BIGSERIAL PRIMARY KEY,
    house_id       BIGINT NOT NULL REFERENCES boarding_houses(id) ON DELETE CASCADE,
    room_id        BIGINT NOT NULL REFERENCES rooms(id) ON DELETE CASCADE,
    landlord_id    BIGINT NOT NULL REFERENCES users(id) ON DELETE CASCADE,
    tenant_user_id BIGINT NOT NULL REFERENCES users(id) ON DELETE CASCADE,
    updated_at     TIMESTAMP WITH TIME ZONE NOT NULL DEFAULT now(),
    created_at     TIMESTAMP WITH TIME ZONE NOT NULL DEFAULT now(),
    UNIQUE (room_id, tenant_user_id)
);
CREATE INDEX IF NOT EXISTS idx_chat_threads_landlord ON chat_threads(landlord_id, updated_at DESC);
CREATE INDEX IF NOT EXISTS idx_chat_threads_tenant ON chat_threads(tenant_user_id, updated_at DESC);

CREATE TABLE IF NOT EXISTS chat_messages (
    id           BIGSERIAL PRIMARY KEY,
    thread_id    BIGINT NOT NULL REFERENCES chat_threads(id) ON DELETE CASCADE,
    sender_id    BIGINT NOT NULL REFERENCES users(id) ON DELETE CASCADE,
    sender_role  TEXT NOT NULL CHECK (sender_role IN ('LANDLORD', 'TENANT')),
    message_type TEXT NOT NULL DEFAULT 'TEXT' CHECK (message_type IN ('TEXT', 'INVOICE_REMINDER', 'ISSUE_REPORT')),
    content      TEXT NOT NULL,
    is_read      BOOLEAN NOT NULL DEFAULT FALSE,
    created_at   TIMESTAMP WITH TIME ZONE NOT NULL DEFAULT now()
);
CREATE INDEX IF NOT EXISTS idx_chat_messages_thread ON chat_messages(thread_id, id ASC);

-- === POSTGRESQL_TRIGGERS_START ===

CREATE OR REPLACE FUNCTION protect_paid_invoice() RETURNS trigger AS $$
BEGIN
    IF TG_OP = 'DELETE' THEN
        IF OLD.is_paid = TRUE THEN
            RAISE EXCEPTION 'Paid invoice % cannot be deleted', OLD.id;
        END IF;
        RETURN OLD;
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
