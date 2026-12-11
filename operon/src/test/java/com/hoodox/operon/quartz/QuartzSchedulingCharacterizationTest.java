package com.hoodox.operon.quartz;

import java.lang.reflect.Constructor;
import java.lang.reflect.Field;
import java.lang.reflect.InvocationHandler;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;
import java.lang.reflect.Proxy;
import java.util.ArrayList;
import java.util.Date;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Properties;
import java.util.TreeSet;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;

import org.quartz.Scheduler;
import org.quartz.impl.StdSchedulerFactory;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.context.ApplicationContext;
import org.testng.Assert;
import org.testng.annotations.AfterMethod;
import org.testng.annotations.BeforeMethod;
import org.testng.annotations.Test;

import com.hoodox.commons.configurable.ConfigurationHelper;
import com.hoodox.operon.persistence.iface.CaseDao;
import com.hoodox.operon.valueobjects.CaseVo;
import com.hoodox.operon.valueobjects.TaskVo;
import com.hoodox.operon.wfnet.CaseType;
import com.hoodox.operon.wfnet.RootCaseType;
import com.hoodox.operon.wfnet.Transition;
import com.hoodox.operon.workflow.Activity;
import com.hoodox.operon.workflow.Case;
import com.hoodox.operon.workflow.Operon;
import com.hoodox.operon.workflow.WorkItem;
import com.hoodox.operon.workflow.WorkflowCoreEngineImpl;

/**
 * Characterization test of how {@link WorkflowCoreEngineImpl} hands jobs and triggers to the Quartz
 * scheduler: job and trigger names, groups, job classes, job data keys, trigger types, cron
 * expressions, misfire instructions and start times, and the text of the cron expression that the
 * timer job passes on. It runs against a scheduler of its own that keeps its jobs in memory and is
 * not started (so no job runs), apart from the one test that lets the timer job fire.
 * <p>
 * It is written so that the same source compiles and passes on Quartz 1.8 and on Quartz 2: it names
 * only <code>org.quartz.Scheduler</code> and the scheduler factory, and reads jobs and triggers by
 * reflection, because the two versions have different job and trigger classes.
 * <p>
 * Where a path of the engine is private it is reached by reflection, and that is said at the test:
 * the expire-case path and the delete path. The others go through the engine's public methods.
 */
public class QuartzSchedulingCharacterizationTest {

	private static final String APP = "TestApp";
	private static final String GROUP = "com.operon.quartz.GROUP_" + APP;
	private static final String REGISTRY_WITHOUT_NETS = "OperonRegistryNoNets.xml";

	private final Logger log = LoggerFactory.getLogger(this.getClass().getName());

	/** one call of scheduleJob or deleteJob on the scheduler, as the engine made it */
	private static final class Call {
		final String method;
		final Object[] args;

		Call(String method, Object[] args) {
			this.method = method;
			this.args = args;
		}
	}

	private Scheduler real;
	private Scheduler recording;
	private final List<Call> calls = new ArrayList<Call>();
	private Object schedulerBefore;

	//=========================================================
	// Set-up: a scheduler of our own, put in place of the one Operon would start
	//=========================================================

	@BeforeMethod
	public void setUp() throws Exception {
		Properties props = new Properties();
		props.setProperty("org.quartz.scheduler.instanceName", "CharacterizationTest_" + System.nanoTime());
		props.setProperty("org.quartz.scheduler.skipUpdateCheck", "true");
		props.setProperty("org.quartz.threadPool.class", "org.quartz.simpl.SimpleThreadPool");
		props.setProperty("org.quartz.threadPool.threadCount", "2");
		props.setProperty("org.quartz.jobStore.class", "org.quartz.simpl.RAMJobStore");
		real = new StdSchedulerFactory(props).getScheduler();

		calls.clear();
		recording = (Scheduler) Proxy.newProxyInstance(Scheduler.class.getClassLoader(),
				new Class[] { Scheduler.class }, new InvocationHandler() {
					public Object invoke(Object proxy, Method method, Object[] args) throws Throwable {
						if (method.getName().equals("scheduleJob") || method.getName().equals("deleteJob")) {
							calls.add(new Call(method.getName(), args));
						}
						try {
							return method.invoke(real, args);
						} catch (InvocationTargetException e) {
							throw e.getCause();
						}
					}
				});
		Field field = Operon.class.getDeclaredField("scheduler");
		field.setAccessible(true);
		schedulerBefore = field.get(Operon.getInstance());
		field.set(Operon.getInstance(), recording);
	}

