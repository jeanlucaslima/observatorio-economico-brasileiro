#!/bin/bash
# Creates the two roles, with random passwords, and the two databases. Run once, as the operating system
# user that administers PostgreSQL. Stops without changing anything if any of them exists.
. "$(dirname "$0")/lib.sh"

pgpass="${PGPASSFILE:-$HOME/.pgpass}"
existing=$(sql_as_admin -c "SELECT 'role ' || rolname FROM pg_roles WHERE rolname IN ('$OWNER_ROLE', '$RUNTIME_ROLE')
    UNION ALL SELECT 'database ' || datname FROM pg_database WHERE datname IN ('$DB_NAME', '$TEST_DB_NAME')")
[ -z "$existing" ] || die "Already there, so nothing was changed: $existing"
if [ -f "$pgpass" ] && grep -qE "^$DB_HOST:$DB_PORT:[^:]*:($OWNER_ROLE|$RUNTIME_ROLE):" "$pgpass"; then
    die "$pgpass already has passwords for these roles on $DB_HOST:$DB_PORT. Nothing was changed"
fi

OWNER_PASSWORD=$(openssl rand -hex 24)
RUNTIME_PASSWORD=$(openssl rand -hex 24)
export OWNER_PASSWORD RUNTIME_PASSWORD
# The passwords reach psql through its environment, not its arguments, and the server is told not to log them.
sql_as_admin <<SQL
\getenv owner_password OWNER_PASSWORD
\getenv runtime_password RUNTIME_PASSWORD
SET log_statement = 'none';
SET log_min_error_statement = 'panic';
SET log_min_duration_statement = -1;
SET password_encryption = 'scram-sha-256';
BEGIN;
CREATE ROLE $OWNER_ROLE LOGIN NOSUPERUSER NOCREATEDB NOCREATEROLE NOREPLICATION NOBYPASSRLS PASSWORD :'owner_password';
CREATE ROLE $RUNTIME_ROLE LOGIN NOSUPERUSER NOCREATEDB NOCREATEROLE NOREPLICATION NOBYPASSRLS PASSWORD :'runtime_password';
COMMIT;
SQL
touch "$pgpass"
chmod 600 "$pgpass"
{
    echo "$DB_HOST:$DB_PORT:*:$OWNER_ROLE:$OWNER_PASSWORD"
    echo "$DB_HOST:$DB_PORT:*:$RUNTIME_ROLE:$RUNTIME_PASSWORD"
} >>"$pgpass"
create_database "$DB_NAME"
create_database "$TEST_DB_NAME"
echo "Created roles $OWNER_ROLE and $RUNTIME_ROLE, and databases $DB_NAME and $TEST_DB_NAME. Passwords are in $pgpass"
