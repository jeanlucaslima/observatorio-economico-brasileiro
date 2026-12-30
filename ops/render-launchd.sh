#!/bin/bash
# Fills in the two launchd jobs for this machine. Writes them to OBSERVATORIO_ROOT/launchd and installs nothing.
#   ops/render-launchd.sh POSTGRESQL_DATA_DIRECTORY
. "$(dirname "$0")/lib.sh"

[ $# -eq 1 ] && [ -f "$1/PG_VERSION" ] || die "Usage: ops/render-launchd.sh POSTGRESQL_DATA_DIRECTORY"
output="$OBSERVATORIO_ROOT/launchd"
mkdir -p "$output" "$OBSERVATORIO_ROOT/runs"
config=$(cd "$(dirname "$CONFIG")" && pwd)/$(basename "$CONFIG")
for template in "$(dirname "$0")"/launchd/*.plist; do
    file="$output/$(basename "$template")"
    sed -e "s|@USER@|$(id -un)|g" -e "s|@HOME@|$HOME|g" -e "s|@ROOT@|$OBSERVATORIO_ROOT|g" -e "s|@CONFIG@|$config|g" \
        -e "s|@PG_BIN@|$PG_BIN|g" -e "s|@PG_DATA@|$1|g" "$template" >"$file"
    chmod 644 "$file"
    plutil -lint "$file"
done
echo "To install them, which needs sudo and the owner's approval, see docs/deployment.md"
