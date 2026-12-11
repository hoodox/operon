# operon
## Operon Design
See [Operon Design](operon/documents/Operon_TechnicalDesign.pdf)

## Building
You need OpenJDK 25 (Ubuntu package `openjdk-25-jdk`); the Maven wrapper downloads Maven 3.10.2, so nothing else is installed. Point
`JAVA_HOME` at the JDK (on Ubuntu, `export JAVA_HOME=/usr/lib/jvm/java-25-openjdk-amd64`). From the repo root:

    ./mvnw -B clean install

The database tests are left out of the normal build. `-Pdb-tests` adds them; they run against the MySQL database below, which
they empty first, so reset it before a run:

    scripts/operon-mysql.sh reset
    ./mvnw -B -Pdb-tests -pl operon verify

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

## Local database (PostgreSQL in Docker)
You need Docker with Compose v2. From the repo root:

    scripts/operon-db.sh up       # start; loads the schema on first start
    scripts/operon-db.sh down     # stop; keeps the data
    scripts/operon-db.sh reset    # drop the data and start again with a fresh schema
    scripts/operon-db.sh psql     # open psql on the database

Connect with `jdbc:postgresql://localhost:15432/tailorit`, user and password `tailorituser` (throwaway values, for local
use only). To use another port, set `OPERON_DB_PORT`, for example `OPERON_DB_PORT=25432 scripts/operon-db.sh up`.

The schema loads only on first start, so run `scripts/operon-db.sh reset` after editing a script under
`operon/src/resources/META-INF/db/postgres/`. `reset` deletes all data in this database.

Until [Plan 3](todos/261125-2112-convert-operon-from-mysql-to-postgres.md) is done, the database tests still run against the
MySQL database above, not this one. With JDK 25 (see Building), run `./mvnw -B clean install` once first (the next command builds
only `operon` and takes the other modules from your local Maven repository), then:

    scripts/operon-mysql.sh reset
    ./mvnw -B -Pdb-tests -pl operon verify

`reset` starts the database. That run has 7 known failures, the baseline from before the upgrade, which Surefire reports as
"Failures: 1, Errors: 6": the 5 `WorkflowEngineTest` tests (a `ClassCastException` from `TransitionType` to `PlaceType` while
loading the sample net) and 2 tests that need no database, `OpnmlJaxHelperTest.testCleanupWoped_OR_Split_forOperon` (the
failure) and `CaseTypeManagerTest.testLoadCaseTypeManager` (an error). The other tests pass. The normal build reports those 2
as "Failures: 1, Errors: 1".

## Release notes

### Guard expressions now run on BeanShell 2.1.1
Guard expressions on out-arcs now run on BeanShell `io.github.beanshell:bsh` 2.1.1 instead of BSF 2.3.0 with BeanShell 2.0b1
(which falls in the range of CVE-2016-2510). The `bsf:bsf` and `bsh:bsh-bsf` jars are no longer dependencies. Guards that are a
bare Boolean attribute name, as in every net shipped with Operon, behave as before. Seven things differ:
1. `==` between strings still compares objects, not text, but BeanShell now shares one String object per literal text, as Java
   does. So `status == "APPROVED"` with a String attribute `status` that holds a Java string literal, a constant or an interned
   string used to be false (arc not taken) and is now true (arc taken); `s == String.valueOf("x")` and `"x" == "x"` flip the same
   way. With a string made at run time, such as `new String("APPROVED")` or text read from a database or a form, it is false on
   both versions. `!=` is the mirror: `s != "x"` with `s` = "x" (a literal) used to be true and is now false. Check any guard
   that compares strings with `==` or `!=`, and use `.equals` instead.
2. A method on a JDK object whose class is not public now works, e.g. `Collections.unmodifiableMap(m).get("k")`; it used to fail
   with an `EvaluationException`.
3. The text of an `EvaluationException` after "Error in the expression <expr> : " is now BeanShell 2.1.1's own message (e.g.
   "In file: inline evaluation of: ..." instead of "BeanShell script error: Parse error ..."). The exception type, error code
   and prefix are unchanged.
4. `&`, `|` and `^` between boolean values used to throw an `EvaluationException` ("unimplemented binary operator") and now give
   a result, e.g. `flag & true` with `flag` = true is 1 and `true ^ true` is 0. Only a guard that fails today starts working.
