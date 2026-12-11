package com.hoodox.operon.helper.bsf;

import java.io.File;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;
import java.net.URL;
import java.net.URLClassLoader;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import org.testng.Assert;
import org.testng.annotations.Test;

/**
 * Characterization test: pins what {@link BsfExpressionEvaluator} does today, whatever the
 * expression library underneath is. It calls only <code>new BsfExpressionEvaluator(attrs).eval(expr)</code>,
 * so it names no BSF or BeanShell type. Every result below is what the code gives today; none is
 * a statement about what it should give.
 * <p>
 * The evaluator runs in a class loader of its own that sees the application's jars in their
 * classpath order but not the test runner's: the test runner of the first build (TestNG 5.8 under
 * surefire 2.4.3) brings a BeanShell of its own that would otherwise be loaded in front of the
 * one the application ships, and would give other answers for d1 and d2 below.
 * <p>
 * The methods d1 to d6 pin differences that come with the BeanShell library itself; the comment
 * on each says what it gives today.
 */
public class BsfExpressionEvaluatorCharacterizationTest {

	private static final String EVALUATOR = "com.hoodox.operon.helper.bsf.BsfExpressionEvaluator";
	private static final String EVALUATION_EXCEPTION = "com.hoodox.operon.exceptions.EvaluationException";
	private static final String EVALUATION_ERROR_CODE = "bsf_evaulation_error";

	/** the names of the guard expressions used by the nets in this repository */
	private static final String[] GUARD_NAMES = { "success", "failure", "failed", "cancelled", "updated",
			"complete", "incomplete", "in_stock", "out_of_stock" };

	/** the outcome of one evaluation: a value, or the exception that came out of it */
	private static final class Outcome {
		Integer value;
		Throwable failure;
	}

	private static ClassLoader appLoader;

	/**
	 * A class loader over the jars and folders of the test classpath, in their order, without the
	 * test runner's own jars (TestNG, surefire), and without the test runner's loader as parent.
	 */
	private static synchronized ClassLoader appLoader() throws Exception {
		if (appLoader == null) {
			List<URL> urls = new ArrayList<URL>();
			for (String entry : System.getProperty("java.class.path").split(File.pathSeparator)) {
				String name = new File(entry).getName();
				if (name.startsWith("testng") || name.startsWith("surefire")) {
					continue;
				}
				urls.add(new File(entry).toURI().toURL());
			}
			appLoader = new URLClassLoader(urls.toArray(new URL[urls.size()]), ClassLoader.getPlatformClassLoader());
		}
		return appLoader;
	}

	/** builds an attribute map from name, value, name, value ... */
	private static Map<String, Object> attrs(Object... nameValuePairs) {
		Map<String, Object> map = new HashMap<String, Object>();
		for (int i = 0; i < nameValuePairs.length; i += 2) {
			map.put((String) nameValuePairs[i], nameValuePairs[i + 1]);
		}
		return map;
	}

	/** runs new BsfExpressionEvaluator(attributes).eval(expression) in the application's class loader */
	private static Outcome run(String expression, Map<String, Object> attributes) throws Exception {
		ClassLoader loader = appLoader();
		ClassLoader before = Thread.currentThread().getContextClassLoader();
		Thread.currentThread().setContextClassLoader(loader);
		Outcome outcome = new Outcome();
		try {
			Class<?> evaluator = loader.loadClass(EVALUATOR);
			Object instance = evaluator.getConstructor(Map.class).newInstance(attributes);
			Method eval = evaluator.getMethod("eval", String.class);
			outcome.value = (Integer) eval.invoke(instance, expression);
		} catch (InvocationTargetException e) {
			outcome.failure = e.getCause();
		} finally {
			Thread.currentThread().setContextClassLoader(before);
		}
		return outcome;
	}

	private static int eval(String expression, Object... nameValuePairs) throws Exception {
		Outcome outcome = run(expression, attrs(nameValuePairs));
		if (outcome.failure != null) {
			throw new AssertionError("'" + expression + "' failed: " + outcome.failure);
		}
		return outcome.value.intValue();
	}

	/**
	 * asserts that the expression fails with an EvaluationException that has the evaluation error code
	 * 
	 * @return the exception's message
	 */
	private static String evalFails(String expression, Object... nameValuePairs) throws Exception {
		Outcome outcome = run(expression, attrs(nameValuePairs));
		Assert.assertNull(outcome.value, "expected an EvaluationException for '" + expression + "' but got " + outcome.value);
		Throwable failure = outcome.failure;
		Assert.assertEquals(failure.getClass().getName(), EVALUATION_EXCEPTION);
		Assert.assertEquals(failure.getClass().getMethod("getErrorCode").invoke(failure), EVALUATION_ERROR_CODE);
		return failure.getMessage();
	}

	//=========================================================
	// The guard names of the repository's nets
	//=========================================================

	@Test
	public void guardNameTrueGivesOne() throws Exception {
		for (String name : GUARD_NAMES) {
			Assert.assertEquals(eval(name, name, Boolean.TRUE), 1, name);
		}
	}

