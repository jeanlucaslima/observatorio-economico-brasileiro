#!/bin/bash
# Runs a command of the installed release with the right role: the owner to migrate, the restricted one for the rest.
. "$(dirname "$0")/lib.sh"

[ -x "$APP" ] || die "No release is installed. Run ops/install.sh"
if [ "${1:-}" = migrate ]; then
    [ $# -eq 1 ] || die "migrate takes no arguments here"
    OBSERVATORIO_DATABASE_URL=$(jdbc_url "$OWNER_ROLE") exec "$APP" migrate --runtime-role "$RUNTIME_ROLE"
fi
OBSERVATORIO_DATABASE_URL=$(jdbc_url "$RUNTIME_ROLE") exec "$APP" "$@"