5. `==` against a Boolean read from a field or method, such as `Boolean.TRUE`, `Boolean.valueOf(..)` or `m.get("k")`, is now
   true when both sides hold the same value, even if they are separate objects; `a == b` between two attributes is unchanged.
   For example, with an attribute `a` made with `new Boolean(true)`, or read back by Java deserialization, `a == Boolean.TRUE`
   used to be false (arc not taken) and is now true (arc taken). Guards such as `a`, `a == true`, `a != Boolean.TRUE` and
   `a == new Boolean(true)` give the same result as before.
6. A whole number too big for `int` (but not for `long`), written without `L`, which Java does not allow, used to throw an
   `EvaluationException` and now silently wraps around: `99999999999` gives 1215752191, and `3000000000 > 0` is false. Write `3000000000L`.
7. Some Java that used to throw an `EvaluationException` now runs, e.g. `Arrays.asList(1, 2).size() == 2` (a varargs call) and
   `x = new ArrayList<String>(); x.isEmpty()`.
Unchanged: a guard attribute whose value is `null` still fails with a `NullPointerException`; guard expressions can still run any
Java, so net files must come from a trusted source.

### Data access now runs on MyBatis 3 and Spring 7
`com.hoodox.operon.persistence.ibatis.sqlmapdao.CaseSqlMapDao` (iBATIS 2) is replaced by
`com.hoodox.operon.persistence.mybatis.CaseMyBatisDao` (MyBatis 3); the SQL is unchanged. In your Spring XML:
- replace the `SqlMapClientFactoryBean` with `org.mybatis.spring.SqlSessionFactoryBean` (`configLocation`
  `classpath:com/hoodox/operon/persistence/mybatis/mybatis-config.xml`, `mapperLocations`
  `classpath:com/hoodox/operon/persistence/mybatis/CaseMapper.xml`) and give the DAO bean the new class and a
  `sqlSessionFactory` property;
- on the four `MySQLMaxValueIncrementer` beans set `useNewConnection` to `false` (Spring 5 and later default to `true`); `false`
  takes ids on the transaction's connection, as before.
- change the Spring XML forms Spring 7 rejects: the `singleton="true"` attribute (singleton is the default; otherwise `scope=`)
  and `<ref local="x"/>` (use `<ref bean="x"/>` or the `ref="x"` attribute) both fail to load, with either the DTD or the XSD
  header. Spring 7 still reads the `<!DOCTYPE beans ...>` DTD header, but the `spring-beans` XSD root element is the one to use;
- replace `org.apache.commons.dbcp.BasicDataSource`, which Operon no longer brings, with another connection pool. Operon's own
  test wiring uses HikariCP (`com.zaxxer.hikari.HikariDataSource`, which is a dependency of Operon).
Errors from the database are still Spring `DataAccessException`s of the same types, with the same SQL error code, but their
message text is MyBatis's instead of iBATIS's; a duplicate key is now `DuplicateKeyException`, a subclass of the
`DataIntegrityViolationException` it used to be. Operon now needs Java 25, Spring 7 and `jakarta.xml.bind`.
Also visible to a host:
- `Operon.getScheduler()` now returns a Quartz 2 `org.quartz.Scheduler` (Quartz 2.5.2) instead of a Quartz 1.8.6 one; code that
  uses its API or Quartz 1 trigger classes needs the Quartz 2 equivalents.
- Operon no longer brings log4j or `slf4j-log4j12`. It logs through SLF4J 2 (`slf4j-api` 2.0.20) and ships no logging backend, so
  your application needs its own SLF4J 2 backend (the tests use Logback).
- These libraries are no longer dependencies of Operon, so add any you use yourself: commons-lang 2 (Operon now uses
  commons-lang3), commons-collections, commons-dbcp, commons-pool, commons-beanutils, commons-digester, commons-dbutils, Xerces,
  `javax.activation` (JAXB now brings `jakarta.activation`), `xml-apis` (it came with commons-dbcp), iBATIS and the Spring 2
  jars `spring`, `spring-context-support` and `spring-orm` (Operon now uses the Spring 7 modules `spring-context`, `spring-jdbc`
  and others).
- The JAXB jars changed from `javax` to `jakarta`: `javax.xml.bind:jaxb-api` 2.1, `com.sun.xml.bind:jaxb-impl` 2.3.9 and
  `jakarta.xml.bind-api` 2.3.3 are no longer brought; Operon now brings `jakarta.xml.bind-api` 4.0.6 and
  `org.glassfish.jaxb:jaxb-runtime` 4.0.9. `OpnmlJAXBHelper` and the generated classes use `jakarta.xml.bind` types.
- The merge plugin (`maven-operon-woped-merge-plugin`) now requires Maven 3.10.2 and Java 25 (its `plugin.xml` said Maven 2.0 and
  Java 1.8).
