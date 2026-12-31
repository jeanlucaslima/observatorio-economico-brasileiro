-- Whether a series is what its publisher states, or what we calculate from other series.
ALTER TABLE series ADD COLUMN origin text NOT NULL DEFAULT 'STATED';

-- How complete the inputs of a calculated revision were. Every expected input is used, missing or not applicable.
CREATE TABLE derivations (
    revision_id text PRIMARY KEY REFERENCES revisions,
    sequence bigint NOT NULL REFERENCES commits,
    expected int NOT NULL,
    missing text[] NOT NULL,
    not_applicable text[] NOT NULL,
    CHECK (expected >= cardinality(missing) + cardinality(not_applicable))
);

-- The very revisions a calculated one was made from.
CREATE TABLE derivation_inputs (
    revision_id text NOT NULL REFERENCES derivations,
    position int NOT NULL,
    input_revision_id text NOT NULL REFERENCES revisions,
    PRIMARY KEY (revision_id, position),
    UNIQUE (revision_id, input_revision_id)
);
CREATE INDEX ON derivation_inputs (input_revision_id);

CREATE TRIGGER append_only BEFORE UPDATE OR DELETE OR TRUNCATE ON derivations
    FOR EACH STATEMENT EXECUTE FUNCTION reject_change();
CREATE TRIGGER append_only BEFORE UPDATE OR DELETE OR TRUNCATE ON derivation_inputs
    FOR EACH STATEMENT EXECUTE FUNCTION reject_change();
