package com.hoodox.operon.persistence;

import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.ResultSetMetaData;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.Comparator;
import java.util.Date;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

import javax.sql.DataSource;

import org.springframework.context.support.ClassPathXmlApplicationContext;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.jdbc.BadSqlGrammarException;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionStatus;
import org.springframework.transaction.support.TransactionCallback;
import org.springframework.transaction.support.TransactionTemplate;
import org.testng.Assert;
import org.testng.annotations.AfterClass;
import org.testng.annotations.BeforeClass;
import org.testng.annotations.Test;

import com.hoodox.operon.exceptions.DaoLockVersionException;
import com.hoodox.operon.persistence.iface.CaseDao;
import com.hoodox.operon.valueobjects.CaseVo;
import com.hoodox.operon.valueobjects.EventAuditVo;
import com.hoodox.operon.valueobjects.TaskVo;
import com.hoodox.operon.valueobjects.TimeToLiveSchedulerVo;
import com.hoodox.operon.valueobjects.TimeTriggerSchedulerVo;
import com.hoodox.operon.valueobjects.TokenPlaceRefVo;
import com.hoodox.operon.valueobjects.TokenVo;

/**
 * Characterization test of the data access layer: it calls all 33 methods of {@link CaseDao} on the
 * <code>caseDao</code> bean of <code>META-INF/operon-dataAccessContext-local.xml</code>, the way the
 * engine fills its value objects, inside transactions of the real transaction manager, on the MySQL
 * database of <code>scripts/operon-mysql.sh</code> (profile <code>db-tests</code>) or, with the profile
 * <code>postgres</code> as well, on the PostgreSQL database of <code>scripts/operon-db.sh</code>. It pins
 * what comes back and what is stored today; none of it is a statement about what should happen. Where
 * the two databases give a different answer, each has its own expectation (see <code>POSTGRES</code>).
 * <p>
 * The test empties the <code>operon_*</code> tables before and after it runs: the start-up finders return
 * every matching row in the database, so the test needs a database without other rows. Ids are
 * counted from the values the four id tables hold when it starts.
 * <p>
 * The message text of a database error is not asserted: it is the data access library's own wording.
 */
public class CaseDaoCharacterizationTest {

	/** -Ppostgres sets operon.db=postgres: the PostgreSQL wiring and its expectations; otherwise MySQL, as before */
	private static final boolean POSTGRES = "postgres".equals(System.getProperty("operon.db"));

	private static final String CRON_A = "0 0 12 ? * MON-SUN";
	private static final String CRON_B = "0 0/5 * ? * MON-SUN";
	private static final String CRON_C = "0 0 6 ? * MON-SUN";

	private ClassPathXmlApplicationContext context;
	private CaseDao caseDao;
	private PlatformTransactionManager transactionManager;
	private DataSource dataSource;

	/** the values of the four id tables when the test starts */
	private long caseBase, taskBase, tokenBase, auditBase;

	/** the start of the second the test started in, and times around it; the written ones carry .789 of a second */
	private long t0;
	private Date written; // t0 + 789 ms: stored as t0
	private Date past; // an hour before, stored a whole second
	private Date future; // an hour after
	private Date farFuture; // two hours after

	// the fixture
	private CaseVo r1, s1, s2, r2;
	private TokenVo token1, token2, token3;
	private final TaskVo[] tasks = new TaskVo[14]; // tasks[1] to tasks[13]
	private long fixtureStarted, fixtureFinished;

	//=========================================================
	// Set-up and clean-up
	//=========================================================

	@BeforeClass
	public void setUp() throws Exception {
		context = new ClassPathXmlApplicationContext(
				POSTGRES ? "META-INF/operon-dataAccessContext-postgres.xml" : "META-INF/operon-dataAccessContext-local.xml");
		caseDao = (CaseDao) context.getBean("caseDao");
		transactionManager = (PlatformTransactionManager) context.getBean("transactionManager");
		dataSource = (DataSource) context.getBean("dataSource");

		deleteAllRows();
		caseBase = sequence("operon_case_sequence");
		taskBase = sequence("operon_task_sequence");
		tokenBase = sequence("operon_token_sequence");
		auditBase = sequence("operon_event_audit_sequence");

		t0 = (System.currentTimeMillis() / 1000) * 1000;
		written = new Date(t0 + 789);
		past = new Date(t0 - 3600 * 1000L + 789);
		future = new Date(t0 + 3600 * 1000L + 789);
		farFuture = new Date(t0 + 7200 * 1000L + 789);
	}

	@AfterClass(alwaysRun = true)
	public void tearDown() throws Exception {
		if (context != null) {
			deleteAllRows();
			context.close();
		}
	}

	/**
	 * empties the tables of Operon; on MySQL foreign keys are not checked meanwhile (a root case refers to itself);
	 * PostgreSQL checks a delete at the end of the statement, so it needs no switch
	 */
	private void deleteAllRows() throws Exception {
		Connection connection = dataSource.getConnection();
		try {
			Statement statement = connection.createStatement();
			try {
				if (!POSTGRES) {
					statement.execute("SET FOREIGN_KEY_CHECKS = 0");
				}
				try {
					for (String table : new String[] { "operon_event_audit", "operon_token_enabled_task", "operon_token_place_ref",
							"operon_time_trigger_scheduler", "operon_ttl_scheduler", "operon_token", "operon_task", "operon_case" }) {
						statement.executeUpdate("delete from " + table);
					}
				} finally {
					// the connection goes back to the pool: switch the check on again even when a delete failed
					if (!POSTGRES) {
						statement.execute("SET FOREIGN_KEY_CHECKS = 1");
					}
				}
			} finally {
				statement.close();
			}
		} finally {
			connection.close();
		}
	}

	//=========================================================
	// The fixture: what one engine-like transaction writes
	//=========================================================

	/**
	 * One transaction creates 4 cases (root R1 with an expiry in the past, subcases S1 and S2 of R1, root R2), 3
	 * tokens with place references, 13 work items created across the cases in turn, 5 token-enabled-task rows,
	 * 4 timer rows, 1 case timer and 12 audit rows. Every id generator asks for a second block of ten inside
	 * the transaction.
	 */
	@Test
	public void fixtureIsWrittenInOneTransaction() throws Exception {
		fixtureStarted = System.currentTimeMillis();
		inTransaction(new Work() {
			public void run(TransactionStatus status) {
				createFixture();
			}
		});
		fixtureFinished = System.currentTimeMillis();

		// ids are taken one after the other from each generator, also across its second block of ten
		Assert.assertEquals(r1.getCaseId(), Long.valueOf(caseBase + 1));
		Assert.assertEquals(s1.getCaseId(), Long.valueOf(caseBase + 2));
		Assert.assertEquals(s2.getCaseId(), Long.valueOf(caseBase + 3));
		Assert.assertEquals(r2.getCaseId(), Long.valueOf(caseBase + 4));
		for (int i = 1; i <= 13; i++) {
			Assert.assertEquals(tasks[i].getTaskId(), Long.valueOf(taskBase + i), "task " + i);
		}
		Assert.assertEquals(token1.getTokenId(), Long.valueOf(tokenBase + 1));
		Assert.assertEquals(token3.getTokenId(), Long.valueOf(tokenBase + 3));
		if (POSTGRES) {
			// a sequence gives out one id at a time
			Assert.assertEquals(sequence("operon_case_sequence"), caseBase + 4);
			Assert.assertEquals(sequence("operon_task_sequence"), taskBase + 13);
			Assert.assertEquals(sequence("operon_token_sequence"), tokenBase + 3);
			Assert.assertEquals(sequence("operon_event_audit_sequence"), auditBase + 12);
		} else {
			Assert.assertEquals(sequence("operon_case_sequence"), caseBase + 10);
			Assert.assertEquals(sequence("operon_task_sequence"), taskBase + 20);
			Assert.assertEquals(sequence("operon_token_sequence"), tokenBase + 10);
			Assert.assertEquals(sequence("operon_event_audit_sequence"), auditBase + 20);
		}

		Assert.assertEquals(count("operon_case"), 4);
		Assert.assertEquals(count("operon_task"), 13);
		Assert.assertEquals(count("operon_token"), 3);
		Assert.assertEquals(count("operon_token_place_ref"), 3);
		Assert.assertEquals(count("operon_token_enabled_task"), 5);
		Assert.assertEquals(count("operon_time_trigger_scheduler"), 4);
		Assert.assertEquals(count("operon_ttl_scheduler"), 1);
		Assert.assertEquals(count("operon_event_audit"), 12);
	}

