#!/bin/bash
# Checks an installation. Changes nothing. Exit status 1 if anything is wrong.
. "$(dirname "$0")/lib.sh"

failed=0
check() { # check DESCRIPTION COMMAND...
    local what="$1"
    shift
    if "$@" >/dev/null 2>&1; then echo "ok      $what"; else echo "PROBLEM $what"; failed=1; fi
}
passwordless() { PGPASSFILE=/dev/null "$PG_BIN/psql" -X -w -h "$1" -p "$DB_PORT" -U "$2" -d "$DB_NAME" -c 'SELECT 1'; }
refused() { ! passwordless "$@"; }
is() { [ "$(sql_as "$1" "$DB_NAME" -c "$2")" = "$3" ]; }
java_21() { "$JAVA_HOME/bin/java" -version 2>&1 | grep -q 'version "21\.'; }
private_file() { [ "$(stat -f %Lp "$1")" = 600 ]; }
outside_git() { mkdir -p "$1" && ! git -C "$1" rev-parse --is-inside-work-tree; }
enough_disk() { [ "$(df -g "$OBSERVATORIO_ROOT" | awk 'NR==2 {print $4}')" -ge 10 ]; }

check "Java 21 in JAVA_HOME" java_21
check "PostgreSQL client tools" "$PG_BIN/pg_dump" --version
check "PostgreSQL 18 answers the owner" is "$OWNER_ROLE" "SELECT current_setting('server_version_num')::int / 10000" 18
check "PostgreSQL answers the runtime role" is "$RUNTIME_ROLE" "SELECT 1" 1
check "PostgreSQL listens on this machine only" is "$OWNER_ROLE" \
    "SELECT string_to_array(replace(current_setting('listen_addresses'), ' ', ''), ',') <@ ARRAY['localhost', '127.0.0.1', '::1', '']" t
for role in "$OWNER_ROLE" "$RUNTIME_ROLE"; do
    check "$role needs a password over TCP" refused "$DB_HOST" "$role"
    check "$role needs a password on the socket" refused "$ADMIN_HOST" "$role"
    check "$role has no server privileges" is "$role" \
        "SELECT rolsuper OR rolcreatedb OR rolcreaterole OR rolreplication OR rolbypassrls FROM pg_roles WHERE rolname = current_user" f
done
check "passwords are readable by their owner only" private_file "${PGPASSFILE:-$HOME/.pgpass}"
check "artifacts are kept outside any repository" outside_git "$OBSERVATORIO_HOME"
check "at least 10 GB free" enough_disk
check "a release is installed" test -x "$APP"
check "the runtime role can add to the log" is "$RUNTIME_ROLE" "SELECT has_table_privilege('knowledge.revisions', 'INSERT')" t
check "the runtime role cannot change the log" is "$RUNTIME_ROLE" \
    "SELECT has_table_privilege('knowledge.revisions', 'UPDATE, DELETE, TRUNCATE') OR has_schema_privilege('knowledge', 'CREATE')" f
check "the runtime role owns nothing" is "$RUNTIME_ROLE" "SELECT count(*) FROM pg_tables WHERE tableowner = current_user" 0
exit "$failed"
