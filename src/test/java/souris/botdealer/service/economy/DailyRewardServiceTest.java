/*
 * BotDealer - Copyright (C) 2026 Sebastián García - GPL-3.0 (see LICENSE).
 */
package souris.botdealer.service.economy;

import java.time.Duration;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.List;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import souris.botdealer.domain.GuildConfig;
import souris.botdealer.domain.LedgerEntry;
import souris.botdealer.domain.LedgerReason;
import souris.botdealer.domain.Wallet;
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
class DailyRewardServiceTest {

	private static final long GUILD = 333_444_555L;
	private static final long USER = 999_111_222L;

	@Autowired
	private DailyRewardService daily;
	@Autowired
	private WalletService wallets;
	@Autowired
	private GuildConfigService guildConfig;
	@Autowired
	private LedgerService ledgerService;
	@Autowired
	private AppSettingsService appSettings;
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
	@Autowired
	private GuildConfigRepository guildConfigRepository;
	@Autowired
	private AppSettingRepository appSettingRepository;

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
	void firstClaimCreatesWalletWithStartingBalancePlusDailyAndTwoLedgerEntries() {
		DailyRewardService.ClaimResult result = daily.claim(GUILD, USER, "Ada");

		assertThat(result.claimed()).isTrue();
		assertThat(result.status()).isEqualTo(DailyRewardService.ClaimResult.Status.CLAIMED);
		assertThat(result.amount()).isEqualByComparingTo("25.00");
		assertThat(result.balance()).isEqualByComparingTo("125.00");
		assertThat(result.nextEligibleAt()).isNotNull();

		Wallet stored = wallets.find(GUILD, USER).orElseThrow();
		assertThat(stored.getLastDailyAt()).isNotNull();
		// Cooldown must be an exact elapsed Duration in UTC Instants (24 * 3600s), immune to DST shifts.
		// H2 rounds instants to microseconds, so allow a sub-millisecond storage difference.
		long cooldownDrift = Math.abs(Duration.between(stored.getLastDailyAt(), result.nextEligibleAt())
			.toMillis() - Duration.ofHours(24).toMillis());
		assertThat(cooldownDrift).isLessThanOrEqualTo(2L);

		List<LedgerEntry> entries = ledgerService.history(GUILD, USER, 10);
		assertThat(entries)
			.extracting(entry -> entry.getReason())
			.containsExactly(LedgerReason.DAILY, LedgerReason.STARTING_BALANCE);
	}

	@Test
	void claimJustBeforeCooldownExpiresIsRejectedWithoutBalanceOrLedgerMutation() {
		Wallet wallet = wallets.getOrCreate(GUILD, USER, "Ada");
		Instant lastClaim = Instant.now().minus(Duration.ofHours(24)).plusSeconds(5);
		wallet.setLastDailyAt(lastClaim);
		walletRepository.saveAndFlush(wallet);

		DailyRewardService.ClaimResult result = daily.claim(GUILD, USER, "Ada");

		assertThat(result.claimed()).isFalse();
		assertThat(result.status()).isEqualTo(DailyRewardService.ClaimResult.Status.ON_COOLDOWN);
		assertThat(result.balance()).isEqualByComparingTo("100.00");
		assertThat(result.nextEligibleAt().truncatedTo(ChronoUnit.MILLIS))
			.isEqualTo(lastClaim.plus(Duration.ofHours(24)).truncatedTo(ChronoUnit.MILLIS));
		assertThat(ledgerService.history(GUILD, USER, 10)).hasSize(1);
	}

	@Test
	void claimAtExactOrPastCooldownBoundarySucceeds() {
		Wallet wallet = wallets.getOrCreate(GUILD, USER, "Ada");
		Instant boundary = Instant.now().minus(Duration.ofHours(24));
		wallet.setLastDailyAt(boundary);
		walletRepository.saveAndFlush(wallet);

		DailyRewardService.ClaimResult result = daily.claim(GUILD, USER, "Ada");

		assertThat(result.claimed()).isTrue();
		assertThat(result.status()).isEqualTo(DailyRewardService.ClaimResult.Status.CLAIMED);
		assertThat(result.balance()).isEqualByComparingTo("125.00");
		assertThat(ledgerService.history(GUILD, USER, 10)).hasSize(2);
	}