	private void createFixture() {
		r1 = newCase("NetA", "NetA", "open", null, null, past);
		caseDao.createCase(r1); // a root case: its root is itself
		s1 = newCase("SubA", "NetA", "open", r1.getCaseId(), r1.getCaseId(), null);
		caseDao.createCase(s1);
		s2 = newCase("SubB", "NetA", "closed", r1.getCaseId(), r1.getCaseId(), null);
		caseDao.createCase(s2);
		r2 = newCase("NetB", "NetB", "open", null, null, null);
		caseDao.createCase(r2);

		TimeToLiveSchedulerVo caseTimer = new TimeToLiveSchedulerVo();
		caseTimer.setCaseId(r1.getCaseId());
		caseTimer.setSchedulerRef("s1");
		caseTimer.setCronExp(CRON_B);
		caseTimer.setCreatedDate(written);
		caseTimer.setUpdatedDate(written);
		caseDao.addTimeToLiveScheduler(caseTimer);

		token1 = newToken("free", null);
		token2 = newToken("locked", Long.valueOf(taskBase + 3));
		token3 = newToken("consumed", null);
		caseDao.createToken(token1);
		caseDao.createToken(token2);
		caseDao.createToken(token3);
		caseDao.addTokenPlaceRef(newPlaceRef(token1, r1, "p1", "intermed"));
		caseDao.addTokenPlaceRef(newPlaceRef(token2, r1, "p2", "intermed"));
		caseDao.addTokenPlaceRef(newPlaceRef(token3, r2, "p3", "sink"));

		// number, case, status, startAtStartup, triggerTime, inProgressTimeout, retryCount, priorityWeighting, actualCompletionDate
		CaseVo[] caseOfTask = { null, r1, s1, r1, s2, s1, r2, r1, s2, s1, r1, s2, r2, r1 };
		String[] status = { null, "enabled", "enabled", "in_progress", "enabled", "await_retry", "enabled", "enabled",
				"in_progress", "in_progress", "enabled", "await_retry", "enabled", "await_retry" };
		boolean[] startup = { false, true, false, true, true, false, true, true, true, false, true, false, true, true };
		Date[] trigger = { null, null, null, null, past, null, past, future, null, null, future, null, future, null };
		Date[] timeout = { null, future, null, past, null, null, null, future, past, future, future, null, future, null };
		long[] retry = { 0, 0, 0, 1, 0, 2, 0, 0, 0, 0, 0, 0, 0, 3 };
		int[] priority = { 0, 1, 2, 3, 1, 1, 5, 1, 1, 1, 4, 1, 1, 1 };
		for (int i = 1; i <= 13; i++) {
			tasks[i] = newTask(caseOfTask[i], status[i], startup[i], trigger[i], timeout[i], retry[i], priority[i]);
			if (i == 5) {
				tasks[i].setActualCompletionDate(past);
			}
			caseDao.createTask(tasks[i]);
		}

		caseDao.addTokenEnabledTask(token1, tasks[1]);
		caseDao.addTokenEnabledTask(token1, tasks[2]);
		caseDao.addTokenEnabledTask(token1, tasks[12]);
		caseDao.addTokenEnabledTask(token2, tasks[3]);
		caseDao.addTokenEnabledTask(token3, tasks[6]);

		// the engine leaves both dates of a timer row empty
		caseDao.addTimeTriggerSchedulers(new TimeTriggerSchedulerVo[] { newTimer(tasks[6], "sch1", CRON_A),
				newTimer(tasks[10], "sch2", CRON_B), newTimer(tasks[7], "sch3", CRON_C), newTimer(tasks[4], "sch4", CRON_B) });

		// 4 case events and 8 work item events
		CaseVo[] auditedCases = { r1, s1, s2, r2 };
		for (CaseVo auditedCase : auditedCases) {
			caseDao.addEventAudit(newAudit(auditedCase, null, "new", "open", "open", true, "Tester", null, null));
		}
		for (int i = 1; i <= 8; i++) {
			boolean failed = (i == 7);
			caseDao.addEventAudit(newAudit(tasks[i].getCaseVo(), tasks[i], "fire", "enabled", failed ? "errored" : "in_progress",
					!failed, "Tester", failed ? "some_error" : null, failed ? "something failed" : null));
		}
	}

	private CaseVo newCase(String typeRef, String rootTypeRef, String status, Long parent, Long root, Date expiry) {
		CaseVo caseVo = new CaseVo();
		caseVo.setCaseTypeRef(typeRef);
		caseVo.setRootCaseTypeRef(rootTypeRef);
		caseVo.setCaseStatus(status);
		caseVo.setParentCaseId(parent);
		caseVo.setRootParentCaseId(root);
		caseVo.setExpiryDate(expiry);
		caseVo.setLockVersion(Long.valueOf(0));
		caseVo.setCreatedDate(written);
		caseVo.setUpdatedDate(written);
		return caseVo;
	}

	private TokenVo newToken(String status, Long lockedByTask) {
		TokenVo token = new TokenVo();
		token.setTokenStatus(status);
		token.setLockByTaskId(lockedByTask);
		token.setLockVersion(Long.valueOf(0));
		token.setCreatedDate(written);
		token.setUpdatedDate(written);
		return token;
	}

	private TokenPlaceRefVo newPlaceRef(TokenVo token, CaseVo caseVo, String place, String type) {
		TokenPlaceRefVo ref = new TokenPlaceRefVo();
		ref.setTokenId(token.getTokenId());
		ref.setCaseId(caseVo.getCaseId());
		ref.setPlaceRef(place);
		ref.setPlaceRefType(type);
		ref.setCreatedDate(written);
		ref.setUpdatedDate(written);
		return ref;
	}

