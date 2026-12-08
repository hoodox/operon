# Plan: Run Operon on a supported MySQL version (MySQL 9.7 LTS)

**Status:** DONE
**Loop:** [Modernise Operon](../261126-0754-modernise-operon-loop.md)

## Context

Operon stores its workflow state in MySQL. On `master` the code, the schema script, the seed data and the design document
(`operon/documents/Operon_TechnicalDesign.pdf`, section 7.1 names MySQL 5.0) all target an old MySQL: the schema uses
`type=MYISAM`, which MySQL refuses since 5.5, and the JDBC driver is `mysql:mysql-connector-java` 5.1.5 with the class
`org.gjt.mm.mysql.Driver`, which cannot even log in to a current server. Nothing on `master` starts a MySQL server for
development or tests; the database tests (`-Pdb-tests`) expect one on `localhost:3306`.

The user decided the order of the modernisation on 2026-11-27: upgrade the libraries on MySQL first, make sure it still works and do the Postgres change last, and upgrade MySQL (or MariaDB) before that if needed. It is needed, so
this plan goes first. MySQL is kept (not MariaDB): the code, schema and design are MySQL's, and MariaDB would be a switch of
database. The user also decided (2026-11-27) that MySQL stays a **supported database for good**: a later plan adds PostgreSQL
beside it through the MyBatis layer, after the library upgrade. So every MySQL file this plan touches is a lasting, supported
file, not a stepping stone.

**Target: MySQL 9.7, the newest long-term-support (LTS) release** (MySQL's release page: LTS releases get 5 years of premier
and 3 of extended support, and "there are no removals within an LTS release"; 8.4 to 9.7 is the supported LTS upgrade path).
The official Docker image `mysql:9.7` exists (pulled 2026-11-27: server 9.7.4). The driver is **`com.mysql:mysql-connector-j`
26.10.0**, the newest on Maven Central (checked 2026-11-27); its developer guide says "Connector/J 26.10 supports MySQL 8.4 and
higher" and "supports JRE 8 or higher". Nothing found makes 9.7 unworkable for today's code, so 8.4 is not needed.

**Rule for this whole effort (user, 2026-11-26): every feature keeps behaving exactly as the code does today; no feature bug
fixes.** A change is in this plan only when the new server or driver needs it, and then it reproduces what Operon gets from
MySQL today. The user also decided (2026-11-27) not to pursue differences that appear only when transactions collide; MySQL's
default isolation (`REPEATABLE-READ`) is the same on 9.7 anyway.

**No Java change.** Everything this plan changes is a server setting, the schema script, eight `order by` lines in the iBATIS SQL
map (`Case.xml`, an XML file), a dependency version, the test JDBC settings, a Docker compose file, a script and the README
(see *Which changes are Java* under Approach).

How "today" was measured (2026-11-27/28, throwaway containers and a scratch copy of `origin/master`, nothing in the repo
touched): MySQL 5.5.62 (the oldest image that loads the schema once `type=` is written `ENGINE=`) with Connector/J 5.1.5 is
*today*; MySQL 9.7.4 with Connector/J 26.10.0 is *after*. Both were driven through the real `caseDao` bean the way the engine
fills its values (the statement check of the Postgres plan, reused unchanged: 77 engine-flow, start-up, row-order, seconds, text
and DAO checks, plus cron text, text keys and row order at three sizes). On 5.5 every check passes; on 9.7 out of the box seven
differences appear besides the `type=` syntax (below); with this plan's changes every check gives 5.5's result.

Intended outcome: `scripts/operon-mysql.sh up` starts MySQL 9.7 in Docker with the schema and seed loaded; Operon connects with
the new driver; every statement stores and returns what it does on the old MySQL; the build and the database tests give today's
baseline (Plan 1, *Test results today*), with the database tests now connecting to MySQL.

## Tables involved

Source: `information_schema` of the throwaway MySQL 9.7.4 loaded with this plan's schema script (2026-11-28); the 70 column
definitions (type, nullability, default, `ON UPDATE`, collation) are identical to those MySQL 5.5.62 creates from today's script,
apart from the integer display widths 9.7 no longer shows. Relationships are the 10 real foreign keys
(`information_schema.key_column_usage`). The plan adds no table, column, key or index.

```mermaid
erDiagram
    operon_case ||--o{ operon_case : "ROOT_CASE_ID"
    operon_case |o--o{ operon_case : "PARENT_CASE_ID"
    operon_case ||--o{ operon_ttl_scheduler : "CASE_ID"
    operon_case ||--o{ operon_task : "CASE_ID"
    operon_case ||--o{ operon_token_place_ref : "CASE_ID"
    operon_case ||--o{ operon_event_audit : "CASE_ID"
    operon_task |o--o{ operon_event_audit : "TASK_ID"
    operon_task ||--o{ operon_time_trigger_scheduler : "TASK_ID"
    operon_task ||--o{ operon_token_enabled_task : "TASK_ID"
    operon_token ||--o{ operon_token_enabled_task : "TOKEN_ID"
    config_repository {
        varchar APPLICATION_NAME PK
        varchar SERVER_ID PK
        varchar FILE_NAME PK
        text CONTENT
        timestamp UPDATED_DATE "default now, on update now"
        timestamp CREATED_DATE
    }
    operon_case {
        int CASE_ID PK "from operon_case_sequence"
        int ROOT_CASE_ID FK
        int PARENT_CASE_ID FK "NULL for a root case"
        varchar CASE_TYPE_REF
        varchar ROOT_CASE_TYPE_REF
        varchar CASE_STATUS
        datetime EXPIRY_DATE
        int LOCK_VERSION
        timestamp UPDATED_DATE "default now, on update now"
        timestamp CREATED_DATE
    }
    operon_ttl_scheduler {
        int CASE_ID PK, FK
        varchar SCHEDULER_REF PK
        varchar CRON_EXP
        timestamp UPDATED_DATE "default now, on update now"
        timestamp CREATED_DATE
    }
    operon_task {
        int TASK_ID PK "from operon_task_sequence"
        int CASE_ID FK
        varchar TASK_STATUS
        datetime TRIGGER_TIME
        varchar WFNET_TRANSITION_REF
        varchar START_AT_STARTUP "stores 1 or 0"
        datetime IN_PROGRESS_TIMEOUT_DATE
        int RETRY_COUNT
        int PRIORITY_WEIGHTING
        datetime EXPECTED_COMPLETION_DATE
        datetime ACTUAL_COMPLETION_DATE
        int LOCK_VERSION
        timestamp UPDATED_DATE "default now, on update now"
        timestamp CREATED_DATE
    }
    operon_token {
        int TOKEN_ID PK "from operon_token_sequence"
        varchar TOKEN_STATUS
        int LOCK_BY_TASK_ID "no foreign key"
        int LOCK_VERSION
        timestamp UPDATED_DATE "default now, on update now"
        timestamp CREATED_DATE
    }
    operon_token_place_ref {
        int TOKEN_ID "no foreign key, no primary key"
        int CASE_ID FK
        varchar PLACE_REF
        varchar PLACE_REF_TYPE
        timestamp UPDATED_DATE "default now, on update now"
        timestamp CREATED_DATE
    }
    operon_token_enabled_task {
        int TOKEN_ID FK
        int TASK_ID FK
        timestamp CREATED_DATE "default now; the insert sends NULL"
    }
    operon_event_audit {
        int EVENT_AUDIT_ID PK "from operon_event_audit_sequence"
        int CASE_ID FK
        int TASK_ID FK "NULL for a case event"
        varchar EVENT "CHANGED (this plan): comment cut to 1024 chars"
        varchar INITIAL_STATUS
        varchar FINAL_STATUS
        int SUCCESS_IND
        varchar RESOURCE_ID
        varchar ERROR_CODE
        varchar ERROR_DETAIL
        timestamp CREATED_DATE
    }
    operon_time_trigger_scheduler {
        int TASK_ID PK, FK
        varchar SCHEDULER_REF PK
        varchar CRON_EXP
        timestamp UPDATED_DATE "default now, on update now"
        timestamp CREATED_DATE
    }
    operon_case_sequence {
        int id "MyISAM, one row"
    }
    operon_task_sequence {
        int id "MyISAM, one row"
    }
    operon_token_sequence {
        int id "MyISAM, one row"
    }
    operon_event_audit_sequence {
        int id "MyISAM, one row"
    }
```

