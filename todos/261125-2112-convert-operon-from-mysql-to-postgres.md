# Plan: Convert Operon's schema, SQL map, configuration and seed data from MySQL to PostgreSQL

**Status:** IN PROGRESS / RE-REVIEW DONE
**Loop:** [Modernise Operon](261126-0754-modernise-operon-loop.md)

## Context

Operon was written against MySQL: the JDBC driver is `mysql-connector-java 5.1.5` with the class `org.gjt.mm.mysql.Driver`, ids
come from MySQL-style "sequence tables" through Spring's `MySQLMaxValueIncrementer`, and the seed data is a MySQL dump. A
PostgreSQL schema script already exists (`operon/src/resources/META-INF/db/postgres/operon-postgres-schema.sql`, 162 lines, the
same 13 tables as the 138-line MySQL one) but it has never been run against the code.

The user decided to move to **PostgreSQL, run in Docker for development and testing**. This plan does the switch: it reviews the
Postgres script line by line against the MySQL script and the iBatis SQL map
`operon/src/main/java/com/hoodox/operon/persistence/ibatis/sqlmap/Case.xml` (484 lines), fixes what would break, writes a Postgres
seed script, replaces the driver and the id generators, and points the tests at the Docker database from
[the Docker database plan](done/261125-2111-docker-postgres-database-for-dev-and-test.md). MySQL support is removed, not kept beside it.

**Rule for this whole effort (user, 2026-11-26): modernisation keeps every feature behaving exactly as it does on MySQL today.** A
change is in this plan only when Postgres cannot run the code without it, and then it reproduces what MySQL does; anything else
is left as is.

The review found that the code would not run on Postgres as it is (details in *Approach*): one update statement uses syntax
Postgres rejects; six queries compare a text column with the number `1`; two columns get Java `boolean` values that Postgres will
not store in a text or small-integer column; MySQL's id generator and seed script use MySQL-only SQL; and the existing Postgres
"last updated" trigger overwrites the timestamp the code writes, where MySQL keeps it.

The re-review of 2026-11-27 (after the first build, findings 13-18) audited every statement the engine can reach, as the engine
fills it, on MySQL 5.5 and Postgres 19, and found four more places where Postgres works differently from what the code gets from
MySQL today: two inserts send no date, which MySQL fills with the current time and Postgres refuses (the engine would fail every
time it enables a work item); MySQL keeps whole seconds, Postgres keeps milliseconds; MySQL's "now" is the time the statement
started, Postgres's is the time the transaction started; and MySQL happens to return rows in id order, which decides which of two
competing work items starts first, while Postgres returns them in storage order. Each is reproduced below. Everything else the audit
checked behaves the same on both, or cannot differ in what Operon does (finding 18).

An independent audit of the built commits, and the owning team's re-review after it (2026-11-27, findings 19-24), found that the
first re-review had reasoned about the SQL text only, and had missed four things that come from the database's *rules* rather
than its syntax. In plain words:

- **Letter case and trailing spaces.** MySQL compared text ignoring letter case and trailing spaces (`'mon'` = `'MON '`); Postgres
  compares exactly. Operon depends on that in three places: the scheduler that fires timers looks rows up by a cron text that the
  Quartz library has turned into capitals (a net that writes `mon-sun` would never fire on Postgres); the workflow files are
  looked up by application, server and file name; and two scheduler names of one case that differ only in case were refused by
  MySQL as duplicates.
- **What a transaction sees.** MySQL showed each transaction the database as it was at that transaction's first read; Postgres
  (by default) shows every new statement the latest committed data. When two things happen at once (startup while jobs finish, or
  two competing timers firing together), Operon then takes different decisions on Postgres.
- **Row order across a case and its subcases.** MySQL listed work items case by case; the first re-review sorted them by work item
  number only, which mixes a parent's and its subcases' items in a different order.

All four are reproduced (task 10); the one MySQL rule that is deliberately not reproduced (accented letters equal to plain ones,
e.g. `ü` = `y`) is recorded with its reason in finding 21.

A second audit (of `cdf39a2`, task 10) and the owning team's re-review after it (2026-11-27, findings 25-29) found that the
database's *locking* rules matter too, not only what a transaction sees. In plain words:

- **A job started too early.** When an activity is retried, the engine asks the scheduler to finish it *before* its own change is
  saved. MySQL made that job wait until the change was saved; Postgres does not wait and the job fails (seen with the real
  scheduler: 0 failures in 300 on MySQL, 223 on Postgres's default setting, 10 with task 10's setting). Resuming a case does the
  same with its timers. Task 11 makes those jobs start once the change is saved (or undone), on every option below.
- **Task 10's way of copying MySQL's "what a transaction sees" has a price:** with a J2EE server's transaction manager every
  engine call fails (finding 25), and a host application's own SQL inside an engine step can now fail where MySQL waited and
  succeeded (finding 27). Postgres's default setting has neither problem but differs from MySQL when two jobs work on the same
  case at the same instant. **Which one to use is the user's decision (Open question 2)**; no option matches MySQL in every case.

**Is this a data-touching plan?** Yes. It re-creates the same 13 tables and keeps every table, column name and relationship, but it
changes the type of two columns (to hold what the Java code actually writes), replaces the four sequence tables with real
sequences, adds the indexes MySQL already has (and, task 10, three unique indexes that give the text keys MySQL's
case-insensitive uniqueness), replaces the stored function with one that applies MySQL's date rules, and changes
15 of the 29 statements in the SQL map (the `SET` clause, `= true`, the database clock, `order by`, and since task 10 the cron
comparisons); task 10 also changes the `config_repository` query in `hoodox-commons`. Each of those is in the
skill's definition (a column, an index, a stored procedure, a query). So `## Tables involved` is included below. There is no
`## Database changes per scenario`: no entry point changes and every scenario reads and writes the same rows, times and order as
on MySQL, apart from the two column types shown in *Tables involved*.

Intended outcome: every SQL statement the code runs works against the Dockerised Postgres and stores and matches the same rows
(the same dates, to the second, and the same row order) MySQL does; the test suite gives the same result as on MySQL (the baseline in
[Plan 1](done/261125-2110-rebuild-hoodox-commons-module.md) → *Test results today*); nothing in the repo refers to MySQL any more.

## Tables involved

Source: the schema script as this plan leaves it (`operon-postgres-schema.sql`), which keeps the column list of today's script
line for line; types use Postgres short names. **No live database was available to read rows or the catalog from** (nothing runs
the Postgres script today, and there is no non-production environment), so names come from the script, and the rows below are
labelled **example** or **derived**, except the `config_repository` row, read from a throwaway MySQL 5.5 loaded with the repo's
own scripts (2026-11-26).

```mermaid
erDiagram
    operon_case ||--o{ operon_case : "root_case_id"
    operon_case |o--o{ operon_case : "parent_case_id"
    operon_case ||--o{ operon_ttl_scheduler : "case_id"
    operon_case ||--o{ operon_task : "case_id"
    operon_case ||--o{ operon_token_place_ref : "case_id"
    operon_case ||--o{ operon_event_audit : "case_id"
    operon_task |o--o{ operon_event_audit : "task_id"
    operon_task ||--o{ operon_time_trigger_scheduler : "task_id"
    operon_task ||--o{ operon_token_enabled_task : "task_id"
    operon_token ||--o{ operon_token_enabled_task : "token_id"
    config_repository {
        varchar application_name PK
        varchar server_id PK
        varchar file_name PK
        text content
        timestamptz updated_date
        timestamptz created_date
    }
    operon_case {
        bigint case_id PK "from sequence operon_case_sequence"
        bigint root_case_id FK "NOT NULL"
        bigint parent_case_id FK "NULL for a root case"
        varchar case_type_ref
        varchar root_case_type_ref
        varchar case_status
        timestamptz expiry_date
        int lock_version
        timestamptz updated_date
        timestamptz created_date
    }
    operon_ttl_scheduler {
        bigint case_id PK, FK
        varchar scheduler_ref PK
        varchar cron_exp
        timestamptz updated_date
        timestamptz created_date
    }
    operon_task {
        bigint task_id PK "from sequence operon_task_sequence"
        bigint case_id FK "NOT NULL"
        varchar task_status
        timestamptz trigger_time
        varchar wfnet_transition_ref
        bool start_at_startup "CHANGED (this plan): was varchar(1)"
        timestamptz in_progress_timeout_date
        int retry_count "CHANGED (this plan): was smallint"
        int priority_weighting "CHANGED (this plan): was smallint"
        timestamptz expected_completion_date
        timestamptz actual_completion_date
        int lock_version
        timestamptz updated_date
        timestamptz created_date
    }
    operon_token {
        bigint token_id PK "from sequence operon_token_sequence"
        varchar token_status
        bigint lock_by_task_id "no foreign key"
        int lock_version
        timestamptz updated_date
        timestamptz created_date
    }
    operon_token_place_ref {
        bigint token_id "no foreign key, no primary key"
        bigint case_id FK "NOT NULL"
        varchar place_ref
        varchar place_ref_type
        timestamptz updated_date
        timestamptz created_date
    }
    operon_token_enabled_task {
        bigint token_id FK "NOT NULL"
        bigint task_id FK "NOT NULL"
        timestamptz created_date
    }
    operon_event_audit {
        bigint event_audit_id PK "from sequence operon_event_audit_sequence"
        bigint case_id FK "NOT NULL"
        bigint task_id FK "NULL for a case event"
        varchar event
        varchar initial_status
        varchar final_status
        bool success_ind "CHANGED (this plan): was smallint"
        varchar resource_id
        varchar error_code
        varchar error_detail
        timestamptz created_date
    }
    operon_time_trigger_scheduler {
        bigint task_id PK, FK
        varchar scheduler_ref PK
        varchar cron_exp
        timestamptz updated_date
        timestamptz created_date
    }
```

**`config_repository` stands alone: it holds the workflow XML files themselves (read by `ConfigurationHelper` when
`useDatabase=true`), and nothing points at it.** The four `operon_*_sequence` tables of today's script become real sequences of
the same names (no columns, so not drawn).

| Part | Reads | Writes |
|---|---|---|
| `ConfigurationHelper` (`hoodox-commons`; changed by task 10: names compared ignoring letter case and trailing spaces, finding 21) | `config_repository` (through the new unique index `config_repository_key_ci`) | nothing |
| `insertTimeToLiveScheduler`, `insertTimeTriggerScheduler` (SQL unchanged; new unique indexes `*_key_ci` refuse a scheduler name that differs only in case or trailing spaces, finding 21) | — | `operon_ttl_scheduler`, `operon_time_trigger_scheduler` (insert) |
| `findAllCasesDueToExpireByCronExp`, `findAllWorkItemsDueToStartByCronExp`, `findAllExistingOpenCaseCronExp` (changed by task 10: cron text compared ignoring letter case and trailing spaces; the startup list drops spellings that differ only in that, findings 19-20) | `operon_case`, `operon_task`, `operon_ttl_scheduler`, `operon_time_trigger_scheduler` | nothing |
| every engine and audit transaction (changed by task 10: `REPEATABLE READ`, finding 22; the three lock-versioned updates count a serialization failure as 0 rows, finding 23; **kept, changed or reverted by task 12 according to Open question 2**) | all | all |
| `excuteASingleActivityAwaitingRetry`, `manuallyResumeCase` (task 11: the Quartz job they register starts only once their transaction has ended, finding 26) | as today | as today (no SQL change) |
| `insertCase`, `updateCaseStatus` (changed: `SET` clause) | `operon_case` | `operon_case` (insert, update) |
| 5 startup / cron selects, 6 places (changed: `start_at_startup = true`) | `operon_task`, `operon_case`, `operon_time_trigger_scheduler` | nothing |
| 13 multi-row selects (changed: `order by` id, finding 16; 8 of them `order by` case then work item since task 10, finding 24); 6 of them also compare with the database clock (changed, finding 15) | `operon_case`, `operon_task`, `operon_token`, `operon_token_enabled_task`, `operon_ttl_scheduler`, `operon_time_trigger_scheduler` | nothing |
| `findTokenPlaceRefByCaseId` (unchanged, see finding 4) | `operon_token_place_ref`, `operon_token` | nothing |
| `insertTask`, `updateTaskStatus` | `operon_task` | `operon_task` (insert, update) |
| `insertTokenEnbaledTask`, `insertTimeTriggerScheduler` (unchanged; send no date, finding 13) | — | `operon_token_enabled_task`, `operon_time_trigger_scheduler` (insert) |
| `insertEventAudit` | — | `operon_event_audit` (insert) |
| id generators (changed: `PostgreSQLSequenceMaxValueIncrementer`) | the 4 sequences (`nextval`) | the 4 sequences (advance) |
| `operon_date_rules()` trigger on all 9 tables with dates (changed: replaces `update_timestamp()`, findings 8, 13, 14) | the inserted or updated row | its date columns (whole seconds; NULL `updated_date`/`created_date` → now; `updated_date` on update) |
| seed script `sample-test-data.sql` (new, Postgres) | — | `config_repository` (4 inserts, test database only) |

`config_repository` — what the seed loads, the row the test context reads (**real**: read on 2026-11-26 from a throwaway MySQL
5.5.62 loaded with today's `operon-mysql-schema.sql` and `sample-test-data.sql`; MySQL drops the six single backslashes of the
Windows path in this literal, finding 11, and the Postgres seed must give the same 311 characters):

```
select application_name, server_id, file_name, length(content) as content_chars
  from config_repository
 where application_name = 'tailorit' and server_id = 'default' and file_name = 'OperonRegistery.xml';

 application_name | server_id |      file_name      | content_chars
------------------+-----------+---------------------+---------------
 tailorit         | default   | OperonRegistery.xml |           311
(1 row)
```