	@AfterMethod
	public void tearDown() throws Exception {
		Field field = Operon.class.getDeclaredField("scheduler");
		field.setAccessible(true);
		field.set(Operon.getInstance(), schedulerBefore);
		real.shutdown();
	}

	//=========================================================
	// The six paths
	//=========================================================

	/** finish an activity at once: a job that starts now (public static method) */
	@Test
	public void finishActivityIsScheduledToRunNow() throws Exception {
		TaskVo taskVo = taskVo(11L, "t1", null);
		Activity activity = newActivity(taskVo);

		Date before = new Date();
		WorkflowCoreEngineImpl._autoTriggerFinishActivityUsingQuartzScheduler(activity);
		Date after = new Date();

		Call call = onlyCall("scheduleJob");
		Object job = call.args[0];
		Object trigger = call.args[1];
		assertJob(job, "Activity_11", GROUP, "com.hoodox.operon.quartz.jobs.FinishActivityJob", "activity", "triggerContext");
		Map<?, ?> data = jobData(job);
		Assert.assertSame(data.get("activity"), activity);
		Object resource = data.get("triggerContext").getClass().getMethod("getCurrentResource").invoke(data.get("triggerContext"));
		Assert.assertEquals(resource.getClass().getMethod("getId").invoke(resource), "Tester");
		assertSimpleTriggerStartingBetween(trigger, "Activity_11", GROUP, before, after);
		Assert.assertTrue(hasJob("Activity_11", GROUP));
	}

	/** start a timed work item in the future: a job that starts at the trigger time (public static method) */
	@Test
	public void timedWorkItemInTheFutureIsScheduledAtItsTriggerTime() throws Exception {
		Date triggerTime = new Date(System.currentTimeMillis() + 3600 * 1000L);
		WorkItem workItem = newWorkItem(taskVo(7L, "t1", triggerTime));

		WorkflowCoreEngineImpl._setStartWorkItemTimerUsingQuartzScheduler(workItem, APP, log);

		Call call = onlyCall("scheduleJob");
		assertJob(call.args[0], "WorkItem_7", GROUP, "com.hoodox.operon.quartz.jobs.StartWorkItemJob",
				"workItem", "triggerContext", "applicationName");
		Assert.assertEquals(jobData(call.args[0]).get("applicationName"), APP);
		Assert.assertSame(jobData(call.args[0]).get("workItem"), workItem);
		assertSimpleTrigger(call.args[1], "WorkItem_7", GROUP);
		Assert.assertEquals(((Date) invoke(call.args[1], "getStartTime")).getTime(), triggerTime.getTime());
	}

	/** start a timed work item that is already due: a job that starts now (public static method) */
	@Test
	public void timedWorkItemThatIsDueIsScheduledToRunNow() throws Exception {
		WorkItem workItem = newWorkItem(taskVo(8L, "t1", new Date(System.currentTimeMillis() - 3600 * 1000L)));

		Date before = new Date();
		WorkflowCoreEngineImpl._setStartWorkItemTimerUsingQuartzScheduler(workItem, APP, log);
		Date after = new Date();

		Call call = onlyCall("scheduleJob");
		assertJob(call.args[0], "WorkItem_8", GROUP, "com.hoodox.operon.quartz.jobs.StartWorkItemJob",
				"workItem", "triggerContext", "applicationName");
		assertSimpleTriggerStartingBetween(call.args[1], "WorkItem_8", GROUP, before, after);
	}

	/** scheduling the same timed work item twice: the second is refused by Quartz, the engine logs it and goes on */
	@Test
	public void timedWorkItemScheduledTwiceIsNotAnError() throws Exception {
		WorkItem workItem = newWorkItem(taskVo(9L, "t1", new Date(System.currentTimeMillis() + 3600 * 1000L)));

		WorkflowCoreEngineImpl._setStartWorkItemTimerUsingQuartzScheduler(workItem, APP, log);
		WorkflowCoreEngineImpl._setStartWorkItemTimerUsingQuartzScheduler(workItem, APP, log);

		Assert.assertEquals(calls.size(), 2);
		Assert.assertTrue(hasJob("WorkItem_9", GROUP));
	}

