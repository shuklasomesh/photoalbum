-- M0: identity, consent and instrumentation tables.
-- Phone numbers are NEVER stored in plaintext: only an HMAC-SHA256 (server secret).
-- pgvector is intentionally not enabled yet; it arrives with the M3 migration.

CREATE TABLE users (
    id            UUID PRIMARY KEY,
    phone_hash    TEXT        NOT NULL UNIQUE,
    adult_attested_at TIMESTAMPTZ NOT NULL,
    created_at    TIMESTAMPTZ NOT NULL DEFAULT now(),
    deleted_at    TIMESTAMPTZ
);

CREATE TABLE otp_challenges (
    id          UUID PRIMARY KEY,
    phone_hash  TEXT        NOT NULL,
    code_hash   TEXT        NOT NULL,
    attempts    INT         NOT NULL DEFAULT 0,
    expires_at  TIMESTAMPTZ NOT NULL,
    consumed_at TIMESTAMPTZ,
    created_at  TIMESTAMPTZ NOT NULL DEFAULT now()
);
CREATE INDEX idx_otp_phone_created ON otp_challenges (phone_hash, created_at DESC);

CREATE TABLE sessions (
    id          UUID PRIMARY KEY,
    user_id     UUID        NOT NULL REFERENCES users (id) ON DELETE CASCADE,
    token_hash  TEXT        NOT NULL UNIQUE,
    expires_at  TIMESTAMPTZ NOT NULL,
    revoked_at  TIMESTAMPTZ,
    created_at  TIMESTAMPTZ NOT NULL DEFAULT now()
);

-- Uploader / account attestation log (DPDP). album_id gets a FK in M1.
CREATE TABLE consents (
    id           UUID PRIMARY KEY,
    subject_ref  TEXT        NOT NULL,
    album_id     UUID,
    kind         TEXT        NOT NULL,
    text_version TEXT        NOT NULL,
    attested_at  TIMESTAMPTZ NOT NULL DEFAULT now(),
    ip_hash      TEXT
);

-- First-party instrumentation (no third-party analytics SDKs).
CREATE TABLE events (
    id        BIGSERIAL PRIMARY KEY,
    name      TEXT        NOT NULL,
    album_id  UUID,
    actor_ref TEXT,
    props     JSONB       NOT NULL DEFAULT '{}'::jsonb,
    at        TIMESTAMPTZ NOT NULL DEFAULT now()
);
CREATE INDEX idx_events_name_at ON events (name, at);