**The four sequence tables stand apart on purpose: they are MyISAM, so taking an id is never undone by a rollback.** That is why
this plan keeps them MyISAM and changes the server's GTID setting instead (finding 5). All other tables are InnoDB, `latin1`
(`latin1_swedish_ci`), as today.

| Part | Reads | Writes |
|---|---|---|
| Schema script `operon-mysql-schema.sql` (changed: `ENGINE=`, one comment) | — | creates the 13 tables, 4 sequence rows |
| Server settings `operon-mysql.cnf` (new) | — | nothing; decides how NULL dates, fractions and mixed MyISAM/InnoDB transactions are handled |
| `insertTokenEnbaledTask`, `insertTimeTriggerScheduler` (SQL unchanged; send NULL dates) | — | `operon_token_enabled_task`, `operon_time_trigger_scheduler` (insert) |
| Every insert and update with a date (SQL unchanged) | — | the date columns (whole seconds, fraction dropped) |
| The 4 id generators, Spring `MySQLMaxValueIncrementer` (unchanged) | the sequence tables | the sequence tables (`update ... last_insert_id(...)`) |
| 8 work-item selects of `Case.xml` (changed: `order by`) | `operon_task`, `operon_case` (+ `operon_time_trigger_scheduler` in two) | nothing |
| Seed `sample-test-data.sql` (unchanged) | — | `config_repository` (4 rows) |

The rows as stored, `config_repository` after the seed (**real**: MySQL 9.7.4 throwaway, 2026-11-28; MySQL 5.5.62 prints the
same four rows, the same lengths and hashes, so the seed needs no change):

```
select FILE_NAME, length(CONTENT) as chars, left(sha2(CONTENT, 256), 12) as sha2_start
  from config_repository order by FILE_NAME;

+------------------------------+-------+--------------+
| FILE_NAME                    | chars | sha2_start   |
+------------------------------+-------+--------------+
| ExampleNetNonWopedForamt.xml | 19234 | 07635f806e5d |
| ExampleNetNonWopedFormat.xml | 16495 | 03e10f244e83 |
| OperonRegistery.xml          |   311 | 976859a997a7 |
| OperonRegistry.xml           |   308 | 682a45e63d82 |
+------------------------------+-------+--------------+
4 rows in set
```

(`MD5()`, used by earlier plans for this check, no longer exists in MySQL 9.7: `FUNCTION tailorit.md5 does not exist`.)

## Approach

### What differs on MySQL 9.7, and the decision for each

Found by running today's files on 9.7.4 with Connector/J 26.10.0 and comparing with 5.5.62 + Connector/J 5.1.5 (see *Context*).

