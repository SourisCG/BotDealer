/*
 * BotDealer - Copyright (C) 2026 Sebastián García - GPL-3.0 (see LICENSE).
 */
package souris.botdealer.service.economy;

import java.math.BigDecimal;
import java.util.Locale;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import souris.botdealer.domain.GuildConfig;
import souris.botdealer.repository.AppSettingRepository;
import souris.botdealer.repository.BetEventRepository;
import souris.botdealer.repository.BetOptionRepository;
import souris.botdealer.repository.BetRepository;
import souris.botdealer.repository.GuildConfigRepository;
import souris.botdealer.repository.LedgerEntryRepository;
import souris.botdealer.repository.WalletRepository;
import souris.botdealer.settings.AppSettingKey;
import souris.botdealer.settings.AppSettingsService;

import static org.assertj.core.api.Assertions.assertThat;

@SpringBootTest
class GuildConfigServiceTest {

	private static final long GUILD = 444_555_666L;

	@Autowired
	private GuildConfigService guildConfig;
	@Autowired
	private AppSettingsService appSettings;
	@Autowired
	private GuildConfigRepository guildConfigRepository;
	@Autowired
	private AppSettingRepository appSettingRepository;
	@Autowired
	private WalletRepository walletRepository;
	@Autowired
	private LedgerEntryRepository ledgerRepository;
	@Autowired
	private BetRepository betRepository;
	@Autowired
	private BetOptionRepository betOptionRepository;
	@Autowired
	private BetEventRepository betEventRepository;

	@BeforeEach
	@AfterEach
	void cleanSlate() {
		ledgerRepository.deleteAllInBatch();
		betRepository.deleteAllInBatch();
		betOptionRepository.deleteAllInBatch();
		betEventRepository.deleteAllInBatch();
		walletRepository.deleteAllInBatch();
		guildConfigRepository.deleteAllInBatch();
		appSettingRepository.deleteAllInBatch();
	}

	@Test
	void fallsBackToApplicationDefaultsWhenNoGuildConfigExists() {
		assertThat(guildConfig.find(GUILD)).isEmpty();
		assertThat(guildConfig.locale(GUILD)).isEqualTo(Locale.ENGLISH);
		assertThat(guildConfig.currencySingular(GUILD)).isEqualTo("chorizo");
		assertThat(guildConfig.currencyPlural(GUILD)).isEqualTo("chorizos");
		assertThat(guildConfig.currencySymbol(GUILD)).isEqualTo("\uD83C\uDF2D");
		assertThat(guildConfig.startingBalance(GUILD)).isEqualByComparingTo("100");
		assertThat(guildConfig.dailyAmount(GUILD)).isEqualTo(25);
		assertThat(guildConfig.dailyCooldownHours(GUILD)).isEqualTo(24);
		assertThat(guildConfig.djRoleId(GUILD)).isNull();
		assertThat(guildConfig.minBet(GUILD)).isEqualByComparingTo("1");
		assertThat(guildConfig.maxBet(GUILD)).isEqualByComparingTo("0");
		assertThat(guildConfig.rakePercent()).isEqualByComparingTo("0");
	}

	@Test
	void getOrCreateAndSaveManageTimestampsAndIdempotency() {
		GuildConfig created = guildConfig.getOrCreate(GUILD);
		assertThat(created.getGuildId()).isEqualTo(GUILD);
		assertThat(created.getCreatedAt()).isNotNull();
		assertThat(created.getUpdatedAt()).isNull();

		GuildConfig again = guildConfig.getOrCreate(GUILD);
		assertThat(again.getGuildId()).isEqualTo(GUILD);
		assertThat(guildConfigRepository.count()).isEqualTo(1L);

		again.setCurrencyPlural("fichas");
		GuildConfig saved = guildConfig.save(again);
		assertThat(saved.getUpdatedAt()).isNotNull();
		assertThat(guildConfig.currencyPlural(GUILD)).isEqualTo("fichas");
	}

