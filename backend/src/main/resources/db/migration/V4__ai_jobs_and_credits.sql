-- M4: async AI jobs (idempotent, retried, dead-lettered) and an append-only credit ledger.
CREATE TABLE ai_jobs (
    id              UUID PRIMARY KEY,
    idempotency_key TEXT        NOT NULL,
    user_id         UUID        NOT NULL REFERENCES users (id) ON DELETE CASCADE,
    asset_id        UUID        NOT NULL REFERENCES assets (id) ON DELETE CASCADE,
    task            TEXT        NOT NULL CHECK (task IN ('remove', 'cutout')),
    provider        TEXT,
    model           TEXT,
    status          TEXT        NOT NULL CHECK (status IN ('queued', 'running', 'succeeded', 'failed', 'dead')),
    attempts        INT         NOT NULL DEFAULT 0,
    next_attempt_at TIMESTAMPTZ NOT NULL DEFAULT now(),
    input_sha       TEXT        NOT NULL,
    mask_key        TEXT,
    output_sha      TEXT,
    output_mime     TEXT,
    credits         INT         NOT NULL,
    cost_micros     BIGINT,
    duration_ms     INT,
    faces_detected  INT,
    error_code      TEXT,
    error_message   TEXT,
    created_at      TIMESTAMPTZ NOT NULL DEFAULT now(),
    finished_at     TIMESTAMPTZ,
    UNIQUE (user_id, idempotency_key)
);
CREATE INDEX idx_ai_jobs_queue ON ai_jobs (status, next_attempt_at) WHERE status IN ('queued', 'running');

CREATE TABLE credit_ledger (
    id         BIGSERIAL PRIMARY KEY,
    user_id    UUID        NOT NULL REFERENCES users (id) ON DELETE CASCADE,
    kind       TEXT        NOT NULL CHECK (kind IN ('grant', 'reserve', 'commit', 'refund')),
    amount     INT         NOT NULL,
    job_id     UUID        REFERENCES ai_jobs (id) ON DELETE SET NULL,
    note       TEXT,
    created_at TIMESTAMPTZ NOT NULL DEFAULT now()
);
CREATE INDEX idx_ledger_user ON credit_ledger (user_id);
-- One reserve / one settlement per job, enforced by the database.
CREATE UNIQUE INDEX uq_ledger_job_kind ON credit_ledger (job_id, kind) WHERE job_id IS NOT NULL;

-- Append-only: history can never be rewritten (user deletion cascades are still allowed).
CREATE FUNCTION credit_ledger_immutable() RETURNS trigger AS $$
BEGIN
  IF TG_OP = 'UPDATE' AND NEW.job_id IS NULL AND OLD.job_id IS NOT NULL
     AND NEW.user_id = OLD.user_id AND NEW.kind = OLD.kind AND NEW.amount = OLD.amount THEN
    RETURN NEW; -- ON DELETE SET NULL from ai_jobs
  END IF;
  RAISE EXCEPTION 'credit_ledger is append-only';
END $$ LANGUAGE plpgsql;
CREATE TRIGGER trg_ledger_no_update BEFORE UPDATE ON credit_ledger FOR EACH ROW EXECUTE FUNCTION credit_ledger_immutable();
CREATE TRIGGER trg_ledger_no_delete BEFORE DELETE ON credit_ledger FOR EACH ROW
  WHEN (pg_trigger_depth() = 0) EXECUTE FUNCTION credit_ledger_immutable();