| # | Difference (seen) | Decision |
|---|---|---|
| 1 | `type=MYISAM` (schema lines 12, 46, 70, 107): `ERROR 1064 ... near 'type=MYISAM'` on 5.5 and 9.7. | Schema: `ENGINE=MyISAM`. MyISAM stays (see the ERD note). |
| 2 | The `EVENT` column comment of `operon_event_audit` (schema line 114) is 1214 characters. 5.5 cut it to 1024 with a warning; 9.7 refuses the table: `ERROR 1629 ... The maximum supported character limit for the field, 'EVENT', has been exceeded (max = 1024)`. | Schema: cut the comment to exactly the 1024 characters 5.5 stored (ends `... an implicit OR cancellation. `). Documentation only. |
| 3 | Two inserts send NULL for a `NOT NULL TIMESTAMP` and rely on MySQL storing the current time: `insertTokenEnbaledTask` (`Case.xml:221-224`, from `CaseSqlMapDao.addTokenEnabledTask`, every work item the engine enables) and `insertTimeTriggerScheduler` (`Case.xml:150-153`, every implicit timer). 9.7's default `explicit_defaults_for_timestamp=ON` refuses them: `Column 'CREATED_DATE' cannot be null` (the engine could not enable a single work item). | Server setting `explicit_defaults_for_timestamp = OFF`: NULL stores the current time, as on 5.x. With it, the schema's `CREATED_DATE timestamp NOT NULL` columns get 5.x's implicit zero default, which 9.7's `NO_ZERO_DATE`/`NO_ZERO_IN_DATE` refuse at `CREATE TABLE` (`ERROR 1067 Invalid default value for 'CREATED_DATE'`), so `sql_mode` drops those two (5.x had neither). Result: every column definition equals 5.5's. |
| 4 | Fractions of a second. Connector/J 26 sends milliseconds and 9.7 **rounds** them into the whole-second columns: a date sent at `.789` reads back one second later; a timer due at `.900` of the current second is listed by `findNotOverdueExplicitTimedWorkItemsForStartup` at `.400`, where 5.5 lists it in neither start-up list. 5.5 drops the fraction. Dates are only ever written, never compared as parameters (`Case.xml`: every `#...Date#` is in an `insert` or `set`). | Server setting: `TIME_TRUNCATE_FRACTIONAL` in `sql_mode`, so the fraction is dropped as before. |
| 5 | The `mysql:9.7` server runs with `gtid_mode=ON` and `enforce_gtid_consistency=ON` (seen). The id generators update a MyISAM sequence table inside the engine's transaction after InnoDB rows were written, which 9.7 then refuses: `Statement violates GTID consistency: Updates to non-transactional tables can only be done in either autocommitted statements or single-statement transactions ...` (an engine call that needs a fresh block of ids fails). 5.x had no GTID. | Server settings `gtid_mode = OFF`, `enforce_gtid_consistency = OFF` (the binary log stays on). Not chosen: InnoDB sequence tables, which would undo ids on rollback while Spring keeps its block of 10 in memory, so ids could repeat. |
| 6 | Driver. Connector/J 5.1.5 on 9.7: `Client does not support authentication protocol requested by server` (9.7 uses `caching_sha2_password`); `org.gjt.mm.mysql.Driver` is not in Connector/J 26 (0 classes under `org/gjt`). | `com.mysql:mysql-connector-j` 26.10.0, class `com.mysql.cj.jdbc.Driver`. It logs in with `caching_sha2_password` over TLS by default (seen). |
| 7 | Text outside the tables' character set. Connector/J 5.1.5 talked to the server in its `latin1` (Java `Cp1252`), so a character Latin-1/Windows-1252 cannot hold was stored as `?` (`rü€中` stored as `rü€?`). Connector/J 26 talks `utf8mb4`, and 9.7 (strict) refuses the row: `Incorrect string value: '\xE4\xB8\xAD' for column 'RESOURCE_ID'`. | JDBC URL parameter `characterEncoding=Cp1252`: the driver encodes as 5.1.5 did and `rü€?` is stored again (seen). |
| 8 | Row order without `order by`. For a root case and its subcases, 5.5 lists work items case by case (case id, then work item id); 9.7 reads `operon_task` first when the tables are small (`EXPLAIN`: table scan on `operon_task`, then the case by primary key) and lists them by work item id only. Seen in `findTasksBy_StatusAndRootCaseId` (the host's work item and activity lists of a root case, `CaseSqlMapDao.java:232, 249, 351, 368`) with 1 root case, and in `findAllWorkItemsDueToStartByCronExp` (the order the timer job starts work items) with 300 roots among 2,000 closed cases. Within one case the order is the same on both, so which of two competing work items takes a token does not change. | SQL map: `order by assoc_case.CASE_ID, operon_task.TASK_ID` in the 8 selects that join `operon_case as assoc_case` and are not driven by a token (the same 8 as finding 24 of the [Postgres plan](../261125-2112-convert-operon-from-mysql-to-postgres.md)). With it, 9.7 gives 5.5's order at all three sizes tried (1 root; 300 among 2,000 closed cases of 5 work items; 300 among 20,000 of 1), and 5.5 itself gives the same result as without it. |

Checked and the same on 9.7 with this plan (each through the DAO unless marked): over-long text and NULL text refused with
`DataIntegrityViolationException`, same messages; `ON UPDATE CURRENT_TIMESTAMP` keeps a date the update sets and sets now when it
does not; `latin1_swedish_ci` comparisons (cron text in any letter case or with trailing spaces, the start-up `union`, scheduler
and `config_repository` keys, accented letters) as on 5.5, only the duplicate-key message now names the key
(`'operon_ttl_scheduler.PRIMARY'` instead of `'PRIMARY'`); no reserved word hit (the whole schema, seed and all statements ran);
booleans stored as `1`/`0` and read back `true`/`false`; `count(*)` as `Integer`; a missing case is `null`; a stale lock version
updates 0 rows and raises `DaoLockVersionException`; `findTokenPlaceRefByCaseId` fails as today (`Unknown column
'operon_token_place_PLACE_REF'`); `REPEATABLE-READ` by default; time zone rule unchanged (by reading: `DATETIME` columns hold the
JVM's wall clock and are compared with the server's clock, so JVM and server need the same zone, as today; the container runs in
UTC); integer display widths give deprecation warnings only; the Eclipse `.classpath` files still name the old jar (not part of
the build, left).

### Which changes are Java

None. By kind: **server configuration** (new `operon-mysql.cnf`, findings 3-5); **schema script** (findings 1-2); **SQL map XML**
(`Case.xml`, finding 8); **dependency version** (`operon/pom.xml`, finding 6); **test configuration** (`jdbc.properties`,
findings 6-7); **Docker compose file and script** (new); **README**.

### Layout: one set of files per database

MySQL's files stay together under `operon/src/resources/META-INF/db/mysql/` (schema, drop script, seed, and now the server
settings), beside the existing `db/postgres/`. MySQL gets its **own compose file and project** (`compose.mysql.yaml`, project
`operon-mysql`) and its own script (`scripts/operon-mysql.sh`), because the existing `scripts/operon-db.sh reset` runs
`docker compose down -v` on the `compose.yaml` project: a MySQL service added there would be wiped by every Postgres reset. The
Postgres files (`compose.yaml`, `scripts/operon-db.sh`, `db/postgres/`) are not touched. A second per-database SQL map and Spring
wiring can be added later beside these without moving anything.

### Code changes

**New `operon/src/resources/META-INF/db/mysql/operon-mysql.cnf`** (findings 3-5; mounted by compose; any other MySQL 9.7 server
running Operon needs the same settings):

