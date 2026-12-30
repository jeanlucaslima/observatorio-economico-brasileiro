#!/bin/bash
# Backs up the database and every artifact it refers to. Safe while an ingestion runs. Deletes nothing.
#   ops/backup.sh [DIRECTORY]      by default in the installation's own backups directory
# Leaves in DIRECTORY, for each backup, TIME.dump, TIME.sha256 (the artifacts it needs) and TIME.info, plus one
# artifacts directory that all backups share. A backup without TIME.info is not complete.
. "$(dirname "$0")/lib.sh"

directory="${1:-$OBSERVATORIO_ROOT/backups}"
mkdir -p "$directory/artifacts"
time=$(date -u +%Y-%m-%dT%H-%M-%SZ)
backup="$directory/$time"
[ ! -e "$backup.dump" ] || die "$backup.dump exists already"

commits=$(sql_as "$OWNER_ROLE" "$DB_NAME" -c "SELECT count(*) FROM knowledge.commits")
revisions=$(sql_as "$OWNER_ROLE" "$DB_NAME" -c "SELECT count(*) FROM knowledge.revisions")
"$PG_BIN/pg_dump" -w -Fc --no-owner --no-acl -h "$DB_HOST" -p "$DB_PORT" -U "$OWNER_ROLE" -f "$backup.dump" "$DB_NAME"
# The database comes first. Artifacts are written before the rows that name them and never change, so whatever
# the dump refers to is already on disk.
sql_as "$OWNER_ROLE" "$DB_NAME" -c "SELECT DISTINCT content_sha256 || '  ' || left(content_sha256, 2) || '/' || substr(content_sha256, 3)
    FROM knowledge.retrievals WHERE retained ORDER BY 1" >"$backup.sha256"
rsync -a --ignore-existing --exclude '*.tmp' "$OBSERVATORIO_HOME/artifacts/" "$directory/artifacts/"
if [ -s "$backup.sha256" ]; then
    (cd "$directory/artifacts" && shasum -a 256 --quiet -c "$backup.sha256") || die "INCOMPLETE: artifacts are missing or damaged"
fi
if [ -d "$OBSERVATORIO_HOME/logs" ]; then rsync -a "$OBSERVATORIO_HOME/logs/" "$directory/logs/"; fi
{
    echo "database=$DB_NAME"
    echo "commits=$commits"
    echo "revisions=$revisions"
    echo "dump_sha256=$(shasum -a 256 "$backup.dump" | cut -d ' ' -f 1)"
    echo "server=$(sql_as "$OWNER_ROLE" "$DB_NAME" -c "SHOW server_version")"
    echo "schema=$(sql_as "$OWNER_ROLE" "$DB_NAME" -c "SELECT string_agg(version, ',' ORDER BY version) FROM knowledge.schema_migrations")"
} >"$backup.partial"
mv "$backup.partial" "$backup.info"
echo "Backup $backup: $commits commits, $revisions revisions, $(wc -l <"$backup.sha256" | tr -d ' ') artifacts verified"
