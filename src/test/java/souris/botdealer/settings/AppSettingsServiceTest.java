/*
 * BotDealer - Copyright (C) 2026 Sebastián García - GPL-3.0 (see LICENSE).
 */
package souris.botdealer.settings;

import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.Callable;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import souris.botdealer.repository.AppSettingRepository;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

@SpringBootTest
class AppSettingsServiceTest {

	@Autowired
	private AppSettingsService settings;

	@Autowired
	private AppSettingRepository repository;

	@BeforeEach
	void cleanSlate() {
		repository.deleteAllInBatch();
	}

	@Test
	void fallsBackToDefaultsWhenNothingIsStored() {
		assertEquals("chorizo", settings.get(AppSettingKey.CURRENCY_SINGULAR));
		assertEquals("chorizos", settings.get(AppSettingKey.CURRENCY_PLURAL));
		assertEquals(100, settings.getInt(AppSettingKey.STARTING_BALANCE));
		assertEquals(24, settings.getInt(AppSettingKey.DAILY_COOLDOWN_HOURS));
		assertEquals("AUTO", settings.get(AppSettingKey.MUSIC_ENGINE));
		assertEquals(0, settings.getDecimal(AppSettingKey.RAKE_PERCENT).compareTo(BigDecimal.ZERO));
		assertFalse(settings.isOnboardingComplete());
	}

	@Test
	void storesAndReadsBackTypedValues() {
		settings.set(AppSettingKey.CURRENCY_PLURAL, "patacones");
		settings.set(AppSettingKey.STARTING_BALANCE, "250");
		settings.set(AppSettingKey.RAKE_PERCENT, "2.5");
		settings.set(AppSettingKey.TTS_ENABLED, "true");

		assertEquals("patacones", settings.get(AppSettingKey.CURRENCY_PLURAL));
		assertEquals(250, settings.getInt(AppSettingKey.STARTING_BALANCE));
		assertEquals(0, settings.getDecimal(AppSettingKey.RAKE_PERCENT).compareTo(new BigDecimal("2.5")));
		assertTrue(settings.getBoolean(AppSettingKey.TTS_ENABLED));
	}

	@Test
	void overwritesRatherThanDuplicating() {
		settings.set(AppSettingKey.CURRENCY_SINGULAR, "chorizo");
		settings.set(AppSettingKey.CURRENCY_SINGULAR, "tocino");

		assertEquals("tocino", settings.get(AppSettingKey.CURRENCY_SINGULAR));
		assertEquals(1, repository.count());
	}

	@Test
	void survivesCorruptedNumbersWithoutThrowing() {
		settings.set(AppSettingKey.STARTING_BALANCE, "not-a-number");

		assertEquals(100, settings.getInt(AppSettingKey.STARTING_BALANCE));
	}

	@Test
	void treatsBlankValuesAsMissing() {
		settings.set(AppSettingKey.MUSIC_ENGINE, "   ");

		assertEquals("AUTO", settings.get(AppSettingKey.MUSIC_ENGINE));
	}

	@Test
	void resetsASingleKeyToItsDefault() {
		settings.set(AppSettingKey.CURRENCY_PLURAL, "patacones");

		settings.reset(AppSettingKey.CURRENCY_PLURAL);

		assertEquals("chorizos", settings.get(AppSettingKey.CURRENCY_PLURAL));
	}

	@Test
	void roundTripsLanguageAndOnboarding() {
		settings.setLanguage(Locale.of("es"));
		assertEquals("es", settings.getLanguage().getLanguage());

		settings.setLanguage(Locale.ENGLISH);
		assertEquals("en", settings.getLanguage().getLanguage());

		settings.setOnboardingComplete(true);
		assertTrue(settings.isOnboardingComplete());
	}

	@Test
	void snapshotContainsEveryKey() {
		Map<AppSettingKey, String> snapshot = settings.snapshot();

		assertEquals(AppSettingKey.values().length, snapshot.size());
		for (AppSettingKey key : AppSettingKey.values()) {
			assertEquals(settings.get(key), snapshot.get(key), "snapshot must mirror the resolved value of " + key);
		}
	}

