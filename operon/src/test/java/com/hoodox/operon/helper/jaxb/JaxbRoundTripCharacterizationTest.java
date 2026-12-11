package com.hoodox.operon.helper.jaxb;

import java.io.BufferedReader;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.net.URL;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Enumeration;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.TreeSet;
import java.util.jar.JarEntry;
import java.util.jar.JarFile;

import jakarta.xml.bind.JAXBContext;
import javax.xml.parsers.DocumentBuilderFactory;

import org.testng.Assert;
import org.testng.annotations.DataProvider;
import org.testng.annotations.Test;
import org.w3c.dom.Attr;
import org.w3c.dom.Element;
import org.w3c.dom.NamedNodeMap;
import org.w3c.dom.Node;

/**
 * Characterization test of the JAXB binding: every net and the registry under
 * <code>META-INF/</code> of the test resources is unmarshalled and marshalled again, and the result
 * is compared with the original as a normalised DOM (ignoring whitespace, comments, attribute order,
 * namespace declarations and <code>xsi:</code> attributes). It also pins the names of the generated
 * classes. It names the JAXB API only for the context, so a later move to the Jakarta package changes
 * only the import.
 */
public class JaxbRoundTripCharacterizationTest {

	private static final String PACKAGE_NETS = "com.hoodox.operon.jaxb.opnml";
	private static final String PACKAGE_REGISTRY = "com.hoodox.operon.jaxb.config";

	/** the files that come back unchanged */
	@DataProvider(name = "unchangedFiles")
	public Object[][] unchangedFiles() {
		return new Object[][] {
				{ "OperonRegistery.xml", PACKAGE_REGISTRY },
				{ "ExampleNetNonWopedFormat.xml", PACKAGE_NETS },
				{ "tailoritXChangeRateNet.woped.xml", PACKAGE_NETS },
				{ "ExampleWoped.pnml", PACKAGE_NETS },
				{ "ExampleWopedMergedWithOperon.pnml", PACKAGE_NETS },
				{ "ExampleWopedMergedWithOperon_changed.pnml", PACKAGE_NETS },
				{ "OR-Split.pnml", PACKAGE_NETS },
				{ "XOR-Join.pnml", PACKAGE_NETS },
				{ "XOR-split-join.pnml", PACKAGE_NETS },
				{ "XOR-join-AND-split.pnml", PACKAGE_NETS },
				{ "AND-join-XOR-split.pnml", PACKAGE_NETS },
				{ "SimpleSubnet.pnml", PACKAGE_NETS } };
	}

	@Test(dataProvider = "unchangedFiles")
	public void roundTripGivesTheSameDocument(String file, String contextPackage) throws Exception {
		byte[] original = read("/META-INF/" + file);
		Assert.assertEquals(normalise(roundTrip(original, contextPackage)), normalise(original), file);
	}

	/**
	 * test2.xml is an older net that the binding only partly knows: what it does not know is dropped on the
	 * way back (for example the net's own toolspecific part and its description). The normalised result
	 * today is kept in jaxb-test2-roundtrip.txt.
	 */
	@Test
	public void roundTripOfTest2KeepsOnlyWhatTheBindingKnows() throws Exception {
		byte[] original = read("/META-INF/test2.xml");
		String after = normalise(roundTrip(original, PACKAGE_NETS));
		Assert.assertFalse(after.equals(normalise(original)));
		Assert.assertEquals(after, new String(read("/jaxb-test2-roundtrip.txt"), "UTF-8"));
	}

	/** test.xml is not a well-formed XML document (a second XML declaration), so the registry cannot read it */
	@Test
	public void testXmlCannotBeUnmarshalled() throws Exception {
		JAXBContext context = JAXBContext.newInstance(PACKAGE_REGISTRY);
		try {
			context.createUnmarshaller().unmarshal(new ByteArrayInputStream(read("/META-INF/test.xml")));
			Assert.fail("expected an exception");
		} catch (jakarta.xml.bind.JAXBException expected) {
			// as today
		}
	}

	/** the classes generated from the two schemas: the same 98 names */
	@Test
	public void generatedClassNamesAreTheSame() throws Exception {
		TreeSet<String> expected = new TreeSet<String>();
		BufferedReader reader = new BufferedReader(new InputStreamReader(
				JaxbRoundTripCharacterizationTest.class.getResourceAsStream("/jaxb-generated-class-names.txt"), "UTF-8"));
		try {
			String line;
			while ((line = reader.readLine()) != null) {
				if (line.trim().length() > 0) {
					expected.add(line.trim());
				}
			}
		} finally {
			reader.close();
		}
		Assert.assertEquals(expected.size(), 98);

		TreeSet<String> actual = new TreeSet<String>();
		actual.addAll(topLevelClassNames(PACKAGE_NETS));
		actual.addAll(topLevelClassNames(PACKAGE_REGISTRY));
		Assert.assertEquals(new ArrayList<String>(actual), new ArrayList<String>(expected));
	}

