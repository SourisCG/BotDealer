/*
 * BotDealer - Copyright (C) 2026 Sebastián García - GPL-3.0 (see LICENSE).
 */
package souris.botdealer.ui;

import java.io.IOException;
import java.io.InputStreamReader;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Properties;
import java.util.Set;
import java.util.TreeSet;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Stream;

import javax.xml.parsers.DocumentBuilderFactory;

import javafx.css.CssParser;
import javafx.css.Stylesheet;
import javafx.event.Event;
import javafx.fxml.FXML;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.config.ConfigurableBeanFactory;
import org.springframework.context.annotation.Scope;
import org.springframework.stereotype.Component;
import org.w3c.dom.Document;
import org.w3c.dom.Element;
import org.w3c.dom.NamedNodeMap;
import org.w3c.dom.Node;
import org.w3c.dom.NodeList;
import org.w3c.dom.ProcessingInstruction;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Checks that every FXML file can actually be wired to its controller.
 *
 * <p>FXMLLoader resolves {@code fx:id} and {@code onAction="#method"} at load time, so a
 * typo or a renamed method only shows up when the screen is opened — the compiler cannot
 * see it. This test reflects over the compiled controllers and verifies both, which is
 * exactly the failure it was written after hitting twice.</p>
 */
class FxmlControllerWiringTest {

	private static final String FXML_NAMESPACE = "http://javafx.com/fxml";
	private static final Pattern CONTROLLER = Pattern.compile("fx:controller=\"([^\"]+)\"");
	private static final Pattern ID = Pattern.compile("fx:id=\"([A-Za-z0-9_]+)\"");
	private static final Pattern ACTION = Pattern.compile("onAction=\"#([A-Za-z0-9_]+)\"");
	private static final Pattern CHANGE_LISTENER = Pattern.compile("on[A-Za-z]+Change=\"#([A-Za-z0-9_]+)\"");
	private static final Pattern CSS_CLASS_SELECTOR = Pattern.compile("\\.([a-zA-Z_][a-zA-Z0-9_-]*)");

	@Test
	void everyFxmlIdAndHandlerExistsInItsController() throws Exception {
		TreeSet<String> problems = new TreeSet<>();
		for (Path fxml : fxmlFiles()) {
			String content = Files.readString(fxml);
			Matcher controllerMatcher = CONTROLLER.matcher(content);
			if (!controllerMatcher.find()) {
				problems.add(fxml.getFileName() + ": no fx:controller");
				continue;
			}
			Class<?> controller = Class.forName(controllerMatcher.group(1));
			List<String> fields = declaredFields(controller);
			List<String> methods = declaredMethods(controller);

			check(content, ID, fields, methods, fxml, "fx:id", problems, false);
			check(content, ACTION, fields, methods, fxml, "onAction", problems, true);
			check(content, CHANGE_LISTENER, fields, methods, fxml, "change listener", problems, true);
		}
		assertTrue(problems.isEmpty(), "FXML wiring problems: " + problems);
	}

	@Test
	void theScannerSeesEveryFxmlFile() throws IOException {
		assertFalse(fxmlFiles().isEmpty(), "no FXML files found; the scanner is broken");
	}