	/** expire a case: a job that starts now (private static method, reached by reflection) */
	@Test
	public void expireCaseIsScheduledToRunNow() throws Exception {
		CaseVo caseVo = new CaseVo();
		caseVo.setCaseId(Long.valueOf(5));
		caseVo.setCaseTypeRef("TestNet");
		Constructor<Case> constructor = Case.class.getDeclaredConstructor(String.class, CaseVo.class, CaseType.class);
		constructor.setAccessible(true);
		Case aCase = constructor.newInstance(APP, caseVo, rootCaseType());
		Method method = WorkflowCoreEngineImpl.class.getDeclaredMethod("_triggerExpireCaseJobUsingQuartzScheduler", Case.class, Logger.class);
		method.setAccessible(true);

		Date before = new Date();
		method.invoke(null, aCase, log);
		Date after = new Date();

		Call call = onlyCall("scheduleJob");
		assertJob(call.args[0], "ExpireCase_TestNet_5", GROUP, "com.hoodox.operon.quartz.jobs.ExpireCaseJob", "case");
		Assert.assertSame(jobData(call.args[0]).get("case"), aCase);
		assertSimpleTriggerStartingBetween(call.args[1], "ExpireCase_TestNet_5", GROUP, before, after);
	}

	/**
	 * register the implicit cron jobs found in the database at start-up (public method). The three texts are
	 * what nets and the database hold: lower case with two spaces in a row, mixed case, and a trailing space.
	 */
	@Test
	public void implicitCronJobsAreRegisteredWithTheCronTextUpperCased() throws Exception {
		String[] netTexts = { "0  0 12 ? * mon-sun", "0 0/5 * ? * Mon-Sun", "0 0 12 ? * MON-SUN " };
		String[] triggerTexts = { "0  0 12 ? * MON-SUN", "0 0/5 * ? * MON-SUN", "0 0 12 ? * MON-SUN " };
		WorkflowCoreEngineImpl engine = newEngine(cronDao(netTexts));

		engine._registerImplicitSchedulersWithQuartzAtStartup();

		Assert.assertEquals(calls.size(), 3);
		Map<String, Call> byJobName = new HashMap<String, Call>();
		for (Call call : calls) {
			Assert.assertEquals(call.method, "scheduleJob");
			byJobName.put(nameOf(call.args[0]), call);
		}
		for (int i = 0; i < netTexts.length; i++) {
			// the job and trigger are named with the text the net (or the database) holds
			Call call = byJobName.get(netTexts[i]);
			Assert.assertNotNull(call, "[" + netTexts[i] + "]");
			assertJob(call.args[0], netTexts[i], GROUP, "com.hoodox.operon.quartz.jobs.TriggerExpireCasesOrStartWorkItemsJob",
					"applicationName");
			Assert.assertEquals(jobData(call.args[0]).get("applicationName"), APP);
			assertCronTrigger(call.args[1], netTexts[i], GROUP, triggerTexts[i]);
		}
	}

	/** the cron text the timer job passes on to the engine is the trigger's text, upper case (the job is fired for real) */
	@Test
	public void timerJobPassesTheUpperCasedCronText() throws Exception {
		final CountDownLatch fired = new CountDownLatch(1);
		final List<String> passed = new ArrayList<String>();
		WorkflowCoreEngineImpl engine = new WorkflowCoreEngineImpl(REGISTRY_WITHOUT_NETS, new ConfigurationHelper(),
				cronDao("0/1  * * ? * mon-sun")) {
			@Override
			public void _triggerExpiredCasesOrStartDueWorkItems(String cronExp) {
				passed.add(cronExp);
				fired.countDown();
			}
		};
		setApplicationName(engine);
		putApplicationContext(engine);
		try {
			engine._registerImplicitSchedulersWithQuartzAtStartup();
			real.start();
			Assert.assertTrue(fired.await(20, TimeUnit.SECONDS), "the timer job did not run");
		} finally {
			removeApplicationContext();
		}
		Assert.assertEquals(passed.get(0), "0/1  * * ? * MON-SUN");
	}

