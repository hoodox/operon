# Plan: Add PostgreSQL support alongside MySQL

**Status:** DONE
**Loop:** [Modernise Operon](../261126-0754-modernise-operon-loop.md)

## Context

Operon stores its workflow state (cases, work items, tokens, timers, audit rows and the workflow files themselves) in a
database. On `master` (`6c53e09`) it runs on **MySQL 9.7** (loop entry #0), through **MyBatis 3, Spring 7, HikariCP and
Quartz 2** (#4), and since #5 all **88 database tests pass** on MySQL (62 in the normal build, 88 with `-Pdb-tests`).

The user decided (2026-11-27, confirmed 2026-12) that **MySQL stays a supported database and PostgreSQL is added beside it**,
by changing only the data-mapping layer: per-database SQL statements chosen by MyBatis's `databaseId`, per-database Spring
wiring (driver, URL, id generators: Postgres sequences instead of MySQL's id tables), and a schema and seed script for each
database. The engine code is shared. **MySQL behaviour must not change at all.** The user also decided:

- differences that appear only when two transactions work on the same rows at once are not chased: Postgres keeps its default
  isolation (`READ COMMITTED`); no isolation or serialization code, no start-up snapshot;
- MySQL's accent-insensitive name matching (`ü` = `y`) is not copied;
- the rule: in normal use (one job at a time) Postgres behaves as MySQL; **every other difference is listed in one line**,
  here and in the README, not engineered away. Effort stays proportionate.

An earlier conversion exists, unmerged, on the local branch `modernise-operon-3-mysql-to-postgres` (written for the old
iBATIS/Quartz 1 code, as a *replacement* of MySQL). This plan reuses its Postgres schema, seed and SQL findings, each
re-checked on `master`; it drops what the user's decisions or the new code make unnecessary (isolation annotations, the
`40001` rule, `lower(rtrim())` lookups, `distinct on`, the `ConfigurationHelper` change, deleting MySQL files). Its fix for
jobs that start before their transaction commits is re-designed for Quartz 2 and Spring 7.

**Intended outcome:** `scripts/operon-db.sh reset` gives a Postgres 19 database with schema and sample data;
`./mvnw -B -Pdb-tests,postgres -pl operon verify` runs the same 88 tests against it, all passing; on MySQL the normal build
(62) and `-Pdb-tests` (88) give exactly today's results, and every SQL statement MySQL receives is unchanged.

**Data-touching:** yes (the Postgres schema and 13 statements). There is no `## Database changes per scenario`: no entry
point writes other rows than today, on either database; how Postgres stores the same rows is shown under *Tables involved*.

## Tables involved

The Postgres schema as this plan leaves it, read from the catalog (`information_schema.columns`, `pg_constraint`) of a
throwaway Postgres 19.0 loaded with the planned script (2026-12-13). Relationships are the 10 real foreign keys. The four ids
come from sequences (`operon_case_sequence`, `operon_task_sequence`, `operon_token_sequence`, `operon_event_audit_sequence`),
which have no columns and are not drawn. MySQL's tables are unchanged (their ERD is in
[#0](261127-2341-upgrade-mysql-to-a-supported-version.md) → *Tables involved*).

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
        varchar application_name PK "operon_ci"
        varchar server_id PK "operon_ci"
        varchar file_name PK "operon_ci"
        text content
        timestamptz updated_date
        timestamptz created_date
    }
    operon_case {
        bigint case_id PK "operon_case_sequence"
        bigint root_case_id FK
        bigint parent_case_id FK "NULL for a root case"
        varchar case_type_ref
        varchar root_case_type_ref
        varchar case_status
        timestamptz expiry_date
        integer lock_version
        timestamptz updated_date
        timestamptz created_date
    }
    operon_ttl_scheduler {
        bigint case_id PK, FK
        varchar scheduler_ref PK "operon_ci"
        varchar cron_exp "operon_ci"
        timestamptz updated_date
        timestamptz created_date
    }
    operon_task {
        bigint task_id PK "operon_task_sequence"
        bigint case_id FK
        varchar task_status
        timestamptz trigger_time
        varchar wfnet_transition_ref
        boolean start_at_startup "was varchar(1)"
        timestamptz in_progress_timeout_date
        integer retry_count "was smallint"
        integer priority_weighting "was smallint"
        timestamptz expected_completion_date
        timestamptz actual_completion_date
        integer lock_version
        timestamptz updated_date
        timestamptz created_date
    }
    operon_token {
        bigint token_id PK "operon_token_sequence"
        varchar token_status
        bigint lock_by_task_id "no foreign key"
        integer lock_version
        timestamptz updated_date
        timestamptz created_date
    }
    operon_token_place_ref {
        bigint token_id "no key"
        bigint case_id FK
        varchar place_ref
        varchar place_ref_type
        timestamptz updated_date
        timestamptz created_date
    }
    operon_token_enabled_task {
        bigint token_id FK
        bigint task_id FK
        timestamptz created_date "the insert sends NULL"
    }
    operon_event_audit {
        bigint event_audit_id PK "operon_event_audit_sequence"
        bigint case_id FK
        bigint task_id FK "NULL for a case event"
        varchar event
        varchar initial_status
        varchar final_status
        boolean success_ind "was smallint"
        varchar resource_id
        varchar error_code
        varchar error_detail
        timestamptz created_date
    }
    operon_time_trigger_scheduler {
        bigint task_id PK, FK
        varchar scheduler_ref PK "operon_ci"
        varchar cron_exp "operon_ci"
        timestamptz updated_date
        timestamptz created_date "the insert sends NULL"
    }
```

`operon_ci` marks the five text columns that compare ignoring letter case (*Approach → 3*). `config_repository` holds the
workflow files; nothing points at it.

| Part | Reads | Writes |
|---|---|---|
| 13 Postgres copies of statements in `CaseMapper.xml` (new; *Approach → 1*) | `operon_case`, `operon_task`, `operon_token`, `operon_token_enabled_task`, `operon_ttl_scheduler`, `operon_time_trigger_scheduler` | `operon_case` (`updateCaseStatus` only) |
| The other 16 of the 29 statements (shared, unchanged) | as today | as today |
| Id generators: Spring `PostgresSequenceMaxValueIncrementer` (Postgres wiring) | the 4 sequences (`nextval`) | the 4 sequences |
| Trigger `operon_date_rules()` on the 9 tables with dates (new) | the row being written | its date columns (whole seconds; NULL `updated_date`/`created_date` → now) |
| `ConfigurationHelper` (`hoodox-commons`, unchanged) | `config_repository` | nothing |
| Seed `db/postgres/sample-test-data.sql` (new) | — | `config_repository` (4 rows) |

`config_repository` after the seed (**real**, the throwaway Postgres 19.0, 2026-12-13; MySQL 9.7 gives the same lengths and
hashes, #0 → *Tables involved*):

```
select FILE_NAME, length(CONTENT) as chars,
       left(encode(sha256(convert_to(CONTENT, 'UTF8')), 'hex'), 12) as sha2_start
  from config_repository order by FILE_NAME;

          file_name           | chars |  sha2_start
------------------------------+-------+--------------
 ExampleNetNonWopedForamt.xml | 19234 | 07635f806e5d
 ExampleNetNonWopedFormat.xml | 16495 | 03e10f244e83
 OperonRegistery.xml          |   311 | 976859a997a7
 OperonRegistry.xml           |   308 | 682a45e63d82
(4 rows)
```

How the two databases store the same work item (**real**: the first two work items the engine tests left behind, read after
the full runs of 2026-12-13; MySQL 9.7.4 of `scripts/operon-mysql.sh`, throwaway Postgres 19.0; read-only `select`). The
same flag, `true`/`false` in Java, is stored as text `1`/`0` on MySQL and as a boolean on Postgres; dates are whole seconds on
both. The ids differ only because the DAO test before them took ids in blocks of ten on MySQL and one by one on Postgres:

```
select TASK_ID, START_AT_STARTUP, CREATED_DATE from operon_task order by TASK_ID limit 2;

-- MySQL                                     -- PostgreSQL
TASK_ID  START_AT_STARTUP  CREATED_DATE       task_id | start_at_startup |      created_date
     21  1                 2026-12-13 21:10:24  ---------+------------------+------------------------
     22  0                 2026-12-13 21:10:25       16 | t                | 2026-12-13 21:19:24+00
                                                     17 | f                | 2026-12-13 21:19:24+00
(2 rows)                                     (2 rows)
```

`operon_event_audit.SUCCESS_IND` is stored the same way (MySQL `1`, Postgres `t`, seen in the same runs).

## Approach

**One rule decides where each change goes:** what differs by database sits in a file or statement of that database; the
engine and the MySQL files stay as they are. MyBatis's `VendorDatabaseIdProvider` names the database (`PostgreSQL` →
`postgres`); a statement marked `databaseId="postgres"` then replaces the unmarked one of the same id, and every unmarked
statement is shared. MySQL's wiring registers no provider, so MySQL loads exactly today's statements.

| | Shared (unchanged) | MySQL only (unchanged) | PostgreSQL only (new or changed) |
|---|---|---|---|
| SQL | 16 of the 29 statements of `CaseMapper.xml` | the 13 unmarked statements that Postgres replaces | 13 statements marked `databaseId="postgres"` |
| Spring wiring | `applicationContext.xml` | `operon-dataAccessContext-local.xml`, `jdbc.properties` | `operon-dataAccessContext-postgres.xml`, `jdbc-postgres.properties` |
| Ids | — | `MySQLMaxValueIncrementer` on 4 MyISAM id tables | `PostgresSequenceMaxValueIncrementer` on 4 sequences |
| Scripts | — | `db/mysql/*` | `db/postgres/*` (schema, drop, new seed) |
| Docker | — | `compose.mysql.yaml`, `scripts/operon-mysql.sh` | `compose.yaml` (+ seed), `scripts/operon-db.sh` |
| Engine | `WorkflowCoreEngineImpl` with the retry fix (*Approach → 4*) | — | — |

### 1. MyBatis: Postgres copies of 13 statements

Each copy sits directly after its MySQL statement in
`operon/src/resources/com/hoodox/operon/persistence/mybatis/CaseMapper.xml`, is the MySQL text with only the changes below,
and carries `databaseId="postgres"` and a one-line comment. The MySQL statements are not touched (`git diff` shows added
lines only).

| Why Postgres needs a copy (found on the old branch, re-checked on `master`) | MySQL line (stays) | Postgres copy |
|---|---|---|
| a. Postgres rejects a table-qualified column in `SET` | `SET operon_case.CASE_STATUS=…, operon_case.LOCK_VERSION=…, operon_case.UPDATED_DATE=…` | `SET CASE_STATUS=…, LOCK_VERSION=…, UPDATED_DATE=…` |
| b. `START_AT_STARTUP` is `boolean` on Postgres (pgjdbc sends Java `Boolean` as a real boolean, which `varchar(1)` refuses); there is no `boolean = integer` | `operon_task.START_AT_STARTUP = 1` | `operon_task.START_AT_STARTUP = true` |
| c. MySQL's `now()`/`CURRENT_TIMESTAMP` is when the *statement* started, in whole seconds; Postgres's is when the *transaction* started, with microseconds. A timer due at `.100` checked at `.400` of the same second is "not yet due" on MySQL and "overdue" on Postgres; cron jobs fire at the start of a second, so this happens in normal use | `CURRENT_TIMESTAMP`, `now()` | `date_trunc('second', statement_timestamp())` |
| d. Without `order by`, MySQL returns these rows in id order (it reads them through an index whose entries are in key order); Postgres returns storage order, which changes when a row is updated (e.g. a subcase closes) | (no `order by`) | `order by` the id |

| Statement (`CaseMapper.xml` line on `master`) | a | b | c | d |
|---|---|---|---|---|
| `getSubCasesByParentId` (`:47`), `getAllSubCasesFromRootId` (`:52`) — the host's subcase lists, `Case.java:128, 142` | | | | `operon_case.CASE_ID` |
| `findAllCasesDueToExpireByCronExp` (`:58`) | | | `now()` | `operon_case.CASE_ID` |
| `updateCaseStatus` (`:81`) | x | | | |
| `findAllExistingOpenCaseCronExp` (`:90`) | | x | x | |
| `findTokensThatEnabledTask` (`:192`) | | | | `operon_token.TOKEN_ID` |
| `findTasksBy_tokenId_taskStatus` (`:331`) | | | | `operon_task.TASK_ID` |
| `findTimeoutActivities` (`:339`), `findAllWorkItemsDueToStartByCronExp` (`:439`) | | | x | (has one) |
| `findActivitiesForStartup` (`:365`), `findAutoWorkItemsForStartup` (`:378`) | | x | | (has one) |
| `findOverdueTimedWorkItemsForStartup` (`:392`), `findNotOverdueExplicitTimedWorkItemsForStartup` (`:407`, 2 places each) | | x | x | (has one) |

Not copied: `findTasksBy_StatusAndCaseId` (no caller), `findTokenPlaceRefByCaseId` (names a column that does not exist and
fails on both databases, as today), every insert (the trigger of *3* handles their dates), and the cron lookups' text
comparison (the collation of *3* handles letter case).

Example, `updateCaseStatus`. *Before* (`CaseMapper.xml:81-88`, stays as it is):

```xml
	<update id="updateCaseStatus" parameterType="java.util.Map"> 
		UPDATE operon_case 
			SET operon_case.CASE_STATUS=#{caseStatus}, 
				operon_case.LOCK_VERSION=#{newLockVersion},
				operon_case.UPDATED_DATE=#{updatedDate}
		WHERE operon_case.CASE_ID=#{caseId}
			  AND LOCK_VERSION = #{currentLockVersion}
    </update> 
```

*After* (added below it):

```xml
	<!-- PostgreSQL: see the "PostgreSQL" notes in README.md -->
	<update id="updateCaseStatus" databaseId="postgres" parameterType="java.util.Map"> 
		UPDATE operon_case 
			SET CASE_STATUS=#{caseStatus}, 
				LOCK_VERSION=#{newLockVersion},
				UPDATED_DATE=#{updatedDate}
		WHERE operon_case.CASE_ID=#{caseId}
			  AND LOCK_VERSION = #{currentLockVersion}
	</update>
```

Example, `findActivitiesForStartup` (`:365-376`): the copy differs in `= true` and adds nothing else:

```xml
	<!-- PostgreSQL: see the "PostgreSQL" notes in README.md -->
	<select id="findActivitiesForStartup" databaseId="postgres" resultMap="TaskVoResult">
		<include refid="selectTask_fragment"/>
		  where operon_task.TASK_STATUS = 'in_progress'
			and operon_task.START_AT_STARTUP = true
			…the rest of :369-375 unchanged, including its order by…
	</select>
```

The builder makes each copy mechanically: copy the MySQL statement, add `databaseId="postgres"` after the `id`, apply the
table's columns, then check the copy against the MySQL statement with `diff` (only the table's changes may show).

### 2. Spring wiring for Postgres (test resources; a host copies it)

New `operon/src/test/resources/META-INF/operon-dataAccessContext-postgres.xml`: a copy of `operon-dataAccessContext-local.xml`
with three differences. *Before* (`operon-dataAccessContext-local.xml:20, 42-46, 50-56, 70-73`; the three other incrementers
alike):

```xml
	<context:property-placeholder location="classpath:/META-INF/mail.properties,classpath:/META-INF/jdbc.properties" local-override="true"/>
	…
		<property name="mapperLocations" value="classpath:com/hoodox/operon/persistence/mybatis/CaseMapper.xml"/>
	</bean>
	…
	<bean id="sequenceDaoAware" abstract="true">
		<property name="dataSource" ref="dataSource"/>
		<property name="columnName" value="id"/>
		<property name="cacheSize" value="10"/>
		<!-- Spring 5+ defaults to true (a separate connection); false = the caller's transaction, as with Spring 2.5 -->
		<property name="useNewConnection" value="false"/>
	</bean>
	…
	<bean id="caseSequenceDao" class="org.springframework.jdbc.support.incrementer.MySQLMaxValueIncrementer" 
```

*After* (in the new file):

```xml
	<context:property-placeholder location="classpath:/META-INF/mail.properties,classpath:/META-INF/jdbc-postgres.properties" local-override="true"/>
	…
		<property name="mapperLocations" value="classpath:com/hoodox/operon/persistence/mybatis/CaseMapper.xml"/>
		<!-- picks the statements marked databaseId="postgres" where the mapper has them -->
		<property name="databaseIdProvider">
			<bean class="org.apache.ibatis.mapping.VendorDatabaseIdProvider">
				<property name="properties">
					<props>
						<prop key="PostgreSQL">postgres</prop>
					</props>
				</property>
			</bean>
		</property>
	</bean>
	…
	<bean id="sequenceDaoAware" abstract="true">
		<property name="dataSource" ref="dataSource"/>
	</bean>
	…
	<!-- sequences: one nextval per id, on the transaction's connection -->
	<bean id="caseSequenceDao" class="org.springframework.jdbc.support.incrementer.PostgresSequenceMaxValueIncrementer" 
```

`PostgresSequenceMaxValueIncrementer` (spring-jdbc 7.1.0; the older `PostgreSQLSequenceMaxValueIncrementer` is gone) runs
`select nextval('<name>')` on the transaction's connection. A sequence, like MySQL's MyISAM id table, is not rolled back.
New `operon/src/test/resources/META-INF/jdbc-postgres.properties`:

```properties
# JDBC settings for the PostgreSQL database of scripts/operon-db.sh (profile postgres).
jdbc.driverClassName=org.postgresql.Driver
jdbc.url=jdbc:postgresql://127.0.0.1:15432/tailorit
jdbc.username=tailorituser
jdbc.password=tailorituser
```

`operon/pom.xml` adds the driver beside MySQL's (`:52-57` stays): `org.postgresql:postgresql` `42.7.15` (newest on Maven
Central, 2026-12-13), scope `runtime` (Open question 1), version in a `postgresql.version` property after `:17`.

### 3. Postgres schema, drop and seed scripts

`operon/src/resources/META-INF/db/postgres/operon-postgres-schema.sql` (162 lines on `master`, never run by the code) is
replaced by the old branch's version (`git show 9fa7b69:<path>`; `9fa7b69` is the tip of the local, unpushed branch
`modernise-operon-3-mysql-to-postgres`, so keep that branch until this plan is built) with two edits. What it changes against `master`:

| Change (old-branch finding) | *Before* (`master`) | *After* |
|---|---|---|
| Real sequences for the 4 id tables (5) | `create table operon_case_sequence (id bigint not null);`<br>`insert into operon_case_sequence values(0);` (`:21-22`, also `:51-52, 73-74, 106-107`) | `create sequence operon_case_sequence start with 1;` |
| Booleans the code writes (2-3) | `START_AT_STARTUP varchar(1) NOT NULL default 'N',` (`:60`); `SUCCESS_IND smallint NOT NULL,` (`:116`) | `START_AT_STARTUP boolean NOT NULL default false,`; `SUCCESS_IND boolean NOT NULL,` |
| MySQL's 32-bit range (6) | `RETRY_COUNT smallint NOT NULL default '0',` (`:62`, same `:63`) | `RETRY_COUNT integer NOT NULL default 0,` |
| MySQL's foreign-key indexes (7) | none | 8 `CREATE INDEX …` (one per foreign-key column, as MySQL's `KEY`s) |
| Letter case (19-21; **new edit**: a collation instead of the old branch's `lower(rtrim())` indexes and SQL) | `SCHEDULER_REF varchar(50) NOT NULL,` / `CRON_EXP varchar(80) NOT NULL,` (`:43-44, 128-129`); `APPLICATION_NAME`, `SERVER_ID`, `FILE_NAME` (`:6-8`) | `CREATE COLLATION operon_ci (provider = icu, locale = 'und-u-ks-level2', deterministic = false);` once, and `… varchar(50) COLLATE operon_ci NOT NULL,` on those 7 columns |
| Dates (8, 13, 14; **new edit**: the old "keep `UPDATED_DATE` unless unchanged" rule dropped, because every update statement sets `UPDATED_DATE`, so MySQL's `ON UPDATE` never fires) | `update_timestamp()` and 7 triggers (`:137-160`) that overwrite the date every update writes | `operon_date_rules()` and 9 `BEFORE INSERT OR UPDATE` triggers: every date column cut to whole seconds; a NULL `UPDATED_DATE`/`CREATED_DATE` stores `date_trunc('second', statement_timestamp())` |

Why each matters in normal use: without the trigger the engine cannot enable a single work item (`insertTokenEnbaledTask` and
`insertTimeTriggerScheduler` send NULL dates, which MySQL turns into "now", #0 finding 3); without whole seconds the host reads
back other dates and timers fall due a fraction of a second earlier (MySQL drops the fraction, #0 finding 4). The collation
makes the five columns compare as MySQL did for letter case: Quartz upper-cases a cron text (`0 0 12 ? * mon-sun` comes back
as `0 0 12 ? * MON-SUN`), so without it a net with lower-case letters in a cron text never expires cases or starts timers;
it also gives MySQL's answer for the `union` of `findAllExistingOpenCaseCronExp` (one row per text), for the scheduler keys
(`s1` and `S1` in one case are duplicates) and for `ConfigurationHelper`'s file lookup (`TailorIT` finds `tailorit`), with
no Java and no SQL change. It keeps accents (`ü` ≠ `y`, as decided) and trailing spaces (listed below).

The drop script gets the old branch's version (sequences, the new trigger) plus `DROP COLLATION IF EXISTS operon_ci;`. The seed
`db/postgres/sample-test-data.sql` (new) is the old branch's file unchanged: the same 4 rows as MySQL's seed, standard
Postgres strings (seen: same lengths and hashes, *Tables involved*). `compose.yaml` mounts it after the schema (*Before*
`:16`, *After* adds
`- ./operon/src/resources/META-INF/db/postgres/sample-test-data.sql:/docker-entrypoint-initdb.d/20-sample-test-data.sql:ro`),
and `scripts/operon-db.sh`'s help says "loads the schema and the sample data".

### 4. Shared engine fix: a retry job starts only after its transaction ends

`excuteASingleActivityAwaitingRetry` (`WorkflowCoreEngineImpl.java:2370-2408`, run in its own transaction,
`WorkflowCoreEngine.java:213`) moves a work item to `in_progress` with a new lock version (`:2398`), then registers a Quartz
job that finishes the activity at once (`:2405`); that job updates the same row with the new lock version. On MySQL the
job's update waits for the row lock until the retry commits, then succeeds. On Postgres it does not wait: it compares the
new lock version with the last *committed* row, finds the old one, updates 0 rows and fails with `DaoLockVersionException`.
`manuallyResumeCase` (`:2313-2332`) does the same with the start jobs of overdue timers. This happens in normal use with one
engine (every retried activity), so the fix is needed; it is shared code, and on MySQL it only moves the job's start from
"started, waiting on the lock" to "started after the commit" (same result, proved below).

The fix: those two calls still register the job inside the transaction (a scheduling error still rolls it back), but with a
held trigger; a Spring `TransactionSynchronization` gives the job its real trigger in `afterCompletion`, after a commit **or**
a rollback (MySQL's lock released the job in both cases). Without a Spring transaction the job is scheduled at once, as today.
All other callers keep today's behaviour (they schedule after their transaction, or delete jobs).

*Before* (`WorkflowCoreEngineImpl.java:21`): `import org.slf4j.LoggerFactory;` — *After*:

```java
import org.slf4j.LoggerFactory;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;
```

*Before* (`:1287-1288`, and the same for `_setStartWorkItemTimerUsingQuartzScheduler` at `:1332-1333` with its parameters
`(WorkItem workItem, String applicationName, Logger log)`):

```java
	public static void _autoTriggerFinishActivityUsingQuartzScheduler(Activity activity) {
		org.quartz.Scheduler sched = Operon.getInstance().getScheduler();
```

*After* (the public method keeps its signature and behaviour; its body moves unchanged into a private overload):

```java
	public static void _autoTriggerFinishActivityUsingQuartzScheduler(Activity activity) {
		_autoTriggerFinishActivityUsingQuartzScheduler(activity, false);
	}

	private static void _autoTriggerFinishActivityUsingQuartzScheduler(Activity activity, boolean whenTransactionEnds) {
		org.quartz.Scheduler sched = Operon.getInstance().getScheduler();
```

*Before* (`:1310` and `:1362`): `sched.scheduleJob(jobDetail, trigger);` — *After*:
`_scheduleJob(sched, jobDetail, trigger, whenTransactionEnds);` (the `catch` blocks stay, so a refused job is handled as today).

*Before* (`:1383`): `public static void _kickOffAutoOrTimeTriggeredWorkItems(...)` — *After*: this helper inserted above it:

```java
	/**
	 * Start time of a job that is registered but held until its transaction ends.
	 */
	private static final Date HELD_UNTIL_TRANSACTION_ENDS = new Date(Long.MAX_VALUE / 2);

	/**
	 * Registers a Quartz job. With <code>whenTransactionEnds</code>, inside a Spring transaction, the job is
	 * registered now (so a scheduling error still rolls the transaction back) but held, and gets its real
	 * trigger once the transaction has committed or rolled back: the job changes rows this transaction has
	 * just changed, so it must not start before they are released.
	 */
	private static void _scheduleJob(final org.quartz.Scheduler sched, JobDetail jobDetail, final Trigger trigger,
			boolean whenTransactionEnds) throws SchedulerException {
		if (!whenTransactionEnds || !TransactionSynchronizationManager.isSynchronizationActive()) {
			sched.scheduleJob(jobDetail, trigger);
			return;
		}
		sched.scheduleJob(jobDetail, TriggerBuilder.newTrigger().withIdentity(trigger.getKey())
				.startAt(HELD_UNTIL_TRANSACTION_ENDS).build());
		TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
			@Override
			public void afterCompletion(int status) {
				try {
					sched.rescheduleJob(trigger.getKey(), trigger);
				} catch (SchedulerException e) {
					LoggerFactory.getLogger(WorkflowCoreEngineImpl.class).error("Cannot release job " + trigger.getKey(), e);
				}
			}
		});
	}