	@Test
	void guildOverridesTakePrecedenceAndBlankStringsFallBackToAppSettings() {
		appSettings.set(AppSettingKey.CURRENCY_SINGULAR, "moneda");
		appSettings.set(AppSettingKey.CURRENCY_PLURAL, "monedas");
		appSettings.set(AppSettingKey.CURRENCY_SYMBOL, "$");
		appSettings.set(AppSettingKey.STARTING_BALANCE, "250");
		appSettings.set(AppSettingKey.DAILY_AMOUNT, "40");
		appSettings.set(AppSettingKey.DAILY_COOLDOWN_HOURS, "12");
		appSettings.set(AppSettingKey.RAKE_PERCENT, "3.5");
		appSettings.setLanguage(Locale.of("es"));

		GuildConfig config = guildConfig.getOrCreate(GUILD);
		config.setCurrencySingular("   ");
		config.setCurrencyPlural("");
		config.setCurrencySymbol("€");
		config.setStartingBalance(new BigDecimal("500.50"));
		config.setDailyAmount(100);
		config.setDailyCooldownHours(6);
		config.setDjRoleId(777L);
		config.setMinBet(new BigDecimal("2.50"));
		config.setMaxBet(new BigDecimal("100.00"));
		config.setLocale("   ");
		guildConfig.save(config);

		assertThat(guildConfig.currencySingular(GUILD)).isEqualTo("moneda");
		assertThat(guildConfig.currencyPlural(GUILD)).isEqualTo("monedas");
		assertThat(guildConfig.currencySymbol(GUILD)).isEqualTo("€");
		assertThat(guildConfig.startingBalance(GUILD)).isEqualByComparingTo("500.50");
		assertThat(guildConfig.dailyAmount(GUILD)).isEqualTo(100);
		assertThat(guildConfig.dailyCooldownHours(GUILD)).isEqualTo(6);
		assertThat(guildConfig.djRoleId(GUILD)).isEqualTo(777L);
		assertThat(guildConfig.minBet(GUILD)).isEqualByComparingTo("2.50");
		assertThat(guildConfig.maxBet(GUILD)).isEqualByComparingTo("100.00");
		assertThat(guildConfig.locale(GUILD)).isEqualTo(Locale.of("es"));
		assertThat(guildConfig.rakePercent()).isEqualByComparingTo("3.5");
	}

	@Test
	void localeResolutionSupportsExplicitOverridesAndFallsBackToEnglishForUnsupportedCodes() {
		appSettings.setLanguage(Locale.of("es"));

		GuildConfig config = guildConfig.getOrCreate(GUILD);
		config.setLocale("en");
		guildConfig.save(config);
		assertThat(guildConfig.locale(GUILD)).isEqualTo(Locale.ENGLISH);

		config.setLocale("ES");
		guildConfig.save(config);
		assertThat(guildConfig.locale(GUILD)).isEqualTo(Locale.of("es"));

		config.setLocale("fr");
		guildConfig.save(config);
		assertThat(guildConfig.locale(GUILD)).isEqualTo(Locale.ENGLISH);
	}

	@Test
	void concurrentFirstGetOrCreateHandlesPrimaryKeyCollisionCleanly() throws Exception {
		ExecutorService pool = Executors.newFixedThreadPool(4);
		try {
			for (int iteration = 0; iteration < 20; iteration++) {
				long guild = 900_000L + iteration;
				CyclicBarrier barrier = new CyclicBarrier(2);
				Future<GuildConfig> f1 = pool.submit(() -> {
					barrier.await(5, TimeUnit.SECONDS);
					return guildConfig.getOrCreate(guild);
				});
				Future<GuildConfig> f2 = pool.submit(() -> {
					barrier.await(5, TimeUnit.SECONDS);
					return guildConfig.getOrCreate(guild);
				});

				GuildConfig first = f1.get(15, TimeUnit.SECONDS);
				GuildConfig second = f2.get(15, TimeUnit.SECONDS);

				assertThat(first.getGuildId()).isEqualTo(guild);
				assertThat(second.getGuildId()).isEqualTo(guild);
				assertThat(guildConfigRepository.count()).isEqualTo(iteration + 1L);
			}
		} finally {
			pool.shutdownNow();
		}
	}
}