	@Test
	public void guardNameFalseGivesZero() throws Exception {
		for (String name : GUARD_NAMES) {
			Assert.assertEquals(eval(name, name, Boolean.FALSE), 0, name);
		}
	}

	@Test
	public void guardNameNotSetGivesZero() throws Exception {
		for (String name : GUARD_NAMES) {
			Assert.assertEquals(eval(name, "otherName", Boolean.TRUE), 0, name);
		}
	}

	@Test
	public void emptyAttributesGiveZero() throws Exception {
		for (String name : GUARD_NAMES) {
			Assert.assertEquals(eval(name), 0, name);
		}
	}

	@Test
	public void nullAttributeMapGivesZero() throws Exception {
		Assert.assertEquals(run("success", null).value.intValue(), 0);
	}

	/** the two attributes CheckCreditCardAction sets, both ways round */
	@Test
	public void checkCreditCardActionAttributes() throws Exception {
		Assert.assertEquals(eval("success", "success", Boolean.TRUE, "failure", Boolean.FALSE), 1);
		Assert.assertEquals(eval("failure", "success", Boolean.TRUE, "failure", Boolean.FALSE), 0);
		Assert.assertEquals(eval("success", "success", Boolean.FALSE, "failure", Boolean.TRUE), 0);
		Assert.assertEquals(eval("failure", "success", Boolean.FALSE, "failure", Boolean.TRUE), 1);
	}

	//=========================================================
	// Other expressions and the mapping of the result to an int
	//=========================================================

	@Test
	public void integerAttributeArithmeticAndComparison() throws Exception {
		Assert.assertEquals(eval("amount > 100", "amount", Integer.valueOf(150)), 1);
		Assert.assertEquals(eval("amount <= 100", "amount", Integer.valueOf(150)), 0);
		Assert.assertEquals(eval("amount * 2 - 1", "amount", Integer.valueOf(150)), 299);
	}

	@Test
	public void longResultIsCutWithIntValue() throws Exception {
		Assert.assertEquals(eval("big", "big", Long.valueOf(5000000000L)), 705032704);
	}

	@Test
	public void doubleResultIsCutWithIntValue() throws Exception {
		Assert.assertEquals(eval("ratio", "ratio", Double.valueOf(2.7)), 2);
	}

	@Test
	public void booleanOperators() throws Exception {
		Assert.assertEquals(eval("flag && amount > 100", "flag", Boolean.TRUE, "amount", Integer.valueOf(150)), 1);
		Assert.assertEquals(eval("!flag", "flag", Boolean.TRUE), 0);
		Assert.assertEquals(eval("flag ? 1 : 0", "flag", Boolean.TRUE), 1);
	}

	@Test
	public void nullAndEmptyExpressionsGiveZero() throws Exception {
		Assert.assertEquals(eval("null"), 0);
		Assert.assertEquals(eval(""), 0);
	}

	@Test
	public void statementsThenExpression() throws Exception {
		Assert.assertEquals(eval("x = amount + 1; x > 150", "amount", Integer.valueOf(150)), 1);
	}

	@Test
	public void methodCallOnString() throws Exception {
		Assert.assertEquals(eval("status.equals(\"APPROVED\")", "status", "APPROVED"), 1);
	}

	@Test
	public void mapGetOnHashMap() throws Exception {
		Map<String, Object> order = new HashMap<String, Object>();
		order.put("total", Integer.valueOf(50));
		Assert.assertEquals(eval("order.get(\"total\") > 40", "order", order), 1);
	}

	//=========================================================
	// Failures
	//=========================================================

	@Test
	public void stringResultIsAnEvaluationException() throws Exception {
		evalFails("status", "status", "APPROVED");
	}

	@Test
	public void syntaxErrorsAreEvaluationExceptions() throws Exception {
		evalFails("amount >", "amount", Integer.valueOf(150));
		evalFails("amount > 100 and flag", "amount", Integer.valueOf(150), "flag", Boolean.TRUE);
	}

	@Test
	public void unsetNameInArithmeticIsAnEvaluationException() throws Exception {
		evalFails("nosuchvar > 1");
	}

	@Test
	public void divisionByZeroIsAnEvaluationException() throws Exception {
		evalFails("amount / 0", "amount", Integer.valueOf(150));
	}

	@Test
	public void unknownMethodIsAnEvaluationException() throws Exception {
		evalFails("status.lenght()", "status", "APPROVED");
	}

	/** what an XOR-split arc without a guardExpression element hands the evaluator */
	@Test
	public void missingExpressionIsAnEvaluationException() throws Exception {
		Assert.assertEquals(evalFails(null, "success", Boolean.TRUE),
				"Error in the expression null : BeanShell expression must be a string");
	}

	/**
	 * A null attribute value is refused by Operon's own code (it asks the value for its class), not by the
	 * expression library: the evaluator cannot be built.
	 */
	@Test
	public void nullAttributeStillThrows() throws Exception {
		Map<String, Object> map = new HashMap<String, Object>();
		map.put("flag", null);
		Outcome outcome = run("flag", map);
		Assert.assertNull(outcome.value);
		Assert.assertEquals(outcome.failure.getClass(), NullPointerException.class);
	}