`operon_task.start_at_startup` — how the same Java value `Boolean.TRUE` ends up stored (**derived** from the code: iBatis
binds a `Boolean` property with `setBoolean`; MySQL Connector/J 5.1.5 sends `1`/`0` (its `PreparedStatement.setBoolean` bytecode,
read with `javap` on 2026-11-26), which a `varchar(1)` column stores as the text `'1'`/`'0'`, so the schema comment's (and the
design document's, section 6.5.4) `'Y'/'N'` is not what the code writes; the `'N'` default is never used because the insert always
supplies the value. pgjdbc sends a real boolean, which Postgres refuses (on Postgres 18, verified 2026-11-26: into `varchar(1)`
`value too long`, into `smallint` `column ... is of type smallint but expression is of type boolean`).

What the six `START_AT_STARTUP = 1` queries match on MySQL today: MySQL compares a text column with a number as numbers, so `'1'`
matches and `'0'` does not. On Postgres, `boolean` + `= true` matches exactly the rows written with `Boolean.TRUE`, i.e. the same
rows. Reading back (`startAtStartup` result map, `getBoolean`) gives `true`/`false` on both.

```
select task_id, start_at_startup from operon_task where task_id = 41;   -- 41: illustrative id

-- MySQL today            -- Postgres, today's script       -- Postgres, this plan
 task_id | start_at_startup   result: ERROR: column "start_     task_id | start_at_startup
---------+------------------   at_startup" is of type          ---------+------------------
      41 | 1                   character varying but            41 | t
(1 row)                        expression is of type boolean   (1 row)
```

The same applies to `operon_event_audit.success_ind` (`EventAuditVo.successInd` is a `boolean`; MySQL `int(1)` stores `1`/`0`;
Postgres `boolean` stores `t`/`f` and reads back the same `boolean`).

`operon_token_enabled_task` — the rows the engine writes when one token enables three work items (`addTokenEnabledTask`, which
sends no `created_date`; finding 13). **Real**: read on 2026-11-27 from throwaway databases after the statement check of
*Verification* ran the DAO as the engine fills it (MySQL 5.5.62 with the pre-change files and Connector/J 5.1.5; Postgres 19.0
with this branch at `870b109`, then with this re-review's schema and SQL map); only the columns the finding is about are shown.

```
select token_id, task_id, created_date from operon_token_enabled_task where token_id = 1 order by task_id;

-- MySQL today                       -- Postgres, 870b109                -- Postgres, this re-review
 token_id | task_id | created_date      result: ERROR: null value in       token_id | task_id | created_date
----------+---------+-------------       column "created_date" of          ----------+---------+------------------------
        1 |       1 | 00:49:25          relation "operon_token_enabled_       1 |       1 | 2026-11-27 00:50:48+00
        1 |       2 | 00:49:25          task" violates not-null             1 |       2 | 2026-11-27 00:50:48+00
        1 |       3 | 00:49:25          constraint (0 rows: nothing saved)  1 |       3 | 2026-11-27 00:50:48+00
(3 rows; the date is 2026-11-27,     (nothing was there before;          (3 rows; the time the statement
 the time the statement ran)          nothing is added)                   ran, in whole seconds)
```

With 870b109 the table stays empty. The statement check ran each call in its own transaction, so there the two finders that join
the table (`findFreeTokensThatEnabledTask`, `findEnabledTasksByTokenId`) then returned 0 rows instead of 1 and 3; in the engine
the calls share one transaction, so the first refused insert fails the whole `openCase`/`finishActivity` and rolls it back (no
case, token or work item is saved). `operon_time_trigger_scheduler` behaves the same way
for an implicit timer (`updated_date` and `created_date` both unset).

## Approach

Review of the Postgres script against the MySQL script (`operon-mysql-schema.sql`) and `Case.xml`, one decision per finding.
Unquoted upper-case names (`CASE_ID`) fold to lower case in Postgres on both sides, and pgjdbc's `findColumn` ignores case, so
the iBatis result maps (`column="CASE_ID"`) need no change. `now()`, `CURRENT_TIMESTAMP`, `count(*)`, the parenthesised `union`,
`as assoc_case` aliases and `&lt;&gt;` all work in Postgres. `EVENT` and `CONTENT` are not reserved words in Postgres. There is no
`limit`, backtick or `auto_increment` in `Case.xml`. Status values are written and compared in lower case on both sides
(`Const.java:12-100`; every status the DAO binds is a `Const` value, `CaseSqlMapDao.java:214, 231, 248, 350, 367, 405`), so for
statuses MySQL's case-insensitive collation was not hiding a mismatch. It was for the cron text, the `config_repository` names
and the scheduler names (findings 19-21; the first re-review's conclusion that only a hand-made pair of expressions could differ
was wrong, because it did not follow the value through Quartz).

| # | Finding | Decision |
|---|---|---|
| 1 | `UPDATE operon_case SET operon_case.CASE_STATUS=...` (`Case.xml:82-87`): Postgres rejects a table-qualified column in `SET`. | Unqualified column names. |
| 2 | `operon_task.START_AT_STARTUP = 1` in 6 places of 5 queries (`Case.xml:98, 370, 382, 395, 409, 426`): `varchar = integer` has no operator in Postgres. | Column becomes `boolean`; queries use `= true`. |
| 3 | `START_AT_STARTUP varchar(1)` (`postgres-schema.sql:60`) and `SUCCESS_IND smallint` (`:116`) get Java booleans (see *Tables involved*). | Both `boolean NOT NULL default false` / `boolean NOT NULL`. |
| 4 | `operon_token_place_PLACE_REF` (`Case.xml:230`, statement `findTokenPlaceRefByCaseId`, called only for an AND-join at `WorkflowCoreEngineImpl.java:815`) names a column that does not exist; it fails the same way on MySQL today. | **Left as is** (not a Postgres requirement; observed, left as is). None of the nets the tests load has an AND-join, so no test reaches it. |
| 5 | Sequence tables (`postgres-schema.sql:21-22, 51-52, 73-74, 106-107`) copy MySQL's emulation; Spring's `MySQLMaxValueIncrementer` (`operon-dataAccessContext-local.xml:77-99`) uses MySQL's `LAST_INSERT_ID()`, which Postgres does not have. | Required. `CREATE SEQUENCE` of the same names; Spring's `PostgreSQLSequenceMaxValueIncrementer` (present in `spring-jdbc 2.5.6.SEC03`, it runs `select nextval('<name>')`). Ids stay unique and increasing from 1, as today; only the gaps differ (MySQL's incrementer reserves blocks of 10 per JVM, so a restart skips ahead). |
| 6 | `RETRY_COUNT`, `PRIORITY_WEIGHTING` are `smallint` (`:62-63`, max 32767) but MySQL's `int(20)` holds 32-bit values. | `integer`, the same range as MySQL. Defaults stay `0`, as in MySQL. |
| 7 | MySQL `KEY`s index every foreign-key column (`mysql-schema.sql:27-28, 65, 90, 98-99, 123-124`); Postgres does not index foreign keys by itself. | Carry MySQL's existing indexes over: `CREATE INDEX` for each of the 8 (the two that are a primary-key prefix are skipped). No effect on results. |
| 8 | MySQL `ON UPDATE CURRENT_TIMESTAMP` on `UPDATED_DATE` (7 tables) sets the time only when a row changes **and** the statement does not assign `UPDATED_DATE` itself. All three update statements (`updateCaseStatus`, `updateToken`, `updateTaskStatus`) assign it (`#updatedDate#`, the Java clock), so MySQL keeps the Java value. The existing Postgres trigger (`:137-145`) overwrites it with the database clock whenever the row changes (verified on Postgres 18, 2026-11-26). It does **not** drop updates: record `!=` treats NULLs as equal (verified the same day; the earlier note in this plan said otherwise). | Required to keep MySQL's result: set the time only when the row changed and `UPDATED_DATE` did not (see Code changes). `EXECUTE PROCEDURE` stays (accepted by Postgres 18, verified). Built in `870b109` as `update_timestamp()`; the re-review folds this rule, unchanged, into `operon_date_rules()` (finding 13). |
| 9 | MySQL `ON UPDATE CURRENT_TIMESTAMP` is emulated by finding 8; MySQL column comments are not carried over (`-- TODO Add Comments`, `:1`). | Keep emulation; comments out of scope. |
| 10 | Drop script (`postgres-drop-schema.sql:10-22`) drops sequence *tables*. | `drop sequence if exists` for the four. |
| 11 | Seed `sample-test-data.sql` is MySQL-only: `USE tailorit;` (`:1, :9`), backticks (`:4, :11`), MySQL backslash escapes `\r\n\t\"\'` in the first insert (`:5-6`). The second insert (`:11-574`) is plain text with `''` quotes and one Windows path with single backslashes (`:573`), which MySQL drops when it stores the text. | New Postgres seed: same 4 rows holding exactly the text MySQL stores: every literal decoded the MySQL way (escapes turned into their characters, a backslash before any other character dropped), then written as standard Postgres strings; no `USE`, no backticks. |
| 12 | `operon-mysql-*.sql` and the MySQL `sample-test-data.sql` | Deleted (history stays in git). |
| 13 | **Re-review 2026-11-27.** Two inserts send NULL for a `NOT NULL` date. `insertTokenEnbaledTask` (`Case.xml:221-224`): `CaseSqlMapDao.addTokenEnabledTask` (`CaseSqlMapDao.java:133-139`) never puts `createdDate` in its map, and the engine calls it for every work item it enables (`WorkflowCoreEngineImpl.java:862`). `insertTimeTriggerScheduler` (`Case.xml:150-153`): `_createTimeTriggerSchedulers` (`WorkflowCoreEngineImpl.java:918-930`, called at `:903-904` for every implicit timer) sets neither `createdDate` nor `updatedDate`. In MySQL these columns are `TIMESTAMP NOT NULL`, and writing NULL to such a column stores the current time, whatever the `sql_mode` (seen on MySQL 5.5.62 with Connector/J 5.1.5: the rows get the time of the statement). Postgres refuses the row (`null value in column "created_date" ... violates not-null constraint`), and a column default does not apply to an explicit NULL. | Required. One trigger function `operon_date_rules()`, `BEFORE INSERT OR UPDATE` on the 9 tables that have dates, applies MySQL's rules: a NULL written to `UPDATED_DATE` or `CREATED_DATE` stores now; finding 8's update rule, unchanged; whole seconds (finding 14). It replaces `update_timestamp()`. Schema only; no Java and no SQL map change. Postgres checks `NOT NULL` after `BEFORE` triggers, so the filled value passes (verified). |
| 14 | MySQL (5.0 to 5.5) keeps no fraction of a second in `TIMESTAMP` or `DATETIME`: a `java.util.Date` at `.789` reads back at `.000` (dropped, not rounded; seen on MySQL 5.5.62 with Connector/J 5.1.5). Postgres `timestamptz` keeps `.789`. This changes what the engine reads back (every date of `CaseVo`, `TaskVo`, `TokenVo`, ...) and when a work item counts as due (finding 15). | Reproduce: `operon_date_rules()` drops the fraction of every date column (`date_trunc('second', ...)`). Rounding (`timestamp(0)`) would not match: it moves `.5` and later to the next second. |
| 15 | The SQL map compares dates with the database clock in 7 places (`now()` at `Case.xml:65`; `CURRENT_TIMESTAMP` at `:100, 347, 397, 411, 428, 449`). MySQL's `NOW()`/`CURRENT_TIMESTAMP` is when the *statement* started, in whole seconds; Postgres's is when the *transaction* started, with microseconds. Seen: a timed work item due at `.100` of the current second and one due at `.900`, both checked at `.400`: MySQL lists neither as overdue (`findOverdueTimedWorkItemsForStartup`) nor as not yet due (`findNotOverdueExplicitTimedWorkItemsForStartup`); Postgres (`870b109`) lists the first as overdue and the second as not due. The four startup finders also run in one transaction (`_initialise`, `WorkflowCoreEngineImpl.java:116-144`), where Postgres's clock stands still and MySQL's moves on. | Reproduce: the 7 places use `date_trunc('second', statement_timestamp())`, which is MySQL's `NOW()`. With finding 14 the comparisons then give MySQL's result to the second (verified: neither list, as on MySQL). |
| 16 | No select has an `order by`. MySQL (InnoDB) returns the rows of these statements in id order: every access path it can use for them (primary key, or a secondary key, whose entries are kept in primary-key order) gives the rows of one case in ascending id. Postgres returns them in storage order, which changes when a row is updated. The order is used: the engine fires the work items of `findAllWorkItemsDueToStartByCronExp`, `findOverdueTimedWorkItemsForStartup` and `findAutoWorkItemsForStartup` one after the other (`WorkflowCoreEngineImpl.java:1447`), and when two of them share a token (an implicit OR split: design document 5.2, "the transition that happens to fire first ... will get the token"), the first one listed takes the token and the others become redundant. Seen with 300 cases, each with 3 competing timed work items whose first one was suspended and resumed (`manuallySuspendCase`/`manuallyResumeCase` update the row): MySQL lists the lowest id first in 300 of 300 cases; Postgres (`870b109`) in 1 of 300, so a different branch of the case would run. The same holds for the lists returned to the host (`Case.java:86-142`: work items, activities, subcases) and the order in which tokens are locked and work items made redundant (which also orders their audit ids). | Reproduce: the 13 selects that can return several rows get `order by` their id (`operon_task.TASK_ID`, `operon_case.CASE_ID`, `operon_token.TOKEN_ID`). For rows of one case this is MySQL's order on every plan, and competing work items always belong to one token in one case. **Corrected by finding 24:** across a parent case and its subcases MySQL's order is *not* ascending work item id but case by case (ascending case id, then work item id), because MySQL reads `operon_case` first and then each case's work items; the earlier reasoning ("created parent case first, then its subcases, so ascending id is also MySQL's order") only held when every work item of a parent was created before any of its subcases' items, and the 300-case test had no subcase work items to show it. Not changed: `findTasksBy_StatusAndCaseId` (no caller), `findTokenPlaceRefByCaseId` (fails on both, finding 4), `findAllExistingOpenCaseCronExp` (its order only decides the order in which Quartz jobs keyed by the expression are registered). |
| 17 | `Case.xml:230` (finding 4) moves to `:234` with the `order by` lines. | Line number only; still left as is. |
| 18 | Audited with no difference in what Operon does, or no way to differ (each checked on MySQL 5.5.62 + Connector/J 5.1.5 with the pre-change files, and on Postgres 19 with this branch, through the DAO as the engine fills it, unless marked "by reading"). See the list under *Audit: no change needed* below. Two of its bullets were wrong and are corrected there (isolation: finding 22; letter case: findings 19-21). | No change, apart from the corrected bullets. |
| 19 | **Re-review after the audit, 2026-11-27.** The two cron lookups (`Case.xml:68`, `findAllCasesDueToExpireByCronExp`; `Case.xml:458`, `findAllWorkItemsDueToStartByCronExp`) compare `CRON_EXP = #value#`. The value stored is the net's text, trimmed (`OpnmlJAXBHelper.java:238`; written at `WorkflowCoreEngineImpl.java:507, 922`). The value queried is what the timer job passes, `cronTrigger.getCronExpression()` (`TriggerExpireCasesOrStartWorkItemsJob.java:41`), and Quartz 1.8.6's `CronExpression` keeps the text **upper-cased** (`Locale.US`, spaces kept as written): `0 0 12 ? * mon-sun` comes back as `0 0 12 ? * MON-SUN` (seen). MySQL (`latin1_swedish_ci`, `PAD SPACE`) ignores letter case and trailing spaces, so the row is found; Postgres compares exactly and finds nothing (seen through the DAO: MySQL 1 row, `b4ff368` 0 rows, for the case and for the work item). So a net whose cron text has any lower-case letter (month or day names, `L`, `W`) never expires its cases or starts its implicit timers on Postgres. Leading spaces count on both (0 rows on both). | Reproduce: both sides `lower(rtrim(...))`: `lower(rtrim(operon_ttl_scheduler.CRON_EXP)) = lower(rtrim(#value#))`, the same for `operon_time_trigger_scheduler`. `rtrim` removes trailing spaces only, as `PAD SPACE` ignores only spaces. No index is lost: MySQL had none on `CRON_EXP` (the lookups join from the case and work item keys). |
| 20 | `findAllExistingOpenCaseCronExp` (`Case.xml:93-116`) is a `union`, which drops duplicate rows by the column's collation: on MySQL two open cases whose cron text differs only in case or trailing spaces give **one** row, on Postgres two (seen: MySQL `[0 0 12 ? * mon-sun]`, `b4ff368` both spellings). Each row is registered as a Quartz job keyed by its text (`WorkflowCoreEngineImpl.java:1774-1786, 1798`), and every such job fires with the upper-cased text and, with finding 19, finds the rows of both spellings, so Postgres would register two jobs that each expire the same cases and start the same work items. Which spelling MySQL returns is not defined (the first one its plan reads). | Reproduce: `select distinct on (lower(rtrim(CRON_EXP))) CRON_EXP from ((...) union all (...)) as cron_exps order by lower(rtrim(CRON_EXP)), BRANCH`, where `BRANCH` (1 for the work item schedulers, 2 for the case schedulers) keeps a work item scheduler's spelling first, as MySQL's `union` keeps the first row it reads. One row per spelling-insensitive text, as on MySQL. The list's order only decides the order the jobs are registered in (finding 16). |
| 21 | Text keys and the `config_repository` lookup. MySQL's primary keys `(CASE_ID, SCHEDULER_REF)` of `operon_ttl_scheduler` and `(TASK_ID, SCHEDULER_REF)` of `operon_time_trigger_scheduler` are case- and trailing-space-insensitive: a net with schedulers `s1` and `S1` makes `openCase` fail with `DataIntegrityViolationException` (the whole case is rolled back) on MySQL, while Postgres stores both (seen, through the DAO). The same holds for `config_repository`'s key `(APPLICATION_NAME, SERVER_ID, FILE_NAME)` (MySQL refuses `TAILORIT`/`default ` beside `tailorit`/`default`, SQLSTATE `23000`; Postgres stores them). `ConfigurationHelper` (`hoodox-commons`, `ConfigurationHelper.java:47-48`, rebuilt by Plan 1) reads the workflow files with `APPLICATION_NAME = ? and SERVER_ID = ? and FILE_NAME = ?`: on MySQL `TailorIT`/`DEFAULT`/`probe.XML` and `tailorit `/`default  `/`Probe.xml ` find the row `tailorit`/`default`/`Probe.xml`, on Postgres they fail with `XMLAccessException` (seen). The difference comes from the database switch, so it belongs to this plan, although the helper is Plan 1's. **Accented letters (decided, not reproduced):** `latin1_swedish_ci` also makes letters with accents equal to the plain letter, and a few others equal to each other (measured over all 224 printable Latin-1 characters on MySQL 5.5.62: `AaÀÁÂÃàáâã`, `CcÇç`, `DdÐð`, `EeÈÉÊËèéêë`, `IiÌÍÎÏìíîï`, `NnÑñ`, `OoÒÓÔÕòóôõ`, `UuÙÚÛùúû`, `YyÜÝüý`, `[Åå`, `\ÄÆäæ`, `]Öö`, `Øø`, `Þþ`; so `Prüfung.xml` is found when `Pryfung.xml` is asked for). | Reproduce letter case and trailing spaces: `ConfigurationHelper` compares `lower(rtrim(column)) = lower(rtrim(?))` for the three names (portable: the same SQL runs on H2, which the module's tests use, on MySQL, where it gives the same rows as before, and on Postgres); the schema adds unique indexes `config_repository_key_ci (lower(rtrim(APPLICATION_NAME)), lower(rtrim(SERVER_ID)), lower(rtrim(FILE_NAME)))` (MySQL's uniqueness, and the index the lookup uses, seen with `EXPLAIN`), `operon_ttl_scheduler_key_ci (CASE_ID, lower(rtrim(SCHEDULER_REF)))` and `operon_time_trigger_scheduler_key_ci (TASK_ID, lower(rtrim(SCHEDULER_REF)))`; the primary keys stay. The accent rule is **not** reproduced: it needs MySQL's 256-character table inside the SQL, which the shared helper cannot carry in SQL that also runs on H2 and MySQL, and it only matters for names that differ only by an accent or by `[ \ ]`; Postgres `lower()` handles accented capitals (`PRÜFUNG.XML` finds `Prüfung.xml`, as on MySQL). Recorded in *Risks*. |
| 22 | Isolation. The committed MySQL schema creates every data table `ENGINE=InnoDB` with foreign keys, and nothing in the code or configuration sets an isolation level, so MySQL ran InnoDB's default, `REPEATABLE READ`: every read of a transaction sees the database as at its first read (seen inside every transaction kind, read-only and `REQUIRES_NEW`: `REPEATABLE-READ`). Postgres's default is `READ COMMITTED`: every statement sees the latest commits. Operon reads more than once in one transaction in two kinds of place: `_initialise` (`WorkflowCoreEngineImpl.java:116-144`: five startup finders in one read-only transaction, interface default `WorkflowCoreEngine.java:23`) while finish and start jobs commit in parallel (seen: a work item committed after the first startup read is listed by the next one on Postgres, not on MySQL); and the engine methods (`REQUIRES_NEW`, `WorkflowCoreEngine.java:40-229`) that read, then update with the lock version they read (seen with a parent with two open subcases: another transaction closes one; MySQL's next count still says 2 and the re-read subcase is still `open` v0, so the update with that version gets 0 rows and `DaoLockVersionException`; Postgres says 1, re-reads `closed` v1 and the update **succeeds**). In the engine this happens, for example, when a timer or startup batch fires several work items in one transaction (`fireTokensAtWorkItems`, `WorkflowCoreEngineImpl.java:940-951`, called at `:1447`) while another job locks the token of one of them: on MySQL the batch reads that token as still free, its update gets 0 rows, `DaoLockVersionException`, and the whole batch is rolled back; on Postgres the batch sees the token locked, skips that work item (`:1028-1032`, no free token) and commits the others. The first re-review's "it cannot be reproduced" was wrong; with finding 23 it can. Unknowable: a server-wide `transaction-isolation` setting, and whether InnoDB was enabled (without it MySQL 5.0/5.1 silently created MyISAM tables: no transactions at all, which no Postgres level reproduces); the committed code (InnoDB, foreign keys, `rollbackFor` on every write method) follows InnoDB's default, so that is the one reproduced. | **Built in `cdf39a2`; under review since the audit of `cdf39a2` (findings 25, 27, 29): which isolation to keep is Open question 2.** Reproduce: `isolation = Isolation.REPEATABLE_READ` on the interface-level and all 11 method-level `@Transactional` of `WorkflowCoreEngine.java` (a method-level annotation replaces the interface-level one in Spring, so each needs it) and on the 3 of `Audit.java`. Proven with this Spring 2.5.6 `DataSourceTransactionManager`, commons-dbcp and pgjdbc 42.7.15, through the engine's own proxy set-up (`TransactionProxyFactoryBean` + `AnnotationTransactionAttributeSource`, `applicationContext.xml:15-44`): inside `_initialise`, `fireTokensAtWorkItems`, `finishActivity` and both audit methods the connection reports `getTransactionIsolation() = 4` and the server `transaction_isolation = repeatable read` (`_initialise` also `transaction_read_only = on`), and after each the pooled connection is back at `2` / `read committed` (without the change: `2` / `read committed` inside all of them). On MySQL the annotations ask for what InnoDB already gave. |
| 23 | With `REPEATABLE READ`, Postgres refuses to update a row that another transaction changed and committed after this transaction's first read: SQLSTATE `40001` (`could not serialize access due to concurrent update`), which Spring turns into `CannotSerializeTransactionException` (seen); MySQL updates the latest row instead, finds a different `LOCK_VERSION` and updates 0 rows, so the DAO raises `DaoLockVersionException`. Every committed change to these rows changes `LOCK_VERSION` (all three update statements set it), so the `40001` cases are exactly MySQL's 0-row cases. Inserts are not affected (seen: an insert whose parent case row was updated after the snapshot succeeds, as on MySQL). | Reproduce in `CaseSqlMapDao`: the three lock-versioned updates (`:70`, `:117`, `:163`) run through one private method that returns 0 when the cause of the `DataAccessException` is an `SQLException` with SQLSTATE `40001`, so the existing check raises the same `DaoLockVersionException` with the same message (seen: `DaoLockVersionException`, as on MySQL). Any other error (a deadlock is `40P01`) is passed on unchanged. After `40001` Postgres aborts the transaction; the DAO throws at once and no caller continues inside it (finding 18). |
| 24 | Row order across cases. On MySQL 5.5.62 the eight selects that join `operon_case as assoc_case` and are not driven by a token (`findTasksBy_StatusAndRootCaseId`, `findTimeoutActivities`, `findActivitiesAwaitingRetry`, `findActivitiesForStartup`, `findAutoWorkItemsForStartup`, `findOverdueTimedWorkItemsForStartup`, `findNotOverdueExplicitTimedWorkItemsForStartup`, `findAllWorkItemsDueToStartByCronExp`) return the rows **case by case**: ascending case id, then work item id. `EXPLAIN`: `assoc_case` first (by `ROOT_CASE_ID` index, or a full scan in primary-key order), then `operon_task` by its `CASE_ID` index, whose entries are in work item id order. Seen with work items created root, subcase 1, root, subcase 2, subcase 1 (ids 1-5 → MySQL lists 1, 3, 2, 5, 4) at three sizes: 1 and 3 root cases; 300 roots among 2,000 closed cases of 5 work items; 300 roots among 20,000 closed cases of 1 work item (the size and shape where MySQL might have preferred to read `operon_task` first; it did not). `b4ff368` lists 1, 2, 3, 4, 5. The order reaches the host (`Case.java:86-142`) and decides the order the startup and cron work items are started in. `findTasksBy_tokenId_taskStatus` is driven by `operon_token_enabled_task` (no primary key, so its rows are in insert order, which is work item id order because each link is inserted right after its work item, `WorkflowCoreEngineImpl.java:862`): ascending id on MySQL too (seen). `findAllCasesDueToExpireByCronExp` returns root cases only: ascending case id on both (seen). MySQL's plan is the one it chooses for Operon's tables, where every case has at least one work item; this is the most defensible order, as it held at every size tried. | Reproduce: in the eight selects `order by operon_task.TASK_ID` becomes `order by assoc_case.CASE_ID, operon_task.TASK_ID` (in `findNotOverdueExplicitTimedWorkItemsForStartup` the outer `assoc_case`, after the sub-select's closing parenthesis). `findTasksBy_tokenId_taskStatus`, `findTokensThatEnabledTask` and the case selects keep their `order by` id. With this the three sizes print the same order on both. |
| 25 | **Re-review after the audit of `cdf39a2`, 2026-11-27.** The isolation attribute of finding 22 is refused by Spring 2.5.6's `JtaTransactionManager` unless the host sets its `allowCustomIsolationLevels` (default `false`): every engine and audit call fails with `InvalidIsolationLevelException` before it starts (seen: all 12 `WorkflowCoreEngine` methods and both `Audit` methods through the engine's `TransactionProxyFactoryBean` set-up with a `JtaTransactionManager`; with `b4ff368`'s annotations all 14 run). The design document (section 7, "Clustering") says Operon can be deployed onto any J2EE server, where a JTA transaction manager is the normal choice. With `allowCustomIsolationLevels = true` Spring passes the level on only if the data source applies it (e.g. `IsolationLevelDataSourceAdapter`, or `WebLogicJtaTransactionManager`); otherwise such a host silently gets the database default. Not an issue with the `DataSourceTransactionManager` of the test context. | Decision for the user (Open question 2): options A and C2 have no isolation attribute; option B keeps it and records this; option C1 moves the level into the database. |
| 26 | Two engine methods register a Quartz job inside their own transaction, and the job changes rows that transaction has just changed: `excuteASingleActivityAwaitingRetry` (`WorkflowCoreEngineImpl.java:2396-2405`: updates the work item to `in_progress` with a new lock version, then `_autoTriggerFinishActivityUsingQuartzScheduler`, whose `FinishActivityJob` starts at once in another thread and updates the same row with that lock version) and `manuallyResumeCase` (`:2313-2332`: updates the case to `open`, then for each explicit timer `_setStartWorkItemTimerUsingQuartzScheduler`; an overdue timer's `StartWorkItemJob` starts at once, and its follow-up `_kickOffAutoOrTimeTriggeredWorkItems` reads the case status, `:1393-1394`). On MySQL InnoDB the job's first write waits for a row lock (the update of the same work item row; for resume, the foreign key check of the job's audit insert, which share-locks the case row), so the job's writes come after the engine's transaction has ended and see the committed row (seen: 0 failures in 300 with real Quartz). Postgres evaluates the job's `WHERE ... LOCK_VERSION = <new>` against the last *committed* row, finds the old version and returns 0 rows at once, without waiting (`DaoLockVersionException`; seen with real Quartz, 300 trials: 223 failures at `READ COMMITTED`, 10 at `REPEATABLE READ` set by the annotations, 257 at `REPEATABLE READ` set as the database default); its foreign key checks take `FOR KEY SHARE`, which does not wait for an update of non-key columns. Happens with one engine instance in normal use (every retried activity). The other places that register jobs do so after the engine's transaction has committed (`StartWorkItemJob.java:51`, `Activity.java:86`, `WorkflowEngineImpl.java:44`, `_startWorkItemsAndAutoTriggerFinishActivities` after `fireTokensAtWorkItems` returns), or from `_initialise`'s read-only transaction for rows already committed (no row lock held), or delete jobs (`:2112`, `:2244`), which waits on no row; none of them changes. What today's code does when the transaction rolls back after registering the job: the job runs anyway; on MySQL it waits for the rollback and gets 0 rows (`DaoLockVersionException`, logged by `FinishActivityJob`), and the work item stays `await_retry` (seen, 20 of 20). If registering fails (`SchedulerException`, e.g. a job of the same name exists), the engine throws inside the transaction and it rolls back (seen). | Required on every option (independent of Open question 2): task 11. The two calls register the job as today, inside the transaction, so a scheduling error still rolls it back, but with a held trigger (start time far in the future); a Spring `TransactionSynchronization` gives the job its real trigger in `afterCompletion`, i.e. once the transaction has committed **or rolled back**, the moment MySQL's lock let the job go on. Without an active transaction synchronization (no Spring transaction) the job is scheduled at once, as today. Works with any Spring `PlatformTransactionManager` (it is Spring's own hook, not the database's): `DataSourceTransactionManager`; `JtaTransactionManager` (seen with a stand-in `UserTransaction`); `REQUIRES_NEW` inside a host transaction (released when the engine's own transaction commits, seen); a transaction joined with `REQUIRED` (released when the host's transaction ends, seen). Seen with real Quartz 1.8.6 (`RAMJobStore`, 3 threads), 300 trials each: 0 failures on MySQL, `READ COMMITTED`, `REPEATABLE READ` and the database default; rollback: the job still runs and gets `DaoLockVersionException`, work item `await_retry`, as on MySQL (20 of 20 on all four); scheduling error: rolled back on all four; a held timer job with a future start time fires at its start time once released; a second job of the same name is still refused (`ObjectAlreadyExistsException`). Quartz 1.8.6's `rescheduleJob` needs the job name on the new trigger (`Trigger's related Job's name cannot be null`, seen), so the helper sets it. One timing change, with no effect on the result: the finishing job (with the host's actions) now starts after the retry has ended instead of a few milliseconds before. |
| 27 | Finding 22's sentence "`REPEATABLE READ` adds no failure MySQL did not have" (*Risks*) was wrong. Host code runs SQL inside the engine's transactions: `Action.execute` in `finishActivity` (`WorkflowCoreEngineImpl.java:181`, before the engine's own update), `PostCreateCaseAction` in `openCase` (`:564-569`), and the host's `ResourceManager`. When two such transactions update the same host row at the same time, MySQL `REPEATABLE READ` makes the second wait and then updates the latest row (an InnoDB update always reads the latest row); Postgres `REPEATABLE READ` makes it wait and then refuses it with `40001` (`CannotSerializeTransactionException`), which rolls the engine step back; finding 23's rule covers only the engine's three lock-versioned updates. Seen: 300 pairs of engine transactions, each updating one shared host row once, started together: MySQL 0 of 600 failed, counter 600; `cdf39a2` 300 of 600 failed, counter 300; `READ COMMITTED` 0 failed, counter 600. A forced overlap gives the same (MySQL committed, `cdf39a2` `40001`). It can happen with one engine instance (Quartz runs 3 jobs at once) whenever the host actions of two activities update the same row together. | Decision for the user (Open question 2): options A and C2 do not have it; options B and C1 keep it and record it. No way was found to keep `REPEATABLE READ` without it: Postgres always refuses such an update at that level, and the host's SQL cannot be routed through finding 23's rule. |
| 28 | Suspending a case while its last activity finishes (only when the two collide). MySQL: the finishing transaction's audit insert share-locks the case row (foreign key check) and waits for the suspend to commit, then reads the case (its first read, so its snapshot starts there and sees `suspended`) and closes it; result: case `closed`, work item `finished` (seen). Postgres, at both levels: the foreign key check does not wait, the finishing transaction reads the case still `open` v0, its case update then waits for the suspend and gets 0 rows (`DaoLockVersionException`, rolled back); result: case `suspended`, work item `in_progress` (seen). The other order (finish has audited, then suspend updates, then finish closes the case): MySQL deadlocks and the suspend loses (case `closed`); Postgres: the finish loses with `DaoLockVersionException` (case `suspended`) (seen). | Kept and recorded (*Risks*), on every option: it comes from which rows a foreign key check locks, not from the isolation level. |
| 29 | Correction of the snapshot-timing difference that task 10 kept under *Risks* ("in the moment between that statement and the first read"). MySQL starts a transaction's snapshot at its first plain read; Postgres `REPEATABLE READ` at its first statement of any kind. In the engine the gap is not a moment: `finishActivity` runs the host's actions, updates the work item and writes its audit before its first read; `excuteASingleActivityAwaitingRetry` and `requeueASingleTimeoutActivity` start with an update. Seen with two sibling subcases whose last activities finish while the second commits between the first one's first write and its first read: MySQL's first one counts 0 open siblings (the parent case goes on), `cdf39a2` counts 1 (the parent case never goes on); `READ COMMITTED` counts 0, as MySQL. | Applies to options B and C1 only; recorded (*Risks*). |

### Audit: no change needed (finding 18)

Today's MySQL set-up, from the committed files: the schema creates `InnoDB` tables and `MyISAM` sequence tables with `type=MYISAM`,
which MySQL 5.5 refuses (`ERROR 1064 ... near 'type=MYISAM'`, seen), so the code was run on MySQL 5.0/5.1 (the design document,
section 7.1, names MySQL 5.0); the JDBC URL has no parameters, so Connector/J 5.1.5's defaults apply (`jdbcCompliantTruncation=true`,
found rows as the update count, client-side prepared statements); no `sql_mode`, isolation level or time zone is set anywhere.
**Unknowable:** the server's `sql_mode` (empty on a default Linux install; the Windows installer of that era offered strict
mode), its time zone, and whether InnoDB was enabled (without it MySQL silently creates MyISAM tables: no transactions). The
comparison database was MySQL 5.5.62 (the only MySQL image at hand) with `type=` written as `ENGINE=`; the rules below are the
same in 5.0, 5.1 and 5.5.

- **Over-long text** (51 characters into `varchar(50)`: `RESOURCE_ID` from the host's resource, `ERROR_CODE`, `CASE_TYPE_REF` and the other references from the
  net files): MySQL with an empty `sql_mode` would cut the text and warn, but Connector/J 5.1.5 turns that warning into
  `MysqlDataTruncation`; with `STRICT_TRANS_TABLES` the server refuses it. Both give Spring's `DataIntegrityViolationException` and
  no row, the same as Postgres (`value too long`). So the result does not depend on the unknown `sql_mode`. `ERROR_DETAIL` is cut
  to 500 characters by the engine itself (`AuditImpl.java:69-74`).
- **NULL into a `NOT NULL` text or number column** (e.g. a resource without an id): refused on both (`DataIntegrityViolationException`).
  The only NULL dates are finding 13's. Update statements never set a `NOT NULL` column to NULL from the engine (statuses come from
  `Const`, `retryCount` from the row or `0`, by reading).
- **Empty strings** are stored as empty strings on both.
- **Booleans** (findings 2-3), **ids and NULL ids** (`parentCaseId`, `taskId` of a case event, `lockByTaskId`), **`count(*)` as `Integer`**,
  **`getCaseById` of a missing id** (`null`), **zero-row updates**: a stale lock version updates 0 rows on both and raises
  `DaoLockVersionException` (Connector/J counts matched rows, like Postgres; every update changes `LOCK_VERSION`, so matched and
  changed are the same).
- **A missing map key**: `findWorkItemsFromCaseId` and `findActivitiesFromCaseId` (`CaseSqlMapDao.java:228-242, 347-361`) put `caseId`
  into a statement that reads `#rootCaseId#`, so it binds NULL and returns no rows, on both. Kept as is.
- **Empty `IN` lists**: none; every `in (...)` is a sub-select and the map has no dynamic SQL (by reading).
- **A failed statement inside a transaction**: Postgres aborts the rest of the transaction, MySQL does not. No caller catches an
  SQL error and carries on inside a transaction: the only `catch` blocks around database work (`Activity.java:89-119`,
  `FinishActivityJob.java:45-63`, `StartWorkItemJob.java:52`) run after the engine's `REQUIRES_NEW` transaction has ended, and the
  error audit they write runs in its own `REQUIRES_NEW` transaction (`Audit.java:40`) (by reading). No change.
- **Read-only transactions**: `WorkflowCoreEngine._initialise` runs read-only (interface default `@Transactional(readOnly = true)`,
  `WorkflowCoreEngine.java:23`); Spring then marks the connection read-only. Both drivers refuse a write there (Connector/J:
  `Connection is read-only`; pgjdbc: `cannot execute nextval() in a read-only transaction`), and `_initialise` only reads; its
  writes go through the proxy in their own `REQUIRES_NEW` transactions (`WorkflowCoreEngineImpl.java:1444-1447`).
- **Isolation and locking** (**corrected 2026-11-27 by findings 22-23**): MySQL InnoDB runs `REPEATABLE READ`, Postgres
  `READ COMMITTED` (driver defaults; nothing sets one). Inside one transaction MySQL keeps reading the rows as they were at its
  first read, Postgres sees rows other transactions committed since (seen: a count of open cases stayed 304 on MySQL and dropped
  to 303 on Postgres). This bullet said that only matters in a race and cannot be reproduced, and kept `READ COMMITTED`. Both
  were wrong: the engine does read more than once in one transaction while other jobs commit (`_initialise`, and every engine
  method that reads then updates, finding 22), and the result can be reproduced: `REPEATABLE READ` on Operon's transactions gives
  MySQL's reads, and counting Postgres's `40001` on the three lock-versioned updates as 0 rows gives MySQL's
  `DaoLockVersionException` (finding 23). MySQL's gap-lock deadlocks under concurrency have no Postgres counterpart (MySQL-only
  failure).
- **Case-insensitive and trailing-space comparison** (`latin1_swedish_ci`) (**corrected 2026-11-27 by findings 19-21**): every
  status the SQL compares is a lower-case constant from `Const`, so statuses cannot differ. This bullet then said the cron value
  "always comes from the same expression string that was stored" and changed nothing. That was wrong: the timer job passes
  Quartz's upper-cased copy of the text (finding 19); the startup `union` drops spellings that differ only in case (finding 20);
  and the `config_repository` lookup and the scheduler-name keys are also text comparisons (finding 21). Letter case and trailing
  spaces are reproduced with `lower(rtrim(...))` on both sides and three unique indexes; the accent rule of `latin1_swedish_ci`
  is not (finding 21). There is no `LIKE`, `GROUP BY`, `DISTINCT` or `order by` on text anywhere in the SQL (by reading).
- **Character set** (`latin1`): MySQL stores a character outside Latin-1 as `?` (seen: `rü€中` stored as `rü€?`); Postgres stores it. It
  cannot be reproduced (a `LATIN1` Postgres database refuses such a character rather than replacing it). The engine reads back only
  references it wrote from the net files and compares them with the net, so on MySQL a net id with such a character could not be
  found again. No change.
- **Time zones**: MySQL `DATETIME` columns (`EXPIRY_DATE`, `TRIGGER_TIME`, the task dates) hold the wall-clock time of the JVM and are
  compared with the server's clock; Postgres `timestamptz` holds the instant. The results agree when the JVM and the database
  server use the same time zone, as a normal installation does; they differ only if the two zones differ, or during the hour that
  repeats when the clocks go back (by reading). No change (the Postgres script's `timestamptz` predates this plan).
- **Implicit column defaults and `ON UPDATE`**: `operon_event_audit.CREATED_DATE` is the table's first `TIMESTAMP`, so MySQL gives it
  `DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP` (seen in `SHOW CREATE TABLE`); no statement updates that table. The other
  `CREATED_DATE` columns default to `0000-00-00 00:00:00`; no statement leaves them out. No change.
- **Ranges**: MySQL `int(30)` ids are 32-bit; Postgres `bigint` (the script before this plan). They differ only after 2,147,483,647
  ids, where MySQL stops working. MySQL `TIMESTAMP` ends in January 2038; Postgres does not. No change.
- **Ids**: sequences give the same ids from 1 within one run (seen); the gaps after a restart differ (finding 5).
- **Values changed between being stored and being queried** (swept 2026-11-27, after the audit): the cron text (Quartz upper-cases
  it, finding 19) is the only one. Dates are handled by findings 14-15 (whole seconds, statement clock) and the time zone bullet
  above; booleans by findings 2-3; the net's cron text is trimmed before it is stored (`OpnmlJAXBHelper.java:238`) and looked up
  trimmed (`CaseTypeManager.java:619`); scheduler ids, transition and case type references are stored as the net gives them and
  only compared in Java (`equals`/`equalsIgnoreCase`, e.g. `WorkflowCoreEngineImpl.java:1257`), never in SQL; every other query
  parameter is an id (`Long`) or a `Const` status; the jobs pass value objects, not text (`StartWorkItemJob.java:38-40`,
  `FinishActivityJob.java:34-35`, `ExpireCaseJob.java`), and the monitor job's finders take no parameter (by reading).
- **Every other place SQL or JDBC runs** (swept 2026-11-27): `CaseSqlMapDao` (all 29 statements of `Case.xml`); the four Spring
  sequence incrementers (`select nextval(...)`, outside the snapshot rules: a sequence is never rolled back, as MySQL's MyISAM
  sequence tables were not); `ConfigurationHelper` (finding 21); `CreateSubCasesAction.java:93` (an incrementer the host
  passes in); the module's H2 test. Quartz uses `RAMJobStore` (`quartz.properties`), so it has no SQL. Nothing else in the repo
  opens a connection (`grep` for `jdbc`, `DataSource`, `getConnection`, `select ... from`, `insert into`).

### Code changes (built in `870b109`)

Line numbers in this section are those of the files before `870b109`. The re-review's additions, which start from the files as
`870b109` leaves them, follow in the next section.

**`operon-postgres-schema.sql:21-22`** (same for `:51-52`, `:73-74`, `:106-107`) — *Before:*

```sql
create table operon_case_sequence (id bigint not null); 
insert into operon_case_sequence values(0);
```

*After:*

```sql
create sequence operon_case_sequence start with 1;
```

**`operon-postgres-schema.sql:60-63`** — *Before:*

```sql
  START_AT_STARTUP varchar(1) NOT NULL default 'N',
  IN_PROGRESS_TIMEOUT_DATE timestamp with time zone NULL,
  RETRY_COUNT smallint NOT NULL default '0',
  PRIORITY_WEIGHTING smallint NOT NULL default '0',
```

*After:*

```sql
  START_AT_STARTUP boolean NOT NULL default false,
  IN_PROGRESS_TIMEOUT_DATE timestamp with time zone NULL,
  RETRY_COUNT integer NOT NULL default 0,
  PRIORITY_WEIGHTING integer NOT NULL default 0,
```

**`operon-postgres-schema.sql:116`** — *Before:* `  SUCCESS_IND smallint NOT NULL,` — *After:* `  SUCCESS_IND boolean NOT NULL,`

**`operon-postgres-schema.sql:137-160`** — *Before:*

```sql
CREATE FUNCTION update_timestamp() RETURNS trigger AS $update_timestamp$
    BEGIN
	    IF (NEW != OLD) THEN
        	NEW.UPDATED_DATE = CURRENT_TIMESTAMP;
        	RETURN NEW;
    	END IF;
    	RETURN OLD;    
    END;
$update_timestamp$ LANGUAGE plpgsql;

CREATE TRIGGER update_timestamp BEFORE UPDATE ON config_repository
    FOR EACH ROW EXECUTE PROCEDURE update_timestamp();
```

*After* (built in `870b109`; replaced by `operon_date_rules()` in the next section, which keeps this rule; the 7 `CREATE TRIGGER`
statements stay as they are; MySQL's rule: change the time only when the row changed and the statement did not set it):

```sql
CREATE FUNCTION update_timestamp() RETURNS trigger AS $update_timestamp$
    BEGIN
        IF NEW IS DISTINCT FROM OLD
           AND NEW.UPDATED_DATE IS NOT DISTINCT FROM OLD.UPDATED_DATE THEN
            NEW.UPDATED_DATE = CURRENT_TIMESTAMP;
        END IF;
        RETURN NEW;
    END;
$update_timestamp$ LANGUAGE plpgsql;
```

Checked on Postgres 18 (2026-11-26, throwaway container): an explicit `updated_date` is kept; an update without it gets the
current time; an update that changes nothing keeps the old time; setting a column to NULL is saved. (One case cannot be told
apart: a statement that sets `UPDATED_DATE` to its old value gets the current time, MySQL would keep it. Operon always writes a
new `java.util.Date`, so it does not happen.)

New, after the tables (finding 7):

```sql
CREATE INDEX operon_case_parent_case_id_idx ON operon_case (PARENT_CASE_ID);
CREATE INDEX operon_case_root_case_id_idx ON operon_case (ROOT_CASE_ID);
CREATE INDEX operon_task_case_id_idx ON operon_task (CASE_ID);
CREATE INDEX operon_token_place_ref_case_id_idx ON operon_token_place_ref (CASE_ID);
CREATE INDEX operon_token_enabled_task_token_id_idx ON operon_token_enabled_task (TOKEN_ID);
CREATE INDEX operon_token_enabled_task_task_id_idx ON operon_token_enabled_task (TASK_ID);
CREATE INDEX operon_event_audit_case_id_idx ON operon_event_audit (CASE_ID);
CREATE INDEX operon_event_audit_task_id_idx ON operon_event_audit (TASK_ID);
```

**`Case.xml:82-87`** — *Before:*

```xml
		UPDATE operon_case 
			SET operon_case.CASE_STATUS=#caseStatus#, 
				operon_case.LOCK_VERSION=#newLockVersion#,
				operon_case.UPDATED_DATE=#updatedDate#
		WHERE operon_case.CASE_ID=#caseId#
			  AND LOCK_VERSION = #currentLockVersion#
```

*After:*

```xml
		UPDATE operon_case 
			SET CASE_STATUS=#caseStatus#, 
				LOCK_VERSION=#newLockVersion#,
				UPDATED_DATE=#updatedDate#
		WHERE operon_case.CASE_ID=#caseId#
			  AND LOCK_VERSION = #currentLockVersion#
```

**`Case.xml:98`** (and `:370`, `:382`, `:395`, `:409`, `:426`) — *Before:* `and operon_task.START_AT_STARTUP = 1` —
*After:* `and operon_task.START_AT_STARTUP = true`

**`operon-dataAccessContext-local.xml:59-63`** and **`:77-99`** — *Before:*

```xml
	<bean id="sequenceDaoAware" abstract="true">
		<property name="dataSource"><ref local="dataSource"/></property>
		<property name="columnName"><value>id</value></property>
		<property name="cacheSize"><value>10</value></property>
	</bean>
...
	<bean id="caseSequenceDao" class="org.springframework.jdbc.support.incrementer.MySQLMaxValueIncrementer" 
		singleton="true"
		parent="sequenceDaoAware">
		<property name="incrementerName"><value>operon_case_sequence</value></property>
	</bean>
```

*After* (the other three incrementers change the same way; a sequence incrementer has no `columnName`/`cacheSize`):

```xml
	<bean id="sequenceDaoAware" abstract="true">
		<property name="dataSource"><ref local="dataSource"/></property>
	</bean>
...
	<bean id="caseSequenceDao" class="org.springframework.jdbc.support.incrementer.PostgreSQLSequenceMaxValueIncrementer" 
		singleton="true"
		parent="sequenceDaoAware">
		<property name="incrementerName"><value>operon_case_sequence</value></property>
	</bean>
```

The `PropertyPlaceholderConfigurer` (`operon-dataAccessContext-local.xml:17-24`) stays as it is (not needed for Postgres).

**`operon/src/test/resources/META-INF/jdbc.properties:11-15`** — *Before:*

```properties
#jdbc.driverClassName=jdbc:mysql://<host>:<port>/<instance>
jdbc.driverClassName=org.gjt.mm.mysql.Driver
jdbc.url=jdbc:mysql://localhost:3306/tailorit
jdbc.username=tailorituser
jdbc.password=tailorituser
```

*After* (throwaway local credentials, unchanged; the database from Plan 2):

```properties
jdbc.driverClassName=org.postgresql.Driver
jdbc.url=jdbc:postgresql://localhost:15432/tailorit
jdbc.username=tailorituser
jdbc.password=tailorituser
```

**`operon/pom.xml:28`** and **`:132-137`** — *Before:*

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

*After:* `org.postgresql:postgresql` 42.7.15 (latest on Maven Central, checked 2026-11-25; the 42.7 line still runs on Java 8,
which is what Plan 1 builds for):

```xml
		<postgresql.version>42.7.15</postgresql.version>
...
		<dependency>
			<groupId>org.postgresql</groupId>
			<artifactId>postgresql</artifactId>
			<version>${postgresql.version}</version>
			<scope>runtime</scope>
		</dependency>
```

**`compose.yaml`** (from Plan 2) — *Before:* only the `10-operon-schema.sql` mount. *After:* adds
`- ./operon/src/resources/META-INF/db/postgres/sample-test-data.sql:/docker-entrypoint-initdb.d/20-sample-test-data.sql:ro`.

### Code changes added by the re-review of 2026-11-27 (built in `b4ef942` and `b4ff368`)

*Before* is the file as `870b109` leaves it, with its line numbers. All three were tried on scratch copies against throwaway
databases (see *Status*, 2026-11-27); nothing in the repo was changed.

**`operon-postgres-schema.sql:142-165`** (findings 8, 13, 14) — *Before:*

```sql
CREATE FUNCTION update_timestamp() RETURNS trigger AS $update_timestamp$
    BEGIN
        IF NEW IS DISTINCT FROM OLD
           AND NEW.UPDATED_DATE IS NOT DISTINCT FROM OLD.UPDATED_DATE THEN
            NEW.UPDATED_DATE = CURRENT_TIMESTAMP;
        END IF;
        RETURN NEW;
    END;
$update_timestamp$ LANGUAGE plpgsql;

CREATE TRIGGER update_timestamp BEFORE UPDATE ON config_repository
    FOR EACH ROW EXECUTE PROCEDURE update_timestamp();
...                                   (the same for operon_case, operon_ttl_scheduler, operon_time_trigger_scheduler,
                                       operon_token_place_ref, operon_token, operon_task)
```

*After* (the whole block from line 142 to the end of the file is replaced):

```sql
-- Date rules Operon's code relies on: it was written against a database that stores dates this way.
--  1. Whole seconds: the fraction of a second is dropped.
--  2. UPDATED_DATE and CREATED_DATE never hold NULL: a NULL written to them stores the current time.
--  3. An update that changes the row but leaves UPDATED_DATE as it was sets UPDATED_DATE to the current time.
-- "The current time" is when the statement started, in whole seconds.
-- The trigger arguments name the table's date columns (lower case).
CREATE FUNCTION operon_date_rules() RETURNS trigger AS $operon_date_rules$
    DECLARE
        now_s timestamptz := date_trunc('second', statement_timestamp());
        new_row jsonb := to_jsonb(NEW);
        old_row jsonb := to_jsonb(OLD);
        fixed jsonb := '{}';
        col text;
        val timestamptz;
    BEGIN
        FOREACH col IN ARRAY TG_ARGV LOOP
            val := (new_row ->> col)::timestamptz;
            IF col = 'updated_date' AND TG_OP = 'UPDATE' THEN
                IF NEW IS DISTINCT FROM OLD AND val IS NOT DISTINCT FROM (old_row ->> col)::timestamptz THEN
                    val := now_s;
                END IF;
            END IF;
            IF val IS NULL AND col IN ('updated_date', 'created_date') THEN
                val := now_s;
            END IF;
            fixed := fixed || jsonb_build_object(col, date_trunc('second', val));
        END LOOP;
        RETURN jsonb_populate_record(NEW, fixed);
    END;
$operon_date_rules$ LANGUAGE plpgsql;

CREATE TRIGGER operon_date_rules BEFORE INSERT OR UPDATE ON config_repository
    FOR EACH ROW EXECUTE PROCEDURE operon_date_rules('updated_date', 'created_date');
CREATE TRIGGER operon_date_rules BEFORE INSERT OR UPDATE ON operon_case
    FOR EACH ROW EXECUTE PROCEDURE operon_date_rules('expiry_date', 'updated_date', 'created_date');
CREATE TRIGGER operon_date_rules BEFORE INSERT OR UPDATE ON operon_ttl_scheduler
    FOR EACH ROW EXECUTE PROCEDURE operon_date_rules('updated_date', 'created_date');
CREATE TRIGGER operon_date_rules BEFORE INSERT OR UPDATE ON operon_task
    FOR EACH ROW EXECUTE PROCEDURE operon_date_rules('trigger_time', 'in_progress_timeout_date',
        'expected_completion_date', 'actual_completion_date', 'updated_date', 'created_date');
CREATE TRIGGER operon_date_rules BEFORE INSERT OR UPDATE ON operon_token
    FOR EACH ROW EXECUTE PROCEDURE operon_date_rules('updated_date', 'created_date');
CREATE TRIGGER operon_date_rules BEFORE INSERT OR UPDATE ON operon_token_place_ref
    FOR EACH ROW EXECUTE PROCEDURE operon_date_rules('updated_date', 'created_date');
CREATE TRIGGER operon_date_rules BEFORE INSERT OR UPDATE ON operon_token_enabled_task
    FOR EACH ROW EXECUTE PROCEDURE operon_date_rules('created_date');
CREATE TRIGGER operon_date_rules BEFORE INSERT OR UPDATE ON operon_event_audit
    FOR EACH ROW EXECUTE PROCEDURE operon_date_rules('created_date');
CREATE TRIGGER operon_date_rules BEFORE INSERT OR UPDATE ON operon_time_trigger_scheduler
    FOR EACH ROW EXECUTE PROCEDURE operon_date_rules('updated_date', 'created_date');
```

How it maps to MySQL: each `TIMESTAMP` column (`updated_date`, `created_date`) gets rules 1-2 (and `updated_date` rule 3); each
`DATETIME` column (`expiry_date` and the four task dates) gets rule 1 only, as in MySQL, where NULL stays NULL in a nullable
`DATETIME` and a NULL `EXPECTED_COMPLETION_DATE` is refused on both. Rule 3 compares the value before the fraction is dropped,
so an update that sends a new `java.util.Date` keeps it, as on MySQL. (The one case that cannot be told apart, as before: a
statement that sends exactly the stored value, i.e. a date at `.000` in the same second, gets the current second, which MySQL
would not do; since that is the same second unless the two clocks differ, the stored value is the same.)
`operon_event_audit.CREATED_DATE` has MySQL's implicit `ON UPDATE` too, but nothing updates that table, so rule 3 is not given to
it. Checked on Postgres 19.0, 2026-11-27: the seed's four rows load unchanged (same `md5` and dates); an insert at `.789` stores
`.000`; an explicit `updated_date` is kept (fraction dropped); an update without it gets the current second; an update that
changes nothing keeps the old value; `updated_date = NULL` stores the current second.

**`operon-postgres-drop-schema.sql:1-8`** — *Before:*

```sql
DROP TRIGGER IF EXISTS update_timestamp ON config_repository;
...                                   (6 more, one per table)
DROP FUNCTION IF EXISTS update_timestamp();
```

*After:*

```sql
DROP TRIGGER IF EXISTS operon_date_rules ON config_repository;
DROP TRIGGER IF EXISTS operon_date_rules ON operon_case;
DROP TRIGGER IF EXISTS operon_date_rules ON operon_ttl_scheduler;
DROP TRIGGER IF EXISTS operon_date_rules ON operon_task;
DROP TRIGGER IF EXISTS operon_date_rules ON operon_token;
DROP TRIGGER IF EXISTS operon_date_rules ON operon_token_place_ref;
DROP TRIGGER IF EXISTS operon_date_rules ON operon_token_enabled_task;
DROP TRIGGER IF EXISTS operon_date_rules ON operon_event_audit;
DROP TRIGGER IF EXISTS operon_date_rules ON operon_time_trigger_scheduler;
DROP FUNCTION IF EXISTS operon_date_rules();
```

(the `drop table` and `drop sequence` lines after it stay as they are).

**`Case.xml:65`** (finding 15) — *Before:* `and operon_case.EXPIRY_DATE &lt; now()` — *After:*
`and operon_case.EXPIRY_DATE &lt; date_trunc('second', statement_timestamp())`

**`Case.xml:100, 347, 397, 411, 428, 449`** (finding 15) — in each, `CURRENT_TIMESTAMP` → `date_trunc('second',
statement_timestamp())`, nothing else on the line changes. Example, `:397` — *Before:*
`and operon_task.TRIGGER_TIME &lt; CURRENT_TIMESTAMP` — *After:*
`and operon_task.TRIGGER_TIME &lt; date_trunc('second', statement_timestamp())`. Afterwards `grep -c "CURRENT_TIMESTAMP\|now()"
Case.xml` is `0` and `grep -c "statement_timestamp" Case.xml` is `7`.

**`Case.xml`, 13 selects** (finding 16) — one new line just before the statement's closing `</select>`, nothing else changes.
Example, `getSubCasesByParentId` (`:47-50`) — *Before:*

```xml
	<select id="getSubCasesByParentId" resultMap="CaseVoResult" parameterClass="java.lang.Long">
		<include refid="selectCase_fragment"/>
		where operon_case.PARENT_CASE_ID = #value#
	</select>
```

*After:*

```xml
	<select id="getSubCasesByParentId" resultMap="CaseVoResult" parameterClass="java.lang.Long">
		<include refid="selectCase_fragment"/>
		where operon_case.PARENT_CASE_ID = #value#
		order by operon_case.CASE_ID
	</select>
```

| Statement (`</select>` line in `870b109`) | Line added before it |
|---|---|
| `getSubCasesByParentId` (`:50`), `getAllSubCasesFromRootId` (`:56`), `findAllCasesDueToExpireByCronExp` (`:67`) | `order by operon_case.CASE_ID` |
| `findTokensThatEnabledTask` (`:201`) | `order by operon_token.TOKEN_ID` |
| `findTasksBy_StatusAndRootCaseId` (`:333`), `findTasksBy_tokenId_taskStatus` (`:341`), `findTimeoutActivities` (`:354`), `findActivitiesAwaitingRetry` (`:365`), `findActivitiesForStartup` (`:377`), `findAutoWorkItemsForStartup` (`:390`), `findOverdueTimedWorkItemsForStartup` (`:404`), `findNotOverdueExplicitTimedWorkItemsForStartup` (`:435`, after the sub-select's closing `)`), `findAllWorkItemsDueToStartByCronExp` (`:456`) | `order by operon_task.TASK_ID` |

Not changed: `getCaseById`, `howManySubcasesNotClosed` (one row), `findAllExistingOpenCaseCronExp`, `findTasksBy_StatusAndCaseId`,
`findTokenPlaceRefByCaseId` (finding 16). Afterwards `grep -c "order by" Case.xml` is `13` and `findTokenPlaceRefByCaseId`'s
`operon_token_place_PLACE_REF` is at `Case.xml:234`.

### Code changes added by the re-review after the audit (task 10, not built yet)

*Before* is the file as `b4ff368` leaves it, with its line numbers (tabs as in the file). All of it was applied to a scratch copy
of `b4ff368` and run against throwaway databases (see *Status*, 2026-11-27, re-review after the audit); nothing in the repo was
changed.

**`Case.xml:68`** (finding 19) — *Before:* `and operon_ttl_scheduler.CRON_EXP = #value#` — *After:*
`and lower(rtrim(operon_ttl_scheduler.CRON_EXP)) = lower(rtrim(#value#))` (the leading tabs and the four trailing tabs stay).

**`Case.xml:458`** (finding 19) — *Before:* `where operon_time_trigger_scheduler.CRON_EXP = #value# ` — *After:*
`where lower(rtrim(operon_time_trigger_scheduler.CRON_EXP)) = lower(rtrim(#value#)) ` (indentation and the trailing space stay).

**`Case.xml:93-116`** (finding 20, `findAllExistingOpenCaseCronExp`) — *Before* (only the lines that change; `:94`, `:110-111`,
`:115`):

```xml
	<select id="findAllExistingOpenCaseCronExp" resultClass="java.lang.String">
		(select operon_time_trigger_scheduler.CRON_EXP  
...
		union
		(select operon_ttl_scheduler.CRON_EXP  
...
		where operon_case.CASE_STATUS = 'open')		
	</select>
```

*After:*

```xml
	<select id="findAllExistingOpenCaseCronExp" resultClass="java.lang.String">
		select distinct on (lower(rtrim(CRON_EXP))) CRON_EXP from (
		(select operon_time_trigger_scheduler.CRON_EXP, 1 as BRANCH
...
		union all
		(select operon_ttl_scheduler.CRON_EXP, 2 as BRANCH
...
		where operon_case.CASE_STATUS = 'open')		
		) as cron_exps
		order by lower(rtrim(CRON_EXP)), BRANCH
	</select>
```

The two sub-selects' `from`/`join`/`where` lines (`:95-109`, `:112-114`) stay exactly as they are.

**`Case.xml`, 8 selects** (finding 24) — *Before:* `		order by operon_task.TASK_ID` — *After:*
`		order by assoc_case.CASE_ID, operon_task.TASK_ID`, at `:337` (`findTasksBy_StatusAndRootCaseId`), `:360`
(`findTimeoutActivities`), `:372` (`findActivitiesAwaitingRetry`), `:385` (`findActivitiesForStartup`), `:399`
(`findAutoWorkItemsForStartup`), `:414` (`findOverdueTimedWorkItemsForStartup`), `:446`
(`findNotOverdueExplicitTimedWorkItemsForStartup`), `:468` (`findAllWorkItemsDueToStartByCronExp`). `:346`
(`findTasksBy_tokenId_taskStatus`) keeps `order by operon_task.TASK_ID`.

Afterwards in `Case.xml`: `grep -c "lower(rtrim(" ` is `4` (lines), `grep -c "order by"` is `14`,
`grep -c "order by assoc_case.CASE_ID, operon_task.TASK_ID"` is `8`, `grep -c "order by operon_task.TASK_ID"` is `1`, and
`operon_token_place_PLACE_REF` is at `:237`.

**`operon-postgres-schema.sql:139`** (finding 21) — *Before* (the last index line, followed by a blank line):

```sql
CREATE INDEX operon_event_audit_task_id_idx ON operon_event_audit (TASK_ID);
```

*After* (inserted after it, before the date-rule comment block):

```sql
CREATE INDEX operon_event_audit_task_id_idx ON operon_event_audit (TASK_ID);

-- Keys and lookups on text compare ignoring letter case and trailing spaces, the rule Operon's code was written against
-- (the same rule is used by the lookups in Case.xml and in ConfigurationHelper).
CREATE UNIQUE INDEX config_repository_key_ci ON config_repository (lower(rtrim(APPLICATION_NAME)), lower(rtrim(SERVER_ID)), lower(rtrim(FILE_NAME)));
CREATE UNIQUE INDEX operon_ttl_scheduler_key_ci ON operon_ttl_scheduler (CASE_ID, lower(rtrim(SCHEDULER_REF)));
CREATE UNIQUE INDEX operon_time_trigger_scheduler_key_ci ON operon_time_trigger_scheduler (TASK_ID, lower(rtrim(SCHEDULER_REF)));
```

The drop script needs no change (dropping a table drops its indexes). The four seed rows satisfy the new index (checked).

**`hoodox-commons/.../ConfigurationHelper.java:41-48`** (finding 21) — *Before:*

```java
 * <code>defaultServerId</code> and the file name. There is no fall-back to files.
 */
public class ConfigurationHelper {

	private static final String SELECT_CONTENT = "select CONTENT from config_repository "
			+ "where APPLICATION_NAME = ? and SERVER_ID = ? and FILE_NAME = ?";
```

*After:*

```java
 * <code>defaultServerId</code> and the file name, each compared ignoring letter
 * case and trailing spaces. There is no fall-back to files.
 */
public class ConfigurationHelper {

	// the three names are compared ignoring letter case and trailing spaces
	private static final String SELECT_CONTENT = "select CONTENT from config_repository "
			+ "where lower(rtrim(APPLICATION_NAME)) = lower(rtrim(?)) and lower(rtrim(SERVER_ID)) = lower(rtrim(?)) "
			+ "and lower(rtrim(FILE_NAME)) = lower(rtrim(?))";
```

**`hoodox-commons/.../ConfigurationHelperTest.java:142`** (finding 21; new tests after `useDatabaseIgnoresOtherApplicationsRows`,
which ends at `:142`) — *Before:* nothing. *After:*

```java

	@Test
	public void useDatabaseIgnoresLetterCaseAndTrailingSpaces() throws Exception {
		assertEquals(rootOfSharedXml("APP", "Server  "), "thisAppAndServer");
		ConfigurationHelper helper = databaseHelper("App ", "SERVER");
		helper.createDomFromFile("SHARED.xml ");
		assertEquals(parseRoot(helper.getDomAsString()).getTagName(), "thisAppAndServer");
	}

	@Test(expectedExceptions = XMLAccessException.class)
	public void useDatabaseKeepsLeadingSpaces() throws Exception {
		databaseHelper(" app", "server").createDomFromFile("shared.xml");
	}
```

(H2 compares exactly, like Postgres, so the first test fails against the *Before* helper and passes with the *After* one; seen.)

**`WorkflowCoreEngine.java:4, 23, 40, 64, 87, 107, 136, 165, 193, 205, 213, 221, 229`** (finding 22) — *Before* (two examples):

```java
import org.springframework.transaction.annotation.Transactional;
...
@Transactional(readOnly = true)
...
	@Transactional(readOnly = false, propagation = Propagation.REQUIRES_NEW)	
```

*After:* an import line before `:4`, and `isolation = Isolation.REPEATABLE_READ, ` as the first attribute of each of the 12
annotations (nothing else on the lines changes, `rollbackFor` lists included):

```java
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;
...
@Transactional(isolation = Isolation.REPEATABLE_READ, readOnly = true)
...
	@Transactional(isolation = Isolation.REPEATABLE_READ, readOnly = false, propagation = Propagation.REQUIRES_NEW)	
```

**`Audit.java:4, 12, 26, 40`** (finding 22) — the same: *Before* `@Transactional(readOnly=true)` and twice
`@Transactional(readOnly=false, propagation=Propagation.REQUIRES_NEW)`; *After* `@Transactional(isolation =
Isolation.REPEATABLE_READ, readOnly=true)` and `@Transactional(isolation = Isolation.REPEATABLE_READ, readOnly=false,
propagation=Propagation.REQUIRES_NEW)`, plus `import org.springframework.transaction.annotation.Isolation;` before `:4`.
Afterwards `grep -c "isolation = Isolation.REPEATABLE_READ"` is `12` (`WorkflowCoreEngine.java`) and `3` (`Audit.java`), and
`grep -c "@Transactional("` equals it in each file.

**`CaseSqlMapDao.java:7, 29-31, 70, 117, 163`** (finding 23) — *Before:*

```java
import org.springframework.jdbc.support.incrementer.DataFieldMaxValueIncrementer;
...
	public CaseSqlMapDao() {
		super();
	}
...
		if (0 == getSqlMapClientTemplate().update("updateCaseStatus", paramMap)) {
...
		if (0 == getSqlMapClientTemplate().update("updateToken", paramMap)) {
...
		if (0 == getSqlMapClientTemplate().update("updateTaskStatus", paramMap)) {
```

*After:*

```java
import java.sql.SQLException;

import org.springframework.dao.DataAccessException;
import org.springframework.jdbc.support.incrementer.DataFieldMaxValueIncrementer;
...
	public CaseSqlMapDao() {
		super();
	}

	/**
	 * Runs one of the lock-versioned updates and returns the number of rows updated. The engine's transactions
	 * run at REPEATABLE READ; there a row that another transaction changed and committed after this transaction's
	 * first read cannot be updated and the database reports a serialization failure (SQLSTATE 40001). Every such
	 * change also changed the row's LOCK_VERSION, so the update counts as 0 rows: a lock version mismatch.
	 */
	@SuppressWarnings("unchecked")
	private int updateLockVersioned(String statement, Map paramMap) {
		try {
			return getSqlMapClientTemplate().update(statement, paramMap);
		} catch (DataAccessException e) {
			for (Throwable cause = e; cause != null; cause = cause.getCause()) {
				if (cause instanceof SQLException && "40001".equals(((SQLException) cause).getSQLState())) {
					return 0;
				}
			}
			throw e;
		}
	}
...
		if (0 == updateLockVersioned("updateCaseStatus", paramMap)) {
...
		if (0 == updateLockVersioned("updateToken", paramMap)) {
...
		if (0 == updateLockVersioned("updateTaskStatus", paramMap)) {
```

The `DaoLockVersionException` blocks after each `if` stay exactly as they are, so the exception, error code and message are
today's.

### Code changes added by the re-review after the audit of `cdf39a2` (task 11, not built yet)

*Before* is `operon/src/main/java/com/hoodox/operon/workflow/WorkflowCoreEngineImpl.java` as `cdf39a2` leaves it, with its line
numbers (tabs as in the file). Applied to a scratch copy of `cdf39a2`: `mvn -B -o verify` gives `BUILD SUCCESS` with the baseline
(`hoodox-commons` 30/0, `operon` 9 run, the 2 baseline failures); the helper was run, as an exact copy, against real Quartz and
both databases (finding 26). Nothing in the repo was changed. This is the only file task 11 touches.

**`:18`** (imports) — *Before:* `import org.slf4j.LoggerFactory;` — *After:*

```java
import org.slf4j.LoggerFactory;
import org.springframework.transaction.support.TransactionSynchronizationAdapter;
import org.springframework.transaction.support.TransactionSynchronizationManager;
```

**`:1284`** — *Before:*

```java
	public static void _autoTriggerFinishActivityUsingQuartzScheduler(Activity activity) {
		org.quartz.Scheduler sched = Operon.getInstance().getScheduler();
```

*After* (the public method keeps its signature and today's behaviour for its other callers; its body moves, unchanged, into a
private overload with one more parameter):

```java
	public static void _autoTriggerFinishActivityUsingQuartzScheduler(Activity activity) {
		_autoTriggerFinishActivityUsingQuartzScheduler(activity, false);
	}

	private static void _autoTriggerFinishActivityUsingQuartzScheduler(Activity activity, boolean whenTransactionEnds) {
		org.quartz.Scheduler sched = Operon.getInstance().getScheduler();
```

**`:1308`** — *Before:* `			sched.scheduleJob(jobDetail, trigger);` — *After:* `			_scheduleJob(sched, jobDetail, trigger, whenTransactionEnds);`

**`:1330`** — *Before:*

```java
	public static void _setStartWorkItemTimerUsingQuartzScheduler(WorkItem workItem, String applicationName, Logger log) {
		org.quartz.Scheduler sched = Operon.getInstance().getScheduler();
```

*After:*

```java
	public static void _setStartWorkItemTimerUsingQuartzScheduler(WorkItem workItem, String applicationName, Logger log) {
		_setStartWorkItemTimerUsingQuartzScheduler(workItem, applicationName, log, false);
	}

	private static void _setStartWorkItemTimerUsingQuartzScheduler(WorkItem workItem, String applicationName, Logger log, boolean whenTransactionEnds) {
		org.quartz.Scheduler sched = Operon.getInstance().getScheduler();
```

**`:1361`** — *Before:* `			sched.scheduleJob(jobDetail, trigger);` (the one inside `try {`, followed by `if(log.isDebugEnabled()) {`) —
*After:* `			_scheduleJob(sched, jobDetail, trigger, whenTransactionEnds);` (the `catch (ObjectAlreadyExistsException e)` and
`catch (SchedulerException e)` blocks stay as they are, so a refused job is handled as today).

**`:1382`** — *Before:* `	public static void _kickOffAutoOrTimeTriggeredWorkItems(WorkItem[] workItems, String applicationName, Logger log) throws ResourceAccessDeniedException {`
— *After:* the constant and helper below, then that line unchanged:

```java
	/**
	 * Far-future start time of a job that is registered but held until its transaction ends.
	 */
	private static final Date HELD_UNTIL_TRANSACTION_ENDS = new Date(Long.MAX_VALUE / 2);

	/**
	 * Registers a Quartz job. With <code>whenTransactionEnds</code>, inside a transaction, the job is registered now
	 * (so a scheduling error still rolls the transaction back) but held, and is given its trigger once the
	 * transaction has committed or rolled back: the job changes rows this transaction has just changed, so it
	 * starts only after this transaction has released them, as it did when the database made it wait for them.
	 */
	private static void _scheduleJob(final org.quartz.Scheduler sched, JobDetail jobDetail, final Trigger trigger,
			boolean whenTransactionEnds) throws SchedulerException {
		if (!whenTransactionEnds || !TransactionSynchronizationManager.isSynchronizationActive()) {
			sched.scheduleJob(jobDetail, trigger);
			return;
		}
		sched.scheduleJob(jobDetail, new SimpleTrigger(trigger.getName(), trigger.getGroup(), HELD_UNTIL_TRANSACTION_ENDS));
		trigger.setJobName(jobDetail.getName());
		trigger.setJobGroup(jobDetail.getGroup());
		TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronizationAdapter() {
			public void afterCompletion(int status) {
				try {
					sched.rescheduleJob(trigger.getName(), trigger.getGroup(), trigger);
				} catch (SchedulerException e) {
					LoggerFactory.getLogger(WorkflowCoreEngineImpl.class).error("Cannot release job " + trigger.getName(), e);
				}
			}
		});
	}

	public static void _kickOffAutoOrTimeTriggeredWorkItems(WorkItem[] workItems, String applicationName, Logger log) throws ResourceAccessDeniedException {
```

(`org.quartz.Scheduler` is written in full because the file also imports `com.hoodox.operon.wfnet.toolspecific.Scheduler`.
`afterCompletion` runs for a commit and for a rollback, as MySQL's lock released the job in both cases; Spring logs and swallows
an exception thrown there, and `rescheduleJob` can only fail if the scheduler was shut down in between, when today's job would
not run either.)

**`:2332`** (`manuallyResumeCase`) — *Before:* `				_setStartWorkItemTimerUsingQuartzScheduler(workItems[i], aCase.getApplicationName(), log);` —
*After:* `				_setStartWorkItemTimerUsingQuartzScheduler(workItems[i], aCase.getApplicationName(), log, true);`

**`:2405`** (`excuteASingleActivityAwaitingRetry`) — *Before:* `		_autoTriggerFinishActivityUsingQuartzScheduler(activity);` —
*After:* `		_autoTriggerFinishActivityUsingQuartzScheduler(activity, true);`

Afterwards: `grep -c "sched.scheduleJob(" WorkflowCoreEngineImpl.java` is `5` (the helper's two and the three untouched ones at
the expire-case, implicit-scheduler and monitor jobs), `grep -c "_scheduleJob(sched, jobDetail, trigger, whenTransactionEnds)"`
is `2`, and `grep -cE "(log, true|activity, true)\);"` is `2`.

## Scope

- **In:** the Postgres schema, drop and seed scripts; `Case.xml`; the test Spring data-access file and `jdbc.properties`; the
  driver in `operon/pom.xml`; the seed mount in `compose.yaml`; removing the MySQL scripts; README wording. Since task 10
  (2026-11-27), also the places where Java must say what MySQL gave without being asked, each only to reproduce it: the
  isolation attribute of the `@Transactional` annotations (`WorkflowCoreEngine.java`, `Audit.java`), the `40001` → 0 rows rule of
  the three lock-versioned updates (`CaseSqlMapDao.java`), and the `config_repository` query of `hoodox-commons`'
  `ConfigurationHelper` with its H2 tests (a Plan 1 file, changed here because the database switch causes the difference).
- **Out:** MyBatis, Spring, connection-pool or other library upgrades ([Plan 4](done/261125-2113-upgrade-java-libraries-and-maven-to-latest.md));
  Flyway-style migrations (there is no deployed database to migrate); porting MySQL column comments; production configuration
  (the repo has none: the Spring files are test resources and host applications bring their own).

## Sequence diagrams

Task 11 only (tasks 1-10 change no runtime flow, see *Implementation*). Two entry points register a job inside their
transaction; both behave the same way.

**Retrying an activity** (`MonitorActivityJob` → `excuteASingleActivityAwaitingRetry`, finding 26):

```mermaid
sequenceDiagram
    participant M as MonitorActivityJob
    participant E as excuteASingleActivityAwaitingRetry (REQUIRES_NEW)
    participant DB as Postgres
    participant Q as Quartz
    participant F as FinishActivityJob
    M->>E: work item awaiting retry
    E->>DB: update work item to in_progress (lock version v+1), audit
    E->>Q: register finish job with a held trigger
    Note over E,Q: today the job gets its real trigger here and starts at once
    E->>DB: commit (or roll back)
    E->>Q: afterCompletion: real trigger (start now)
    Q->>F: start
    F->>DB: host actions, update work item with v+1: 1 row (after a rollback: 0 rows, as on MySQL)
```

**Resuming a case** (`Case.resume` → `manuallyResumeCase`, finding 26):

```mermaid
sequenceDiagram
    participant H as Host
    participant E as manuallyResumeCase (REQUIRES_NEW)
    participant DB as Postgres
    participant Q as Quartz
    participant S as StartWorkItemJob
    H->>E: resume
    E->>DB: update case to open, audit
    loop each explicit timed work item
        E->>Q: register start job with a held trigger
    end
    E->>DB: commit (or roll back)
    E->>Q: afterCompletion: each job gets its real trigger (its start time, or now if overdue)
    Q->>S: start at the trigger time
    S->>DB: fire the work item, then read the case status (sees open)
```

The diagrams are the owning team's own (self-approved, 2026-11-27; checked with `h:mermaid-check`).

## Implementation

**Folders touched** (this repo has no `.claude/rules/`, so no scoped rule applies):
- `operon/src/resources/META-INF/db/postgres/` → no scoped rule
- `operon/src/resources/META-INF/db/mysql/` (deleted) → no scoped rule
- `operon/src/main/java/com/hoodox/operon/persistence/ibatis/sqlmap/` → no scoped rule
- `operon/src/test/resources/META-INF/` → no scoped rule
- `operon/` (`pom.xml`) → no scoped rule
- repo root (`compose.yaml`, `README.md`) → no scoped rule
- `operon/src/main/java/com/hoodox/operon/workflow/` (task 10: `WorkflowCoreEngine.java`, `Audit.java`; task 11:
  `WorkflowCoreEngineImpl.java`; task 12 per Open question 2) → no scoped rule
- `operon/src/main/java/com/hoodox/operon/persistence/ibatis/sqlmapdao/` (task 10) → no scoped rule
- `hoodox-commons/src/main/java/com/hoodox/commons/configurable/`, `hoodox-commons/src/test/java/com/hoodox/commons/configurable/`
  (task 10) → no scoped rule

**Flow:** see `## Sequence diagrams` for task 11 (the moment two jobs start). Tasks 1-10: none — the same statements run in the same order through the same DAO; only their SQL dialect, two column types, the
id source, a trigger on the date columns, the row order of 13 selects, the text comparisons of 3 selects and of the
`config_repository` lookup, and the isolation level of the existing transactions change, with no new branch or entry point (the
`40001` rule maps one database error onto the existing 0-rows branch).

Tasks 1-7 are built (commit `870b109`, local). Task 8 is the re-review's addition (2026-11-27), built in local commit `b4ef942`
under the name `mysql_date_rules`. Task 9 (follow-up, 2026-11-27) renames it to `operon_date_rules` and rewrites its comment
so that no file outside `todos/` and `documents/` names MySQL (the plan's intended outcome and the final `grep`); it is built on
top of `b4ef942` in a new commit. The snippets in *Code changes added by the re-review* show the name and comments after task 9.
Task 9 is built in local commit `b4ff368`. Task 10 (re-review after the audit, 2026-11-27) is built on top of `b4ff368` in
local commit `cdf39a2`. Task 11 (re-review after the audit of `cdf39a2`, 2026-11-27) is built on top of `cdf39a2` in a new
commit, whatever the answer to Open question 2; task 12 only after the user's answer.

1. Schema
   - edit: `operon/src/resources/META-INF/db/postgres/operon-postgres-schema.sql` — findings 3, 5, 6, 7, 8 (see Approach)
   - edit: `operon/src/resources/META-INF/db/postgres/operon-postgres-drop-schema.sql` — triggers and function first (as today),
     then tables child-first (as today), then `drop sequence if exists` for the four sequences
2. Seed data
   - new: `operon/src/resources/META-INF/db/postgres/sample-test-data.sql` — finding 11: two `insert into config_repository
     (APPLICATION_NAME, SERVER_ID, FILE_NAME, CONTENT, UPDATED_DATE, CREATED_DATE) values ...` statements with the same four rows
     and timestamps as `mysql/sample-test-data.sql`; rows 1-2 (source lines 5-6) as `E'...'` literals, rows 3-4 (source lines
     11-574) also decoded the MySQL way (finding 11); build it with a small one-off `python3 -I` conversion and check the four
     `content` values by comparing `md5(content)` against the same text decoded from the MySQL file
3. SQL map
   - edit: `operon/src/main/java/com/hoodox/operon/persistence/ibatis/sqlmap/Case.xml` — findings 1 and 2 only (line 230 stays)
4. Spring and JDBC configuration
   - edit: `operon/src/test/resources/META-INF/operon-dataAccessContext-local.xml` — incrementers, `sequenceDaoAware`
   - edit: `operon/src/test/resources/META-INF/jdbc.properties` — driver and URL
5. Driver
   - edit: `operon/pom.xml` — remove `mysql-connector-java` (property line 28, dependency lines 132-137); add `postgresql` 42.7.15
6. Docker seed
   - edit: `compose.yaml` — mount `sample-test-data.sql` as `20-sample-test-data.sql`
7. Remove MySQL
   - delete: `operon/src/resources/META-INF/db/mysql/operon-mysql-schema.sql`, `operon-mysql-drop-schema.sql`, `sample-test-data.sql`
   - edit: `README.md` — database section says PostgreSQL only; `operon/README.txt` prerequisites line "4. Mysql" → "4. Docker
     (PostgreSQL, see README.md)", and its "Configuring Mysql" section (`README.txt:118-162`, from the `====` line above that
     title to the `mysqladmin shutdown` step) → a three-line "Database" section pointing to README.md's Docker database section
8. MySQL's date rules and row order (re-review 2026-11-27; see *Code changes added by the re-review*)
   - edit: `operon/src/resources/META-INF/db/postgres/operon-postgres-schema.sql` — replace `update_timestamp()` and its 7
     triggers (`:142-165`) with `operon_date_rules()` and its 9 triggers (findings 8, 13, 14)
   - edit: `operon/src/resources/META-INF/db/postgres/operon-postgres-drop-schema.sql` — the 9 `DROP TRIGGER` lines and the
     `DROP FUNCTION` for `operon_date_rules` instead of `update_timestamp` (`:1-8`)
   - edit: `operon/src/main/java/com/hoodox/operon/persistence/ibatis/sqlmap/Case.xml` — the 7 clock comparisons (finding 15)
     and the 13 `order by` lines (finding 16); nothing else in the file
   - no Java file, no Spring file, no seed change; `CaseSqlMapDao.java` and `WorkflowCoreEngineImpl.java` stay as they are
   - run `## Verification` in full (the statement check includes the new engine-shaped cases), then commit
9. Neutral name and comments for the date-rule trigger (follow-up 2026-11-27, on top of `b4ef942`; no behaviour change)
   - edit: `operon/src/resources/META-INF/db/postgres/operon-postgres-schema.sql` — replace every `mysql_date_rules` with
     `operon_date_rules` (function name, its `$mysql_date_rules$` dollar-quote tags at `:149` and `:172`, the 9 `CREATE TRIGGER`
     names and the 9 `EXECUTE PROCEDURE` calls, `:149-192`: 20 lines); replace the comment block `:142-148` — *Before:*

     ```sql
     -- MySQL's rules for the date columns, which the code relies on (MySQL TIMESTAMP and DATETIME columns):
     --  1. MySQL keeps whole seconds: the fraction of a second is dropped.
     --  2. UPDATED_DATE and CREATED_DATE are MySQL TIMESTAMP NOT NULL: a NULL written to them stores the current time.
     --  3. UPDATED_DATE is ON UPDATE CURRENT_TIMESTAMP: an update that changes the row but leaves UPDATED_DATE as it was
     --     sets it to the current time.
     -- "The current time" is MySQL's NOW(): when the statement started, in whole seconds.
     -- The trigger arguments name the table's date columns (lower case).
     ```

     *After:*

     ```sql
     -- Date rules Operon's code relies on: it was written against a database that stores dates this way.
     --  1. Whole seconds: the fraction of a second is dropped.
     --  2. UPDATED_DATE and CREATED_DATE never hold NULL: a NULL written to them stores the current time.
     --  3. An update that changes the row but leaves UPDATED_DATE as it was sets UPDATED_DATE to the current time.
     -- "The current time" is when the statement started, in whole seconds.
     -- The trigger arguments name the table's date columns (lower case).
     ```

     Nothing else in the file changes (the function body is identical apart from the name).
   - edit: `operon/src/resources/META-INF/db/postgres/operon-postgres-drop-schema.sql` — `mysql_date_rules` →
     `operon_date_rules` in its 10 lines (`:1-10`: 9 `DROP TRIGGER`, 1 `DROP FUNCTION`)
   - check: after the edits `grep -c mysql_date_rules` on both files is `0`, and
     `grep -c operon_date_rules` is `20` (schema) and `10` (drop)
   - run: `scripts/operon-db.sh reset`, the trigger query and the date-rule check of `## Verification`, the drop-then-schema
     re-run, `mvn -B clean install && mvn -B -Pdb-tests -pl operon verify`, the statement check's Postgres run (the MySQL run uses
     the pre-change files and is unaffected), and the final MySQL `grep`; then commit
10. MySQL's text rules, isolation and row order (re-review after the audit, 2026-11-27, on top of `b4ff368`; findings 19-24;
    every snippet is in *Code changes added by the re-review after the audit*)
   - edit: `operon/src/main/java/com/hoodox/operon/persistence/ibatis/sqlmap/Case.xml` — `:68` and `:458` (cron comparisons),
     `:93-116` (`findAllExistingOpenCaseCronExp`), the 8 `order by` lines (`:337, 360, 372, 385, 399, 414, 446, 468`); nothing
     else (`:346` stays)
   - edit: `operon/src/resources/META-INF/db/postgres/operon-postgres-schema.sql` — the comment and 3 `CREATE UNIQUE INDEX`
     lines after `:139`; the drop script and the seed stay as they are
   - edit: `hoodox-commons/src/main/java/com/hoodox/commons/configurable/ConfigurationHelper.java` — `SELECT_CONTENT` and the
     class comment (`:41-48`)
   - edit: `hoodox-commons/src/test/java/com/hoodox/commons/configurable/ConfigurationHelperTest.java` — the two new tests after
     `:142`
   - edit: `operon/src/main/java/com/hoodox/operon/workflow/WorkflowCoreEngine.java` (12 annotations + import) and
     `operon/src/main/java/com/hoodox/operon/workflow/Audit.java` (3 annotations + import) — `isolation =
     Isolation.REPEATABLE_READ` only
   - edit: `operon/src/main/java/com/hoodox/operon/persistence/ibatis/sqlmapdao/CaseSqlMapDao.java` — `updateLockVersioned` and
     its 3 calls, 2 imports
   - no other file: `WorkflowCoreEngineImpl.java`, the Quartz jobs, the Spring XML files, `jdbc.properties`, the drop script and
     the seed stay as they are
   - check: the `grep` counts given with the snippets (`Case.xml`: 4, 14, 8, 1, `:237`; annotations 12 and 3)
   - run `## Verification` in full, including the statement check's new cases 8-11 on both databases (the MySQL run keeps the
     pre-change files, Connector/J 5.1.5 and the `hoodox-commons` jar as `b4ff368` builds it, i.e. today's SQL; the Postgres
     run uses this task's build), then commit
11. Start the two in-transaction jobs once their transaction has ended (re-review after the audit of `cdf39a2`, 2026-11-27,
    on top of `cdf39a2`; finding 26; every snippet is in *Code changes added by the re-review after the audit of `cdf39a2`*;
    independent of Open question 2)
   - edit: `operon/src/main/java/com/hoodox/operon/workflow/WorkflowCoreEngineImpl.java` — 2 imports, the two private
     overloads, `_scheduleJob` and its constant, the two `sched.scheduleJob` calls at `:1308` and `:1361`, the two calls at
     `:2332` and `:2405`; nothing else (the jobs, `Activity.java`, `StartWorkItemJob.java`, the other three `scheduleJob`
     calls, the Spring files stay as they are)
   - check: the three `grep` counts given with the snippets (`5`, `2`, `2`)
   - run `## Verification` in full, including the statement check's case 12 on both databases, then commit
12. Transaction isolation — **the user chose option A (2026-11-27): build the A bullet below, nothing from B, C1 or C2; its
    file changes are exact as written, with `b4ff368` as the *After*.** (Written before the answer:) the owning
    team then writes this task's exact *Before*/*After* into *Approach* (plan first) and clears `NEEDS RE-REVIEW`. What each
    answer means for the files:
   - A: revert task 10's isolation part only: the import and `isolation = Isolation.REPEATABLE_READ, ` in the 12 annotations of
     `WorkflowCoreEngine.java` and the 3 of `Audit.java`, and `updateLockVersioned` with its 2 imports in
     `CaseSqlMapDao.java` (the three calls go back to `getSqlMapClientTemplate().update(...)`); these hunks become exactly as in
     `b4ff368`. Verification case 9 then expects the `READ COMMITTED` results listed there.
   - B: no file changes; *Risks* keeps findings 25, 27 and 29.
   - C1: A's revert of the 15 annotations (the `40001` rule stays), plus in `operon-postgres-schema.sql` a first statement
     `DO $$ BEGIN EXECUTE format('ALTER DATABASE %I SET default_transaction_isolation = %L', current_database(), 'repeatable read'); END $$;`
     (needs the database owner; applies to new connections and to every transaction on that database, the host's own
     included); *Risks* keeps findings 27 and 29.
   - C2: A's revert, plus one snapshot for `_initialise` only: a statement
     `<update id="useOneSnapshotForThisTransaction">SET TRANSACTION ISOLATION LEVEL REPEATABLE READ</update>` in `Case.xml`, a
     `useOneSnapshotForThisTransaction()` method on `CaseDao`/`CaseSqlMapDao`, and as the first statement of
     `WorkflowCoreEngineImpl._initialise` a call to it when the proxy started a new transaction
     (`TransactionAspectSupport.currentTransactionStatus().isNewTransaction()`; when `_initialise` joins a host transaction
     that has already run a query, Postgres refuses the statement, seen, so it is skipped there).

## Verification

> **Option A (the user's answer to Open question 2) overrides these expectations below, wherever they describe task 10's
> isolation set-up or compare racing transactions with MySQL:**
> - text counts: no `Isolation` import, no `isolation =` in `WorkflowCoreEngine.java` or `Audit.java`, no
>   `updateLockVersioned` or `40001` in `CaseSqlMapDao.java`; `git diff b4ff368 -- <those three files>` is empty;
> - statement check case 9 (Postgres only): (a) every call prints `2` / `read committed` (`_initialise` read-only `on`);
>   (b) run at the driver default, Postgres lists the new item (finding 22, accepted); (c) run at the driver default, Postgres
>   prints `2 then 1`, `closed` v1, and the update succeeds (accepted). These three are **not** required to match MySQL;
> - case 12 is unchanged and required: with task 11, **0** failures on Postgres;
> - case 13 is **not run** (the user chose not to pursue behaviour under colliding transactions).
>
> Everything else in Verification applies as written.

```bash
scripts/operon-db.sh reset && scripts/operon-db.sh logs | grep -E "10-operon-schema|20-sample-test-data|ERROR"
```
Expected: both scripts listed, no `ERROR`.

```bash
scripts/operon-db.sh psql -c '\ds' -c '\di' \
  -c "select file_name, md5(content) from config_repository order by file_name;"
```
Expected: 4 sequences (`operon_case_sequence`, `operon_event_audit_sequence`, `operon_task_sequence`, `operon_token_sequence`);
the 8 new `*_idx` indexes, the 3 unique `*_key_ci` indexes (task 10) plus the primary keys; 4 seed rows whose `md5` values equal those printed by the conversion step
(`5ee6c7b1...`, `3a4c6434...`, `9917cc8c...`, `5a980cb9...`, as on MySQL).

```bash
scripts/operon-db.sh psql -Atc "select tgname, tgrelid::regclass from pg_trigger where not tgisinternal order by 2;" \
  -c "select count(*) from pg_proc where proname in ('update_timestamp', 'mysql_date_rules', 'operon_date_rules');"
```
Expected: 9 rows, all `operon_date_rules`, one for each of the 9 tables (every table has a date column: `config_repository`, `operon_case`, `operon_event_audit`, `operon_task`, `operon_time_trigger_scheduler`, `operon_token`,
`operon_token_enabled_task`, `operon_token_place_ref`, `operon_ttl_scheduler`); then `1` (only `operon_date_rules` exists;
neither the old `update_timestamp` nor the task 8 name `mysql_date_rules` is left).

Date rules (finding 8, 13, 14), on the freshly reset local database; it writes one test row, so `reset` follows:

```bash
scripts/operon-db.sh psql -At \
  -c "insert into operon_token values (90001,'free',null,0,'2001-02-03 04:05:06.789+00','2001-02-03 04:05:06.789+00');" \
  -c "select 'insert', updated_date, created_date from operon_token where token_id=90001;" \
  -c "update operon_token set token_status='locked', updated_date='2002-01-01 00:00:00.5+00' where token_id=90001;" \
  -c "select 'explicit', updated_date from operon_token where token_id=90001;" \
  -c "update operon_token set token_status='consumed' where token_id=90001;" \
  -c "select 'implicit', updated_date > now() - interval '5 s', extract(microseconds from updated_date)::int % 1000000 from operon_token where token_id=90001;" \
  -c "update operon_token set updated_date='2003-01-01+00' where token_id=90001;" \
  -c "update operon_token set token_status='consumed' where token_id=90001;" \
  -c "select 'nochange', updated_date from operon_token where token_id=90001;" \
  -c "update operon_token set updated_date=null where token_id=90001;" \
  -c "select 'null', updated_date > now() - interval '5 s' from operon_token where token_id=90001;" \
&& scripts/operon-db.sh reset
```
Expected: `insert|2001-02-03 04:05:06+00|2001-02-03 04:05:06+00` (fraction dropped); `explicit|2002-01-01 00:00:00+00`;
`implicit|t|0`; `nochange|2003-01-01 00:00:00+00`; `null|t`; no error.

```bash
mvn -B clean install && mvn -B -Pdb-tests -pl operon verify
```
Expected: `BUILD SUCCESS`; `hoodox-commons` 30 tests, 0 failures (28 before task 10, plus its 2 new `ConfigurationHelperTest`
tests; counter-check: with `ConfigurationHelper.java` as in `b4ff368`, `useDatabaseIgnoresLetterCaseAndTrailingSpaces` fails);
the 9 `testng.xml` tests give Plan 1's baseline (2 named failures). The 5 `WorkflowEngineTest` tests
give the same result as on MySQL today: the Spring context reads `OperonRegistery.xml` and the net from `config_repository`
**on Postgres** (log shows the registry loaded, no SQL or connection error) and then stops at the known
`ClassCastException` at `WopedJAXBHelper.java:324` (Plan 1, *Test results today*). That is exactly what they do on MySQL today
(re-run 2026-11-26 on MySQL 5.5 with the original toolchain, Plan 1 → *Original toolchain, re-run*). Any SQL error is a failure of this plan.
If the user's answer to Plan 1's Open question 1 makes those tests runnable, the expectation becomes the result they give on
MySQL, and this Verification is updated first.

Statement check (the engine cannot start, so the SQL is exercised directly). A throwaway Java class, written and compiled in a
new folder under the session scratchpad (never in the repo), loads only `/META-INF/operon-dataAccessContext-local.xml` and calls
the `caseDao` bean (`CaseDao.java`), each step in its own `REQUIRES_NEW` `TransactionTemplate` on the context's
`transactionManager` (as the engine's proxied methods run), printing one line per step (`OK <result>` or `FAIL <exception> /
<root cause>`). **Every value object is filled exactly as the engine fills it**, copied from the code, never with extra fields:
`openCase` (`WorkflowCoreEngineImpl.java:481-492`), `_openSingleSubCase` (`:704-714`), the token (`:394-400`), the place reference
(`:553-561`), the work item (`_enableSingleWorkItemFromPlaceWithToken`, `:826-859`, for an auto, a timed and a manual transition),
`addTokenEnabledTask(token, task)` as called at `:862`, the implicit-timer schedulers from `_createTimeTriggerSchedulers`
(`:918-930`, **no dates**), status changes as `_updateWorkItemStatus` / `_updateCaseStatus` (`:1186-1222`), firing as
`_fireTokensAtWorkItem` (`:1028-1056`, one transaction), audits as `AuditImpl._auditEvent` (`AuditImpl.java:47-82`). The same
class runs twice: against Postgres (this branch, `scripts/operon-db.sh reset` first) and against a throwaway MySQL 5.5 container
(name starting `operon-`, published on a free `127.0.0.1` port, not 5432/15432) loaded with the **pre-change** schema from
`git show 870b109~1:operon/src/resources/META-INF/db/mysql/operon-mysql-schema.sql` with its **four** `type=MYISAM` lines (one
per sequence table; `grep -c 'type=MYISAM'` prints `4`) written as `ENGINE=MYISAM` (MySQL 5.5 refuses `type=`), and the old seed
(`git show 870b109~1:operon/src/resources/META-INF/db/mysql/sample-test-data.sql`), using on the class path, ahead of
`operon/target/test-classes`, an overlay folder with
the pre-change `Case.xml`, `operon-dataAccessContext-local.xml` and `jdbc.properties` (from `git show 870b109~1:...`, URL pointed
at the container) and `mysql:mysql-connector-java:5.1.5` from the local Maven repository, and `hoodox-commons` as `b4ff368`
builds it (today's `config_repository` SQL). Run the JVM with `-Duser.timezone=UTC`. Cases 3 (once per size), 8, 9 and 10 each start from a freshly
loaded database (MySQL: drop and re-create the database and load schema and seed; Postgres: `scripts/operon-db.sh reset`).
Cases and what both databases must print (the same, line for line, apart from ids, clock values and driver names):

1. **Engine flow:** `createCase`, `addTimeToLiveScheduler`, audit "new", `createToken`, `addTokenPlaceRef`; three work items, each
   `createTask` + `addTokenEnabledTask`; `addTimeTriggerSchedulers` for the timed one. All `OK`; the three
   `operon_token_enabled_task` rows and the scheduler row carry `created_date` (and `updated_date`) = the time of the statement in
   whole seconds. Then `findFreeTokensThatEnabledTask` → 1 token; `findEnabledTasksByTokenId` → the three ids ascending;
   `findAllWorkItemsDueToStartByCronExp` → the timed one; fire the auto work item (others redundant, token locked); finish it and
   close the case; a stale lock version → `DaoLockVersionException`; `findWorkItemsFromCaseId` → no rows (finding 18).
   (On `870b109` this case fails: `addTokenEnabledTask` and `addTimeTriggerSchedulers` give `null value in column ...`.)
2. **`start_at_startup`:** for each of the five statements behind the six `= true` places (`findAllExistingOpenCaseCronExp`,
   `findActivitiesForStartup`, `findAutoWorkItemsForStartup`, `findOverdueTimedWorkItemsForStartup`,
   `findNotOverdueExplicitTimedWorkItemsForStartup`), two rows that meet all its other conditions and differ only in
   `startAtStartup` (`TRUE` / `FALSE`): each returns the `TRUE` row and never the `FALSE` one.
3. **Row order:** 300 root cases, each with one token and three timed work items due 5 s ago (`createTask` +
   `addTokenEnabledTask` + `addTimeTriggerSchedulers` on cron `0 0/7 * * * ?`); the first work item of each case is suspended and
   resumed (`_updateWorkItemStatus` to `suspended`, then `enabled`); then `analyze` (MySQL: `analyze table ...`).
   `findAllWorkItemsDueToStartByCronExp("0 0/7 * * * ?")` and `findOverdueTimedWorkItemsForStartup()` list, for every case, the
   lowest id first: `0` cases out of order on both (on `870b109` Postgres gave 299 of 300). With one case, 4 such work items and
   3 subcases (the first subcase updated): `findWorkItemsFromRootCaseId`, `findEnabledTasksByTokenId`, `findSubCasesByParentId`,
   `getAllSubCasesFromRootId` return ascending ids on both.
   **Across a case and its subcases (finding 24; this part would have caught the gap):** for each root case, two open subcases
   and one free token; for each of 7 kinds of work item (auto: `enabled`, no trigger time, linked to the token with
   `addTokenEnabledTask`; overdue: `enabled`, due 60 s ago; not due: `enabled`, due in 1 h; cron: `enabled`, due 60 s ago, with a
   `0 0/7 * * * ?` scheduler; in progress: `in_progress`, timeout in 1 h; timed out: `in_progress`, timeout 60 s ago; retry:
   `await_retry`) five work items created in the order root, subcase 1, root, subcase 2, subcase 1, the first of each five then
   updated once (`updateTaskStatus` with the next lock version); each root also gets a `0 0/7 * * * ?` time-to-live scheduler and
   an expiry date 60 s ago; then `analyze`. Run at three sizes: 1 root; 300 roots after 2,000 closed cases with 5 `finished` work
   items each; 300 roots after 20,000 closed cases with 1 `finished` work item each. For each finder print whether the ids come
   case by case (sorted by the work item's case id, then id), in plain id order, or otherwise. Expected on both, at every size:
   "case then id" for `findWorkItemsFromRootCaseId` and `findActivitiesFromRootCaseId` (first root; 20 and 10 rows, starting
   `1, 3, 6, 8, ...` at size 1), `findAutoWorkItemsForStartup` (`1, 3, 2, 5, 4` at size 1), `findOverdueTimedWorkItemsForStartup`,
   `findNotOverdueExplicitTimedWorkItemsForStartup`, `findAllWorkItemsDueToStartByCronExp("0 0/7 * * * ?")`,
   `findActivitiesForStartup`, `findTimeoutActivities`, `findActivitiesAwaitingRetry`; plain id order for
   `findEnabledTasksByTokenId` (first token, 5 rows); `findAllCasesDueToExpireByCronExp` ascending case id (1 and 300 rows).
   Counter-check: on `b4ff368` Postgres prints plain id order for the eight "case then id" finders.
4. **Seconds:** a case with all three dates at `.789` reads back at `.000` on both. Wait until 0.40-0.45 s into a second, then
   create two timed work items due at `.100` and `.900` of that second: neither id is in the result of
   `findOverdueTimedWorkItemsForStartup` or of `findNotOverdueExplicitTimedWorkItemsForStartup`, on both (on `870b109` Postgres
   listed `.100` as overdue and `.900` as not due).
5. **Text:** a 51-character `resourceId`, `errorCode` and `caseTypeRef` each → `DataIntegrityViolationException`, no row; a
   `null` `resourceId` → `DataIntegrityViolationException`; a 900-character error message → stored, cut to 500 by the engine; an
   empty `resourceId` → stored. Also printed, the known difference (finding 18, not a failure): `rü€中` reads back `rü€?` on
   MySQL. (`findAllCasesDueToExpireByCronExp` with the stored `0 0 12 ? * MON` given as `... mon` / `... MON ` finds the case on
   both since task 10; it is part of case 8.)
6. **The other DAO methods:** `getCaseById` of a missing id → `null`; `howManyChildrenCaseNotClosed` → `1` (`Integer`) for a root
   with one open subcase; `findActivitiesFromRootCaseId`, `findActivitiesFromCaseId` (→ none), `findActivitiesForStartup`,
   `findTimeoutActivities` (an `in_progress` item whose timeout passed), `findActivitiesAwaitingRetry`, a stale `updateToken` →
   `DaoLockVersionException`; read back `startAtStartup = true`, `retryCount = 0`, `priorityWeighting = 1`, `parentCaseId = null`;
   `findTokenPlaceRefVosByCaseId` → `BadSqlGrammarException` on both (finding 4).
7. **Concurrency:** two connections from the `dataSource`, both `autoCommit=false`, default isolation (MySQL reports 4 =
   `REPEATABLE READ`, Postgres 2 = `READ COMMITTED`): A reads a case's `LOCK_VERSION`; B bumps it and commits; A's update with
   the old version → `0 row(s)` on both. (The repeated count of open root cases, unchanged on MySQL and changed on Postgres at the
   driver's default, is now case 9, run at the isolation the engine uses.)
8. **Cron text as Quartz passes it (finding 19; would have caught the gap):** one open root case, expiry 60 s ago, with a
   time-to-live scheduler `s1` on `0 0 12 ? * mon-sun`; one `enabled` work item due 60 s ago with an implicit-timer scheduler
   `s2` on `0 0/5 * ? * Mon-Sun` (no dates, as `_createTimeTriggerSchedulers`). Query each finder with the stored text, with
   `new org.quartz.CronTrigger(text, "g", text).getCronExpression()` (what `TriggerExpireCasesOrStartWorkItemsJob.java:41`
   passes; print it: `0 0 12 ? * MON-SUN`, `0 0/5 * ? * MON-SUN`), with that plus a trailing space, and with a leading space.
   Expected on both: `findAllCasesDueToExpireByCronExp` → 1, 1, 1, 0 rows; `findAllWorkItemsDueToStartByCronExp` → 1, 1, 1, 0.
   (`b4ff368` Postgres: 1, 0, 0, 0 for both.) Then a second open case with scheduler `s1` on `0 0 12 ? * MON-SUN`:
   `findAllExistingOpenCaseCronExp` → 1 row on both (`b4ff368` Postgres: 2, finding 20).
9. **Isolation as the engine runs it (findings 22-23; would have caught the gap):** (a) build the engine's transaction proxies
   the way `applicationContext.xml:15-44` does (`TransactionProxyFactoryBean`, `AnnotationTransactionAttributeSource`, the
   context's `transactionManager`) around a `java.lang.reflect.Proxy` of `WorkflowCoreEngine` and of `Audit` whose handler prints
   `getTransactionIsolation()` of `DataSourceUtils.getConnection(dataSource)` and `current_setting('transaction_isolation')`,
   `current_setting('transaction_read_only')`; call `_initialise`, `fireTokensAtWorkItems`, `finishActivity` and both `Audit`
   methods, then print the same on a new pooled connection. Expected on Postgres: `4` / `repeatable read` inside all five
   (`_initialise` also `on`, the others `off`), then `2` / `read committed` (on `b4ff368`: `2` / `read committed` inside all
   five). (Postgres only: the MySQL run uses the pre-change interfaces, where `@@tx_isolation` is `REPEATABLE-READ` in every
   transaction, printed by (b).) (b) `_initialise`'s shape: a read-only `REPEATABLE_READ` `TransactionTemplate` runs
   `findActivitiesForStartup`, then an inner `REQUIRES_NEW` one creates an open case with an auto work item (`enabled`, no
   trigger time, `startAtStartup` true) and commits, then the outer runs `findAutoWorkItemsForStartup`: the new item is **not**
   listed, on both (at the driver default, Postgres lists it). (c) An engine method's shape: a parent with two open subcases;
   a `REQUIRES_NEW` `REPEATABLE_READ` transaction A counts `howManyChildrenCaseNotClosed` (2), an inner `REQUIRES_NEW`
   transaction B closes subcase 1 with its lock version and commits, A counts again, re-reads subcase 1 with `getCaseById` and
   updates it with the re-read lock version, then rolls back. Expected on both: `2 then 2`, re-read `open` v0, update →
   `DaoLockVersionException`. (At the driver default Postgres gives `2 then 1`, `closed` v1, update succeeds; at
   `REPEATABLE_READ` without the task 10 DAO change, `CannotSerializeTransactionException`.)
10. **Text keys and `config_repository` (finding 21; would have caught the gap):** a second time-to-live scheduler `S1` and a
    third `s1 ` beside `s1` on one case, and an implicit-timer scheduler `S2` beside `s2` on one work item → each
    `DataIntegrityViolationException` on both (`b4ff368` Postgres: stored). Plain JDBC inserts into `config_repository` of
    `tailorit`/`default`/`Probe.xml` (stored), `TAILORIT`/`default`/`Probe.xml` and `tailorit`/`default `/`Probe.xml` (refused on
    both: SQLSTATE `23000` MySQL, `23505` Postgres), `tailorit`/`default`/`Prüfung.xml` (stored). Then `ConfigurationHelper`
    (`useDatabase` true, the context's `dataSource`) asked for `tailorit`/`default`/`Probe.xml`, `TailorIT`/`DEFAULT`/`probe.XML`,
    `tailorit `/`default  `/`Probe.xml ` → found on both; ` tailorit`/`default`/`Probe.xml` → `XMLAccessException` on both;
    `PRÜFUNG.XML` → found on both; `Prufung.xml` → `XMLAccessException` on both. Printed as the one kept difference (finding 21,
    not a failure): `Pryfung.xml` → found on MySQL only.
11. **Index use:** on the Postgres database after case 10, `set enable_seqscan = off; explain (costs off) select CONTENT from
    config_repository where lower(rtrim(APPLICATION_NAME)) = lower(rtrim('tailorit')) and lower(rtrim(SERVER_ID)) =
    lower(rtrim('default')) and lower(rtrim(FILE_NAME)) = lower(rtrim('OperonRegistery.xml'));` → `Index Scan using
    config_repository_key_ci`.
12. **Jobs registered inside a transaction, with real Quartz (finding 26; would have caught the gap):** a real Quartz 1.8.6
    scheduler (`StdSchedulerFactory`, `RAMJobStore`, 3 threads, as the test `quartz.properties`) and the helper `_scheduleJob`
    of task 11, copied exactly into the class (it is private; compare the copy with the built file, ignoring white space and
    `private`). A work item set to `await_retry`; inside a transaction with `finishActivity`'s attributes (through the
    `TransactionProxyFactoryBean` set-up of case 9(a)) the retry update as `excuteASingleActivityAwaitingRetry` makes it
    (lock version +1, `in_progress`, retry count +1, audit `re_execute`), then the finish job registered; the job runs, in its
    own transaction with the same attributes, the finishing update as `finishActivity` makes it (lock version +1, `finished`,
    audit). 300 trials with the job registered as today (`whenTransactionEnds` false) and 300 with task 11 (true); the next
    trial starts when the job has reported. Expected: MySQL 0 and 0 failures; Postgres with task 11 **0**; Postgres registered
    as today: many `DaoLockVersionException` (seen: 223 of 300 at `READ COMMITTED`, 10 at task 10's annotations; a counter-check
    that the case still finds the gap). Then, both ways, on both databases: (a) the transaction throws after registering
    (20 trials): the job still runs and fails with `DaoLockVersionException`, the work item stays `await_retry`; (b) a job of the
    same name already exists: the transaction fails and the work item stays `await_retry`; (c) the engine transaction
    (`REQUIRES_NEW`) inside a host `TransactionTemplate` that sleeps 500 ms after it: with task 11 the job commits and starts
    before the host transaction ends; (d) the work done in a `REQUIRED` transaction joined to the host's: the job starts after
    the host transaction ends; (e) no transaction: the job runs at once; (f) a `JtaTransactionManager` over a stand-in
    `UserTransaction`, `REQUIRES_NEW`, sleeping 300 ms after registering: as today the job starts inside the transaction, with
    task 11 after it; (g) no database: a held job with a trigger 1.5 s ahead, released after 0.5 s, fires at about 1.5 s, and a
    second job of the same name is refused with `ObjectAlreadyExistsException`.
13. **Transaction behaviour against MySQL (Open question 2; expected values per option, recorded once the user has
    answered):** the same `TransactionProxyFactoryBean` set-up, on both databases. (a) the case 9(a) proxies with a
    `JtaTransactionManager` over a stand-in `UserTransaction`: every one of the 14 methods runs (A, C1, C2), or each fails with
    `InvalidIsolationLevelException` (B, finding 25); (b) host SQL: a table `host_counter (id int primary key, n int not null)`
    (MySQL `engine=InnoDB`), 300 pairs of engine transactions started together, each `update host_counter set n = n + 1 where
    id = 1`: MySQL 0 of 600 failed, counter 600; A and C2 the same; B and C1 300 of 600 `CannotSerializeTransactionException`
    (finding 27); (c) 300 pairs of sibling subcases whose last work item is finished in two engine transactions started together
    (finish the work item, re-read and close the subcase, count the parent's open subcases): MySQL "neither saw the last
    sibling" 300 of 300; B and C1 the same; A and C2 271 of 300 one sibling saw it and 29 neither (seen; the split varies with
    timing); (d) the forced orders of finding 28 (suspend against the last activity finishing, both orders) and of finding 29
    (the second sibling commits between the first one's first write and first read), with the results given there; (e) for C2,
    case 9(b) with `SET TRANSACTION ISOLATION LEVEL REPEATABLE READ` first: the new item is not listed, as on MySQL; and the
    statement after a query in the same transaction is refused (`must be called before any query`).

The class and its output stay in the scratchpad; record the result in `## Status`. After the read-only checks below, remove the
MySQL container and run `scripts/operon-db.sh reset`.

After the test run, read-only checks on the local test database (counts depend on the run, so only shapes are asserted):

```bash
scripts/operon-db.sh psql \
  -c "select last_value > 1 as ids_used from operon_case_sequence;" \
  -c "select count(*) > 0 as cases from operon_case;" \
  -c "select start_at_startup, count(*) from operon_task group by 1;" \
  -c "select success_ind, count(*) from operon_event_audit group by 1;"
```
Expected: `ids_used = t`, `cases = t`; `start_at_startup` and `success_ind` show only `t`/`f` values.

```bash
scripts/operon-db.sh psql -c "select case_id, updated_date from operon_case order by case_id desc limit 1;"
```
Expected: the `updated_date` equals the `java.util.Date` the statement check passed to `updateCaseStatus` with the fraction of a
second dropped (MySQL behaviour), not the database time of the update. (Run this before the final `reset`.)

```bash
grep -rniE "mysql|gjt\.mm|ENGINE=|MYISAM|LAST_INSERT_ID|MySQLMaxValue" --exclude-dir=.git --exclude-dir=todos --exclude-dir=documents \
  --exclude-dir=target --exclude='.classpath*' .
```
Expected: no output (the design documents under `operon/documents/` and the Eclipse `.classpath`/`.classpath.bak` files, which
still list the MySQL driver jar, are excluded on purpose and not edited: Plan 1 leaves Eclipse files out of scope).

## Risks & rollback

- `WorkflowEngineTest` cannot get past loading the sample net on any database today (Plan 1, *Test results today*), so the
  engine's own use of the SQL is only covered by the statement check above, not end to end. Anything else found that Postgres
  needs is added here first (dated note), per the plan-first rule; anything that would change what MySQL does is not.
- Observed, left as is: `findTokenPlaceRefByCaseId` names a non-existent column (finding 4).
- The comparison database is MySQL 5.5, not the 5.0/5.1 the committed script was written for (finding 18). The rules this plan
  reproduces (`TIMESTAMP` NULL → now, `ON UPDATE`, no fractions, `NOW()` = statement start, InnoDB's id order, Connector/J's
  truncation exception) are the same in those versions; if a MySQL 5.0/5.1 result ever shows otherwise, it is recorded here first.
- Known differences kept (findings 18 and 21), each only in a corner the engine does not reach in a normal set-up:
  - non-Latin-1 text kept instead of `?`; JVM and database in different time zones (finding 18);
  - accented letters: MySQL found `config_repository` and scheduler names that differ only by an accent (`Pryfung.xml` finds
    `Prüfung.xml`, `ü` = `y`) or by `[`/`Å`, `\`/`Ä`/`Æ`, `]`/`Ö`; Postgres treats them as different names. Letter case,
    accented capitals included (`PRÜFUNG.XML`), and trailing spaces behave as on MySQL. Postgres `lower()` also pairs a few
    capitals MySQL's Latin-1 table keeps apart (`Š`/`š`, `Ž`/`ž`, `Œ`/`œ`, `Ÿ`/`ÿ`). Cron texts are never affected (Quartz accepts
    only ASCII; finding 21);
  - when a transaction's snapshot starts (options B and C1 only): MySQL takes it at the first plain read, Postgres
    `REPEATABLE READ` at the transaction's first statement of any kind. **Corrected 2026-11-27 (finding 29):** this said "the
    moment between that statement and the first read"; in the engine it spans the host's actions, the work item update and the
    audit of `finishActivity`, and whole retry and timeout steps, and it changes outcomes (two sibling subcases: MySQL lets the
    parent go on, Postgres `REPEATABLE READ` does not).
  The first re-review also listed here `READ COMMITTED` reads and the exact `CRON_EXP` match; both were wrong to keep and are
  reproduced since task 10 (findings 19, 22).
- The row order MySQL gave (finding 24) is the order of the plan its optimizer chose for Operon's tables: reading `operon_case`
  first. It chose it at every size tried (3 to 20,900 cases, 35 to 30,500 work items), and Operon gives every case at least one
  work item, but MySQL 5.0/5.1 were not available to confirm; if one ever shows another order, it is recorded here first.
- **Corrected 2026-11-27 (finding 27):** this bullet said `REPEATABLE READ` adds no failure MySQL did not have. Wrong: for the
  engine's own three lock-versioned updates `40001` is MySQL's 0-rows case (finding 23), and an insert under a changed parent row
  succeeds (seen), but host SQL inside an engine transaction that updates a row another transaction is updating gets `40001`
  where MySQL waited and succeeded (300 of 600 in the collision test). Whether this stays depends on Open question 2 (options B
  and C1).
- With `REPEATABLE READ` set by the annotations (task 10, option B), every engine and audit call fails under Spring's
  `JtaTransactionManager` unless the host sets `allowCustomIsolationLevels` (finding 25).
- Suspending a case while its last activity finishes ends differently when the two collide (finding 28), on every option:
  MySQL closes the case (or, in the other order, the suspend loses a deadlock); Postgres keeps it suspended and the finishing
  step is rolled back with `DaoLockVersionException`. Only when the two run at the same instant.
- `operon_date_rules()` reads and rebuilds each row through `jsonb` on every insert and update of the 9 tables. The engine writes
  a handful of rows per step, so the cost does not matter; a bulk load would feel it.
- Postgres 19 is six days old (GA 2026-11-19). If the image or pgjdbc 42.7.15 shows a problem specific to 19, pin `postgres:18` in
  `compose.yaml` and record it.
- Rollback: revert the commit; the database is a throwaway Docker volume (`scripts/operon-db.sh reset`). No real data exists in
  any MySQL or Postgres database for this repo, so there is nothing to migrate or lose.

## Open questions

1. **End-to-end database tests.** Same cause as [Plan 1](done/261125-2110-rebuild-hoodox-commons-module.md)'s Open question 1: the 5
   `WorkflowEngineTest` tests stop while loading the sample net, on MySQL and Postgres alike, so this plan can prove the SQL only
   statement by statement. **Answered 2026-11-26** (Plan 1, Open question 1): on MySQL 5.5 with the original toolchain the 5
   tests read the net from `config_repository` and stop at the same cast, so the Verification above is today's MySQL result.
2. **Which transaction behaviour should the branch use?** (**answered 2026-11-27 by the user: to do the plain migration — option A**: no extra transaction code, no
   start-up snapshot, and the differences listed for A below are accepted; the C2 recommendation is not taken)

   *What it is about, in plain words.* Operon often does two things at the same moment (its scheduler runs up to three jobs at
   once). The database then decides what each job sees of the other's unfinished or just-finished work. MySQL had one rule;
   Postgres can be set up in two ways, and neither is identical to MySQL in every case. Think of two people working from one
   shared shopping list.

   - **A. Always look at the latest list** (Postgres's normal setting). Each step sees what others have just saved. Nothing
     that worked on MySQL starts failing. Differences: when two subcases finish in the same instant, one of them now notices
     the other is done and the parent case moves on (on MySQL neither noticed and the parent case stayed stuck: 300 of 300 in
     the test; with A, 271 of 300 move on); and on a restart after a crash, the start-up check can also pick up work that the
     restarted activities have just created, which MySQL would not have seen (shown, how often not measured).
   - **B. Take a photo of the list at the start and work from it** (what the branch does now, task 10). This copies MySQL's
     decisions most closely. But: (1) a company that runs Operon in a J2EE server with its standard transaction manager gets an
     error on every Operon call until it changes a setting; (2) when the custom code of two activities updates the same record
     at the same moment, one of them now fails and is retried later, where MySQL made it wait and then succeed. Example: two
     orders each add 1 to the same stock counter; on MySQL both succeed, with B the second fails (300 of 300 such pairs in the
     test). Also, the photo is taken a little earlier than on MySQL, so in some collisions the parent case stays stuck where
     MySQL moved on.
   - **C1. B, with the photo rule set in the database instead of in the code.** Fixes (1); keeps (2), and widens it to the
     application's own other work on that database; the database owner has to set it.
   - **C2. Latest list, except one photo for the start-up check** (A plus one statement). Like A, but the start-up check uses a
     single photo, as on MySQL. Nothing that worked on MySQL starts failing, and the start-up behaves as on MySQL; what is left
     differs only when two jobs work on the same case in the same instant (the subcase example of A, and suspending a case
     while its last activity finishes, which differs on every option).

   | Option | Differs from MySQL in normal use (one engine) | Differs only when two jobs hit the same case or row at once |
   |---|---|---|
   | A | restart after a crash: start-up may also start work just created by the restarted activities (finding 22) | sibling subcases (271 of 300 move on, MySQL 0); a re-read sees the other job's change and goes on instead of failing; suspend against the last activity (finding 28) |
   | B | J2EE (JTA) hosts: every call fails (finding 25) | host code updating the same row: one fails (300 of 300, MySQL 0; finding 27); photo taken earlier (finding 29); finding 28 |
   | C1 | none found | as B, and the host's own transactions on that database too; finding 28 |
   | C2 | none found | as A, without the start-up item |

   Every option also gets task 11 (the retry job started too early), which removes the one difference that happened in normal
   use whatever the setting.

   *Recommendation: C2.* It is the only option where nothing that works on MySQL starts failing and the one everyday case
   (start-up) behaves as on MySQL; its remaining differences need two jobs on one case in the same instant, and B and C1 also
   differ there. Cost: one SQL statement, one DAO method and a guarded call in `_initialise`, plus removing task 10's 15
   isolation attributes and its `40001` rule. Not tested with a real XA transaction manager (only Spring's JTA manager with a
   stand-in).

   **Decision needed:** A, B, C1 or C2?
3. **Accented letters in configuration file names** (**answered 2026-11-27 by the user: to leave it as it is**, option (a)). MySQL could treat an accented
   letter and a plain one as the same when matching `config_repository` names (asking for `Pryfung.xml` found the stored
   `Prüfung.xml`); Postgres does not. The plan as built leaves this difference. (a) leave it (recommended: it matters only for
   names that differ by nothing but accents); (b) copy MySQL's matching, which needs its letter table in SQL that must also run
   on H2 and MySQL. Does not affect the other work; nothing to build. The same difference applies to timer scheduler names (finding 21).

## Dependencies

### Blocks this plan (must be done first)
- [Rebuild hoodox-commons and make a clean checkout build green](done/261125-2110-rebuild-hoodox-commons-module.md) — DONE (2026-11-27);
  **not blocking** (it made the code compile and created the `db-tests` profile)
- [A PostgreSQL database in Docker](done/261125-2111-docker-postgres-database-for-dev-and-test.md) — DONE (2026-11-27);
  **not blocking** (the verification runs against it; this plan edits its `compose.yaml`)

### Blocked by this plan (cannot start until this is done)
- [Upgrade Java, libraries and Maven to latest](done/261125-2113-upgrade-java-libraries-and-maven-to-latest.md) — APPROVED / RE-REVIEW
  DONE (2026-11-27, re-reviewed again after this plan's findings 19-24); **blocked** (its MyBatis step converts the
  Postgres-ready SQL map, which must keep this plan's `order by` lines, clock comparisons, `= true`, `SET` and `lower(rtrim(...))`
  changes; its Spring and MyBatis steps must keep the isolation attributes and the `40001` → 0 rows rule; its database
  characterization test pins findings 13-16 and 19-24; its Quartz step must keep what `getCronExpression()` passes; once
  Open question 2 is answered it also needs: task 11's held job (Quartz 2 replaces `rescheduleJob(String, String, Trigger)` and
  `setJobName` with `TriggerKey`/`TriggerBuilder.forJob`; newer Spring deprecates `TransactionSynchronizationAdapter` for the
  `TransactionSynchronization` interface), and whichever isolation set-up the user picks (B: the 15 attributes and the `40001`
  rule; C1: the database setting and the `40001` rule; C2: the `SET TRANSACTION` statement in the MyBatis mapper and its
  guard; A: nothing))

## Status

- 2026-11-25 (operon): PLANNED — written by the owning team after reading both schema scripts, both drop scripts,
  `sample-test-data.sql`, `Case.xml`, `CaseSqlMapDao.java`, the value objects and the test Spring/JDBC files; the ERD is the
  owning team's own (self-approved; checked with `h:mermaid-check`). No database was available, so no row is real. Awaiting the
  user's approval.
- 2026-11-26 (operon): PLANNED — joined the loop [Modernise Operon](261126-0754-modernise-operon-loop.md), created at the user's request.
- 2026-11-26 (operon): PLANNED / NEEDS RE-REVIEW — owning-team re-review under the user's rule "keep every feature behaving as
  today". Removed: the `Case.xml:230` column-name fix (fails the same on MySQL; not a Postgres need), the
  `systemPropertiesModeName` override, and `EXECUTE FUNCTION`. Corrected: the trigger finding (the existing trigger does not drop
  updates; it overwrites the code's own `UPDATED_DATE`, which MySQL keeps) and its rewrite now follows MySQL's rule; the seed
  keeps exactly the text MySQL stores. Kept, each with how it matches MySQL: unqualified `SET`, `boolean` columns with `= true`,
  sequences, `integer` counters, MySQL's indexes, seed, driver. Verified by running on Postgres 18 (throwaway container) and by
  reading Connector/J 5.1.5's `setBoolean` bytecode. Verification now expects the MySQL baseline plus a statement-level check;
  Open question 1 added. Stays `NEEDS RE-REVIEW` until Plan 1's Open question 1 is answered.
- 2026-11-26 (operon): PLANNED / RE-REVIEW DONE — independent owning-team re-review. Plan 1's Open question 1 is answered by
  evidence, so this plan's Open question 1 and Verification stand as written (the 5 database tests stop at the same cast on
  MySQL 5.5 today). Checked on a throwaway MySQL 5.5.62 with Connector/J 5.1.5: `setBoolean` stores `'1'`/`'0'` in a
  `varchar(1)` and `= 1` matches only `'1'` (finding 2-3 confirmed); the seed's `OperonRegistery.xml` row is 311 characters
  (the example said 317; corrected, labelled real). Checked on `postgres:19`: the new `update_timestamp()` keeps an explicit
  `updated_date`, sets it otherwise, `EXECUTE PROCEDURE` is accepted; `create sequence` + `nextval` start at 1. Fixed two
  things that would have stopped Verification: the MySQL `grep` also hit the Eclipse `.classpath` files and README.txt's
  "Configuring Mysql" section (step 7 now replaces that section; the grep excludes `.classpath*` and `target`).
- 2026-11-26 (operon): APPROVED — approved by the user ("approve the plans"). Still in `backlog/`, so nothing may be built until the loop is picked into `todos/`.
- 2026-11-26 (operon): APPROVED — picked from `backlog/` into `todos/` with the Modernise Operon loop, on the user's go-ahead. Not started: the user is clearing the session first; the new session dispatches.
- 2026-11-27 (operon): dependency on 261125-2110 updated — it is DONE and archived to `todos/done/` (PR #1); links fixed.
- 2026-11-27 (operon): dependency on 261125-2111 updated — it is DONE and archived to `todos/done/`; links fixed. Its audit noted: if a first database start fails, a later `up` reports healthy on a partly loaded database, so run `reset` after any failed first start.
- 2026-11-27 (operon): IN PROGRESS — dispatched to a builder subagent (sonnet, high) on branch `modernise-operon-3-mysql-to-postgres`.
- 2026-11-27 (operon): IN PROGRESS — Implementation tasks 1-7 built as written and committed locally as `870b109`; not pushed.
  README wording: the two links to this plan are gone (their file name matches the MySQL `grep`), and the "passes once Plan 3
  is done" text now says the 5 database tests still stop while loading the sample net.
- 2026-11-27 (operon): IN PROGRESS — every Verification item passes with `postgres:19` (19.0). `reset` runs `10-operon-schema.sql`
  and `20-sample-test-data.sql` with no `ERROR`; 4 sequences, the 8 `*_idx` indexes plus 7 primary keys; the 4 seed `md5` values
  equal the converter's and also those a throwaway MySQL 5.5.62 stores from the old seed (`5ee6c7b1...`, `5a980cb9...`,
  `3a4c6434...`, `9917cc8c...`; 19234, 308, 16495, 311 characters). `mvn -B clean install`: `BUILD SUCCESS`, `hoodox-commons`
  28/0, `operon` `Tests run: 9, Failures: 2` (baseline). `-Pdb-tests -pl operon verify`: `Tests run: 14, Failures: 7`
  (the 2 baseline plus 5 `WorkflowEngineTest`, all `ClassCastException` at `WopedJAXBHelper.java:324`), no SQL or connection
  error; each run adds 10 index scans on `config_repository` (registry and net for each of the 5), so both are read from
  Postgres. Statement check (throwaway TestNG class in a scratch folder): 5 tests, 0 failures on Postgres; each finder returns
  only the `TRUE` row (the `:426` sub-select shown by the scheduled `TRUE` row being left out), stale lock versions raise
  `DaoLockVersionException`, ids match the sequences' `last_value`, flags stored `t`/`f`. The same class run on MySQL 5.5.62
  with the pre-change Spring, JDBC and SQL map files and Connector/J 5.1.5 gives the same ids and results (flags `1`/`0`).
  Read-only checks: `ids_used = t`, `cases = t`, only `t`/`f`; newest case `updated_date` `2001-02-03 04:05:06+00`, the date
  passed in. The MySQL `grep` prints nothing. Extra check: the drop script, then the schema script, run cleanly. The MySQL
  container is removed; the database is left running on 15432, freshly reset.
- 2026-11-27 (operon): IN PROGRESS — **gap in this plan, not fixed** (needs a change the plan does not name; for re-review).
  Two inserts bind a null date. MySQL stores the current time when a `timestamp NOT NULL` column is given NULL; Postgres
  refuses it, and a column default does not apply to an explicit NULL.
  (a) `insertTokenEnbaledTask` (`Case.xml:221-224`): `CaseSqlMapDao.addTokenEnabledTask` never puts `createdDate` in the map;
  the engine calls it for every task it enables (`WorkflowCoreEngineImpl.java:862`). Postgres: `null value in column
  "created_date" of relation "operon_token_enabled_task" violates not-null constraint`.
  (b) `insertTimeTriggerScheduler` (`Case.xml:150-153`): `_createTimeTriggerSchedulers`
  (`WorkflowCoreEngineImpl.java:915-930`), used for implicit timer transitions (`:904`), sets neither `createdDate` nor
  `updatedDate`. Postgres: the same error on `updated_date` of `operon_time_trigger_scheduler`.
  Shown through the DAO, filled as the engine fills it: both fail on this branch, both succeed on MySQL 5.5.62 with the
  pre-change files (dates filled in). The same probe over the other statements the DAO reaches found no other difference in
  success or failure (the two token-to-task finders return 0 rows instead of 1 only because (a) saved no row;
  `findTokenPlaceRefByCaseId` fails on both, finding 4). Verification does not catch (a) or (b): the statement check does not
  call `addTokenEnabledTask` and its scheduler rows carry dates, and the engine tests stop earlier. Until this is fixed the
  intended outcome ("every SQL statement the code runs works") is not met.
- 2026-11-27 (operon): IN PROGRESS / NEEDS RE-REVIEW — built (`870b109`, local); every Verification item passes, but the build found a gap in the plan: `insertTokenEnbaledTask` and `insertTimeTriggerScheduler` send NULL for a NOT NULL date. MySQL 5.5 stores the current time; Postgres rejects the row, so the engine would fail when it enables a task. Verification misses it because its statement check never makes those calls the way the engine does. Re-review before any further code change.
- 2026-11-27 (operon): IN PROGRESS / RE-REVIEW DONE — owning-team re-review of the gap, widened to every insert, update, delete
  and select the engine can reach, filled as the engine fills it (there is no delete). Proof: one throwaway Java class calling
  the real `caseDao` (Verification's statement check, cases 1-7), run on a throwaway MySQL 5.5.62 with the pre-change schema
  (`type=` as `ENGINE=`, which 5.5 needs), SQL map, Spring and JDBC files and Connector/J 5.1.5 (empty `sql_mode`, and again with
  `STRICT_TRANS_TABLES`), and on a throwaway Postgres 19.0 with `870b109`, then with this re-review's schema and SQL map from
  scratch copies; also the design document (sections 5.2 and 6.5, 7.1). The builder's two claims are confirmed (MySQL stores the
  statement's time, Postgres refuses the row). Found three more differences and reproduce all four (findings 13-16): NULL dates,
  whole seconds and the `ON UPDATE` rule in one trigger `mysql_date_rules()` replacing `update_timestamp()` (schema only); the
  database clock as MySQL's `NOW()` (statement start, whole seconds) in the 7 SQL comparisons; `order by` id in the 13
  multi-row selects (with 300 cases whose first work item had been suspended and resumed, MySQL listed the lowest id first in 300,
  `870b109` Postgres in 1, so a different competing work item would win). No Java change. With the fix, cases 1-7 print the same
  on both, apart from the two kept differences. Checked with no difference (finding 18): over-long and NULL text (Connector/J's
  `jdbcCompliantTruncation` makes MySQL fail like Postgres in either `sql_mode`), empty strings, booleans, NULL ids, zero-row
  updates and lock versions, a missing map key, read-only transactions (both drivers refuse writes; `_initialise` only reads),
  failed statements (no caller carries on inside a transaction). Kept, with reasons: `READ COMMITTED` (Postgres `REPEATABLE READ`
  turns a stale lock version into error `40001` instead of 0 rows), exact `CRON_EXP` match, non-Latin-1 text, time zones, id and
  2038 ranges. Unknowable today: the server's `sql_mode` (shown not to matter), time zone and whether InnoDB was enabled. Added:
  findings 13-18, the re-review's code changes with before/after, task 8, Verification (trigger and date-rule checks; the
  statement check now fills every call as the engine does and runs on both databases), Risks, a real `operon_token_enabled_task`
  block in *Tables involved*; fixed the stale tag for Plan 4. Plan 4 updated to carry this (see its Status). Nothing in the repo
  but the two plan files changed; throwaway containers removed; the local database left freshly reset. Approval stands: the
  change only delivers the outcome the plan already promised (same rows as MySQL); next is task 8.
- 2026-11-27 (operon): IN PROGRESS / RE-REVIEW DONE — builder: task 8 applied as written and committed locally as `b4ef942`
  on top of `870b109`; not pushed. Only the schema, the drop script and `Case.xml` changed (0 old clock calls, 7
  `statement_timestamp`, 13 `order by`, `operon_token_place_PLACE_REF` at `:234`).
  **All of Verification was run again; every item passes except the final `grep`, which cannot pass with task 8 as written:**
  it prints 34 lines, all in the Postgres schema (24) and drop script (10): the function and trigger name `mysql_date_rules`,
  and 4 comment lines of the schema block that say "MySQL" (`operon-postgres-schema.sql:142-144, 147`). Both come from task
  8's own code blocks. No connector, driver, URL, incrementer or MySQL-only SQL is left. Not worked around (no rename, no
  change to the check); for the owning team to decide.
  Other items: `reset` runs both init scripts with no `ERROR`; 4 sequences, 8 `*_idx` indexes plus the primary keys, the 4
  seed `md5` values as on MySQL; 9 `mysql_date_rules` triggers, one per table, and `1` function; the date-rule script prints
  the 5 expected lines; `mvn -B clean install` `BUILD SUCCESS` (`hoodox-commons` 28/0, `operon` 9 run, the 2 baseline
  failures); `-Pdb-tests -pl operon verify` 14 run, 7 failed (baseline plus the 5 `WorkflowEngineTest` at
  `WopedJAXBHelper.java:324`), no SQL or connection error, 10 more reads of `config_repository`.
  Statement check (new class in a scratch folder, cases 1-7, the engine's own `AuditImpl._auditEvent` for audits): 81 checks,
  0 mismatches on Postgres 19.0 and on MySQL 5.5.62 (empty `sql_mode`; pre-change files, Connector/J 5.1.5, published on
  `127.0.0.1`). The 129 `STEP`/`CHECK` lines are identical apart from the database's own message text on 5 expected-failure
  lines; the two kept differences (non-Latin-1 text, `CRON_EXP` case and trailing space) and the isolation record are as
  described. Counter-check: with the new schema and the `870b109` SQL map the same class reports 5 mismatches (287 of 300
  cases out of order in `findOverdueTimedWorkItemsForStartup`, subcases `[305, 306, 304]`, both same-second work items listed
  overdue). One step added at the end so the read-only check has a known value: the newest case is updated with
  `updatedDate` 2001-02-03 04:05:06.789 instead of `new Date()`; it reads back `04:05:06+00`. Read-only checks:
  `ids_used = t`, `cases = t`, only `t`/`f`. Correction: the pre-change MySQL schema has four `type=MYISAM` lines, not three
  (all four written as `ENGINE=MYISAM`). Extra: the drop script leaves no table, sequence or function, and the schema script
  then runs again. The MySQL container is removed (data in memory, so no volume); the database is left running on 15432,
  freshly reset.
- 2026-11-27 (operon): IN PROGRESS / RE-REVIEW DONE — owning-team follow-up. Task 8 (built, `b4ef942`) conflicted with the
  plan's own final check: the MySQL `grep` printed 34 lines, all from task 8 (the name `mysql_date_rules` in 20 schema lines and
  10 drop-script lines, and 4 comment lines in `operon-postgres-schema.sql:142-148` naming MySQL); the intended outcome says
  nothing in the repo refers to MySQL. Resolved by renaming, not by widening the `grep`: new task 9 renames the function and
  triggers to `operon_date_rules` and rewrites the comment to say the same rules and why (the code was written against a
  database that stores dates this way) without naming the old database; behaviour is unchanged. Updated every use of the name in
  this plan's body (*Tables involved*, findings 8 and 13-16, the code-change snippets, tasks 8-9, Verification and its expected
  output, Risks), the trigger-check query (it now also shows the task 8 name is gone), and the one body reference in Plan 4
  (step 9); earlier Status notes keep the name they were written with. Checked: no other file outside `todos/` matches the
  `grep`; task 9 applied to scratch copies of the two scripts gives `0` MySQL matches, 20 and 10 `operon_date_rules` lines, and on
  a throwaway Postgres 19 the schema, drop and schema again run cleanly, 9 triggers exist, and an insert at `.789` with a NULL
  `created_date` stores whole seconds and the current time (container and volume removed). No source edited.
- 2026-11-27 (operon): IN PROGRESS / RE-REVIEW DONE — builder: task 9 applied as written and committed locally as `b4ff368`
  on top of `b4ef942`; not pushed. Only the schema and drop scripts changed: against `b4ef942` with the name substituted, the
  only difference is the schema's comment block; 0 `mysql_date_rules`, 20 and 10 `operon_date_rules` lines. **The final `grep`
  now prints nothing, so every Verification item passes** (the statement check's MySQL run was not repeated: it uses the
  pre-change files). `reset` runs both init scripts with no `ERROR`; 4 sequences, 8 `*_idx` indexes plus 7 primary keys, the
  4 seed `md5` values as before; 9 `operon_date_rules` triggers, one per table, function count `1`; the date-rule script
  prints the 5 expected lines; the drop script leaves no relation, function or trigger and the schema script then runs again
  (9 triggers); `mvn -B clean install` `BUILD SUCCESS` (`hoodox-commons` 28/0, `operon` 9 run, the 2 baseline failures);
  `-Pdb-tests -pl operon verify` 14 run, 7 failed (baseline plus 5 `WorkflowEngineTest` at `WopedJAXBHelper.java:324`), no SQL
  or connection error, 10 more reads of `config_repository`; statement check on Postgres: 81 checks, 0 mismatches, its 129
  `STEP`/`CHECK` lines identical to the `b4ef942` run and, apart from the database's own message text, to the MySQL run;
  read-only checks `ids_used = t`, `cases = t`, only `t`/`f`, newest `updated_date` `2001-02-03 04:05:06+00`. The database is
  left running on 15432, freshly reset.
- 2026-11-27 (operon): IN PROGRESS / NEEDS RE-REVIEW — independent audit of `870b109..b4ff368`: every Verification item
  passes, but behaviour still differs from MySQL in four places, and the plan's reasoning for them is wrong or missing:
  (1) high: the two cron-expression lookups match case exactly, while Quartz upper-cases the value passed in, so timers
  written with lower-case letters never fire (reproduced); (2) the startup queries in `_initialise` see rows committed while
  startup runs, which MySQL's `REPEATABLE READ` hid (reproduced at DAO level); (3) `findTasksBy_StatusAndRootCaseId` returns
  root and subcase work items in a different order; (4) the `config_repository` lookup in `ConfigurationHelper` is now
  case- and trailing-space-exact. The user's rule requires today's behaviour. Re-review before any further code change.
- 2026-11-27 (operon): IN PROGRESS / RE-REVIEW DONE — owning-team re-review after the audit. Each audit claim was checked
  through the real DAO, filled as the engine fills it, on a throwaway MySQL 5.5.62 (pre-change schema with its four
  `type=MYISAM` lines as `ENGINE=`, old seed, pre-change SQL map and Spring files, Connector/J 5.1.5; server `REPEATABLE-READ`,
  `latin1_swedish_ci`, empty `sql_mode`) and on Postgres 19.0 (`b4ff368`, then a scratch copy with the fix). All four confirmed:
  (1) the cron lookups get Quartz's upper-cased text and find nothing on Postgres (MySQL 1 row, Postgres 0, for cases and work
  items); (2) `_initialise`'s second startup read lists a work item committed after its first one on Postgres only; (3) MySQL
  lists root and subcase work items case by case; (4) `ConfigurationHelper` finds `TailorIT`/`DEFAULT`/`probe.XML` and trailing
  spaces on MySQL only. The re-review's own sweep found more of the same kinds, all reproduced: (3) holds for **eight** selects,
  not one, at 3 to 20,900 cases (finding 24, correcting finding 16's reasoning); the startup `union` merges cron spellings on
  MySQL (finding 20); the scheduler-name and `config_repository` keys refuse case and trailing-space duplicates on MySQL
  (finding 21); engine methods that read and then update (e.g. `fireTokensAtWorkItems` over several work items), not only `_initialise`,
  read more than once while others commit, and a stale update ends
  in `DaoLockVersionException` on MySQL but succeeds on Postgres at its default (finding 22); Postgres `REPEATABLE READ` turns that
  case into `40001` instead (finding 23). Fix (task 10): `lower(rtrim(...))` on both sides of the cron and `config_repository`
  comparisons, `distinct on` for the startup list, three unique `*_key_ci` indexes, `order by assoc_case.CASE_ID,
  operon_task.TASK_ID` in the eight selects, `isolation = Isolation.REPEATABLE_READ` on the 15 `@Transactional` annotations
  (proven to take effect through the engine's own `TransactionProxyFactoryBean` set-up with Spring 2.5.6, commons-dbcp and
  pgjdbc: `4` / `repeatable read` inside, `2` / `read committed` after), and `40001` counted as 0 rows in the three
  lock-versioned updates. With the fix every case prints what MySQL prints, apart from the accent rule, decided not reproduced
  and recorded (finding 21, *Risks*). Also on the scratch copy: `mvn -B -o verify` `BUILD SUCCESS` (`hoodox-commons` 30/0 with
  the 2 new H2 tests, which give 1 failure against the old helper; `operon` 9 run, the 2 baseline failures); `-Pdb-tests verify`
  14 run, 7 failed (baseline, the 5 at `WopedJAXBHelper.java:324`, no SQL error) on the fixed schema; the seed loads under the
  new indexes; the lookup uses `config_repository_key_ci`. Swept with no further difference: values changed between storing
  and querying (only the cron text), every other place SQL runs (incrementers, Quartz `RAMJobStore`, the H2 test), no `LIKE`,
  `GROUP BY` or text `order by`, and an insert under a parent row changed since the snapshot (succeeds under `REPEATABLE READ`).
  Corrected: finding 16's reasoning, finding 18's isolation and letter-case bullets, *Risks*, the Verification count of
  `type=MYISAM` lines (four, not three). Added: findings 19-24, the code changes with before/after, task 10, Verification cases
  3 (subcases), 8-11 and the H2 tests, Scope and folders. Plan 4 updated and re-reviewed for this (see its Status). Nothing in the
  repo changed except the two plan files; the throwaway MySQL container is removed (data in memory, no volume); the local
  database is left freshly reset. Approval stands: the change only delivers the outcome the plan already promised (the same rows,
  order and results as MySQL); next is task 10.
- 2026-11-27 (operon): IN PROGRESS / RE-REVIEW DONE — builder: task 10 applied as written and committed locally as `cdf39a2`
  on top of `b4ff368`; not pushed. 7 files: `Case.xml`, the schema, `CaseSqlMapDao.java`, `WorkflowCoreEngine.java`,
  `Audit.java`, `ConfigurationHelper.java` and its test. Counts as given (`Case.xml` 4, 14, 8, 1, `:237`; annotations 12 and 3).
  **All of Verification was run again and every item passes.** `reset` runs both init scripts with no `ERROR`; 4 sequences,
  8 `*_idx`, 3 `*_key_ci` and 7 primary key indexes, the 4 seed `md5` values; 9 triggers, function count `1`; the 5 date-rule
  lines; `mvn -B clean install` `BUILD SUCCESS` (`hoodox-commons` 30/0; `operon` 9 run, the 2 baseline failures); with the
  `b4ff368` helper (scratch copy) 30 run, 1 failure, `useDatabaseIgnoresLetterCaseAndTrailingSpaces`;
  `-Pdb-tests -pl operon verify` 14 run, 7 failed (baseline plus 5 `WorkflowEngineTest` at `WopedJAXBHelper.java:324`), no SQL
  or connection error, 10 more reads of `config_repository`; read-only checks `ids_used = t`, `cases = t`, only `t`/`f`; newest
  `updated_date` `2001-02-03 04:05:06+00`; the final `grep` prints nothing. Extra: drop then schema again runs cleanly.
  Statement check, cases 1-11 (classes in a scratch folder), on Postgres 19.0 and on MySQL 5.5.62 (pre-change schema with its
  four `type=MYISAM` lines, old seed, old SQL map, Spring and JDBC files, Connector/J 5.1.5, the Java and `hoodox-commons` jar
  as `b4ff368` builds them): 149 and 139 checks, 0 mismatches; Postgres has 10 more, the Postgres-only 9(a). The 206 compared
  `STEP`/`CHECK` lines of the seven runs are identical apart from each database's own message text on 8 expected-failure
  lines. Case 3 passes at all three sizes; case 9(a) shows `4` / `repeatable read` inside all five calls and `2` /
  `read committed` after; case 11 `Index Scan using config_repository_key_ci`; the only known differences printed are the
  non-Latin-1 text and `Pryfung.xml`. Counter-checks on `b4ff368` Postgres as the plan predicts: case 3 plain id order for the
  eight statements (nine finder calls) at every size; case 8 rows 1, 0, 0, 0 and 2 startup rows; case 9(a) `2` /
  `read committed`, 9(c) `CannotSerializeTransactionException`, and at the driver default 9(b) lists the item and 9(c) gives
  `2 then 1`, update succeeds; case 10 duplicates stored and the case or trailing-space lookups fail. Extra (9(c) only reaches
  `updateCaseStatus`): `updateCaseStatus`, `updateToken` and `updateTaskStatus`, each stale because another transaction
  committed, give `DaoLockVersionException` with the same message on both, and another update error (15 characters into the
  task status) is still `DataIntegrityViolationException` on both. How the check reads the plan: "starting `1, 3, 6, 8`" is
  `findWorkItemsFromRootCaseId` (the activities finder starts `21, 23, 26, 28`); in case 3 across subcases the `in_progress`
  and `await_retry` items are created with that status, so the first of each five is the only update; the closed filler cases
  are created 500 per transaction; the last step still passes the fixed date 2001-02-03 04:05:06.789. The MySQL container is
  removed (data in memory, no volume); the local database is left running on 15432, freshly reset.
- 2026-11-27 (operon): IN PROGRESS / NEEDS RE-REVIEW — independent audit of `870b109..cdf39a2`: the Verification items
  re-run pass, but behaviour still differs from MySQL. G1: with a JTA transaction manager every engine and audit call fails,
  because of the new isolation setting (from `cdf39a2`). G2: the retry job is scheduled before the retry commits; MySQL made it
  wait on the row lock, Postgres returns 0 rows at once (`DaoLockVersionException`); with real Quartz, 22 and 15 failures in
  500 on `cdf39a2`, 442 and 446 on `b4ff368`, 0 on MySQL (since `870b109`). G3: host SQL that runs inside engine
  transactions can now fail under REPEATABLE READ where it succeeded on MySQL; the plan's "adds no failure MySQL did not
  have" is wrong (from `cdf39a2`). G4 (race only): suspending a case while its last activity finishes ends differently.
  Also: the snapshot-timing difference listed as kept is understated, and `manuallyResumeCase` schedules jobs before commit.
  Which transaction behaviour to keep (G1, G3) is a user decision, not yet asked. Not pushed.
- 2026-11-27 (operon): IN PROGRESS / NEEDS RE-REVIEW — owning-team re-review after the audit of `cdf39a2`. Each audit claim was
  re-run on a throwaway MySQL 5.5.62 (pre-change schema, seed, SQL map, Spring and JDBC files, Connector/J 5.1.5) and on Postgres
  19.0 in three set-ups: `READ COMMITTED` (`b4ff368`'s annotations and DAO), `cdf39a2`, and `REPEATABLE READ` as the database
  default with `b4ff368`'s annotations and `cdf39a2`'s DAO; real Quartz 1.8.6 where jobs are involved. **Confirmed:** G1 (all 14
  engine and audit methods fail with `InvalidIsolationLevelException` under `JtaTransactionManager`; finding 25); G2 (300 trials:
  MySQL 0 failures, `READ COMMITTED` 223, `cdf39a2` 10, database default 257; finding 26, with the cause: Postgres matches the
  committed row and does not wait); I2 (`manuallyResumeCase` registers its timer jobs before commit; same cause); G3 (host updates
  of one row by two engine transactions at once: MySQL 0 of 600 failed, `cdf39a2` 300 of 600; finding 27, correcting *Risks*);
  G4 (both orders differ, on both isolation levels; finding 28); I1 (the gap spans whole steps and changes an outcome; finding 29,
  correcting *Risks*). **Added:** task 11 (held jobs released in `afterCompletion`), needed on every option: with it 0 failures in
  300 on all four set-ups, rollback and scheduling-error results as on MySQL, released correctly under `REQUIRES_NEW` in a host
  transaction, a joined `REQUIRED` transaction, no transaction, and `JtaTransactionManager`; its first draft failed (Quartz
  1.8.6's `rescheduleJob` needs the job name on the trigger), fixed and re-run. Built on a scratch copy of `cdf39a2`:
  `mvn -B -o verify` baseline (30/0, 9 run, 2 baseline failures). Also added: findings 25-29, the task 11 code changes,
  `## Sequence diagrams`, task 12 (waits for the user), Verification cases 12-13, *Risks* corrections, Open question 2 (which
  transaction behaviour: A, B, C1 or C2; recommendation C2, whose start-up snapshot was shown to work and to be refused after a
  query in a joined transaction, hence its guard), and what Plan 4 will need. Nothing in the repo but this plan changed; the
  throwaway MySQL container is removed (data in memory, no volume); the local database is left freshly reset. Stays `NEEDS
  RE-REVIEW` until the user answers Open question 2; task 11 may be built before that.
- 2026-11-27 (operon): Open question 3 answered by the user (to leave it as it is): MySQL's accent-insensitive matching of configuration file names and scheduler names is not reproduced. Open question 2 is still to be answered.
- 2026-11-27 (operon): IN PROGRESS / RE-REVIEW DONE — the user answered Open question 2: to do the plain migration, so **option A** (task 12, as the re-review had written it) with task 11, which is needed whatever the option.
  Accepted and not pursued: behaviour where transactions collide differs from MySQL in places (sibling subcases finishing
  together; a re-read sees another transaction's commit and goes on; suspend against the last activity, finding 28), and
  after a crash the start-up check may also pick up work the restarted activities have just created (finding 22). An
  independent review the user asked for (Fable, 2026-11-27) also agreed that task 11 is needed on every option. Verification
  carries the option A expectations. Next: build tasks 11 and 12.
- 2026-11-27 (operon): IN PROGRESS / RE-REVIEW DONE — parked mid-way, on the user's new order and instruction to make no code changes: the builder of tasks 11 and 12 A was stopped. Its edits are uncommitted and untested (staged: the task 12 A revert in three files; unstaged: task 11 in `WorkflowCoreEngineImpl.java`). This plan now goes last and will be re-planned after the library upgrade as *Postgres alongside MySQL*.
