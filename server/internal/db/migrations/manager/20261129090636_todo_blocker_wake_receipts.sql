ALTER TABLE todo_blockers ADD COLUMN wake_pending boolean NOT NULL DEFAULT false;

CREATE INDEX todo_blockers_pending_wake_idx ON todo_blockers (todo_id, resolved_at DESC, id DESC)
    WHERE wake_pending AND state <> 'active';
