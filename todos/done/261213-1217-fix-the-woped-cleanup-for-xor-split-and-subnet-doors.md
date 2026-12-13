# Plan: Fix the WoPeD clean-up for XOR splits and subnet doors

**Status:** DONE
**Loop:** [Modernise Operon](../261126-0754-modernise-operon-loop.md)

## Context

Every time Operon loads a workflow net (`CaseTypeManager` → `OpnmlJAXBHelper.createCase`, `OpnmlJAXBHelper.java:197`), it first
runs a WoPeD clean-up, `WopedJAXBHelper.prepareWopedForOperon`. WoPeD (the Petri-net editor the nets are drawn in) saves one
branching task as several transitions: an XOR split `t1` with two exits is saved as `t1_op_1` and `t1_op_2`, both tagged
`<operator id="t1" type="104"/>`. The clean-up is meant to merge each such group back into one transition (`t1_op_1`), move the
arcs of the others onto it and drop the copies. The design document (`operon/documents/Operon_TechnicalDesign.pdf`, section 5.2)
describes an XOR split ("explicit OR split") as **one** transition whose out-arcs carry guards, and section 4.4 describes a
subnet as a net whose start and end are reference places (an "InReference" and an "OutReference" place: the subnet's doors to
its parent net).

Two faults in that clean-up make two of the repo's original tests fail on `master` (recorded as the baseline in
[Plan 1, *Test results today*](261125-2110-rebuild-hoodox-commons-module.md); unchanged through #0 and #4):

1. **XOR splits are never merged.** The list of operator types to merge names `AND_join_XOR_split` (108) twice and never
   `XOR_split` (104). So `OpnmlJaxHelperTest.testCleanupWoped_OR_Split_forOperon` (net `META-INF/OR-Split.pnml`, two transitions
   `t1_op_1` / `t1_op_2` sharing operator `t1`, type 104) fails at `OpnmlJaxHelperTest.java:100`: 2 transitions where the test
   expects 1. The code's own comments (`WopedJAXBHelper.java:98`, `OpnmlJAXBHelper.java:187-189`) and the error texts of
   `WopedDuplicateTransitionHolder` ("OR-Split=104 or XOR-Join=105") all say 104 is meant to be merged, and the rest of the code
   already handles 104 (`WopedDuplicateTransitionHolder`, `OperonJaxbElementCreator.java:143`).
2. **A net with a subnet cannot load.** The step that finds arcs touching WoPeD's helper "center places" assumes every arc has a
   plain place at one end. An arc that starts at a subnet's door (a `referencePlace`, which JAXB gives as `ReferencePlaceType`,
   not a `PlaceType`) makes it cast the arc's other end, a transition, to a place: `ClassCastException` at
   `WopedJAXBHelper.java:324`. The design's own sample net (`META-INF/ExampleNetNonWopedFormat.xml`, section 5.5, subnet
   `MarketSurvey`, arc `sa1 source="Sin" target="CallCustomer"` at line 545) hits it, so
   `CaseTypeManagerTest.testLoadCaseTypeManager` fails, and the 5 `WorkflowEngineTest` database tests (which load the same net
   from the seed data) cannot start. The net-loading code itself already handles arcs at reference places
   (`OpnmlJAXBHelper.java:686`, `:778`); only the clean-up does not.

An independent review of the two edits against the design document (2026-12-13, its diagrams read as images) found that the
design supports both (details and page numbers in *Approach → What the design says*): the design draws an explicit OR split as
one transition with guarded exit arcs, and treats a subnet's InReference and OutReference places as places that arcs connect to.

**This plan is an explicit exception to the rule of this effort** (modernisation keeps every feature behaving as the code does
today; no bug fixes). The user chose on 2026-12-13, after the migration (#0, #4), at the step where the unit tests are re-run and
what fails is fixed, to fix both faults. The two edits restore what the code's own comments and the original author's tests
describe; nothing else in the production code changes.

With the two edits the 5 engine tests get past loading the sample net and pass when run on their own, but in the full
`-Pdb-tests` run they fail at engine start-up because another test class's rows are in the database at that moment (*Approach →
What the proof showed*). The user chose on 2026-12-13 to fix that here too, with a **test-only change**: the engine tests get a
Surefire run of their own in the `db-tests` profile (*Approach → Test-only change*). No production code changes for it.

