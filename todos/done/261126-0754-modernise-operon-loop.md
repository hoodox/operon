# Loop: Modernise Operon

**Initiating plan:** none — opened over existing plans
**Owner:** operon
**Tail entries:** waived — no deployment: Operon is a library with no test or live environment (agreed by the user, 2026-11-26)
**Status:** DONE

Run-list for this effort — one or many repos. **Load the `h:todo-plans`
skill before acting on this file — every time; it is the contract here.**

- Each repo works its next entry whose blockers are all `DONE`, from a driver
  already in that entry's own repo, under all the skill's gates (`APPROVED`
  before code, diagram approval, cross-repo edit rules). Never dispatch
  across repos; a genuine exception needs the user's approval three separate
  times, asked one at a time.
- **Any repo — in the loop or not — edits this file directly, even from
  another repo; no approval needed:** your own row, Status notes, a new row
  for work this effort needs (not just work found while on an entry; unsure
  → ask the user), a stale blocker status you verified (fix it before
  relying on it). Only the owner reorders or removes rows.
- **Update your entry every time something is done:** `IN PROGRESS` + dated
  note *before* starting; `DONE` + `[x]` + outcome *after* verification and
  the MR (where the repo requires one); MR raised, merged, deployed — as each
  lands. The loop never trails the work.
- `DONE` = implemented + verified + MR raised (where the repo requires one);
  it never waits on the merge. Keep the MR/Merged/In prod cells current and
  **pick up your next workable entry straight away** (none while the loop is
  parked — parking or picking moves this file and every entry not yet in
  `done/` together; see the skill's *Picking and parking*). Same-repo
  entries may share an MR whose description covers them all.
- The list is living: add new work at its dependency position. The two tail
  entries — nonprod smoke (full CRUD, every loop scenario at desktop and
  mobile width; add your scenarios when you join) and prod deployment (repo
  release order + readonly prod smoke) — always stay last, unless waived
  above. Done only when every entry, late additions included, is `DONE`.

**Closing the loop:** keep watching for new entries; whoever completes the
last one checks every entry is `DONE`, brings every `MR`/`Merged`/`In prod`
cell current (verified, not inferred), confirms every entry's plan is already
in its repo's `todos/done/` (plans are archived when they reach `DONE` —
`git mv` any straggler now, fixing links), sets **Status:** `DONE`, and
`git mv`s this file to the initiating repo's `todos/done/`.

## Run order
(Dependency order — blockers above. Work an entry only once everything it
depends on is DONE.)

