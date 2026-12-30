-- Everything is created in the current schema, so several stores can share a database.

-- Catalog: descriptions may be updated, identities may not (the store enforces this).

CREATE TABLE sources (
    id text PRIMARY KEY,
    code text NOT NULL,
    name text NOT NULL,
    url text
);

CREATE TABLE datasets (
    id text PRIMARY KEY,
    code text NOT NULL,
    title text NOT NULL,
    publisher_id text NOT NULL REFERENCES sources,
    url text,
    license text
);

CREATE TABLE distributions (
    id text PRIMARY KEY,
    dataset_id text NOT NULL REFERENCES datasets,
    title text NOT NULL,
    url text,
    UNIQUE (id, dataset_id)
);

CREATE TABLE methodologies (
    id text PRIMARY KEY,
    title text NOT NULL,
    summary text,
    url text,
    effective_from date,
    effective_to date
);

CREATE TABLE indicators (
    id text PRIMARY KEY,
    code text NOT NULL,
    name text NOT NULL,
    producer_id text NOT NULL REFERENCES sources,
    description text
);

CREATE TABLE indicator_methodologies (
    indicator_id text NOT NULL REFERENCES indicators,
    position int NOT NULL,
    methodology_id text NOT NULL REFERENCES methodologies,
    PRIMARY KEY (indicator_id, position)
);

CREATE TABLE series (
    id text PRIMARY KEY,
    external_code text NOT NULL,
    title text NOT NULL,
    indicator_id text NOT NULL REFERENCES indicators,
    dataset_id text NOT NULL REFERENCES datasets,
    frequency text NOT NULL,
    transformation text NOT NULL,
    unit_code text NOT NULL,
    unit_name text NOT NULL,
    unit_symbol text NOT NULL
);

CREATE TABLE series_dimensions (
    series_id text NOT NULL REFERENCES series,
    position int NOT NULL,
    dimension text NOT NULL,
    scheme text NOT NULL,
    code text NOT NULL,
    label text NOT NULL,
    PRIMARY KEY (series_id, position)
);

-- Retrieval

CREATE TABLE retrievals (
    id text PRIMARY KEY,
    dataset_id text NOT NULL,
    distribution_id text NOT NULL,
    retrieved_at timestamptz NOT NULL,
    request_url text NOT NULL,
    request_key text NOT NULL,
    content_sha256 text NOT NULL,
    content_type text,
    byte_count bigint,
    retained boolean NOT NULL,
    FOREIGN KEY (distribution_id, dataset_id) REFERENCES distributions (id, dataset_id)
);
CREATE INDEX ON retrievals (request_key, retrieved_at);

CREATE TABLE retrieval_groups (
    position bigint GENERATED ALWAYS AS IDENTITY,
    id text PRIMARY KEY,
    dataset_id text NOT NULL,
    distribution_id text NOT NULL,
    service_id text NOT NULL,
    series_ids text[] NOT NULL,
    from_date date NOT NULL,
    to_date date NOT NULL,
    captured_at timestamptz NOT NULL,
    FOREIGN KEY (distribution_id, dataset_id) REFERENCES distributions (id, dataset_id)
);
CREATE INDEX ON retrieval_groups (dataset_id, captured_at);

CREATE TABLE retrieval_group_members (
    group_id text NOT NULL REFERENCES retrieval_groups,
    position int NOT NULL,
    retrieval_id text NOT NULL REFERENCES retrievals,
    PRIMARY KEY (group_id, position)
);
CREATE INDEX ON retrieval_group_members (retrieval_id);

-- The log. Every row belongs to a commit and is never changed: see the triggers at the end.

-- Writers lock this row, so sequence order is also the order in which commits become visible.
CREATE TABLE log_head (
    only_row boolean PRIMARY KEY DEFAULT true CHECK (only_row),
    sequence bigint NOT NULL,
    recorded_at timestamptz
);
INSERT INTO log_head (sequence) VALUES (0);

CREATE TABLE commits (
    sequence bigint PRIMARY KEY,
    id text NOT NULL UNIQUE,
    dataset_id text NOT NULL REFERENCES datasets,
    recorded_at timestamptz NOT NULL UNIQUE,
    service_id text NOT NULL,
    parser_version text NOT NULL,
    execution_id text,
    group_id text REFERENCES retrieval_groups
);
CREATE INDEX ON commits (dataset_id, sequence);
CREATE INDEX ON commits (group_id);

-- One row per period. start_at is -infinity unless the period is sub-daily.
CREATE TABLE observations (
    series_id text NOT NULL REFERENCES series,
    period_start date NOT NULL,
    start_at timestamptz NOT NULL,
    period_end date NOT NULL,
    end_at timestamptz,
    PRIMARY KEY (series_id, period_start, start_at),
    CHECK (period_end >= period_start),
    CHECK ((start_at = '-infinity') = (end_at IS NULL))
);

CREATE TABLE revisions (
    id text PRIMARY KEY,
    sequence bigint NOT NULL REFERENCES commits,
    position int NOT NULL,
    series_id text NOT NULL,
    period_start date NOT NULL,
    start_at timestamptz NOT NULL,
    value numeric,
    kind text NOT NULL,
    stage text NOT NULL,
    missing_reason text,
    FOREIGN KEY (series_id, period_start, start_at) REFERENCES observations,
    CHECK ((value IS NULL) = (kind = 'MISSING')),
    CHECK ((missing_reason IS NOT NULL) = (kind = 'MISSING'))
);
CREATE INDEX ON revisions (series_id, period_start, start_at);

