-- M2: non-destructive edit graph. Each version is a full op list (snapshot) applied to the immutable
-- original. Versions are never deleted; undo/redo only move the head pointer.
CREATE TABLE edit_versions (
    id         UUID PRIMARY KEY,
    asset_id   UUID        NOT NULL REFERENCES assets (id) ON DELETE CASCADE,
    parent_id  UUID        REFERENCES edit_versions (id) ON DELETE CASCADE,
    ops        JSONB       NOT NULL,
    created_by UUID        NOT NULL REFERENCES users (id) ON DELETE CASCADE,
    created_at TIMESTAMPTZ NOT NULL DEFAULT now(),
    seq        BIGSERIAL
);
CREATE INDEX idx_edit_versions_asset ON edit_versions (asset_id, seq);
CREATE INDEX idx_edit_versions_parent ON edit_versions (parent_id, seq);

-- head_id NULL means "the untouched original".
CREATE TABLE edit_heads (
    asset_id   UUID PRIMARY KEY REFERENCES assets (id) ON DELETE CASCADE,
    head_id    UUID REFERENCES edit_versions (id) ON DELETE CASCADE,
    updated_at TIMESTAMPTZ NOT NULL DEFAULT now()
);
