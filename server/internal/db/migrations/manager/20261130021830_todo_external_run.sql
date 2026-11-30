-- One generic external workflow run may be bound to a to-do (#16160). The binding is additive: to-dos
-- without one keep NULL and read exactly as before. A run belongs to at most one to-do.
ALTER TABLE todos ADD COLUMN IF NOT EXISTS external_run jsonb
    CONSTRAINT todos_external_run_object CHECK (jsonb_typeof(external_run) = 'object');

CREATE UNIQUE INDEX IF NOT EXISTS todos_external_run_identity
    ON todos ((external_run->>'source'), (external_run->>'run_id'))
    WHERE external_run IS NOT NULL;