Intended outcome: the normal build has no failing test (`operon` 62 run, 0 failures, 0 errors), and the full `-Pdb-tests` run
passes all 88 tests, the 5 engine tests included.

Not a data-touching plan: no table, column, query or stored row changes (tiny/no data effect), so there is no
`## Tables involved`.

## Approach

Two small edits in one file, `operon/src/main/java/com/hoodox/operon/helper/jaxb/woped/WopedJAXBHelper.java`, and one test-only
change in `operon/pom.xml` (line numbers of `master` `3b4a43f`).

### Edit 1: merge XOR-split (104) groups

**Before** (`WopedJAXBHelper.java:6-7`, imports):

```java
import static com.hoodox.operon.helper.jaxb.woped.WopedConst.TRANSITION_OPERATOR_XOR_join_AND_split;
import static com.hoodox.operon.helper.jaxb.woped.WopedConst.TRANSITION_OPERATOR_XOR_split_join;
```

**After** (one import added between them, keeping the alphabetical order):

```java
import static com.hoodox.operon.helper.jaxb.woped.WopedConst.TRANSITION_OPERATOR_XOR_join_AND_split;
import static com.hoodox.operon.helper.jaxb.woped.WopedConst.TRANSITION_OPERATOR_XOR_split;
import static com.hoodox.operon.helper.jaxb.woped.WopedConst.TRANSITION_OPERATOR_XOR_split_join;
```

**Before** (`WopedJAXBHelper.java:110-114`; line 112 repeats line 110):

```java
				if ((operatorType == TRANSITION_OPERATOR_AND_join_XOR_split)
						|| (operatorType == TRANSITION_OPERATOR_XOR_join)
						|| (operatorType == TRANSITION_OPERATOR_AND_join_XOR_split)
						|| (operatorType == TRANSITION_OPERATOR_XOR_join_AND_split)
						|| (operatorType == TRANSITION_OPERATOR_XOR_split_join)) {
```

**After** (only line 112 changes; it becomes line 113 because of the import):

```java
						|| (operatorType == TRANSITION_OPERATOR_XOR_split)
```

Replacing the repeated line (rather than adding a sixth) is the narrowest change: the repeat has no effect today, and the list
then names the five operator types the comment and the error texts mean.

### Edit 2: skip arcs whose ends are not plain places

**Before** (`WopedJAXBHelper.java:319-329`, in `_getCenterPlaceArcs`):

```java
			if (anArc.getSource() instanceof PlaceType) {
				aPlace = (PlaceType) anArc.getSource();

			} else {
				// target must be a place then
				aPlace = (PlaceType) anArc.getTarget();
			}

			if (aPlace.getId().startsWith(PLACE_ID_center_place)) {
				centerPlaceArcs.add(anArc);
			}
```

**After** (lines 322 and 327 change; 323 and 328 after Edit 1):

```java
			} else if (anArc.getTarget() instanceof PlaceType) {
```

```java
			if (aPlace != null && aPlace.getId().startsWith(PLACE_ID_center_place)) {
```

An arc from or to a reference place is never a center-place arc (center places are plain `<place>` elements, which step 6 of
the clean-up removes from `getPlace()` only), so skipping it gives the result the clean-up means. Every arc with a plain place
at either end is handled exactly as today.

### Other casts checked

- In the clean-up: `_updateArcArcReferencesWithKeepTransition` (`WopedJAXBHelper.java:216-226`) casts only after `instanceof`;
  `_getCenterPlaces` (`:343-354`) reads `getPlace()`, a list of `PlaceType`, no cast; `WopedDuplicateArcHolder` builds its key
  from the arc ends' `toString()`, no cast. Line 320 is guarded by `instanceof`. So `:324` is the only cast of an arc end in the
  clean-up, and it is reached on every net (step 5 of `_cleanupDuplicateArcsAndTransitions`, also for every subnet).
- Outside the clean-up, in the load step that runs after it: `OpnmlJAXBHelper.java:369` (`referencePlace` `ref` to `PlaceType`)
  and `:657`, `:672`, `:691`, `:706`, `:727`, `:742`, `:782` (arc ends). They are reached for every net that gets past the
  clean-up and `createCase`; none of them failed on any net in the repo (see below), and none is changed. Of these, only `:369`
  is not guarded by an `instanceof`; it is safe by the design, because a reference place always refers to a place of the parent
  net (section 4.4).

