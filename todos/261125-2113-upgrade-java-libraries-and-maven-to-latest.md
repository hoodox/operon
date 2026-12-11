# Plan: Upgrade Operon to OpenJDK 25 and the latest stable libraries, Maven plugins and Maven

**Status:** IN PROGRESS / RE-REVIEW DONE
**Loop:** [Modernise Operon](261126-0754-modernise-operon-loop.md)
**Review model:** opus, high

## Context

**Rule for this whole effort (user, 2026-11-26): modernisation keeps every feature behaving exactly as the code does today.** A
step may change code only where the new library or JDK cannot work without it, and the change must reproduce today's behaviour;
the characterization tests below pin today's behaviour and are never "flipped". Nothing is called a bug and nothing is fixed.
The user also decided (2026-11-27) not to pursue differences that appear only when transactions collide: this plan does not
emulate or test concurrent behaviour.
**One deliberate exception (user, 2026-11-26, who chose to leave BeanShell 2.0b1; on 2026-12-11 the user chose BeanShell
3.0.0 instead of 2.1.1):** the expression library moves to BeanShell `io.github.beanshell:bsh` 3.0.0, which is outside the
range of CVE-2016-2510, and the user accepts the differences that come from BeanShell 3.0.0 itself compared with today's
behaviour (listed under *Decisions → Expressions*, D1-D16; the repo's own nets are unaffected). The exception covers only
those differences: no adapter tries to undo them, nothing else changes behaviour, and the rule still applies to every other
step.

Operon dates from about 2009-2013. After [Plan 1](done/261125-2110-rebuild-hoodox-commons-module.md) it builds on OpenJDK 21 and
its tests give a recorded baseline (2 known failures, see Plan 1 → *Test results today*), but only by compiling for Java 8,
opening JDK internals for an old code generator, and holding on to libraries that are long out of support: Spring 2.5.6.SEC03
(2011), iBATIS 2 (retired; its successor is MyBatis), Quartz 1.8.6, log4j 1.2.14, BSF 2.3.0 with BeanShell 2.0b1,
`javax.xml.bind` JAXB (removed from the JDK after Java 8), commons-lang 2.3, commons-dbcp 1.2.1, TestNG 5.8, surefire 2.4.3
and a Maven 2 era plugin API. The user decided the whole project moves to the latest Java, the latest stable libraries and the
latest Maven.

**Order of the work (changed by the user, 2026-11-27).** This plan was first written to follow a conversion to PostgreSQL. The
user changed the order: upgrade MySQL first ([loop #0](done/261127-2341-upgrade-mysql-to-a-supported-version.md), done and
merged: MySQL 9.7 LTS, Connector/J 26.10.0), then this plan **on MySQL**, and PostgreSQL last, as a second supported database
**beside** MySQL, added through per-database MyBatis statements (loop #3, to be re-planned after this plan). So this plan
assumes nothing from the PostgreSQL work: it builds and tests against the MySQL 9.7 service of #0 (`compose.mysql.yaml`,
`scripts/operon-mysql.sh`, `127.0.0.1:23306`), with #0's server settings (`operon-mysql.cnf`) and JDBC URL
(`characterEncoding=Cp1252`), none of which it changes. It keeps the SQL text of the iBATIS map exactly as #0 left it,
including #0's eight `order by` lines.

Target Java is **OpenJDK 25**, the current long-term-support release (Adoptium's API lists 25 as `most_recent_lts`; 27 is newer
but not LTS; checked 2026-12-08). The user wants an OpenJDK build, not Oracle's JDK.

The safety net is thin. `operon/src/test/resources/testng.xml` runs 9 TestNG tests (JAXB loading and WoPeD clean-up in
`OpnmlJaxHelperTest`, one `CaseTypeManagerTest`; 7 pass, 2 fail today); the `db-tests` profile adds the 5 `WorkflowEngineTest`
tests of `testng-db.xml`, which against MySQL 9.7 read the registry and net from `config_repository` and then stop at the known
`ClassCastException` while loading the sample net (#0 → *Verification*: 14 run, 7 failures); `AppTest` asserts `true`;
`WopedJaxbMergeHelperTest` is in no suite (its 1 test passes today); the plugin's tests sit in `src/main/test/java` and never
compile. So this plan **writes characterization tests first** (tests that pin down what the code does today, right or wrong)
for the four risky areas, and then moves one library group at a time, each step ending with a green build.

Intended outcome: `./mvnw -B clean install` (Maven 3.10.2 via the wrapper) on OpenJDK 25 builds every module for Java 25 with the
versions in the table below; every test gives the same result as before the upgrade (Plan 1's baseline, the database baseline of
#0 on MySQL 9.7, and the new characterization tests unchanged, except the expression test's methods for the accepted BeanShell
3.0.0 differences, which step 7 moves from today's result to 3.0.0's); and none of the retired libraries is left (BSF and
`bsh-bsf` included).

## Tables involved

This plan changes no table, column, key, index, server setting or SQL text. It replaces the code that runs the SQL (iBATIS 2 →
MyBatis 3), the connection pool (commons-dbcp → HikariCP) and the Spring version around them; the rows stored and returned stay
the same (proven 2026-12-08, see *Approach → What the check showed*). The tables are those of #0, unchanged: the ERD below is
#0's, re-checked on 2026-12-08 against `information_schema` of the MySQL 9.7.4 service loaded from `master` (13 tables, 70
columns, 4 MyISAM sequence tables, the 10 foreign keys as drawn).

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
        varchar EVENT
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

> ERD approved by operon (owning repo team), 2026-11-28 (in #0); re-checked 2026-12-08 for this plan.

| Part | Reads | Writes |
|---|---|---|
| `CaseMyBatisDao` + `CaseMapper.xml` (new; replace `CaseSqlMapDao` + `Case.xml`, same 18 selects) | `operon_case`, `operon_task`, `operon_token`, `operon_token_place_ref`, `operon_token_enabled_task`, `operon_time_trigger_scheduler`, `operon_ttl_scheduler` | — |
| The same, 8 inserts and 3 lock-versioned updates (same SQL) | — | `operon_case`, `operon_task`, `operon_token`, `operon_token_place_ref`, `operon_token_enabled_task`, `operon_time_trigger_scheduler`, `operon_ttl_scheduler`, `operon_event_audit` |
| The 4 id generators, Spring 7 `MySQLMaxValueIncrementer` with `useNewConnection=false` (as Spring 2.5.6 behaves) | the 4 sequence tables | the 4 sequence tables (`update ... last_insert_id(...)`, inside the caller's transaction) |
| `hoodox-commons` `ConfigurationHelper` (plain JDBC, unchanged) | `config_repository` | — |

Stored rows after a fresh `scripts/operon-mysql.sh reset` (**real**, MySQL 9.7.4, read-only `SELECT`, 2026-12-08; the four
`config_repository` seed rows are those shown in #0 → *Tables involved*, unchanged):

```
select 'case' as seq, id from operon_case_sequence union all select 'task', id from operon_task_sequence
union all select 'token', id from operon_token_sequence union all select 'event_audit', id from operon_event_audit_sequence;

+-------------+----+
| seq         | id |
+-------------+----+
| case        |  0 |
| task        |  0 |
| token       |  0 |
| event_audit |  0 |
+-------------+----+
4 rows in set
```

`## Database changes per scenario` is not needed: no statement, table or stored value changes, so there is no scenario whose rows
differ before and after; the DAO check in *Approach* compares every table row by row instead.

## Approach

### Target versions

Checked 2026-12-08 against Maven Central's `maven-metadata.xml` for each artifact, taking the highest version that is not an
alpha, beta, milestone or release candidate; Java from the Adoptium API and Ubuntu's apt; Maven from Maven Central.

| Area | Today (`master`) | Target (checked 2026-12-08) |
|---|---|---|
| Java (compile `release` and runtime) | 1.8 (Plan 1) on OpenJDK 21 | **OpenJDK 25**, Ubuntu package `openjdk-25-jdk` 25.0.5.1+2-1~24.04.1 |
| Maven | 3.9.9, installed by hand, no wrapper | **3.10.2** via Maven Wrapper (`maven-wrapper-plugin` 3.3.4); Maven 4 is still 4.0.0-rc-7 |
| Spring Framework (`spring-context`, `-beans`, `-core`, `-aop`, `-tx`, `-jdbc`, `-test`) | 2.5.6.SEC03 (+ aggregate `spring`, `spring-orm`, `spring-context-support`) | **7.1.0**; aggregate jar, `spring-orm`, `spring-context-support` removed |
| SQL mapping | iBATIS `ibatis-sqlmap` 2.3.4.726 | **MyBatis `org.mybatis:mybatis` 3.6.0** + `mybatis-spring` 4.1.0 (built against Spring 7.0.8, Java 17+) |
| Connection pool | `commons-dbcp` 1.2.1 + `commons-pool` 1.3 | **HikariCP 7.1.0** |
| JDBC driver | `com.mysql:mysql-connector-j` 26.10.0 (#0) | 26.10.0 (still the latest; unchanged) |
| Scheduler | Quartz 1.8.6 | **Quartz 2.5.2** |
| Logging | log4j 1.2.14 + `slf4j-log4j12` 1.6.6 (Plan 1) | **slf4j-api 2.0.20**; tests: **logback-classic 1.6.8**; Spring 7 brings `commons-logging` 1.3.5, which logs to SLF4J by itself |
| XML binding | `javax.xml.bind:jaxb-api` 2.1 + `jaxb-impl` 2.3.9 (Plan 1); `jaxb2-maven-plugin` 1.5 | **`jakarta.xml.bind-api` 4.0.6** + **`org.glassfish.jaxb:jaxb-runtime` 4.0.9**; **`org.codehaus.mojo:jaxb2-maven-plugin` 4.3.1** (same xjc 4.0.9 as 4.3.0, which the step 5 checks used) |
| Expressions | `bsf` 2.3.0 + `bsh` 2.0b1 + `bsh-bsf` 1.2b7 | **`io.github.beanshell:bsh` 3.0.0** (final, 2026-12-03; the newest on Central, re-checked 2026-12-11; user's decision 2026-12-11, Open question 4, replacing 2.1.1 of Open question 1); `bsf` and `bsh-bsf` removed; no transitive dependency. Accepted behaviour differences D1-D16 listed in *Decisions* |
| commons | `commons-lang` 2.3 | **`commons-lang3` 3.22.0** |
| Removed, unused | `commons-beanutils` 1.7.0, `commons-collections` 3.2, `commons-dbutils` 1.1, `commons-digester` 2.0, `xercesImpl` 2.7.1, `activation` 1.1 | none (steps 3 and 4) |
| Tests | TestNG 5.8 `jdk15`, JUnit 3.8.1, surefire 2.4.3; `h2` 1.4.200 (Plan 1, `hoodox-commons` tests) | **TestNG 7.12.0**, **surefire 3.6.1** (newest, checked 2026-12-09; runs TestNG through the JUnit Platform, so the `operon` tests are chosen by an include list in `operon/pom.xml` instead of the TestNG suite files, step 2); `h2` **2.5.252** (the 28 `hoodox-commons` tests pass on it, run 2026-12-08); plugin tests on **JUnit Jupiter 6.1.3** |
| Maven plugins | compiler 3.13.0 / 2.5.1, others Maven defaults | **compiler 3.16.0**, **resources 3.5.0**, **jar 3.5.1**, **install 3.2.0**, **deploy 3.2.0**, **clean 3.5.0**, **enforcer 3.7.0**, **versions 2.26.0** |
| Plugin module | `maven-plugin-api` 2.0, javadoc `@goal` tags, `plexus-utils` 1.5.15, harness 1.2 | **`maven-plugin-api` 3.10.2** (provided), **`maven-plugin-annotations` 3.16.0**, **`maven-plugin-plugin` 3.16.0**, **harness 3.5.1**, no plexus-utils |
| Deploy | `wagon-ssh` 2.5 extension, `scp://mavenrepo.hoodox.com` | removed (the server is gone; nothing deploys anywhere) |

Facts that correct the brief this plan was written from: `javax.xml.bind` is imported in **5 files** (19 import lines:
`CaseTypeManager.java`, `OpnmlJAXBHelper.java`, `OperonWopedMergeMojo.java`, `OpnmlJaxHelperTest.java`,
`WopedJaxbMergeHelperTest.java`); the plugin has **1** `org.codehaus.plexus` import (`OperonWopedMergeMojo.java:33`); and iBATIS's
`enhancementEnabled`/`cacheModelsEnabled` settings are inside an XML comment (`sql-map-config.xml:7-28`) and no `cglib` is on the
classpath, so bytecode enhancement is not in use and is not what forces the MyBatis move. The two Spring XML files are **test
resources** (`operon/src/test/resources/META-INF/`): hosts write their own; what a host must change in its own wiring goes into
the release note (step 7 and step 9).

### Decisions

- **OpenJDK distribution: Ubuntu's `openjdk-25-jdk` from apt** (standard archive of Ubuntu 24.04, candidate
  `25.0.5.1+2-1~24.04.1`, no extra repository; the installed JDK 21 is Ubuntu's OpenJDK build too). A future CI image can use
  Eclipse Temurin 25 (also OpenJDK); the build does not depend on which (this plan's 2026-12-08 checks ran on Temurin
  25.0.5.1 in a container).
- **Spring Framework 7.1.0, no Spring Boot.** Operon is a library: host applications start it with a `ClassPathXmlApplicationContext`
  over XML bean files (see `Operon.java:30-31`) and the engine looks beans up by name. Boot would add auto-configuration and its own
  runtime model, and change how hosts embed Operon, for nothing this code needs. Spring 7 is the current generation, runs on Java
  25, and is what `mybatis-spring` 4.x is built for. Moving the two Spring XML files to the current schema-based form is in scope.
- **MyBatis 3 (the user's choice), done together with Spring 7.** It cannot be done alone in either order: Spring removed its
  iBATIS support (`org.springframework.orm.ibatis`, used by `CaseSqlMapDao` and `SqlMapClientFactoryBean`) in Spring 4.0, and
  `mybatis-spring` 4.1.0 needs Spring 7. So step 9 swaps Spring, the mapper and the pool in one step, guarded by the
  `CaseDao` characterization test. What can move first (the XML syntax, same beans and proxies) moves in step 8 on the
  old Spring.
- **Room for a second database later (MyBatis `databaseId`); nothing for it is built here.** The mapper is one file,
  `CaseMapper.xml`, namespace `Case`, with no `databaseId` on any statement, and the DAO names statements only as `Case.<id>`.
  When loop #3 adds PostgreSQL beside MySQL, it registers a `DatabaseIdProvider` on the `SqlSessionFactoryBean` (MyBatis's
  `VendorDatabaseIdProvider` with properties such as `MySQL` → `mysql`, `PostgreSQL` → `postgres`) and adds, only for a statement
  that must differ, a second statement with the same `id` and `databaseId="postgres"`: MyBatis then runs that one on
  PostgreSQL and the shared statement on MySQL. The MySQL statements, the DAO's Java and the `CaseDao` interface stay as this plan
  leaves them; per-database Spring wiring (driver, URL, id generators) and SQL scripts sit beside MySQL's.
- **Logging: slf4j 2 with logback for tests.** Operon is a library, so it depends on `slf4j-api` only and leaves the backend to the
  host; tests use logback (slf4j's native backend, one jar, no bridge). log4j 1.2 and the `slf4j-log4j12` binding go.
- **JAXB: move to the `jakarta.xml.bind` namespace.** `javax.xml.bind` is the retired Java EE name; Spring 7 and every current
  runtime are Jakarta. Consumers that use the generated classes (`NetType`, `PnmlType`, ...) see the package of the annotations
  change, not the classes' own packages (`com.hoodox.operon.jaxb.*` stay).
- **Expressions: BeanShell `io.github.beanshell:bsh` 3.0.0 called directly (`bsh.Interpreter`); BSF 2.3.0, `bsh` 2.0b1 and
  `bsh-bsf` 1.2b7 removed. Decided by the user 2026-11-26 (Open question 1 option (b), then 2.1.1) and changed to 3.0.0 on
  2026-12-11 (Open question 4), as a deliberate exception to the no-behaviour-change rule limited to BeanShell 3.0.0's own
  differences from today (listed below as "Accepted differences on 3.0.0", D1-D16).** One class
  (`BsfExpressionEvaluator.java`) with two call sites (`WorkflowCoreEngineImpl.java:251, 288`) uses BSF only to reach BeanShell.
  Calling BeanShell directly keeps the expression language of every existing net unchanged, which `javax.script` would only wrap.
  How expressions are used today: the only expressions are `<guardExpression>` strings on out-arcs (free `xs:string` in
  `opnmlJAXB/xsd/operon-common.xsd:153` and `Operonml-v1.0.xsd:209`); every one in the repo's nets and examples is a bare
  variable name (`success`, `failure`, `failed`, `cancelled`, `updated`, `complete`, `incomplete`, `in_stock`, `out_of_stock`);
  the variables are the case attributes (`TriggerContext.getCaseAttributes()`, a `HashMap`), set by actions to `Boolean` values
  (e.g. `CheckCreditCardAction.java:26-31`); the result is mapped to `int` (`null` → 0, `Number` → `intValue()`, `Boolean` → 1/0,
  anything else → `EvaluationException`), and the engine takes the arc when it is 1.
  Candidates (re-checked 2026-11-26 against Maven Central `maven-metadata.xml`, the jars' POMs, OSV.dev, the GitHub advisory
  database, NVD and the `beanshell/beanshell` GitHub releases; the last row added 2026-12-08):

  | Coordinates | Newest | Status / activity | Known advisories | Java, licence |
  |---|---|---|---|---|
  | `bsh:bsh` (today) | 2.0b1 | 2003-era beta | CVE-2016-2510 range is "before 2.0b6" (OSV/GHSA map it only to `org.apache-extras` coordinates) | class files Java 1.2; POM has no licence |
  | `org.beanshell:bsh` | 2.0b5 | beta, metadata last updated 2012 | same CVE range | LGPL (POM) |
  | `org.apache-extras.beanshell:bsh` | 2.0b6 | beta, security-only release 2016-02, metadata last updated 2016-02-18 | none for 2.0b6 (fixes CVE-2016-2510) | class files Java 5; Apache-2.0 |
  | `io.github.beanshell:bsh` | **2.1.1** (stable) | final 2.x release (GitHub 2022-12-02; file on Central dated 2026-09-24): 2.0b6 plus backports, "no other work will be done on the 2.x branch" | none (OSV, GHSA, NVD) | class files Java 6; Apache-2.0 |
  | `io.github.beanshell:bsh` | 3.0.0RC3 | release candidate 2026-11-05 (b1 2026-09-23, RC1 10-12, RC2 10-20) | none (OSV, GHSA, NVD) | Java 8+, "tested on Java 8 through 25"; Apache-2.0 |
  | `io.github.beanshell:bsh` | **3.0.0 (chosen)** | **final, released 2026-12-03**; Central `maven-metadata.xml` `latest`/`release` 3.0.0 (re-checked 2026-12-11); jar SHA-1 `362b8ea61dffa3acfdd11be0f1e1f5d996b074c8`, POM SHA-1 `a9e2a31d69d116f5e9106d72b83589328d0cf7f8` (both equal to Central's `.sha1` files) | none (OSV.dev and the GitHub advisory database queried 2026-12-11) | class files Java 8 (major 52), runs on OpenJDK 25.0.5.1 with no warning; Apache-2.0 (POM, manifest); bundles a renamed copy of ASM 9.10.1 (`bsh.org.objectweb.asm`, BSD-3-Clause notice in `META-INF/licenses/ASM-LICENSE.txt`); no compile or runtime dependency (the POM's only dependencies are test-scoped; its one profile adds none) |

  There is no `org.beanshell:beanshell` or `bsh-core` artifact and no 2.1.x outside `io.github.beanshell` (2.1.1 is its only 2.x).
  NVD's other BeanShell CVEs (CVE-2017-5586, CVE-2021-31599, CVE-2022-26111, CVE-2023-40313, CVE-2025-34039) are about products
  that expose a BeanShell interpreter or servlet to users, not about the library; Operon's guard expressions come from the net
  files the host deploys, so the same rule applies to it: net files must be trusted (a guard expression can run any Java).
  **Tested 2026-11-26**, jars from Maven Central (SHA-1 checked), harness outside the repo: 84 cases (the 29 repo cases — each
  guard name true, false and unset, plus the `CheckCreditCardAction` pair and empty attributes — and 55 plausible user
  expressions: arithmetic, comparisons, `&&`/`!`/ternary, `Long`/`Double` truncation, string methods, map/list calls, statements,
  `return`, syntax errors, undefined variables, `/ 0`, a `null`-valued attribute), run through today's BSF path and through the
  planned `bsh.Interpreter` path on 2.0b1, 2.0b6, 2.1.1 and 3.0.0RC3, each on OpenJDK 21.0.13 and on Eclipse Temurin 25.0.5
  (container, no network). Results: Java 21 and 25 gave identical output for every version; all 29 repo cases give the same
  result as today on every candidate; every error is still a `bsh.EvalError` (parse errors are `ParseException`, script
  exceptions `TargetError`, both subclasses), so it still becomes `EvaluationException`. Three differences from today, the same
  on 2.0b6, 2.1.1 and 3.0.0RC3: (1) `status == "APPROVED"` with a `String` attribute is 1 (today 0); (2) a method on a JDK object
  whose class is not public, e.g. `Collections.unmodifiableMap(..).get("k")`, now works (today an `EvaluationException`);
  (3) a `null`-valued attribute reads as `null` → 0 (today `declareBean(id, value, value.getClass())` throws an uncaught
  `NullPointerException`). 3.0.0RC3 also parses lambdas (still an `EvaluationException` here, as a lambda is not a number).
  **Can today's behaviour be kept? (re-review 2026-11-26, from the same test output, re-compared):**
  - Today's own path (BSF 2.3.0 + `bsh` 2.0b1 + `bsh-bsf` 1.2b7) gives identical results on Java 21 and Java 25 for all 84 cases,
    so keeping it is a working option on the new JDK.
  - Difference (3) is Operon's own code, not the library: `_declare` calls `value.getClass()` before handing the value over.
    The port keeps that existing call (`value.getClass();` then `interpreter.set(id, value)`), so a `null` attribute still
    throws the same uncaught `NullPointerException` on 2.1.1.
  - Differences (1) and (2) are BeanShell's own semantics and appear on every newer version tested (2.0b6, 2.1.1, 3.0.0RC3);
    no setting or wrapper in Operon changes how BeanShell evaluates `==` or resolves a method.
  - Also changed on every newer version, including `bsh.Interpreter` on 2.0b1 itself: the text of the error.
    `EvaluationException`'s message embeds `e.getMessage()` (`BsfExpressionEvaluator.java:65`), today
    `BeanShell script error: Parse error at line 1, column 14. Encountered: and BSF info: Operon ...`, on 2.1.1
    `In file: inline evaluation of: ``amount > 100 and flag;'' Encountered "and" ...`. Only BSF produces today's text.
  - So **on 2.1.1 today's behaviour cannot be fully kept.** The only tested way to keep it exactly was to keep today's three
    jars (2.0b1 is inside the CVE-2016-2510 range).

  **History: the user's first decision (2026-11-26) was 2.1.1** (built as step 7 on 2026-12-09, with differences D1-D5 of
  2.1.1 pinned by tests `d1`-`d5` and named in the README). **On 2026-12-11 the user chose 3.0.0 final instead (Open
  question 4).** The 2.1.1-only difference "`==` between two separate Boolean objects" (2.1.1's D5) does not exist on 3.0.0:
  3.0.0 gives today's result for `==` there; 3.0.0's own differences replace the 2.1.1 list.

  **How the 3.0.0 differences were found (owning-team re-review, 2026-12-11).** A harness outside the repo called
  `new BsfExpressionEvaluator(attributes).eval(expression)` exactly as `WorkflowCoreEngineImpl.java:254, 291` do (one new
  evaluator per out-arc evaluation; result mapped by the evaluator to `int`; the engine takes the arc on 1) on 631 cases, and
  compared, case by case, the `int` result or the exception type, error code and message: **today** = `master` at `cb1e300`
  built in a scratch folder (BSF 2.3.0 + `bsh` 2.0b1 + `bsh-bsf` 1.2b7) on OpenJDK 21 and again on OpenJDK 25 (identical
  apart from an object hash in one message), against **3.0.0** = this branch's evaluator with `bsh` 3.0.0 on OpenJDK 25 (and
  2.1.1 on OpenJDK 25 for reference). Categories: every repo guard (9 names x true / false / unset / empty attributes /
  surrounded by the net files' newlines and tabs / a `new Boolean(..)` value; the `CheckCreditCardAction` pairs; a `null` map;
  a `null` attribute), 13 common guard shapes on two Boolean attributes in all four combinations (52 cases) (`&&`, `||`, `!`, `== true`,
  `!= false`, `(..)`, `?:`, `==`/`!=` between them and with `Boolean.TRUE`, `.equals`, `.booleanValue()`), booleans, strings,
  numbers of mixed types (`Integer`, `Long`, `Double`, `Float`, `Short`, `Byte`, `BigDecimal`, `BigInteger`, `Character`),
  null / `void` / missing names, method calls (static, varargs, non-public JDK classes, lambdas, streams), maps (`get`, field
  form, brackets, braces, missing keys, `null` values), field access on objects and enums, casts, ternary and its operand types,
  short-circuit, bit operators on numbers and booleans, implicit conversions, assignment narrowing and compound assignment,
  integer overflow (`+`, `*`, `<<`, `>>>`, `long`), division and remainder by zero (whole and decimal), string `+`, `equals`
  vs `==`/`!=` (literals, run-time strings, concatenations, separate wrapper objects of every kind, deserialized Booleans),
  `instanceof`, boxed values, statements, scope, `switch`, new syntax, syntax errors, results that are not numbers, and the
  MIGRATION.md / CHANGES.md candidates of BeanShell 3.0.0. Results: **450 cases identical**, **63 differ only in the message
  text** (D3), **118 differ in result or exception type**, all grouped below; **every repo guard and every common guard shape
  above gives today's result**. The proposed test methods below were then run in a scratch copy of this branch on 3.0.0
  (36 tests in the class, all pass).

  **Other facts checked for 3.0.0 (2026-12-11).** *API:* `BsfExpressionEvaluator.java` compiles and runs unchanged:
  `new Interpreter()`, `Object eval(String) throws EvalError` and `void set(String, Object) throws EvalError` have the same
  signatures, `EvalError` is still a checked `Exception`, and parse errors and script exceptions are still `EvalError`
  subclasses, so they still become `EvaluationException`. *Threads and speed:* the engine builds one evaluator (one
  `Interpreter`) per guard evaluation and never shares it, which is the use BeanShell 3.0.0 documents as supported (one
  `Interpreter` per thread); 16 threads x 6,000 evaluations each gave 0 wrong results on today's code, 2.1.1 and 3.0.0; time per
  evaluation including a new evaluator with 5 attributes: today 129 µs (OpenJDK 21), 2.1.1 25 µs, 3.0.0 28 µs (bare name) and
  41 µs (`amount > 100 && status.equals("APPROVED")`, today 174 µs); 40,000 evaluations ran in a 32 MB heap. *Java 25:* no
  warning on standard error. *Dependencies:* none brought (`dependency:tree` shows only `io.github.beanshell:bsh:jar:3.0.0:compile`
  for `bsh|bsf`); the versions report then shows no newer dependency for `operon`. *Licence:* Apache-2.0, plus ASM's BSD-3-Clause
  notice for the renamed copy inside the jar. *Test class path:* Surefire 3.6.1's TestNG engine still puts `bsh` 2.0b6 and
  `jcommander` 1.72 on the provider class path, after the project's jars (`bsh-3.0.0.jar` is third on the test class path), so
  every class BeanShell 3.0.0 has is loaded from 3.0.0; the expression test's own class loader is built from `java.class.path`,
  which lists the 37 test class path entries without 2.0b6, so it sees only 3.0.0 (shown by the run: `d3` gets 3.0.0's message).

  **Accepted differences on 3.0.0 (user, 2026-12-11)** — BeanShell 3.0.0's own results compared with today's (bsh 2.0b1
  through BSF 2.3.0). Each is pinned by the characterization test method of the same number (step 7) and named in the README
  release notes (item in brackets). "Previously working" means today's guard gives a result (a number, so an arc is taken or
  not) and 3.0.0 gives another result or an `EvaluationException`; such a guard can change which arc is taken.

  | | Difference | Example (attributes) | Today | 3.0.0 | Kind |
  |---|---|---|---|---|---|
  | D1 | `==`/`!=` between strings: literals are one shared object | `status == "APPROVED"` (`status` = the Java literal `"APPROVED"`) | 0 | 1 | previously working, other answer [1] |
  | D2 | methods of non-public JDK classes | `Collections.unmodifiableMap(m).get("k")` (`m` = {k → 7}) | `EvaluationException` | 7 | failing now works [12] |
  | D3 | the BeanShell part of every error message | `amount > 100 and flag` | text after the prefix: `BeanShell script error: Parse error at line 1, column 14.  Encountered: and BSF info: Operon at line: 0 column: columnNo` | text after the prefix: `Unable to parse code syntax. Encountered: and at line 1, column 14 in: inline evaluation of: ` followed by the expression in backquotes | same exception, code and prefix [19] |
  | D4 | `&`, `\|`, `^`, `&=` between booleans; `!=` between equal literal strings | `flag & true`; `(amount > 1) \| off`; `true ^ true`; `s != "x"` (`s` = `"x"`) | `EvaluationException` x3; 1 | 1; 1; 0; 0 | failing now works [13]; `!=` previously working, other answer [1] |
  | D5 | `!=` between two separate wrapper objects with the same value (`Boolean`, `Integer`, `Long`, `Double`, also `Integer` vs `Long`) | `a != Boolean.TRUE` (`a` = `new Boolean(true)` or a deserialized `true`); `a != b` (two `new Integer(1000)`) | 0; 0 | 1; 1 | previously working, other answer [2]; `==` between them stays 0 |
  | D6 | strings built with `+` inside the guard are shared too | `status + "x" == "APPROVEDx"`; `("" + amount) == "150"`; `status + "x" != "APPROVEDx"` | 0; 0; 1 | 1; 1; 0 | previously working, other answer [1] |
  | D7 | whole-number overflow no longer wraps (an `int` result that does not fit continues as `long`, a `long` as `BigInteger`) | `m + 1 > 0` (`m` = `Integer.MAX_VALUE`); `150 * 1000000000 > 0`; `(1 << 31) < 0`; `Long.MAX_VALUE + 1 < 0` | 0; 0; 1; 1 | 1; 1; 0; 0 | previously working, other answer [3]; the overflowing value itself (`m + 1`) still maps to the same `int` |
  | D8 | `>>>` on a negative `int` (follows from D7) | `n >>> 28` (`n` = -5); `-5 >>> 28` | 15; 15 | -1; -1 | previously working, other answer [4] |
  | D9 | a `double` divided by zero | `ratio / 0` (`ratio` = 2.7); `ratio / 0 > 1`; `amount / 0.0`; `Double.isInfinite(ratio / 0)` | 2147483647 (Infinity); 1; 2147483647; 1 | `EvaluationException` (`Double cannot be cast to BigDecimal`) each | previously working, now fails [5]; `float` / 0, `0.0 / 0.0` and `5.0 % 0` unchanged |
  | D10 | a number stored in a typed variable must fit; compound assignment narrows | `int x = 3.7; x`; `byte b = 300; b`; `int y = big; y` (`big` = 5000000000L); `arr[1.7]`; `int y = m + 1; y` — and `int x = 5; x += 2.5; x`; `byte b = 100; b += 200; b`; `int x = 4; x = x / 2.0; x` | 3; 44; 705032704; `arr[1]`; -2147483648 — and `EvaluationException` x3 | `EvaluationException` x5 — and 7; 44; 2 | previously working, now fails [6]; failing now works [17] |
  | D11 | an undefined name inside string `+` | `("a" + missing).equals("avoid")`; `("a" + missing).length()` | 1; 5 | `EvaluationException` | previously working, now fails [7] |
  | D12 | map entries read like fields / with brackets; a missing key reads as `void` | `m.total`; `m.total > 40`; `m["total"]`; `m.nokey == void` — and `m{"nokey"} == null` | `EvaluationException` x4 — and 1 | 50; 1; 50; 1 — and 0 | failing now works [14]; `m{..} == null` previously working, other answer [8] |
  | D13 | a guard's own primitive values are numbers | `int k = 1; k instanceof Number`; `x = 1; x instanceof Number`; `int k = 1; k.getClass().isPrimitive()`; `int k = 1; k.getValue()` | 0; 0; 0; 1 | 1; 1; 1; `EvaluationException` | previously working, other answer or fails [9] |
  | D14 | a name first set inside `{ }` ends with the block; `switch` on `null` | `{ y = 5; } y == void`; `x = null; r = 0; switch (x) { default: r = 7; } r` | 0; 7 | 1; `EvaluationException` | previously working, other answer or fails [10] |
  | D15 | a missing (`null`) guard expression (an XOR-split out-arc whose Operon `<toolspecific>` has no `<guardExpression>`; the XSD allows it, `operon-common.xsd:153`) | `eval(null)` | `EvaluationException` ("BeanShell expression must be a string", from BSF's BeanShell engine) | uncaught `NullPointerException` from `Interpreter.eval` | fails differently [11] (also on 2.1.1; not listed before this re-review) |
  | D16 | expressions that fail today and now give a result | `Arrays.asList(1, 2).size()`; `String.format("%d", amount).length()`; `String.join(",", "a", "b").length()`; `bd > 10`, `bd + 1` (`bd` = `BigDecimal` 10.5); `1_000 > 999`; `0b101`; `-9223372036854775808L < 0`; `l[0]`; `("ab" * 3).length()`; `x = null; (x ?: 5)`; `l.empty()`; `List<String> x = new ArrayList<>(); x.size()`; `((java.util.function.Supplier) () -> 1).get()`; `a = {1, 2, 3}; a.length`; `class Q { int v = 3; } new Q().v` | `EvaluationException` each | 2; 3; 3; 1, 11; 1; 5; 1; 1; 6; 5; 0; 0; 1; 3; 3 | failing now works [15], [16], [18] (varargs, the `-9223372036854775808L` literal and `"""` text also on 2.1.1, not listed before) |

  Not differences (same result today and on 3.0.0, checked): every repo guard; the common Boolean guard shapes above;
  `==` between a string attribute made at run time (`new String("APPROVED")`, text from a database or form) and a literal (0);
  `==` between separate wrapper objects (0); `a == Boolean.TRUE` with `a` = `new Boolean(true)` (0, the 2.1.1-only D5);
  `.equals`; `amount / 0` and `% 0` on whole numbers (`EvaluationException`); `?:` and `if` on a non-Boolean
  (`EvaluationException`); a missing name alone (0) and in arithmetic or `!`/`&&`/`||` (`EvaluationException`); `float`
  arithmetic; `Long` and `Double` results cut with `intValue()`; `null` and empty expressions (0); a `String`, `Character`
  or other object result (`EvaluationException`).

  **Not a difference, kept as today:** a `null`-valued attribute. That is Operon's own code, not BeanShell's: today's
  `_declare` calls `value.getClass()` (`BsfExpressionEvaluator.java:105` on this branch) before BeanShell sees the value, which
  throws an uncaught `NullPointerException` from the constructor. The port keeps that same call, so the `NullPointerException`
  stays (without it the value would read as `null` → 0). Nothing else is added: no wrapper or setting tries to undo D1-D16
  (D15 included: today's message came from BSF's BeanShell engine, which is removed; checking for `null` in Operon would
  recreate that engine's behaviour).

  **Why 3.0.0 (user, 2026-12-11):** the final release of the maintained line (the 2.x line gets no further work), with no
  known advisory, Java 8 class files tested by BeanShell on Java 8 through 25, and no dependency. The user was told before
  choosing that a map read like a field now works, that some implicit conversions and a missing name in string concatenation
  now fail, and that error messages read differently; the full list above is this re-review's.
- **Pool: HikariCP**, Spring's default pool, a drop-in `DataSource` bean, left at its own and the driver's defaults (auto-commit
  on and the server's default isolation, `REPEATABLE-READ` on MySQL, as with commons-dbcp today; no `transactionIsolation`,
  `autoCommit` or `readOnly` property). Its pool size and wait time differ from commons-dbcp 1.2.1's defaults; that matters
  only when many transactions compete for connections, which this effort does not pursue (user, 2026-11-27).
- **Tests stay on TestNG** (7.12.0): all real tests are TestNG; `AppTest` (JUnit 3, `assertTrue(true)`) is deleted. Only the Maven
  plugin's harness test uses JUnit Jupiter. Surefire 3.6.1 runs both through the JUnit Platform; which `operon` tests run is set
  by an include list in `operon/pom.xml` (*Code changes per step*, step 2), not by TestNG suite files.

### What the check showed (MyBatis 3 against iBATIS 2, on MySQL 9.7, 2026-12-08)

Done while re-planning, in a scratch copy of `origin/master` (`cb1e300`), against the MySQL 9.7.4 service of `compose.mysql.yaml`
reset before each run; nothing in the repo changed. One driver program, compiled against each side, called **all 33 `CaseDao`
methods** through the real `caseDao` bean the way the engine fills its value objects, inside `TransactionTemplate`
transactions on the real `transactionManager`, then printed every value-object getter (value and Java type) and every row of
the 13 tables:

- *Today*: `master` as built (Spring 2.5.6, iBATIS 2.3.4, commons-dbcp, `CaseSqlMapDao`, `Case.xml`), on OpenJDK 21.
- *After*: Spring 7.1.0, MyBatis 3.6.0, `mybatis-spring` 4.1.0, HikariCP 7.1.0, the converted `CaseMapper.xml`,
  `mybatis-config.xml` and `CaseMyBatisDao` exactly as in the step 9 snippets below, and the step 9 Spring XML; on OpenJDK 21,
  and again compiled with `--release 25` and run on Temurin 25.0.5.1 (class files major version 69).

What it covered: one engine-like transaction creating 4 cases (a root with a past expiry, two subcases, a second root), 13 work
items interleaved across the cases with every status, start-up flag, trigger time and timeout the finders select on, 3 tokens
with place references, 5 token-enabled-task rows (NULL date), 4 timer rows (NULL dates), 1 case timer and 12 audit rows (so each
id generator fetched a second block of 10 inside the transaction, after InnoDB rows were written); a transaction rolled back
after taking a case id and a work-item id; every finder (including cron texts in another letter case, with a trailing space and
with a leading space); the three lock-versioned updates with the right and with a stale version; the same select twice in one
transaction after changing the first result in Java; a duplicate key, a NULL in a `NOT NULL` column, a too-long text and text
outside Latin-1.

Result: **identical output** on both sides (and Java 25 identical to Java 21), apart from:
1. The DAO class name.
2. The **message text** of the Spring `DataAccessException`s (duplicate key, NULL, too long, the known unknown-column error of
   `findTokenPlaceRefByCaseId`). Same exception types, same root `SQLException`, SQL state and error code; the wording around it is
   iBATIS's today (`SqlMapClient operation; SQL []; --- The error occurred in .../Case.xml ...`) and MyBatis's after (`### Error
   updating database. Cause: ... ### The error may exist in ... CaseMapper.xml ...`). It cannot be kept once iBATIS is gone (the
   user's MyBatis decision); no adapter rebuilds it. Recorded in the release note.
3. A **duplicate key** is `org.springframework.dao.DuplicateKeyException` on Spring 7 (today the base class
   `DataIntegrityViolationException`; `DuplicateKeyException` did not exist in Spring 2.5). It is a subclass, so every
   `catch (DataIntegrityViolationException e)` behaves as before; only code comparing the exact class sees it. The engine never
   catches data-access exceptions (they reach the host). Recorded in the release note; nothing undoes it.

Two settings were shown to matter, so step 9 sets them explicitly:
- `localCacheScope` `STATEMENT`. With MyBatis's default (`SESSION`), the second identical select in one transaction returned the
  **same Java object**, carrying the change the caller had made in memory (`mutatedInJava`) instead of the database value
  (`open`); iBATIS returns a new object read from the database. With `STATEMENT` MyBatis does the same as iBATIS.
- The id generators' `useNewConnection` = `false`. Spring 5.0 changed `MySQLMaxValueIncrementer`'s default to `true` (checked in
  the Spring 7.1.0 class: the constructor sets it to `true`), which takes ids on a separate auto-committed connection. Spring
  2.5.6 uses the caller's transaction-bound connection, which is why #0 had to turn GTID consistency off. With `true` the stored
  ids and rows were the same in this check (the sequence tables are MyISAM, so an id is never given back either way), but each
  block of ids would hold a second pool connection; `false` keeps today's connection use exactly.

The other three settings (`autoMappingBehavior` `NONE`, `callSettersOnNulls` `true`, `jdbcTypeForNull` `OTHER`) gave the same
output with or without them (every column is mapped, the `NOT NULL` columns never read as NULL, and Connector/J accepts a NULL
of type `OTHER`); they are kept as written because they state iBATIS 2's behaviour and cost nothing.

### Code changes per step (before/after)

**Step 2, `parent-pom/pom.xml:55-60`** (as left by Plan 1) — *Before:*

```xml
				<artifactId>maven-compiler-plugin</artifactId>
				<version>3.13.0</version>
				<configuration>
					<source>1.8</source>
					<target>1.8</target>
				</configuration>
```

*After:*

```xml
				<artifactId>maven-compiler-plugin</artifactId>
				<version>3.16.0</version>
				<configuration>
					<release>25</release>
				</configuration>
```

`opnmlJAXB/pom.xml:16` (the `maven-compiler-plugin.version` property, 2.5.1) and `:26-35` (its `pluginManagement` pin, which
cannot do `release`) are deleted.

**Step 2, Surefire 3.6.1 and how the tests are chosen** (re-reviewed 2026-12-09). Surefire 3.6.x has one provider for every
test framework: TestNG tests run on the JUnit Platform through the TestNG engine (`org.junit.support:testng-engine` 1.1.0,
which Surefire adds by itself when TestNG is on the test class path; it needs TestNG 6.14.3 or newer, this plan uses 7.12.0).
The JUnit Platform cannot read TestNG suite files, and 3.6.1 fails the build when `suiteXmlFiles` is set (Surefire's
*What's new in 3.6.x* page: use `groups`, `includes`/`excludes` or a JUnit Platform suite class instead). So the two suite files
`operon/src/test/resources/testng.xml` and `testng-db.xml` are replaced by an **explicit include list** in `operon/pom.xml`:
the 6 classes of `testng.xml` in the normal build, and the 2 classes of `testng-db.xml` appended to that list by the `db-tests`
profile. No test file changes, and no TestNG group is added.

Why an explicit list and not Surefire's default includes or groups: the default includes (`**/Test*.java`, `**/*Test.java`,
`**/*Tests.java`, `**/*TestCase.java`) would also pick up `CaseDaoCharacterizationTest` and `WorkflowEngineTest` in the normal
build (they need the database), and the helper classes `OperonBaseTest`, `TestResource` and `TestResourceManager`; groups would
mean editing every test class. With `<includes>` set, only the listed classes run. `hoodox-commons` (no suite file; its 3 TestNG
classes are found by the default includes, as today) and the plugin module (JUnit Jupiter, already on the JUnit Platform with
3.5.6) need no change beyond the version.

`parent-pom/pom.xml:45-46` (as left by steps 0-11) — *Before:*

```xml
					<artifactId>maven-surefire-plugin</artifactId>
					<version>3.5.6</version>
```

*After:*

```xml
					<artifactId>maven-surefire-plugin</artifactId>
					<version>3.6.1</version>
```

`operon/pom.xml:156-160` (as left by steps 0-11) — *Before:*

```xml
					<!-- known baseline failures, see the plan's "Test results today" -->
					<testFailureIgnore>true</testFailureIgnore>
					<suiteXmlFiles>
						<suiteXmlFile>${basedir}/src/test/resources/testng.xml</suiteXmlFile>
					</suiteXmlFiles>
```

*After* (`testFailureIgnore` stays: the baseline failures must not stop the build):

```xml
					<!-- known baseline failures, see the plan's "Test results today" -->
					<testFailureIgnore>true</testFailureIgnore>
					<!-- the tests that run in every build; surefire 3.6 cannot read TestNG suite files -->
					<includes>
						<include>com/hoodox/operon/helper/jaxb/OpnmlJaxHelperTest.java</include>
						<include>com/hoodox/operon/wfnet/CaseTypeManagerTest.java</include>
						<include>com/hoodox/operon/helper/bsf/BsfExpressionEvaluatorCharacterizationTest.java</include>
						<include>com/hoodox/operon/quartz/QuartzSchedulingCharacterizationTest.java</include>
						<include>com/hoodox/operon/helper/jaxb/JaxbRoundTripCharacterizationTest.java</include>
						<include>com/hoodox/operon/helper/jaxb/WopedJaxbMergeHelperTest.java</include>
					</includes>
```

`operon/pom.xml:174-177` (the `db-tests` profile) — *Before:*

```xml
							<suiteXmlFiles combine.self="override">
								<suiteXmlFile>${basedir}/src/test/resources/testng.xml</suiteXmlFile>
								<suiteXmlFile>${basedir}/src/test/resources/testng-db.xml</suiteXmlFile>
							</suiteXmlFiles>
```

*After* (`combine.children="append"` adds the two classes to the list above instead of replacing it):

```xml
							<!-- adds the tests that need the MySQL database to the list above -->
							<includes combine.children="append">
								<include>com/hoodox/operon/persistence/CaseDaoCharacterizationTest.java</include>
								<include>com/hoodox/operon/workflow/WorkflowEngineTest.java</include>
							</includes>
```

`operon/src/test/resources/testng.xml` and `operon/src/test/resources/testng-db.xml` are deleted (nothing else refers to them).

What changes in the reports, and what does not (checked 2026-12-09, below):
- **Same tests, same results.** Each build runs exactly the same test methods as with 3.5.6, and each passes or fails as
  before, with the same exception type (normal build: hoodox-commons 28, operon 59, plugin 1; `-Pdb-tests`: operon 85).
- **Failures and errors are counted apart.** The TestNG provider of 3.5.x counted every failed test as a *failure*; the JUnit
  Platform counts a failed assertion as a *failure* and any other exception as an *error*. So the 2 baseline failures show as
  `Failures: 1, Errors: 1` (`OpnmlJaxHelperTest.testCleanupWoped_OR_Split_forOperon` is an `AssertionError`;
  `CaseTypeManagerTest.testLoadCaseTypeManager` a `ClassCastException`), and with `-Pdb-tests` the 7 show as
  `Failures: 1, Errors: 6` (the 5 `WorkflowEngineTest` tests end in a `BaseSystemException` caused by the `ClassCastException`).
  The `.txt` report marks those tests `<<< ERROR!` instead of `<<< FAILURE!`.
- **One report per class.** `surefire-reports/TestSuite.txt` and `TEST-TestSuite.xml` are gone; each class has
  `<class name>.txt` and `TEST-<class name>.xml`. TestNG's own HTML/XML reports (`testng-results.xml`, `index.html`,
  `emailable-report.html`, `testng-failed.xml`) are no longer written; nothing in this plan reads them.
- **Data-provider runs are named differently.** The 12 runs of `JaxbRoundTripCharacterizationTest.roundTripGivesTheSameDocument`
  are reported as `roundTripGivesTheSameDocument(java.lang.String, java.lang.String)[0]` ... `[11]` instead of
  `roundTripGivesTheSameDocument[<file>, <package>](1)` ... `(12)`; the data provider is a fixed array, so run `[i]` is the
  same file as run `(i+1)`.
- **Class order** is not fixed by a suite file any more. The results do not depend on it: `CaseDaoCharacterizationTest` empties
  the `operon_*` tables before and after it runs, `WorkflowEngineTest` stops while building the engine, and the other classes do
  not use the database (checked with Surefire's default order and with `-Dsurefire.runOrder=reversealphabetical`: same results).
- **Test JVM class path.** Surefire adds the TestNG engine with its own dependencies after the project's jars: besides the JUnit
  Platform 1.14.4 jars it brings `jcommander` 1.72 and `org.apache-extras.beanshell:bsh` 2.0b6 (dependencies of the TestNG
  6.14.3 the engine is built against; Surefire drops that TestNG jar but keeps the other two). They are in the test JVM only,
  never in a jar Operon ships or in `dependency:tree`, and they come *after* the project's `bsh` (3.0.0 since 2026-12-11; the
  test class path has `bsh-3.0.0.jar` third), so every BeanShell class 3.0.0 has is loaded from 3.0.0. The 30 class files only
  2.0b6 has (`bsh.ClassGeneratorImpl`, `bsh.ReflectManager`, `bsh.reflect.*`, `bsh.collection.*`, `bsh.BshIterator`,
  `bsh.XThis`, `bsh.Remote`, `bsh.BSHFormalComment`, the servlet, BSF-engine, HTTP-server and applet classes, old ASM
  classes, and inner classes of shared classes) and the two scripts only it has (`bsh/commands/server.bsh`,
  `bsh/servlet/getVersion.bsh`) are not named anywhere in 3.0.0's class files (checked 2026-12-11), so they are never loaded
  unless a guard calls the removed `server()` command; the expression test's 3.0.0 results (`d3`'s message) prove 3.0.0 is what
  runs. The expression test's own class
  loader (it skips class path entries whose file name starts with `testng` or `surefire`) works unchanged: it now also skips
  `testng-engine-1.1.0.jar`, and the JUnit Platform jars it keeps are harmless. Declaring the engine as a Surefire plugin
  dependency to drop those two jars does not work (3.6.1 then finds no engine); declaring it as a project test dependency does,
  but brings JUnit Platform 1.7.2 instead, so this plan leaves Surefire's default.

**Step 5, `opnmlJAXB/xsd/operonml_binding.xjb:1`** (same for `OperonRegistry_binding.xjb:1`) — *Before:*

```xml
<jxb:bindings version="1.0" xmlns:jxb="http://java.sun.com/xml/ns/jaxb" xmlns:xs="http://www.w3.org/2001/XMLSchema">
```

*After:*

```xml
<jxb:bindings version="3.0" xmlns:jxb="https://jakarta.ee/xml/ns/jaxb" xmlns:xs="http://www.w3.org/2001/XMLSchema">
```

**Step 5, `opnmlJAXB/xsd/pnml-operon.xsd:8-9`** (root element; Plan 1 step 8 moved the `globalBindings` with
`<jxb:serializable uid="888"/>` into this file, `:42-44`, because xjc 2.1.13 lost it on most clone folders) — *Before:*

```xml
	elementFormDefault="qualified"
	xmlns:jxb="http://java.sun.com/xml/ns/jaxb" jxb:version="2.0">
```

*After:*

```xml
	elementFormDefault="qualified"
	xmlns:jxb="https://jakarta.ee/xml/ns/jaxb" jxb:version="3.0">
```

The `jxb:globalBindings` block inside the schema's `xs:appinfo` stays as it is (same prefix). Left in the old namespace, xjc
4.0.9 still applies it but warns "JAXB 2.x customization namespace updated"; with the line above, no warning (checked
2026-11-26). Keep it inline even though xjc 4.0.9 keeps schema files in a `LinkedHashMap` and would also honour it in the
`.xjb`: no reason to move it twice.

**Step 5, `opnmlJAXB/pom.xml` (new `opnml` execution)** — carry over Plan 1's catalog (today `:112`), so xjc keeps reading the
local `opnmlJAXB/xsd/xml.xsd` instead of `www.w3.org`:

```xml
								<catalog>${basedir}/xsd/catalog.xml</catalog>
```

Checked 2026-11-26 with `jaxb2-maven-plugin` 4.3.0 (xjc 4.0.9; 4.3.1 uses the same xjc) on a scratch copy and xjc's HTTP sent
to a non-existent proxy: with it, `BUILD SUCCESS`; without it, `src-resolve: Cannot resolve the name 'xml:lang'`
(`woped-common.xsd:365`).

**Step 5, `CaseTypeManager.java:16-18`** (same pattern in the other 4 files) — *Before:*

```java
import javax.xml.bind.JAXBContext;
import javax.xml.bind.JAXBException;
import javax.xml.bind.Unmarshaller;
```

*After:*

```java
import jakarta.xml.bind.JAXBContext;
import jakarta.xml.bind.JAXBException;
import jakarta.xml.bind.Unmarshaller;
```

**Step 6, `WorkflowCoreEngineImpl.java:1294-1300`** (Quartz 1 constructors; the same change at `:1342-1355`, `:1741-1745`,
`:1801-1808`, `:2416-2424`, and `deleteJob(id, groupName)` at `:1874`) — *Before:*

```java
		JobDetail jobDetail = new JobDetail(id, groupName,FinishActivityJob.class);
...
		Trigger trigger = new SimpleTrigger(id, groupName);
```

*After:*

```java
		JobDetail jobDetail = JobBuilder.newJob(FinishActivityJob.class).withIdentity(id, groupName).build();
...
		Trigger trigger = TriggerBuilder.newTrigger().withIdentity(id, groupName).startNow().build();
```

Cron triggers become `TriggerBuilder.newTrigger().withIdentity(id, groupName).withSchedule(CronScheduleBuilder.cronSchedule(expr))`,
timed ones `.startAt(startTime)`, and `sched.deleteJob(new JobKey(id, groupName))`. In the jobs,
`context.getJobDetail().getName()` (`StartWorkItemJob.java:36`, `FinishActivityJob.java:38, 43`) becomes
`context.getJobDetail().getKey().getName()`; `JobDataMap` access (`ExpireCaseJob.java:28` etc.) and `(CronTrigger) context.getTrigger()`
(`MonitorActivityJob.java:27`, `TriggerExpireCasesOrStartWorkItemsJob.java:36`) stay, `CronTrigger` being an interface now.
Checked 2026-12-08: for the net texts `0  0 12 ? * mon-sun`, `0 0/5 * ? * Mon-Sun` and `0 0 12 ? * MON-SUN ` (trailing space),
Quartz 2.5.2's `CronTrigger.getCronExpression()` returns exactly what Quartz 1.8.6's does (letters upper-cased, spaces kept:
`0  0 12 ? * MON-SUN`, `0 0/5 * ? * MON-SUN`, `0 0 12 ? * MON-SUN `), the key name is the net's own text, and the misfire
instruction is 0 ("smart") on both. The timer job passes that text to `_triggerExpiredCasesOrStartDueWorkItems`
(`TriggerExpireCasesOrStartWorkItemsJob.java:41`), and the cron lookups compare it in MySQL's `latin1_swedish_ci` (letter case and
trailing spaces ignored, as #0 recorded), so the timers find the same rows.

**Step 7 again, for BeanShell 3.0.0 (user's decision 2026-12-11)** — one more commit on top of the branch, where step 7 was
first built for 2.1.1 (`b6b2a87` and earlier; the BSF → `bsh.Interpreter` port below is already done). Three files change;
the evaluator does not.

*`operon/pom.xml:15`* — *Before:* `		<bsh.version>2.1.1</bsh.version>` — *After:* `		<bsh.version>3.0.0</bsh.version>`
(the dependency at `:32-36`, `io.github.beanshell:bsh` with `${bsh.version}`, stays as it is).

*`operon/src/main/java/com/hoodox/operon/helper/bsf/BsfExpressionEvaluator.java`* — **no change.** It compiles and runs on
3.0.0 as it is (`new Interpreter()` `:24`, `interpreter.eval(expression)` `:41`, `catch (EvalError e)` `:57`,
`value.getClass()` and `interpreter.set(id, value)` `:105-106`, `catch (EvalError e)` `:107`; same signatures in 3.0.0,
checked with `javap` and by building the branch with 3.0.0 in a scratch copy, 2026-12-11).

*`operon/src/test/java/com/hoodox/operon/helper/bsf/BsfExpressionEvaluatorCharacterizationTest.java`* — the 20 methods above
the "differences" section (`:121-255`) stay exactly as they are and pass on 3.0.0 unchanged. The section banner `:257-259`
and the methods `d1`-`d5` (`:261-326`) are replaced by `d1`-`d16`, one per difference D1-D16 of *Decisions → Accepted
differences on 3.0.0*, each with a Javadoc line saying what today's code gives, using the test's existing helpers `eval`
(asserts a result), `evalFails` (asserts an `EvaluationException` with the evaluation error code) and `run` (for D15). The
class Javadoc's "The methods d1, d2, d3, d4 and d5 pin the five differences" becomes "The methods d1 to d16 pin the
differences". Exact assertions (proven: the class runs 36 tests, all pass, on 3.0.0; every "today" value was produced by
today's code in the harness):

| Method | Assertions on 3.0.0 (attributes in brackets) | Today |
|---|---|---|
| `d1StringEqualsOperator` | unchanged: `status == "APPROVED"` (`status`="APPROVED") → 1 | 0 |
| `d2NonPublicJdkClassMethod` | unchanged: `Collections.unmodifiableMap(m).get("k")` (`m` = HashMap k → 7) → 7 | `EvaluationException` |
| `d3ErrorMessageText` | **changed:** `evalFails("amount > 100 and flag", amount 150, flag true)`; message starts with `Error in the expression amount > 100 and flag : `, contains `Unable to parse code syntax. Encountered: and at line 1, column 14` and contains `inline evaluation of` (2.1.1's `Encountered "and"` assertion goes) | message `... : BeanShell script error: Parse error at line 1, column 14.  Encountered: and BSF info: ...` |
| `d4BooleanBitOperatorsAndNotEqualsOnStrings` | unchanged: `flag & true` (true) → 1; `(amount > 1) \| off` (150, false) → 1; `true ^ true` → 0; `s != "x"` (`s`="x") → 0 | `EvaluationException` x3; 1 |
| `d5SeparateWrapperObjectsNotEqualsOperator` (**replaces** `d5SeparateBooleanObjectEqualsOperator`; keeps its `@SuppressWarnings({ "deprecation", "removal" })`) | `a != Boolean.TRUE` (`new Boolean(true)`) → 1; `a != b` (`new Integer(1000)`, `new Integer(1000)`) → 1; controls, same as today: `a == Boolean.TRUE` (`new Boolean(true)`) → 0; `a != Boolean.TRUE` (`Boolean.TRUE`) → 0; `a == b` (two `new Integer(1000)`) → 0 | 0; 0; 0; 0; 0 |
| `d6ConcatenatedStringsEqualsOperator` (new) | `status + "x" == "APPROVEDx"` ("APPROVED") → 1; `("" + amount) == "150"` (150) → 1; `status + "x" != "APPROVEDx"` ("APPROVED") → 0 | 0; 0; 1 |
| `d7IntegerOverflowWidens` (new) | `m + 1 > 0` (`Integer.MAX_VALUE`) → 1; `150 * 1000000000 > 0` → 1; `(1 << 31) < 0` → 0; control: `m + 1` (`Integer.MAX_VALUE`) → `Integer.MIN_VALUE` | 0; 0; 1; `Integer.MIN_VALUE` |
| `d8UnsignedShiftOfNegativeInt` (new) | `n >>> 28` (`n` = -5) → -1; `-5 >>> 28` → -1 | 15; 15 |
| `d9DoubleDivisionByZero` (new) | `evalFails`: `ratio / 0` (2.7), `ratio / 0 > 1` (2.7), `amount / 0.0` (150); control: `0.0 / 0.0` → 0 | 2147483647; 1; 2147483647; 0 |
| `d10AssignmentNarrowing` (new) | `evalFails`: `int x = 3.7; x`, `byte b = 300; b`, `int y = big; y` (`big` = 5000000000L), `arr[1.7]` (`arr` = `new int[] {1, 2, 3}`); `int x = 5; x += 2.5; x` → 7; `byte b = 100; b += 200; b` → 44; `int x = 4; x = x / 2.0; x` → 2 | 3; 44; 705032704; 2; `EvaluationException` x3 |
| `d11UndefinedNameInConcatenation` (new) | `evalFails`: `("a" + missing).equals("avoid")`, `("a" + missing).length()` | 1; 5 |
| `d12MapFieldAccess` (new; `m` = HashMap total → 50) | `m.total` → 50; `m.total > 40` → 1; `m["total"]` → 50; `m.nokey == void` → 1; `m{"nokey"} == null` → 0 | `EvaluationException` x4; 1 |
| `d13ScriptPrimitiveValues` (new) | `int k = 1; k instanceof Number` → 1; `x = 1; x instanceof Number` → 1; `int k = 1; k.getClass().isPrimitive()` → 1; `evalFails("int k = 1; k.getValue()")` | 0; 0; 0; 1 |
| `d14BlockScopeAndSwitchOnNull` (new) | `{ y = 5; } y == void` → 1; `evalFails("x = null; r = 0; switch (x) { default: r = 7; } r")` | 0; 7 |
| `d15NullExpression` (new) | `run(null, attrs("success", Boolean.TRUE))`: no value, failure class `NullPointerException` | `EvaluationException` (message `Error in the expression null : BeanShell expression must be a string`) |
| `d16NewlyWorkingExpressions` (new; `l` = ArrayList [1]) | `Arrays.asList(1, 2).size()` → 2; `String.format("%d", amount).length()` (150) → 3; `bd > 10` (`new BigDecimal("10.5")`) → 1; `bd + 1` (same) → 11; `1_000 > 999` → 1; `0b101` → 5; `-9223372036854775808L < 0` → 1; `l[0]` → 1; `("ab" * 3).length()` → 6; `x = null; (x ?: 5)` → 5; `l.empty()` → 0; `List<String> x = new ArrayList<>(); x.size()` → 0; `((java.util.function.Supplier) () -> 1).get()` → 1; `a = {1, 2, 3}; a.length` → 3; `class Q { int v = 3; } new Q().v` → 3 | `EvaluationException` each |

Example of the pattern, *Before* (`:285-296`, 2.1.1):

```java
	@Test
	public void d3ErrorMessageText() throws Exception {
		String message = evalFails("amount > 100 and flag", "amount", Integer.valueOf(150), "flag", Boolean.TRUE);
		Assert.assertTrue(message.startsWith("Error in the expression amount > 100 and flag : "), message);
		Assert.assertTrue(message.contains("inline evaluation of"), message);
		Assert.assertTrue(message.contains("Encountered \"and\""), message);
	}
```

*After:*

```java
	/** D3: the text after the prefix. Today "BeanShell script error: Parse error at line 1, column 14. Encountered: and BSF info: ...". */
	@Test
	public void d3ErrorMessageText() throws Exception {
		String message = evalFails("amount > 100 and flag", "amount", Integer.valueOf(150), "flag", Boolean.TRUE);
		Assert.assertTrue(message.startsWith("Error in the expression amount > 100 and flag : "), message);
		Assert.assertTrue(message.contains("Unable to parse code syntax. Encountered: and at line 1, column 14"), message);
		Assert.assertTrue(message.contains("inline evaluation of"), message);
	}

	/** D9: a double divided by zero. Today Infinity (2147483647 and 1), now an EvaluationException. */
	@Test
	public void d9DoubleDivisionByZero() throws Exception {
		evalFails("ratio / 0", "ratio", Double.valueOf(2.7));
		evalFails("ratio / 0 > 1", "ratio", Double.valueOf(2.7));
		evalFails("amount / 0.0", "amount", Integer.valueOf(150));
		// control: the same today and now
		Assert.assertEquals(eval("0.0 / 0.0"), 0);
	}
```

`d15NullExpression` needs no new helper: `Outcome outcome = run(null, attrs("success", Boolean.TRUE));` then
`Assert.assertNull(outcome.value)` and `Assert.assertEquals(outcome.failure.getClass(), NullPointerException.class)`, as
`nullAttributeStillThrows` does. `d16` builds `l` with `new ArrayList<Integer>()` and `l.add(Integer.valueOf(1))` (the test
already imports `ArrayList`, `List`, `HashMap` and `Map`; `BigDecimal` is written `new java.math.BigDecimal("10.5")`).

*`README.md:63-85`* — the section `### Guard expressions now run on BeanShell 2.1.1` is replaced by the *Release note* text
below (first part); the second part (`### Data access now runs on MyBatis 3 and Spring 7`, `:87-118`) stays.

**Step 7 as first built (BeanShell 2.1.1, user's decision 2026-11-26; history, already done)** — the class keeps its name and package
(`com.hoodox.operon.helper.bsf.BsfExpressionEvaluator`, used by `WorkflowCoreEngineImpl.java:38, 251, 288`, which do not
change) and its error codes (`Const.java:25-26`).

**Step 7, `operon/pom.xml:16-18, 42-56`** — *Before:*

```xml
		<bsf.version>2.3.0</bsf.version>
		<bsh.version>2.0b1</bsh.version>
		<bsh-bsf.version>1.2b7</bsh-bsf.version>
...
		<dependency><groupId>bsf</groupId><artifactId>bsf</artifactId><version>${bsf.version}</version></dependency>
		<dependency><groupId>bsh</groupId><artifactId>bsh</artifactId><version>${bsh.version}</version></dependency>
		<dependency><groupId>bsh</groupId><artifactId>bsh-bsf</artifactId><version>${bsh-bsf.version}</version></dependency>
```

(the three dependencies are written over several lines in the file). *After* — `bsf.version` and `bsh-bsf.version` and the
`bsf:bsf` and `bsh:bsh-bsf` dependencies are deleted; one dependency remains:

```xml
		<bsh.version>2.1.1</bsh.version>
...
		<dependency>
			<groupId>io.github.beanshell</groupId>
			<artifactId>bsh</artifactId>
			<version>${bsh.version}</version>
		</dependency>
```

**Step 7, `BsfExpressionEvaluator.java:6-7, 17, 24-31, 46, 62, 85, 108-112`** — *Before:*

```java
import org.apache.bsf.BSFException;
import org.apache.bsf.BSFManager;
...
	private BSFManager bsf;
...
		if (!BSFManager.isLanguageRegistered("beanshell")) {
			BSFManager.registerScriptingEngine("beanshell", "bsh.util.BeanShellBSFEngine",null);
		}
		bsf = new BSFManager();
		this.attributes = attributes;
		_declare(this.attributes, bsf);
...
			Object result = bsf.eval("beanshell", "Operon", 0, 0, expression);
...
		} catch (BSFException e) {
...
	private static void  _declare(Map attributes, BSFManager bsf) {
...
	private static void _declare(String id, Object value, BSFManager bsf) throws SetAttributeException {
		try {
			bsf.declareBean(id, value, value.getClass());
		} catch (BSFException e) {
```

*After* (the `isLanguageRegistered`/`registerScriptingEngine` block at `:24-27` is deleted, as there is no BSF registry; the
result mapping at `:47-60`, both error codes and both message prefixes stay exactly as they are; the Javadoc's "BSF engine"
wording at `:79, 103` may say "BeanShell"):

```java
import bsh.EvalError;
import bsh.Interpreter;
...
	private Interpreter interpreter;
...
		interpreter = new Interpreter();
		this.attributes = attributes;
		_declare(this.attributes, interpreter);
...
			Object result = interpreter.eval(expression);
...
		} catch (EvalError e) {
...
	private static void  _declare(Map attributes, Interpreter interpreter) {
...
	private static void _declare(String id, Object value, Interpreter interpreter) throws SetAttributeException {
		try {
			value.getClass(); // today's call, kept: a null attribute throws NullPointerException, as today
			interpreter.set(id, value);
		} catch (EvalError e) {
```

`interpreter.eval` returns the unwrapped Java value (`Integer`, `Boolean`, ...; `null` for an unset name), as the BSF engine
did. With the `value.getClass()` call kept, a `null`-valued attribute behaves as today. What is different on 2.1.1, and
accepted by the user: D1 (`==` on equal strings), D2 (methods of non-public JDK classes) and D3 (the BeanShell part of the
error text inside `EvaluationException`), see *Decisions*. Nothing is added to undo them.

**Step 7, `operon/src/test/java/com/hoodox/operon/helper/bsf/BsfExpressionEvaluatorCharacterizationTest.java`** (written in
step 1) — only the three accepted-difference methods change; their today's value stays as a comment. *Before* (example, D1):

```java
	@Test
	public void d1StringEqualsOperator() {
		assertEquals(eval("status == \"APPROVED\"", "status", "APPROVED"), 0); // today (bsh 2.0b1 via BSF 2.3.0)
	}
```

*After:*

```java
	@Test
	public void d1StringEqualsOperator() {
		// accepted difference D1 (user, 2026-11-26): today 0 (bsh 2.0b1 via BSF 2.3.0); BeanShell 2.1.1 gives 1
		assertEquals(eval("status == \"APPROVED\"", "status", "APPROVED"), 1);
	}
```

D2 changes the same way (from `@Test(expectedExceptions = EvaluationException.class)`, which TestNG 5.8 in step 1 supports, to
a plain `@Test` with `assertEquals(..., 7)`), D3 from today's
message assertion to 2.1.1's (see step 1 for both texts). `eval(...)` is a private helper in the test that builds the
attribute map and calls `new BsfExpressionEvaluator(attrs).eval(expr)`.

**Release note** (step 7 adds it to `README.md` as a new `## Release notes` section, below today's content; step 9 appends the
second part). Text for BeanShell 3.0.0 (2026-12-11; it replaces the 2.1.1 text the first build of step 7 wrote); the numbers in
brackets in *Decisions → Accepted differences on 3.0.0* point to its items:

```markdown
## Release notes

### Guard expressions now run on BeanShell 3.0.0
Guard expressions on out-arcs now run on BeanShell `io.github.beanshell:bsh` 3.0.0 instead of BSF 2.3.0 with BeanShell 2.0b1
(which falls in the range of CVE-2016-2510). The `bsf:bsf` and `bsh:bsh-bsf` jars are no longer dependencies, and BeanShell
3.0.0 brings no other jar. Guards that are a bare Boolean attribute name, as in every net shipped with Operon, behave as before,
and so do guards built from Boolean attributes with `&&`, `||`, `!`, `== true`, `!= false`, `? :` and `.equals(..)`. If your
own nets use any of the forms below, check them.

**Guards that worked before and now give another answer or fail.** These can change which arc is taken.
1. `==` and `!=` between strings still compare objects, not text, but string literals are now one shared object, and so are
   strings built with `+` inside the guard. So, with a String attribute `status` that holds a Java literal or constant
   "APPROVED": `status == "APPROVED"` was false (arc not taken) and is now true (arc taken); `status + "x" == "APPROVEDx"` and
   `("" + amount) == "150"` were false and are now true; `status != "APPROVED"` was true and is now false. With a string made
   at run time, such as `new String("APPROVED")` or text read from a database or a form, `==` is false on both versions. Use
   `.equals(..)` to compare text.
2. `!=` between two separate objects that hold the same number or Boolean value was false and is now true. Examples: `a != b`
   with two Integer attributes that are both 1000; `a != Boolean.TRUE` with `a` made by `new Boolean(true)` or read back by
   Java deserialization. `==` between such objects is false, as before. Use `.equals(..)`, or compare with a literal
   (`a != 1000`, `!a`).
3. Whole-number arithmetic that overflows no longer wraps around: the result continues as a larger number. With `m` =
   `Integer.MAX_VALUE`, `m + 1 > 0` was false and is now true; `150 * 1000000000 > 0` was false and is now true;
   `(1 << 31) < 0` was true and is now false. A guard whose result is the overflowing number itself still gives the same
   value as before.
4. `>>>` on a negative whole number: `-5 >>> 28` was 15 and is now -1.
5. A decimal number divided by zero: with a Double attribute `ratio` = 2.7, `ratio / 0` was Infinity (so `ratio / 0 > 1` was
   true) and now fails with an `EvaluationException`. Whole numbers divided by zero fail, as before.
6. A number put into a typed variable must now fit: `int x = 3.7` (was 3), `byte b = 300` (was 44), `int y = big` with a Long
   that is too large (was cut down) and `arr[1.7]` (was `arr[1]`) now fail with an `EvaluationException`. Write the cast:
   `int x = (int) 3.7`.
7. An undefined name inside string `+`: `("a" + missing).equals("avoid")` was true (the name read as the text "void") and now
   fails with an `EvaluationException`. An undefined name on its own still counts as false (arc not taken).
8. A missing map key read with braces: `m{"nokey"} == null` was true and is now false (the key reads as `void`;
   `m{"nokey"} == void` is true).
9. Numbers declared inside a guard are now plain numbers: `int k = 1; k instanceof Number` was false and is now true (also
   `k.getClass().isPrimitive()`); `k.getValue()` worked and now fails with an `EvaluationException`.
10. A name first set inside `{ ... }` no longer exists after the block: `{ y = 5; } y == void` was false and is now true. A
    `switch` on a `null` value ran `default` and now fails with an `EvaluationException`.
11. An out-arc of an XOR split whose Operon tool-specific part has no `<guardExpression>` failed with an
    `EvaluationException` ("BeanShell expression must be a string") and now fails with a `NullPointerException`.

**Guards that failed before and now work.** These failed with an `EvaluationException`; now they give a result.
12. A method on a JDK object whose class is not public, e.g. `Collections.unmodifiableMap(m).get("k")`.
13. `&`, `|`, `^` and `&=` between Boolean values: `flag & true` with `flag` = true is 1 (arc taken), `true ^ true` is 0.
14. A map entry read like a field or with brackets: `order.total > 40` and `order["total"]` with a Map attribute `order`
    holding `total`; `order.nokey == void` for a missing key.
15. Java methods with a variable number of arguments: `Arrays.asList(1, 2)`, `String.format("%d", amount)`,
    `String.join(",", "a", "b")`.
16. Arithmetic and comparison with BigDecimal and BigInteger: `price > 10`, `price + 1` with a BigDecimal `price`.
17. Compound assignment and whole results: `int x = 5; x += 2.5` gives 7; `int x = 4; x = x / 2.0` gives 2.
18. Newer syntax: `1_000`, `0b101`, `-9223372036854775808L`, generics such as `List<String>`, lambdas, classes declared in
    the guard, `{1, 2, 3}` without a type, `list[0]`, `"ab" * 3`, `x ?: 5` (5 when `x` is null), `?.`, and
    `list.empty()` for `list.isEmpty()`.

**Error messages.**
19. Every error is still an `EvaluationException` with the same error code and the same "Error in the expression <expr> : "
    prefix, but the text after the prefix is BeanShell 3.0.0's own, e.g. "Unable to parse code syntax. Encountered: and at
    line 1, column 14 in: inline evaluation of: ..." instead of "BeanShell script error: Parse error at line 1, column 14.
    Encountered: and BSF info: ...". Code that reads the message text sees the change.

Unchanged: a guard attribute whose value is `null` still fails with a `NullPointerException`; each guard is still evaluated
in its own BeanShell interpreter; guard expressions can still run any Java, so net files must come from a trusted source.
```

Second part (step 9):

```markdown
### Data access now runs on MyBatis 3 and Spring 7
`com.hoodox.operon.persistence.ibatis.sqlmapdao.CaseSqlMapDao` (iBATIS 2) is replaced by
`com.hoodox.operon.persistence.mybatis.CaseMyBatisDao` (MyBatis 3); the SQL is unchanged. In your Spring XML:
- replace the `SqlMapClientFactoryBean` with `org.mybatis.spring.SqlSessionFactoryBean` (`configLocation`
  `classpath:com/hoodox/operon/persistence/mybatis/mybatis-config.xml`, `mapperLocations`
  `classpath:com/hoodox/operon/persistence/mybatis/CaseMapper.xml`) and give the DAO bean the new class and a
  `sqlSessionFactory` property;
- on the four `MySQLMaxValueIncrementer` beans set `useNewConnection` to `false` (Spring 5 and later default to `true`); `false`
  takes ids on the transaction's connection, as before.
Errors from the database are still Spring `DataAccessException`s of the same types, with the same SQL error code, but their
message text is MyBatis's instead of iBATIS's; a duplicate key is now `DuplicateKeyException`, a subclass of the
`DataIntegrityViolationException` it used to be. Operon now needs Java 25, Spring 7 and `jakarta.xml.bind`.
```

**Step 8, `operon/src/test/resources/META-INF/applicationContext.xml:2, 15-28`** — *Before:*

```xml
<!DOCTYPE beans PUBLIC "-//SPRING//DTD BEAN//EN" "http://www.springframework.org/dtd/spring-beans.dtd">
...
	<bean id="tranactionProxyAware" abstract="true">
		<property name="transactionManager" ref="transactionManager" />
		<property name="transactionAttributeSource">
			<bean
				class="org.springframework.transaction.annotation.AnnotationTransactionAttributeSource" />
		</property>
	</bean>
	
	<bean id="auditTarget" singleton="true" class="com.hoodox.operon.workflow.AuditImpl"/>
	<bean id="audit"
        class="org.springframework.transaction.interceptor.TransactionProxyFactoryBean"
        parent="tranactionProxyAware">
        <property name="target"><ref local="auditTarget"/></property>
    </bean>
```

*After* — syntax only; the same beans, classes, names and proxies. The `TransactionProxyFactoryBean` beans **and the
unproxied `auditTarget` / `workflowCoreEngineTarget` beans stay**: the code looks up `workflowCoreEngineTarget` by name and casts
it to `WorkflowCoreEngineImpl` (`WorkflowEngineImpl.java:59`, `MonitorActivityJob.java:26`,
`TriggerExpireCasesOrStartWorkItemsJob.java:35`, via `Const.APPLICATION_CTX_BEAN_NAME_workflowCoreEngineTarget`), calling it
outside the transaction proxy. `<tx:annotation-driven/>` would proxy every `@Transactional` bean, including that one, so the cast
would fail and those calls would become transactional; it is therefore not used.

```xml
<beans xmlns="http://www.springframework.org/schema/beans"
       xmlns:xsi="http://www.w3.org/2001/XMLSchema-instance"
       xsi:schemaLocation="http://www.springframework.org/schema/beans http://www.springframework.org/schema/beans/spring-beans-2.5.xsd">
	<bean id="tranactionProxyAware" abstract="true">
		<property name="transactionManager" ref="transactionManager" />
		<property name="transactionAttributeSource">
			<bean class="org.springframework.transaction.annotation.AnnotationTransactionAttributeSource" />
		</property>
	</bean>
	<bean id="auditTarget" class="com.hoodox.operon.workflow.AuditImpl"/>
	<bean id="audit" class="org.springframework.transaction.interceptor.TransactionProxyFactoryBean" parent="tranactionProxyAware">
		<property name="target" ref="auditTarget"/>
	</bean>
```

`workflowCoreEngineTarget` / `workflowCoreEngine` (`:31-43`) change the same way; `singleton="true"` (`:23, 31, 45, 60`) is
dropped (singleton is the default). In `operon-dataAccessContext-local.xml` the same root element replaces the DTD (`:2, 13`),
every `<ref local="x"/>` / `<ref bean="x"/>` becomes a `ref="x"` attribute, every `<value>` child a `value` attribute, and
`singleton="true"` (`:78, 84, 90, 96`) is dropped. The `PropertyPlaceholderConfigurer` bean (`:17-24`) **stays in step 8**:
Spring 2.5's `context` schema has no `local-override` attribute (checked in `spring-context-2.5.xsd`), so its replacement waits
for step 9. Step 9 then switches both files to the unversioned `https://www.springframework.org/schema/beans/spring-beans.xsd`
and first checks that `TransactionProxyFactoryBean` and `AnnotationTransactionAttributeSource` are in `spring-tx` 7.1.0
(`unzip -l`; both present, checked 2026-12-08).

**Step 9, `operon/src/test/resources/META-INF/operon-dataAccessContext-local.xml`** (as left by step 8; line numbers of today's
file: placeholder `:17-24`, pool `:32-37`, iBATIS `:46-55`, sequence parent `:59-63`, DAO `:66-72`, incrementers `:77-99`) —
*Before* (today's syntax shown):

```xml
	<bean id="propertyConfigurer" class="org.springframework.beans.factory.config.PropertyPlaceholderConfigurer">
		<property name="locations">
			<list>
				<value>/META-INF/mail.properties</value>
				<value>/META-INF/jdbc.properties</value>
			</list>
		</property>
	</bean>
...
	<bean id="dataSource" class="org.apache.commons.dbcp.BasicDataSource" destroy-method="close">
		<property name="driverClassName"><value>${jdbc.driverClassName}</value></property>
		<property name="url"><value>${jdbc.url}</value></property>
...
	<bean id="operonIbatisSqlMapConfig" class="org.springframework.core.io.ClassPathResource">
...
	<bean id="operonSqlMapClient" class="org.springframework.orm.ibatis.SqlMapClientFactoryBean">
		<property name="configLocation"><ref bean="operonIbatisSqlMapConfig"/></property>
		<property name="dataSource"><ref local="dataSource"/></property>
	</bean>
...
	<bean id="sequenceDaoAware" abstract="true">
		<property name="dataSource"><ref local="dataSource"/></property>
		<property name="columnName"><value>id</value></property>
		<property name="cacheSize"><value>10</value></property>
	</bean>
...
	<bean id="caseDao" class="com.hoodox.operon.persistence.ibatis.sqlmapdao.CaseSqlMapDao">
		<property name="sqlMapClient"><ref local="operonSqlMapClient"/></property>
```

*After* (root element gains `xmlns:context="http://www.springframework.org/schema/context"` and its
`https://www.springframework.org/schema/context/spring-context.xsd` location; the transaction manager and the four
`MySQLMaxValueIncrementer` beans keep their classes, names and `incrementerName`s):

```xml
	<context:property-placeholder location="classpath:/META-INF/mail.properties,classpath:/META-INF/jdbc.properties" local-override="true"/>
...
	<bean id="dataSource" class="com.zaxxer.hikari.HikariDataSource" destroy-method="close">
		<property name="driverClassName" value="${jdbc.driverClassName}"/>
		<property name="jdbcUrl" value="${jdbc.url}"/>
		<property name="username" value="${jdbc.username}"/>
		<property name="password" value="${jdbc.password}"/>
	</bean>
...
	<bean id="operonSqlSessionFactory" class="org.mybatis.spring.SqlSessionFactoryBean">
		<property name="dataSource" ref="dataSource"/>
		<property name="configLocation" value="classpath:com/hoodox/operon/persistence/mybatis/mybatis-config.xml"/>
		<property name="mapperLocations" value="classpath:com/hoodox/operon/persistence/mybatis/CaseMapper.xml"/>
	</bean>
...
	<bean id="sequenceDaoAware" abstract="true">
		<property name="dataSource" ref="dataSource"/>
		<property name="columnName" value="id"/>
		<property name="cacheSize" value="10"/>
		<!-- Spring 5+ defaults to true (a separate connection); false = the caller's transaction, as with Spring 2.5 -->
		<property name="useNewConnection" value="false"/>
	</bean>
...
	<bean id="caseDao" class="com.hoodox.operon.persistence.mybatis.CaseMyBatisDao">
		<property name="sqlSessionFactory" ref="operonSqlSessionFactory"/>
```

`local-override="true"` keeps today's order (the property files win; a system property or environment variable is only a
fallback), which the new placeholder's default (environment first) would reverse. The `operonIbatisSqlMapConfig` bean is
deleted. Nothing in `jdbc.properties` changes (#0's driver class and URL).

**Step 9, `Case.xml` → `CaseMapper.xml`** — *Before* (`operon/src/main/java/com/hoodox/operon/persistence/ibatis/sqlmap/Case.xml:1,
8, 14-15, 42-45`):

```xml
<!DOCTYPE sqlMap PUBLIC "-//iBATIS.com//DTD SQL Map 2.0//EN" "http://www.ibatis.com/dtd/sql-map-2.dtd">
<sqlMap namespace="Case">
	<typeAlias alias="CaseVo" type="com.hoodox.operon.valueobjects.CaseVo"/>
	<resultMap id="CaseVoResult" class="CaseVo">
	<select id="getCaseById" resultMap="CaseVoResult" parameterClass="java.lang.Long">
		<include refid="selectCase_fragment"/>
		where operon_case.CASE_ID = #value#
	</select>
```

*After* (`operon/src/resources/com/hoodox/operon/persistence/mybatis/CaseMapper.xml`):

```xml
<?xml version="1.0" encoding="UTF-8"?>
<!DOCTYPE mapper PUBLIC "-//mybatis.org//DTD Mapper 3.0//EN" "https://mybatis.org/dtd/mybatis-3-mapper.dtd">
<mapper namespace="Case">
	<resultMap id="CaseVoResult" type="CaseVo">
	<select id="getCaseById" resultMap="CaseVoResult" parameterType="java.lang.Long">
		<include refid="selectCase_fragment"/>
		where operon_case.CASE_ID = #{value}
	</select>
```

Mechanical rules for all 29 statements (18 select, 8 insert, 3 update), 7 result maps, 3 fragments, and nothing else changes
(comments, SQL text, statement ids and order stay byte for byte): `#name#` → `#{name}` (dotted names too, e.g.
`#{caseVo.caseId}`); `parameterClass` → `parameterType`; `resultClass` → `resultType`; `<resultMap ... class=` → `type=`; the 7
`<typeAlias>` lines move to `mybatis-config.xml` `<typeAliases>`; dotted result properties (`caseVo.caseId`,
`tokenVo.tokenStatus`) are kept (MyBatis 3 supports them); `<sqlMap namespace="Case">` → `<mapper namespace="Case">`. There is no
dynamic SQL, lazy loading or nested select to translate, and no `databaseId` is added (see *Decisions*). The SQL is the text #0
left on `master`, including its **eight `order by assoc_case.CASE_ID, operon_task.TASK_ID` lines** (`findTasksBy_StatusAndRootCaseId`,
`findTimeoutActivities`, `findActivitiesAwaitingRetry`, `findActivitiesForStartup`, `findAutoWorkItemsForStartup`,
`findOverdueTimedWorkItemsForStartup`, `findNotOverdueExplicitTimedWorkItemsForStartup`, `findAllWorkItemsDueToStartByCronExp`),
its `CURRENT_TIMESTAMP`/`now()` comparisons, `START_AT_STARTUP = 1`, the `(select ...) union (select ...)` of
`findAllExistingOpenCaseCronExp`, and the unknown column `operon_token_place_PLACE_REF` of `findTokenPlaceRefByCaseId` (today's
error, pinned, not fixed). Statements that rely on MySQL 9.7 behaving as #0 configured it stay as they are, with that
configuration unchanged: `insertTokenEnbaledTask` and `insertTimeTriggerScheduler` keep binding NULL for their dates (the DAO's
map has no `createdDate` key; MyBatis binds NULL as iBATIS does) and `explicit_defaults_for_timestamp = OFF` stores the current
time; fractions of a second are dropped by `TIME_TRUNCATE_FRACTIONAL`; the id generators' MyISAM updates inside the transaction
need GTID consistency off; text outside Latin-1 is written as `?` through `characterEncoding=Cp1252`. Do not add a date or any
other value in Java. The conversion was done this way while re-planning and the check in *Verification* (step 9) printed no
difference against `cb1e300`'s `Case.xml`.

**Step 9, new `operon/src/resources/com/hoodox/operon/persistence/mybatis/mybatis-config.xml`** (complete file; settings that keep
iBATIS 2's behaviour where MyBatis's defaults differ, see *What the check showed*):

```xml
<?xml version="1.0" encoding="UTF-8"?>
<!DOCTYPE configuration PUBLIC "-//mybatis.org//DTD Config 3.0//EN" "https://mybatis.org/dtd/mybatis-3-config.dtd">
<configuration>
	<settings>
		<!-- iBATIS fills only the properties a result map lists -->
		<setting name="autoMappingBehavior" value="NONE"/>
		<!-- iBATIS has no per-session cache: a repeated select returns a new object read from the database -->
		<setting name="localCacheScope" value="STATEMENT"/>
		<!-- iBATIS calls the setter with null for a NULL column -->
		<setting name="callSettersOnNulls" value="true"/>
		<setting name="jdbcTypeForNull" value="OTHER"/>
	</settings>
	<typeAliases>
		<typeAlias alias="CaseVo" type="com.hoodox.operon.valueobjects.CaseVo"/>
		<typeAlias alias="TimeToLiveSchedulerVo" type="com.hoodox.operon.valueobjects.TimeToLiveSchedulerVo"/>
		<typeAlias alias="TimeTriggerSchedulerVo" type="com.hoodox.operon.valueobjects.TimeTriggerSchedulerVo"/>
		<typeAlias alias="TokenVo" type="com.hoodox.operon.valueobjects.TokenVo"/>
		<typeAlias alias="TokenPlaceRefVo" type="com.hoodox.operon.valueobjects.TokenPlaceRefVo"/>
		<typeAlias alias="TaskVo" type="com.hoodox.operon.valueobjects.TaskVo"/>
		<typeAlias alias="EventAuditVo" type="com.hoodox.operon.valueobjects.EventAuditVo"/>
	</typeAliases>
</configuration>
```

Both XML files go under `operon/src/resources/`, the module's existing resource folder (`operon/pom.xml` lists
`src/main/java` `**/*.xml` and `src/resources` as its resources, which replaces Maven's default `src/main/resources`, so a file
under `src/main/resources` would not reach the jar).

**Step 9, `CaseSqlMapDao.java:1, 8, 25, 29, 39`** — *Before:*

```java
package com.hoodox.operon.persistence.ibatis.sqlmapdao;
...
import org.springframework.orm.ibatis.support.SqlMapClientDaoSupport;
...
public class CaseSqlMapDao extends SqlMapClientDaoSupport implements CaseDao {
...
	public CaseSqlMapDao() {
...
		return (CaseVo) getSqlMapClientTemplate().queryForObject("getCaseById", caseId);
```

*After* (`git mv` to `operon/src/main/java/com/hoodox/operon/persistence/mybatis/CaseMyBatisDao.java`):

```java
package com.hoodox.operon.persistence.mybatis;
...
import org.mybatis.spring.support.SqlSessionDaoSupport;
...
public class CaseMyBatisDao extends SqlSessionDaoSupport implements CaseDao {
...
	public CaseMyBatisDao() {
...
		return (CaseVo) getSqlSession().selectOne("Case.getCaseById", caseId);
```

Every other call changes the same way and nothing else in the class changes (the maps, keys, `0 ==` row-count checks, the
`DaoLockVersionException`s, the `new Long(...)`s, the empty-array returns): `getSqlMapClientTemplate().queryForObject("x", p)` →
`getSqlSession().selectOne("Case.x", p)`; `queryForList("x", p)` → `selectList("Case.x", p)` (the six `null` parameters stay
`null`); `insert("x", p)` → `insert("Case.x", p)`; `update("x", p)` → `update("Case.x", p)`, which returns the row count as
iBATIS's did, so the lock-version checks of `updateCaseStatus`, `updateToken` and `updateTaskStatus` are unchanged (re-checked:
1 row with the right version, `DaoLockVersionException` with a stale one). `persistence/iface/CaseDao.java` is unchanged.
`findWorkItemsFromCaseId` and `findActivitiesFromCaseId` keep putting `caseId` into a map whose statement reads `rootCaseId`:
MyBatis binds NULL for the missing key as iBATIS does, so both still return no rows (seen in the check).

**Step 10, `OperonWopedMergeMojo.java:49-50`** — *Before:* `* @goal generate` / `* @phase generate-sources` in Javadoc. *After:*
`@Mojo(name = "generate", defaultPhase = LifecyclePhase.GENERATE_SOURCES)` on the class and `@Parameter` on the 5 fields tagged
`@parameter` (`:64, 72, 80, 88, 96`, keeping each `expression`/`default-value` as `defaultValue`); `FileUtils.deleteDirectory(dir)`
(`:188`) → a private `deleteRecursively(Path)` using `Files.walk` in reverse order.

## Scope

- **In:** every version in the table; the code and XML changes they force; the Maven wrapper; enforcer rules; characterization
  tests; moving the plugin's tests to the standard folders; the README release notes.
- **Out:** behaviour changes (each step keeps behaviour, proven by the characterization tests), apart from the accepted
  BeanShell 3.0.0 differences D1-D16 in step 7 and the exception wording and `DuplicateKeyException` subclass that come with
  MyBatis and Spring 7 (*What the check showed*); any adapter or wrapper that tries to undo them; renaming public Operon classes
  or packages other than the persistence package; any change to the SQL text, the MySQL schema, seed, server settings, JDBC URL,
  compose file or script of #0; PostgreSQL in any form (loop #3, after this plan; the `compose.yaml`, `scripts/operon-db.sh` and
  `db/postgres/` files stay untouched); behaviour when transactions collide (user's decision); Spring Boot; Maven 4 (not
  released); a CI pipeline; `operon/documents/`.

## Implementation

**Folders touched** (this repo has no `.claude/rules/`, so no scoped rule applies to any of them):
- repo root (`pom.xml`, `.mvn/`, `mvnw`, `mvnw.cmd`, `README.md`) → no scoped rule
- `parent-pom/` → no scoped rule
- `hoodox-commons/` → no scoped rule
- `opnmlJAXB/` (`pom.xml`, `xsd/*.xjb`, `xsd/pnml-operon.xsd`) → no scoped rule
- `operon/` (`pom.xml`, `src/main/java/com/hoodox/operon/**`, `src/resources/com/hoodox/operon/persistence/mybatis/` (new),
  `src/test/**`) → no scoped rule
- `maven-operon-woped-merge-plugin/` → no scoped rule

**Flow:** none — dependency and build upgrades that keep every runtime path as it is (proven by the characterization tests and
the DAO check); the Spring XML keeps the same beans, names and `TransactionProxyFactoryBean` proxies, only in the schema syntax.

Work on a branch from `origin/master` (for example `modernise-operon-4-libraries`), not on the Postgres branch
(`modernise-operon-3-mysql-to-postgres`, which is not used for anything here).

Every step ends with `./mvnw -B clean install` and `scripts/operon-mysql.sh reset && ./mvnw -B -Pdb-tests -pl operon verify`
both giving exactly the results before the step (Plan 1's baseline failures stay the same failures; every characterization test
passes; in step 7 the only changed assertions are the accepted-difference methods `d1`-`d16`), then one commit; if a step changes
any result, stop, record it in `## Status` and update this plan before going on. (Before step 0, use `mvn` for the same
commands.)

0. Tools
   - install (needs `sudo`): `sudo apt update && sudo apt install openjdk-25-jdk`; `sudo update-alternatives --config java` and
     `--config javac` to 25; `export JAVA_HOME=/usr/lib/jvm/java-25-openjdk-amd64` (README notes it); `java -version` shows
     `25.0.5.1`
   - new: Maven wrapper — `mvn -N org.apache.maven.plugins:maven-wrapper-plugin:3.3.4:wrapper -Dmaven=3.10.2` creates `mvnw`,
     `mvnw.cmd`, `.mvn/wrapper/maven-wrapper.properties`; from now on only `./mvnw`
   - edit: `parent-pom/pom.xml` — `pluginManagement` with every plugin version from the table; `maven-enforcer-plugin` 3.7.0
     `requireJavaVersion [25,)` and `requireMavenVersion [3.10.2,)`
   - check: the Plan 1 build (still `source/target 1.8`) is green on JDK 25; if javac 25 refuses 8, go straight to step 2
1. Characterization tests, on today's libraries (they must pass *before* any upgrade; later steps may only change their imports).
   The classes are listed in the TestNG suite files `testng.xml` / `testng-db.xml`, which Surefire 2.4.3 reads; step 2 replaces
   both files with the same classes in an include list in `operon/pom.xml` (Surefire 3.6.1 cannot read suite files)
   - new: `operon/src/test/java/com/hoodox/operon/persistence/CaseDaoCharacterizationTest.java`, listed in
     `operon/src/test/resources/testng-db.xml` (so it runs with `-Pdb-tests` against the MySQL 9.7 service, on a freshly reset
     database: the start-up finders return every matching row in the database). It loads only
     `META-INF/operon-dataAccessContext-local.xml` (not `applicationContext.xml`, whose engine bean stops at the sample net),
     takes the `caseDao` and `transactionManager` beans, and runs writes in a `TransactionTemplate` with an anonymous raw
     `TransactionCallback` (this compiles unchanged on Spring 2.5.6 and 7, checked 2026-12-08). It calls every one of the 33
     `CaseDao` methods the way the engine fills its value objects (*What the check showed* gives the recipe; its output is the
     expected result) and asserts, through the DAO and a plain JDBC read-back of the rows:
     - in one transaction: 4 cases (root R1 with an expiry in the past, subcases S1 and S2 of R1, root R2), 13 work items
       created across the cases in turn (R1, S1, R1, S2, S1, R2, R1, S2, S1, R1, S2, R2, R1) covering `enabled` / `in_progress`
       / `await_retry`, start-up flag on and off, trigger time none / past / future and timeout past / future; 3 tokens with
       place references; 5 token-enabled-task rows; 4 timer rows; 1 case timer; 12 audit rows; ids are 1, 2, 3, ... from each
       generator, also across the second block of 10 taken inside the transaction
     - every getter of every value object read back, value and Java type (`Long`, `Integer` for `priorityWeighting` and the
       count, `Boolean`, `java.util.Date`): dates written at `.789` read back at `.000`; dates the inserts leave NULL
       (`insertTokenEnbaledTask`, `insertTimeTriggerScheduler`) stored as the time of the statement; NULLs (`parentCaseId`,
       `expiryDate`, `lockByTaskId`, `triggerTime`, `inProgressTimeout`, `actualCompletionDate`) read back as `null`;
       `startAtStartup` stored `1`/`0` and read back `true`/`false`; `successInd`
     - a transaction rolled back after taking a case id and a work-item id: its rows are gone and the next case id is one
       higher (ids are not given back)
     - each finder returns exactly the rows it should and not the others, multi-row results case by case then by id (for
       example `findWorkItemsFromRootCaseId(R1)` lists R1's work items, then S1's, then S2's, each by id); `getCaseById` of a
       missing id is `null`; `howManyChildrenCaseNotClosed` is an `Integer`
     - cron lookups (`findAllCasesDueToExpireByCronExp`, `findAllWorkItemsDueToStartByCronExp`) find the rows with the stored
       text, the same text in other letter case and with a trailing space, not with a leading space (MySQL `latin1_swedish_ci`);
       `findAllExistingOpenCaseCronExp` returns each open cron text once
     - `findWorkItemsFromCaseId` and `findActivitiesFromCaseId` return 0 rows (today's result, see Approach)
     - `findTokenPlaceRefVosByCaseId` throws a Spring `BadSqlGrammarException` for the unknown column
       `operon_token_place_PLACE_REF` (today's result, never "fixed" to return rows)
     - each lock-versioned update with the right version changes the row (re-read); with a stale version it raises
       `DaoLockVersionException` and changes nothing
     - the same select twice in one transaction, after changing the first result in Java: the second result is a new object
       with the database's value
     - a second case timer whose scheduler name differs only in letter case and a trailing space (`S1 ` beside `s1`), a NULL
       `TOKEN_STATUS`, and a 400-character `RESOURCE_ID` each raise `DataIntegrityViolationException` (asserted with
       `expectedExceptions`, which also accepts Spring 7's subclass `DuplicateKeyException`) with MySQL error code 1062, 1048,
       1406 on the root `SQLException`; no assertion on message text
     - `RESOURCE_ID` `rü€中` is stored as `rü€?`; `removeCase` does nothing
   - new: `operon/src/test/java/com/hoodox/operon/quartz/QuartzSchedulingCharacterizationTest.java` — on a RAM-store scheduler,
     drive each scheduling path of `WorkflowCoreEngineImpl` (finish activity `:1294`, start work item `:1342`, expire case
     `:1741`, implicit cron `:1801`, retry monitor `:2416`, delete `:1874`) through its public or package entry point (reflection
     only where a path is private; say which in the test) and assert job names, groups, job classes, `JobDataMap` keys, trigger
     type, cron expression, misfire instruction and start time; listed in `testng.xml`. For the implicit cron path it also
     asserts, for a net cron text with lower-case letters and two spaces in a row (`0  0 12 ? * mon-sun`), the exact text the job
     passes to `_triggerExpiredCasesOrStartDueWorkItems` (`TriggerExpireCasesOrStartWorkItemsJob.java:41`): `0  0 12 ? * MON-SUN`
     (Quartz upper-cases and keeps the spaces), and that the job's key name is the net's own text
   - new: `operon/src/test/java/com/hoodox/operon/helper/jaxb/JaxbRoundTripCharacterizationTest.java` — for every `.pnml`/`.xml` net
     and the registry under `src/test/resources/META-INF/`: unmarshal, marshal, compare with the original as normalised DOM
     (ignoring whitespace and attribute order); plus a check that the generated class list in `opnmlJAXB/target/generated-sources`
     has the same 98 class names; listed in `testng.xml`; add `WopedJaxbMergeHelperTest` to `testng.xml`
   - new: `operon/src/test/java/com/hoodox/operon/helper/bsf/BsfExpressionEvaluatorCharacterizationTest.java` — calls
     `new BsfExpressionEvaluator(attrs).eval(expr)` only (no BSF or BeanShell type in the test, so its imports survive step 7);
     add `<class name="com.hoodox.operon.helper.bsf.BsfExpressionEvaluatorCharacterizationTest"/>` to
     `operon/src/test/resources/testng.xml` (otherwise surefire never runs it). Must cover, with today's results (all pass on
     today's BSF 2.3.0 + `bsh` 2.0b1 + `bsh-bsf` 1.2b7 before step 7):
     - every guard name in the repo's nets (`success`, `failure`, `failed`, `cancelled`, `updated`, `complete`, `incomplete`,
       `in_stock`, `out_of_stock`): `Boolean.TRUE` → 1, `Boolean.FALSE` → 0, name not in the attributes → 0; empty attributes → 0;
       `success`/`failure` both set as `CheckCreditCardAction` does
     - `Integer` attribute `amount`=150: `amount > 100` → 1, `amount <= 100` → 0, `amount * 2 - 1` → 299; `Long` 5000000000 → 705032704
       (`intValue()` wraps); `Double` 2.7 → 2; `flag && amount > 100` → 1, `!flag` → 0, `flag ? 1 : 0` → 1; `null` → 0;
       empty string → 0; `x = amount + 1; x > 150` → 1; `status.equals("APPROVED")` → 1; `order.get("total") > 40` on a `HashMap` → 1
     - `EvaluationException` for: a `String` result (`status`), a syntax error (`amount >`, `amount > 100 and flag`), an unset name
       used in arithmetic (`nosuchvar > 1`), `amount / 0`, an unknown method (`status.lenght()`)
     - one method per accepted difference (see *Decisions → Accepted differences*), each asserting today's result now, with a
       comment naming the difference and the result step 7 will switch it to (written for 2.1.1; for 3.0.0, step 7 replaces
       these methods by `d1`-`d16` as in Approach, *Step 7 again, for BeanShell 3.0.0*):
       - `d1StringEqualsOperator` — `status == "APPROVED"`, `status` = `"APPROVED"`: today 0 (step 7: 1)
       - `d2NonPublicJdkClassMethod` — `Collections.unmodifiableMap(m).get("k")`, `m` = `HashMap` {`"k"` → `Integer` 7}: today
         `EvaluationException` (step 7: 7)
       - `d3ErrorMessageText` — `amount > 100 and flag`: today an `EvaluationException` whose message starts with
         `Error in the expression amount > 100 and flag : BeanShell script error: Parse error` (step 7: still an
         `EvaluationException`, message starts with `Error in the expression amount > 100 and flag : ` and contains
         `inline evaluation of` and `Encountered "and"`)
     - `nullAttributeStillThrows` — a `null`-valued attribute (`attrs.put("flag", null)`): `new BsfExpressionEvaluator(attrs)`
       throws `NullPointerException`, today and after step 7 (Operon's own `value.getClass()` call, not a BeanShell difference)
     - no later step changes any assertion except step 7's `d1`-`d16` (Approach, *Step 7 again, for BeanShell 3.0.0*)
2. Java 25 and test tooling
   - edit: `parent-pom/pom.xml` — compiler 3.16.0 `release 25` (see Approach); surefire 3.6.1 (`pluginManagement`, `:46`)
   - edit: `operon/pom.xml` — surefire `<suiteXmlFiles>` → `<includes>` with the 6 classes of `testng.xml`; in the `db-tests`
     profile `<suiteXmlFiles combine.self="override">` → `<includes combine.children="append">` with the 2 classes of
     `testng-db.xml`; `testFailureIgnore` stays (see Approach, *Code changes per step*, step 2, for both snippets)
   - delete: `operon/src/test/resources/testng.xml`, `operon/src/test/resources/testng-db.xml`
   - check: the lists of executed test methods are identical to the ones before the Surefire change, in both builds (see
     *Verification*, *Same tests before and after the Surefire change*)
   - on the branch where steps 0-11 are already committed with surefire 3.5.6, the three Surefire tasks above are one more
     commit on top (`parent-pom/pom.xml`, `operon/pom.xml`, the two deleted suite files); then run the whole *Verification*
   - edit: `opnmlJAXB/pom.xml` — delete its compiler 2.5.1 pin (`:16`, `:26-35`)
   - edit: `operon/pom.xml`, `hoodox-commons/pom.xml` — TestNG 7.12.0, no `jdk15` classifier; remove JUnit 3.8.1; `h2` 2.5.252
     (`hoodox-commons`); `operon`'s own surefire property 2.4.3 removed (it takes the parent's)
   - delete: `operon/src/test/java/com/hoodox/operon/AppTest.java`
   - edit: `operon/src/test/java/com/hoodox/operon/wfnet/CaseTypeManagerTest.java` — remove the JUnit `suite()` method and its import
   - record in `## Status` whether Spring 2.5.6, iBATIS 2.3.4, Quartz 1.8.6, `jaxb-impl` 2.3.9 and BeanShell 2.0b1 run on Java 25
     bytecode (BSF 2.3.0 + BeanShell 2.0b1, still in use until step 7, already ran the expression cases on a Java 25 runtime in
     the 2026-11-26 review, so a failure there points at the build, not the library). If old Spring cannot, keep `release` at the
     highest level it runs at (try 21, then 17) until step 9 and say so
3. Logging
   - edit: `operon/pom.xml` — remove `log4j` and `slf4j-log4j12`; `slf4j-api` 2.0.20 compile; `logback-classic` 1.6.8 test;
     `jcl-over-slf4j` 2.0.20 test (Spring 2.5 and iBATIS log through commons-logging until step 9); remove `commons-beanutils`
     here rather than in step 4 (unused, and the only source of `commons-logging` 1.0.3, whose classes would clash with
     `jcl-over-slf4j`; `./mvnw -B -pl operon dependency:tree -Dincludes=commons-logging` prints nothing afterwards)
   - replace: `operon/src/test/resources/log4j.properties` → `logback-test.xml` (same levels: root WARN, `com.hoodox.operon` DEBUG,
     `com.ibatis` DEBUG, same pattern); same for `maven-operon-woped-merge-plugin/src/main/test/resources/log4j.properties`
   - delete: `operon/src/test/resources/commons-logging.properties` (it forces the log4j logger)
4. Small libraries
   - edit: `operon/pom.xml` — `commons-lang` → `org.apache.commons:commons-lang3` 3.22.0; remove `commons-collections`,
     `commons-dbutils`, `commons-digester`, `xercesImpl`, `activation` (no import of any of them in any `.java` file and no class
     of theirs in any XML file; re-check with `grep` before deleting)
   - edit: `org.apache.commons.lang.StringUtils` → `org.apache.commons.lang3.StringUtils` in `TimeDuration.java`,
     `OperonJaxbElementCreator.java`, `OpnmlJAXBHelper.java`, `CaseTypeManager.java`, `WorkflowCoreEngineImpl.java`
5. JAXB to Jakarta (guarded by `JaxbRoundTripCharacterizationTest`)
   - edit: `opnmlJAXB/pom.xml` — `jakarta.xml.bind-api` 4.0.6; `jaxb2-maven-plugin` 4.3.1 with its `xjc` goal, one execution each
     for `pnml-operon.xsd` + `operonml_binding.xjb` (package `com.hoodox.operon.jaxb.opnml`) and `OperonRegistry_v-1.0.xsd` +
     `OperonRegistry_binding.xjb` (package `com.hoodox.operon.jaxb.config`) via `<sources>`/`<xjbSources>`; delete the
     commented-out blocks (`maven-jaxb2-plugin` `:37-82`, the old compiler note `:83-88`, the `woped` execution `:116-138`); the
     `opnml` execution keeps `<catalog>${basedir}/xsd/catalog.xml</catalog>` (from Plan 1 step 8)
   - edit: both `.xjb` files — Jakarta namespace, `version="3.0"`
   - edit: `opnmlJAXB/xsd/pnml-operon.xsd` root — inline customisation namespace to Jakarta, `jxb:version="3.0"` (see Approach);
     the `globalBindings`/`serializable` block itself unchanged
   - edit: `operon/pom.xml` — replace `com.sun.xml.bind:jaxb-impl` with `org.glassfish.jaxb:jaxb-runtime` 4.0.9 (runtime)
   - edit: `javax.xml.bind` → `jakarta.xml.bind` in the 5 files listed under *Target versions*
   - delete: `.mvn/jvm.config` (the `--add-opens` was only for the old xjc); keep `.mvn/wrapper/`
6. Quartz 2.5.2 (guarded by `QuartzSchedulingCharacterizationTest`)
   - edit: `operon/pom.xml` — `quartz` 2.5.2
   - edit: `WorkflowCoreEngineImpl.java` (the 6 places in Approach), `StartWorkItemJob.java`, `FinishActivityJob.java`,
     `ExpireCaseJob.java`, `MonitorActivityJob.java`, `TriggerExpireCasesOrStartWorkItemsJob.java`; `Operon.java:127`
     (`StdSchedulerFactory.getDefaultScheduler()`) is unchanged
   - check: `operon/src/test/resources/quartz.properties` keys are still valid for Quartz 2 (`RAMJobStore`, `SimpleThreadPool`)
   - check: `QuartzSchedulingCharacterizationTest` passes unchanged (cron text, key name and misfire instruction: same on 2.5.2,
     checked 2026-12-08). If any differs, stop, record it in `## Status` and reproduce today's value (for the cron text: pass the
     trigger's key name, the net's own text, after Quartz 1.8.6's rule `toUpperCase(Locale.US)`; for a default: set it
     explicitly to Quartz 1.8.6's value), never accept it
7. Expressions: BeanShell 3.0.0 (user's decision 2026-12-11, replacing 2.1.1 of 2026-11-26; guarded by
   `BsfExpressionEvaluatorCharacterizationTest`). Already built for 2.1.1 (the BSF removal and the `bsh.Interpreter` port, the
   tasks marked *done* below); for 3.0.0 it is one more commit on top of the branch with the tasks marked *3.0.0*:
   - *done* — edit: `operon/pom.xml` — delete `bsf.version`, `bsh-bsf.version` and the `bsf:bsf` and `bsh:bsh-bsf`
     dependencies; the `bsh` dependency becomes `io.github.beanshell:bsh` with `${bsh.version}`
   - *done* — edit: `operon/src/main/java/com/hoodox/operon/helper/bsf/BsfExpressionEvaluator.java` — `bsh.Interpreter` instead
     of `BSFManager`, keeping the `value.getClass()` call, the result mapping, the error codes and message prefixes (see
     Approach); class name and package unchanged; nothing added to undo any difference
   - *done* — check: `grep -rn "org.apache.bsf\|BSFManager\|BSFException" --include=*.java operon/src` prints nothing
   - *3.0.0* — edit: `operon/pom.xml:15` — `bsh.version` 2.1.1 → 3.0.0 (Approach, *Step 7 again, for BeanShell 3.0.0*);
     `BsfExpressionEvaluator.java` is not changed (it compiles and runs on 3.0.0 as it is)
   - *3.0.0* — edit: `operon/src/test/java/com/hoodox/operon/helper/bsf/BsfExpressionEvaluatorCharacterizationTest.java` —
     replace the section banner and `d1`-`d5` (`:257-326`) with `d1`-`d16` exactly as in the Approach table (36 test methods in
     the class), and the class Javadoc's sentence about "the five differences"; the 20 methods above them stay unchanged and must
     pass unchanged
   - *3.0.0* — edit: `README.md:63-85` — replace `### Guard expressions now run on BeanShell 2.1.1` and its text with the
     *Release note* in Approach (first part); the second part stays
   - *3.0.0* — check: `./mvnw -B -pl operon test -Dtest=BsfExpressionEvaluatorCharacterizationTest` gives `Tests run: 36,
     Failures: 0, Errors: 0, Skipped: 0`; then the whole *Verification*
   - if 3.0.0 gives any result other than the ones in the Approach table (for example `d8` not giving -1), or a repo guard
     changes, stop: record it in `## Status`, update this plan and ask the user, as that difference was not accepted
8. Spring XML to the schema form, still on Spring 2.5.6
   - edit: `operon/src/test/resources/META-INF/applicationContext.xml`, `operon-dataAccessContext-local.xml` (see Approach; the
     `PropertyPlaceholderConfigurer` bean stays until step 9)
9. Spring 7 + MyBatis 3 + HikariCP, one step (guarded by `CaseDaoCharacterizationTest`; the 5 `WorkflowEngineTest` tests must
   give the same result as before the step)
   - check: `unzip -l` of `spring-tx` 7.1.0 lists `TransactionProxyFactoryBean` and `AnnotationTransactionAttributeSource`; if
     either is gone, stop and update this plan
   - edit: `operon/pom.xml` — Spring 7.1.0 modules (`spring-context`, `-beans`, `-core`, `-aop`, `-tx`, `-jdbc`; `-test` test);
     remove `spring`, `spring-orm`, `spring-context-support`, `ibatis-sqlmap`, `commons-dbcp`, `commons-pool`, `jcl-over-slf4j`
     (Spring 7's own `commons-logging` 1.3.5 logs to SLF4J); add `mybatis` 3.6.0, `mybatis-spring` 4.1.0, `HikariCP` 7.1.0
   - move + convert: `git mv operon/src/main/java/com/hoodox/operon/persistence/ibatis/sqlmap/Case.xml
     operon/src/resources/com/hoodox/operon/persistence/mybatis/CaseMapper.xml`, then the mechanical rules in Approach only
   - new: `operon/src/resources/com/hoodox/operon/persistence/mybatis/mybatis-config.xml` (complete file in Approach)
   - delete: `operon/src/main/java/com/hoodox/operon/persistence/ibatis/sqlmap/sql-map-config.xml`
   - move + edit: `git mv` `operon/src/main/java/com/hoodox/operon/persistence/ibatis/sqlmapdao/CaseSqlMapDao.java` →
     `operon/src/main/java/com/hoodox/operon/persistence/mybatis/CaseMyBatisDao.java` (see Approach); the empty `ibatis`
     folders go; `persistence/iface/CaseDao.java` unchanged
   - edit: `operon/src/test/resources/META-INF/operon-dataAccessContext-local.xml` — placeholder, Hikari,
     `SqlSessionFactoryBean`, DAO bean, `useNewConnection` `false` on `sequenceDaoAware`, unversioned schema locations (see
     Approach); `applicationContext.xml` — unversioned schema location
   - edit: `operon/pom.xml` — drop the `src/main/java` `**/*.xml` resource entry (no XML left there); keep `src/resources`
   - edit: `operon/src/test/resources/logback-test.xml` (from step 3) — the `com.ibatis` logger becomes `org.mybatis`, same level
     (test logging only; the final `grep` for `com.ibatis` must print nothing)
   - edit: `README.md` — append the second part of the release note (Approach)
10. Maven plugin module
    - edit: `maven-operon-woped-merge-plugin/pom.xml` — `maven-plugin-api` and `maven-core` 3.10.2 `provided`,
      `maven-plugin-annotations` 3.16.0 `provided`, `maven-plugin-plugin` 3.16.0, harness 3.5.1 and JUnit Jupiter 6.1.3 test;
      remove `plexus-utils`, the unused `slf4j-log4j12.version` and `testng.version` properties
    - edit: `OperonWopedMergeMojo.java` (see Approach)
    - move: `src/main/test/java/**` → `src/test/java/**`, `src/main/test/resources/**` → `src/test/resources/**`; port
      `BasicOptionsTest` to the harness's JUnit Jupiter support (`@MojoTest`/`@InjectMojo`); if 3.5.1 does not provide it, keep
      `AbstractMojoTestCase` and record that in `## Status`
11. Clean-up and final check
    - edit: `parent-pom/pom.xml` — remove the `wagon-ssh` extension (`:63-69`) and its `wagon-ssh.version` property (`:44`),
      `distributionManagement` (`:77-84`) and the `ciManagement` continuum block (`:11-20`) (line numbers of today's file)
    - run: `./mvnw -B versions:display-dependency-updates versions:display-plugin-updates` and update anything newer than this
      table that is stable, with a dated note (BeanShell: 3.0.0, the newest, Open question 4 answered)
    - edit: every `pom.xml` — set the project version of all modules from `1.0.1` to `2.0.0` (including each `<parent>`
      version) and of `hoodox-commons` from `1.0.2` to `2.0.0`, with every property or dependency that refers to these
      versions (find them with `grep -rnE '1\.0\.(1|2)|hoodox-commons\.version|operon\.version' --include=pom.xml .`; leave
      unrelated third-party versions alone). Check: `./mvnw -B clean install` passes with today's expected test results, and
      no Operon module or `hoodox-commons` is still at an old version
    - edit: `README.md` — "Building": OpenJDK 25 (`openjdk-25-jdk`) and Maven via `./mvnw` (`./mvnw -B clean install`);
      `-Pdb-tests` with the MySQL database (`scripts/operon-mysql.sh reset` first)

## Verification

After each step (exact numbers grow as characterization tests land; no characterization test may fail or be skipped; the
original tests give the baseline of Plan 1 → *Test results today*, and with `-Pdb-tests` that of #0 → *Verification*: the 5
`WorkflowEngineTest` tests fail at once with `ClassCastException ... TransitionType cannot be cast to ... PlaceType`):

```bash
./mvnw -B clean install
scripts/operon-mysql.sh reset && ./mvnw -B -Pdb-tests -pl operon verify
grep -hE "^Tests run|<<< (FAILURE|ERROR)!|^Caused by: java.lang.ClassCastException" operon/target/surefire-reports/*.txt \
  | sed -E 's/ -- Time elapsed: [0-9.]+ s//; s/, Time elapsed: [0-9.]+ s//' | sort | uniq -c
```

With Surefire 3.6.1 (step 2 on), on the finished branch, the last command after the `-Pdb-tests` run prints exactly (one
report per class; a failed assertion is a failure, any other exception an error, see Approach, *Code changes per step*, step 2):

```text
      5 Caused by: java.lang.ClassCastException: class com.hoodox.operon.jaxb.opnml.TransitionType cannot be cast to class com.hoodox.operon.jaxb.opnml.PlaceType (com.hoodox.operon.jaxb.opnml.TransitionType and com.hoodox.operon.jaxb.opnml.PlaceType are in unnamed module of loader 'app')
      1 Tests run: 1, Failures: 0, Errors: 0, Skipped: 0 -- in com.hoodox.operon.helper.jaxb.WopedJaxbMergeHelperTest
      1 Tests run: 1, Failures: 0, Errors: 1, Skipped: 0 <<< FAILURE! -- in com.hoodox.operon.wfnet.CaseTypeManagerTest
      1 Tests run: 10, Failures: 0, Errors: 0, Skipped: 0 -- in com.hoodox.operon.quartz.QuartzSchedulingCharacterizationTest
      1 Tests run: 15, Failures: 0, Errors: 0, Skipped: 0 -- in com.hoodox.operon.helper.jaxb.JaxbRoundTripCharacterizationTest
      1 Tests run: 21, Failures: 0, Errors: 0, Skipped: 0 -- in com.hoodox.operon.persistence.CaseDaoCharacterizationTest
      1 Tests run: 36, Failures: 0, Errors: 0, Skipped: 0 -- in com.hoodox.operon.helper.bsf.BsfExpressionEvaluatorCharacterizationTest
      1 Tests run: 5, Failures: 0, Errors: 5, Skipped: 0 <<< FAILURE! -- in com.hoodox.operon.workflow.WorkflowEngineTest
      1 Tests run: 8, Failures: 1, Errors: 0, Skipped: 0 <<< FAILURE! -- in com.hoodox.operon.helper.jaxb.OpnmlJaxHelperTest
      1 com.hoodox.operon.helper.jaxb.OpnmlJaxHelperTest.testCleanupWoped_OR_Split_forOperon <<< FAILURE!
      1 com.hoodox.operon.wfnet.CaseTypeManagerTest.testLoadCaseTypeManager <<< ERROR!
      1 com.hoodox.operon.workflow.WorkflowEngineTest.testCancelCase <<< ERROR!
      1 com.hoodox.operon.workflow.WorkflowEngineTest.testOpenCase <<< ERROR!
      1 com.hoodox.operon.workflow.WorkflowEngineTest.testOpenCaseCancelOrderRoute <<< ERROR!
      1 com.hoodox.operon.workflow.WorkflowEngineTest.testOpenCaseDifferentRoute <<< ERROR!
      1 com.hoodox.operon.workflow.WorkflowEngineTest.testSuspendAndResumeCase <<< ERROR!
```

and the build summaries are: normal build `Tests run: 28, Failures: 0, Errors: 0, Skipped: 0` (hoodox-commons),
`Tests run: 71, Failures: 1, Errors: 1, Skipped: 0` (operon), `Tests run: 1, Failures: 0, Errors: 0, Skipped: 0` (plugin);
`-Pdb-tests` build `Tests run: 97, Failures: 1, Errors: 6, Skipped: 0`. These are the numbers after step 7 for BeanShell 3.0.0
(the expression test has 36 methods: 20 unchanged plus `d1`-`d16`; the normal build of 71 was run in a scratch copy of the
branch with the 3.0.0 changes on 2026-12-11; 97 = the 86 of the 2.1.1 build plus the 11 new methods, the database part being
untouched). Before it: 24 expression methods gave 59 and 85 (2026-12-09), 25 (`d5` added) gave 60 and 86 (2026-12-10). (With
Surefire 3.5.6 the 24-method state gave `Tests run: 59, Failures: 2, Errors: 0` and `Tests run: 85, Failures: 7, Errors: 0` in
one `TestSuite.txt`.)

**Same tests before and after the Surefire change** (step 2, run once when the include list replaces the suite files). Build
the commit before the Surefire change (Surefire 3.5.6, suite files) and the commit after it, each in its own scratch copy
(`git archive <commit> | tar -x -C <empty folder>`) with its own local Maven repository (`-Dmaven.repo.local=...`), and in
each run `./mvnw -B clean install`, save the list below, then `scripts/operon-mysql.sh reset && ./mvnw -B -Pdb-tests -pl operon
verify` and save the list again (`grep '^operon '` only, as `-pl operon` leaves the other modules' reports from the first
build). The list gives one line per executed test method, with data-provider runs numbered from 0 and "failure" and "error"
both written as `NOT-PASSED <exception type>`, so the two Surefire versions can be compared:

```bash
cat > /tmp/executed_tests.py <<'EOF'
import glob, re, sys, xml.etree.ElementTree as ET
rows = []
for f in glob.glob(sys.argv[1] + '/*/target/surefire-reports/TEST-*.xml'):
    module = f.split('/')[-4]
    for tc in ET.parse(f).getroot().iter('testcase'):
        name = tc.get('name')
        m = re.match(r'^(\w+)\[.*\]\((\d+)\)$', name)    # surefire 3.5.x data-provider run: method[args](n), n from 1
        if m:
            name = '%s[%d]' % (m.group(1), int(m.group(2)) - 1)
        m = re.match(r'^(\w+)\(.*\)\[(\d+)\]$', name)    # surefire 3.6.x data-provider run: method(types)[i], i from 0
        if m:
            name = '%s[%d]' % (m.group(1), int(m.group(2)))
        bad = [e for e in tc if e.tag in ('failure', 'error', 'skipped')]
        result = 'PASS' if not bad else 'SKIPPED' if bad[0].tag == 'skipped' else 'NOT-PASSED ' + (bad[0].get('type') or '')
        rows.append('%s | %s#%s | %s' % (module, tc.get('classname'), name, result))
print('\n'.join(sorted(rows)))
EOF
python3 -I /tmp/executed_tests.py <copy> > normal.txt                              # after ./mvnw -B clean install
python3 -I /tmp/executed_tests.py <copy> | grep '^operon ' > db.txt               # after the -Pdb-tests run
diff <before copy's normal.txt> <after copy's normal.txt>    # prints nothing
diff <before copy's db.txt> <after copy's db.txt>            # prints nothing
```

Expected (when the check was run, at the Surefire change with 24 expression methods): both `diff`s print nothing;
`normal.txt` has 88 lines (hoodox-commons 28, maven-operon-woped-merge-plugin 1, operon 59), `db.txt` 85 (after step 7 for
3.0.0 the same list has 100 and 97 lines: 12 more expression methods); the lines that are not `PASS` are exactly `OpnmlJaxHelperTest#testCleanupWoped_OR_Split_forOperon`
(`NOT-PASSED java.lang.AssertionError`), `CaseTypeManagerTest#testLoadCaseTypeManager` (`NOT-PASSED java.lang.ClassCastException`)
and, in `db.txt` only, the 5 `WorkflowEngineTest` methods (`NOT-PASSED com.hoodox.commons.exceptions.BaseSystemException`); no
`SKIPPED`. No `WARNING` line from Surefire about an ignored or unsupported parameter.

At the end:

```bash
java -version          # openjdk version "25.0.5.1..."
./mvnw -v              # Apache Maven 3.10.2, Java version: 25...
./mvnw -B clean install 2>&1 | grep -E "BUILD|Tests run:|WARNING.*deprecat"
javap -v -cp operon/target/classes com.hoodox.operon.workflow.Operon | grep "major version"   # 69 (Java 25)
grep -rnE "javax\.xml\.bind|com\.ibatis|org\.apache\.log4j|org\.apache\.commons\.lang\.|org\.quartz\.(SimpleTrigger|CronTrigger)\(|springframework\.orm\.ibatis|org\.apache\.bsf|BSFManager|BSFException|BeanShellBSFEngine" \
  --include=*.java --include=*.xml --exclude-dir=documents --exclude-dir=target --exclude-dir=todos .
./mvnw -B dependency:tree | grep -E "ibatis|log4j:log4j|commons-dbcp|commons-lang:|jaxb-impl|testng.*jdk15|springframework:spring[a-z-]*:jar:2\.|bsf:bsf|bsh:bsh|bsh-bsf|postgresql"
./mvnw -B -pl operon dependency:tree | grep -E "bsf|bsh"   # exactly one line: io.github.beanshell:bsh:jar:3.0.0:compile
grep -c "<include>" operon/pom.xml                                     # 8 (6 in the build, 2 in the db-tests profile)
grep -c "BsfExpressionEvaluatorCharacterizationTest.java</include>" operon/pom.xml   # 1
grep -cE "(JaxbRoundTripCharacterizationTest|QuartzSchedulingCharacterizationTest|WopedJaxbMergeHelperTest|OpnmlJaxHelperTest|CaseTypeManagerTest)\.java</include>" operon/pom.xml   # 5
grep -cE "(CaseDaoCharacterizationTest|WorkflowEngineTest)\.java</include>" operon/pom.xml   # 2
grep -rn "suiteXmlFile\|testng.xml\|testng-db.xml" --include=pom.xml . ; ls operon/src/test/resources/testng*.xml   # nothing; "No such file"
ls operon/target/surefire-reports/*.txt | wc -l   # 8 after the -Pdb-tests run (one per class), no TestSuite.txt
R=operon/src/resources/com/hoodox/operon/persistence/mybatis
grep -c "order by assoc_case.CASE_ID, operon_task.TASK_ID" $R/CaseMapper.xml   # 8
grep -c "databaseId" $R/CaseMapper.xml                                         # 0
grep -c '<setting name="localCacheScope" value="STATEMENT"/>' $R/mybatis-config.xml   # 1
grep -c '<property name="useNewConnection" value="false"/>' operon/src/test/resources/META-INF/operon-dataAccessContext-local.xml   # 1
ls operon/src/main/java/com/hoodox/operon/persistence   # iface  mybatis
norm() { sed -E -e 's/#([A-Za-z_.]+)#/#{\1}/g' -e 's/parameterClass=/parameterType=/; s/resultClass=/resultType=/; s/(<resultMap id="[A-Za-z]+") class=/\1 type=/' -e '/<typeAlias /d; /<!DOCTYPE/d; /<\?xml/d; /^\s*$/d; s/<sqlMap namespace/<mapper namespace/; s/<\/sqlMap>/<\/mapper>/'; }
diff <(git show cb1e300:operon/src/main/java/com/hoodox/operon/persistence/ibatis/sqlmap/Case.xml | norm) <(norm < $R/CaseMapper.xml)   # prints nothing
git diff --name-only cb1e300 -- compose.yaml compose.mysql.yaml scripts operon/src/resources/META-INF operon/src/test/resources/META-INF/jdbc.properties   # prints nothing
./mvnw -B -pl operon test -Dtest=BsfExpressionEvaluatorCharacterizationTest
grep -n "## Release notes" README.md
./mvnw -B versions:display-dependency-updates versions:display-plugin-updates | grep -- "->"
```

Expected: `BUILD SUCCESS` for every module on both commands; class file major version 69; the two `grep`/`dependency:tree`
checks print nothing (no BSF type in any source, no `bsf:bsf`, old `bsh:bsh` or `bsh:bsh-bsf` jar, no PostgreSQL driver); the
`bsf|bsh` line is exactly `io.github.beanshell:bsh:jar:3.0.0:compile`; `operon/pom.xml`
includes the expression test once, the other five classes of the normal build and, in the `db-tests` profile, the DAO test and
`WorkflowEngineTest` (8 `<include>` lines), and no pom names a suite file, which are deleted; the expression characterization test runs and
passes (`Tests run: 36, Failures: 0, Errors: 0, Skipped: 0`), with `d1`-`d16` asserting the 3.0.0 results of the Approach table
and every other method, `nullAttributeStillThrows` included, unchanged since step 1; `README.md` has both parts of the release note; the mapper
keeps #0's 8 `order by` lines, has no `databaseId`, and its SQL text is `cb1e300`'s `Case.xml` with only the mechanical changes
(the `norm` diff prints nothing; checked on the re-plan's own conversion, 2026-12-08); `mybatis-config.xml` has `STATEMENT`; the
incrementers take ids on the transaction's connection; nothing of #0's MySQL setup and nothing of the Postgres files changed; the
versions report shows no `bsh` line (3.0.0 is the newest; checked in the scratch copy, 2026-12-11) and no other stable update
newer than the table (or each one is recorded in `## Status`);
the generated classes stay `Serializable` (Plan 1's guard, 2026-11-26):
`grep -l 'implements Serializable' opnmlJAXB/target/generated-sources/jaxb/com/hoodox/operon/jaxb/opnml/*.java | wc -l` gives
the same count as Plan 1 (90; use the plugin's actual output folder if it differs) and `javap` on
`com.hoodox.operon.jaxb.opnml.NetToolspecificMergeType` shows `implements java.io.Serializable` and `serialVersionUID = 888`;
the build log has no "customization namespace updated" warning; the merge plugin's `generate` goal, run as in Plan 1's
Verification (smoke project on `ExampleWoped.pnml`), writes `merged.pnml`, from two clones in different folders; `opnmlJAXB`
builds with xjc's HTTP sent to a non-existent proxy (`MAVEN_OPTS="-Dhttp.proxyHost=no-such-proxy.invalid -Dhttp.proxyPort=3128"`,
offline, filled local repository);
`ls .mvn` shows only `wrapper`; the plugin jar has `META-INF/maven/plugin.xml` generated from annotations (no "Deprecated extractor
java-javadoc" warning) and `BasicOptionsTest` ran.

With `-Pdb-tests` at the end: `Tests run: 97, Failures: 1, Errors: 6, Skipped: 0` (the 14 original tests, `WopedJaxbMergeHelperTest`'s 1
and 82 characterization tests: expressions 36, JAXB 15, Quartz 10, DAO 21); the 7 tests that do not pass are exactly the 7 of the baseline (the 2 named non-database ones and the 5
`WorkflowEngineTest` ones, each caused by the `ClassCastException`; Surefire 3.6.1 counts the `AssertionError` as a failure
and the 6 others as errors, see the per-step expected output above); `CaseDaoCharacterizationTest` 0 failures, 0 errors,
0 skipped. Then `scripts/operon-mysql.sh down`.

Acceptance: all characterization tests written in step 1 pass unchanged (imports aside) at the end, except the accepted-difference methods `d1`-`d16`, which assert the BeanShell 3.0.0 results the user accepted (2026-12-11); the 14 original
TestNG tests give the same results as Plan 1's and #0's baseline; `WopedJaxbMergeHelperTest` passes, as today.

**What this proves and what it cannot.** *Proven while re-planning* (2026-12-08, scratch copies, not repeatable from the repo
except through the step 1 test that encodes it): the MyBatis conversion, the Spring 7 wiring and HikariCP return and store exactly
what iBATIS did on MySQL 9.7 for every `CaseDao` method, on Java 21 and 25, apart from the exception wording and subclass named in
*What the check showed*; Quartz 2.5.2 returns today's cron text; H2 2.5.252 passes `hoodox-commons`' tests; BeanShell 3.0.0
against today's code on 631 expression cases (2026-12-11, *Decisions → Expressions*): the repo guards unchanged, D1-D16 the
only differences found. *Not proven here*: the full build of every module on Java 25 with all the code
changes of steps 2-10 (that is the build itself); the engine end to end (no test gets past loading the sample net, Plan 1's
baseline); behaviour when transactions collide (not pursued, user's decision).

## Risks & rollback

- **Thin tests.** Before this plan only 14 TestNG tests exercise the engine; characterization tests reduce the risk but cannot
  prove every host application's net behaves the same. Each risky step is guarded by its own characterization test and is one commit.
- **Step 9 is large** (Spring 2.5 → 7, iBATIS → MyBatis, dbcp → Hikari together, forced by the library constraints in *Decisions*).
  If it cannot be made green, revert that one commit; steps 0-8 stand on their own. Its riskiest part was run while re-planning
  (*What the check showed*).
- **MyBatis defaults** that differ from iBATIS (per-session cache, auto-mapping, NULL setters) would change what the DAO returns;
  `mybatis-config.xml` sets iBATIS's behaviour and the DAO characterization test's repeated-select case fails if the cache
  setting is lost.
- **Spring's id generator default** (`useNewConnection` `true` since Spring 5) would take ids on a second connection; set to
  `false` in the test wiring and named in the release note for hosts' own wiring.
- **Exception wording** of database errors changes with MyBatis, and a duplicate key becomes `DuplicateKeyException` (a subclass of
  today's type). Hosts matching on the message text or the exact class see it; named in the release note. Open question 5.
- **Quartz 2 cron text and defaults**: the timer job looks rows up by the text Quartz returns; checked identical on 2.5.2, and
  step 1's `QuartzSchedulingCharacterizationTest` pins it with the misfire instruction, so step 6 stops on any change. The test
  pins names and times, not timing under load.
- **Breaking change for consumers:** Java 25 bytecode, `jakarta.xml.bind` annotations on the generated classes, Spring 7, MyBatis
  instead of iBATIS (anyone extending `CaseSqlMapDao` or wiring it breaks). Version 2.0.0 (Open question 2) and the release note.
- **BeanShell 3.0.0 changes how some guard forms behave in hosts' own nets (accepted by the user, 2026-12-11).** Every guard
  in the repo's nets and every common Boolean guard shape gives today's result, but a host guard that compares strings or
  separate number/Boolean objects with `==`/`!=` (D1, D4, D5, D6), relies on whole-number overflow or `>>>` (D7, D8), divides a
  `double` by zero (D9), stores a non-fitting number in a typed variable (D10), concatenates an undefined name (D11), compares
  `m{"key"}` with `null` (D12), or uses the other forms of D13-D14 can take a different arc or now fail; a missing guard
  expression fails with `NullPointerException` instead of `EvaluationException` (D15); code that reads the message text sees
  different wording (D3). Mitigation: the README release note lists each with an example, grouped "worked before, now
  differs" / "failed before, now works" / "error messages"; the characterization test pins each, so any further difference
  (including from a later BeanShell 3.0.x, where D8 and D9 look like defects BeanShell may fix) fails the build. In exchange,
  the 2.0b1 jar inside the CVE-2016-2510 range and the BSF bridge jars leave the classpath.
- **Hosts that used BSF directly** through Operon's classpath (`bsf:bsf`, `bsh:bsh-bsf`) lose those jars; part of the breaking
  change above.
- **Guard expressions can run any Java** (BeanShell has no sandbox here, as today); net files must come from a trusted source.
  Unchanged by this plan.
- **Surefire 3.6.1 chooses tests from a list in the pom.** A new test class in `operon` runs only once it is added to the
  `<includes>` list (normal build) or to the `db-tests` profile's list; this is the same rule as adding it to a suite file
  today. Dropping the list would let Surefire's default includes run the database tests in the normal build and change the
  results. The report format changes (one report per class; failures and errors counted apart; `TestSuite.txt` and TestNG's
  HTML reports gone): anything outside this plan that reads `TestSuite.txt` or `testng-results.xml` must read the per-class
  reports instead (nothing in the repo does). The test JVM also gets `bsh` 2.0b6 and `jcommander` 1.72 from Surefire's TestNG
  engine, after the project's own jars (test only; see Approach, step 2). Rollback: revert the one Surefire commit (back to
  3.5.6 and the suite files).
- Rollback: `git revert` per step; no data or deployed system is involved (the local MySQL container is reset by
  `scripts/operon-mysql.sh reset`).

- **A renamed or moved test class drops out of the build silently** (found by the 2026-12-09 scoped audit): with Surefire 3.6.1 an
  `<include>` that matches no class is ignored (a scratch rename gave 58 tests and BUILD SUCCESS), where a missing class in
  `testng.xml` on 3.5.6 failed the build. Only the expected counts in Verification catch it. Keep those counts exact, and check the
  executed-test list whenever a test class is renamed or moved.

## Open questions

1. **Expression library — RESOLVED 2026-11-26: option (b), BeanShell 2.1.1** (the user chose to move to 2.1.1). The options
   were (a) keep today's BSF 2.3.0 + BeanShell 2.0b1 (exact behaviour, old jars, CVE-2016-2510 range) or (b) move to 2.1.1
   and accept its differences as a deliberate exception to the "no behaviour change" rule. The user was told it fixes
   CVE-2016-2510 and that some conditions behave differently (`status == "APPROVED"` on a `String`: false today, true on
   2.1.1), with the repo's own nets unaffected. Superseded by Open question 4 (3.0.0, 2026-12-11). The exception covered only BeanShell 2.1.1's own differences D1-D3, later D1-D5 (see
   *Decisions*); no adapter undoes them, and the null-attribute `NullPointerException` (Operon's own code) is kept. Step 7
   does the move.
2. **Version number — RESOLVED 2026-11-26: 2.0.0** (the user agreed). These changes break every consumer (Java 25 minimum,
   Jakarta JAXB, Spring 7, new DAO class), so all modules move from `1.0.1` to `2.0.0`, and `hoodox-commons` from `1.0.2` to
   `2.0.0`, in step 11.
3. **Database safety net — RESOLVED.** Step 9's end-to-end guard (`WorkflowEngineTest`) cannot run past loading the sample net
   today (Plan 1, Open question 1, answered 2026-11-26 by the original toolchain: that is today's behaviour), and on MySQL 9.7 it
   gives the same 5 failures (#0, 2026-12-01). So `CaseDaoCharacterizationTest` is the database guard and `WorkflowEngineTest` must
   keep giving the same 5 failures.
4. **BeanShell 3.0.0 final (released 2026-12-03) — ANSWERED 2026-12-11: move to 3.0.0** (the user chose it instead of 2.1.1).
   Before deciding, the user was told what the 2026-12-08 comparison and BeanShell's own notes showed (a map read like a field
   now works, some implicit conversions and a missing name in string concatenation now fail, error messages read differently,
   the 2.x line gets no further work). The owning-team re-review of 2026-12-11 then compared 3.0.0 with today's code on 631
   cases (*Decisions → Expressions*): every repo guard is unchanged, and the accepted differences are D1-D16, each pinned by a
   test method and named in the README release note. Step 7 is re-done for 3.0.0 (Approach, *Step 7 again, for BeanShell
   3.0.0*; Implementation step 7). No decision is open.
5. **Database error wording — for the user to confirm; the plan assumes "accept".** With MyBatis 3 and Spring 7, database
   errors keep their exception types, SQL state and error code, but their message text is MyBatis's, and a duplicate key is
   `DuplicateKeyException`, a subclass of today's `DataIntegrityViolationException` (*What the check showed*). It follows from
   the user's MyBatis decision; keeping iBATIS's wording would need an adapter that rewrites messages, which this plan does not
   add. Named in the release note.

## Dependencies

### Blocks this plan (must be done first)
- [Rebuild hoodox-commons and make a clean checkout build green](done/261125-2110-rebuild-hoodox-commons-module.md) (loop #1) —
  DONE (2026-11-27, merged); **not blocking** (the JDK 21 baseline every step starts from is in place)
- [Run Operon on a supported MySQL version (MySQL 9.7 LTS)](done/261127-2341-upgrade-mysql-to-a-supported-version.md) (loop #0) —
  DONE (2026-12-08, merged as `cb1e300`); **not blocking** (the MySQL 9.7 service, driver, server settings and `order by` lines
  this plan tests on and keeps)

### Blocked by this plan (cannot start until this is done)
- [PostgreSQL support](261125-2112-convert-operon-from-mysql-to-postgres.md) (loop #3) — **blocked**: to be re-planned after this
  plan as *add PostgreSQL beside MySQL*, with per-database MyBatis statements (`databaseId`, see *Decisions*) on the mapper this
  plan creates.

## Status

- 2026-11-25 (operon): PLANNED — written by the owning team. Versions checked 2026-11-25 (Maven Central metadata, Adoptium API,
  Ubuntu apt, dlcdn.apache.org); target OpenJDK 25 via Ubuntu `openjdk-25-jdk`; MyBatis 3 per the user's choice; usages counted
  by `grep` over the repo. Nothing installed or changed. Awaiting the user's approval.
- 2026-11-26 (operon): PLANNED — joined the loop [Modernise Operon](261126-0754-modernise-operon-loop.md), created at the user's request.
- 2026-11-26 (operon): PLANNED / NEEDS RE-REVIEW — at the user's request, the BeanShell choice is being reviewed. The plan calls `org.apache-extras.beanshell:bsh` 2.0b6 the newest BeanShell on Maven Central, but `io.github.beanshell:bsh` has a newer 3.0.0RC3 (Maven Central metadata, checked 2026-11-26).
- 2026-11-26 (operon): PLANNED / RE-REVIEW DONE — BeanShell re-reviewed by the owning team (scope: the expression library only).
  Chosen: `io.github.beanshell:bsh` 2.1.1, the newest stable BeanShell on Maven Central (the earlier claim that 2.0b6 was the
  newest was wrong); 3.0.0RC3 not chosen because it is a release candidate whose expression semantics still change between
  candidates — revisit when 3.0.0 final is on Central. Evidence (Maven Central metadata and POMs, OSV.dev, GitHub advisories,
  NVD, upstream GitHub releases) and a test of 84 expression cases through today's BSF path and the planned `bsh.Interpreter`
  path on 2.0b1, 2.0b6, 2.1.1 and 3.0.0RC3, on OpenJDK 21.0.13 and Eclipse Temurin 25.0.5 (throwaway container, no network;
  image `eclipse-temurin:25-jre` pulled): all repo guard expressions unchanged, three differences recorded in *Decisions*.
  Updated: target table, *Decisions*, step 7 before/after, steps 1, 2 and 7, Verification, Risks. Nothing in the repo built
  or changed apart from this plan and the loop file. Still awaiting the user's approval; still in `backlog/`.
- 2026-11-26 (operon): PLANNED / NEEDS RE-REVIEW — owning-team re-review under the user's rule that modernisation keeps every
  feature behaving as today. Removed: step 7's deliberate flip of three expression behaviours (and the "flip" in steps 1 and the
  acceptance); BeanShell 2.1.1 is no longer chosen: it cannot keep `==` on strings, non-public-class methods or error texts,
  today's jars can (re-compared the 2026-11-26 harness output, Java 21 = Java 25) — Open question 1; step 7 on hold, the null
  attribute crash is kept by adapter code if 2.1.1 is chosen. Changed step 8: keep `TransactionProxyFactoryBean` and the
  `*Target` beans (the code looks up `workflowCoreEngineTarget` and casts it; `<tx:annotation-driven/>` would break that) and
  `local-override="true"` on the new placeholder. Added to step 9 the MyBatis settings that keep iBATIS behaviour. Verification
  and acceptance now compare against Plan 1's baseline instead of an all-green suite. Open questions 1 and 3 added. Stays
  `NEEDS RE-REVIEW` until Open question 1 and Plan 1's Open question 1 are answered.
- 2026-11-26 (operon): PLANNED / NEEDS RE-REVIEW — independent owning-team re-review. Open question 3 answered (Plan 1's Open
  question 1 settled by a re-run on the original toolchain: the baseline failures are today's behaviour). Every version in the
  target table re-checked on Maven Central (all exist; each is the newest non-pre-release) and `openjdk-25-jdk`
  25.0.5.1+2-1~24.04.1 is the apt candidate here; `mybatis-spring` 4.1.0's POM says Spring 7.0.8, Java 17. Fixed gaps that
  would have failed Verification or invited a behaviour change: the three non-database characterization tests are now listed
  in `testng.xml` (otherwise surefire's suite file never runs them); `CaseDaoCharacterizationTest` pins today's error from
  `findTokenPlaceRefVosByCaseId` instead of expecting rows; step 9 renames the test logger `com.ibatis` (the final `grep` would
  have found it); the `dependency:tree` pattern for Spring 2 now matches real tree lines; step 11's line numbers explained.
  Still `NEEDS RE-REVIEW` only for Open question 1 (BeanShell, step 7); Open question 2 (version number) blocks only step 11.
- 2026-11-26 (operon): PLANNED / RE-REVIEW DONE — owning-team re-review after the user answered Open question 1 with option (b),
  moving to 2.1.1 (told: fixes CVE-2016-2510; some conditions differ, e.g. `status == "APPROVED"` on a String false
  today, true on 2.1.1; the repo's own nets unaffected). A deliberate exception to the no-behaviour-change rule, limited to
  BeanShell 2.1.1's own differences, named D1 (`==` on strings), D2 (non-public JDK class methods), D3 (error text after the
  unchanged prefix); no adapter undoes them; everything else keeps the rule, including the null-attribute
  `NullPointerException` (Operon's own `value.getClass()` call, kept by the port). Updated: Context, target table, *Decisions*,
  step 7 before/after (drops `bsf` and `bsh-bsf`; new test before/after; README release note), Scope, steps 1, 2 and 7
  (step 7 no longer skipped; the expression test records today's results in step 1 and step 7 switches only `d1`-`d3` to
  2.1.1's), Verification (BSF greps, `dependency:tree` shows only `io.github.beanshell:bsh:jar:2.1.1`, `testng.xml`
  registration, release note), Risks, Open question 1 RESOLVED. Nothing else blocks how the plan is implemented: Open question
  2 (version number) stays open and affects only step 11. No code changed. Still in `backlog/`; not `APPROVED`.
- 2026-11-26 (operon): PLANNED — Open question 2 resolved: the user agreed to version 2.0.0. Step 11 now sets it.
- 2026-11-26 (operon): APPROVED — approved by the user. Still in `backlog/`, so nothing may be built until the loop is picked into `todos/`.
- 2026-11-26 (operon): APPROVED — picked from `backlog/` into `todos/` with the Modernise Operon loop, on the user's go-ahead. Not started: the user is clearing the session first; the new session dispatches.
- 2026-11-26 (operon): APPROVED / NEEDS RE-REVIEW — Plan 1's re-review changed what step 5 starts from: Plan 1 step 8 moves the
  `globalBindings` (`serializable uid="888"`) from `operonml_binding.xjb` into `pnml-operon.xsd` and adds a local `xml.xsd` +
  XML catalog, because xjc 2.1.13 dropped the setting on most clone folders (a `HashMap` order) and W3C rate-limits
  `xml.xsd`. Step 5 must carry both over.
- 2026-11-26 (operon): APPROVED / RE-REVIEW DONE — owning-team re-review of step 5 only. Added to step 5 (Approach and
  Implementation): the `pnml-operon.xsd` root namespace to Jakarta / `jxb:version="3.0"`, and the `<catalog>` in the new `opnml`
  execution; added Verification items for `Serializable` (sources and `javap`), the merge plugin's `generate` goal from two
  folders, and a build with no `www.w3.org`. Checked on scratch copies with `jaxb2-maven-plugin` 4.3.0 (xjc 4.0.9): 90/95
  `Serializable` on 12 folders both with the binding in the `.xjb` and inline (xjc 4.0.9 keeps files in a `LinkedHashMap`, so
  it has no folder dependence); inline in the old namespace works with a warning; without the catalog and no network it fails.
  Nothing else in the plan changes; approval stands (no new scope, the same outcome).
- 2026-11-27 (operon): dependency on 261125-2110 updated — it is DONE and archived to `todos/done/` (PR #1); links fixed.
- 2026-11-27 (operon): dependency on 261125-2111 updated — it is DONE and archived to `todos/done/`; links fixed.
- 2026-11-27 (operon): APPROVED / NEEDS RE-REVIEW — Plan 3's owning-team re-review (findings 13-18) changed the SQL map step 9
  converts (13 `order by` lines, the database clock as `date_trunc('second', statement_timestamp())`) and the schema it runs
  on (`mysql_date_rules()` trigger: NULL dates → now, whole seconds), and showed which database behaviours the DAO
  characterization test must pin. This changes what step 1 writes and what step 9 must keep.
- 2026-11-27 (operon): APPROVED / RE-REVIEW DONE — owning-team re-review of steps 1 and 9 only. Added: to step 1's
  `CaseDaoCharacterizationTest`, the engine-shaped cases for Plan 3's findings 13-16 and the stale-lock-version case; to step 9,
  that the SQL text is copied unchanged (the `SET`, `= true`, clock and `order by` changes named), that `insertTokenEnbaledTask`
  keeps binding NULL for the date (no Java fix), and that HikariCP keeps the driver's isolation, auto-commit and read-only
  defaults; to Verification, `grep` counts on `CaseMapper.xml`; the line of finding 4 (`Case.xml:234`); the stale tag for Plan 3.
  Checked on Postgres 19 that a NULL date bound through the DAO reaches the trigger and is filled (iBATIS; MyBatis binds a
  missing map key the same way, with `jdbcTypeForNull` `OTHER`, by reading). Nothing else in the plan changes; approval stands
  (no new scope, the same outcome).
- 2026-11-27 (operon): APPROVED / RE-REVIEW DONE — factual update from Plan 3's follow-up: its date-rule trigger is renamed from
  `mysql_date_rules()` to `operon_date_rules()` (Plan 3 task 9), so step 9's note names `operon_date_rules()`. Nothing else
  changes; approval stands.
- 2026-11-27 (operon): APPROVED / NEEDS RE-REVIEW — Plan 3's audit and its owning-team re-review (Plan 3, findings 19-24)
  changed what step 9 converts and what steps 1 and 6 must pin: the SQL map now compares cron texts and `config_repository`
  names ignoring letter case and trailing spaces (`lower(rtrim(...))`), lists the startup crons with `distinct on`, and orders
  eight selects case by case; the engine's 15 `@Transactional` annotations now ask for `REPEATABLE READ`; the DAO counts
  SQLSTATE `40001` on its three lock-versioned updates as 0 rows. Step 9's Hikari note (avoid `REPEATABLE READ`) and step 1's
  "ascending id" expectation are wrong after that, and the Quartz upgrade can change the cron text the lookups receive.
- 2026-11-27 (operon): APPROVED / RE-REVIEW DONE — owning-team re-review of steps 1, 6 and 9 for Plan 3's findings 19-24.
  Changed: step 1's `CaseDaoCharacterizationTest` (case-by-case order with root and subcase work items interleaved; cron lookups
  with the value Quartz returns, trailing and leading spaces; one startup cron per spelling; duplicate scheduler names refused;
  `REPEATABLE READ` inside the engine's proxied transactions; the startup snapshot; the re-read stale update →
  `DaoLockVersionException`) and `QuartzSchedulingCharacterizationTest` (the exact text the cron job passes, today
  `0  0 12 ? * MON-SUN` for `0  0 12 ? * mon-sun`, checked on Quartz 1.8.6); step 6 (check that text on Quartz 2.5.2, stop and
  reproduce it if it differs); step 9 (the SQL text includes task 10's lines; `updateLockVersioned` and its `40001` rule move to
  `CaseMyBatisDao`; the annotations keep `REPEATABLE_READ`; the Hikari note corrected: the pool stays at its defaults because
  the isolation is set per transaction); Verification `grep` counts (14 `order by`, 4 `lower(rtrim(`, 8 case-then-id, 1
  `distinct on`, annotations 12 and 3, `40001` in the DAO); Risks; the Plan 3 dependency tag. Not checked here: Quartz 2.5.2's
  own `getCronExpression()` (no copy in the local Maven repository, so it is left to step 6's check, which is written to stop on
  any difference). Nothing else changes; approval stands (no new scope, the same outcome: today's behaviour).
- 2026-11-27 (operon): APPROVED / NEEDS RE-REVIEW — new order set by the user: this plan now goes before the Postgres conversion and on MySQL (after the new MySQL upgrade step), so every part that assumes Postgres (database tests, the SQL map converted to MyBatis, Verification, dependencies) must be re-planned.
- 2026-12-08 (operon): APPROVED / RE-REVIEW DONE — owning-team re-plan for the new order: this plan now runs on `master` after
  #0 (MySQL 9.7 LTS, merged `cb1e300`) and before PostgreSQL, which becomes a later addition beside MySQL. **Removed** everything
  taken from the PostgreSQL plan (its schema, SQL map, trigger, clock and `lower(rtrim())` lines, `distinct on`, isolation
  annotations, `40001` rule, start-up snapshot, `PostgresSequenceMaxValueIncrementer`, `scripts/operon-db.sh`, the Postgres
  driver row and dependency); the 2026-11-27 notes above describe that earlier design and no longer apply. **Now:** tests run on
  #0's MySQL service (`scripts/operon-mysql.sh reset`); step 9 converts `master`'s `Case.xml` unchanged in SQL (8 `order by`
  lines kept), keeps `MySQLMaxValueIncrementer` and sets `useNewConnection=false`, puts the mapper under `src/resources` (the
  module's real resource folder; `src/main/resources` would not have reached the jar), and adds a release-note part for hosts'
  wiring; step 8 keeps `PropertyPlaceholderConfigurer` until step 9 (Spring 2.5's schema has no `local-override`); step 3
  removes `commons-beanutils` (its `commons-logging` would clash with `jcl-over-slf4j`); step 1's DAO test rewritten for MySQL;
  a short paragraph on how loop #3 adds per-database statements with MyBatis `databaseId`; *Tables involved* added (#0's ERD,
  re-checked). **Versions** re-checked on Maven Central: `jakarta.xml.bind-api` 4.0.6, `jaxb2-maven-plugin` 4.3.1,
  `versions-maven-plugin` 2.26.0 (others unchanged); BeanShell 3.0.0 final appeared on 2026-12-03 (Open question 4). **Proven
  by running** (scratch copy of `cb1e300`, MySQL 9.7.4 via `compose.mysql.yaml`, reset per run, then left stopped): all 33
  `CaseDao` methods through iBATIS 2 and through the planned MyBatis 3 / Spring 7 / HikariCP wiring give identical values, types
  and table rows, on Java 21 and on Temurin 25 (`--release 25`), apart from exception wording and `DuplicateKeyException`
  (Open question 5); without `localCacheScope=STATEMENT` a repeated select returned the caller's changed object (so it is set);
  Spring 7's incrementer defaults to a new connection (so `false` is set); Quartz 2.5.2 returns the same cron text and misfire
  instruction as 1.8.6; `hoodox-commons`' 28 tests pass on H2 2.5.252; BeanShell 3.0.0 vs 2.1.1 compared. The builder must
  install `openjdk-25-jdk` (step 0, `sudo`). Approval stands for the same outcome; Open questions 4 and 5 go to the user and do
  not block steps 0-6.
- 2026-12-09 (operon): APPROVED — by the user (approved building #4) after the 2026-12-08 re-plan for MySQL 9.7. Push, pull request and merge are
  to be confirmed with the user afterwards.
- 2026-12-09 (operon): IN PROGRESS — dispatched to a builder subagent (sonnet, high) on branch `modernise-operon-4-upgrade`, cut from
  `master`. The two open questions (BeanShell 3.0.0, database error wording) stay at their defaults: 2.1.1, and accept.
- 2026-12-09 (operon): IN PROGRESS — step 0 done (commit 7641981). Tools: OpenJDK 25.0.5.1 installed with apt (openjdk-25-jdk); no update-alternatives call was needed; builds run with JAVA_HOME=/usr/lib/jvm/java-25-openjdk-amd64 set explicitly. Maven wrapper 3.10.2 added (mvnw, mvnw.cmd, .mvn/wrapper); parent-pom has pluginManagement with the plugin versions of the table (surefire stays 2.4.3 until step 2) and an enforcer rule (Java [25,), Maven [3.10.2,)). The Plan 1 build with source/target 1.8 is green on JDK 25 and gives the baseline: hoodox-commons 28 tests 0 failures; operon 9 tests 2 failures (OpnmlJaxHelperTest.testCleanupWoped_OR_Split_forOperon and CaseTypeManagerTest.testLoadCaseTypeManager); with -Pdb-tests on MySQL 9.7 14 tests 7 failures (those 2 plus the 5 WorkflowEngineTest tests with the ClassCastException). Same numbers before and after the wrapper/enforcer edit. README Building text updated to JDK 25 and ./mvnw.
- 2026-12-09 (operon): IN PROGRESS — step 1 done (commit 6cedabb): four characterization tests written and passing on today's libraries. Counts: operon testng.xml suite 9 -> 58 tests (49 new: 23 expressions, 15 JAXB round trip/class names/WopedJaxbMergeHelperTest, 10 Quartz, plus the 1 WopedJaxbMergeHelperTest added to the suite), still the same 2 known failures; with -Pdb-tests 84 tests, 7 failures (the baseline 2 plus the 5 WorkflowEngineTest tests with the ClassCastException), CaseDaoCharacterizationTest 21 tests all pass; hoodox-commons 28/0. DEVIATIONS from the plan text: (1) surefire 2.4.3 puts the TestNG 5.8 jar, which bundles its own copy of BeanShell, ahead of bsh 2.0b1 on the test class path, so a plain call gave d1=1 and d2=7 (not today's production values 0 and EvaluationException). To pin the BeanShell 2.0b1 behaviour the application ships, BsfExpressionEvaluatorCharacterizationTest runs the evaluator in a class loader of its own built from the test class path without the testng/surefire jars (calls only new BsfExpressionEvaluator(attrs).eval(expr) by reflection; no BSF or BeanShell type named); it then gives d1=0, d2=EvaluationException and d3 as the plan says. (2) QuartzSchedulingCharacterizationTest reads jobs and triggers by reflection and uses a recording proxy around its own RAM scheduler, so the same source runs on Quartz 1.8.6 and 2.5.2 (the two versions have different job/trigger classes); private paths reached by reflection are the expire-case and the delete paths, and the retry monitor/implicit-cron paths use a WorkflowCoreEngineImpl built on a registry without nets (new test resource META-INF/OperonRegistryNoNets.xml). The timer job is fired for real once to pin the text it passes (0/1  * * ? * MON-SUN). (3) JaxbRoundTripCharacterizationTest: 12 files come back identical as normalised DOM; test2.xml (older schema) does not, so its normalised round-trip output is pinned in a snapshot file (jaxb-test2-roundtrip.txt); test.xml is not well-formed XML and cannot be unmarshalled (pinned); the 98 generated class names are pinned in jaxb-generated-class-names.txt and read from the opnmlJAXB jar/folder on the class path (target/generated-sources would move when the plugin changes). (4) CaseDaoCharacterizationTest empties the operon_* tables (foreign key checks off during the delete) before and after it runs, and counts ids from the id tables' values at start, so it also passes when the database is not freshly reset; it is first in testng-db.xml. The 3 mutating/error cases (error codes 1062, 1048, 1406 with DataIntegrityViolationException; stale lock versions) and the rollback id case all pass as the plan describes; Date values read back as plain java.util.Date.
- 2026-12-09 (operon): IN PROGRESS — step 2 done (commit c03d879): release 25 (compiler 3.16.0), TestNG 7.12.0 without the jdk15 classifier, JUnit 3.8.1 and AppTest removed, CaseTypeManagerTest's JUnit suite() removed, H2 2.5.252 in hoodox-commons, opnmlJAXB's compiler 2.5.1 pin removed, class files are major version 69. Results after the step: hoodox-commons 28/0 failures (on H2 2.5.252); operon 58 tests, the same 2 baseline failures; with -Pdb-tests 84 tests, 7 failures (baseline 2 + 5 WorkflowEngineTest ClassCastException), 0 skipped; every characterization test passes unchanged. Spring 2.5.6, iBATIS 2.3.4, Quartz 1.8.6, jaxb-impl 2.3.9 and BSF 2.3.0 + BeanShell 2.0b1 all run on Java 25 bytecode on JDK 25 (the DAO, Quartz, JAXB and expression characterization tests pass), so release stays at 25 and no fallback to 21/17 is needed. DEVIATIONS from the plan (to correct in the plan text): (1) surefire 3.6.1 cannot be used: since 3.6.0 it refuses the suiteXmlFiles setting for TestNG ('TestNG tests now run on the JUnit Platform, which can't read TestNG suite XML files'; build fails), and the plan's testng.xml/testng-db.xml suites and surefire-reports/*.txt checks depend on it. The parent pom pins surefire 3.5.6 (the newest 3.5.x; the message itself says to keep using 3.5.x) instead of 3.6.1. Moving to 3.6.x would mean dropping the suite files for groups/includes or a JUnit Platform suite, which this plan does not describe; left for the user. (2) CaseDaoCharacterizationTest: TestNG 7 runs methods in a different order than TestNG 5.8, so the read tests are now a TestNG group ('read') and every test that adds rows or changes them depends on that group (annotation change only; assertions unchanged except removeCaseDoesNothing counts its four cases by id instead of counting the whole table). (3) The suiteXmlFiles deprecation warning of 3.5.6 does not appear.
- 2026-12-09 (operon): IN PROGRESS — step 3 done: log4j, slf4j-log4j12 and commons-beanutils 1.7.0 removed from operon; slf4j-api 2.0.20 (compile), logback-classic 1.6.8 and jcl-over-slf4j 2.0.20 (test); log4j.properties and commons-logging.properties replaced by logback-test.xml (same levels and pattern; the plugin module's test log4j.properties likewise, still under src/main/test until step 10). Results: hoodox-commons 28/0; operon 58 tests, same 2 baseline failures; -Pdb-tests 84 tests, 7 failures (baseline), 0 skipped. Corrections to the plan text: (1) logback 1.6.8 refuses the log4j-style '%d{dd/MM/yy HH:mm:ss,SSS}' (it reads ',SSS' as a time zone and fails to start), so the pattern is written %d{"dd/MM/yy HH:mm:ss,SSS"} (quoted option), which prints the same text; (2) 'dependency:tree -Dincludes=commons-logging' does not print nothing: commons-logging 1.1.1 still comes in through the aggregate 'spring' 2.5.6 jar (beanutils 1.7.0 was not its only source); jcl-over-slf4j is declared before it, so it comes first on the class path and Spring/iBATIS log through slf4j; commons-logging goes away with the Spring jars in step 9.
- 2026-12-09 (operon): IN PROGRESS — step 4 done: commons-lang 2.3 replaced by commons-lang3 3.22.0 (StringUtils import in the 5 files; only isBlank/isEmpty are used); commons-collections 3.2, commons-dbutils 1.1, commons-digester 2.0, xercesImpl 2.7.1 and activation 1.1 removed from operon/pom.xml (no import or XML reference found by grep first). Results: hoodox-commons 28/0; operon 58 tests, same 2 baseline failures; -Pdb-tests 84 tests, 7 failures (baseline), 0 skipped. Correction to the plan: removing the direct xercesImpl 2.7.1 made commons-dbcp 1.2.1's own transitive Xerces 2.0.2 the parser, and the JAXB runtime then failed ('secure-processing' feature not recognized) in 28 characterization tests; so commons-dbcp carries an exclusion for xerces:xercesImpl (the JDK's parser is used; the exclusion goes away with dbcp in step 9). With it all results equal the baseline.
- 2026-12-09 (operon): IN PROGRESS — step 5 done: opnmlJAXB uses jakarta.xml.bind-api 4.0.6 and jaxb2-maven-plugin 4.3.1 (xjc 4.0.9; two executions with sources/xjbSources, both writing to target/generated-sources/jaxb with clearOutputDir false, the opnml one keeps the local xml.xsd catalog); the two .xjb files and the pnml-operon.xsd root use the Jakarta customization namespace (version 3.0); the old commented-out plugin blocks and the compiler pin are gone; operon uses org.glassfish.jaxb:jaxb-runtime 4.0.9 (runtime); javax.xml.bind became jakarta.xml.bind in 6 files (the plan's 5 plus my JaxbRoundTripCharacterizationTest; imports only); .mvn/jvm.config deleted (.mvn holds only wrapper/). Results: 98 generated classes (same names), 90 implement Serializable with serialVersionUID 888, no 'customization namespace updated' warning; hoodox-commons 28/0; operon 58 tests, same 2 baseline failures; -Pdb-tests 84 tests, 7 failures (baseline), 0 skipped; the JAXB round-trip test passes unchanged apart from its import. The offline/no-network xjc check and the merge plugin smoke test are done in the final verification.
- 2026-12-09 (operon): IN PROGRESS — step 6 done: Quartz 2.5.2. WorkflowCoreEngineImpl builds jobs with JobBuilder and triggers with TriggerBuilder (startNow / startAt / CronScheduleBuilder), deleteJob/getJobDetail take a JobKey, setDurability(false) lines dropped (builders are non-durable by default; pinned by the test), the two jobs use getKey().getName(). One addition to the plan's snippet: the cron triggers are built from 'new org.quartz.CronExpression(text)' (it throws ParseException like Quartz 1's constructor), so the existing 'catch ParseException -> BaseSystemException' code is unchanged and an invalid cron text still gives the same exception and message (CronScheduleBuilder.cronSchedule(String) would throw a RuntimeException instead). QuartzSchedulingCharacterizationTest passes UNCHANGED (no edit): job and trigger names, groups, classes, data keys, simple/cron trigger kinds, misfire instruction 0, start times, upper-cased cron text '0  0 12 ? * MON-SUN' and the real firing of the timer job. quartz.properties still loads on 2.5.2 (checked by starting the default scheduler: name Sched1, id 1). Results: hoodox-commons 28/0; operon 58 tests, same 2 baseline failures; -Pdb-tests 84 tests, 7 failures (baseline), 0 skipped.
- 2026-12-09 (operon): IN PROGRESS — step 7 done: BsfExpressionEvaluator calls bsh.Interpreter of io.github.beanshell:bsh 2.1.1 directly (the value.getClass() call, result mapping, error codes and message prefixes kept; class name and package unchanged); operon/pom.xml has bsh 2.1.1 only (bsf and bsh-bsf gone; dependency:tree shows exactly io.github.beanshell:bsh:jar:2.1.1:compile); grep for org.apache.bsf/BSFManager/BSFException in operon/src prints nothing; README.md got the '## Release notes' section, first part. BsfExpressionEvaluatorCharacterizationTest: only d1StringEqualsOperator (now 1), d2NonPublicJdkClassMethod (now 7) and d3ErrorMessageText (prefix kept, contains 'inline evaluation of' and 'Encountered "and"') changed to the accepted 2.1.1 results; the other 20 methods, nullAttributeStillThrows included, pass unchanged. Results: hoodox-commons 28/0; operon 58 tests, same 2 baseline failures; -Pdb-tests 84 tests, 7 failures (baseline), 0 skipped. Open question 4 stays at its default (2.1.1).
- 2026-12-09 (operon): IN PROGRESS — step 8 done: applicationContext.xml and operon-dataAccessContext-local.xml now use the spring-beans-2.5.xsd root instead of the DTD; singleton="true" dropped (4+1+4 places); <ref local>/<ref bean> and <value> children of property and constructor-arg became ref/value attributes; the same beans, classes, names and TransactionProxyFactoryBean proxies; the *Target beans stay; the PropertyPlaceholderConfigurer bean stays (its <list><value> items are list entries and stay). Results: hoodox-commons 28/0; operon 58 tests, same 2 baseline failures; -Pdb-tests 84 tests, 7 failures (baseline), 0 skipped (CaseDaoCharacterizationTest all pass).
- 2026-12-09 (operon): IN PROGRESS — step 9 done: Spring Framework 7.1.0 (spring-aop, -beans, -context, -core, -jdbc, -tx; -test for tests; TransactionProxyFactoryBean and AnnotationTransactionAttributeSource are in spring-tx 7.1.0 as checked), MyBatis 3.6.0, mybatis-spring 4.1.0, HikariCP 7.1.0. Removed: the aggregate spring jar, spring-orm, spring-context-support, ibatis-sqlmap, commons-dbcp (and its xercesImpl exclusion), commons-pool, jcl-over-slf4j. Case.xml moved with git mv to operon/src/resources/com/hoodox/operon/persistence/mybatis/CaseMapper.xml and converted by the mechanical rules only (95 parameters, 18 parameterType, 2 resultType, 7 resultMap type, 7 typeAlias lines moved to the new mybatis-config.xml with the four settings); sql-map-config.xml deleted; CaseSqlMapDao git-moved to persistence/mybatis/CaseMyBatisDao.java (SqlSessionDaoSupport, getSqlSession().selectOne/selectList/insert/update with the 'Case.' prefix: 2+18+8+3 calls; nothing else changed); the Spring XML files use the unversioned https schema locations, context:property-placeholder with local-override=true, HikariDataSource (driverClassName, jdbcUrl, username, password), SqlSessionFactoryBean, the new DAO class, and useNewConnection=false on sequenceDaoAware; the src/main/java **/*.xml resource entry is dropped (the jar contains CaseMapper.xml and mybatis-config.xml); logback-test.xml logs org.mybatis instead of com.ibatis; README release notes second part added. The check from the plan: the 'norm' diff of cb1e300's Case.xml against CaseMapper.xml prints nothing; 8 'order by assoc_case.CASE_ID, operon_task.TASK_ID' lines; 0 'databaseId'. Results: CaseDaoCharacterizationTest passes UNCHANGED (all 21 tests, no source edit) on Spring 7/MyBatis/HikariCP, including the repeated-select (localCacheScope STATEMENT), the 1062/1048/1406 errors (still DataIntegrityViolationException, now the DuplicateKeyException subclass for 1062), stale lock versions, rollback and id continuity; hoodox-commons 28/0; operon 58 tests, same 2 baseline failures; -Pdb-tests 84 tests, 7 failures (baseline 2 + the 5 WorkflowEngineTest tests, each with the ClassCastException), 0 skipped.
- 2026-12-09 (operon): IN PROGRESS — step 10 done: maven-operon-woped-merge-plugin/pom.xml now has maven-plugin-api and maven-core 3.10.2 (provided), maven-plugin-annotations 3.16.0 (provided), maven-plugin-plugin 3.16.0, maven-plugin-testing-harness 3.5.1 and JUnit Jupiter 6.1.3 (test); plexus-utils and the unused slf4j-log4j12.version / testng.version / maven-plugin-api.version / maven-plugin-testing-harness 1.2 properties removed. OperonWopedMergeMojo uses @Mojo(name = generate, defaultPhase = GENERATE_SOURCES) and @Parameter on the 5 fields (outputFilename keeps defaultValue ${project.build.outputDirectory}, required; clearOutputDir defaultValue true) and a private deleteRecursively(Path) (Files.walk, reverse order) instead of plexus FileUtils.deleteDirectory. src/main/test/** moved with git mv to src/test/** (the old files sit in a com/servteq/... folder with package com.hoodox...; kept as moved); BasicOptionsTest is ported to the harness's JUnit Jupiter support (@MojoTest, @InjectMojo(goal = generate, pom = src/test/resources/test1-pom.xml), mojo.execute()); the harness 3.5.1 has it, so AbstractMojoTestCase is not kept. The test ran the mojo and wrote operonWopedMerged.pnml; plugin.xml in the jar is generated from annotations (java-annotations extractor found 1 mojo, no 'Deprecated extractor java-javadoc' warning). Results: full build BUILD SUCCESS; hoodox-commons 28/0; operon 58 tests, same 2 baseline failures; plugin 1 test passes.
- 2026-12-09 (operon): IN PROGRESS — step 11 done: parent-pom lost the wagon-ssh extension and property, distributionManagement, the continuum ciManagement block and its now-empty properties; all modules are version 2.0.0 (root pom, parent-pom, opnmlJAXB, hoodox-commons from 1.0.2 to 2.0.0, operon, the plugin; hoodox-commons.version 2.0.0 in operon and the plugin); operon/documents/pom.xml still says 1.0.1 and was left alone (not a module, out of scope: operon/documents/); README Building section now names OpenJDK 25, ./mvnw and the reset + -Pdb-tests commands. versions:display-dependency-updates / display-plugin-updates show only two updates: io.github.beanshell:bsh 2.1.1 -> 3.0.0 (Open question 4, stays 2.1.1) and maven-surefire-plugin 3.5.6 -> 3.6.1 (cannot be used, see step 2). Results: ./mvnw -B clean install BUILD SUCCESS (hoodox-commons 28/0, operon 58 tests with the same 2 baseline failures, plugin 1 test); -Pdb-tests 84 tests, 7 failures (baseline), 0 skipped. Final Verification: see the next note.
- 2026-12-09 (operon): IN PROGRESS — all steps 0-11 built and committed on branch modernise-operon-4-upgrade; ## Verification run on the committed state (also from two fresh clones in different folders with empty local Maven repositories): java 25.0.5.1; ./mvnw -v Maven 3.10.2 on Java 25; ./mvnw -B clean install BUILD SUCCESS for all 6 reactor projects (hoodox-commons 28 tests 0 failures; operon 58 tests, 2 failures = the baseline OpnmlJaxHelperTest.testCleanupWoped_OR_Split_forOperon and CaseTypeManagerTest.testLoadCaseTypeManager; merge plugin 1 test passes; no 'deprecated' warnings); operon class files major version 69; -Pdb-tests after scripts/operon-mysql.sh reset: 84 tests, 7 failures = the 2 above plus the 5 WorkflowEngineTest tests, each with the ClassCastException TransitionType -> PlaceType, 0 skipped, CaseDaoCharacterizationTest 21/21 pass, then scripts/operon-mysql.sh down; the forbidden-pattern grep prints nothing; the dependency:tree grep prints nothing; the operon bsf|bsh line is exactly io.github.beanshell:bsh:jar:2.1.1:compile; testng.xml lists the expression test once and the three other classes, testng-db.xml the DAO test; mapper: 8 'order by' lines, 0 databaseId, localCacheScope STATEMENT 1, useNewConnection false 1, persistence folder iface + mybatis, the norm diff against cb1e300's Case.xml prints nothing; the #0 files (compose.yaml, compose.mysql.yaml, scripts, META-INF/db, jdbc.properties) unchanged since cb1e300; BsfExpressionEvaluatorCharacterizationTest alone: 23 tests pass (d1=1, d2=7, d3 2.1.1 text); README has '## Release notes' with both parts; versions report: only bsh 3.0.0 (Open question 4, stays 2.1.1) and surefire 3.6.1 (see step 2) are newer; generated classes 98, 90 Serializable, NetToolspecificMergeType serialVersionUID 888, no 'customization namespace updated' warning; the merge plugin's generate goal on ExampleWoped.pnml (smoke project, two clones in different folders) writes merged.pnml of 61285 bytes, identical bytes in both, and the same element/attribute/text content as the one the old build (cb1e300) writes (60773 bytes; only indentation of some elements differs); opnmlJAXB builds offline with xjc's HTTP sent to a non-existent proxy; ls .mvn shows only wrapper; plugin jar has META-INF/maven/plugin.xml from annotations (no 'Deprecated extractor java-javadoc' warning) and BasicOptionsTest ran. Things for the plan owner: (a) surefire is 3.5.6, not 3.6.1 (3.6.x cannot read suiteXmlFiles); (b) the characterization test for expressions runs in a class loader of its own (surefire 2.4.3 + TestNG 5.8 shadow BeanShell 2.0b1); (c) the dependency:tree commons-logging check of step 3 and the Xerces removal of step 4 needed the two small corrections recorded there; (d) operon/documents/pom.xml still says version 1.0.1 (out of scope); (e) JDK 25 was installed with apt and was installed with apt; builds were run with JAVA_HOME set explicitly.
- 2026-12-09 (operon): independent audit (opus) of the built plan: every Verification item re-run and passing; the real DAO (33
  methods), Spring wiring and transaction attributes, Quartz, JAXB output, the Maven plugin and the guard expressions compared
  against `master`: identical apart from the differences this plan accepts. Builder deviations accepted by the audit (surefire
  3.5.6 because 3.6.x refuses TestNG suite files; the expression test in its own class loader; Xerces exclusion; cron triggers
  from `CronExpression`; a TestNG group in the DAO test). Found: (1) a fourth BeanShell 2.1.1 difference the plan did not list
  (`&`, `|`, `^` on booleans no longer throw; `!=` between equal strings flips like `==`): the plan's step 7 says to ask the user;
  (2) the release notes omit changes hosts will notice (Quartz 2 scheduler type, no bundled log4j, removed transitive libraries,
  Spring XML forms, the pool class); (3) a chat quote in the notes (reworded). Being fixed: (2), (3) and small nits; (1) waits
  for the user's answer.
- 2026-12-09 (operon): the user accepted the fourth BeanShell 2.1.1 difference found by the audit (the plan's step 7 required asking).
  It has two parts: (a) `&`, `|` and `^` between boolean values throw `EvaluationException` today and give a result on 2.1.1
  (for example `flag & true` gives 1, `(amount > 1) | off` gives 1, `true ^ true` gives 0), so only a guard that fails today starts
  working; (b) `!=` between equal strings is the mirror of difference 1: `s != "x"` with `s` = "x" is 1 today and 0 on 2.1.1.
  The plan's "three differences" are therefore four, everywhere they are listed (Approach, step 7, Decisions, the release notes).
  To build: a `d4` test method in `BsfExpressionEvaluatorCharacterizationTest` (the pre-upgrade 2.0b1 results kept as comments,
  as for `d1`-`d3`, and the 2.1.1 results asserted), and in the README release notes a fourth item for `&`/`|`/`^` and a mention
  of `!=` under item 1. No adapter: the plan forbids undoing 2.1.1's behaviour.
- 2026-12-09 (operon): IN PROGRESS / NEEDS RE-REVIEW — the user chose to move to Surefire 3.6.x, against the audit's and the
  driver's recommendation to keep 3.5.6, so no library stays below its latest version except BeanShell (the user's earlier choice).
  Surefire 3.6.x no longer reads TestNG suite files, so how tests are chosen changes: `testng.xml` and `testng-db.xml` are replaced
  by explicit selection in the build (and/or TestNG groups). The set of tests that run in each build must stay exactly the same
  (normal build: hoodox-commons 28, operon 59 with the 2 baseline failures, plugin 1; `-Pdb-tests`: operon 85 with 7 failures).
  Re-review first, then build.
- 2026-12-09 (operon): IN PROGRESS / RE-REVIEW DONE — Surefire 3.6.x re-reviewed by the owning team. Versions re-checked on
  Maven Central: surefire 3.6.1 (newest), TestNG 7.12.0 (newest; the TestNG engine 1.1.0 that Surefire adds needs 6.14.3+), and
  compiler 3.16.0, resources 3.5.0, jar 3.5.1, install 3.2.0, deploy 3.2.0, clean 3.5.0, enforcer 3.7.0, versions 2.26.0,
  plugin-plugin 3.16.0, jaxb2 4.3.1, wrapper 3.3.4 still the newest. Design: the two TestNG suite files are deleted and the same
  classes are listed as Surefire `<includes>` in `operon/pom.xml` (6 in the build, 2 appended by the `db-tests` profile); no
  test file changes, `testFailureIgnore` stays (Approach, *Code changes per step*, step 2; Implementation step 2). Proven in two
  scratch copies of the branch head (3.5.6 with suite files, and 3.6.1 with the include list), each with its own local Maven
  repository, on JDK 25 against the MySQL 9.7 service (reset before each `-Pdb-tests` run, stopped afterwards): the lists of
  executed test methods and their pass/fail results and exception types are identical, not just equal counts — normal build
  88 methods (hoodox-commons 28, operon 59, plugin 1; the 2 baseline failures), `-Pdb-tests` 85 operon methods (the 2 plus the 5
  `WorkflowEngineTest` tests); also identical with the class order reversed (`-Dsurefire.runOrder=reversealphabetical`). The
  expression test alone (`-Dtest=BsfExpressionEvaluatorCharacterizationTest`) runs 24 and passes; the versions report then shows
  only `bsh` 3.0.0 (Open question 4). What changes is reporting only: one report per class instead of `TestSuite.txt`, no TestNG
  HTML reports, data-provider runs numbered `[0]`-`[11]`, and a non-assertion exception counted as an error (normal build
  `Failures: 1, Errors: 1`, `-Pdb-tests` `Failures: 1, Errors: 6`). Found: Surefire's TestNG engine puts `bsh` 2.0b6 and
  `jcommander` 1.72 on the test JVM class path after the project's jars (test only, harmless, recorded in Approach and Risks).
  Updated: target table, *Decisions* (tests), Approach step 2 before/after, Implementation steps 1-2, Verification (per-step
  expected output, final checks, `-Pdb-tests` counts, the same-tests check), Risks. Nothing in the repo built or changed.
- 2026-12-09 (operon): IN PROGRESS — Surefire 3.6.1 built (commit 162e25b, on top of 1d787b7): `parent-pom/pom.xml` surefire 3.6.1,
  `operon/pom.xml` `<includes>` (6 classes; the `db-tests` profile appends 2 with `combine.children="append"`), `testng.xml` and
  `testng-db.xml` deleted; no test file changed. Same tests before and after, compared method by method with the plan's script in
  scratch copies of the previous commit (3.5.6, suite files) and of 162e25b, each with its own local Maven repository, JDK 25,
  MySQL reset before each `-Pdb-tests` run and stopped afterwards: normal build 88 methods, `-Pdb-tests` 85 operon methods, both
  `diff`s empty; not passed exactly as expected (`OpnmlJaxHelperTest#testCleanupWoped_OR_Split_forOperon` `AssertionError`,
  `CaseTypeManagerTest#testLoadCaseTypeManager` `ClassCastException`, and in the database build the 5 `WorkflowEngineTest`
  methods `BaseSystemException`); no `SKIPPED`, no Surefire `WARNING`. Summaries: hoodox-commons 28/0, operon `Tests run: 59,
  Failures: 1, Errors: 1`, plugin 1; `-Pdb-tests` `Tests run: 85, Failures: 1, Errors: 6` (the `uniq -c` output of the plan's
  report command matches the expected text; 8 per-class reports, no `TestSuite.txt`). The other final checks pass (class file
  major version 69, forbidden-pattern and `dependency:tree` greps empty, `bsh` 2.1.1 only, 8 `<include>` lines and no suite
  file, mapper checks and `norm` diff, 90 `Serializable` classes, `opnmlJAXB` builds offline with a dead proxy, expression test 24/24, versions
  report only `bsh` 3.0.0). Not re-run for this commit: the merge plugin's `generate` smoke from two clones (nothing it uses changed).
- 2026-12-09 (operon): scoped audit (opus) of the changes since the first audit: the build, the tests and the Surefire change are
  correct (identical executed-test lists before and after, in both builds; a fresh clone builds green). Found: (M2) a fifth
  BeanShell 2.1.1 difference, `==` between a Boolean attribute and `Boolean.TRUE`/`FALSE` when the attribute is a separate
  Boolean object (made with `new Boolean(true)` or read back by Java deserialization) gave 0 and now gives 1: for the user to
  decide; (M1) the release note overstates difference 1: `==` still compares objects, a guard literal is now the same object as
  an equal Java literal or constant, and strings made at run time still compare unequal; (L1) the README says Spring 7 no longer
  reads the DTD form: it still does, only `singleton="true"` and `<ref local>` fail; (L2) release notes lack: the merge plugin now
  needs Maven 3.10.2 and Java 25, the javax JAXB jars are no longer brought, `spring-context-support` and `spring-orm` are no
  longer brought, `xml-apis` is gone; (L3) added to Risks; and README test-command nits. M1, L1, L2 and the nits are being fixed;
  M2 waits for the user.
- 2026-12-10 (operon): the user accepted the fifth BeanShell 2.1.1 difference (finding M2 of the scoped audit): `==` between a
  Boolean attribute and `Boolean.TRUE`/`Boolean.FALSE`/`Boolean.valueOf(..)`, when the attribute is a separate Boolean object
  (made with `new Boolean(true)`, or read back by Java deserialization), gave 0 on 2.0b1 and gives 1 on 2.1.1 (`a == Boolean.TRUE`
  with `a = new Boolean(true)`); with the shared `Boolean.TRUE` it is 1 on both, so only a guard that is false today for a true
  value changes. The plan's differences are therefore five, everywhere they are listed. To build: a `d5` test method in
  `BsfExpressionEvaluatorCharacterizationTest` and a fifth item in the README release notes. No adapter.
- 2026-12-10 (operon): built as `b6b2a87` (test `d5`, README item 5; normal build 60 tests, database run 86, same known failures). Correction to the note above: the change is not only for a true value; `==` between two separate Boolean objects holding the same value is now true, so `a == Boolean.FALSE` with `a = new Boolean(false)` also flips from false to true.
- 2026-12-11 (operon): the user accepted the whitespace-only change in the merge plugin's output file.
- 2026-12-11 (operon): IN PROGRESS / NEEDS RE-REVIEW — Open question 4 answered by the user: move to BeanShell 3.0.0 (final,
  released 2026-12-03) instead of 2.1.1. The user was told what the planning comparison and BeanShell's own notes show: a map
  read like a field now works, some implicit conversions and a missing variable in string concatenation are now errors, error
  messages are worded differently, and the 2.x line gets no further work. The accepted exception to the no-behaviour-change
  rule therefore becomes BeanShell 3.0.0's own differences, each of which must be found, pinned by a test and named in the
  release notes. Re-review first, then build.
- 2026-12-11 (operon): IN PROGRESS / RE-REVIEW DONE — owning-team re-review of the move to BeanShell 3.0.0. `io.github.beanshell:bsh`
  3.0.0 is the newest on Maven Central (`latest`/`release`), SHA-1s of jar and POM match Central's, no advisory (OSV.dev, GitHub
  advisories), Apache-2.0, no transitive dependency, Java 8 class files that run on OpenJDK 25 without warnings.
  `BsfExpressionEvaluator.java` needs no change (same `Interpreter`/`EvalError` API; the branch builds with 3.0.0 in a scratch
  copy). Compared today's code (`cb1e300`, BSF 2.3.0 + bsh 2.0b1, OpenJDK 21 and 25) with the evaluator on 3.0.0 (OpenJDK 25)
  through `new BsfExpressionEvaluator(attributes).eval(expression)` on 631 cases: **every repo guard and every common Boolean
  guard shape is unchanged**; 63 cases differ only in message text; the others form the accepted differences D1-D16 (*Decisions
  → Expressions*). New compared with the 2.1.1 list: 2.1.1's D5 (`==` between separate Boolean objects) is gone on 3.0.0, and
  these appear — **guards that worked and now give another answer or fail**: `!=` between separate equal wrapper objects is now
  true (D5, e.g. `a != b` with two Integer 1000 attributes, or `a != Boolean.TRUE` with a deserialized `true`); strings built
  with `+` compare equal with `==` (D6); whole-number overflow no longer wraps (D7, `m + 1 > 0` with `Integer.MAX_VALUE` now
  true); `-5 >>> 28` gives -1 instead of 15 (D8); a `double` divided by zero now fails instead of giving Infinity (D9); typed
  variables refuse numbers that do not fit (D10); an undefined name in string `+` now fails (D11); `m{"nokey"} == null` is now
  false (D12); primitives in a guard (D13); block scope and `switch` on `null` (D14); **failing guards that now work**: map field
  access, varargs, BigDecimal arithmetic, compound-assignment narrowing, newer syntax (D10, D12, D16). Also found, already true of
  the built 2.1.1 state but not listed before: a missing guard expression gives `NullPointerException` instead of
  `EvaluationException` (D15), and varargs calls, the `-9223372036854775808L` literal and `"""` text now work. Thread safety
  and speed fine for the engine's one-evaluator-per-guard use (16 threads, 0 wrong results; 28 µs per evaluation against
  129 µs today). Surefire's TestNG engine still adds `bsh` 2.0b6 after `bsh-3.0.0.jar`; nothing in 3.0.0 names a class only
  2.0b6 has, and the expression test's own class loader sees only 3.0.0. The proposed test (`d1`-`d16`, 36 methods) passes on
  3.0.0 in the scratch copy; the normal build there gives operon `Tests run: 71, Failures: 1, Errors: 1` (the 2 baseline
  tests); `-Pdb-tests` is expected at 97 (not run: the database part is untouched). Updated: Context, versions table,
  *Decisions → Expressions* (candidates row, comparison, D1-D16 table, not-differences, why 3.0.0), Approach step 2 (test class
  path) and step 7 (*Step 7 again, for BeanShell 3.0.0*: pom, evaluator unchanged, test table and snippets, README), the release
  note text, Scope, Implementation steps 1, 7 and 11, Verification counts and checks, Risks, Open questions 1 and 4. Nothing in
  the repo built or changed. No decision is open; the build of step 7 for 3.0.0 is the next action.
