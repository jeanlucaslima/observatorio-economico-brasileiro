-- Who a figure is about. An identity never changes: names, segments and memberships are statements made for a period.
CREATE TABLE institutions (
    id text PRIMARY KEY,
    kind text NOT NULL,
    scheme text NOT NULL,
    code text NOT NULL,
    -- The company behind an operating institution.
    legal_entity_id text REFERENCES institutions,
    UNIQUE (scheme, code)
);

-- What one register said about an institution for one period. The latest one for a register and period holds, so a
-- change of group or segment is a new period's statement, and a correction is a later statement of the same period.
CREATE TABLE institution_statements (
    sequence bigint NOT NULL REFERENCES commits,
    position int NOT NULL,
    institution_id text NOT NULL REFERENCES institutions,
    register text NOT NULL,
    period_start date NOT NULL,
    period_end date NOT NULL,
    -- False if an earlier edition listed the institution for this period and this one no longer does.
    listed boolean NOT NULL,
    name text,
    attribute_names text[] NOT NULL,
    attribute_values text[] NOT NULL,
    group_ids text[] NOT NULL,
    retrieval_id text NOT NULL REFERENCES retrievals,
    locator text,
    PRIMARY KEY (sequence, position),
    CHECK (period_end >= period_start),
    CHECK (listed = (name IS NOT NULL))
);
CREATE INDEX ON institution_statements (register, period_start);
CREATE INDEX ON institution_statements (institution_id, period_start);
CREATE INDEX ON institution_statements USING gin (group_ids);

CREATE TRIGGER append_only BEFORE UPDATE OR DELETE OR TRUNCATE ON institutions
    FOR EACH STATEMENT EXECUTE FUNCTION reject_change();
CREATE TRIGGER append_only BEFORE UPDATE OR DELETE OR TRUNCATE ON institution_statements
    FOR EACH STATEMENT EXECUTE FUNCTION reject_change();