	private TaskVo newTask(CaseVo caseVo, String status, boolean startAtStartup, Date trigger, Date timeout, long retry, int priority) {
		TaskVo task = new TaskVo();
		task.setCaseVo(caseVo);
		task.setTaskStatus(status);
		task.setStartAtStartup(Boolean.valueOf(startAtStartup));
		task.setTriggerTime(trigger);
		task.setInProgressTimeout(timeout);
		task.setRetryCount(Long.valueOf(retry));
		task.setPriorityWeighting(Integer.valueOf(priority));
		task.setWfnetTransitionRef("t" + status);
		task.setExpectedCompletionDate(farFuture);
		task.setLockVersion(Long.valueOf(0));
		task.setCreatedDate(written);
		task.setUpdatedDate(written);
		return task;
	}

	private TimeTriggerSchedulerVo newTimer(TaskVo task, String ref, String cron) {
		TimeTriggerSchedulerVo timer = new TimeTriggerSchedulerVo();
		timer.setTaskId(task.getTaskId());
		timer.setSchedulerRef(ref);
		timer.setCronExp(cron);
		return timer;
	}

	private EventAuditVo newAudit(CaseVo caseVo, TaskVo task, String event, String initial, String last, boolean success,
			String resource, String errorCode, String errorDetail) {
		EventAuditVo audit = new EventAuditVo();
		audit.setCaseId(caseVo.getCaseId());
		audit.setTaskId(task == null ? null : task.getTaskId());
		audit.setEvent(event);
		audit.setInitialStatus(initial);
		audit.setFinalStatus(last);
		audit.setSuccessInd(success);
		audit.setResourceId(resource);
		audit.setErrorCode(errorCode);
		audit.setErrorDetail(errorDetail);
		audit.setCreatedDate(written);
		return audit;
	}

	//=========================================================
	// What is stored and what the value objects read back
	//=========================================================

	@Test(groups = "read", dependsOnMethods = { "fixtureIsWrittenInOneTransaction" })
	public void casesReadBackWithEveryGetter() {
		assertCase(caseDao.getCaseById(r1.getCaseId()), r1.getCaseId(), r1.getCaseId(), null, "NetA", "NetA", "open", t0 - 3600 * 1000L, 0);
		assertCase(caseDao.getCaseById(s1.getCaseId()), s1.getCaseId(), r1.getCaseId(), r1.getCaseId(), "SubA", "NetA", "open", -1, 0);
		assertCase(caseDao.getCaseById(s2.getCaseId()), s2.getCaseId(), r1.getCaseId(), r1.getCaseId(), "SubB", "NetA", "closed", -1, 0);
		assertCase(caseDao.getCaseById(r2.getCaseId()), r2.getCaseId(), r2.getCaseId(), null, "NetB", "NetB", "open", -1, 0);
		Assert.assertNull(caseDao.getCaseById(Long.valueOf(caseBase + 5000)));
	}

	@Test(groups = "read", dependsOnMethods = { "fixtureIsWrittenInOneTransaction" })
	public void tasksReadBackWithEveryGetter() {
		Map<Long, TaskVo> byId = new LinkedHashMap<Long, TaskVo>();
		for (TaskVo[] found : new TaskVo[][] { caseDao.findWorkItemsFromRootCaseId(r1.getCaseId()),
				caseDao.findActivitiesFromRootCaseId(r1.getCaseId()), caseDao.findWorkItemsFromRootCaseId(r2.getCaseId()),
				caseDao.findActivitiesFromRootCaseId(r2.getCaseId()), caseDao.findActivitiesAwaitingRetry() }) {
			for (TaskVo task : found) {
				byId.put(task.getTaskId(), task);
			}
		}
		// task 11 is awaiting retry in a closed case, which no finder returns
		Assert.assertEquals(byId.size(), 12);
		Assert.assertNull(byId.get(Long.valueOf(taskBase + 11)));

		Object[][] expected = {
				// number, status, startAtStartup, triggerTime, inProgressTimeout, retryCount, priorityWeighting, actualCompletionDate, case
				{ 1, "enabled", true, -1L, t0 + 3600 * 1000L, 0L, 1, -1L, r1 },
				{ 2, "enabled", false, -1L, -1L, 0L, 2, -1L, s1 },
				{ 3, "in_progress", true, -1L, t0 - 3600 * 1000L, 1L, 3, -1L, r1 },
				{ 4, "enabled", true, t0 - 3600 * 1000L, -1L, 0L, 1, -1L, s2 },
				{ 5, "await_retry", false, -1L, -1L, 2L, 1, t0 - 3600 * 1000L, s1 },
				{ 6, "enabled", true, t0 - 3600 * 1000L, -1L, 0L, 5, -1L, r2 },
				{ 7, "enabled", true, t0 + 3600 * 1000L, t0 + 3600 * 1000L, 0L, 1, -1L, r1 },
				{ 8, "in_progress", true, -1L, t0 - 3600 * 1000L, 0L, 1, -1L, s2 },
				{ 9, "in_progress", false, -1L, t0 + 3600 * 1000L, 0L, 1, -1L, s1 },
				{ 10, "enabled", true, t0 + 3600 * 1000L, t0 + 3600 * 1000L, 0L, 4, -1L, r1 },
				{ 12, "enabled", true, t0 + 3600 * 1000L, t0 + 3600 * 1000L, 0L, 1, -1L, r2 },
				{ 13, "await_retry", true, -1L, -1L, 3L, 1, -1L, r1 } };
		for (Object[] e : expected) {
			int number = (Integer) e[0];
			TaskVo task = byId.get(Long.valueOf(taskBase + number));
			Assert.assertNotNull(task, "task " + number);
			String what = "task " + number;
			Assert.assertEquals(task.getTaskId(), Long.valueOf(taskBase + number), what);
			Assert.assertEquals(task.getTaskStatus(), e[1], what);
			Assert.assertEquals(task.getWfnetTransitionRef(), "t" + e[1], what);
			Assert.assertEquals(task.getStartAtStartup(), e[2], what);
			assertDate(task.getTriggerTime(), (Long) e[3], what + " triggerTime");
			assertDate(task.getInProgressTimeout(), (Long) e[4], what + " inProgressTimeout");
			Assert.assertEquals(task.getRetryCount(), e[5], what);
			Assert.assertEquals(task.getRetryCount().getClass(), Long.class, what);
			Assert.assertEquals(task.getPriorityWeighting(), e[6], what);
			Assert.assertEquals(task.getPriorityWeighting().getClass(), Integer.class, what);
			assertDate(task.getExpectedCompletionDate(), t0 + 7200 * 1000L, what + " expectedCompletionDate");
			assertDate(task.getActualCompletionDate(), (Long) e[7], what + " actualCompletionDate");
			Assert.assertEquals(task.getLockVersion(), Long.valueOf(0), what);
			assertDate(task.getUpdatedDate(), t0, what + " updatedDate");
			assertDate(task.getCreatedDate(), t0, what + " createdDate");
			// the case of the work item, as the join returns it
			CaseVo owner = (CaseVo) e[8];
			CaseVo found = task.getCaseVo();
			Assert.assertEquals(found.getCaseId(), owner.getCaseId(), what);
			Assert.assertEquals(found.getRootParentCaseId(), owner == r2 ? r2.getCaseId() : r1.getCaseId(), what);
			Assert.assertEquals(found.getParentCaseId(), owner == s1 || owner == s2 ? r1.getCaseId() : null, what);
			Assert.assertEquals(found.getCaseTypeRef(), owner.getCaseTypeRef(), what);
			Assert.assertEquals(found.getRootCaseTypeRef(), owner.getRootCaseTypeRef(), what);
			Assert.assertEquals(found.getCaseStatus(), owner.getCaseStatus(), what);
			assertDate(found.getExpiryDate(), owner == r1 ? t0 - 3600 * 1000L : -1L, what + " case expiryDate");
			Assert.assertEquals(found.getLockVersion(), Long.valueOf(0), what);
			assertDate(found.getUpdatedDate(), t0, what + " case updatedDate");
			assertDate(found.getCreatedDate(), t0, what + " case createdDate");
		}
	}

