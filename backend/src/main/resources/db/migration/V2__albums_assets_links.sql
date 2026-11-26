-- M1: albums, share links, assets (content-addressed originals) and derivatives (proxies).

CREATE TABLE albums (
    id          UUID PRIMARY KEY,
    owner_id    UUID        NOT NULL REFERENCES users (id) ON DELETE CASCADE,
    title       TEXT        NOT NULL,
    event_type  TEXT        NOT NULL,
    created_at  TIMESTAMPTZ NOT NULL DEFAULT now(),
    expires_at  TIMESTAMPTZ NOT NULL,
    deleted_at  TIMESTAMPTZ
);
CREATE INDEX idx_albums_owner ON albums (owner_id) WHERE deleted_at IS NULL;

-- The share token is derived (HMAC of the link id), so it is never stored and can be re-shown to the owner.
CREATE TABLE share_links (
    id          UUID PRIMARY KEY,
    album_id    UUID        NOT NULL REFERENCES albums (id) ON DELETE CASCADE,
    kind        TEXT        NOT NULL CHECK (kind IN ('contribute', 'receive')),
    created_at  TIMESTAMPTZ NOT NULL DEFAULT now(),
    expires_at  TIMESTAMPTZ,
    revoked_at  TIMESTAMPTZ
);
CREATE INDEX idx_links_album ON share_links (album_id);

CREATE TABLE assets (
    id            UUID PRIMARY KEY,
    album_id      UUID        NOT NULL REFERENCES albums (id) ON DELETE CASCADE,
    sha256        TEXT        NOT NULL,
    mime          TEXT        NOT NULL,
    bytes         BIGINT      NOT NULL,
    width         INT,
    height        INT,
    taken_at      TIMESTAMPTZ,
    uploader_kind TEXT        NOT NULL CHECK (uploader_kind IN ('owner', 'guest')),
    guest_id      TEXT,
    proxy_status  TEXT        NOT NULL DEFAULT 'pending' CHECK (proxy_status IN ('pending', 'ready', 'failed')),
    created_at    TIMESTAMPTZ NOT NULL DEFAULT now(),
    deleted_at    TIMESTAMPTZ
);
-- Exact duplicates within an album are collapsed (idempotent re-upload).
CREATE UNIQUE INDEX uq_assets_album_sha ON assets (album_id, sha256) WHERE deleted_at IS NULL;
CREATE INDEX idx_assets_album_created ON assets (album_id, created_at);

CREATE TABLE derivatives (
    id         UUID PRIMARY KEY,
    asset_id   UUID        NOT NULL REFERENCES assets (id) ON DELETE CASCADE,
    kind       TEXT        NOT NULL CHECK (kind IN ('thumb', 'view')),
    blob_key   TEXT        NOT NULL,
    bytes      BIGINT      NOT NULL,
    created_at TIMESTAMPTZ NOT NULL DEFAULT now(),
    UNIQUE (asset_id, kind)
);

ALTER TABLE consents ADD CONSTRAINT fk_consents_album FOREIGN KEY (album_id) REFERENCES albums (id) ON DELETE CASCADE;
CREATE UNIQUE INDEX uq_consent_uploader ON consents (subject_ref, album_id, kind) WHERE kind = 'uploader_attestation';
