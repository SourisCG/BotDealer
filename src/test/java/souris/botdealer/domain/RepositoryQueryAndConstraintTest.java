/*
 * BotDealer - Copyright (C) 2026 Sebastián García - GPL-3.0 (see LICENSE).
 */
package souris.botdealer.domain;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.List;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.data.domain.PageRequest;
import souris.botdealer.repository.AppSettingRepository;
import souris.botdealer.repository.BetEventRepository;
import souris.botdealer.repository.BetOptionRepository;
import souris.botdealer.repository.BetRepository;
import souris.botdealer.repository.GuildConfigRepository;
import souris.botdealer.repository.LedgerEntryRepository;
import souris.botdealer.repository.WalletRepository;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

@SpringBootTest
class RepositoryQueryAndConstraintTest {

	private static final long GUILD_A = 900_001L;
	private static final long GUILD_B = 900_002L;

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
	void walletEnforcesUniqueGuildAndUserConstraint() {
		Instant now = Instant.now();
		walletRepository.saveAndFlush(new Wallet(null, GUILD_A, 1L, "Ada", new BigDecimal("50.00"),
			null, now, now, 0L));

		assertThatThrownBy(() -> walletRepository.saveAndFlush(
			new Wallet(null, GUILD_A, 1L, "AdaDup", new BigDecimal("10.00"), null, now, now, 0L)))
			.isInstanceOf(DataIntegrityViolationException.class);

		// Same user in a different guild is allowed.
		Wallet otherGuild = walletRepository.saveAndFlush(
			new Wallet(null, GUILD_B, 1L, "Ada", new BigDecimal("25.00"), null, now, now, 0L));
		assertThat(otherGuild.getId()).isNotNull();
	}

	@Test
	void walletQueriesFilterSortAndAggregateCorrectly() {
		Instant now = Instant.now();
		walletRepository.save(new Wallet(null, GUILD_A, 1L, "Alpha", new BigDecimal("10.00"), null, now, now, 0L));
		walletRepository.save(new Wallet(null, GUILD_A, 2L, "Beta", new BigDecimal("50.00"), null, now, now, 0L));
		walletRepository.save(new Wallet(null, GUILD_A, 3L, "AlphaTwo", new BigDecimal("30.00"), null, now, now, 0L));
		walletRepository.save(new Wallet(null, GUILD_B, 4L, "AlphaOther", new BigDecimal("99.00"), null, now, now, 0L));

		assertThat(walletRepository.totalBalance(GUILD_A)).isEqualByComparingTo("90.00");
		assertThat(walletRepository.totalBalance(999_999L)).isEqualByComparingTo("0.00");

		assertThat(walletRepository.topWallets(GUILD_A, PageRequest.of(0, 2)))
			.extracting(wallet -> wallet.getUserId())
			.containsExactly(2L, 3L);

		assertThat(walletRepository.findByGuildIdAndDisplayNameContainingIgnoreCaseOrderByBalanceDesc(GUILD_A, "alpha"))
			.extracting(wallet -> wallet.getUserId())
			.containsExactly(3L, 1L);
	}

	@Test
	void betOptionEnforcesUniqueEventAndOrderConstraint() {
		BetEvent event = new BetEvent();
		event.setGuildId(GUILD_A);
		event.setCreatedBy(1L);
		event.setTitle("Match");
		BetOption first = new BetOption();
		first.setLabel("A");
		BetOption second = new BetOption();
		second.setLabel("B");
		event.addOption(first);
		event.addOption(second);
		BetEvent saved = betEventRepository.saveAndFlush(event);

		BetOption duplicateOrder = new BetOption(null, saved, "Dup", null, 0);
		assertThatThrownBy(() -> betOptionRepository.saveAndFlush(duplicateOrder))
			.isInstanceOf(DataIntegrityViolationException.class);
	}