	@Test(groups = "read", dependsOnMethods = { "fixtureIsWrittenInOneTransaction" })
	public void tokensReadBackWithEveryGetter() {
		TokenVo[] free = caseDao.findFreeTokensThatEnabledTask(tasks[1]);
		Assert.assertEquals(free.length, 1);
		TokenVo found = free[0];
		Assert.assertEquals(found.getTokenId(), token1.getTokenId());
		Assert.assertEquals(found.getTokenStatus(), "free");
		Assert.assertNull(found.getLockByTaskId());
		Assert.assertEquals(found.getLockVersion(), Long.valueOf(0));
		assertDate(found.getUpdatedDate(), t0, "token updatedDate");
		assertDate(found.getCreatedDate(), t0, "token createdDate");
		// the token that locked a work item, and the consumed one, are not free
		Assert.assertEquals(caseDao.findFreeTokensThatEnabledTask(tasks[3]).length, 0);
		Assert.assertEquals(caseDao.findFreeTokensThatEnabledTask(tasks[6]).length, 0);
		// the same token enabled three work items
		Assert.assertEquals(caseDao.findFreeTokensThatEnabledTask(tasks[2])[0].getTokenId(), token1.getTokenId());
		Assert.assertEquals(caseDao.findFreeTokensThatEnabledTask(tasks[12])[0].getTokenId(), token1.getTokenId());
	}

	@Test(groups = "read", dependsOnMethods = { "fixtureIsWrittenInOneTransaction" })
	public void enabledTasksOfATokenAreFoundByTheirStatus() {
		// token 1 enabled work items 1, 2 and 12, all enabled; token 2's work item is in progress; token 3's is enabled
		Assert.assertEquals(ids(caseDao.findEnabledTasksByTokenId(token1.getTokenId()), true),
				Arrays.asList(Long.valueOf(taskBase + 1), Long.valueOf(taskBase + 2), Long.valueOf(taskBase + 12)));
		Assert.assertEquals(caseDao.findEnabledTasksByTokenId(token2.getTokenId()).length, 0);
		Assert.assertEquals(ids(caseDao.findEnabledTasksByTokenId(token3.getTokenId()), true), Arrays.asList(Long.valueOf(taskBase + 6)));
		Assert.assertEquals(caseDao.findEnabledTasksByTokenId(Long.valueOf(tokenBase + 999)).length, 0);
	}

	@Test(groups = "read", dependsOnMethods = { "fixtureIsWrittenInOneTransaction" })
	public void rowsAreStoredAsWritten() throws Exception {
		// work item rows: the start-up flag is stored as 1 or 0, NULL dates stay NULL, dates lose the fraction of a second
		List<Map<String, String>> rows = query("select TASK_ID, START_AT_STARTUP, TRIGGER_TIME is null as NO_TRIGGER, "
				+ "ACTUAL_COMPLETION_DATE is null as NO_COMPLETION from operon_task order by TASK_ID");
		Assert.assertEquals(rows.size(), 13);
		boolean[] startup = { false, true, false, true, true, false, true, true, true, false, true, false, true, true };
		for (int i = 1; i <= 13; i++) {
			Assert.assertEquals(rows.get(i - 1).get("START_AT_STARTUP"), bool(startup[i]), "task " + i);
		}
		Assert.assertEquals(rows.get(4).get("NO_COMPLETION"), bool(false)); // task 5
		Assert.assertEquals(rows.get(0).get("NO_COMPLETION"), bool(true));
		Assert.assertEquals(rows.get(3).get("NO_TRIGGER"), bool(false)); // task 4

		// the two inserts that send NULL for the date store the time of the statement
		long[] enabledTaskDates = timestamps("select CREATED_DATE from operon_token_enabled_task");
		Assert.assertEquals(enabledTaskDates.length, 5);
		long[] timerDates = timestamps("select CREATED_DATE from operon_time_trigger_scheduler");
		long[] timerUpdated = timestamps("select UPDATED_DATE from operon_time_trigger_scheduler");
		Assert.assertEquals(timerDates.length, 4);
		for (long[] dates : new long[][] { enabledTaskDates, timerDates, timerUpdated }) {
			for (long date : dates) {
				Assert.assertTrue(date >= (fixtureStarted / 1000) * 1000 && date <= fixtureFinished,
						"date " + date + " not between " + fixtureStarted + " and " + fixtureFinished);
				Assert.assertEquals(date % 1000, 0L); // a whole second
			}
		}
		// the dates the Java side wrote are stored at the whole second
		Assert.assertEquals(timestamps("select CREATED_DATE from operon_ttl_scheduler")[0], t0);
		Assert.assertEquals(timestamps("select UPDATED_DATE from operon_token where TOKEN_ID = " + token1.getTokenId())[0], t0);
		Assert.assertEquals(timestamps("select EXPECTED_COMPLETION_DATE from operon_task where TASK_ID = " + tasks[1].getTaskId())[0], t0 + 7200 * 1000L);

		// case timer, token place references and timers
		List<Map<String, String>> ttl = query("select CASE_ID, SCHEDULER_REF, CRON_EXP from operon_ttl_scheduler");
		Assert.assertEquals(ttl.size(), 1);
		Assert.assertEquals(ttl.get(0).get("CASE_ID"), String.valueOf(r1.getCaseId()));
		Assert.assertEquals(ttl.get(0).get("SCHEDULER_REF"), "s1");
		Assert.assertEquals(ttl.get(0).get("CRON_EXP"), CRON_B);
		List<Map<String, String>> refs = query("select TOKEN_ID, CASE_ID, PLACE_REF, PLACE_REF_TYPE from operon_token_place_ref order by TOKEN_ID");
		Assert.assertEquals(refs.size(), 3);
		Assert.assertEquals(refs.get(0).get("PLACE_REF"), "p1");
		Assert.assertEquals(refs.get(0).get("PLACE_REF_TYPE"), "intermed");
		Assert.assertEquals(refs.get(0).get("CASE_ID"), String.valueOf(r1.getCaseId()));
		Assert.assertEquals(refs.get(2).get("PLACE_REF_TYPE"), "sink");
		Assert.assertEquals(refs.get(2).get("CASE_ID"), String.valueOf(r2.getCaseId()));
		List<Map<String, String>> timers = query("select TASK_ID, SCHEDULER_REF, CRON_EXP from operon_time_trigger_scheduler order by SCHEDULER_REF");
		Assert.assertEquals(timers.size(), 4);
		Assert.assertEquals(timers.get(0).get("TASK_ID"), String.valueOf(tasks[6].getTaskId()));
		Assert.assertEquals(timers.get(0).get("CRON_EXP"), CRON_A);
		Assert.assertEquals(timers.get(2).get("SCHEDULER_REF"), "sch3");
		Assert.assertEquals(timers.get(2).get("CRON_EXP"), CRON_C);

		// the audit rows: 4 case events (no work item) and 8 work item events; success is stored as 1 or 0
		List<Map<String, String>> audits = query("select EVENT_AUDIT_ID, CASE_ID, TASK_ID, EVENT, INITIAL_STATUS, FINAL_STATUS, SUCCESS_IND, "
				+ "RESOURCE_ID, ERROR_CODE, ERROR_DETAIL from operon_event_audit order by EVENT_AUDIT_ID");
		Assert.assertEquals(audits.size(), 12);
		for (int i = 0; i < 12; i++) {
			Assert.assertEquals(audits.get(i).get("EVENT_AUDIT_ID"), String.valueOf(auditBase + 1 + i));
		}
		Assert.assertEquals(audits.get(0).get("CASE_ID"), String.valueOf(r1.getCaseId()));
		Assert.assertNull(audits.get(0).get("TASK_ID"));
		Assert.assertEquals(audits.get(0).get("EVENT"), "new");
		Assert.assertEquals(audits.get(0).get("SUCCESS_IND"), bool(true));
		Assert.assertNull(audits.get(0).get("ERROR_CODE"));
		Assert.assertEquals(audits.get(4).get("TASK_ID"), String.valueOf(tasks[1].getTaskId()));
		Assert.assertEquals(audits.get(4).get("CASE_ID"), String.valueOf(r1.getCaseId()));
		Assert.assertEquals(audits.get(4).get("FINAL_STATUS"), "in_progress");
		Assert.assertEquals(audits.get(10).get("SUCCESS_IND"), bool(false)); // work item 7
		Assert.assertEquals(audits.get(10).get("FINAL_STATUS"), "errored");
		Assert.assertEquals(audits.get(10).get("ERROR_CODE"), "some_error");
		Assert.assertEquals(audits.get(10).get("ERROR_DETAIL"), "something failed");
		Assert.assertEquals(audits.get(11).get("RESOURCE_ID"), "Tester");
	}