-- Holds the evidence a revision was recorded with, and evidence added by later commits.
CREATE TABLE evidence (
    sequence bigint NOT NULL REFERENCES commits,
    position int NOT NULL,
    revision_id text NOT NULL REFERENCES revisions,
    retrieval_id text NOT NULL REFERENCES retrievals,
    claim text NOT NULL,
    locator text,
    claim_date date,
    refers_to text,
    PRIMARY KEY (sequence, position)
);
CREATE INDEX ON evidence (revision_id);

CREATE TABLE retractions (
    revision_id text PRIMARY KEY REFERENCES revisions,
    sequence bigint NOT NULL REFERENCES commits,
    reason text NOT NULL
);

CREATE TABLE checks (
    sequence bigint NOT NULL REFERENCES commits,
    position int NOT NULL,
    series_id text NOT NULL REFERENCES series,
    distribution_id text NOT NULL REFERENCES distributions,
    from_date date NOT NULL,
    to_date date NOT NULL,
    checked_at timestamptz NOT NULL,
    retrieval_ids text[] NOT NULL,
    except_dates date[] NOT NULL,
    PRIMARY KEY (sequence, position)
);
CREATE INDEX ON checks (series_id);

CREATE TABLE dataset_interpretations (
    sequence bigint PRIMARY KEY REFERENCES commits,
    dataset_id text NOT NULL REFERENCES datasets,
    modification_date_meaning text NOT NULL
);

CREATE TABLE notices (
    sequence bigint NOT NULL REFERENCES commits,
    position int NOT NULL,
    series_id text NOT NULL REFERENCES series,
    period_start date NOT NULL,
    retrieval_id text NOT NULL REFERENCES retrievals,
    locator text,
    published_on date,
    modified_on date,
    PRIMARY KEY (sequence, position)
);
CREATE INDEX ON notices (series_id);

-- series_id has no foreign key: a finding may be about a series we do not know.
CREATE TABLE findings (
    sequence bigint NOT NULL REFERENCES commits,
    position int NOT NULL,
    dataset_id text NOT NULL REFERENCES datasets,
    rule_id text NOT NULL,
    dimension text NOT NULL,
    severity text NOT NULL,
    message text NOT NULL,
    series_id text,
    period_start date,
    evidence_retrievals text[] NOT NULL,
    evidence_locators text[] NOT NULL,
    PRIMARY KEY (sequence, position)
);
CREATE INDEX ON findings (dataset_id, sequence);

CREATE TABLE quarantine (
    sequence bigint NOT NULL REFERENCES commits,
    position int NOT NULL,
    dataset_id text NOT NULL REFERENCES datasets,
    series_id text,
    period_start date,
    content text NOT NULL,
    reasons text[] NOT NULL,
    evidence_retrievals text[] NOT NULL,
    evidence_locators text[] NOT NULL,
    PRIMARY KEY (sequence, position)
);
CREATE INDEX ON quarantine (dataset_id, sequence);

CREATE TABLE cursors (
    distribution_id text NOT NULL REFERENCES distributions,
    sequence bigint NOT NULL REFERENCES commits,
    cursor text NOT NULL,
    PRIMARY KEY (distribution_id, sequence)
);

-- Operations

CREATE TABLE attempts (
    position bigint GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
    dataset_id text NOT NULL REFERENCES datasets,
    distribution_id text NOT NULL REFERENCES distributions,
    series_ids text[] NOT NULL,
    from_date date NOT NULL,
    to_date date NOT NULL,
    attempted_at timestamptz NOT NULL,
    outcome text NOT NULL,
    service_version text NOT NULL,
    message text,
    retry_at timestamptz
);
CREATE INDEX ON attempts (dataset_id, position);

CREATE TABLE executions (
    id text PRIMARY KEY,
    service_id text NOT NULL,
    trigger text NOT NULL,
    started_at timestamptz NOT NULL,
    finished_at timestamptz,
    outcome text,
    requested text[] NOT NULL,
    count_names text[] NOT NULL,
    count_values int[] NOT NULL,
    missing text[] NOT NULL,
    condition_series text[] NOT NULL,
    conditions text[] NOT NULL,
    CHECK ((finished_at IS NULL) = (outcome IS NULL))
);
CREATE INDEX ON executions (started_at);

CREATE FUNCTION reject_change() RETURNS trigger LANGUAGE plpgsql AS $$
BEGIN
    RAISE EXCEPTION '% is append-only', TG_TABLE_NAME;
END
$$;

DO $$
DECLARE
    name text;
BEGIN
    FOREACH name IN ARRAY ARRAY[
        'retrievals', 'retrieval_groups', 'retrieval_group_members', 'commits', 'observations', 'revisions',
        'evidence', 'retractions', 'checks', 'dataset_interpretations', 'notices', 'findings', 'quarantine',
        'cursors', 'attempts'
    ] LOOP
        EXECUTE format(
            'CREATE TRIGGER append_only BEFORE UPDATE OR DELETE OR TRUNCATE ON %I '
            'FOR EACH STATEMENT EXECUTE FUNCTION reject_change()', name);
    END LOOP;
END
$$;