```

*Before* `:2332`: `_setStartWorkItemTimerUsingQuartzScheduler(workItems[i], aCase.getApplicationName(), log);` — *After*: the
same call with `, true` added. *Before* `:2405`: `_autoTriggerFinishActivityUsingQuartzScheduler(activity);` — *After*:
`_autoTriggerFinishActivityUsingQuartzScheduler(activity, true);`. (`TransactionSynchronizationAdapter` is deprecated in
Spring 7; the interface has default methods. Quartz 2's `rescheduleJob` takes the job from the held trigger, seen.)

### 5. Tests on both databases

A new Maven profile `postgres` in `operon/pom.xml` (after the `db-tests` profile, `:202`) sets one system property for every
Surefire run:

```xml
		<profile>
			<!-- with db-tests: the database tests run against the PostgreSQL database of scripts/operon-db.sh -->
			<id>postgres</id>
			<build>
				<plugins>
					<plugin>
						<groupId>org.apache.maven.plugins</groupId>
						<artifactId>maven-surefire-plugin</artifactId>
						<configuration>
							<systemPropertyVariables>
								<operon.db>postgres</operon.db>
							</systemPropertyVariables>
						</configuration>
					</plugin>
				</plugins>
			</build>
		</profile>
```

`-Pdb-tests` alone runs on MySQL exactly as today; `-Pdb-tests,postgres` runs the same 88 tests on Postgres (the 62 normal
tests use no database). The two database test classes read the property:

- `OperonBaseTest.java:15` (the 5 engine tests) — *Before*:
  `String[] configList = {"/META-INF/applicationContext.xml","/META-INF/operon-dataAccessContext-local.xml"};` — *After*:

  ```java
		// -Ppostgres sets operon.db=postgres; otherwise the MySQL wiring, as before
		String dataAccess = "postgres".equals(System.getProperty("operon.db")) ? "/META-INF/operon-dataAccessContext-postgres.xml"
				: "/META-INF/operon-dataAccessContext-local.xml";
		String[] configList = {"/META-INF/applicationContext.xml", dataAccess};
  ```

- `CaseDaoCharacterizationTest.java` (21 tests) gets `private static final boolean POSTGRES = "postgres".equals(System.getProperty("operon.db"));`
  before `:57`, loads the Postgres wiring at `:88` when it is set, and takes a per-database expectation only where this plan
  lists a difference (each MySQL expectation stays as it is):

| Line on `master` | MySQL (stays) | Postgres |
|---|---|---|
| `:120`, `:128` | `SET FOREIGN_KEY_CHECKS = 0` / `= 1` around the deletes | not sent (Postgres checks a self-referencing delete at the end of the statement) |
| `:168-171` | id tables at base + 10, 20, 10, 20 (blocks of ten) | sequences at base + 4, 13, 3, 12 (one per id) |
| `:440-444`, `:494`, `:499` | flags read as `"1"`/`"0"` | `"t"`/`"f"` (a helper `bool(boolean)`) |
| `:550-551` | error code `1054`, SQLSTATE `42S22` | `0`, `42703` (same `BadSqlGrammarException`) |
| `:571`, `:580` | cron text with a trailing space found | not found (trailing spaces count) |
| `:628` | duplicate name `"S1 "` refused | `"S1"` refused (letter case only) |
| `:636`, `:651`, `:667` | error codes `1062`, `1048`, `1406` | SQLSTATE `23505`, `23502`, `22001` (same exception types); a helper `assertError(e, mysqlCode, postgresState)` |
| `:682` | `rü€中` stored as `rü€?` | stored as `rü€中` |
| `:957` | column labels as written | upper-cased for both (Postgres returns `n` for `count(*) as N`); `:999` reads `ID` |
| `:999` | `select id from <id table>` | `select case when is_called then last_value else last_value - 1 end as id from <sequence>` |

### What still differs on PostgreSQL (one line each; also in the README)

1. **Ids after a restart:** MySQL hands out ids in blocks of ten per JVM, so a restart skips up to nine; Postgres hands out
   one at a time. Neither reuses an id or gives back the ids of a rolled-back transaction.
2. **Text outside Latin-1:** MySQL stores `?` for it (`rü€中` → `rü€?`); Postgres stores it.
3. **Trailing spaces:** in cron texts, scheduler names and workflow file names Postgres ignores letter case, as MySQL, but a
   trailing space counts (`'s1 '` ≠ `'s1'`); Operon trims cron texts, so this needs hand-made data.
4. **Accents:** MySQL treats `ü` as `y` and similar in those names; Postgres does not (decided).
5. **Database errors:** same Spring exception types; the SQL error carries Postgres's SQLSTATE (`23505`) and error code `0`
   instead of MySQL's number (`1062`), and the message text is Postgres's.
6. **Stored flags:** `START_AT_STARTUP` and `SUCCESS_IND` are `boolean` (`t`/`f`) instead of `'1'`/`'0'` and `1`/`0`; only
   SQL that reads the tables directly sees it.
7. **Colliding transactions:** Postgres runs `READ COMMITTED`, MySQL `REPEATABLE READ`: when two jobs change the same case at
   the same instant, which one wins can differ (decided: not chased).
8. **A failed statement inside a transaction** ends that transaction on Postgres, not on MySQL; Operon never carries on
   after one, but host code in an action that catches an SQL error and goes on would.
9. **Time zones:** Postgres stores instants (`timestamptz`); MySQL's `DATETIME` columns store the JVM's wall clock, so MySQL
   needs the JVM and the server in the same time zone and Postgres does not.
10. **Ranges:** ids above 2,147,483,647 and dates after January 2038 work on Postgres only.

### Proved in a scratch copy (2026-12-13)

A `git archive` of `origin/master` with every change of this plan applied (no file in the repo changed), JDK 25, MySQL 9.7.4
(`scripts/operon-mysql.sh`) and throwaway Postgres 19.0 containers loaded with the planned scripts the way `compose.yaml`
loads them (schema, then seed):

| What | MySQL | PostgreSQL |
|---|---|---|
| Normal build (no database) | operon `Tests run: 62`, 0 failures, 0 errors; hoodox-commons 28, plugin 1 | the same build |
| Full `-Pdb-tests` run (`-Pdb-tests,postgres` on Postgres) | 83 + 5 = **88, 0 failures, 0 errors**, 8 min 15 s | 83 + 5 = **88, 0 failures, 0 errors**, 9 min 4 s (per class: 27, 15, 8, 1, 21, 10, 1, 5) |
| DAO test after the last test edit (upper-cased labels) | 21 of 21 pass | inside the full run above |
| Statements MyBatis loads (a throwaway test that loads master's and the new mapper into a MyBatis `Configuration`) | all 29 identical to master's, whitespace aside; the live MySQL wiring has `databaseId` null and uses 0 marked statements | `databaseId` = `postgres`; exactly the 13 copies differ, the other 16 are shared; e.g. `updateCaseStatus` runs `UPDATE operon_case SET CASE_STATUS=?, …` |
| Id generators inside transactions (DAO test) | ids follow on, also across a block of ten in one transaction; a rolled-back transaction's ids are not given back (next case id base + 6, work item base + 15) | the same ids from the same calls; sequences at base + 4, 13, 3, 12 after the fixture |
| Retry pattern with real Quartz 2.5.2 (`RAMJobStore`, 3 threads), 300 trials: a transaction moves a work item to lock version 1 and registers a job that updates it to 2 | today's code: 0 of 300 fail; with the fix: 0 of 300 | today's code: **20 of 300 fail** (`DaoLockVersionException`, work item left `in_progress`); with the fix: **0 of 300** |
| The same, transaction rolled back, 50 trials | today and with the fix: every job runs, gets `DaoLockVersionException`, work item stays `await_retry` | the same as MySQL, today and with the fix |
| Seed | 4 rows (#0) | the same 4 rows, lengths and hashes |
| Collation | — | `s1`/`S1` refused as duplicates, `S1 ` accepted; `MON-SUN` finds `mon-sun`; `union` returns one row for both spellings; `Prüfung.xml` = `PRÜFUNG.XML`, ≠ `Pryfung.xml` |

The first Postgres run found one more test-helper difference (Postgres returns the label `n` for `count(*) as N`), which is the
`:957` row of the DAO test table; after it the second run passed in full.

## Sequence diagrams

The retry fix only (*Approach → 4*); the other changes alter no runtime flow. Both entry points behave the same way.

**Retrying an activity** (`MonitorActivityJob` → `excuteASingleActivityAwaitingRetry`):

```mermaid
sequenceDiagram
    participant M as MonitorActivityJob
    participant E as excuteASingleActivityAwaitingRetry (own transaction)
    participant DB as Database
    participant Q as Quartz
    participant F as FinishActivityJob
    M->>E: work item awaiting retry
    E->>DB: update work item to in_progress (lock version v+1), audit
    E->>Q: register finish job with a held trigger
    Note over E,Q: today the job gets its real trigger here and starts at once
    E->>DB: commit (or roll back)
    E->>Q: afterCompletion: rescheduleJob with the real trigger (start now)
    Q->>F: start
    F->>DB: host actions, update work item with v+1: 1 row (after a rollback: 0 rows, as today)
