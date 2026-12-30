-- How an artifact came to be here when no connector planned its request: a file kept before anything can read
-- it, or one that a person or an agent downloaded. One row per such retrieval, never changed.
CREATE TABLE acquisitions (
    retrieval_id text PRIMARY KEY REFERENCES retrievals,
    actor text NOT NULL,
    acquired_at timestamptz NOT NULL,
    source_page text,
    origin_url text,
    file_name text,
    note text
);

CREATE TRIGGER append_only BEFORE UPDATE OR DELETE OR TRUNCATE ON acquisitions
    FOR EACH STATEMENT EXECUTE FUNCTION reject_change();
