# Shared by the scripts here. Not a command.
set -euo pipefail
umask 077

die() { echo "$*" >&2; exit 1; }

CONFIG="${OBSERVATORIO_CONFIG:-$HOME/.config/observatorio/config.env}"
[ -f "$CONFIG" ] || die "No configuration at $CONFIG. Start from ops/config.env.example"
# shellcheck source=/dev/null
. "$CONFIG"
for name in OBSERVATORIO_ROOT OBSERVATORIO_HOME JAVA_HOME PG_BIN DB_HOST DB_PORT DB_NAME TEST_DB_NAME ADMIN_HOST OWNER_ROLE RUNTIME_ROLE MAX_MINUTES; do
    [ -n "${!name:-}" ] || die "$name is not set in $CONFIG"
done
for name in DB_NAME TEST_DB_NAME OWNER_ROLE RUNTIME_ROLE; do
    [[ "${!name}" =~ ^[a-z][a-z0-9_]*$ ]] || die "$name must be a plain lowercase name"
done
export OBSERVATORIO_HOME JAVA_HOME
APP="$OBSERVATORIO_ROOT/app/current/bin/observatorio-economico-brasil"

# jdbc_url ROLE [DATABASE]
jdbc_url() { echo "jdbc:postgresql://$DB_HOST:$DB_PORT/${2:-$DB_NAME}?user=$1"; }

# sql_as ROLE DATABASE [psql arguments]: with the password from ~/.pgpass, never asking for one.
sql_as() {
    local role="$1" database="$2"
    shift 2
    "$PG_BIN/psql" -X -q -A -t -w -v ON_ERROR_STOP=1 -h "$DB_HOST" -p "$DB_PORT" -U "$role" -d "$database" "$@"
}

# As the operating system user, through the local socket.
sql_as_admin() { "$PG_BIN/psql" -X -q -A -t -w -v ON_ERROR_STOP=1 -h "$ADMIN_HOST" -p "$DB_PORT" -d postgres "$@"; }

# create_database NAME: owned by the owner, reachable by the two roles only.
create_database() {
    sql_as_admin -c "CREATE DATABASE $1 OWNER $OWNER_ROLE TEMPLATE template0 ENCODING 'UTF8'"
    sql_as_admin -c "REVOKE ALL ON DATABASE $1 FROM PUBLIC" -c "GRANT CONNECT ON DATABASE $1 TO $RUNTIME_ROLE"
}
