-- What the server said about each artifact, besides its content. Unknown for earlier rows.
ALTER TABLE retrievals
    ADD COLUMN http_status int,
    ADD COLUMN header_names text[] NOT NULL DEFAULT '{}',
    ADD COLUMN header_values text[] NOT NULL DEFAULT '{}';