| # | Plan | Repo | Status | MR | Merged | In prod | What |
|---|---|---|---|---|---|---|---|
| 1 | [x] [rebuild-hoodox-commons-module](261125-2110-rebuild-hoodox-commons-module.md) | operon | DONE | [#1](https://github.com/hoodox/operon/pull/1) | yes (`a51b5c0`) | n/a | Rebuild the missing jar as a module; build on JDK 21 with today's test results as the baseline (2 known failures, confirmed on the original toolchain). Waits on nothing |
| 2 | [x] [docker-postgres-database](261125-2111-docker-postgres-database-for-dev-and-test.md) | operon | DONE | [#2](https://github.com/hoodox/operon/pull/2) | yes (`be7efb5`) | n/a | Postgres in Docker for dev and test. Waits on nothing |
| 0 | [x] [upgrade-mysql-server](261127-2341-upgrade-mysql-to-a-supported-version.md) | operon | DONE | [#4](https://github.com/hoodox/operon/pull/4) | yes (`cb1e300`) | n/a | **Goes first.** Run Operon on a supported MySQL (9.7 LTS), behaviour kept. Waits on #1 |
| 4 | [x] [upgrade-java-libraries-maven](261125-2113-upgrade-java-libraries-and-maven-to-latest.md) | operon | DONE | [#5](https://github.com/hoodox/operon/pull/5) | yes (`3b4a43f`) | n/a | **Goes after #0, on MySQL (new order); re-planned 2026-12-08, built and audited 2026-12-09, waiting for one decision before merge.** OpenJDK 25, latest libraries and Maven, MyBatis 3, behaviour kept, except BeanShell 2.1.1's own expression differences, accepted by the user (BSF dropped). Version 2.0.0 at step 11. Waits on #1, #3 (#2 through #3) |
| 5 | [x] [fix-woped-cleanup-xor-split-and-subnet-doors](261213-1217-fix-the-woped-cleanup-for-xor-split-and-subnet-doors.md) | operon | DONE | [#6](https://github.com/hoodox/operon/pull/6) | yes (`6c53e09`) | n/a | The user's step after the migration: re-run the unit tests and fix what is needed. Two edits in `WopedJAXBHelper.java` (merge XOR-split groups; skip arcs at subnet doors), an exception to the no-behaviour-change rule chosen by the user, plus a test-only `db-tests` change (engine tests in a Surefire run of their own): all 88 database tests pass. Waits on #0, #4; blocks #3 |
| 3 | [x] [add-postgres-alongside-mysql](261125-2112-convert-operon-from-mysql-to-postgres.md) | operon | DONE | [#7](https://github.com/hoodox/operon/pull/7) | yes (`b5b09f2`) | n/a | Add PostgreSQL support alongside MySQL (MyBatis `databaseId`); MySQL unchanged. Waits on #0, #1, #2, #4, #5 (all DONE) |

## Status
- 2026-11-26 (operon): created at the user's request over the four modernisation plans. The whole loop is in `todos/backlog/`; nothing is approved or started. The retry-timer plan is deliberately not an entry: no entry waits on it and it is not modernisation work. Tail entries are awaiting the user's decision.
- 2026-11-26 (operon): both tail entries (nonprod smoke test, prod deployment) waived with the user's agreement — no deployment: Operon is a library with no test or live environment. Each plan's own build and test checks still apply. Publishing the built library to a new Maven repository is not part of this loop.
- 2026-11-26 (operon): #4 marked PLANNED / NEEDS RE-REVIEW — its BeanShell choice is being reviewed.
- 2026-11-26 (operon): #4 back to PLANNED (re-review done) — BeanShell target is now `io.github.beanshell:bsh` 2.1.1 (newest stable; 3.0.0 is still a release candidate), tested on Java 21 and 25. No change to the run order or to any other entry.
- 2026-11-26 (operon): owning-team re-review of every entry under the user's rule "modernisation keeps every feature behaving
  exactly as the code does today; no bug fixes" (after reading the design document `operon/documents/Operon_TechnicalDesign.pdf`).
  #1: the two `WopedJAXBHelper.java` fixes removed; the 2 failing tests are now a recorded baseline (re-run in a scratch copy).
  #3: the `Case.xml:230` typo fix and two non-required changes removed; trigger and seed now follow MySQL exactly. #4: the
  BeanShell step no longer flips behaviour and is on hold for the user; Spring step keeps today's proxies. #2: reviewed, only
  dependency status tags changed. #1, #3, #4 are `PLANNED / NEEDS RE-REVIEW` until the user answers #1's Open question 1 (and #4's Open question 1).
  Not in the loop and now on hold by the same rule: the two retry-timer plans (261124-1715, 261126-0816). No row order changed.
- 2026-11-26 (operon): handover note for a fresh session written (removed 2026-11-27, once the loop was dispatched).
- 2026-11-26 (operon): independent owning-team re-review of all four entries. #1's Open question 1 answered by evidence: on the
  original toolchain (Maven 3.0.5 on Java 6, 7 and 8, the poms' own library versions, MySQL 5.5 with the repo's schema and seed)
  the same 2 tests fail and the 5 database tests stop at the same cast, so the recorded baseline is today's behaviour. #1 and #3
  back to `PLANNED` (re-review done; #3 also got two Verification fixes); #2 `PLANNED` (schema checked on `postgres:19`); #4 stays
  `PLANNED / NEEDS RE-REVIEW` for its BeanShell question only (plus test-suite and grep fixes). No row order changed.
- 2026-11-26 (operon): #4 back to `PLANNED` (re-review done). The user chose BeanShell `io.github.beanshell:bsh` 2.1.1 ("lets
  move to 2.1.1"; fixes CVE-2016-2510): a deliberate exception to the no-behaviour-change rule, limited to BeanShell 2.1.1's own
  three differences (`==` on strings, methods of non-public JDK classes, error text), each pinned by a characterization test
  and named in a README release note; BSF and `bsh-bsf` are dropped; no adapters. #4's Open question 2 (version number) stays
  open and affects only its step 11. Every entry is now `PLANNED`; nothing is approved or picked. No row order changed.
- 2026-11-26 (operon): the user agreed to version 2.0.0 for #4 (its step 11). No user decision is outstanding on any entry.
- 2026-11-26 (operon): the user approved #1-#4 (APPROVED). The loop stays in `backlog/`; nothing is picked or started.
- 2026-11-26 (operon): loop picked from `backlog/` into `todos/` (loop file and #1-#4) on the user's go-ahead, which also starts the four approved plans in dependency order. Nothing dispatched yet: the new session does it.
- 2026-11-26 (operon): #1 IN PROGRESS — dispatched to a builder subagent. Builders run one at a time because #1 and #2 both edit `README.md` in the same working tree; #2 follows #1.
- 2026-11-26 (operon): the user gave standing self-approval to implement this loop to the end (`/loop` on this file: "You have self approval to get this implmented to the end"). The driver now carries on from entry to entry without asking. It covers the four entries only; the modernisation-only rule still applies.
- 2026-11-26 (operon): the user extended that approval: "this includes commit, push, mr and merge". For each entry, once its audit passes: push, raise a pull request into `master` and merge it with a merge commit. The repo is public, so the temporary handover note is to be left out of what is pushed.
- 2026-11-26 (operon): #1 IN PROGRESS / NEEDS RE-REVIEW — built (`5fbec9d`, local); the audit found a missed build blocker (generated JAXB classes only sometimes `Serializable`) and an encoding fault in the rebuilt `ConfigurationHelper`. Re-review first, then fix and re-audit. #2-#4 wait.
- 2026-11-26 (operon): #1 re-review done (opus). Root cause of the build difference proven: the old JAXB generator (xjc 2.1.13) places the `Serializable` setting by a hash of each clone's folder path, also on Java 6-8. Fix, the `xml.xsd` local copy, and the encoding, `ClassCache` and test corrections are new step 8; back to the builder. #4 got the same guard and checks (its own re-review done, `APPROVED / RE-REVIEW DONE`); its row's stale "version number still open" text corrected (2.0.0 was agreed). No row order changed.
- 2026-11-27 (operon): #1 DONE — step 8 built; the second audit found no violations and every Verification item passes. PR [#1](https://github.com/hoodox/operon/pull/1) raised. The temporary handover note was dropped from the unpushed history before the first push (new SHAs: `51ab8a9`, `8c38c6b`). Next: #2.
- 2026-11-27 (operon): #1 merged — PR #1, merge commit `a51b5c0` on `master` (checked: `8c38c6b` is an ancestor of `origin/master`).
- 2026-11-27 (operon): #2 IN PROGRESS — dispatched to a builder subagent on branch `modernise-operon-2-postgres-docker`.
- 2026-11-27 (operon): #2 IN PROGRESS / NEEDS RE-REVIEW — built (`baa1030`, local); its health check can pass before the host can connect. Re-review first.
- 2026-11-27 (operon): #2 re-review done (opus) — the health check now connects over TCP (`-h 127.0.0.1`), so it cannot pass during first-start initialisation; built as `9979bec`.
- 2026-11-27 (operon): #2 DONE — independent audit: no code violations, every Verification item re-run and passed. Next: #3.
- 2026-11-27 (operon): #2 merged — PR #2, merge commit `be7efb5` on `master` (checked: `9979bec` is an ancestor of `origin/master`).
- 2026-11-27 (operon): #3 IN PROGRESS — dispatched to a builder subagent on branch `modernise-operon-3-mysql-to-postgres`.
- 2026-11-27 (operon): #3 IN PROGRESS / NEEDS RE-REVIEW — built (`870b109`, local); the plan missed that two inserts rely on MySQL filling a NULL date with the current time. Re-review first; #4 waits.
- 2026-11-27 (operon): #3 re-review done (opus) — full audit of the SQL against MySQL: four differences to close (NULL dates; fractions of a second; the database's "now"; row order of selects without `order by`), all in the schema and SQL map, new task 8; back to the builder. #4 gained the matching test pins and checks (its own re-review done, still `APPROVED / RE-REVIEW DONE`).
- 2026-11-27 (operon): #3 IN PROGRESS / NEEDS RE-REVIEW — built through `b4ff368` (local); the audit found four remaining differences from MySQL (cron matching ignoring case, startup read isolation, one list order, configuration name matching). Not pushed. Re-review first.
- 2026-11-27 (operon): #3 re-review done (opus) — all four audit findings confirmed, plus more of the same kinds; new task 10; back to the builder. One decision asked of the user: whether to leave MySQL's accent-insensitive matching of configuration file names uncopied. The build goes on; the #3 merge waits for the answer. #4 re-reviewed to preserve the new rules (`APPROVED / RE-REVIEW DONE`).
- 2026-11-27 (operon): #3 IN PROGRESS / NEEDS RE-REVIEW — built through `cdf39a2` (local); the audit found remaining differences in how overlapping transactions behave, two of them added by task 10 itself. A user decision is needed on the transaction setting. #3 is not DONE, so #4 does not start.
- 2026-11-27 (operon): #3 re-review (opus) confirmed the audit and designed the fix for jobs started before their transaction commits (#3 task 11: 0 failures in 300 real Quartz trials on every setup). The loop is **paused for the user**. #3 holds two decisions, asked one at a time: (1) asked: leave or copy MySQL's accent-insensitive matching of configuration file names; (2) not yet asked: which transaction behaviour to use (#3 Open question 2; the re-review recommends C2). Task 11 is not built yet: it will be built and audited together with the chosen option (task 12). Where things stand: #3 is on local branch `modernise-operon-3-mysql-to-postgres`, commits `870b109`..`cdf39a2` plus plan updates, not pushed. #4 has not started and needs the chosen option carried into it.
- 2026-11-27 (operon): the user answered #3's accented-letters question: to leave it as it is. Next to the user: #3 Open question 2 (transaction behaviour).
- 2026-11-27 (operon): the user answered #3's transaction question: to do the plain migration — option A (Postgres's default, task 10's isolation code removed, no start-up snapshot), plus the retry fix (#3 task 11). Behaviour under colliding transactions is not pursued further. The loop resumes. #4 must drop the isolation and `40001` carry-over notes and keep task 11 (to be re-reviewed before #4 starts).
- 2026-11-27 (operon): the user asked to migrate first, then re-run the unit tests and fix what is needed. Order: finish #3 and #4, then re-run the unit tests and go through what fails with the user. Nothing is filed for that yet.
- 2026-11-27 (operon): **new order, by the user:** upgrade the libraries on MySQL first, make sure it still works, and do the Postgres change last. #4 (Java, libraries, Maven) now goes first, on MySQL, from `master`; #3 (MySQL to Postgres) goes last. This replaces the earlier plan to merge #3 next: **#3 is not to be pushed or merged now.** Its running build (tasks 11 and 12 A) may finish as local commits, kept for later. #4 was written to follow #3, so it must be re-planned and re-reviewed before any build, including how it tests against MySQL; #3 will need re-review after #4. Run order, rows, statuses and dependency tags are to be updated with that re-plan.
- 2026-11-27 (operon): the user asked to upgrade MySQL or MariaDB first if that is needed. It is needed (the latest MySQL driver targets 8.4 or newer, by its developer guide; the committed schema script uses syntax newer servers reject). New entry #0 (upgrade MySQL, target 9.7 LTS, MySQL kept rather than MariaDB because the code and design use MySQL) added on the user's instruction. Order now: #0, then #4, then #3 (#1 and #2 are done). #4 marked `APPROVED / NEEDS RE-REVIEW`.
- 2026-11-27 (operon): **goal of the last step changed by the user:** Operon should work with both MySQL and Postgres by changing only the data-mapping layer (later clarified as MyBatis). #3 becomes *add Postgres support alongside MySQL* (MySQL stays supported; this replaces "Postgres instead of MySQL"). Per database: SQL map statements (MyBatis `databaseId` after #4), Spring wiring (driver, URL, id generators), schema and seed scripts. Shared: engine code, including the retry fix, and the `hoodox-commons` lookup. #3's MySQL scripts are not to be deleted. #3 is re-planned after #4.
- 2026-11-27 (operon): the user clarified that the data-mapping layer means MyBatis, to do the MySQL step first, and to make no code changes. (1) The both-databases idea means the **MyBatis** layer (after #4). (2) **No code changes until the user says otherwise**: the standing self-approval to build is suspended; #0 is planned only and stays `PLANNED`. The #3 builder was stopped part-way through tasks 11 and 12 A; its edits are uncommitted, untested and unpushed in the working tree of branch `modernise-operon-3-mysql-to-postgres` (staged: `CaseSqlMapDao.java`, `Audit.java`, `WorkflowCoreEngine.java`; unstaged: `WorkflowCoreEngineImpl.java`), left as they are. `master` is unaffected.
- 2026-11-28 (operon): #0 plan written (opus), `PLANNED`: MySQL 9.7 LTS with Connector/J 26.10.0; server settings, schema script, SQL map, test config, compose and scripts; no Java source change. Waits for the user; nothing is to be built until then.
- 2026-12-01 (operon): the user approved #0. #0 APPROVED, then IN PROGRESS on branch `modernise-operon-0-mysql-upgrade`. The no-code-changes hold is lifted for #0 only; build, audit and local commits go ahead, and push, pull request and merge are confirmed with the user first. #3's stopped work is now kept as a local commit marked unfinished and untested (`9fa7b69`, branch `modernise-operon-3-mysql-to-postgres`, not pushed).
- 2026-12-01 (operon): #0 built (`db43950`, local) and independently audited: can be merged as is; two small differences from MySQL 5.5 recorded in the plan (list order in one small-table case; two kinds of character). Waiting for the user before push, pull request and merge.
- 2026-12-08 (operon): #0 DONE — PR [#4](https://github.com/hoodox/operon/pull/4) raised. Accepted by the user: list order in one small-table case; emoji and U+FFFD stored as `?` slightly differently. Merge follows on the user's say-so (given: "reword and merge" in words, reworded here). Next: #4 re-plan on MySQL.
- 2026-12-08 (operon): #0 merged: PR #4, merge commit `cb1e300` on `master` (checked: `db43950` is an ancestor of `origin/master`). Next: #4 is re-planned for MySQL 9.7 (planning only, no code change).
- 2026-12-08 (operon): #4 re-planned (opus) for MySQL 9.7, `APPROVED / RE-REVIEW DONE` in the plan header, no Postgres assumptions left; proved by running on a scratch copy: all 33 DAO methods give the same results through MyBatis 3 / Spring 7 / HikariCP as through iBATIS. Not built: the user's go-ahead for #4 is asked first. Two small questions from the re-plan (BeanShell 3.0.0, database error wording) have defaults and do not block steps 0-6.
- 2026-12-09 (operon): the user approved building #4. #4 IN PROGRESS on branch `modernise-operon-4-upgrade`; build, audit and local commits go ahead; push, pull request and merge are confirmed with the user first.
- 2026-12-09 (operon): #4 built (12 local commits on `modernise-operon-4-upgrade`) and independently audited: nearly ready to merge. One decision for the user before merge: a fourth BeanShell 2.1.1 difference. Small fixes (release notes, test clean-up) are in progress. Nothing pushed.
- 2026-12-09 (operon): the user accepted #4's fourth BeanShell 2.1.1 difference (boolean `&`, `|`, `^` now work; `!=` on equal strings flips like `==`). A test method and two release-note lines are being added. Next to the user: the surefire version choice, then the small questions, then push.
- 2026-12-09 (operon): the user chose Surefire 3.6.x over keeping 3.5.6. #4 is `IN PROGRESS / NEEDS RE-REVIEW` until the new way of choosing tests is planned and proved; then a builder applies it and a narrow audit checks it. Nothing pushed.
- 2026-12-09 (operon): #4's scoped re-audit: code, tests and build fine; one more BeanShell 2.1.1 difference (boolean `==` with `Boolean.TRUE` on separate Boolean objects) is for the user; README wording fixes in progress. Not pushed.
- 2026-12-10 (operon): the user accepted #4's fifth BeanShell 2.1.1 difference; test and release-note line being added. Then the remaining small choices, one at a time, then push.
- 2026-12-11 (operon): the user chose BeanShell 3.0.0 over 2.1.1 for #4. #4 is `IN PROGRESS / NEEDS RE-REVIEW` until the differences from today are found and planned; then a builder and a narrow audit. Also decided: the merge plugin's whitespace-only change accepted.
- 2026-12-11 (operon): the user chose to stay on BeanShell 2.1.1 after the 3.0.0 comparison. #4 back to `IN PROGRESS / RE-REVIEW DONE`; one small fix (a missing guard must raise the same exception as today) and one release-note line are being added.
- 2026-12-11 (operon): #4 DONE: PR [#5](https://github.com/hoodox/operon/pull/5) raised after three audits. Merge follows. Next: #3, adding Postgres alongside MySQL, to be re-planned on the new code (MyBatis `databaseId`).
- 2026-12-11 (operon): #4 merged: PR #5, merge commit `3b4a43f` on `master` (checked: the branch tip `9fb6390` is an ancestor of `origin/master`). #0, #1, #2 and #4 are done and merged. Left: #3 (add Postgres alongside MySQL), to be re-planned on the new code; then the user's step: re-run the unit tests and go through what fails.
- 2026-12-13 (operon): new entry #5 (fix the WoPeD clean-up for XOR splits and subnet doors) added between #4 and #3, `PLANNED`, on branch `modernise-operon-5-woped-cleanup`: the user's step after the migration (re-run the unit tests and fix what is needed). The user chose on 2026-12-13 to fix both baseline failures, as an explicit exception to the no-behaviour-change rule. Proved on scratch copies: the normal build goes from `operon` 62 run, 1 failure, 1 error to 0 and 0; no net that loaded before changes (none did), the sample net with the `MarketSurvey` subnet now loads, nets with XOR splits are merged as intended, the merge plugin output is unchanged. Not set to `APPROVED`: the 5 engine tests now pass when run on their own, but in the full `-Pdb-tests` run they fail at start-up on another test's rows (#5's Open question 1, for the user). #3 now also waits on #5.
- 2026-12-13 (operon): #5 APPROVED. The user answered #5's question: fix the engine tests' test interplay in #5 too, with a test-only change (the engine tests get a Surefire run of their own in the `db-tests` profile; the DAO test leaves no rows behind, its fixture was only in the database while the engine tests ran). Proved on fresh throwaway databases: 88 run, 0 failures, 0 errors, in both orders of the two runs; the engine tests take about 6 to 9 minutes. #5 also records an independent review of the two edits against the design document (the design supports both) and an optional open question (run the clean-up only on WoPeD files; default: unchanged). The user approved the two edits and the test-only fix. Not started.
- 2026-12-13 (operon): #5 IN PROGRESS on branch `modernise-operon-5-woped-cleanup`.
- 2026-12-13 (operon): #5 DONE: PR [#6](https://github.com/hoodox/operon/pull/6) raised after an audit with no violations. Merge follows. Left: #3 (add Postgres alongside MySQL).
- 2026-12-13 (operon): #5 merged: PR #6, merge commit `6c53e09` on `master` (checked: its code commit `4685371` and the branch tip are ancestors of `origin/master`). The two failing unit tests now pass and the 5 engine tests pass in the full database run (88 of 88): the engine is covered end to end on the new libraries and MySQL 9.7. Left: #3 (add Postgres alongside MySQL), being re-planned on the new code.
- 2026-12-13 (operon): #3 re-planned by the owning team (opus) on `master` `6c53e09` as *Add PostgreSQL support alongside MySQL*, the plan file rewritten in place (same filename); `PLANNED`, the old approval replaced. Per the user's decisions: Postgres beside MySQL through the MyBatis layer (13 statements marked `databaseId="postgres"`, Postgres Spring wiring with sequences, Postgres schema with a case-insensitive collation and a date trigger, Postgres seed); MySQL files and statements unchanged; one shared engine fix (retry and resume jobs start after their transaction ends, re-designed for Quartz 2 and Spring 7); no isolation code; accents not copied; 10 remaining differences listed in one line each. Proved in a scratch copy: 88 of 88 database tests pass on MySQL 9.7 and on Postgres 19 (`-Pdb-tests,postgres`), 62 in the normal build; the retry fix with real Quartz: Postgres 20 failures in 300 today, 0 with the fix; MySQL 0 and 0. One open question for the user (whether Operon brings the Postgres driver to every host). Waiting for the user's approval; nothing built.
- 2026-12-14 (operon): the user approved building #3 (Postgres alongside MySQL), default for the one open question (Operon brings the PostgreSQL driver). #3 IN PROGRESS on branch `modernise-operon-3-postgres-support`; build, audit and local commits go ahead; push, pull request and merge are confirmed with the user first.
- 2026-12-15 (operon): #3 DONE: PR [#7](https://github.com/hoodox/operon/pull/7) raised after an audit with no violations. Merge follows. After the merge: close the loop (all six entries DONE; the two tail entries are waived).
- 2026-12-15 (operon): #3 merged: PR #7, merge commit `b5b09f2` on `master` (checked: the branch tip `840e7c6` is an ancestor of `origin/master`). All six entries (#0, #1, #2, #3, #4, #5) are DONE and merged; every MR and Merged cell is verified; the tail entries are waived (a library with no environments, agreed 2026-11-26) so there is nothing in prod. The loop is closed: **Status DONE** and archived to `todos/done/`.