	/** the monitor for timed-out activities: a cron job (public method) */
	@Test
	public void monitorActivityJobIsRegisteredWithItsCronText() throws Exception {
		WorkflowCoreEngineImpl engine = newEngine(null);
		engine.setRetryActivityCronInterval("0 0/5 * * * ?");

		engine._startMonitoringForTimeoutActivitiesAtStartupUsingQuartzScheduler();

		Call call = onlyCall("scheduleJob");
		assertJob(call.args[0], "monitorActivity", GROUP, "com.hoodox.operon.quartz.jobs.MonitorActivityJob", "applicationName");
		Assert.assertEquals(jobData(call.args[0]).get("applicationName"), APP);
		assertCronTrigger(call.args[1], "monitorActivity", GROUP, "0 0/5 * * * ?");
	}

	/** a cron text that is not valid: the engine refuses with a BaseSystemException */
	@Test
	public void monitorActivityJobWithInvalidCronTextIsRefused() throws Exception {
		WorkflowCoreEngineImpl engine = newEngine(null);
		engine.setRetryActivityCronInterval("not a cron text");
		try {
			engine._startMonitoringForTimeoutActivitiesAtStartupUsingQuartzScheduler();
			Assert.fail("expected an exception");
		} catch (com.hoodox.commons.exceptions.BaseSystemException e) {
			Assert.assertEquals(e.getClass(), com.hoodox.commons.exceptions.BaseSystemException.class);
			Assert.assertEquals(e.getErrorCode(), "quartz_registerjob_error");
			Assert.assertTrue(e.getMessage().startsWith("Cannot register cron job monitorActivity"), e.getMessage());
		}
		Assert.assertEquals(calls.size(), 0);
	}

	/** delete a timed work item's job (private static method, reached by reflection) */
	@Test
	public void timedWorkItemJobIsDeletedByNameAndGroup() throws Exception {
		WorkItem workItem = newWorkItem(taskVo(7L, "t1", new Date(System.currentTimeMillis() + 3600 * 1000L)));
		WorkflowCoreEngineImpl._setStartWorkItemTimerUsingQuartzScheduler(workItem, APP, log);
		Assert.assertTrue(hasJob("WorkItem_7", GROUP));
		Method delete = WorkflowCoreEngineImpl.class.getDeclaredMethod("_deleteASingleTimedWorkItemJobUsingQuartzScheduler",
				String.class, WorkItem.class, Logger.class);
		delete.setAccessible(true);

		delete.invoke(null, APP, workItem, log);

		Assert.assertEquals(calls.size(), 2);
		Call call = calls.get(1);
		Assert.assertEquals(call.method, "deleteJob");
		Assert.assertEquals(keyNameOf(call.args), "WorkItem_7");
		Assert.assertEquals(keyGroupOf(call.args), GROUP);
		Assert.assertFalse(hasJob("WorkItem_7", GROUP));

		// a job that is not there: nothing is deleted and nothing is raised
		delete.invoke(null, APP, workItem, log);
		Assert.assertEquals(calls.size(), 2);
	}

	//=========================================================
	// Building what the engine needs
	//=========================================================

	private RootCaseType rootCaseType() {
		RootCaseType rootCaseType = new RootCaseType();
		rootCaseType.setId("TestNet");
		rootCaseType.setResourceManagerInterface("com.hoodox.operon.resources.TestResourceManager");
		Transition transition = new Transition();
		transition.setId("t1");
		transition.setTriggerType("auto");
		rootCaseType.setTransitions(new Transition[] { transition });
		return rootCaseType;
	}

	private TaskVo taskVo(Long taskId, String transitionRef, Date triggerTime) {
		TaskVo taskVo = new TaskVo();
		taskVo.setTaskId(taskId);
		taskVo.setWfnetTransitionRef(transitionRef);
		taskVo.setTriggerTime(triggerTime);
		return taskVo;
	}

