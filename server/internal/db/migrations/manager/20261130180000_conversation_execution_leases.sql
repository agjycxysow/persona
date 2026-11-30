-- Short, durable execution leases replace the FOR SHARE transaction that used to stay open across a node RPC or a
-- person's approval (#18578). A holder takes a lease in one short transaction, commits (the connection goes back to
-- the pool), calls the node without a transaction, and settles and releases in another short transaction.
--
-- The tables are additive: a build from before ignores them, so the previous binary still runs on this schema.
CREATE TABLE conversation_execution_leases (
    lease_id        text PRIMARY KEY CHECK (length(lease_id) BETWEEN 16 AND 128),
    lease_token     text NOT NULL CHECK (length(lease_token) BETWEEN 16 AND 128),
    logical_machine text NOT NULL,
    logical_session text NOT NULL,
    segment_id      text NOT NULL,
    epoch           bigint NOT NULL CHECK (epoch > 0),
    kind            text NOT NULL CHECK (kind IN ('send', 'control', 'a2a', 'input_drain')),
    purpose         text NOT NULL DEFAULT '' CHECK (length(purpose) <= 128),
    holder_id       text NOT NULL CHECK (length(holder_id) BETWEEN 1 AND 128),
    input_msg_id    text NOT NULL DEFAULT '',
    acquired_at     timestamptz NOT NULL DEFAULT now(),
    expires_at      timestamptz NOT NULL,
    CHECK (expires_at > acquired_at),
    FOREIGN KEY (logical_machine, logical_session) REFERENCES logical_conversations ON DELETE CASCADE
);

CREATE INDEX conversation_execution_leases_active
    ON conversation_execution_leases (logical_machine, logical_session, expires_at);

-- Background sweeps that must run on one manager at a time take a named lease with a short TTL and renew it between
-- checkpoints, instead of holding an advisory transaction lock across node calls.
CREATE TABLE manager_background_leases (
    name        text PRIMARY KEY CHECK (length(name) BETWEEN 1 AND 128),
    holder_id   text NOT NULL CHECK (length(holder_id) BETWEEN 1 AND 128),
    lease_token text NOT NULL CHECK (length(lease_token) BETWEEN 16 AND 128),
    acquired_at timestamptz NOT NULL DEFAULT now(),
    expires_at  timestamptz NOT NULL,
    CHECK (expires_at > acquired_at)
);

-- The fence lives in the database, so it holds for every writer, a manager from before this migration included:
-- while a live lease exists, a new switch or an epoch change fails with lock_not_available (55P03), which every
-- build already reports as "conversation busy", exactly as the old FOR SHARE lock refused FOR UPDATE NOWAIT.
-- Deletion is not fenced: it deletes the conversation row and its leases cascade, so deletion wins and the holder's
-- settlement fails closed. An expired lease never blocks (a crashed holder is taken over after its TTL). Rolling the
-- binary back leaves the table empty, so the triggers allow everything the old build did.
CREATE FUNCTION conversation_execution_lease_fence_epoch() RETURNS trigger LANGUAGE plpgsql AS $$
BEGIN
    IF EXISTS (SELECT 1 FROM conversation_execution_leases
               WHERE logical_machine = NEW.machine_id AND logical_session = NEW.session_id
                 AND expires_at > clock_timestamp()) THEN
        RAISE EXCEPTION 'conversation has a live execution lease' USING ERRCODE = '55P03';
    END IF;
    RETURN NEW;
END $$;

CREATE TRIGGER conversation_execution_lease_fence_epoch
    BEFORE UPDATE OF epoch ON logical_conversations
    FOR EACH ROW WHEN (NEW.epoch IS DISTINCT FROM OLD.epoch)
    EXECUTE FUNCTION conversation_execution_lease_fence_epoch();

CREATE FUNCTION conversation_execution_lease_fence_switch() RETURNS trigger LANGUAGE plpgsql AS $$
BEGIN
    IF EXISTS (SELECT 1 FROM conversation_execution_leases
               WHERE logical_machine = NEW.logical_machine AND logical_session = NEW.logical_session
                 AND expires_at > clock_timestamp()) THEN
        RAISE EXCEPTION 'conversation has a live execution lease' USING ERRCODE = '55P03';
    END IF;
    RETURN NEW;
END $$;

CREATE TRIGGER conversation_execution_lease_fence_switch
    BEFORE INSERT ON conversation_switches
    FOR EACH ROW EXECUTE FUNCTION conversation_execution_lease_fence_switch();
