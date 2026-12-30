# Deployment on a dedicated Mac

How to install and run the observatory on an Apple Silicon Mac of its own. It needs no containers, no server
process of ours and no open port: PostgreSQL listens on this machine only, and people come in through SSH.
The machine may sleep or be off for weeks. The next run catches up.

**Rehearsed on 2026-12-29** on the development machine, with a throwaway PostgreSQL 18.4 and the real sources:
bootstrap, access rules, roles, migration, all tests, ingestion, time limit, two `kill -9` during a backfill, backup
during an ingestion, restore, and a damaged backup. **Not tried anywhere yet:** Homebrew's PostgreSQL, the
`launchd` jobs, a reboot, and logging out of SSH during a run.

## Layout

| Where | What |
|---|---|
| Any directory | The Git clone. Only needed to build |
| `~/.config/observatorio/config.env` | Configuration. No secrets |
| `~/.pgpass`, mode `0600` | The two database passwords |
| `~/observatorio/app/` | One directory per installed commit, and `current` |
| `~/observatorio/home/` | Raw artifacts and event logs. **Irreplaceable, with the database** |
| `~/observatorio/runs/` | One log per run, and `history.tsv` with start, exit status and log |
| `~/observatorio/backups/` | Backups, until they are copied elsewhere |

| Script | Does |
|---|---|
| `ops/bootstrap-database.sh` | Creates both roles, their passwords and both databases. Refuses if any exists |
| `ops/install.sh` | Builds the current commit and makes it the current release |
| `ops/observatorio.sh COMMAND` | `migrate` as the owner. `ingest`, `report`, `verify`, `query` as the restricted role |
| `ops/ingest.sh [--detach]` | One bounded ingestion without a terminal |
| `ops/backup.sh`, `ops/restore.sh` | See [backup](#backup-and-restore) |
| `ops/doctor.sh` | Checks the installation, changes nothing |
| `ops/render-launchd.sh` | Fills in the `launchd` jobs, installs nothing |

## What needs the owner's approval

| Change | Why |
|---|---|
| Installing Homebrew, `mise` and `postgresql@18` | Runtime dependencies |
| Replacing `pg_hba.conf` | Homebrew trusts every local connection. The two roles mean nothing until passwords are required |
| Two `launchd` jobs in `/Library/LaunchDaemons`, with `sudo` | Running at boot without a login. They run as the normal user, not as root |
| System Settings → Sharing → Remote Login | SSH, if it is not on yet. Allow only the user who needs it |
| `sudo pmset -a autorestart 1` | Starts again after a power failure |
| FileVault | With it on, the disk stays locked after a reboot until someone enters a password, and nothing runs until then. This can be done over SSH: see `man apple_ssh_and_filevault`. Turning it off gives unattended restarts and an unencrypted disk |

Nothing here exposes PostgreSQL to the network. For remote queries, run them over SSH.

## Install

Run each step, look at its result, and stop if it is not as described.

### 1. The repository

Clone it, or use a bundle file, which needs no remote:

```shell
git clone observatorio.bundle observatorio-economico-brasil   # or: git clone git@github.com:OWNER/REPOSITORY.git
cd observatorio-economico-brasil && git log -1 && git status  # compare with the commit in the departure report
```

### 2. Dependencies

```shell
brew install mise postgresql@18
mise trust && mise install && mise where java    # Java 21. Gradle comes with the repository, pinned by checksum
```

### 3. Configuration

```shell
mkdir -p ~/.config/observatorio
cp ops/config.env.example ~/.config/observatorio/config.env   # then set JAVA_HOME to what `mise where java` printed
```

### 4. PostgreSQL

Start it. Without a graphical login use the second line:

```shell
brew services start postgresql@18
/opt/homebrew/opt/postgresql@18/bin/pg_ctl -D /opt/homebrew/var/postgresql@18 -l /tmp/postgresql.log start
```

With approval, require passwords. Only on a server that no other project uses:

```shell
cd /opt/homebrew/var/postgresql@18 && cp pg_hba.conf pg_hba.conf.original && cd -
cp ops/pg_hba.conf.example /opt/homebrew/var/postgresql@18/pg_hba.conf
/opt/homebrew/opt/postgresql@18/bin/psql -h /tmp -d postgres -c 'SELECT pg_reload_conf()' \
    -c 'SELECT line_number, error FROM pg_hba_file_rules WHERE error IS NOT NULL'    # must list nothing
ops/bootstrap-database.sh
```

To undo, copy `pg_hba.conf.original` back and reload.

### 5. Tests

```shell
OBSERVATORIO_TEST_RUNTIME_DATABASE_URL='jdbc:postgresql://localhost:5432/observatorio_test?user=observatorio_app' \
    ./gradlew --parallel fullTest
```

Everything must pass. With that variable the 20 tests of the restricted role run too. Without it they are skipped.

### 6. Release and migration

```shell
ops/install.sh
ops/observatorio.sh migrate
ops/doctor.sh                 # every line must say ok
```

### 7. The two-series experiment, supervised

```shell
ops/ingest.sh                                # prints its log file. Takes well under a minute
ops/observatorio.sh report
```

| Check | How | Expected |
|---|---|---|
| Backfill | First run | `SUCCEEDED`, `groups published=6`, no findings or quarantine. 10,734 new values on 2026-12-29, a few more each month |
| Idempotency | `ops/ingest.sh` again | Only `unchanged`. No `new` or `revised`, unless the source published something in between |
| Provenance | `ops/observatorio.sh verify` | Every artifact intact |
| Viaduct | The two queries below | 8.9006, and a retrieval with status 200, a hash and `retained: true` |
| Recovery | Below | The same values as an uninterrupted run |
| Offline | Turn the network off, run, turn it on, run | First exit status 1 and nothing changed, then success |

```shell
ops/observatorio.sh query '{ economy { exPostRealInterestRate(month: "2026-11-01") { realPercent } } }'
ops/observatorio.sh query '{ economy { policyRate { effective { observation(periodStart: "2026-11-30") {
    value revision { evidence { claim retrieval { httpStatus retained contentSha256 } } } } } } } }'
```

A file in `home/artifacts` is named by its SHA-256: the first two characters are its directory.

**Recovery.** A run takes seconds, so kill the first backfill of an empty database, not a repeat. Set `DB_NAME` and
`OBSERVATORIO_HOME` to scratch values in a copy of the configuration, point `OBSERVATORIO_CONFIG` to it, create
the database with `bash -c '. ops/lib.sh; create_database observatorio_drill'` and migrate. Then:

```shell
ops/ingest.sh --detach; sleep 3; pkill -KILL -f 'observatorio.MainKt ingest'
ops/ingest.sh                                # resumes. `report` shows the killed run as interrupted
```

Compare this fingerprint, as the owner, in both databases:

```sql
SELECT count(*), md5(string_agg(series_id || period_start || coalesce(value::text, missing_reason), ','
    ORDER BY series_id, period_start)) FROM knowledge.revisions;
```

### 8. Backup and restore

Do the [restore drill](#backup-and-restore) before trusting the machine with anything.

### 9. Running unattended

Only after the owner approves the `launchd` jobs:

```shell
ops/render-launchd.sh /opt/homebrew/var/postgresql@18      # writes to ~/observatorio/launchd. Read both files
brew services stop postgresql@18                           # or pg_ctl stop: from now on launchd starts it
for job in postgresql ingest; do
    sudo install -o root -g wheel -m 644 ~/observatorio/launchd/org.observatorio.$job.plist /Library/LaunchDaemons/
    sudo launchctl bootstrap system /Library/LaunchDaemons/org.observatorio.$job.plist
done
sudo launchctl kickstart system/org.observatorio.ingest    # run once now
```

It then ingests every night at 22:30, or on waking if the machine slept. Reboot once and confirm that PostgreSQL
is up and that the job still runs. To remove a job: `sudo launchctl bootout system/org.observatorio.ingest`, then
delete its file.

## Daily operation over SSH

```shell
ops/ingest.sh --detach                       # goes on after logout
tail -f ~/observatorio/runs/*.log
column -t ~/observatorio/runs/history.tsv    # every run and its exit status
```

- **Bounds.** A run makes at most 500 requests in 2 hours (`FetchLimits`). `ingest.sh` stops it after `MAX_MINUTES`,
  and keeps the machine awake meanwhile. A longer campaign needs both raised.
- **Stopping** is safe at any moment. Only one ingestion runs at a time: a second one ends with status 4.
- **Exit status:** 0 done, 1 failed or a damaged artifact, 2 wrong usage, 3 partly done, 4 another is running. Above
  128, it was stopped.
- **Nothing sends alerts.** Someone has to read `history.tsv`.
- **New version:** back up, `git pull`, run the tests, `ops/install.sh`, `ops/observatorio.sh migrate`, `ops/doctor.sh`.
- **Going back:** point `app/current` to an older release. It refuses to open a schema that a newer one migrated.
  Restore the backup in that case.

## Backup and restore

`ops/backup.sh [DIRECTORY]` dumps the database first and then copies the artifacts, so everything the dump refers
to is there, even during an ingestion. It hashes each copy. A backup without its `.info` file is incomplete.

- Nothing schedules it, and it never deletes old dumps.
- A backup on the same disk is not enough. Copy the whole directory to another one.
- Passwords are not in it. On a new machine, `bootstrap-database.sh` makes new ones.

`ops/restore.sh BACKUP/TIME NEW_DATABASE NEW_HOME` restores only into a new database and a new directory. It checks
the dump, every artifact and the number of commits and revisions, and gives the runtime role its privileges again.
To switch to the result, change `DB_NAME` and `OBSERVATORIO_HOME` in the configuration.

**Restore drill**, after the first ingestion and then now and then:

```shell
ops/backup.sh
ops/restore.sh ~/observatorio/backups/TIME observatorio_drill ~/observatorio/home-drill   # must end with "Restored"
```

Compare the fingerprint above in both databases. The drill's database and directory can be deleted afterwards.

## The development machine's data

It stays where it is, as a record of the first experiment. **It is not the Mac mini's database:** the new machine
starts empty and fetches its own evidence. One consequence is that its history starts later. Values are known from
the day each machine first fetched them.

To keep a consistent copy for research, on the development machine and from the repository:

```shell
cat >/tmp/observatorio-dev.env <<END
OBSERVATORIO_ROOT="$HOME/observatorio-dev-backup"
OBSERVATORIO_HOME="$PWD/data"
JAVA_HOME="$(mise where java)"
PG_BIN="/Applications/Postgres.app/Contents/Versions/18/bin"
DB_HOST="localhost"
DB_PORT="5432"
DB_NAME="observatorio_dev"
TEST_DB_NAME="observatorio_test"
ADMIN_HOST="/tmp"
OWNER_ROLE="observatorio"
RUNTIME_ROLE="observatorio_app"
MAX_MINUTES="150"
END
OBSERVATORIO_CONFIG=/tmp/observatorio-dev.env ops/backup.sh
```

It only reads the database and `data/`. Tried on 2026-12-29: 18 commits, 10,734 revisions, 6 artifacts, 1.3 MB.
To look at it elsewhere, restore it under a name such as `observatorio_dev_archive`.

## Credentials

- The only secrets are the two database passwords. `bootstrap-database.sh` generates them. They are never
  printed, passed as arguments, or written to a log, and no one needs to know them.
- Do not copy `~/.pgpass`, SSH keys or any other credential from the development machine.
- To change one: `\password observatorio_app` in `psql`, then edit `~/.pgpass`.
- No source needs an API key yet, and the fetcher refuses requests that ask for one.

**What the two roles protect against:** mistakes and bugs in the application, which cannot alter the log. They do not
protect against someone who controls the operating system account, which administers PostgreSQL.