```ini
# Server settings Operon needs on MySQL 9.7 to behave as on the MySQL 5.x it was written for.
[mysqld]
# A NULL written to a NOT NULL TIMESTAMP stores the current time (two inserts rely on it).
explicit_defaults_for_timestamp = OFF
# 9.7's default without NO_ZERO_DATE and NO_ZERO_IN_DATE (they refuse the schema's implicit TIMESTAMP defaults),
# plus TIME_TRUNCATE_FRACTIONAL (fractions of a second are dropped, not rounded).
sql_mode = ONLY_FULL_GROUP_BY,STRICT_TRANS_TABLES,ERROR_FOR_DIVISION_BY_ZERO,NO_ENGINE_SUBSTITUTION,TIME_TRUNCATE_FRACTIONAL
# The id generators update MyISAM sequence tables inside InnoDB transactions, which GTID consistency refuses.
gtid_mode = OFF
enforce_gtid_consistency = OFF
```

**`operon/src/resources/META-INF/db/mysql/operon-mysql-schema.sql`** (finding 1, four places: lines 11-12, 45-46, 69-70,
106-107). *Before* (`:11-12`):

```sql
create table if not exists operon_case_sequence (id int not null) 
type=MYISAM;
```

*After* (each of the four):

```sql
create table if not exists operon_case_sequence (id int not null) 
ENGINE=MyISAM;
```

Finding 2, *before* (`:114`, shortened here): `` `EVENT` varchar(12) NOT NULL COMMENT 'There are two event types ... 9. OR_CANCEL -
an implicit OR cancellation. See Transition Types for implicit OR 9. M_UNDO user can manually undo a Manually Triggered Activity.
All implicit OR redundant WorkItems associated with undo Activity will also be RE-ENABLED', ``
*After*: the same line with the comment ending `... 9. OR_CANCEL - an implicit OR cancellation. ',` — the text from
`See Transition Types` on is removed (190 characters), leaving the 1024 characters MySQL 5.5 stores (the one `it''s` quote is
before the cut and stays doubled). Nothing else in the line changes.

**`operon/pom.xml`** (finding 6). *Before* (`:28`, `:133-138`):

```xml
		<mysql-connector-java.version>5.1.5</mysql-connector-java.version>
...
		<dependency>
			<groupId>mysql</groupId>
			<artifactId>mysql-connector-java</artifactId>
			<version>${mysql-connector-java.version}</version>
			<type>jar</type>
		</dependency>		
```

*After*:

```xml
		<mysql-connector-j.version>26.10.0</mysql-connector-j.version>
...
		<dependency>
			<groupId>com.mysql</groupId>
			<artifactId>mysql-connector-j</artifactId>
			<version>${mysql-connector-j.version}</version>
			<type>jar</type>
		</dependency>		
```

(Scope stays as today. It brings `com.google.protobuf:protobuf-java` 4.36.1 along, which JDBC does not use; left as published.)

**`operon/src/test/resources/META-INF/jdbc.properties`** (findings 6-7). *Before* (`:11-13`):

```properties
#jdbc.driverClassName=jdbc:mysql://<host>:<port>/<instance>
jdbc.driverClassName=org.gjt.mm.mysql.Driver
jdbc.url=jdbc:mysql://localhost:3306/tailorit
```

*After*:

```properties
#jdbc.driverClassName=jdbc:mysql://<host>:<port>/<instance>
jdbc.driverClassName=com.mysql.cj.jdbc.Driver
jdbc.url=jdbc:mysql://127.0.0.1:23306/tailorit?characterEncoding=Cp1252
```

(`127.0.0.1`, because compose publishes the port on IPv4 loopback only. Port 23306: 3306 is often a developer's own MySQL, and
13306 was in use where this was planned.)

**`operon/src/main/java/com/hoodox/operon/persistence/ibatis/sqlmap/Case.xml`** (finding 8): one line before `</select>` in
each of the 8 selects; nothing else changes. *Before* (`:329-333`):

```xml
	<select id="findTasksBy_StatusAndRootCaseId" resultMap="TaskVoResult">
		<include refid="selectTask_fragment"/>
		  where assoc_case.ROOT_CASE_ID =#rootCaseId#
				and operon_task.TASK_STATUS = #taskStatus#				 		
	</select>
```

*After*:

```xml
	<select id="findTasksBy_StatusAndRootCaseId" resultMap="TaskVoResult">
		<include refid="selectTask_fragment"/>
		  where assoc_case.ROOT_CASE_ID =#rootCaseId#
				and operon_task.TASK_STATUS = #taskStatus#				 		
		  order by assoc_case.CASE_ID, operon_task.TASK_ID
	</select>
```