```

**Resuming a case** (`Case.resume` → `manuallyResumeCase`):

```mermaid
sequenceDiagram
    participant H as Host
    participant E as manuallyResumeCase (own transaction)
    participant DB as Database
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
    S->>DB: fire the work item, read the case status (sees open)
```

> Diagrams approved by operon (owning repo team), 2026-12-13.

## Implementation

**Folders touched** (the repo has no `.claude/rules/`, so no scoped rule applies to any of them):

| Folder | Files |
|---|---|
| `operon/src/resources/com/hoodox/operon/persistence/mybatis/` | `CaseMapper.xml` (13 statements added) |
| `operon/src/resources/META-INF/db/postgres/` | schema, drop script (replaced), `sample-test-data.sql` (new) |
| `operon/src/main/java/com/hoodox/operon/workflow/` | `WorkflowCoreEngineImpl.java` (retry fix) |
| `operon/src/test/resources/META-INF/` | `operon-dataAccessContext-postgres.xml`, `jdbc-postgres.properties` (new) |
| `operon/src/test/java/com/hoodox/operon/` | `OperonBaseTest.java`, `persistence/CaseDaoCharacterizationTest.java` |
| `operon/` | `pom.xml` (driver, profile) |
| repo root, `scripts/` | `compose.yaml`, `scripts/operon-db.sh`, `README.md` |

Not touched: everything under `db/mysql/`, `operon-dataAccessContext-local.xml`, `jdbc.properties`, `applicationContext.xml`,
`compose.mysql.yaml`, `scripts/operon-mysql.sh`, `hoodox-commons`, the DAO's Java.

**Flow:** see `## Sequence diagrams`.