	//=========================================================
	// The differences that come with the BeanShell library
	//=========================================================

	/**
	 * D1: == between strings still compares objects, not text, but BeanShell 2.1.1 shares one String object per literal text,
	 * as Java does. So == between an attribute that holds a Java string literal (here "APPROVED", the same object as the
	 * literal in the expression) and the literal flips; the same for s == String.valueOf("x") and "x" == "x", and != is the
	 * mirror (see d4). A string made at run time, such as new String("APPROVED") or text read from a database, is a
	 * different object and gives 0 on both versions. Accepted difference of BeanShell 2.1.1: today (bsh 2.0b1 via BSF
	 * 2.3.0) 0, now 1.
	 */
	@Test
	public void d1StringEqualsOperator() throws Exception {
		Assert.assertEquals(eval("status == \"APPROVED\"", "status", "APPROVED"), 1);
	}

	/**
	 * D2: a method of a JDK class that is not public. Accepted difference of BeanShell 2.1.1: today (bsh 2.0b1
	 * via BSF 2.3.0) an EvaluationException, now the call works and gives 7.
	 */
	@Test
	public void d2NonPublicJdkClassMethod() throws Exception {
		Map<String, Object> m = new HashMap<String, Object>();
		m.put("k", Integer.valueOf(7));
		Assert.assertEquals(eval("Collections.unmodifiableMap(m).get(\"k\")", "m", m), 7);
	}

	/**
	 * D3: the text of the error. Accepted difference of BeanShell 2.1.1: today (bsh 2.0b1 via BSF 2.3.0) the message
	 * is the prefix followed by "BeanShell script error: Parse error ...". Now the prefix is kept and BeanShell 2.1.1's
	 * own text follows, which has 'inline evaluation of' and 'Encountered "and"'.
	 */
	@Test
	public void d3ErrorMessageText() throws Exception {
		String message = evalFails("amount > 100 and flag", "amount", Integer.valueOf(150), "flag", Boolean.TRUE);
		Assert.assertTrue(message.startsWith("Error in the expression amount > 100 and flag : "), message);
		Assert.assertTrue(message.contains("inline evaluation of"), message);
		Assert.assertTrue(message.contains("Encountered \"and\""), message);
	}

	/**
	 * D4: the operators &amp;, | and ^ between boolean values, and != between equal strings. Accepted difference of
	 * BeanShell 2.1.1. Today (bsh 2.0b1 via BSF 2.3.0): <code>flag &amp; true</code>, <code>(amount &gt; 1) | off</code>
	 * and <code>true ^ true</code> each give an EvaluationException, and <code>s != "x"</code> with s = "x" gives 1 (the
	 * mirror of d1). Now: 1, 1, 0 and 0.
	 */
	@Test
	public void d4BooleanBitOperatorsAndNotEqualsOnStrings() throws Exception {
		Assert.assertEquals(eval("flag & true", "flag", Boolean.TRUE), 1);
		Assert.assertEquals(eval("(amount > 1) | off", "amount", Integer.valueOf(150), "off", Boolean.FALSE), 1);
		Assert.assertEquals(eval("true ^ true"), 0);
		Assert.assertEquals(eval("s != \"x\"", "s", "x"), 0);
	}

	/**
	 * D5: == against a Boolean read from a field or method (Boolean.TRUE, Boolean.FALSE, Boolean.valueOf(..), a map's
	 * get, a getter) when both sides hold the same value but are separate objects, for example an attribute made with
	 * new Boolean(..) or read back by Java deserialization. Accepted difference of BeanShell 2.1.1: today (bsh 2.0b1 via
	 * BSF 2.3.0) 0, now 1. == between two attributes is unchanged. With the shared Boolean.TRUE (the last assertion) it
	 * is 1 on both.
	 */
	@Test
	@SuppressWarnings({ "deprecation", "removal" }) // new Boolean(..) is the point: an object other than the shared one
	public void d5SeparateBooleanObjectEqualsOperator() throws Exception {
		Assert.assertEquals(eval("a == Boolean.TRUE", "a", new Boolean(true)), 1);
		Assert.assertEquals(eval("a == Boolean.FALSE", "a", new Boolean(false)), 1);
		Assert.assertEquals(eval("a == Boolean.valueOf(true)", "a", new Boolean(true)), 1);
		// control: the shared object, the same today and now
		Assert.assertEquals(eval("a == Boolean.TRUE", "a", Boolean.TRUE), 1);
	}

	/**
	 * D6: a whole number too big for int, written without L (which Java does not allow). Difference of BeanShell 2.1.1:
	 * today (bsh 2.0b1 via BSF 2.3.0) an EvaluationException, now the number silently wraps around.
	 */
	@Test
	public void d6WholeNumberTooBigForIntWraps() throws Exception {
		Assert.assertEquals(eval("99999999999"), 1215752191);
		Assert.assertEquals(eval("3000000000 > 0"), 0);
	}
}