	private Activity newActivity(TaskVo taskVo) throws Exception {
		Constructor<Activity> constructor = Activity.class.getDeclaredConstructor(String.class, TaskVo.class, CaseType.class);
		constructor.setAccessible(true);
		return constructor.newInstance(APP, taskVo, rootCaseType());
	}

	private WorkItem newWorkItem(TaskVo taskVo) throws Exception {
		Constructor<WorkItem> constructor = WorkItem.class.getDeclaredConstructor(String.class, TaskVo.class, CaseType.class);
		constructor.setAccessible(true);
		return constructor.newInstance(APP, taskVo, rootCaseType());
	}

	/** an engine that has read a registry without nets, with the application name set (a private field) */
	private WorkflowCoreEngineImpl newEngine(CaseDao caseDao) throws Exception {
		WorkflowCoreEngineImpl engine = new WorkflowCoreEngineImpl(REGISTRY_WITHOUT_NETS, new ConfigurationHelper(), caseDao);
		setApplicationName(engine);
		return engine;
	}

	private void setApplicationName(WorkflowCoreEngineImpl engine) throws Exception {
		Field field = WorkflowCoreEngineImpl.class.getDeclaredField("applicationName");
		field.setAccessible(true);
		field.set(engine, APP);
	}

	/** a CaseDao that knows only the cron texts of the open cases and enabled work items */
	private CaseDao cronDao(final String... cronTexts) {
		return (CaseDao) Proxy.newProxyInstance(CaseDao.class.getClassLoader(), new Class[] { CaseDao.class },
				new InvocationHandler() {
					public Object invoke(Object proxy, Method method, Object[] args) throws Throwable {
						if (method.getName().equals("findAllExistingOpenCaseCronExp")) {
							return cronTexts;
						}
						throw new UnsupportedOperationException(method.getName());
					}
				});
	}

	/** lets Operon.getApplicationContext(APP) give the engine for the bean name the jobs ask for */
	@SuppressWarnings("unchecked")
	private void putApplicationContext(final WorkflowCoreEngineImpl engine) throws Exception {
		ApplicationContext context = (ApplicationContext) Proxy.newProxyInstance(ApplicationContext.class.getClassLoader(),
				new Class[] { ApplicationContext.class }, new InvocationHandler() {
					public Object invoke(Object proxy, Method method, Object[] args) throws Throwable {
						if (method.getName().equals("getBean") && "workflowCoreEngineTarget".equals(args[0])) {
							return engine;
						}
						throw new UnsupportedOperationException(method.getName());
					}
				});
		Field field = Operon.class.getDeclaredField("appCtxMap");
		field.setAccessible(true);
		((Map) field.get(null)).put(APP, context);
	}

	@SuppressWarnings("unchecked")
	private void removeApplicationContext() throws Exception {
		Field field = Operon.class.getDeclaredField("appCtxMap");
		field.setAccessible(true);
		((Map) field.get(null)).remove(APP);
	}

	//=========================================================
	// Reading jobs and triggers, whichever Quartz version they come from
	//=========================================================

	private Call onlyCall(String method) {
		Assert.assertEquals(calls.size(), 1);
		Assert.assertEquals(calls.get(0).method, method);
		return calls.get(0);
	}

	private static Object invoke(Object target, String method) throws Exception {
		return target.getClass().getMethod(method).invoke(target);
	}

	private static boolean has(Object target, String method) {
		for (Method m : target.getClass().getMethods()) {
			if (m.getName().equals(method) && m.getParameterTypes().length == 0) {
				return true;
			}
		}
		return false;
	}

	/** the name of a job or trigger: getName() in Quartz 1, getKey().getName() in Quartz 2 */
	private static String nameOf(Object jobOrTrigger) throws Exception {
		if (has(jobOrTrigger, "getName")) {
			return (String) invoke(jobOrTrigger, "getName");
		}
		return (String) invoke(invoke(jobOrTrigger, "getKey"), "getName");
	}

	private static String groupOf(Object jobOrTrigger) throws Exception {
		if (has(jobOrTrigger, "getGroup")) {
			return (String) invoke(jobOrTrigger, "getGroup");
		}
		return (String) invoke(invoke(jobOrTrigger, "getKey"), "getGroup");
	}