Work on a branch from `origin/master` (for example `modernise-operon-3-postgres`), not on the old branch. Size (measured in the scratch copy): 13 files; about
1,070 lines added and 90 removed in `operon/`, of which 569 are the seed (copied unchanged) and 187 the 13 copied statements;
the engine fix is 49 lines, the tests about 80, the Postgres wiring about 100; plus about 40 README lines and 3 in
`compose.yaml` and `scripts/operon-db.sh`.

1. Postgres scripts (*Approach → 3*):
   - `git show 9fa7b69:operon/src/resources/META-INF/db/postgres/operon-postgres-schema.sql` (and `…-drop-schema.sql`,
     `sample-test-data.sql`) into `operon/src/resources/META-INF/db/postgres/`;
   - in the schema: add the collation after `SET timezone = 'UTC';`, put `COLLATE operon_ci` on the 7 columns, delete the
     block from `-- Keys and lookups on text` to before `-- Date rules` (3 `*_key_ci` indexes), and delete the
     `IF col = 'updated_date' AND TG_OP = 'UPDATE'` block, the `old_row` variable and comment rule 3 of `operon_date_rules()`;
   - in the drop script: `DROP COLLATION IF EXISTS operon_ci;` after `DROP FUNCTION`.
2. `compose.yaml` seed mount; `scripts/operon-db.sh` help text (*Approach → 3*).
3. `CaseMapper.xml`: the 13 Postgres copies (*Approach → 1*).
4. `operon/pom.xml`: `postgresql.version`, the `runtime` dependency, the `postgres` profile (*Approach → 2, 5*).
5. `operon-dataAccessContext-postgres.xml` and `jdbc-postgres.properties` (*Approach → 2*).
6. `WorkflowCoreEngineImpl.java`: the retry fix (*Approach → 4*).
7. `OperonBaseTest.java`, `CaseDaoCharacterizationTest.java` (*Approach → 5*).
8. `README.md`:
   - *Building*: after the MySQL commands (`:11-15`), the Postgres ones: `scripts/operon-db.sh reset` then
     `./mvnw -B -Pdb-tests,postgres -pl operon verify`;
   - *Local database (PostgreSQL in Docker)*: "loads the schema and the sample data"; replace `:48-59` ("Until Plan 3 is
     done …" and the outdated "7 known failures") with: both databases run the same 88 database tests, all passing; a host
     on Postgres uses the files of *Approach → 2* and the scripts under `db/postgres/`, on Postgres with ICU (standard builds);
   - a `### PostgreSQL` release note: what a host adds (driver, `databaseIdProvider`, the four
     `PostgresSequenceMaxValueIncrementer` beans, schema script), and the 10 lines of *What still differs on PostgreSQL*.
9. Run *Verification*; commit per step or as one; raise the pull request (the merge waits for the user).

## Verification

```bash
export JAVA_HOME=/usr/lib/jvm/java-25-openjdk-amd64
B=origin/master
git diff $B --stat -- operon/src/resources/META-INF/db/mysql operon/src/test/resources/META-INF/operon-dataAccessContext-local.xml \
  operon/src/test/resources/META-INF/jdbc.properties operon/src/test/resources/META-INF/applicationContext.xml \
  compose.mysql.yaml scripts/operon-mysql.sh hoodox-commons            # prints nothing
git diff $B -- operon/src/resources/com/hoodox/operon/persistence/mybatis/CaseMapper.xml | grep -c '^-[^-]'   # 0
grep -c 'databaseId="postgres"' operon/src/resources/com/hoodox/operon/persistence/mybatis/CaseMapper.xml     # 13
./mvnw -B clean install 2>&1 | grep -E "BUILD|Tests run:" | grep -v " -- in "
scripts/operon-mysql.sh reset && ./mvnw -B -Pdb-tests -pl operon verify 2>&1 | grep -E "BUILD|Tests run:|Total time" | grep -v " -- in "
scripts/operon-mysql.sh down
scripts/operon-db.sh reset && ./mvnw -B -Pdb-tests,postgres -pl operon verify 2>&1 | grep -E "BUILD|Tests run:|Total time" | grep -v " -- in "
grep -hE "<<< (FAILURE|ERROR)!" operon/target/surefire-reports/*.txt          # prints nothing
scripts/operon-db.sh psql -c "select count(*) from config_repository;"        # 4
scripts/operon-db.sh down
```

Expected:

- MySQL files unchanged (first `git diff` empty); the mapper diff removes no line; 13 Postgres statements.
- Normal build: `BUILD SUCCESS`; `Tests run: 28` (hoodox-commons), `Tests run: 62` (operon), `Tests run: 1` (plugin), all with
  `Failures: 0, Errors: 0`.
- MySQL `-Pdb-tests`: `Tests run: 83, Failures: 0, Errors: 0, Skipped: 0` (`default-test`) then `Tests run: 5, Failures: 0,
  Errors: 0, Skipped: 0` (`engine-tests`): 88, as today; about 6 to 10 minutes.
- Postgres `-Pdb-tests,postgres`: the same two lines, 88 in all; about the same time.
- *Proven while planning, not repeated by the builder* (throwaway tests in the scratch copy, not committed): the statement
  comparison (all 29 MySQL statements identical, exactly 13 Postgres copies) and the retry pattern with real Quartz on both
  databases (*Approach → Proved*). The DAO and engine tests above cover both in the real build.

## Risks & rollback

- MySQL: the only shared change is the retry fix (timing only, proved on MySQL with real Quartz). Every MySQL file, statement
  and wiring is unchanged and checked by `git diff`. Rollback: revert the pull request; nothing on MySQL depends on it.
- A host database without ICU cannot create the collation (`CREATE COLLATION` fails). Standard Postgres packages and the
  official image have ICU; the README says so.
- Postgres schema changes reach only new Postgres databases: there is no deployed Postgres database to migrate.
- If `afterCompletion` cannot reschedule (the scheduler was shut down in between) the held job never runs and the error is
  logged; today the job would not run either once the scheduler is shut down.
- The engine tests depend on the clock (the 5-minute scheduler); a slow run is not a failure.

## Open questions

1. **Should Operon bring the Postgres driver to every host, or should a Postgres host add it?** Today Operon brings the MySQL
   driver, so a MySQL host adds nothing. Plan default: bring the Postgres driver too (scope `runtime`), so a Postgres host also
   adds nothing; the price is one extra jar (about 1 MB) in every host, MySQL hosts included. The other way: scope `test`, and
   a Postgres host adds `org.postgresql:postgresql` itself. Example: a MySQL host's `WEB-INF/lib` would contain
   `postgresql-42.7.15.jar` with the default, not without it.

## Dependencies

### Blocks this plan (must be done first)

- [#1 rebuild hoodox-commons](261125-2110-rebuild-hoodox-commons-module.md) — **DONE**
- [#2 Postgres in Docker](261125-2111-docker-postgres-database-for-dev-and-test.md) — **DONE**
- [#0 MySQL 9.7](261127-2341-upgrade-mysql-to-a-supported-version.md) — **DONE**
- [#4 libraries, MyBatis 3, Spring 7](261125-2113-upgrade-java-libraries-and-maven-to-latest.md) — **DONE**
- [#5 WoPeD clean-up, engine tests pass](261213-1217-fix-the-woped-cleanup-for-xor-split-and-subnet-doors.md) — **DONE**

### Blocked by this plan (cannot start until this is done)

None. It is the last entry of the loop.

## Status

- 2026-11-25 (operon): PLANNED — written as "convert from MySQL to PostgreSQL" (a replacement of MySQL).
- 2026-11-26 to 2026-11-27 (operon): APPROVED, then IN PROGRESS on branch `modernise-operon-3-mysql-to-postgres` (iBATIS,
  Quartz 1); built through `cdf39a2` with three audits and re-reviews (findings 1-29); stopped part-way through its last tasks
  (`9fa7b69`, unfinished). Not pushed or merged.
- 2026-11-27 (operon): the user changed the order (libraries on MySQL first, Postgres last) and the goal: Postgres is added
  beside MySQL through the MyBatis layer, MySQL stays; colliding-transaction differences are not chased; accents not copied.
- 2026-12-13 (operon): PLANNED — re-planned by the owning team on `master` `6c53e09` (MyBatis 3, Spring 7, HikariCP,
  Quartz 2, MySQL 9.7, 88 passing database tests) as *Add PostgreSQL support alongside MySQL*; the old text and its
  approval are replaced. Proved in a scratch copy: 88 of 88 database tests pass on MySQL and on Postgres (62 in the normal build); every MySQL statement unchanged and the 13 Postgres copies picked by `databaseId`; ids from MySQL id tables and Postgres sequences inside transactions; the retry fix with real Quartz 2 (Postgres 20 of 300 failures today, 0 with the fix; MySQL 0 and 0). ERD and sequence diagrams self-approved (owning team),
  checked with `h:mermaid-check`. One open question (driver scope). Waiting for the user's approval; nothing built.
- 2026-12-14 (operon): APPROVED — by the user (approved building this plan, with the plan's default for the open question: Operon brings
  the PostgreSQL driver as a dependency, as it does the MySQL driver). Push, pull request and merge are confirmed with the user afterwards.
- 2026-12-14 (operon): IN PROGRESS — dispatched to a builder subagent (sonnet, high) on branch `modernise-operon-3-postgres-support`, cut from
  `master`. The seed and schema are copied from the unpushed local commit `9fa7b69`'s branch history as the plan says; that branch is kept
  until this plan is merged.
- 2026-12-14 (operon): BUILD steps 1-2 done (commits `c3dfc68`, `d95eb0c` on `modernise-operon-3-postgres-support`). Step 1: Postgres schema,
  drop script and seed copied from the old branch's `9fa7b69` with the plan's edits (collation `operon_ci` on the 7 columns, the 3 `*_key_ci`
  indexes and the "keep UPDATED_DATE" rule removed). Step 2: `compose.yaml` seed mount, `scripts/operon-db.sh` help text. Checked on the
  real Postgres 19 of `scripts/operon-db.sh reset`: 4 `config_repository` rows with the plan's lengths and hashes; drop script then schema
  re-run cleanly. One correction to the plan: `DROP COLLATION IF EXISTS operon_ci;` goes after the `drop table` lines, not after
  `DROP FUNCTION`, because the tables still use the collation until they are dropped (placed before the sequences).
- 2026-12-14 (operon): BUILD steps 3-5 done (commits `6a3f715` mapper, then pom, then wiring). Step 3: 13 `databaseId="postgres"` copies
  added after their MySQL statements by a script, each checked with `diff` against its original (only the plan's changes; 187 lines
  added, 0 removed; MySQL statements untouched). Step 4: `postgresql.version` 42.7.15, `runtime` dependency, `postgres` profile
  (`operon.db=postgres`). Step 5: `operon-dataAccessContext-postgres.xml`, `jdbc-postgres.properties`. Test sources compile.
- 2026-12-14 (operon): BUILD steps 4-7 done. Commits: step 4 pom `744217d`, step 5 wiring `21d7302`, step 6 retry fix `2b379e7`, step 7 tests
  (next commit). Step 6 follows the plan's snippets exactly (private overloads, `_scheduleJob`, held trigger, `afterCompletion`); the
  other callers keep their behaviour. Step 7: `OperonBaseTest` and `CaseDaoCharacterizationTest` read `operon.db`; the DAO test alone
  passes 21 of 21 on MySQL (`-Pdb-tests`) and 21 of 21 on Postgres (`-Pdb-tests,postgres`). The full runs come after the README.
- 2026-12-14 (operon): BUILD step 8 done (README: Building commands for both databases, the local PostgreSQL section without the
  "Until Plan 3" text, and a `### PostgreSQL` release note with what a host adds and the 10 differences). Next: Verification.
- 2026-12-14 (operon): BUILD finished, Verification run on the branch (commits through `7029160`). MySQL files, `local` wiring, `jdbc.properties`,
  `applicationContext.xml`, `compose.mysql.yaml`, `scripts/operon-mysql.sh` and `hoodox-commons` show no diff against `origin/master`; the
  mapper diff removes 0 lines and has 13 `databaseId="postgres"` statements (187 lines added). Normal build: BUILD SUCCESS, hoodox-commons
  28, operon 62, plugin 1, all with 0 failures and 0 errors. MySQL `-Pdb-tests`: 83 + 5 = 88, 0 failures, 0 errors, 7 min 28 s (per
  class 27, 15, 8, 1, 10, 1, 21, 5). Postgres `-Pdb-tests,postgres`: 83 + 5 = 88, 0 failures, 0 errors, 9 min 46 s (same per-class
  counts); no `<<< FAILURE`/`ERROR` line in the surefire reports; `config_repository` has 4 rows after `scripts/operon-db.sh reset`. A
  throwaway check (not committed) loading the mapper through each wiring: Postgres wiring gives `databaseId` = `postgres`, 29 statements,
  13 marked, `updateCaseStatus` runs `UPDATE operon_case SET CASE_STATUS=?, ...`; MySQL wiring gives `databaseId` null, 0 marked, and the
  unchanged table-qualified `SET`. The retry-pattern trials were not repeated (the plan proves them in the scratch copy; the engine tests
  above run on the fix on both databases). Deviation: `DROP COLLATION` sits after the table drops in the drop script (see the steps 1-2
  note). Not done: push, pull request, merge (wait for the user).
- 2026-12-14 (operon): AUDIT follow-ups applied (one commit, "Plan 3: audit follow-ups"). (1) The held start time of the retry/resume
  job is now 9999-12-31 23:59:59 UTC (`253402300799000L`) instead of `Long.MAX_VALUE / 2`, so a Quartz JDBC job store with 13-digit time
  columns can hold it. (2) The trailing space after the MySQL `updateCaseStatus` closing tag is back: with the added statements removed,
  the mapper is byte-identical to `origin/master`. (3) README: difference 3 names the `config_repository` application name, server id and
  file name and says which cron spelling `findAllExistingOpenCaseCronExp` returns is arbitrary on both databases; difference 10 limits
  the post-2038 range to the created/updated columns (MySQL `TIMESTAMP`; the expiry, trigger, timeout and completion columns are
  `DATETIME` there); the release note says the job is released after the transaction ends, so under a JDBC job store with JTA the
  release is outside the transaction and a host that switches Spring's transaction synchronisation off gets the previous behaviour.
  Re-run, each database reset first: normal build 28/62/1, 0 failures; MySQL `-Pdb-tests` 83 + 5 = 88, 0 failures (9 min 45 s);
  Postgres `-Pdb-tests,postgres` 83 + 5 = 88, 0 failures (10 min 39 s); no `<<< FAILURE`/`ERROR` line. Both services stopped.
- 2026-12-15 (operon): DONE — implemented (8 steps and the audit follow-ups), verified (fresh clone: normal build 28/62/1; 88 database tests on MySQL and 88 on PostgreSQL, 0 failures, identical per-test results), independently audited (all statements, ids, row order, dates, text and errors compared on both databases; the shared retry fix trialled on both; no violation), pull request raised: https://github.com/hoodox/operon/pull/7. Archived to `todos/done/`.