### Test-only change: the engine tests in a Surefire run of their own

**Why the engine tests fail in the full run** (found while planning, see *What the proof showed*): nothing is *left behind*.
`CaseDaoCharacterizationTest` empties all 8 `operon_*` tables in `@BeforeClass` and again in `@AfterClass(alwaysRun = true)`
(`deleteAllRows`, `CaseDaoCharacterizationTest.java:86-135`), and after a run in which it is the last class the tables are empty.
The problem is *timing*. In the `db-tests` profile, Surefire runs all 8 classes in one TestNG run, and TestNG runs every test
method without dependencies first, across all classes, and the dependent ones after. The DAO test's first method
(`fixtureIsWrittenInOneTransaction`) has no dependency and writes its fixture (4 cases of the made-up nets `NetA`, `SubA`,
`SubB`, `NetB`, 3 tokens with place links, 13 tasks, 5 token-task links, 4 timers, 1 case timer, 12 audit rows); its other
20 methods depend on it, so they run only after the 5 engine tests. While the engine tests run, the fixture is in the
database. The engine's start-up finder (`findActivitiesForStartup`, `CaseMapper.xml:365-376`: tasks `in_progress`, restarted at
start-up, in an open root case) returns fixture task 3 (`tin_progress`, root case of net `NetA`), and the engine cannot find
net `NetA`.

**Why not clean up in the tests instead:** the DAO test already removes everything it writes, before and after. Emptying the
tables before the engine tests would delete the fixture while the DAO test's remaining 20 methods still need it. The narrowest
fix is to stop the two classes from running in the same TestNG run: in the `db-tests` profile only, the engine tests get a
Surefire execution of their own (a separate JVM and TestNG run, after the default one). No Java file changes for it.

