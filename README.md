# operon
## Operon Design
See [Operon Design](operon/documents/Operon_TechnicalDesign.pdf)

## Building
You need OpenJDK 25 (Ubuntu package `openjdk-25-jdk`); the Maven wrapper downloads Maven 3.10.2. Point `JAVA_HOME` at the JDK
(on Ubuntu, `export JAVA_HOME=/usr/lib/jvm/java-25-openjdk-amd64`). From the repo root:

    ./mvnw -B clean install

The database tests are left out of the normal build. `-Pdb-tests` adds them; they run against the MySQL database below
(`scripts/operon-mysql.sh up` first).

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

Once [Plan 3](todos/261125-2112-convert-operon-from-mysql-to-postgres.md) is done, the tests use this database with
`mvn -B -Pdb-tests verify`.
