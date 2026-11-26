-- M3: per-photo analysis (pgvector) and album drafts. Faces/eyes are COUNTS only; no identity data.
CREATE EXTENSION IF NOT EXISTS vector;

CREATE TABLE asset_analysis (
    asset_id        UUID PRIMARY KEY REFERENCES assets (id) ON DELETE CASCADE,
    status          TEXT        NOT NULL CHECK (status IN ('pending', 'running', 'done', 'failed')),
    attempts        INT         NOT NULL DEFAULT 0,
    next_attempt_at TIMESTAMPTZ NOT NULL DEFAULT now(),
    embedding       vector(768),
    phash           BIGINT,
    sharpness       REAL,
    face_sharpness  REAL,
    brightness      REAL,
    clipped_dark    REAL,
    clipped_bright  REAL,
    faces           INT,
    eyes_checked    INT,
    eyes_closed     INT,
    aesthetic       REAL,
    moments         JSONB,
    palette         JSONB,
    model           TEXT,
    duration_ms     INT,
    error           TEXT,
    analyzed_at     TIMESTAMPTZ
);
CREATE INDEX idx_analysis_queue ON asset_analysis (status, next_attempt_at) WHERE status IN ('pending', 'running');
CREATE INDEX idx_analysis_embedding ON asset_analysis USING hnsw (embedding vector_cosine_ops);

CREATE TABLE curation_drafts (
    album_id    UUID PRIMARY KEY REFERENCES albums (id) ON DELETE CASCADE,
    status      TEXT        NOT NULL CHECK (status IN ('draft', 'accepted')),
    version     INT         NOT NULL DEFAULT 1,
    algorithm   TEXT        NOT NULL,
    draft       JSONB       NOT NULL,
    created_at  TIMESTAMPTZ NOT NULL DEFAULT now(),
    updated_at  TIMESTAMPTZ NOT NULL DEFAULT now(),
    accepted_at TIMESTAMPTZ
);

-- Host corrections are inputs to every regeneration (and the main signal for evaluation).
CREATE TABLE curation_overrides (
    album_id   UUID        NOT NULL REFERENCES albums (id) ON DELETE CASCADE,
    asset_id   UUID        NOT NULL REFERENCES assets (id) ON DELETE CASCADE,
    action     TEXT        NOT NULL CHECK (action IN ('include', 'exclude')),
    created_at TIMESTAMPTZ NOT NULL DEFAULT now(),
    PRIMARY KEY (album_id, asset_id)
);