	@Test
	void everyFxmlIsWellFormedAndWiredMembersAreAccessibleAndTypeCompatible() throws Exception {
		TreeSet<String> problems = new TreeSet<>();
		for (Path fxml : fxmlFiles()) {
			Document doc = parseXml(fxml);
			Element root = doc.getDocumentElement();
			String controllerName = fxmlAttribute(root, "controller");
			if (controllerName.isBlank()) {
				problems.add(fxml.getFileName() + ": missing fx:controller");
				continue;
			}

			Class<?> controller = Class.forName(controllerName, false, getClass().getClassLoader());
			Map<String, String> imports = collectImports(doc);
			Map<String, Field> fieldsByName = new HashMap<>();
			for (Field field : controller.getDeclaredFields()) {
				fieldsByName.put(field.getName(), field);
			}
			Map<String, List<Method>> methodsByName = new HashMap<>();
			for (Method method : controller.getDeclaredMethods()) {
				methodsByName.computeIfAbsent(method.getName(), ignored -> new ArrayList<>()).add(method);
			}

			walkElements(root, element -> {
				String fxId = fxmlAttribute(element, "id");
				if (!fxId.isBlank()) {
					Field field = fieldsByName.get(fxId);
					if (field == null) {
						problems.add(fxml.getFileName() + ": fx:id '" + fxId + "' missing on " + controllerName);
					} else {
						if (!Modifier.isPublic(field.getModifiers()) && !field.isAnnotationPresent(FXML.class)) {
							problems.add(fxml.getFileName() + ": field '" + fxId + "' is non-public without @FXML");
						}
						String fqcn = imports.get(element.getTagName());
						if (fqcn == null) {
							problems.add(fxml.getFileName() + ": no import for tag <" + element.getTagName() + ">");
						} else {
							try {
								Class<?> tagType = Class.forName(fqcn, false, getClass().getClassLoader());
								if (!field.getType().isAssignableFrom(tagType)) {
									problems.add(fxml.getFileName() + ": fx:id '" + fxId + "' has tag type "
										+ tagType.getName() + " incompatible with field type "
										+ field.getType().getName());
								}
							} catch (ClassNotFoundException e) {
								problems.add(fxml.getFileName() + ": unresolvable import " + fqcn);
							}
						}
					}
				}

				NamedNodeMap attributes = element.getAttributes();
				for (int i = 0; i < attributes.getLength(); i++) {
					Node attr = attributes.item(i);
					String attrName = attr.getNodeName();
					if ("onAction".equals(attrName) || attrName.matches("on[A-Za-z]+Change")) {
						String rawValue = attr.getNodeValue();
						if (!rawValue.startsWith("#")) {
							problems.add(fxml.getFileName() + ": handler " + attrName + "='" + rawValue
								+ "' must start with '#'");
							continue;
						}
						String methodName = rawValue.substring(1);
						List<Method> candidates = methodsByName.getOrDefault(methodName, List.of());
						if (candidates.isEmpty()) {
							problems.add(fxml.getFileName() + ": handler '" + methodName + "' missing");
						} else {
							boolean valid = candidates.stream().anyMatch(method -> {
								boolean accessible = Modifier.isPublic(method.getModifiers())
									|| method.isAnnotationPresent(FXML.class);
								if (!accessible) {
									return false;
								}
								Class<?>[] params = method.getParameterTypes();
								return params.length == 0
									|| (params.length == 1 && Event.class.isAssignableFrom(params[0]));
							});
							if (!valid) {
								problems.add(fxml.getFileName() + ": handler '" + methodName
									+ "' lacks @FXML/public or valid Event parameter signature");
							}
						}
					}
				}
			});
		}
		assertTrue(problems.isEmpty(), "FXML accessibility/type problems: " + problems);
	}

	@Test
	void everyAnnotatedFxmlMemberInControllerIsUsedInItsFxml() throws Exception {
		TreeSet<String> orphans = new TreeSet<>();
		for (Path fxml : fxmlFiles()) {
			Document doc = parseXml(fxml);
			Element root = doc.getDocumentElement();
			String controllerName = fxmlAttribute(root, "controller");
			Class<?> controller = Class.forName(controllerName, false, getClass().getClassLoader());

			Set<String> fxmlIds = new HashSet<>();
			Set<String> fxmlHandlers = new HashSet<>();
			walkElements(root, element -> {
				String fxId = fxmlAttribute(element, "id");
				if (!fxId.isBlank()) {
					fxmlIds.add(fxId);
				}
				NamedNodeMap attributes = element.getAttributes();
				for (int i = 0; i < attributes.getLength(); i++) {
					Node attr = attributes.item(i);
					String attrName = attr.getNodeName();
					if (("onAction".equals(attrName) || attrName.matches("on[A-Za-z]+Change"))
							&& attr.getNodeValue().startsWith("#")) {
						fxmlHandlers.add(attr.getNodeValue().substring(1));
					}
				}
			});

			for (Field field : controller.getDeclaredFields()) {
				if (field.isAnnotationPresent(FXML.class) && !fxmlIds.contains(field.getName())) {
					orphans.add(controller.getSimpleName() + "." + field.getName()
						+ " is @FXML but absent from " + fxml.getFileName());
				}
			}
			for (Method method : controller.getDeclaredMethods()) {
				if (method.isAnnotationPresent(FXML.class) && !fxmlHandlers.contains(method.getName())) {
					orphans.add(controller.getSimpleName() + "#" + method.getName()
						+ " is @FXML but absent from " + fxml.getFileName());
				}
			}
		}
		assertTrue(orphans.isEmpty(), "Orphan @FXML declarations: " + orphans);
	}