	//=========================================================
	// The finders
	//=========================================================

	@Test(groups = "read", dependsOnMethods = { "fixtureIsWrittenInOneTransaction" })
	public void casesAreFoundByParentRootAndNotClosedCount() {
		Assert.assertEquals(ids(caseDao.findSubCasesByParentId(r1.getCaseId())), Arrays.asList(s1.getCaseId(), s2.getCaseId()));
		Assert.assertEquals(caseDao.findSubCasesByParentId(r2.getCaseId()).length, 0);
		Assert.assertEquals(ids(caseDao.getAllSubCasesFromRootId(r1.getCaseId())), Arrays.asList(s1.getCaseId(), s2.getCaseId()));
		Assert.assertEquals(caseDao.getAllSubCasesFromRootId(r2.getCaseId()).length, 0);
		Integer notClosed = caseDao.howManyChildrenCaseNotClosed(r1.getCaseId());
		Assert.assertEquals(notClosed, Integer.valueOf(1)); // s1 is open, s2 closed
		Assert.assertEquals(notClosed.getClass(), Integer.class);
		Assert.assertEquals(caseDao.howManyChildrenCaseNotClosed(r2.getCaseId()), Integer.valueOf(0));
	}

	@Test(groups = "read", dependsOnMethods = { "fixtureIsWrittenInOneTransaction" })
	public void workItemsAndActivitiesOfARootCaseComeCaseByCaseThenById() {
		// enabled work items of root 1: the root's, then subcase 1's, then subcase 2's, each by id
		Assert.assertEquals(ids(caseDao.findWorkItemsFromRootCaseId(r1.getCaseId())), taskIds(1, 7, 10, 2, 4));
		Assert.assertEquals(ids(caseDao.findWorkItemsFromRootCaseId(r2.getCaseId())), taskIds(6, 12));
		// work items in progress
		Assert.assertEquals(ids(caseDao.findActivitiesFromRootCaseId(r1.getCaseId())), taskIds(3, 9, 8));
		Assert.assertEquals(caseDao.findActivitiesFromRootCaseId(r2.getCaseId()).length, 0);
		Assert.assertEquals(caseDao.findWorkItemsFromRootCaseId(Long.valueOf(caseBase + 999)).length, 0);
	}

	/** the two methods that take a case id put it under a name the statement does not read, so they find nothing */
	@Test(groups = "read", dependsOnMethods = { "fixtureIsWrittenInOneTransaction" })
	public void findersByCaseIdReturnNoRows() {
		Assert.assertEquals(caseDao.findWorkItemsFromCaseId(r1.getCaseId()).length, 0);
		Assert.assertEquals(caseDao.findActivitiesFromCaseId(r1.getCaseId()).length, 0);
		Assert.assertEquals(caseDao.findWorkItemsFromCaseId(s1.getCaseId()).length, 0);
		Assert.assertEquals(caseDao.findActivitiesFromCaseId(s1.getCaseId()).length, 0);
	}

	/** the statement names a column that does not exist: today it fails */
	@Test(groups = "read", dependsOnMethods = { "fixtureIsWrittenInOneTransaction" })
	public void findTokenPlaceRefsFailsOnAnUnknownColumn() {
		try {
			caseDao.findTokenPlaceRefVosByCaseId(r1.getCaseId(), "free");
			Assert.fail("expected a BadSqlGrammarException");
		} catch (BadSqlGrammarException e) {
			SQLException sql = rootSql(e);
			if (POSTGRES) {
				Assert.assertEquals(sql.getErrorCode(), 0);
				Assert.assertEquals(sql.getSQLState(), "42703"); // undefined column
			} else {
				Assert.assertEquals(sql.getErrorCode(), 1054); // Unknown column
				Assert.assertEquals(sql.getSQLState(), "42S22");
			}
		}
	}

	@Test(groups = "read", dependsOnMethods = { "fixtureIsWrittenInOneTransaction" })
	public void startUpFindersReturnTheRowsTheyShould() {
		Assert.assertEquals(ids(caseDao.findTimeoutActivities()), taskIds(3));
		Assert.assertEquals(ids(caseDao.findActivitiesAwaitingRetry()), taskIds(13, 5)); // case by case: root 1, then subcase 1
		Assert.assertEquals(ids(caseDao.findActivitiesForStartup()), taskIds(3));
		Assert.assertEquals(ids(caseDao.findAutoWorkItemsForStartup()), taskIds(1));
		Assert.assertEquals(ids(caseDao.findOverdueTimedWorkItemsForStartup()), taskIds(6));
		// work items 7 and 10 are due in the future but have a timer row, so only 12 is returned
		Assert.assertEquals(ids(caseDao.findNotOverdueExplicitTimedWorkItemsForStartup()), taskIds(12));
	}