	@Test
	void clockSkewBackwardsLeavingLastDailyInFutureRespectsCooldown() {
		Wallet wallet = wallets.getOrCreate(GUILD, USER, "Ada");
		Instant futureLastClaim = Instant.now().plus(Duration.ofHours(2));
		wallet.setLastDailyAt(futureLastClaim);
		walletRepository.saveAndFlush(wallet);

		DailyRewardService.ClaimResult result = daily.claim(GUILD, USER, "Ada");

		assertThat(result.claimed()).isFalse();
		assertThat(result.status()).isEqualTo(DailyRewardService.ClaimResult.Status.ON_COOLDOWN);
		assertThat(result.balance()).isEqualByComparingTo("100.00");
		assertThat(result.nextEligibleAt().truncatedTo(ChronoUnit.MILLIS))
			.isEqualTo(futureLastClaim.plus(Duration.ofHours(24)).truncatedTo(ChronoUnit.MILLIS));
	}

	@Test
	void disabledWhenAmountOrCooldownIsZeroOrNegativeAndPreservesExistingBalance() {
		appSettings.set(AppSettingKey.DAILY_AMOUNT, "-5");
		DailyRewardService.ClaimResult negativeAmount = daily.claim(GUILD, USER, "Ada");
		assertThat(negativeAmount.status()).isEqualTo(DailyRewardService.ClaimResult.Status.DISABLED);
		assertThat(negativeAmount.amount()).isEqualByComparingTo("0");
		assertThat(negativeAmount.balance()).isEqualByComparingTo("0");
		assertThat(negativeAmount.nextEligibleAt()).isNull();
		assertThat(walletRepository.count()).isZero();

		appSettings.set(AppSettingKey.DAILY_AMOUNT, "25");
		appSettings.set(AppSettingKey.DAILY_COOLDOWN_HOURS, "0");
		wallets.getOrCreate(GUILD, USER, "Ada");
		DailyRewardService.ClaimResult zeroCooldown = daily.claim(GUILD, USER, "Ada");
		assertThat(zeroCooldown.status()).isEqualTo(DailyRewardService.ClaimResult.Status.DISABLED);
		assertThat(zeroCooldown.balance()).isEqualByComparingTo("100.00");

		appSettings.set(AppSettingKey.DAILY_COOLDOWN_HOURS, "-2");
		DailyRewardService.ClaimResult negativeCooldown = daily.claim(GUILD, USER, "Ada");
		assertThat(negativeCooldown.status()).isEqualTo(DailyRewardService.ClaimResult.Status.DISABLED);
		assertThat(negativeCooldown.balance()).isEqualByComparingTo("100.00");
		assertThat(ledgerService.history(GUILD, USER, 10)).hasSize(1);
	}

	@Test
	void guildOverridesTakePrecedenceOverApplicationDailyDefaults() {
		GuildConfig config = guildConfig.getOrCreate(GUILD);
		config.setDailyAmount(75);
		config.setDailyCooldownHours(12);
		guildConfig.save(config);

		DailyRewardService.ClaimResult first = daily.claim(GUILD, USER, "Ada");
		assertThat(first.claimed()).isTrue();
		assertThat(first.amount()).isEqualByComparingTo("75.00");
		assertThat(first.balance()).isEqualByComparingTo("175.00");

		Wallet stored = wallets.find(GUILD, USER).orElseThrow();
		long cooldownDrift = Math.abs(Duration.between(stored.getLastDailyAt(), first.nextEligibleAt())
			.toMillis() - Duration.ofHours(12).toMillis());
		assertThat(cooldownDrift).isLessThanOrEqualTo(2L);

		// Eligible after 12 hours (even though global default is 24 hours).
		stored.setLastDailyAt(Instant.now().minus(Duration.ofHours(12)).minusSeconds(1));
		walletRepository.saveAndFlush(stored);

		DailyRewardService.ClaimResult second = daily.claim(GUILD, USER, "Ada");
		assertThat(second.claimed()).isTrue();
		assertThat(second.balance()).isEqualByComparingTo("250.00");
	}
}