	@Test
	void replaceAllAppliesEveryValue() {
		settings.replaceAll(Map.of(
			AppSettingKey.CURRENCY_SINGULAR, "ficha",
			AppSettingKey.CURRENCY_PLURAL, "fichas",
			AppSettingKey.STARTING_BALANCE, "500"));

		assertEquals("ficha", settings.get(AppSettingKey.CURRENCY_SINGULAR));
		assertEquals("fichas", settings.get(AppSettingKey.CURRENCY_PLURAL));
		assertEquals(500, settings.getInt(AppSettingKey.STARTING_BALANCE));
	}

	@Test
	void findDistinguishesMissingAndBlankFromStoredValues() {
		assertTrue(settings.find(AppSettingKey.CURRENCY_SINGULAR).isEmpty());

		settings.set(AppSettingKey.CURRENCY_SINGULAR, "   ");
		assertTrue(settings.find(AppSettingKey.CURRENCY_SINGULAR).isEmpty());

		settings.set(AppSettingKey.CURRENCY_SINGULAR, "ficha");
		assertEquals("ficha", settings.find(AppSettingKey.CURRENCY_SINGULAR).orElseThrow());
	}

	@Test
	void survivesCorruptedDecimalsDoublesAndIntOverflow() {
		settings.set(AppSettingKey.TTS_SPEED, "fast");
		assertEquals(1.0, settings.getDouble(AppSettingKey.TTS_SPEED));

		settings.set(AppSettingKey.RAKE_PERCENT, "invalid-decimal");
		assertEquals(0, settings.getDecimal(AppSettingKey.RAKE_PERCENT).compareTo(BigDecimal.ZERO));

		settings.set(AppSettingKey.STARTING_BALANCE, "2147483648");
		assertEquals(100, settings.getInt(AppSettingKey.STARTING_BALANCE));

		settings.set(AppSettingKey.STARTING_BALANCE, "12.5");
		assertEquals(100, settings.getInt(AppSettingKey.STARTING_BALANCE));
	}

	@Test
	void fallsBackToDefaultWhenBooleanOrDoubleValueIsCorruptedOrNonFinite() {
		settings.set(AppSettingKey.TTS_ENABLED, "not-a-boolean");
		assertTrue(settings.getBoolean(AppSettingKey.TTS_ENABLED),
			"corrupted boolean must fall back to key default ('true'), not silently become false");

		settings.set(AppSettingKey.TTS_SPEED, "NaN");
		assertEquals(1.0, settings.getDouble(AppSettingKey.TTS_SPEED),
			"NaN must fall back to key default ('1.0')");

		settings.set(AppSettingKey.TTS_SPEED, "Infinity");
		assertEquals(1.0, settings.getDouble(AppSettingKey.TTS_SPEED),
			"Infinity must fall back to key default ('1.0')");
	}

	@Test
	void setNullStoresBlankAndDeleteAllWipesEverything() {
		settings.set(AppSettingKey.CURRENCY_SINGULAR, "ficha");
		settings.set(AppSettingKey.CURRENCY_SINGULAR, null);
		assertTrue(settings.find(AppSettingKey.CURRENCY_SINGULAR).isEmpty());
		assertEquals("chorizo", settings.get(AppSettingKey.CURRENCY_SINGULAR));

		settings.set(AppSettingKey.CURRENCY_PLURAL, "fichas");
		settings.deleteAll();
		assertEquals(0, repository.count());
	}

	@Test
	void languageMappingHandlesRegionalSpanishAndUnsupportedLocales() {
		settings.setLanguage(Locale.of("es", "MX"));
		assertEquals("es", settings.getLanguage().getLanguage());

		settings.setLanguage(Locale.FRENCH);
		assertEquals("en", settings.getLanguage().getLanguage());
	}

	@Test
	void handlesConcurrentFirstWritesToSameKeyWithoutPrimaryKeyConflict() throws Exception {
		int threads = 6;
		CyclicBarrier barrier = new CyclicBarrier(threads);
		ExecutorService pool = Executors.newFixedThreadPool(threads);
		try {
			List<Callable<Void>> tasks = new ArrayList<>();
			for (int i = 0; i < threads; i++) {
				int index = i;
				tasks.add(() -> {
					barrier.await();
					settings.set(AppSettingKey.CURRENCY_SINGULAR, "currency-" + index);
					return null;
				});
			}
			List<Future<Void>> futures = pool.invokeAll(tasks);
			for (Future<Void> future : futures) {
				future.get();
			}
			assertEquals(1, repository.count());
			assertTrue(settings.get(AppSettingKey.CURRENCY_SINGULAR).startsWith("currency-"));
		} finally {
			pool.shutdownNow();
		}
	}
}