	@Test(groups = "read", dependsOnMethods = { "fixtureIsWrittenInOneTransaction" })
	public void cronLookupsIgnoreLetterCaseAndTrailingSpacesButNotLeadingOnes() {
		// work items due to start for timer cron A (task 6): stored text, other letter case, trailing space; not leading space
		Assert.assertEquals(ids(caseDao.findAllWorkItemsDueToStartByCronExp(CRON_A)), taskIds(6));
		Assert.assertEquals(ids(caseDao.findAllWorkItemsDueToStartByCronExp(CRON_A.toLowerCase())), taskIds(6));
		if (POSTGRES) {
			Assert.assertEquals(caseDao.findAllWorkItemsDueToStartByCronExp(CRON_A + " ").length, 0); // a trailing space counts
		} else {
			Assert.assertEquals(ids(caseDao.findAllWorkItemsDueToStartByCronExp(CRON_A + " ")), taskIds(6));
		}
		Assert.assertEquals(caseDao.findAllWorkItemsDueToStartByCronExp(" " + CRON_A).length, 0);
		// the other cron texts have no work item that is due and open
		Assert.assertEquals(caseDao.findAllWorkItemsDueToStartByCronExp(CRON_B).length, 0);
		Assert.assertEquals(caseDao.findAllWorkItemsDueToStartByCronExp(CRON_C).length, 0);

		// cases due to expire for the case timer's cron B (root 1)
		Assert.assertEquals(ids(caseDao.findAllCasesDueToExpireByCronExp(CRON_B)), Arrays.asList(r1.getCaseId()));
		Assert.assertEquals(ids(caseDao.findAllCasesDueToExpireByCronExp(CRON_B.toLowerCase())), Arrays.asList(r1.getCaseId()));
		if (POSTGRES) {
			Assert.assertEquals(caseDao.findAllCasesDueToExpireByCronExp(CRON_B + " ").length, 0); // a trailing space counts
		} else {
			Assert.assertEquals(ids(caseDao.findAllCasesDueToExpireByCronExp(CRON_B + " ")), Arrays.asList(r1.getCaseId()));
		}
		Assert.assertEquals(caseDao.findAllCasesDueToExpireByCronExp(" " + CRON_B).length, 0);
		Assert.assertEquals(caseDao.findAllCasesDueToExpireByCronExp(CRON_A).length, 0);
	}

	@Test(groups = "read", dependsOnMethods = { "fixtureIsWrittenInOneTransaction" })
	public void openCronTextsAreReturnedOnceEach() {
		// cron B is the case timer's and work item 10's (once); cron C is work item 7's; cron A's work item is overdue
		String[] found = caseDao.findAllExistingOpenCaseCronExp();
		List<String> sorted = new ArrayList<String>(Arrays.asList(found));
		Collections.sort(sorted);
		List<String> expected = new ArrayList<String>(Arrays.asList(CRON_B, CRON_C));
		Collections.sort(expected);
		Assert.assertEquals(sorted, expected);
	}

	/** reading the same row twice in one transaction gives a new object from the database each time */
	@Test(groups = "read", dependsOnMethods = { "fixtureIsWrittenInOneTransaction" })
	public void theSameSelectTwiceInOneTransactionGivesANewObject() {
		inTransaction(new Work() {
			public void run(TransactionStatus status) {
				CaseVo first = caseDao.getCaseById(r1.getCaseId());
				first.setCaseStatus("changedInJava");
				CaseVo second = caseDao.getCaseById(r1.getCaseId());
				Assert.assertNotSame(second, first);
				Assert.assertEquals(second.getCaseStatus(), "open");

				TaskVo[] firstTasks = caseDao.findWorkItemsFromRootCaseId(r1.getCaseId());
				firstTasks[0].setTaskStatus("changedInJava");
				TaskVo[] secondTasks = caseDao.findWorkItemsFromRootCaseId(r1.getCaseId());
				Assert.assertNotSame(secondTasks[0], firstTasks[0]);
				Assert.assertEquals(secondTasks[0].getTaskStatus(), "enabled");
			}
		});
	}

	//=========================================================
	// Errors, rolled-back work and the methods that change rows
	//=========================================================

	/** a second case timer whose name differs from the first only in letter case and a trailing space */
	@Test(dependsOnGroups = "read", expectedExceptions = DataIntegrityViolationException.class)
	public void caseTimerNameThatDiffersOnlyByCaseAndTrailingSpaceIsADuplicate() {
		try {
			inTransaction(new Work() {
				public void run(TransactionStatus status) {
					TimeToLiveSchedulerVo duplicate = new TimeToLiveSchedulerVo();
					duplicate.setCaseId(r1.getCaseId());
					duplicate.setSchedulerRef(POSTGRES ? "S1" : "S1 "); // PostgreSQL ignores letter case only
					duplicate.setCronExp(CRON_B);
					duplicate.setCreatedDate(written);
					duplicate.setUpdatedDate(written);
					caseDao.addTimeToLiveScheduler(duplicate);
				}
			});
		} catch (DataIntegrityViolationException e) {
			assertError(rootSql(e), 1062, "23505");
			throw e;
		}
	}

	@Test(dependsOnGroups = "read", expectedExceptions = DataIntegrityViolationException.class)
	public void nullInANotNullColumnIsRefused() {
		try {
			inTransaction(new Work() {
				public void run(TransactionStatus status) {
					TokenVo token = newToken(null, null);
					caseDao.createToken(token);
				}
			});
		} catch (DataIntegrityViolationException e) {
			assertError(rootSql(e), 1048, "23502");
			throw e;
		}
	}

	@Test(dependsOnGroups = "read", expectedExceptions = DataIntegrityViolationException.class)
	public void textThatIsTooLongIsRefused() {
		try {
			inTransaction(new Work() {
				public void run(TransactionStatus status) {
					char[] longText = new char[400];
					Arrays.fill(longText, 'x');
					caseDao.addEventAudit(newAudit(r1, null, "new", "open", "open", true, new String(longText), null, null));
				}
			});
		} catch (DataIntegrityViolationException e) {
			assertError(rootSql(e), 1406, "22001");
			throw e;
		}
	}

	/** the column is Latin-1: letters of that character set are kept (the euro sign too, as Cp1252 has it), others become ? */
	@Test(dependsOnGroups = "read")
	public void textOutsideLatin1IsStoredAsAQuestionMark() throws Exception {
		final EventAuditVo audit = newAudit(r2, null, "new", "open", "open", true, "rü€中", null, null);
		inTransaction(new Work() {
			public void run(TransactionStatus status) {
				caseDao.addEventAudit(audit);
			}
		});
		List<Map<String, String>> rows = query("select RESOURCE_ID from operon_event_audit where EVENT_AUDIT_ID = " + audit.getEventAuditId());
		Assert.assertEquals(rows.get(0).get("RESOURCE_ID"), POSTGRES ? "rü€中" : "rü€?");
	}

	/** removeCase does nothing */
	@Test(dependsOnGroups = "read")
	public void removeCaseDoesNothing() throws Exception {
		caseDao.removeCase(r2.getCaseId());
		caseDao.removeCase(Long.valueOf(caseBase + 999));
		Assert.assertNotNull(caseDao.getCaseById(r2.getCaseId()));
		Assert.assertEquals(count("operon_case where CASE_ID between " + r1.getCaseId() + " and " + r2.getCaseId()), 4);
	}