	@Test
	void betRepositoryTotalsExcludeRefundedBets() {
		BetEvent event = new BetEvent();
		event.setGuildId(GUILD_A);
		event.setCreatedBy(1L);
		event.setTitle("Cup");
		BetOption optA = new BetOption();
		optA.setLabel("A");
		BetOption optB = new BetOption();
		optB.setLabel("B");
		event.addOption(optA);
		event.addOption(optB);
		BetEvent saved = betEventRepository.saveAndFlush(event);
		long optAId = saved.getOptions().get(0).getId();
		long optBId = saved.getOptions().get(1).getId();

		Instant now = Instant.now();
		betRepository.save(new Bet(null, saved.getId(), optAId, GUILD_A, 10L, new BigDecimal("25.00"),
			null, BetStatus.PLACED, null, now, null));
		betRepository.save(new Bet(null, saved.getId(), optAId, GUILD_A, 11L, new BigDecimal("15.00"),
			null, BetStatus.REFUNDED, new BigDecimal("15.00"), now, now));
		betRepository.save(new Bet(null, saved.getId(), optBId, GUILD_A, 12L, new BigDecimal("40.00"),
			null, BetStatus.WON, new BigDecimal("65.00"), now, now));

		assertThat(betRepository.totalStakedOnOption(saved.getId(), optAId, BetStatus.REFUNDED))
			.isEqualByComparingTo("25.00");
		assertThat(betRepository.totalStakedOnEvent(saved.getId(), BetStatus.REFUNDED))
			.isEqualByComparingTo("65.00");
		assertThat(betRepository.totalStakedOnEvent(saved.getId() + 999, BetStatus.REFUNDED))
			.isEqualByComparingTo("0.00");
	}

	@Test
	void betEventRepositoryFindsOnlyOpenExpiredEvents() {
		Instant now = Instant.now();
		BetEvent expiredOpen = buildEvent("Expired Open", EventStatus.OPEN, now.minusSeconds(10));
		BetEvent futureOpen = buildEvent("Future Open", EventStatus.OPEN, now.plusSeconds(600));
		BetEvent manualOpen = buildEvent("Manual Open", EventStatus.OPEN, null);
		BetEvent expiredDraft = buildEvent("Expired Draft", EventStatus.DRAFT, now.minusSeconds(10));
		BetEvent expiredClosed = buildEvent("Expired Closed", EventStatus.CLOSED, now.minusSeconds(10));
		betEventRepository.saveAllAndFlush(List.of(expiredOpen, futureOpen, manualOpen, expiredDraft, expiredClosed));

		List<BetEvent> found = betEventRepository.findByStatusAndClosesAtBefore(EventStatus.OPEN, now);
		assertThat(found).extracting(event -> event.getId()).containsExactly(expiredOpen.getId());
		assertThat(betEventRepository.countByGuildIdAndStatus(GUILD_A, EventStatus.OPEN)).isEqualTo(3L);
	}

	@Test
	void ledgerRepositoryOrdersByCreatedAtDescThenIdDescForSameTimestamp() {
		Instant fixedTime = Instant.parse("2026-06-01T12:00:00Z");
		LedgerEntry first = ledgerRepository.save(new LedgerEntry(null, GUILD_A, 1L,
			new BigDecimal("100.00"), new BigDecimal("100.00"), LedgerReason.STARTING_BALANCE, null, null, fixedTime));
		LedgerEntry second = ledgerRepository.save(new LedgerEntry(null, GUILD_A, 1L,
			new BigDecimal("-20.00"), new BigDecimal("80.00"), LedgerReason.BET_PLACED, 5L, null, fixedTime));
		LedgerEntry third = ledgerRepository.save(new LedgerEntry(null, GUILD_A, 1L,
			new BigDecimal("50.00"), new BigDecimal("130.00"), LedgerReason.BET_PAYOUT, 5L, null, fixedTime));

		List<LedgerEntry> history = ledgerRepository.findByGuildIdAndUserIdOrderByCreatedAtDescIdDesc(
			GUILD_A, 1L, PageRequest.of(0, 10));
		assertThat(history).extracting(entry -> entry.getId())
			.containsExactly(third.getId(), second.getId(), first.getId());
	}

	private BetEvent buildEvent(String title, EventStatus status, Instant closesAt) {
		BetEvent event = new BetEvent();
		event.setGuildId(GUILD_A);
		event.setCreatedBy(1L);
		event.setTitle(title);
		event.setStatus(status);
		event.setClosesAt(closesAt);
		BetOption optA = new BetOption();
		optA.setLabel("A");
		BetOption optB = new BetOption();
		optB.setLabel("B");
		event.addOption(optA);
		event.addOption(optB);
		return event;
	}
}