The same line goes before the closing `</select>` of `findTimeoutActivities` (`:343-354`), `findActivitiesAwaitingRetry`
(`:356-365`), `findActivitiesForStartup` (`:367-377`), `findAutoWorkItemsForStartup` (`:379-390`),
`findOverdueTimedWorkItemsForStartup` (`:392-404`), `findNotOverdueExplicitTimedWorkItemsForStartup` (`:406-435`; after the
sub-select's closing parenthesis, so `assoc_case` is the outer one) and `findAllWorkItemsDueToStartByCronExp` (`:437-456`).
Not changed: `findTasksBy_tokenId_taskStatus`, `findTokensThatEnabledTask` and the case selects (same order on both at every
size tried), `findTasksBy_StatusAndCaseId` (no caller), `findAllExistingOpenCaseCronExp` (its order only decides the order Quartz
jobs are registered in).

**New `compose.mysql.yaml`** (repo root):

```yaml
name: operon-mysql
services:
  mysql:
    image: mysql:9.7
    container_name: operon-mysql
    environment:
      MYSQL_DATABASE: tailorit
      MYSQL_USER: tailorituser
      MYSQL_PASSWORD: tailorituser   # throwaway local dev/test credential, same as jdbc.properties
      MYSQL_RANDOM_ROOT_PASSWORD: "yes"
      TZ: UTC
    ports:
      - "127.0.0.1:${OPERON_MYSQL_PORT:-23306}:3306"
    volumes:
      - operon-mysqldata:/var/lib/mysql
      - ./operon/src/resources/META-INF/db/mysql/operon-mysql.cnf:/etc/mysql/conf.d/operon-mysql.cnf:ro
      - ./operon/src/resources/META-INF/db/mysql/operon-mysql-schema.sql:/docker-entrypoint-initdb.d/10-operon-schema.sql:ro
      - ./operon/src/resources/META-INF/db/mysql/sample-test-data.sql:/docker-entrypoint-initdb.d/20-sample-test-data.sql:ro
    healthcheck:
      test: ["CMD", "mysqladmin", "ping", "-h", "127.0.0.1", "-u", "tailorituser", "-ptailorituser", "--silent"]
      interval: 2s
      timeout: 3s
      retries: 60
volumes:
  operon-mysqldata:
```

The seed is loaded too: the database tests read the registry and the net from `config_repository`. The health check uses TCP
(`-h 127.0.0.1`): the image's first-start server runs the init scripts with networking off, so the check passes only once the
real server is up with schema and seed loaded (seen: first success 0.7 s after the real server started, after both scripts).
MySQL ignores a world-writable option file, so the checkout must not make the `.cnf` file writable by everyone (Verification
checks the settings in the running server).

**New `scripts/operon-mysql.sh`** (executable), the same commands as `scripts/operon-db.sh`, on `compose.mysql.yaml`:

```bash
#!/usr/bin/env bash
# Local development and test database: MySQL in Docker (compose.mysql.yaml at the repo root).
set -euo pipefail
cd "$(dirname "$0")/.."

compose() {
  docker compose -f compose.mysql.yaml "$@"
}

usage() {
  cat >&2 <<'USAGE'
Usage: scripts/operon-mysql.sh <command>

  Command  Does
  up       docker compose up -d --wait mysql (creates the database and loads schema and seed data on first run)
  down     docker compose stop mysql (keeps the data)
  reset    docker compose down -v then up (drops the volume: empty database, schema and seed data reloaded)
  mysql    the mysql client on the database, as tailorituser "$@"
  status   docker compose ps mysql
  logs     docker compose logs --tail=100 mysql
USAGE
}

up() {
  compose up -d --wait mysql
}

command="${1:-}"
case "$command" in
  up)
    up
    ;;
  down)
    compose stop mysql
    ;;
  reset)
    compose down -v
    up
    ;;
  mysql)
    shift
    compose exec -e MYSQL_PWD=tailorituser mysql mysql -u tailorituser tailorit "$@"
    ;;
  status)
    compose ps mysql
    ;;
  logs)
    compose logs --tail=100 mysql
    ;;
  *)
    usage
    exit 2
    ;;
esac
```

**`README.md`**. *Before* (`:10-12`):

```markdown
The database tests are left out of the normal build. `-Pdb-tests` adds them; it needs the database from
[Plan 2](todos/done/261125-2111-docker-postgres-database-for-dev-and-test.md) and passes once
[Plan 3](todos/261125-2112-convert-operon-from-mysql-to-postgres.md) is done.
```

*After*:

```markdown
The database tests are left out of the normal build. `-Pdb-tests` adds them; they run against the MySQL database below
(`scripts/operon-mysql.sh up` first).
```

A new section after "Building", before "Local database (PostgreSQL in Docker)":

```markdown
## Local database (MySQL in Docker)
Operon runs on MySQL 9.7 (LTS). You need Docker with Compose v2. From the repo root:

    scripts/operon-mysql.sh up       # start; loads the schema and the sample data on first start
    scripts/operon-mysql.sh down     # stop; keeps the data
    scripts/operon-mysql.sh reset    # drop the data and start again with a fresh schema
    scripts/operon-mysql.sh mysql    # open the mysql client on the database

Connect with `jdbc:mysql://127.0.0.1:23306/tailorit?characterEncoding=Cp1252` and the driver `com.mysql.cj.jdbc.Driver`, user
and password `tailorituser` (throwaway values, for local use only). To use another port, set `OPERON_MYSQL_PORT`.

Any other MySQL 9.7 server that runs Operon needs the settings in
`operon/src/resources/META-INF/db/mysql/operon-mysql.cnf`, and its JDBC URL needs `characterEncoding=Cp1252`; without them
work items cannot be enabled, dates are rounded instead of cut to the second, and text is stored differently.
The schema loads only on first start, so run `scripts/operon-mysql.sh reset` after editing a script under
`operon/src/resources/META-INF/db/mysql/`. `reset` deletes all data in this database.
```

The last line of the Postgres section (`:28-29`, "Once Plan 3 is done, the tests use this database ...") stays as it is.

## Scope

- **In:** what today's code (today's libraries, Java level as on `master`) needs to run on MySQL 9.7: the findings above, the
  compose service, script and README.
- **Out:** every other library upgrade (the next plan, `261125-2113`); PostgreSQL (the last plan); behaviour under colliding
  transactions (user's decision); integer display widths and the Eclipse `.classpath` files (warnings or not built); making the
  sample net load (Plan 1's baseline).

## Database changes per scenario

Labels: **real** = printed on 2026-11-28 by throwaway servers, *today* = MySQL 5.5.62 + Connector/J 5.1.5, *after* = MySQL
9.7.4 + Connector/J 26.10.0 with this plan's settings; the out-of-the-box 9.7 result is the real error text from the same runs.
Blocks show only the keys and the columns that matter; other columns are omitted (see the ERD).

### S1 — The engine enables three work items from one token

**In plain words.** When a work item becomes possible, the engine records which token made it possible, without giving a time,
and MySQL fills in "now". On a new MySQL as installed, that record is refused and the case cannot go on. With this plan's server
settings the new MySQL fills in "now" again.

| | Today | After this plan |
|---|---|---|
| The three records are saved | Yes, with the current time | Yes, with the current time |
| New MySQL without the settings | — | Refused: nothing saved |

`operon_token_enabled_task` after `insertTokenEnbaledTask` (`insert into operon_token_enabled_task (TOKEN_ID, TASK_ID,
CREATED_DATE) values (1, <task>, NULL)`) for tasks 1-3 (**real**, today and after print the same rows, each at its own run's
time):

```
select TOKEN_ID, TASK_ID, CREATED_DATE from operon_token_enabled_task where TOKEN_ID = 1 order by TASK_ID;

+----------+---------+---------------------+
| TOKEN_ID | TASK_ID | CREATED_DATE        |
+----------+---------+---------------------+
|        1 |       1 | 2026-11-28 00:00:27 |   <- new
|        1 |       2 | 2026-11-28 00:00:27 |   <- new
|        1 |       3 | 2026-11-28 00:00:27 |   <- new
+----------+---------+---------------------+
3 rows in set
```

Out of the box 9.7: `result: DataIntegrityViolationException / Column 'CREATED_DATE' cannot be null`, 0 rows (nothing was added).

WRITTEN: `operon_token_enabled_task`. UNCHANGED: every other table (`operon_time_trigger_scheduler` behaves the same way for an
implicit timer).

### S2 — A case is saved with dates that have milliseconds

**In plain words.** Java dates carry milliseconds; the columns keep whole seconds. Today the milliseconds are simply dropped. A
new MySQL as installed rounds them, so a date can move to the next second; with this plan they are dropped again.

`operon_case` after `insertCase` with expiry, updated and created dates at `.789` (**real**; after prints the same pattern):

```
select CASE_ID, EXPIRY_DATE, UPDATED_DATE, CREATED_DATE from operon_case where CASE_TYPE_REF = 'seconds';

+---------+---------------------+---------------------+---------------------+
| CASE_ID | EXPIRY_DATE         | UPDATED_DATE        | CREATED_DATE        |
+---------+---------------------+---------------------+---------------------+
|     307 | 2026-11-29 00:00:24 | 2026-11-28 00:00:24 | 2026-11-28 00:00:24 |   <- new
+---------+---------------------+---------------------+---------------------+
1 row in set
```

Sent at `00:00:24.789`: stored `00:00:24` today and after; out of the box 9.7 stores `00:00:25` (read back +1000 ms).

WRITTEN: `operon_case` (one row). UNCHANGED: every other table.

### S3 — An audit row names a resource with a character Latin-1 cannot hold

**In plain words.** The tables store Western European text. Today a character outside it is saved as `?`. A new MySQL as
installed refuses the whole row; with this plan it is saved as `?` again.

`operon_event_audit` after `insertEventAudit` with `RESOURCE_ID` = `rü€中` (**real**, the same row today and after; shown in hex
because the column is Latin-1: `72` r, `FC` ü, `80` €, `3F` ?):

```
select EVENT_AUDIT_ID, CASE_ID, hex(RESOURCE_ID) from operon_event_audit where EVENT_AUDIT_ID = 621;

+----------------+---------+------------------+
| EVENT_AUDIT_ID | CASE_ID | hex(RESOURCE_ID) |
+----------------+---------+------------------+
|            621 |     309 | 72FC803F         |   <- new
+----------------+---------+------------------+
1 row in set
```

Out of the box 9.7: `result: Incorrect string value: '\xE4\xB8\xAD' for column 'RESOURCE_ID'`, nothing added.

WRITTEN: `operon_event_audit` (one row). UNCHANGED: every other table.

### S4 — The host asks for the open work items of a root case that has two subcases

**In plain words.** The host shows the work items of a case and its subcases. Today they come back case by case. A new MySQL as
installed returns them mixed, in creation order; with this plan's sort the list is case by case again. Nothing is saved.

Root case 1 with subcases 2 and 3, 20 enabled work items created in turn across the cases (**real**, from the statement check's
data; `TASK_ID:CASE_ID`, in the order returned):

```
select operon_task.TASK_ID, operon_task.CASE_ID from operon_task
  inner join operon_case as assoc_case on operon_task.CASE_ID = assoc_case.CASE_ID
 where assoc_case.ROOT_CASE_ID = 1 and operon_task.TASK_STATUS = 'enabled';

today (5.5):            1:1 3:1 6:1 8:1 11:1 13:1 16:1 18:1 2:2 5:2 7:2 10:2 12:2 15:2 17:2 20:2 4:3 9:3 14:3 19:3
9.7, no order by:       1:1 2:2 3:1 4:3 5:2 6:1 7:2 8:1 9:3 10:2 11:1 12:2 13:1 14:3 15:2 16:1 17:2 18:1 19:3 20:2
9.7, this plan's sort:  1:1 3:1 6:1 8:1 11:1 13:1 16:1 18:1 2:2 5:2 7:2 10:2 12:2 15:2 17:2 20:2 4:3 9:3 14:3 19:3
(20 rows each)
```

The DAO's `findWorkItemsFromRootCaseId` returned the same three orders. READ only: `operon_task`, `operon_case`. WRITTEN: none.

## Implementation

**Folders touched** (no `.claude/rules/` exists in this repo, so no scoped rule applies to any of them):
- repo root (`compose.mysql.yaml`, `README.md`) → no scoped rule
- `scripts/` → no scoped rule
- `operon/` (`pom.xml`) → no scoped rule
- `operon/src/resources/META-INF/db/mysql/` → no scoped rule
- `operon/src/main/java/com/hoodox/operon/persistence/ibatis/sqlmap/` (`Case.xml` only) → no scoped rule
- `operon/src/test/resources/META-INF/` → no scoped rule

**Flow:** none — no runtime flow changes: the same statements run in the same order; only server settings, schema text, the
driver and a sort order change.

Work on a branch from `origin/master` (for example `modernise-operon-0-mysql-9.7`), not on the Postgres branch.

1. Server settings
   - new: `operon/src/resources/META-INF/db/mysql/operon-mysql.cnf` (Approach, findings 3-5), mode `0644`
2. Schema script
   - edit: `operon/src/resources/META-INF/db/mysql/operon-mysql-schema.sql` — `type=MYISAM` → `ENGINE=MyISAM` (lines 12, 46, 70,
     107); cut the `EVENT` comment (line 114) as in Approach. The drop script and `sample-test-data.sql` stay unchanged.
3. Driver
   - edit: `operon/pom.xml` — property (line 28) and dependency (lines 133-138) as in Approach
4. Test configuration
   - edit: `operon/src/test/resources/META-INF/jdbc.properties` — lines 12-13 as in Approach (line 11, a comment, stays)
5. Row order
   - edit: `operon/src/main/java/com/hoodox/operon/persistence/ibatis/sqlmap/Case.xml` — the `order by` line in the 8 selects
6. Docker and script
   - new: `compose.mysql.yaml`; new: `scripts/operon-mysql.sh` (`chmod +x`, and `git update-index --chmod=+x`)
7. Docs
   - edit: `README.md` — as in Approach
8. Run `## Verification`; record the results in a dated Status note.

## Verification

From the branch, at the repo root. These steps write only to the local MySQL container's database.

```bash
scripts/operon-mysql.sh reset
scripts/operon-mysql.sh logs | grep -E "running /docker-entrypoint-initdb.d|\[ERROR\]"
```
Expected: `... running /docker-entrypoint-initdb.d/10-operon-schema.sql` and `... 20-sample-test-data.sql`; no `[ERROR]`.

```bash
scripts/operon-mysql.sh mysql -N -e "select @@version, @@explicit_defaults_for_timestamp, @@sql_mode, @@gtid_mode, @@enforce_gtid_consistency;
  select engine, count(*) from information_schema.tables where table_schema = 'tailorit' group by engine order by engine;
  select FILE_NAME, length(CONTENT), left(sha2(CONTENT, 256), 12) from config_repository order by FILE_NAME;"
```
Expected: `9.7.<n>  0  ONLY_FULL_GROUP_BY,STRICT_TRANS_TABLES,ERROR_FOR_DIVISION_BY_ZERO,NO_ENGINE_SUBSTITUTION,TIME_TRUNCATE_FRACTIONAL  OFF  OFF`
(if `explicit_defaults_for_timestamp` is `1`, the `.cnf` file was ignored: check it is not world-writable); `InnoDB 9`,
`MyISAM 4`; the four seed rows of *Tables involved* with the same lengths and hashes.

Server rules (findings 3-5), with throwaway rows, then a reset:

```bash
scripts/operon-mysql.sh mysql -N -e "
  insert into operon_token values (90001,'free',null,0,'2001-02-03 04:05:06.789','2001-02-03 04:05:06.789');
  select 'fraction', UPDATED_DATE, CREATED_DATE from operon_token where TOKEN_ID = 90001;
  insert into operon_token values (90002,'free',null,0,null,null);
  select 'null', UPDATED_DATE = CREATED_DATE, CREATED_DATE > now() - interval 5 second from operon_token where TOKEN_ID = 90002;
  update operon_token set TOKEN_STATUS = 'locked', UPDATED_DATE = '2002-01-01 00:00:00.9' where TOKEN_ID = 90001;
  select 'explicit', UPDATED_DATE from operon_token where TOKEN_ID = 90001;
  update operon_token set TOKEN_STATUS = 'consumed' where TOKEN_ID = 90001;
  select 'implicit', UPDATED_DATE > now() - interval 5 second from operon_token where TOKEN_ID = 90001;
  start transaction; insert into operon_token values (90003,'free',null,0,now(),now());
  update operon_case_sequence set id = last_insert_id(id + 10); commit;
  select 'mixed', count(*) from operon_token where TOKEN_ID = 90003;" \
&& scripts/operon-mysql.sh reset
```
Expected, exactly what MySQL 5.5.62 printed for the same lines: `fraction 2001-02-03 04:05:06 2001-02-03 04:05:06`,
`null 1 1`, `explicit 2002-01-01 00:00:00`, `implicit 1`, `mixed 1`, no error. (Out of the box 9.7 rounds to `:07`, refuses
the NULL row, and refuses the mixed transaction.)

Build and tests:

```bash
mvn -B clean install
grep -h "Tests run" hoodox-commons/target/surefire-reports/*.txt operon/target/surefire-reports/TestSuite.txt
scripts/operon-mysql.sh up && mvn -B -Pdb-tests -pl operon verify
grep -E "Tests run|<<< FAILURE|Caused by: java.lang.ClassCastException" operon/target/surefire-reports/TestSuite.txt | sort | uniq -c
grep -cE "CommunicationsException|Access denied|cannot be null|Incorrect string value|GTID consistency" operon/target/surefire-reports/TestSuite.txt
```
Expected (the baseline of [Plan 1](261125-2110-rebuild-hoodox-commons-module.md), *Test results today*):
- `mvn -B clean install`: `BUILD SUCCESS`; `hoodox-commons` `Tests run: 28, Failures: 0`; `operon` `Tests run: 9, Failures: 2`,
  the two named failures `testCleanupWoped_OR_Split_forOperon` (`OpnmlJaxHelperTest.java:100`) and `testLoadCaseTypeManager`
  (`ClassCastException` at `WopedJAXBHelper.java:324`).
- `-Pdb-tests`: `BUILD SUCCESS`; `Tests run: 14, Failures: 7, Errors: 0, Skipped: 0`: those two, plus the 5 `WorkflowEngineTest`
  tests (`testCancelCase`, `testOpenCase`, `testOpenCaseCancelOrderRoute`, `testOpenCaseDifferentRoute`,
  `testSuspendAndResumeCase`), each failing in about 0.1 s with `Caused by: java.lang.ClassCastException ... TransitionType cannot
  be cast to ... PlaceType` after reading the registry and the net from `config_repository` on MySQL (seen while planning: 10
  reads of `config_repository`, 2 per test). The last `grep -c` prints `0`. This is exactly the result of the original toolchain
  on MySQL 5.5 (Plan 1, *Original toolchain, re-run*). Counter-check: with `scripts/operon-mysql.sh down` the count is the same
  (14 run, 7 failures) but the 5 tests each wait about 2.5 minutes and fail with `Communications link failure` instead of the
  cast (seen while planning: 734 s in all), so the quick cast proves they read MySQL.
- `git diff --name-only origin/master -- '*.java'` prints nothing (no Java change), and
  `git diff --name-only origin/master -- compose.yaml scripts/operon-db.sh operon/src/resources/META-INF/db/postgres` prints
  nothing (Postgres files untouched).
- `git status` shows only the files named in *Implementation*.

**Corrections after the audit (2026-12-01); where they differ from the findings and the bullets below, these apply.**
- *Row order (finding 8):* MySQL 5.5 has no single fixed order for the 8 sorted selects. It usually lists case by case, but on
  small tables it can switch to a full scan of `operon_task` and list by work item id. With the `order by`, 9.7 matched
  5.5-with-the-same-`order by` in all 1,462 multi-row results the audit compared, and differed from today's unsorted 5.5 in 7
  of them, all that small-table shape (for example 5.5 returned task:case `5:1 6:2 7:1 9:1`, the branch `5:1 7:1 9:1 6:2`). It
  can change the host's list order, the order in which independent items are processed at restart, and so audit ids. No change
  to which of two work items sharing a token wins was found. The `order by` stays: without it 9.7 differed about 230 times.
- *Text (finding 7):* with `characterEncoding=Cp1252` reads are identical, but two kinds of character are written differently
  from Connector/J 5.1.5: a character outside the basic plane, such as an emoji, was stored as `??` and is now `?`; U+FFFD was
  stored as byte 0x9D (read back as U+FFFD) and is now `?`. By length arithmetic (not run), a value that was too long only
  because such a character counted twice is now accepted.
- *Counter-check timing:* with MySQL down the 5 engine tests failed at once with `Connection refused` (builder and auditor),
  not after about 2.5 minutes each. The proof is the cause: the cast appears only with MySQL running.
- So the planning claim of "the same result" holds apart from these differences, besides those already recorded.

**What this proves and what it cannot.**
- *Proven while planning* (throwaway containers, recorded above, not repeatable from the repo because the statement check is not
  part of it): every statement the engine can reach, filled as the engine fills it through the real `caseDao`, gives the same
  result on MySQL 9.7 with this plan as on MySQL 5.5 with Connector/J 5.1.5 (77 + 6 + 15 + 3 × 12 checks), including NULL dates,
  whole seconds, text outside Latin-1, letter case and trailing spaces, and row order at three sizes.
- *Proven by the steps above*: the server loads the schema and seed, runs with the settings, applies the date and GTID rules as
  5.5 did, and the build and database tests give today's baseline while connecting to MySQL 9.7.
- *Cannot be proven*: the engine end to end (open a case, fire, finish), because the sample net does not load on today's code
  (Plan 1's baseline), so no test gets past the engine's constructor; the original server's settings (time zone, a non-default
  `sql_mode`), which are unknowable (the comparison is with MySQL 5.5's defaults, the same in 5.0 and 5.1 for these rules);
  behaviour when transactions collide (not pursued, user's decision).

## Risks & rollback

- `explicit_defaults_for_timestamp` is deprecated ("will be removed in a future release", logged at start-up), and 9.7 warns that
  `NO_ZERO_DATE` will be merged into strict mode. Within the 9.7 LTS series nothing is removed (MySQL's LTS rule), so this holds
  for 9.7.x; the next LTS needs a fresh check, and an inserted-NULL rule in the schema would then replace the setting.
- A shared MySQL server may refuse to turn GTID off (it is a server-wide replication setting). Operon then cannot take ids inside
  its transactions there; recorded in the README; changing the sequence tables would change id behaviour, so it is not done here.
- The `.cnf` file is ignored if world-writable; Verification checks the live settings.
- Rollback: revert the branch's commits; nothing outside the repo and the local `operon-mysql` container and volume is touched
  (`scripts/operon-mysql.sh reset` or `docker compose -f compose.mysql.yaml down -v` removes those).

## Dependencies

### Blocks this plan (must be done first)
- [Rebuild hoodox-commons](261125-2110-rebuild-hoodox-commons-module.md) (loop #1) — DONE (merged): the build and the test
  baseline this plan keeps.

### Blocked by this plan (cannot start until this is done)
- [Upgrade Java, libraries and Maven](../261125-2113-upgrade-java-libraries-and-maven-to-latest.md) (loop #4) — waits on this plan:
  it is to be re-planned to run on MySQL 9.7 with this plan's driver, settings and compose service.
- [Postgres support](../261125-2112-convert-operon-from-mysql-to-postgres.md) (loop #3) — goes last; to be re-reviewed so that it
  adds Postgres beside MySQL (user, 2026-11-27) rather than replacing it.

## Status

- 2026-11-28 (operon): PLANNED — written by the owning team as entry #0 of the loop, from `origin/master`. Target MySQL 9.7 LTS
  (image `mysql:9.7`, server 9.7.4) with Connector/J 26.10.0, both checked against official sources and by running. Eight
  findings from running today's files on 9.7 against MySQL 5.5 through the real DAO; each is closed by server settings,
  schema text, the driver, the JDBC URL or a sort order in the SQL map; no Java change. The ERD is the owning team's own
  (self-approved), checked with `h:mermaid-check`. Left at `PLANNED` on the user's instruction of 2026-11-27 (do the MySQL step first, make no code changes): nothing is built until the user approves it.
- 2026-12-01 (operon): APPROVED — by the user approved #0. This lifts the earlier no-code-changes hold for this
  plan only. Pushing, the pull request and the merge are to be confirmed with the user.
- 2026-12-01 (operon): IN PROGRESS — dispatched to a builder subagent (sonnet, high) on branch
  `modernise-operon-0-mysql-upgrade`, cut from `master`.
- 2026-12-01 (operon): IN PROGRESS — built as in *Implementation* (steps 1-7), commit `db43950` (local, not pushed), no
  `.java` file changed. *Verification*, MySQL 9.7.4: reset ran both init scripts, no `[ERROR]` in the full log; settings,
  `InnoDB 9` / `MyISAM 4` and the four seed rows as expected; server rules printed the five expected lines, no error;
  `mvn -B clean install` BUILD SUCCESS (`hoodox-commons` 28 run, 0 failures; `operon` 9 run, the 2 named failures);
  `-Pdb-tests` BUILD SUCCESS, 14 run, 7 failures, 0 errors, 5 `ClassCastException`, last `grep -c` 0 (the five engine
  tests took 0.10-0.15 s each, except `testOpenCaseCancelOrderRoute` at 0.69 s); both `git diff --name-only` checks print
  nothing; the commit holds only the eight files of *Implementation* (the other `git status` entries are `todos/` files,
  not part of it). Counter-check with MySQL stopped: same counts, no cast, all five engine tests fail with
  `Communications link failure` (`Connection refused`), but at once (under 0.4 s each, whole Maven run 4 s), not after
  about 2.5 minutes each as seen while planning; the cast still appears only with MySQL running. Extra read-only check:
  the eight selects with the new `order by`, taken from `Case.xml` with literal values, run on MySQL 9.7 (no work-item
  rows, so this shows the SQL is valid, not the row order).
- 2026-12-01 (operon): IN PROGRESS — built as `db43950`; every Verification item passes, re-run by an independent audit,
  which also compared the real DAO against MySQL 5.5 with the old driver: the code can be merged as is. Its two findings are
  record accuracy (row order, two kinds of character), added under *Verification*; no code change. Left, one line each:
  README nits (no note that the JVM and server need the same time zone; wording of the non-Latin-1 sentence; the Postgres
  section and `-Pdb-tests` wording), because none is a violation of the plan. Waits for the user before push, pull request
  and merge; `DONE` follows.
- 2026-12-03 (operon): the user accepted the list-order difference: the `order by` stays.
- 2026-12-04 (operon): the user accepted the difference in how an emoji and U+FFFD are written.
- 2026-12-08 (operon): DONE — implemented (`db43950`), verified (every Verification item re-run by an independent audit, which also
  compared the real DAO against MySQL 5.5 with the old driver), both differences accepted by the user, pull request raised: https://github.com/hoodox/operon/pull/4.
  The user asked for the new quotes in the plans to be reworded before the push; done. Archived to `todos/done/`.