	/** a transaction rolled back after taking a case id and a work item id: its rows are gone, the ids are not given back */
	@Test(dependsOnGroups = "read")
	public void rolledBackTransactionLeavesNoRowsAndIdsAreNotGivenBack() throws Exception {
		final Long[] ids = new Long[2];
		inTransaction(new Work() {
			public void run(TransactionStatus status) {
				CaseVo extra = newCase("NetC", "NetC", "open", null, null, null);
				ids[0] = caseDao.createCase(extra);
				TaskVo task = newTask(extra, "enabled", false, null, null, 0, 1);
				ids[1] = caseDao.createTask(task);
				status.setRollbackOnly();
			}
		});
		Assert.assertEquals(ids[0], Long.valueOf(caseBase + 5));
		Assert.assertEquals(ids[1], Long.valueOf(taskBase + 14));
		Assert.assertNull(caseDao.getCaseById(ids[0]));
		Assert.assertEquals(count("operon_case"), 4);
		Assert.assertEquals(count("operon_task"), 13);

		// the next ids are one higher
		final Long[] next = new Long[2];
		inTransaction(new Work() {
			public void run(TransactionStatus status) {
				CaseVo extra = newCase("NetC", "NetC", "closed", null, null, null);
				next[0] = caseDao.createCase(extra);
				next[1] = caseDao.createTask(newTask(extra, "finished", false, null, null, 0, 1));
			}
		});
		Assert.assertEquals(next[0], Long.valueOf(caseBase + 6));
		Assert.assertEquals(next[1], Long.valueOf(taskBase + 15));
	}

	/** each of the three updates with the right lock version changes the row; with a stale one it raises and changes nothing */
	@Test(dependsOnGroups = "read")
	public void lockVersionedUpdates() throws Exception {
		final Date changed = farFuture;

		// ---- case
		final CaseVo caseVo = caseDao.getCaseById(r2.getCaseId());
		caseVo.setCaseStatus("suspended");
		caseVo.setLockVersion(Long.valueOf(1));
		caseVo.setUpdatedDate(changed);
		inTransaction(new Work() {
			public void run(TransactionStatus status) {
				caseDao.updateCaseStatus(caseVo, Long.valueOf(0));
			}
		});
		CaseVo reread = caseDao.getCaseById(r2.getCaseId());
		Assert.assertEquals(reread.getCaseStatus(), "suspended");
		Assert.assertEquals(reread.getLockVersion(), Long.valueOf(1));
		assertDate(reread.getUpdatedDate(), t0 + 7200 * 1000L, "case updatedDate");
		caseVo.setCaseStatus("closed");
		caseVo.setLockVersion(Long.valueOf(2));
		try {
			inTransaction(new Work() {
				public void run(TransactionStatus status) {
					caseDao.updateCaseStatus(caseVo, Long.valueOf(0)); // 0 is stale: the row is at 1
				}
			});
			Assert.fail("expected a DaoLockVersionException");
		} catch (DaoLockVersionException e) {
			Assert.assertTrue(e.getMessage().startsWith("Cannot update Case id " + r2.getCaseId() + " to status closed"), e.getMessage());
		}
		reread = caseDao.getCaseById(r2.getCaseId());
		Assert.assertEquals(reread.getCaseStatus(), "suspended");
		Assert.assertEquals(reread.getLockVersion(), Long.valueOf(1));

		// ---- token
		final TokenVo tokenVo = caseDao.findFreeTokensThatEnabledTask(tasks[1])[0];
		tokenVo.setTokenStatus("locked");
		tokenVo.setLockByTaskId(tasks[1].getTaskId());
		tokenVo.setLockVersion(Long.valueOf(1));
		tokenVo.setUpdatedDate(changed);
		inTransaction(new Work() {
			public void run(TransactionStatus status) {
				caseDao.updateToken(tokenVo, Long.valueOf(0));
			}
		});
		List<Map<String, String>> tokenRow = query("select TOKEN_STATUS, LOCK_BY_TASK_ID, LOCK_VERSION from operon_token where TOKEN_ID = " + token1.getTokenId());
		Assert.assertEquals(tokenRow.get(0).get("TOKEN_STATUS"), "locked");
		Assert.assertEquals(tokenRow.get(0).get("LOCK_BY_TASK_ID"), String.valueOf(tasks[1].getTaskId()));
		Assert.assertEquals(tokenRow.get(0).get("LOCK_VERSION"), "1");
		Assert.assertEquals(timestamps("select UPDATED_DATE from operon_token where TOKEN_ID = " + token1.getTokenId())[0], t0 + 7200 * 1000L);
		Assert.assertEquals(caseDao.findFreeTokensThatEnabledTask(tasks[1]).length, 0);
		tokenVo.setTokenStatus("consumed");
		tokenVo.setLockVersion(Long.valueOf(2));
		try {
			inTransaction(new Work() {
				public void run(TransactionStatus status) {
					caseDao.updateToken(tokenVo, Long.valueOf(0));
				}
			});
			Assert.fail("expected a DaoLockVersionException");
		} catch (DaoLockVersionException e) {
			Assert.assertTrue(e.getMessage().startsWith("Cannot update Token id " + token1.getTokenId() + " to status consumed"), e.getMessage());
		}
		tokenRow = query("select TOKEN_STATUS, LOCK_VERSION from operon_token where TOKEN_ID = " + token1.getTokenId());
		Assert.assertEquals(tokenRow.get(0).get("TOKEN_STATUS"), "locked");
		Assert.assertEquals(tokenRow.get(0).get("LOCK_VERSION"), "1");

		// ---- work item
		TaskVo found = null;
		for (TaskVo candidate : caseDao.findWorkItemsFromRootCaseId(r1.getCaseId())) {
			if (candidate.getTaskId().equals(tasks[2].getTaskId())) {
				found = candidate;
			}
		}
		final TaskVo taskVo = found;
		taskVo.setTaskStatus("in_progress");
		taskVo.setLockVersion(Long.valueOf(1));
		taskVo.setRetryCount(Long.valueOf(2));
		taskVo.setActualCompletionDate(changed);
		taskVo.setInProgressTimeout(changed);
		taskVo.setUpdatedDate(changed);
		inTransaction(new Work() {
			public void run(TransactionStatus status) {
				caseDao.updateTaskStatus(taskVo, Long.valueOf(0));
			}
		});
		TaskVo updated = null;
		for (TaskVo candidate : caseDao.findActivitiesFromRootCaseId(r1.getCaseId())) {
			if (candidate.getTaskId().equals(tasks[2].getTaskId())) {
				updated = candidate;
			}
		}
		Assert.assertNotNull(updated);
		Assert.assertEquals(updated.getTaskStatus(), "in_progress");
		Assert.assertEquals(updated.getLockVersion(), Long.valueOf(1));
		Assert.assertEquals(updated.getRetryCount(), Long.valueOf(2));
		assertDate(updated.getActualCompletionDate(), t0 + 7200 * 1000L, "task actualCompletionDate");
		assertDate(updated.getInProgressTimeout(), t0 + 7200 * 1000L, "task inProgressTimeout");
		assertDate(updated.getUpdatedDate(), t0 + 7200 * 1000L, "task updatedDate");
		taskVo.setTaskStatus("finished");
		taskVo.setLockVersion(Long.valueOf(2));
		try {
			inTransaction(new Work() {
				public void run(TransactionStatus status) {
					caseDao.updateTaskStatus(taskVo, Long.valueOf(0));
				}
			});
			Assert.fail("expected a DaoLockVersionException");
		} catch (DaoLockVersionException e) {
			Assert.assertTrue(e.getMessage().startsWith("Cannot update Task id " + tasks[2].getTaskId() + " to status finished"), e.getMessage());
		}
		List<Map<String, String>> taskRow = query("select TASK_STATUS, LOCK_VERSION from operon_task where TASK_ID = " + tasks[2].getTaskId());
		Assert.assertEquals(taskRow.get(0).get("TASK_STATUS"), "in_progress");
		Assert.assertEquals(taskRow.get(0).get("LOCK_VERSION"), "1");
	}

