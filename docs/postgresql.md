# Local PostgreSQL setup

The server is Postgres.app 18.4 on `localhost:5432`, shared with unrelated projects. Everything this
project changed is listed here. **Any further server-level change needs the owner's approval.**

## What was changed on 2026-12-29

| Change | Purpose |
|---|---|
| Databases `observatorio_dev` and `observatorio_test` | Keep the project's data apart |
| Role `observatorio`: can log in, no other privileges | A bug or bad query cannot reach other projects |
| That role owns both databases, and only it may connect to them (plus superusers) | Isolation in both directions |
| Six rules in `pg_hba.conf`, then a reload | Require a password, and refuse the role everywhere else |
| `~/.pgpass`, mode `0600`, four lines | Holds the password. `psql` and JDBC read it on their own |

No other setting, role, database or existing rule was touched, and the server was not restarted.

The rules are in `~/Library/Application Support/Postgres/var-18/pg_hba.conf`, below the two `pis` lines.
The first matching rule wins, so they must stay above the general `trust` rules:

```
# observatorio-economico-brasil: password only, its own databases only. Must stay above the trust rules.
local   observatorio_dev,observatorio_test  observatorio                    scram-sha-256
host    observatorio_dev,observatorio_test  observatorio  127.0.0.1/32      scram-sha-256
host    observatorio_dev,observatorio_test  observatorio  ::1/128           scram-sha-256
local   all,replication  observatorio                    reject
host    all,replication  observatorio  0.0.0.0/0         reject
host    all,replication  observatorio  ::/0              reject
```

The databases were set up with:

```sql
CREATE ROLE observatorio LOGIN NOSUPERUSER NOCREATEDB NOCREATEROLE NOREPLICATION NOBYPASSRLS PASSWORD '…';
ALTER DATABASE observatorio_dev OWNER TO observatorio;
ALTER DATABASE observatorio_test OWNER TO observatorio;
REVOKE CONNECT, TEMPORARY ON DATABASE observatorio_dev, observatorio_test FROM PUBLIC;
```

Passwordless connections make Postgres.app ask the user about each new program. Password connections do
not, which is another reason to connect only as `observatorio`.

## Rollback

This **deletes both databases and everything in them**. Run it as the operating system user.

1. Remove the project's databases and role:
   ```shell
   dropdb -h localhost observatorio_dev
   dropdb -h localhost observatorio_test
   psql -h localhost -d postgres -c 'DROP ROLE observatorio'
   ```
2. Delete the comment and the six rules above from `pg_hba.conf`. Prefer this to restoring
   `pg_hba.conf.before-observatorio-20261229`, which would also undo any later change by other projects.
3. Check the file, then reload. The first command must print no rows:
   ```shell
   psql -h localhost -d postgres -c 'SELECT line_number, error FROM pg_hba_file_rules WHERE error IS NOT NULL'
   psql -h localhost -d postgres -c 'SELECT pg_reload_conf()'
   ```
4. Delete the lines containing `:observatorio:` from `~/.pgpass`. The file did not exist before, so
   delete it if nothing else is left.
5. Delete the `pg_hba.conf` backup.

To undo only the access rules, do steps 2 and 3. The general `trust` rules then apply to the role, so it
could connect without a password, and to other databases too.

## Credentials

- The password is random and exists only in `~/.pgpass`. Never put it in a URL, a build file, an
  environment variable or a log.
- Checked on 2026-12-29: the file is readable only by its owner. The password does not occur in the
  working tree, build output, test reports, any git object, Gradle daemon logs or the server log.
- To change it, run `\password observatorio` in `psql` as the operating system user, then update all
  four lines.

## Planned: separate owner and application roles

**Status: not implemented. Mandatory for the persistent deployment.** On 2026-12-29 the owner allowed the
supervised experiment to run on `observatorio_dev` without it. Migrating is already a separate command, and
opening a store changes nothing.

Today one role owns the tables and uses them. An owner can drop the triggers that keep the log
append-only, so those triggers only prevent accidents.

| | `observatorio` (owner) | `observatorio_app` (new) |
|---|---|---|
| Used by | An explicit migration command | Ingestion, queries and most tests |
| Schema changes | Yes | None |
| Log tables | Owns them | `SELECT`, `INSERT` |
| `log_head` | Owns it | `SELECT`, `UPDATE` |
| Catalog tables, `executions` | Owns them | `SELECT`, `INSERT`, `UPDATE` |
| `indicator_methodologies`, `series_dimensions` | Owns them | Also `DELETE`: they are rewritten on update |

- **In this repository:** a new migration grants the privileges. Integration tests migrate as the owner, then run as the
  application role, and prove that it cannot alter tables, disable triggers or truncate.
- **On the server, needing approval:** create the role, allow it to connect to both databases, add
  matching `pg_hba.conf` rules, and add its password to `~/.pgpass`.

## What is in the databases

- `observatorio_dev`, schema `knowledge`: the real history ingested since 2026-12-29. Its artifacts are in
  `data/` in the working tree, which Git ignores. Neither is backed up, and one is useless without the other.
- `observatorio_test`: nothing between test runs. Each test creates and drops a `test_…` schema.
