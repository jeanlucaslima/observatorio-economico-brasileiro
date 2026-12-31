#!/bin/bash
# Prints the ids of the series of a dataset, or of those whose id matches a LIKE pattern, on one line.
# For the series a run ingests only when they are named:
#     ops/observatorio.sh ingest $(ops/series-ids.sh stn-siconfi-dca) --from 2024-01-01
#     ops/observatorio.sh ingest $(ops/series-ids.sh 'ons-cmo-%')
# Reads only, as the runtime role. Lists what the last run registered.

# An ingestion that names no series reads every source. So a failure of any kind prints this name, which `ingest` refuses.
trap '[ $? -eq 0 ] || echo no-series-matched' EXIT
. "$(dirname "$0")/lib.sh"

[[ $# -eq 1 && $1 =~ ^[a-z0-9%_-]+$ ]] || { echo "usage: $0 DATASET_ID | 'ID-PATTERN-WITH-%'" >&2; exit 2; }
ids=$(sql_as "$RUNTIME_ROLE" "$DB_NAME" -At -c "SELECT id FROM knowledge.series WHERE dataset_id = '$1' OR id LIKE '$1' ORDER BY id")
[ -n "$ids" ] || die "No series matches $1"
echo "$ids" | tr '\n' ' '
echo
