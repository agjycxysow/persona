-- The Health archive (docs/assistant/health-archive.md, #18136): every HealthKit sample the owner's iPhone backs up,
-- one row per HealthKit UUID, kept as HealthKit gave it. Only additions: rerunning this file changes nothing, and a
-- transaction that runs it and rolls back leaves no trace.
CREATE SEQUENCE IF NOT EXISTS health_archive_seq;

-- One install of the app on one phone; a reinstall is a new stream.
CREATE TABLE IF NOT EXISTS health_archive_streams (
    id            text PRIMARY KEY CHECK (length(id) BETWEEN 1 AND 64),
    device_model  text NOT NULL DEFAULT '',
    os_version    text NOT NULL DEFAULT '',
    app_version   text NOT NULL DEFAULT '',
    time_zone     text NOT NULL DEFAULT '',
    created_at    timestamptz NOT NULL DEFAULT now(),
    last_batch_at timestamptz
);

-- HKSourceRevision, stored once (digest of its fields).
CREATE TABLE IF NOT EXISTS health_archive_sources (
    id        bigserial PRIMARY KEY,
    digest    bytea NOT NULL UNIQUE,
    bundle_id text NOT NULL,
    name      text NOT NULL,
    version   text NOT NULL
);

-- HKDevice with the source revision's product type, stored once.
CREATE TABLE IF NOT EXISTS health_archive_devices (
    id           bigserial PRIMARY KEY,
    digest       bytea NOT NULL UNIQUE,
    name         text NOT NULL,
    model        text NOT NULL,
    hardware     text NOT NULL,
    product_type text NOT NULL
);

-- A sample's latest state or its tombstone. seq takes a new value on every visible change, under the archive's
-- transaction lock, so seq order is commit order. Tombstones are never removed. metadata, extra and associations are
-- json (not jsonb) so the text the phone sent is kept as it was.
CREATE TABLE IF NOT EXISTS health_archive_samples (
    uuid          text PRIMARY KEY CHECK (length(uuid) BETWEEN 1 AND 64),
    seq           bigint NOT NULL,
    revision      integer NOT NULL DEFAULT 1,
    type          text NOT NULL,
    -- The HealthKit class (assistantwire.HealthArchiveSampleKind: quantity, category, workout, correlation,
    -- electrocardiogram, audiogram, heartbeat_series, state_of_mind, or a later class): the contract keeps no allow-list,
    -- so the CHECK is HealthArchiveNameValid's form; '' only on a tombstone for a uuid never uploaded.
    kind          text NOT NULL DEFAULT '' CHECK (kind = '' OR kind ~ '^[A-Za-z][A-Za-z0-9_.]{0,127}$'),
    start_at      timestamptz,
    end_at        timestamptz,
    tz            text NOT NULL DEFAULT '',
    tz_source     text NOT NULL DEFAULT '' CHECK (tz_source IN ('', 'sample', 'stream')),
    value         double precision,
    value_label   text NOT NULL DEFAULT '',
    unit          text NOT NULL DEFAULT '',
    source_id     bigint REFERENCES health_archive_sources (id),
    device_id     bigint REFERENCES health_archive_devices (id),
    metadata      json CHECK (json_typeof(metadata) = 'object'),
    extra         json CHECK (json_typeof(extra) = 'object'),
    associations  json CHECK (json_typeof(associations) = 'array'),
    content_sha   bytea,
    stream_id     text NOT NULL REFERENCES health_archive_streams (id),
    generation    integer NOT NULL DEFAULT 0,
    received_at   timestamptz NOT NULL DEFAULT now(),
    deleted_at    timestamptz,
    delete_reason text NOT NULL DEFAULT '' CHECK (delete_reason IN ('', 'healthkit', 'reconcile'))
);
ALTER SEQUENCE health_archive_seq OWNED BY health_archive_samples.seq;
CREATE UNIQUE INDEX IF NOT EXISTS health_archive_samples_seq ON health_archive_samples (seq);
CREATE INDEX IF NOT EXISTS health_archive_samples_type_time ON health_archive_samples (type, start_at, uuid);
CREATE INDEX IF NOT EXISTS health_archive_samples_round ON health_archive_samples (type, stream_id, generation)
    WHERE deleted_at IS NULL;

-- A batch's answer, so a retry gets it back. Kept 30 days; a later retry is harmless (samples dedupe by uuid).
CREATE TABLE IF NOT EXISTS health_archive_batches (
    batch_id    text PRIMARY KEY CHECK (length(batch_id) BETWEEN 1 AND 64),
    stream_id   text NOT NULL,
    type        text NOT NULL,
    trigger     text NOT NULL DEFAULT '',
    result      jsonb NOT NULL CHECK (jsonb_typeof(result) = 'object'),
    received_at timestamptz NOT NULL DEFAULT now()
);
CREATE INDEX IF NOT EXISTS health_archive_batches_received ON health_archive_batches (received_at);

-- How each type's read stands on each stream.
CREATE TABLE IF NOT EXISTS health_archive_progress (
    stream_id     text NOT NULL REFERENCES health_archive_streams (id),
    type          text NOT NULL,
    -- The type's HealthKit class, in HealthArchiveNameValid's form (see health_archive_samples.kind).
    kind          text NOT NULL DEFAULT '' CHECK (kind = '' OR kind ~ '^[A-Za-z][A-Za-z0-9_.]{0,127}$'),
    phase         text NOT NULL CHECK (phase IN ('backfill', 'incremental')),
    generation    integer NOT NULL DEFAULT 0,
    anchor        text NOT NULL DEFAULT '',
    samples       bigint NOT NULL DEFAULT 0,
    complete_at   timestamptz,
    reconcile     text NOT NULL DEFAULT 'none' CHECK (reconcile IN ('none', 'swept', 'held')),
    last_batch_at timestamptz,
    PRIMARY KEY (stream_id, type)
);