	@Test
	void everyFxmlControllerIsPrototypeScopedSpringComponent() throws Exception {
		TreeSet<String> problems = new TreeSet<>();
		for (Path fxml : fxmlFiles()) {
			Document doc = parseXml(fxml);
			String controllerName = fxmlAttribute(doc.getDocumentElement(), "controller");
			Class<?> controller = Class.forName(controllerName, false, getClass().getClassLoader());
			if (!controller.isAnnotationPresent(Component.class)) {
				problems.add(controller.getName() + " is missing @Component");
			}
			Scope scope = controller.getAnnotation(Scope.class);
			if (scope == null || !ConfigurableBeanFactory.SCOPE_PROTOTYPE.equals(scope.value())) {
				problems.add(controller.getName() + " must be prototype-scoped");
			}
		}
		assertTrue(problems.isEmpty(), "Spring controller scope problems: " + problems);
	}

	@Test
	void everyViewAndSectionResolvesToAnExistingFxmlAndAllFxmlsAreAccountedFor() throws Exception {
		Set<String> mappedPaths = new HashSet<>();
		for (View view : View.values()) {
			assertNotNull(FxmlControllerWiringTest.class.getResource(view.fxmlPath()),
				"Missing FXML for View." + view.name() + ": " + view.fxmlPath());
			mappedPaths.add(view.fxmlPath());
		}

		Properties en = loadBundle("/i18n/messages.properties");
		Properties es = loadBundle("/i18n/messages_es.properties");
		for (Section section : Section.values()) {
			assertNotNull(FxmlControllerWiringTest.class.getResource(section.fxmlPath()),
				"Missing FXML for Section." + section.name() + ": " + section.fxmlPath());
			assertTrue(en.containsKey(section.labelKey()), "Missing EN key: " + section.labelKey());
			assertTrue(es.containsKey(section.labelKey()), "Missing ES key: " + section.labelKey());
			mappedPaths.add(section.fxmlPath());
		}
		mappedPaths.add("/fxml/dialogs/event-editor.fxml");

		Path fxmlRoot = Path.of("src/main/resources");
		Set<String> diskPaths = new TreeSet<>();
		for (Path fxml : fxmlFiles()) {
			String resourcePath = "/" + fxmlRoot.relativize(fxml).toString().replace('\\', '/');
			diskPaths.add(resourcePath);
		}
		assertEquals(mappedPaths, diskPaths, "All FXML files on disk must match View/Section/dialog mappings");
	}

	@Test
	void allCssStylesheetsParseCleanlyAndCoverEveryStyleClassInFxml() throws Exception {
		List<Path> cssFiles;
		try (Stream<Path> files = Files.walk(Path.of("src/main/resources/css"))) {
			cssFiles = files.filter(path -> path.toString().endsWith(".fx.css")).sorted().toList();
		}
		assertEquals(4, cssFiles.size(), "Expected the 4 .fx.css design-system stylesheets");

		Set<String> definedClasses = new HashSet<>();
		CssParser.errorsProperty().clear();
		CssParser parser = new CssParser();
		Path resourcesRoot = Path.of("src/main/resources");
		for (Path css : cssFiles) {
			String resourcePath = "/" + resourcesRoot.relativize(css).toString().replace('\\', '/');
			URL url = UiStyles.class.getResource(resourcePath);
			assertNotNull(url, "Stylesheet missing from classpath: " + resourcePath);

			Stylesheet parsed = parser.parse(url);
			assertNotNull(parsed);
			assertFalse(parsed.getRules().isEmpty(), "Stylesheet has no CSS rules: " + resourcePath);

			Matcher selectorMatcher = CSS_CLASS_SELECTOR.matcher(Files.readString(css));
			while (selectorMatcher.find()) {
				definedClasses.add(selectorMatcher.group(1));
			}
		}
		assertTrue(CssParser.errorsProperty().isEmpty(),
			"CSS parse errors: " + CssParser.errorsProperty().stream()
				.map(error -> error.getMessage()).toList());

		TreeSet<String> missingClasses = new TreeSet<>();
		for (Path fxml : fxmlFiles()) {
			Document doc = parseXml(fxml);
			walkElements(doc.getDocumentElement(), element -> {
				String styleClass = element.getAttribute("styleClass");
				if (!styleClass.isBlank()) {
					for (String token : styleClass.trim().split("\\s+")) {
						if (!definedClasses.contains(token)) {
							missingClasses.add(fxml.getFileName() + ": ." + token);
						}
					}
				}
			});
		}
		assertTrue(missingClasses.isEmpty(), "FXML references undefined CSS classes: " + missingClasses);
	}