**Before** (`operon/pom.xml:179-185`, the `db-tests` profile's Surefire configuration):

```xml
						<configuration>
							<!-- adds the tests that need the MySQL database to the list above -->
							<includes combine.children="append">
								<include>com/hoodox/operon/persistence/CaseDaoCharacterizationTest.java</include>
								<include>com/hoodox/operon/workflow/WorkflowEngineTest.java</include>
							</includes>
						</configuration>
```

**After** (line 183 removed; an `<executions>` block added after `</configuration>`, before `</plugin>`):

```xml
						<configuration>
							<!-- adds the tests that need the MySQL database to the list above -->
							<includes combine.children="append">
								<include>com/hoodox/operon/persistence/CaseDaoCharacterizationTest.java</include>
							</includes>
						</configuration>
						<executions>
							<!-- the engine tests in a run of their own, so that they never start while the DAO test's rows are in the database -->
							<execution>
								<id>engine-tests</id>
								<goals>
									<goal>test</goal>
								</goals>
								<configuration>
									<includes combine.self="override">
										<include>com/hoodox/operon/workflow/WorkflowEngineTest.java</include>
									</includes>
								</configuration>
							</execution>
						</executions>
```

The execution inherits the rest of the Surefire configuration (`testFailureIgnore`, the TestNG provider) and writes its report
into the same `target/surefire-reports`. The normal build (no profile) is unchanged. A `-Pdb-tests` run now prints two
summaries: `default-test` 83 tests (the 62 of the normal build and the DAO test's 21), then `engine-tests` 5; 88 in all. Giving
the engine tests their own JVM also keeps their Quartz scheduler threads, which go on firing after the tests end, away from the
other classes.

### What the design says (independent review, 2026-12-13)

`operon/documents/Operon_TechnicalDesign.pdf`, read with its diagrams as images. Verdict: the design supports both edits.

- **XOR split (Edit 1).** Page 10 (section 5.2) draws an *explicit OR split* as **one** transition whose exit arcs carry guards,
  and pages 13-14 use it in the sample process: "Charge Credit Card" is one transition with the exits `[success]` and
  `[failure]`. An *implicit OR split* is different: two different transitions fed from one place, and whichever fires first takes
  the token (pages 10, 11, 14 and 19). So merging WoPeD's twins that share one operator id (`t1_op_1`, `t1_op_2`, operator `t1`,
  type 104) into one transition matches the design, while a real implicit OR split (two plain transitions with no WoPeD
  operator) is never touched by the clean-up. Checked on `META-INF/tailoritXChangeRateNet.woped.xml`: identical before and
  after.
- **Subnet doors (Edit 2).** Section 4.4 (pages 7-8) and the table of place types on page 16 describe a subnet's InReference
  and OutReference places as places that arcs connect to, so arcs like `Sin -> CallCustomer` and `SaveMarketData -> Sout` in the
  sample net are valid and must load.
- **Centre places** are not in the design: they are a WoPeD artefact of the combined operators (106, 108, 109). A reference
  place can never be a centre place, so skipping arcs at reference places in `_getCenterPlaceArcs` loses nothing.
- **The clean-up runs on every net.** The Javadoc of `createCase` (`OpnmlJAXBHelper.java:187-190`) says the clean-up is for
  "straight WoPeD" files, but the code runs it on every net. On a net not drawn in WoPeD it can still do two things: reduce
  duplicate arcs (same source and target) to one, and delete places whose id starts with `CENTER_PLACE_` (with their arcs).
  Unchanged by this plan.

### What the proof showed (2026-12-13)

Run on scratch copies of `3b4a43f` (`git archive`, one untouched, one with the two edits, later also with the test-only change;
each with its own empty local Maven repository), OpenJDK 25, Maven wrapper 3.10.2.

**Tests.**

| Run | `master` today | With the two edits | With the two edits and the test-only change |
|---|---|---|---|
| Normal build, `operon` | `Tests run: 62, Failures: 1, Errors: 1` | `Tests run: 62, Failures: 0, Errors: 0` | the same (62/0/0) |
| Normal build, `hoodox-commons` / plugin | 28/0 and 1/0 | the same | the same |
| `-Pdb-tests`, `operon` | `Tests run: 88, Failures: 1, Errors: 6` | `Tests run: 88, Failures: 0, Errors: 5` | `default-test` 83/0/0, then `engine-tests` 5/0/0: 88 run, 0 failures, 0 errors |

The per-test lists (one line per executed method, as in [#4's Verification](261125-2113-upgrade-java-libraries-and-maven-to-latest.md))
differ in exactly two lines, in both runs: `testCleanupWoped_OR_Split_forOperon` and `testLoadCaseTypeManager` go from
not passing to `PASS`. Every other test, the JAXB round-trip characterization test (`test2.xml` snapshot included) and the DAO,
Quartz and expression characterization tests, gives the same result.

**The 5 `WorkflowEngineTest` tests** now get past loading the sample net, and then fail at engine start-up, each with the same
first cause: `BaseSystemException` wrapping `NullPointerException: Cannot invoke "CaseType.findTransitionById(String)" because
"caseType" is null` at `Activity.java:31`, from `WorkflowCoreEngineImpl._restartActivitiesAtStartup`
(`WorkflowCoreEngineImpl.java:1553`, called by `_initialise`, `:128`). In plain words: when the engine starts, it restarts every
task the database says was still running. In the `-Pdb-tests` run, Surefire runs the test classes in one TestNG run, and
`CaseDaoCharacterizationTest` (added by #4) has written its own test rows (cases of a made-up net `NetA`, with an `in_progress`
task `tin_progress`) and not yet removed them when `WorkflowEngineTest` starts the engine. The engine finds that task, looks up
net `NetA`, which is not registered, and fails (the log shows `Restarting Activity tin_progress_3` just before each failure).
Seen in both full runs with the edits; it never showed before because the
engine tests always stopped earlier, at the cast. This is not caused by the two edits; the test-only change fixes it (*Approach
→ Test-only change*).

**Run on their own** (`-Pdb-tests -Dtest=WorkflowEngineTest -Dsurefire.failIfNoSpecifiedTests=false`, freshly reset database,
with the two edits), all 5 engine tests **pass**: `Tests run: 5, Failures: 0, Errors: 0, Skipped: 0`, in about 8.5 minutes
(`testOpenCaseCancelOrderRoute` waits about 6 minutes for its time trigger, which the net's 5-minute scheduler fires). So with
the two edits the engine runs the sample net end to end, as the original tests expect; only the test interplay above stops them
in the full `-Pdb-tests` run. (On `master` they cannot start at all: the cast.)

**With the test-only change**, on a freshly reset database each time:

| Order | Surefire runs | Result | `WorkflowEngineTest` | Whole `-Pdb-tests` run |
|---|---|---|---|---|
| As planned | `default-test` (6 normal classes + DAO test), then `engine-tests` | 83/0/0, then 5/0/0 | 357.8 s | 6:10 min (Maven `Total time`) |
| Reverse (scratch-only variant) | `default-test` (6 normal classes + engine tests), then a `dao-tests` run | 67/0/0, then 21/0/0 | 548.3 s | 9:29 min |

In both orders all 88 tests pass and the per-test lists are identical (88 `operon` lines, every one `PASS`); compared with the
two-edits-only run they differ only in the 5 engine tests becoming `PASS`. The engine started on an empty set of activities
(`There are 0 Activites that did not finish`). After the reverse run, in which the DAO test ran last, all 8 `operon_*` tables
were empty (`select count(*)`, read-only): the DAO test leaves nothing behind. The engine tests' time depends on when the net's
5-minute scheduler fires (358 s, 500 s and 548 s in three runs). The normal build with the changed pom: hoodox-commons 28/0,
operon 62/0/0, plugin 1/0, no `engine-tests` execution.

The database runs of this proof used a throwaway MySQL 9.7 container with the same settings, schema and seed data as
`scripts/operon-mysql.sh` (on another local port, because the shared one was in use), reset before each run and removed after.

**Every net in the repo** (`operon/src/test/resources`, `operon/src/resources`, `operon/documents`, the merge plugin's test
resources, and the two net rows of the seed data's `config_repository`, 70 files) was loaded with today's code and with the
edits, and for each net two things were printed and compared: (A) the net after `prepareWopedForOperon` (ids and counts of
places, reference places, transitions and arcs, per subnet), and (B) what `CaseTypeManager` builds from it (every place,
transition and arc of the Operon model, or the exception).

- **No net that loads today changes: none loads today.** On `master` not one of the 70 files gets through (B); each stops at a
  configuration error or the cast.
- **3 nets now load:** the sample net `META-INF/ExampleNetNonWopedFormat.xml`, the same net in the seed data, and
  `documents/xsd/ExampleNet.xml` (Edit 2; no type 104 in them). The model built matches design section 5.5: 9 places,
  8 transitions, 19 arcs, and subnet `MarketSurvey` with `Sin` (inref to `J`), `Sout` (outref to `K`), `SP1`, 2 transitions,
  4 arcs.
- **30 nets with operator type 104 change in (A), exactly by the intended merge** (each `<id>_op_2..n` removed, its arcs moved
  onto `<id>_op_1`, the now-duplicate in-arcs dropped), and none of them loads either before or after: they stop at the same
  configuration error in (B) as today, except 4 scratch files in `operon/documents` (next list). The ones the task names:

  | Net | (A) today: places / transitions / arcs (top net; subnet) | (A) with the edits |
  |---|---|---|
  | `META-INF/OR-Split.pnml` | 3 / 2 / 4 | 3 / 1 / 3 |
  | `META-INF/ExampleWoped.pnml` (and the plugin's copy) | 11 / 12 / 26; 5 / 6 / 12 | 11 / 10 / 24; 5 / 4 / 10 |
  | `META-INF/ExampleWopedMergedWithOperon.pnml` (and the plugin's copy) | 11 / 12 / 26; 5 / 6 / 12 | 11 / 10 / 24; 5 / 4 / 10 |
  | `META-INF/ExampleWopedMergedWithOperon_changed.pnml` (and the plugin's copy) | 12 / 13 / 28; 5 / 6 / 12 | 12 / 11 / 26; 5 / 4 / 10 |
  | `operon/src/resources/DefaultOperonToolSpecifics.pnml` | stops at `WopedDuplicateTransitionHolder.java:110` (group `t4`, type 105, one transition) | the same |
  | `documents/xmlExample/wopedOperators/Or-Split.pnml` | 3 / 2 / 4 | 3 / 1 / 3 |
  | `documents/tailorit_v0.4.pnml` | 12 / 18 / 36 + 5 subnets | 12 / 11 / 29 + 5 subnets (4 of them merged) |
  | the other 21 `documents/*` files with 104 | | merged likewise; same (B) error as today, except the 4 below |

  `DefaultOperonToolSpecifics.pnml` is a template of one transition per operator type that the merge plugin reads; the code
  never runs the clean-up on it.
- **Different error, still not loading** (all in `operon/documents`, files that have never loaded): `temp.pnml`, `temp2.pnml`,
  `temp2.xml` (an XOR split `sub1_t8` saved as `_op_2` and `_op_3` with no `_op_1`) now stop in the clean-up at
  `WopedDuplicateTransitionHolder.java:129`, and `xmlExample/simple_modified.xml` (an XOR split `t1` with only one transition)
  at `:110`, instead of at `OpnmlJAXBHelper.java:204` (no Operon net settings). The same two checks already apply today to
  XOR joins and the other merged types. `tailorit_v0.5.pnml` and `xmlExample/simpleSubnet_modified.xml` lose the cast and now
  stop at `:204` like their siblings.
- **The merge plugin** is unaffected (it does not call the clean-up): its `generate` goal on `ExampleWoped.pnml` writes a
  `merged.pnml` of 61285 bytes, byte-identical before and after. `WopedJaxbMergeHelperTest` passes in both.

## Scope

In: the two edits above, and the test-only Surefire change in the `db-tests` profile. Out: everything else, including any test
Java file, the `documents/` scratch nets, the wording of any error message, and whether the clean-up should run only on WoPeD
files (*Open questions*, optional).

## Implementation

**Folders touched**

- `operon/src/main/java/com/hoodox/operon/helper/jaxb/woped/` — no scoped rule (the repo has no `.claude/rules/`).
- `operon/` (`pom.xml`, the `db-tests` profile only) — no scoped rule.

**Flow:** none — two condition fixes inside an existing, synchronous step of net loading, and a build setting that runs one
test class in its own JVM; no new call, order or state in the code.

1. Edit `operon/src/main/java/com/hoodox/operon/helper/jaxb/woped/WopedJAXBHelper.java` exactly as in *Approach* (Edit 1: the
   import and line 112; Edit 2: lines 322 and 327). Commit it on branch `modernise-operon-5-woped-cleanup`.
2. Edit `operon/pom.xml` exactly as in *Approach → Test-only change* (the `db-tests` profile: remove line 183, add the
   `engine-tests` execution). No other pom, no test or other Java file. Commit it separately (so each change can be reverted on
   its own).
3. Run *Verification* on the finished branch.

## Verification

```bash
export JAVA_HOME=/usr/lib/jvm/java-25-openjdk-amd64
git diff --stat master -- '*.java' '*pom.xml'   # WopedJAXBHelper.java 4 insertions(+), 3 deletions(-); operon/pom.xml 14 insertions(+), 1 deletion(-)
./mvnw -B clean install 2>&1 | grep -E "BUILD|Tests run:|surefire:.*:test" | grep -v " -- in "
scripts/operon-mysql.sh reset && time ./mvnw -B -Pdb-tests -pl operon verify 2>&1 \
  | grep -E "BUILD|Tests run:|surefire:.*:test|Total time" | grep -v " -- in "
grep -hE "^Tests run|<<< (FAILURE|ERROR)!" operon/target/surefire-reports/*.txt | sed -E 's/ -- Time elapsed: [0-9.]+ s//' | sort | uniq -c
scripts/operon-mysql.sh down
```

Expected:

- Normal build: `BUILD SUCCESS`; one `default-test` execution per module; `Tests run: 28, Failures: 0, Errors: 0, Skipped: 0`
  (hoodox-commons), `Tests run: 62, Failures: 0, Errors: 0, Skipped: 0` (operon; today `Failures: 1, Errors: 1`),
  `Tests run: 1, Failures: 0, Errors: 0, Skipped: 0` (plugin). No `engine-tests` execution.
- `-Pdb-tests`: `BUILD SUCCESS`; `surefire:3.6.1:test (default-test)` with `Tests run: 83, Failures: 0, Errors: 0, Skipped: 0`,
  then `surefire:3.6.1:test (engine-tests)` with `Tests run: 5, Failures: 0, Errors: 0, Skipped: 0`: 88 in all, 0 failures,
  0 errors (today one summary `Tests run: 88, Failures: 1, Errors: 6`). The report `grep` prints one `Tests run:` line per
  class (8 classes, `Failures: 0, Errors: 0` each) and no `<<< FAILURE!` or `<<< ERROR!` line.
- Run time: the `-Pdb-tests` run takes about 6 to 9 minutes, almost all of it the engine tests (`WorkflowEngineTest` took
  358 s and 500 s in two runs while planning; `testOpenCaseCancelOrderRoute` waits for the net's 5-minute scheduler, so the
  time depends on the clock); `default-test` takes under a minute.
- Same tests otherwise: with the per-test list script of [#4's Verification](261125-2113-upgrade-java-libraries-and-maven-to-latest.md)
  (*Same tests before and after the Surefire change*), the lists of `master` and of the branch differ only in these lines
  becoming `PASS`: `OpnmlJaxHelperTest#testCleanupWoped_OR_Split_forOperon` and `CaseTypeManagerTest#testLoadCaseTypeManager`
  (normal: 91 lines), and in `-Pdb-tests` (88 `operon` lines) also the 5 `WorkflowEngineTest` methods.

*Proven while planning, not repeated by the builder:* the net-by-net comparison, the merge plugin output, and the reverse order
of the two Surefire runs (*Approach → What the proof showed*).

## Risks & rollback

- Risk: a WoPeD net with an XOR split now goes through the merge. If such a net was saved without `<id>_op_1` in a 104 group,
  or with a 104 group of one transition, loading stops with an `OperonConfigException` from `WopedDuplicateTransitionHolder`,
  the same rule XOR joins already follow. In the repo only 4 scratch files in `operon/documents` are like that, and none of
  them loaded before. No net that loaded before changes (none did).
  In words: a WoPeD XOR split with only one branch, or twins not named `<id>_op_1`, `<id>_op_2`, ..., now fails to load
  with the "should never really happen" error of `WopedDuplicateTransitionHolder`.
- Risk: when twins are merged, only `<id>_op_1` survives with its own settings; anything set only on a dropped twin (its Operon
  trigger, actions, resources, task settings) is lost. The out-arcs (with their guards) all move to `<id>_op_1`, so the
  routing is kept.
- Not changed, and not covered by the design: the combined WoPeD operators 106-109 (XOR split-join, AND split-join, AND join +
  XOR split, XOR join + AND split) still cannot run as such in the engine, which routes only by the types `XOR_split`,
  `AND_split`, `AND_join` and `ignore` (`WorkflowCoreEngineImpl.java:244`, `:276`, `:311`, `:801`, `:810`). The clean-up keeps
  merging 106, 108 and 109 as today (107 is not in its list).
- Risk of misreading: without the test-only change, the full `-Pdb-tests` run of the two edits alone shows 5 errors (the engine
  start-up on the DAO test's rows); that is not the two edits failing. Build the test-only change in the same commit series
  and check *Verification* on the finished branch.
- Risk: none for stored data; the edits run only when nets are read into memory. The test-only change touches only which JVM
  runs which test class in the `db-tests` profile.
- Rollback: revert the commits; the two tests go back to their recorded baseline failures and the engine tests to the start-up
  cast.

## Open questions

1. **Answered by the user (2026-12-13): fix the engine tests' test interplay in this plan** (option B of the earlier draft),
   with a test-only change; built into *Approach → Test-only change*.
2. **Open, optional, not part of this plan:** should the clean-up run only on files saved by WoPeD (for example only when the
   net carries a `Woped` tool tag), as the `createCase` Javadoc suggests, instead of on every net? Small example: a hand-written
   net with two arcs from `p1` to `t1` today loses one of them in the clean-up, WoPeD file or not. Default: keep it on every
   net, as today (smallest change). Nothing here depends on the answer.

## Dependencies

### Blocks this plan (must be done first)
- [#0 Upgrade MySQL](261127-2341-upgrade-mysql-to-a-supported-version.md) — DONE, merged (`cb1e300`); **not blocking**.
- [#4 Upgrade Java, libraries and Maven](261125-2113-upgrade-java-libraries-and-maven-to-latest.md) — DONE, merged
  (`3b4a43f`); **not blocking** (this plan is cut from it).

### Blocked by this plan (cannot start until this is done)
- [#3 Add Postgres alongside MySQL](../261125-2112-convert-operon-from-mysql-to-postgres.md) — IN PROGRESS / RE-REVIEW DONE, to be
  re-planned after #4; **blocked** (the user's order: fix the unit tests on MySQL first, Postgres last; #3's test baseline
  should be this plan's results).

## Status
- 2026-12-13 (operon): PLANNED — written by the owning team after a scratch-copy proof (results in *Approach → What the proof
  showed*). The user chose on 2026-12-13 to fix both faults, as an explicit exception to the no-behaviour-change rule.
  Not set to `APPROVED`: the proof found one decision for the user (*Open questions* 1: the 5 engine tests now pass on their
  own but fail in the full `-Pdb-tests` run because of another test's rows). The two edits themselves do not depend on the
  answer; *Verification* is written for option A.
- 2026-12-13 (operon): PLANNED, updated — the user answered *Open questions* 1: fix the engine tests' test interplay in this
  plan. Found while planning: the DAO test leaves no rows behind; its fixture is in the database while the engine tests run,
  because TestNG runs every method without dependencies first. Test-only change added (`operon/pom.xml`, `db-tests` profile:
  the engine tests in a Surefire execution of their own; no Java file). Proved in a throwaway MySQL container on fresh
  databases: 88 run, 0 failures, 0 errors in both orders of the two runs, engine tests 358-548 s. Added the findings of an
  independent review of the two edits against the design document (verdict: the design supports both), the risks it named,
  and an optional open question (clean-up on WoPeD files only; default: unchanged). Verification and Implementation updated.
- 2026-12-13 (operon): APPROVED — the user approved the two `WopedJAXBHelper.java` edits (2026-12-13) and chose the test-only
  fix of the engine tests (2026-12-13); this plan's content is what was approved. Not started: no code is changed until the
  build is dispatched.
- 2026-12-13 (operon): IN PROGRESS — dispatched to a builder subagent (sonnet, high) on branch `modernise-operon-5-woped-cleanup`, cut from `master`. Push, pull request and merge are confirmed with the user afterwards.
- 2026-12-13 (operon): BUILT — builder subagent, branch `modernise-operon-5-woped-cleanup`, commit 4685371 (the two `WopedJAXBHelper.java` edits and the `db-tests` pom change in one commit; `git diff --stat 3b4a43f -- '*.java' '*pom.xml'`: `WopedJAXBHelper.java` 4 insertions, 3 deletions; `operon/pom.xml` 14 insertions, 1 deletion). Verification run on the finished branch: normal build `BUILD SUCCESS`, hoodox-commons 28/0/0, operon 62/0/0, plugin 1/0/0, no `engine-tests` execution; `-Pdb-tests` (freshly reset MySQL) `BUILD SUCCESS` in 6:43 min, `default-test` 83/0/0 then `engine-tests` 5/0/0 (`WorkflowEngineTest` 371 s), 88 run, 0 failures, 0 errors; the 8 report classes all `Failures: 0, Errors: 0`. Per-test lists compared with the `3b4a43f` lists from planning: normal 91 lines, differing only in `testCleanupWoped_OR_Split_forOperon` and `testLoadCaseTypeManager` becoming `PASS`; `-Pdb-tests` 88 `operon` lines, differing in those two and the 5 `WorkflowEngineTest` methods becoming `PASS`. Small factual corrections: in the file at `3b4a43f` the repeated list line is at `WopedJAXBHelper.java:112` before the import (as planned), and the Edit 2 `if` line text occurs twice (`:327`, `:348`), only the first is changed; the Verification command `git diff --stat master` compares against a local `master` that is behind `3b4a43f`, so `3b4a43f` was used. Not pushed; no pull request yet.
- 2026-12-13 (operon): DONE — implemented (`4685371`), verified by the builder and an independent audit (fresh clone: normal build 28/62/1 tests with no failures; database run 83 + 5 = 88 with no failures; every workflow file in the repo compared before and after), supported by an independent review against the design document, pull request raised: https://github.com/hoodox/operon/pull/6. Archived to `todos/done/`.
