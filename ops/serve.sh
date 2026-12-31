#!/bin/bash
# Starts and stops the local research client: `serve` on 127.0.0.1, from the repository's own build.
# Everything it writes goes under data/server/ of this repository, and the JVM is told to write nowhere
# else. It does not read ops/lib.sh, whose defaults are those of the installed release.
#
#   ops/serve.sh start|stop|status|restart
#
# Settings: PORT (8787), WEB (web/dist), HEAP (4g), OBSERVATORIO_DATABASE_URL, JAVA_HOME, JAVA_OPTS.
set -euo pipefail
umask 077

die() { echo "$*" >&2; exit 1; }

repository=$(cd "$(dirname "$0")/.." && pwd -P)
state="$repository/data/server"
pid_file="$state/server.pid"
log="$state/server.log"
lock="$state/lock"
max_log_bytes=1048576
app="$repository/build/install/observatorio-economico-brasil/bin/observatorio-economico-brasil"
web="${WEB:-$repository/web/dist}"
# The server starts in the repository, so a relative WEB is resolved where the caller stands.
[[ "$web" == /* ]] || web="$PWD/$web"
# With the most the server runs at once, 2 GB ran out and 3 GB were enough.
heap="${HEAP:-4g}"
export OBSERVATORIO_DATABASE_URL="${OBSERVATORIO_DATABASE_URL:-jdbc:postgresql://localhost:5432/observatorio?user=observatorio_app}"

# Set PID to the running server's, or fail. A number that another program has since taken does not count:
# the process must be Java running this repository's build with the `serve` command.
running() {
    [ -f "$pid_file" ] || return 1
    PID=$(sed -n 1p "$pid_file")
    PORT_IN_USE=$(sed -n 2p "$pid_file")
    [[ "$PID" =~ ^[0-9]+$ ]] || return 1
    local command
    command=$(ps -ww -o command= -p "$PID" 2>/dev/null) || return 1
    [[ "$command" == *"$repository/build/install/"*"observatorio.MainKt serve "* ]]
}

# One start or stop at a time: two starts would both find no server, and the second would overwrite the
# first one's process number. A lock whose owner is gone is taken over.
locked() {
    mkdir -p "$state"
    local attempt owner
    for attempt in 1 2 3 4 5 6; do
        if mkdir "$lock" 2>/dev/null; then
            echo $$ >"$lock/owner"
            trap 'rm -rf "$lock"' EXIT
            trap 'exit 1' INT TERM HUP
            return 0
        fi
        owner=$(cat "$lock/owner" 2>/dev/null) || owner=
        if [[ "$owner" =~ ^[0-9]+$ ]]; then
            if kill -0 "$owner" 2>/dev/null; then die "Another ops/serve.sh (process $owner) is starting or stopping the server"; fi
            break_lock "$owner"
        elif [ "$attempt" -ge 4 ]; then
            break_lock ""
        fi
        sleep 0.5
    done
    die "Cannot take $lock. If no ops/serve.sh is running, remove it, and $lock.break if it is there"
}

# break_lock OWNER: removes the lock if OWNER still holds it. Only one at a time may look and remove, or
# one could remove the lock another has just taken in place of the stale one.
break_lock() {
    mkdir "$lock.break" 2>/dev/null || return 0
    if [ "$(cat "$lock/owner" 2>/dev/null)" = "$1" ]; then rm -rf "$lock"; fi
    rmdir "$lock.break"
}

# Keeps one earlier log once the current one has grown large.
rotate() {
    [ -f "$log" ] || return 0
    if [ "$(wc -c <"$log")" -gt "$max_log_bytes" ]; then mv -f "$log" "$log.1"; fi
}

healthy() { curl -fsS --max-time 2 "http://127.0.0.1:$1/health" >/dev/null 2>&1; }

start() {
    if running; then die "Already running: process $PID on http://127.0.0.1:$PORT_IN_USE"; fi
    local port="${PORT:-8787}"
    [[ "$port" =~ ^[0-9]+$ ]] || die "PORT must be a number"
    [ -x "$app" ] || die "Not built. Run ./gradlew installDist"
    # Whatever answers there is not ours, and must not be mistaken for the server about to start.
    if healthy "$port"; then die "Something else is already serving port $port"; fi
    mkdir -p "$state/tmp"
    rotate
    # Left alone, a JVM writes counters under the system's temporary directory, and crash reports and core
    # dumps wherever it was started. Quoted for the start script, which splits JAVA_OPTS with xargs.
    local jvm="-Xmx$heap -XX:+ExitOnOutOfMemoryError -XX:-UsePerfData -XX:+DisableAttachMechanism -XX:-CreateCoredumpOnCrash"
    jvm+=" \"-XX:ErrorFile=$state/hs_err_%p.log\" \"-Djava.io.tmpdir=$state/tmp\""
    cd "$repository"
    JAVA_OPTS="${JAVA_OPTS:-} $jvm" nohup "$app" serve --port "$port" --web "$web" >>"$log" 2>&1 </dev/null &
    local pid=$!
    printf '%s\n%s\n' "$pid" "$port" >"$pid_file"
    for _ in $(seq 1 120); do
        kill -0 "$pid" 2>/dev/null || break
        if healthy "$port"; then
            echo "Running: process $pid on http://127.0.0.1:$port, log $log"
            return 0
        fi
        sleep 0.25
    done
    if running; then kill "$PID"; fi
    rm -f "$pid_file"
    tail -n 5 "$log" >&2
    die "The server did not start"
}

stop() {
    if ! running; then
        rm -f "$pid_file"
        echo "Not running"
        return 0
    fi
    kill "$PID"
    for _ in $(seq 1 100); do
        if ! kill -0 "$PID" 2>/dev/null; then
            rm -f "$pid_file"
            echo "Stopped process $PID"
            return 0
        fi
        sleep 0.1
    done
    die "Process $PID is still running after 10 s"
}

status() {
    if ! running; then
        echo "Not running"
        return 3
    fi
    if healthy "$PORT_IN_USE"; then
        echo "Running: process $PID on http://127.0.0.1:$PORT_IN_USE, log $log"
    else
        die "Process $PID is running but does not answer on port $PORT_IN_USE"
    fi
}

case "${1:-}" in
    start) locked; start ;;
    stop) locked; stop ;;
    status) status ;;
    restart) locked; stop; start ;;
    *) die "Usage: ops/serve.sh start|stop|status|restart" ;;
esac