	private static Document parseXml(Path fxml) throws Exception {
		DocumentBuilderFactory factory = DocumentBuilderFactory.newInstance();
		factory.setNamespaceAware(true);
		return factory.newDocumentBuilder().parse(fxml.toFile());
	}

	private static Map<String, String> collectImports(Document doc) {
		Map<String, String> imports = new HashMap<>();
		NodeList children = doc.getChildNodes();
		for (int i = 0; i < children.getLength(); i++) {
			Node node = children.item(i);
			if (node.getNodeType() == Node.PROCESSING_INSTRUCTION_NODE) {
				ProcessingInstruction pi = (ProcessingInstruction) node;
				if ("import".equals(pi.getTarget())) {
					String fqcn = pi.getData().trim();
					int lastDot = fqcn.lastIndexOf('.');
					if (lastDot >= 0 && lastDot < fqcn.length() - 1) {
						imports.put(fqcn.substring(lastDot + 1), fqcn);
					}
				}
			}
		}
		return imports;
	}

	private static String fxmlAttribute(Element element, String localName) {
		String nsValue = element.getAttributeNS(FXML_NAMESPACE, localName);
		if (nsValue != null && !nsValue.isBlank()) {
			return nsValue;
		}
		return element.getAttribute("fx:" + localName);
	}

	private static void walkElements(Element element, java.util.function.Consumer<Element> visitor) {
		visitor.accept(element);
		NodeList children = element.getChildNodes();
		for (int i = 0; i < children.getLength(); i++) {
			Node child = children.item(i);
			if (child instanceof Element childElement) {
				walkElements(childElement, visitor);
			}
		}
	}

	private static Properties loadBundle(String resource) throws IOException {
		Properties properties = new Properties();
		try (var stream = FxmlControllerWiringTest.class.getResourceAsStream(resource)) {
			assertNotNull(stream, "Missing bundle: " + resource);
			properties.load(new InputStreamReader(stream, StandardCharsets.UTF_8));
		}
		return properties;
	}

	private static void check(String content, Pattern pattern, List<String> fields, List<String> methods,
			Path fxml, String kind, TreeSet<String> problems, boolean mustBeMethod) {
		Matcher matcher = pattern.matcher(content);
		while (matcher.find()) {
			String name = matcher.group(1);
			boolean present = mustBeMethod ? methods.contains(name) : fields.contains(name);
			if (!present) {
				problems.add(fxml.getFileName() + ": " + kind + " '" + name + "' not found in its controller");
			}
		}
	}

	private static List<Path> fxmlFiles() throws IOException {
		try (Stream<Path> files = Files.walk(Path.of("src/main/resources/fxml"))) {
			return files.filter(path -> path.toString().endsWith(".fxml")).toList();
		}
	}

	private static List<String> declaredFields(Class<?> type) {
		List<String> names = new ArrayList<>();
		for (Field field : type.getDeclaredFields()) {
			names.add(field.getName());
		}
		return names;
	}

	private static List<String> declaredMethods(Class<?> type) {
		List<String> names = new ArrayList<>();
		for (Method method : type.getDeclaredMethods()) {
			names.add(method.getName());
		}
		return names;
	}
}
