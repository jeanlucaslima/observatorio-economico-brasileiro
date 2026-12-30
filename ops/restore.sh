#!/bin/bash
# Restores one backup into a NEW database and a NEW directory, and checks it. Never touches existing ones.
#   ops/restore.sh BACKUP_DIRECTORY/TIME NEW_DATABASE NEW_HOME
. "$(dirname "$0")/lib.sh"

[ $# -eq 3 ] || die "Usage: ops/restore.sh BACKUP_DIRECTORY/TIME NEW_DATABASE NEW_HOME"
backup="$1" database="$2" home="$3"
[ -f "$backup.info" ] || die "$backup.info does not exist, so there is no complete backup"
[[ "$database" =~ ^[a-z][a-z0-9_]*$ ]] || die "Not a plain lowercase name: $database"
[ ! -e "$home" ] || die "$home exists already"
[ -z "$(sql_as_admin -c "SELECT 1 FROM pg_database WHERE datname = '$database'")" ] || die "Database $database exists already"
[ -x "$APP" ] || die "No release is installed. Run ops/install.sh"
recorded() { sed -n "s/^$1=//p" "$backup.info"; }
[ "$(shasum -a 256 "$backup.dump" | cut -d ' ' -f 1)" = "$(recorded dump_sha256)" ] || die "$backup.dump is damaged"

mkdir -p "$home/artifacts"
cut -c 67- "$backup.sha256" | rsync -a --files-from=- "$(dirname "$backup")/artifacts/" "$home/artifacts/"
if [ -s "$backup.sha256" ]; then
    list=$(cd "$(dirname "$backup")" && pwd)/$(basename "$backup").sha256
    (cd "$home/artifacts" && shasum -a 256 --quiet -c "$list") || die "Artifacts are missing or damaged"
fi
create_database "$database"
"$PG_BIN/pg_restore" -w --no-owner --no-acl --exit-on-error --single-transaction \
    -h "$DB_HOST" -p "$DB_PORT" -U "$OWNER_ROLE" -d "$database" "$backup.dump"

# Brings an older backup up to date, gives the runtime role its privileges, and checks every artifact as that role.
OBSERVATORIO_DATABASE_URL=$(jdbc_url "$OWNER_ROLE" "$database") "$APP" migrate --runtime-role "$RUNTIME_ROLE"
OBSERVATORIO_DATABASE_URL=$(jdbc_url "$RUNTIME_ROLE" "$database") OBSERVATORIO_HOME="$home" "$APP" verify
for table in commits revisions; do
    count=$(sql_as "$OWNER_ROLE" "$database" -c "SELECT count(*) FROM knowledge.$table")
    # An ingestion may have added some between counting and dumping.
    [ "$count" -ge "$(recorded $table)" ] || die "Only $count $table, expected at least $(recorded $table)"
    echo "$table: $count"
done
echo "Restored. To use it, set DB_NAME=$database and OBSERVATORIO_HOME=$home in $CONFIG"