	//=========================================================
	// Helpers
	//=========================================================

	private interface Work {
		void run(TransactionStatus status);
	}

	@SuppressWarnings({ "unchecked", "rawtypes" })
	private void inTransaction(final Work work) {
		new TransactionTemplate(transactionManager).execute(new TransactionCallback() {
			public Object doInTransaction(TransactionStatus status) {
				work.run(status);
				return null;
			}
		});
	}

	private void assertCase(CaseVo found, Long id, Long root, Long parent, String typeRef, String rootTypeRef, String status, long expiry, long lockVersion) {
		Assert.assertNotNull(found, "case " + id);
		Assert.assertEquals(found.getCaseId(), id);
		Assert.assertEquals(found.getRootParentCaseId(), root);
		Assert.assertEquals(found.getParentCaseId(), parent);
		Assert.assertEquals(found.getCaseTypeRef(), typeRef);
		Assert.assertEquals(found.getRootCaseTypeRef(), rootTypeRef);
		Assert.assertEquals(found.getCaseStatus(), status);
		assertDate(found.getExpiryDate(), expiry, "expiryDate");
		Assert.assertEquals(found.getLockVersion(), Long.valueOf(lockVersion));
		assertDate(found.getUpdatedDate(), t0, "updatedDate");
		assertDate(found.getCreatedDate(), t0, "createdDate");
		Assert.assertEquals(found.getCaseId().getClass(), Long.class);
		Assert.assertEquals(found.getLockVersion().getClass(), Long.class);
	}

	/** a date comes back as a java.util.Date at the whole second; -1 means NULL */
	private static void assertDate(Date actual, long expectedMillis, String what) {
		if (expectedMillis == -1) {
			Assert.assertNull(actual, what);
		} else {
			Assert.assertNotNull(actual, what);
			Assert.assertEquals(actual.getClass(), Date.class, what);
			Assert.assertEquals(actual.getTime(), expectedMillis, what);
		}
	}

	/** the ids of cases, work items, as a list; sorted by id when the finder does not say how it orders */
	private static List<Long> ids(CaseVo[] cases) {
		List<Long> ids = new ArrayList<Long>();
		for (CaseVo found : cases) {
			ids.add(found.getCaseId());
		}
		Collections.sort(ids);
		return ids;
	}

	private static List<Long> ids(TaskVo[] found) {
		return ids(found, false);
	}

	private static List<Long> ids(TaskVo[] found, boolean sorted) {
		List<Long> ids = new ArrayList<Long>();
		for (TaskVo task : found) {
			ids.add(task.getTaskId());
		}
		if (sorted) {
			Collections.sort(ids);
		}
		return ids;
	}

	private List<Long> taskIds(int... numbers) {
		List<Long> ids = new ArrayList<Long>();
		for (int number : numbers) {
			ids.add(Long.valueOf(taskBase + number));
		}
		return ids;
	}

	/** a database error: MySQL's error number, or PostgreSQL's SQLSTATE */
	private static void assertError(SQLException sql, int mysqlCode, String postgresState) {
		if (POSTGRES) {
			Assert.assertEquals(sql.getSQLState(), postgresState);
		} else {
			Assert.assertEquals(sql.getErrorCode(), mysqlCode);
		}
	}

	/** how a boolean comes back from a plain query: 1 or 0 on MySQL (text and numbers), t or f on PostgreSQL */
	private static String bool(boolean value) {
		return POSTGRES ? (value ? "t" : "f") : (value ? "1" : "0");
	}

	private static SQLException rootSql(Throwable throwable) {
		Throwable root = throwable;
		while (root.getCause() != null) {
			root = root.getCause();
		}
		Assert.assertTrue(root instanceof SQLException, "root cause is " + root);
		return (SQLException) root;
	}

	//---- plain JDBC, on the same data source

	private void update(String sql) throws Exception {
		Connection connection = dataSource.getConnection();
		try {
			PreparedStatement statement = connection.prepareStatement(sql);
			try {
				statement.executeUpdate();
			} finally {
				statement.close();
			}
		} finally {
			connection.close();
		}
	}

	private List<Map<String, String>> query(String sql) throws Exception {
		Connection connection = dataSource.getConnection();
		try {
			PreparedStatement statement = connection.prepareStatement(sql);
			try {
				ResultSet resultSet = statement.executeQuery();
				ResultSetMetaData meta = resultSet.getMetaData();
				List<Map<String, String>> rows = new ArrayList<Map<String, String>>();
				while (resultSet.next()) {
					Map<String, String> row = new LinkedHashMap<String, String>();
					for (int i = 1; i <= meta.getColumnCount(); i++) {
						row.put(meta.getColumnLabel(i).toUpperCase(Locale.ROOT), resultSet.getString(i)); // PostgreSQL gives lower-case labels
					}
					rows.add(row);
				}
				return rows;
			} finally {
				statement.close();
			}
		} finally {
			connection.close();
		}
	}

	/** the values of a one-column timestamp query, in milliseconds, in the order the rows come */
	private long[] timestamps(String sql) throws Exception {
		Connection connection = dataSource.getConnection();
		try {
			PreparedStatement statement = connection.prepareStatement(sql);
			try {
				ResultSet resultSet = statement.executeQuery();
				List<Long> values = new ArrayList<Long>();
				while (resultSet.next()) {
					values.add(Long.valueOf(resultSet.getTimestamp(1).getTime()));
				}
				long[] result = new long[values.size()];
				for (int i = 0; i < result.length; i++) {
					result[i] = values.get(i).longValue();
				}
				return result;
			} finally {
				statement.close();
			}
		} finally {
			connection.close();
		}
	}

	private int count(String table) throws Exception {
		return Integer.parseInt(query("select count(*) as N from " + table).get(0).get("N"));
	}

	private long sequence(String table) throws Exception {
		// the last id given out (0 when none): the id table's value on MySQL, the sequence's position on PostgreSQL
		String sql = POSTGRES ? "select case when is_called then last_value else last_value - 1 end as id from " + table
				: "select id from " + table;
		return Long.parseLong(query(sql).get(0).get("ID"));
	}
}
