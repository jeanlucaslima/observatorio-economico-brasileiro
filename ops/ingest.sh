#!/bin/bash
# One bounded ingestion that needs no terminal: ingest, report, verify, all into one log file.
#   ops/ingest.sh [--detach] [series...] [--from DATE] [--to DATE]
# With --detach it returns at once and goes on after logout. The exit status is that of the ingestion, or
# 1 if an artifact is damaged. Stopping it at any moment is safe.
. "$(dirname "$0")/lib.sh"

if [ "${1:-}" = --detach ]; then
    shift
    nohup "$0" "$@" </dev/null >/dev/null 2>&1 &
    echo "Started as process $!. Follow it in $OBSERVATORIO_ROOT/runs"
    exit 0
fi

here=$(cd "$(dirname "$0")" && pwd)
mkdir -p "$OBSERVATORIO_ROOT/runs"
started=$(date -u +%Y-%m-%dT%H-%M-%SZ)
log="$OBSERVATORIO_ROOT/runs/$started-$$.log"
echo "Log: $log"
exec >>"$log" 2>&1

"$here/observatorio.sh" ingest "$@" &
pid=$!
trap 'kill -TERM $pid 2>/dev/null || true' TERM INT HUP
# Keeps the machine awake for as long as the ingestion lives.
caffeinate -i -w "$pid" &
SECONDS=0
while kill -0 "$pid" 2>/dev/null; do
    if [ "$SECONDS" -ge $((MAX_MINUTES * 60 + 60)) ]; then
        kill -KILL "$pid" 2>/dev/null || true
    elif [ "$SECONDS" -ge $((MAX_MINUTES * 60)) ]; then
        echo "Stopping it after $MAX_MINUTES minutes"
        kill -TERM "$pid" 2>/dev/null || true
    fi
    sleep 2
done
status=0
wait "$pid" || status=$?
echo "Ingestion ended with status $status"
"$here/observatorio.sh" report || true
"$here/observatorio.sh" verify || [ "$status" -ne 0 ] || status=1
printf '%s\t%s\t%s\n' "$started" "$status" "$log" >>"$OBSERVATORIO_ROOT/runs/history.tsv"
exit "$status"