	//=============================================================

	private static byte[] read(String resource) throws IOException {
		InputStream in = JaxbRoundTripCharacterizationTest.class.getResourceAsStream(resource);
		Assert.assertNotNull(in, resource);
		try {
			ByteArrayOutputStream out = new ByteArrayOutputStream();
			byte[] buffer = new byte[8192];
			int n;
			while ((n = in.read(buffer)) > 0) {
				out.write(buffer, 0, n);
			}
			return out.toByteArray();
		} finally {
			in.close();
		}
	}

	private static byte[] roundTrip(byte[] xml, String contextPackage) throws Exception {
		JAXBContext context = JAXBContext.newInstance(contextPackage);
		Object unmarshalled = context.createUnmarshaller().unmarshal(new ByteArrayInputStream(xml));
		ByteArrayOutputStream out = new ByteArrayOutputStream();
		context.createMarshaller().marshal(unmarshalled, out);
		return out.toByteArray();
	}

	/** the document as text: elements in order, attributes sorted, no whitespace, comments or xsi/xmlns attributes */
	private static String normalise(byte[] xml) throws Exception {
		DocumentBuilderFactory factory = DocumentBuilderFactory.newInstance();
		factory.setNamespaceAware(false);
		Element root = factory.newDocumentBuilder().parse(new ByteArrayInputStream(xml)).getDocumentElement();
		StringBuilder sb = new StringBuilder();
		append(root, sb);
		return sb.toString();
	}

	private static void append(Node node, StringBuilder sb) {
		if (node.getNodeType() == Node.ELEMENT_NODE) {
			sb.append('<').append(node.getNodeName());
			Map<String, String> attributes = new TreeMap<String, String>();
			NamedNodeMap map = node.getAttributes();
			for (int i = 0; i < map.getLength(); i++) {
				Attr attribute = (Attr) map.item(i);
				if (!attribute.getName().startsWith("xmlns") && !attribute.getName().startsWith("xsi:")) {
					attributes.put(attribute.getName(), attribute.getValue());
				}
			}
			for (Map.Entry<String, String> entry : attributes.entrySet()) {
				sb.append(' ').append(entry.getKey()).append("=\"").append(entry.getValue()).append('"');
			}
			sb.append('>');
			for (Node child = node.getFirstChild(); child != null; child = child.getNextSibling()) {
				append(child, sb);
			}
			sb.append("</").append(node.getNodeName()).append(">\n");
		} else if (node.getNodeType() == Node.TEXT_NODE || node.getNodeType() == Node.CDATA_SECTION_NODE) {
			String text = node.getNodeValue().trim();
			if (text.length() > 0) {
				sb.append(text);
			}
		}
	}

	/** the names of the classes of a package that are not nested, found in the folder or jar the package is loaded from */
	private static List<String> topLevelClassNames(String packageName) throws Exception {
		String path = packageName.replace('.', '/');
		Class<?> anyClass = Class.forName(packageName + ".ObjectFactory");
		URL location = anyClass.getProtectionDomain().getCodeSource().getLocation();
		File file = new File(location.toURI());
		List<String> names = new ArrayList<String>();
		if (file.isDirectory()) {
			File[] files = new File(file, path).listFiles();
			Assert.assertNotNull(files);
			for (File f : files) {
				addIfTopLevelClass(names, path + "/" + f.getName());
			}
		} else {
			JarFile jar = new JarFile(file);
			try {
				Enumeration<JarEntry> entries = jar.entries();
				while (entries.hasMoreElements()) {
					String name = entries.nextElement().getName();
					if (name.startsWith(path + "/") && name.indexOf('/', path.length() + 1) < 0) {
						addIfTopLevelClass(names, name);
					}
				}
			} finally {
				jar.close();
			}
		}
		Collections.sort(names);
		return names;
	}

	private static void addIfTopLevelClass(List<String> names, String entry) {
		if (entry.endsWith(".class") && entry.indexOf('$') < 0) {
			names.add(entry.substring(0, entry.length() - ".class".length()).replace('/', '.'));
		}
	}
}
