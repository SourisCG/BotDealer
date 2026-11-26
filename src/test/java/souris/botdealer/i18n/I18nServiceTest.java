/*
 * BotDealer - Copyright (C) 2026 Sebastián García - GPL-3.0 (see LICENSE).
 */
package souris.botdealer.i18n;

import java.util.Locale;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;

class I18nServiceTest {

	private Locale previousDefault;

	@BeforeEach
	void saveDefaultLocale() {
		previousDefault = Locale.getDefault();
	}

	@AfterEach
	void restoreDefaultLocale() {
		Locale.setDefault(previousDefault);
	}

	@Test
	void detectsSpanishForAnySpanishRegionAndEnglishOtherwise() {
		Locale.setDefault(Locale.of("es"));
		assertEquals(I18nService.SPANISH, I18nService.detectDefault());

		Locale.setDefault(Locale.of("es", "MX"));
		assertEquals(I18nService.SPANISH, I18nService.detectDefault());

		Locale.setDefault(Locale.US);
		assertEquals(I18nService.ENGLISH, I18nService.detectDefault());

		Locale.setDefault(Locale.FRENCH);
		assertEquals(I18nService.ENGLISH, I18nService.detectDefault());
	}

	@Test
	void interpolatesMessageFormatArgumentsAndPreservesPatternWhenNoArgsGiven() {
		Locale.setDefault(Locale.ENGLISH);
		I18nService service = new I18nService();

		assertEquals("BotDealer", service.get("app.title"));
		assertEquals("Version 0.1.0", service.get("app.version", "0.1.0"));
		assertEquals("Step 2 of 5", service.get("wizard.stepIndicator", 2, 5));
		assertEquals("Step {0} of {1}", service.get("wizard.stepIndicator"));
		assertEquals("BotDealer", service.get("app.title", (Object[]) null));
		assertNotNull(service.getBundle());
		assertEquals(I18nService.ENGLISH, service.localeProperty().get());
	}

	@Test
	void returnsDelimitedKeyMarkerForMissingKeysWithoutThrowing() {
		Locale.setDefault(Locale.ENGLISH);
		I18nService service = new I18nService();

		assertEquals("!nonexistent.key!", service.get("nonexistent.key"));
		assertEquals("!nonexistent.key!", service.get(I18nService.SPANISH, "nonexistent.key", "x"));
	}

	@Test
	void resolvesExplicitTargetLocaleWhenDefaultLocaleIsEnglish() {
		Locale.setDefault(Locale.ENGLISH);
		I18nService service = new I18nService();

		assertEquals("Back", service.get(I18nService.ENGLISH, "wizard.back"));
		assertEquals("Atrás", service.get(I18nService.SPANISH, "wizard.back"));
		assertEquals("Atrás", service.get(Locale.of("es", "AR"), "wizard.back"));
		assertEquals("Versión 2.0", service.get(I18nService.SPANISH, "app.version", "2.0"));
		assertEquals("Back", service.get(Locale.FRENCH, "wizard.back"));
		assertEquals("BotDealer", service.get((Locale) null, "app.title"));
	}

	@Test
	void explicitEnglishAndUnsupportedLocaleDoNotLeakSpanishDefaultBundle() {
		Locale.setDefault(Locale.of("es", "MX"));
		I18nService service = new I18nService();

		assertEquals(I18nService.SPANISH, service.getLocale());
		assertEquals("Atrás", service.get("wizard.back"));
		assertEquals("Back", service.get(I18nService.ENGLISH, "wizard.back"),
			"Requesting Locale.ENGLISH must return English even when the JVM default locale is Spanish");
		assertEquals("Back", service.get(Locale.FRENCH, "wizard.back"),
			"Unsupported locale should fall back to the English root bundle, not the Spanish JVM default");
	}
}
