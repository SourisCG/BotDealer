/*
 * BotDealer - Copyright (C) 2026 Sebastián García - GPL-3.0 (see LICENSE).
 */
package souris.botdealer.settings;

import souris.botdealer.TestTokens;

import java.math.BigDecimal;
import java.nio.file.Files;
import java.nio.file.Path;

import jakarta.persistence.EntityManager;
import jakarta.persistence.PersistenceContext;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.annotation.DirtiesContext;
import org.springframework.transaction.support.TransactionTemplate;
import souris.botdealer.domain.BetEvent;
import souris.botdealer.domain.BetOption;
import souris.botdealer.domain.Wallet;
import souris.botdealer.repository.AppSettingRepository;
import souris.botdealer.repository.BetEventRepository;
import souris.botdealer.repository.WalletRepository;
import souris.botdealer.security.SecretKey;
import souris.botdealer.security.SecretService;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Reset wipes rows, not the schema, so the assertions can use the same context.
 * {@code @DirtiesContext} keeps the wipe from leaking into other test classes.
 */
@SpringBootTest
@DirtiesContext(classMode = DirtiesContext.ClassMode.AFTER_CLASS)
class ResetServiceTest {

	private static final String TOKEN = TestTokens.FAKE;

	@Autowired
	private ResetService resetService;

	@Autowired
	private AppSettingsService settings;

	@Autowired
	private SecretService secrets;

	@Autowired
	private AppSettingRepository repository;

	@Autowired
	private BetEventRepository betEventRepository;

	@Autowired
	private WalletRepository walletRepository;

	@Autowired
	private TransactionTemplate transactionTemplate;

	@PersistenceContext
	private EntityManager entityManager;

	@Test
	void wipesSettingsAndCredentials() {
		settings.set(AppSettingKey.CURRENCY_PLURAL, "patacones");
		settings.setOnboardingComplete(true);
		secrets.set(SecretKey.DISCORD_TOKEN, TOKEN);

		resetService.resetEverything();

		assertEquals(0, repository.count());
		assertFalse(secrets.isSet(SecretKey.DISCORD_TOKEN));
		assertFalse(settings.isOnboardingComplete());
		assertEquals("chorizos", settings.get(AppSettingKey.CURRENCY_PLURAL));
	}

	@Test
	void removesDownloadedAssetsButKeepsTheDatabaseFolder() throws Exception {
		Path voices = souris.botdealer.config.AppPaths.dataDir().resolve("voices");
		Path nested = voices.resolve("es_ES-sharvard-medium");
		Files.createDirectories(nested);
		Files.writeString(nested.resolve("voice.onnx"), "fake-model");

		resetService.resetEverything();

		assertFalse(Files.exists(nested), "downloaded voice files must be removed by a reset");
		assertTrue(Files.isDirectory(souris.botdealer.config.AppPaths.dbDir()),
			"the database folder itself must survive a reset");
	}

	@Test
	void forgettingCredentialsKeepsTheEconomyData() {
		settings.set(AppSettingKey.CURRENCY_PLURAL, "patacones");
		secrets.set(SecretKey.DISCORD_TOKEN, TOKEN);

		resetService.forgetCredentials();

		assertFalse(secrets.isSet(SecretKey.DISCORD_TOKEN));
		assertEquals("patacones", settings.get(AppSettingKey.CURRENCY_PLURAL));
	}

	@Test
	void wipesRelatedEntitiesAndRestoresReferentialIntegrityAfterReset() {
		BetEvent event = new BetEvent();
		event.setGuildId(1234L);
		event.setTitle("Match");
		event.setCreatedBy(5678L);
		BetOption optA = new BetOption();
		optA.setLabel("Team A");
		event.addOption(optA);
		BetOption optB = new BetOption();
		optB.setLabel("Team B");
		event.addOption(optB);
		betEventRepository.save(event);

		Wallet wallet = new Wallet();
		wallet.setGuildId(1234L);
		wallet.setUserId(5678L);
		wallet.setBalance(new BigDecimal("250.00"));
		walletRepository.save(wallet);

		settings.set(AppSettingKey.CURRENCY_SINGULAR, "peso");

		resetService.resetEverything();

		assertEquals(0, betEventRepository.count());
		assertEquals(0, walletRepository.count());
		assertEquals(0, repository.count());

		// Referential integrity must be re-enabled so orphan child rows are still rejected.
		assertThrows(RuntimeException.class, () -> transactionTemplate.executeWithoutResult(status ->
			entityManager.createNativeQuery(
				"INSERT INTO bet_options (event_id, label, option_order) VALUES (999999, 'orphan', 0)")
				.executeUpdate()));
	}
}