	/** the (name, group) of a deleteJob call: two strings in Quartz 1, a JobKey in Quartz 2 */
	private static String keyNameOf(Object[] args) throws Exception {
		return args[0] instanceof String ? (String) args[0] : (String) invoke(args[0], "getName");
	}

	private static String keyGroupOf(Object[] args) throws Exception {
		return args[0] instanceof String ? (String) args[1] : (String) invoke(args[0], "getGroup");
	}

	/** the name of the job a trigger belongs to: getJobName() in Quartz 1, getJobKey().getName() in Quartz 2 */
	private static String jobNameOfTrigger(Object trigger) throws Exception {
		if (has(trigger, "getJobName")) {
			return (String) invoke(trigger, "getJobName");
		}
		return (String) invoke(invoke(trigger, "getJobKey"), "getName");
	}

	private static Map<?, ?> jobData(Object job) throws Exception {
		return (Map<?, ?>) invoke(job, "getJobDataMap");
	}

	private boolean hasJob(String name, String group) throws Exception {
		for (Method method : real.getClass().getMethods()) {
			if (method.getName().equals("getJobDetail") && method.getParameterTypes().length == 2) {
				return method.invoke(real, name, group) != null;
			}
		}
		Object key = Class.forName("org.quartz.JobKey").getConstructor(String.class, String.class).newInstance(name, group);
		for (Method method : real.getClass().getMethods()) {
			if (method.getName().equals("getJobDetail") && method.getParameterTypes().length == 1) {
				return method.invoke(real, key) != null;
			}
		}
		throw new IllegalStateException("no getJobDetail");
	}

	private void assertJob(Object job, String name, String group, String jobClass, String... dataKeys) throws Exception {
		Assert.assertEquals(nameOf(job), name);
		Assert.assertEquals(groupOf(job), group);
		Assert.assertEquals(((Class<?>) invoke(job, "getJobClass")).getName(), jobClass);
		Assert.assertEquals(invoke(job, "isDurable"), Boolean.FALSE);
		Assert.assertEquals(invoke(job, "requestsRecovery"), Boolean.FALSE);
		Assert.assertEquals(new TreeSet<Object>(jobData(job).keySet()), new TreeSet<Object>(java.util.Arrays.asList((Object[]) dataKeys)));
	}

	private void assertSimpleTrigger(Object trigger, String name, String group) throws Exception {
		Assert.assertTrue(Class.forName("org.quartz.SimpleTrigger").isInstance(trigger));
		Assert.assertFalse(Class.forName("org.quartz.CronTrigger").isInstance(trigger));
		Assert.assertEquals(nameOf(trigger), name);
		Assert.assertEquals(groupOf(trigger), group);
		Assert.assertEquals(jobNameOfTrigger(trigger), name);
		Assert.assertEquals(invoke(trigger, "getRepeatCount"), Integer.valueOf(0));
		Assert.assertEquals(invoke(trigger, "getRepeatInterval"), Long.valueOf(0));
		Assert.assertEquals(invoke(trigger, "getMisfireInstruction"), Integer.valueOf(0));
		Assert.assertNull(invoke(trigger, "getEndTime"));
	}

	private void assertSimpleTriggerStartingBetween(Object trigger, String name, String group, Date before, Date after) throws Exception {
		assertSimpleTrigger(trigger, name, group);
		long start = ((Date) invoke(trigger, "getStartTime")).getTime();
		Assert.assertTrue(start >= before.getTime() - 1 && start <= after.getTime() + 1,
				"start " + start + " not between " + before.getTime() + " and " + after.getTime());
	}

	private void assertCronTrigger(Object trigger, String name, String group, String cronText) throws Exception {
		Assert.assertTrue(Class.forName("org.quartz.CronTrigger").isInstance(trigger));
		Assert.assertEquals(nameOf(trigger), name);
		Assert.assertEquals(groupOf(trigger), group);
		Assert.assertEquals(jobNameOfTrigger(trigger), name);
		Assert.assertEquals(invoke(trigger, "getCronExpression"), cronText);
		Assert.assertEquals(invoke(trigger, "getMisfireInstruction"), Integer.valueOf(0));
	}
}
