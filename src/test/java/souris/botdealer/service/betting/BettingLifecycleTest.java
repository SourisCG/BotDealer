/*
 * BotDealer - Copyright (C) 2026 Sebastián García - GPL-3.0 (see LICENSE).
 */
package souris.botdealer.service.betting;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.data.domain.PageRequest;
import souris.botdealer.domain.Bet;
import souris.botdealer.domain.BetEvent;
import souris.botdealer.domain.BetOption;
import souris.botdealer.domain.BetStatus;
import souris.botdealer.domain.EventStatus;
import souris.botdealer.domain.GuildConfig;
import souris.botdealer.domain.LedgerEntry;
import souris.botdealer.domain.LedgerReason;
import souris.botdealer.domain.PayoutMode;
import souris.botdealer.repository.AppSettingRepository;
import souris.botdealer.repository.BetEventRepository;
import souris.botdealer.repository.BetOptionRepository;
import souris.botdealer.repository.BetRepository;
import souris.botdealer.repository.GuildConfigRepository;
import souris.botdealer.repository.LedgerEntryRepository;
import souris.botdealer.repository.WalletRepository;
import souris.botdealer.service.economy.InsufficientFundsException;
import souris.botdealer.service.economy.WalletService;
import souris.botdealer.settings.AppSettingKey;
import souris.botdealer.settings.AppSettingsService;

import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

@SpringBootTest
class BettingLifecycleTest {

	private static final long GUILD = 555_000_111L;
	private static final long ALICE = 1_000_001L;
	private static final long BOB = 1_000_002L;
	private static final long CAROL = 1_000_003L;
	private static final long ADMIN = 1_000_004L;

	@Autowired
	private EventService events;
	@Autowired
	private BetService bets;
	@Autowired
	private EventQueryService queries;
	@Autowired
	private WalletService wallets;
	@Autowired
	private AppSettingsService appSettings;
	@Autowired
	private WalletRepository walletRepository;
	@Autowired
	private LedgerEntryRepository ledgerRepository;
	@Autowired
	private BetRepository betRepository;
	@Autowired
	private BetEventRepository eventRepository;
	@Autowired
	private BetOptionRepository betOptionRepository;
	@Autowired
	private GuildConfigRepository guildConfigRepository;
	@Autowired
	private AppSettingRepository appSettingRepository;

	@BeforeEach
	void cleanSlate() {
		ledgerRepository.deleteAllInBatch();
		betRepository.deleteAllInBatch();
		betOptionRepository.deleteAllInBatch();
		eventRepository.deleteAllInBatch();
		walletRepository.deleteAllInBatch();
		guildConfigRepository.deleteAllInBatch();
		appSettingRepository.deleteAllInBatch();
		// Every test starts with 100 per member and no daily income to keep math obvious.
		appSettings.set(AppSettingKey.DAILY_AMOUNT, "0");
	}

	@AfterEach
	void resetDatabaseAfterTest() {
		ledgerRepository.deleteAllInBatch();
		betRepository.deleteAllInBatch();
		betOptionRepository.deleteAllInBatch();
		eventRepository.deleteAllInBatch();
		walletRepository.deleteAllInBatch();
		guildConfigRepository.deleteAllInBatch();
		appSettingRepository.deleteAllInBatch();
	}

	private BetEvent parimutuelEvent(String... labels) {
		return events.create(new EventService.CreateRequest(GUILD, ADMIN, "Final", "who wins",
			PayoutMode.PARIMUTUEL, null, BigDecimal.ZERO, null, EventService.drafts(labels), true));
	}

	private BetEvent fixedOddsEvent() {
		return events.create(new EventService.CreateRequest(GUILD, ADMIN, "Derby", "",
			PayoutMode.FIXED_ODDS, null, BigDecimal.ZERO, null,
			List.of(new EventService.OptionDraft("Red", new BigDecimal("2.00")),
				new EventService.OptionDraft("Blue", new BigDecimal("3.00"))),
			true));
	}

	private long optionId(BetEvent event, int index) {
		return event.getOptions().get(index).getId();
	}

	private BigDecimal balance(long userId) {
		return wallets.find(GUILD, userId).map(wallet -> wallet.getBalance()).orElse(BigDecimal.ZERO);
	}

	// ------------------------------------------------------------------ placement

	@Test
	void placingABetMovesMoneyAndRecordsTheStake() {
		BetEvent event = parimutuelEvent("A", "B");

		BetService.PlacedBet placed = bets.place(GUILD, ALICE, "Alice", event.getId(), optionId(event, 0),
			new BigDecimal("30"));

		assertEquals(new BigDecimal("70.00"), placed.balanceAfter());
		assertEquals(new BigDecimal("30.00"), placed.amount());
		assertEquals(1, betRepository.countByEventId(event.getId()));
	}

	@Test
	void placingABetWithoutFundsChangesNothing() {
		BetEvent event = parimutuelEvent("A", "B");

		assertThrows(InsufficientFundsException.class, () -> bets.place(GUILD, ALICE, "Alice", event.getId(),
			optionId(event, 0), new BigDecimal("500")));

		assertEquals(BigDecimal.ZERO, balance(ALICE), "no wallet should have been created");
		assertEquals(0, betRepository.countByEventId(event.getId()));
	}

	@Test
	void closedEventsRefuseBets() {
		BetEvent event = parimutuelEvent("A", "B");
		events.close(event.getId());

		BetValidationException failure = assertThrows(BetValidationException.class,
			() -> bets.place(GUILD, ALICE, "Alice", event.getId(), optionId(event, 0), new BigDecimal("10")));

		assertEquals("bet.error.notOpen", failure.messageKey());
		assertEquals(BigDecimal.ZERO, balance(ALICE));
	}

	@Test
	void expiredClosingTimeRefusesBets() {
		BetEvent event = parimutuelEvent("A", "B");
		backdateClosingTime(event);

		BetValidationException failure = assertThrows(BetValidationException.class,
			() -> bets.place(GUILD, ALICE, "Alice", event.getId(), optionId(event, 0), new BigDecimal("10")));

		assertEquals("bet.error.closed", failure.messageKey());
	}

	@Test
	void betsOnAnotherEventOptionAreRejected() {
		BetEvent first = parimutuelEvent("A", "B");
		BetEvent second = parimutuelEvent("C", "D");

		BetValidationException failure = assertThrows(BetValidationException.class,
			() -> bets.place(GUILD, ALICE, "Alice", first.getId(), optionId(second, 0), new BigDecimal("10")));

		assertEquals("bet.error.optionNotFound", failure.messageKey());
	}

	@Test
	void betsFromAnotherGuildAreRejected() {
		BetEvent event = parimutuelEvent("A", "B");

		BetValidationException failure = assertThrows(BetValidationException.class,
			() -> bets.place(GUILD + 1, ALICE, "Alice", event.getId(), optionId(event, 0), new BigDecimal("10")));

		assertEquals("bet.error.wrongGuild", failure.messageKey());
	}

	@Test
	void minimumAndMaximumBetsAreEnforced() {
		var config = guildConfigRepository.findById(GUILD).orElseGet(() -> {
			var created = new souris.botdealer.domain.GuildConfig();
			created.setGuildId(GUILD);
			return created;
		});
		config.setMinBet(new BigDecimal("5"));
		config.setMaxBet(new BigDecimal("50"));
		guildConfigRepository.save(config);
		BetEvent event = parimutuelEvent("A", "B");

		BetValidationException tooSmall = assertThrows(BetValidationException.class,
			() -> bets.place(GUILD, ALICE, "Alice", event.getId(), optionId(event, 0), new BigDecimal("4")));
		assertEquals("bet.error.belowMinimum", tooSmall.messageKey());

		BetValidationException tooBig = assertThrows(BetValidationException.class,
			() -> bets.place(GUILD, ALICE, "Alice", event.getId(), optionId(event, 0), new BigDecimal("51")));
		assertEquals("bet.error.aboveMaximum", tooBig.messageKey());
	}

	@Test
	void zeroAndNegativeBetsAreRejected() {
		BetEvent event = parimutuelEvent("A", "B");

		assertEquals("bet.error.amountPositive", assertThrows(BetValidationException.class,
			() -> bets.place(GUILD, ALICE, "Alice", event.getId(), optionId(event, 0), BigDecimal.ZERO))
			.messageKey());
		assertEquals("bet.error.amountPositive", assertThrows(BetValidationException.class,
			() -> bets.place(GUILD, ALICE, "Alice", event.getId(), optionId(event, 0), new BigDecimal("-5")))
			.messageKey());
	}

	@Test
	void fixedOddsAreFrozenAtPlacement() {
		BetEvent event = fixedOddsEvent();

		BetService.PlacedBet placed = bets.place(GUILD, ALICE, "Alice", event.getId(), optionId(event, 0),
			new BigDecimal("10"));

		assertEquals(new BigDecimal("2.00"), placed.oddsAtPlacement());
	}

	// ------------------------------------------------------------------ parimutuel settlement

	@Test
	void parimutuelSettlementPaysTheWinnersFromThePool() {
		BetEvent event = parimutuelEvent("A", "B");
		long optionA = optionId(event, 0);
		long optionB = optionId(event, 1);
		bets.place(GUILD, ALICE, "Alice", event.getId(), optionA, new BigDecimal("30"));
		bets.place(GUILD, BOB, "Bob", event.getId(), optionB, new BigDecimal("10"));

		EventService.SettlementReport report = events.settle(event.getId(), optionA);

		assertEquals("settle.result.paid", report.outcomeKey());
		assertEquals(1, report.winnerCount());
		assertEquals(1, report.loserCount());
		assertEquals(new BigDecimal("40.00"), report.totalPool());
		assertEquals(new BigDecimal("40.00"), report.totalPaid());
		// Alice staked 30 and gets the whole 40 pot back
		assertEquals(new BigDecimal("110.00"), balance(ALICE));
		// Bob staked 10 and lost it
		assertEquals(new BigDecimal("90.00"), balance(BOB));
		assertEquals(EventStatus.SETTLED, eventRepository.findById(event.getId()).orElseThrow().getStatus());
		assertEquals(optionA, eventRepository.findById(event.getId()).orElseThrow().getWinningOptionId());
	}

	@Test
	void parimutuelSplitsBetweenMultipleWinners() {
		BetEvent event = parimutuelEvent("A", "B");
		long optionA = optionId(event, 0);
		bets.place(GUILD, ALICE, "Alice", event.getId(), optionA, new BigDecimal("30"));
		bets.place(GUILD, BOB, "Bob", event.getId(), optionA, new BigDecimal("10"));
		bets.place(GUILD, CAROL, "Carol", event.getId(), optionId(event, 1), new BigDecimal("60"));

		EventService.SettlementReport report = events.settle(event.getId(), optionA);

		assertEquals(2, report.winnerCount());
		assertEquals(new BigDecimal("100.00"), report.totalPaid());
		// 100 pot, winners staked 30 and 10 -> 75 and 25
		assertEquals(new BigDecimal("145.00"), balance(ALICE));
		assertEquals(new BigDecimal("115.00"), balance(BOB)); // 100 - 10 stake + 25 payout
		assertEquals(new BigDecimal("40.00"), balance(CAROL));
	}

	@Test
	void rakeIsCreditedToTheHouseWallet() {
		BetEvent event = events.create(new EventService.CreateRequest(GUILD, ADMIN, "Raked", "",
			PayoutMode.PARIMUTUEL, null, new BigDecimal("10"), null, EventService.drafts("A", "B"), true));
		long optionA = optionId(event, 0);
		bets.place(GUILD, ALICE, "Alice", event.getId(), optionA, new BigDecimal("50"));
		bets.place(GUILD, BOB, "Bob", event.getId(), optionId(event, 1), new BigDecimal("50"));

		EventService.SettlementReport report = events.settle(event.getId(), optionA);

		assertEquals(new BigDecimal("10.00"), report.rakeCollected());
		assertEquals(new BigDecimal("90.00"), report.totalPaid());
		assertEquals(new BigDecimal("140.00"), balance(ALICE)); // 100 - 50 stake + 90 payout
		assertEquals(new BigDecimal("10.00"), balance(WalletService.HOUSE_USER_ID),
			"the house wallet starts at zero and only holds the rake");
	}

	@Test
	void settlementRefundsEveryoneWhenNobodyBackedTheWinner() {
		BetEvent event = parimutuelEvent("A", "B");
		long optionB = optionId(event, 1);
		bets.place(GUILD, ALICE, "Alice", event.getId(), optionB, new BigDecimal("20"));

		EventService.SettlementReport report = events.settle(event.getId(), optionId(event, 0));

		assertTrue(report.refundedInstead());
		assertEquals("settle.result.refundedNoWinners", report.outcomeKey());
		assertEquals(new BigDecimal("100.00"), balance(ALICE), "the stake must come back");
		assertEquals(BetStatus.REFUNDED,
			betRepository.findByEventIdAndStatus(event.getId(), BetStatus.REFUNDED).get(0).getStatus());
	}

	@Test
	void settlingWithoutBetsMovesNoMoney() {
		BetEvent event = parimutuelEvent("A", "B");

		EventService.SettlementReport report = events.settle(event.getId(), optionId(event, 0));

		assertEquals("settle.result.noBets", report.outcomeKey());
		assertEquals(0, walletRepository.count());
		assertEquals(EventStatus.SETTLED, eventRepository.findById(event.getId()).orElseThrow().getStatus());
	}

	@Test
	void anEventCannotBeSettledTwice() {
		BetEvent event = parimutuelEvent("A", "B");
		events.settle(event.getId(), optionId(event, 0));

		BetValidationException failure = assertThrows(BetValidationException.class,
			() -> events.settle(event.getId(), optionId(event, 1)));

		assertEquals("event.error.alreadyFinal", failure.messageKey());
	}

	// ------------------------------------------------------------------ fixed odds settlement

	@Test
	void fixedOddsPayTheFrozenMultiplier() {
		BetEvent event = fixedOddsEvent();
		long red = optionId(event, 0);
		bets.place(GUILD, ALICE, "Alice", event.getId(), red, new BigDecimal("10"));
		bets.place(GUILD, BOB, "Bob", event.getId(), optionId(event, 1), new BigDecimal("10"));

		EventService.SettlementReport report = events.settle(event.getId(), red);

		// 10 staked at 2.00 -> 20 back
		assertEquals(new BigDecimal("20.00"), report.totalPaid());
		assertEquals(new BigDecimal("110.00"), balance(ALICE));
		assertEquals(new BigDecimal("90.00"), balance(BOB));
		assertEquals(0, report.rakeCollected().compareTo(BigDecimal.ZERO),
			"fixed odds carry no extra rake");
	}

	@Test
	void fixedOddsCanPayMoreThanThePool() {
		// The creator carries the risk: total staked is 20 but the payout is 30.
		BetEvent event = fixedOddsEvent();
		long blue = optionId(event, 1);
		bets.place(GUILD, ALICE, "Alice", event.getId(), blue, new BigDecimal("10"));
		bets.place(GUILD, BOB, "Bob", event.getId(), optionId(event, 0), new BigDecimal("10"));

		EventService.SettlementReport report = events.settle(event.getId(), blue);

		assertEquals(new BigDecimal("30.00"), report.totalPaid());
		assertEquals(new BigDecimal("120.00"), balance(ALICE));
	}

	// ------------------------------------------------------------------ cancel

	@Test
	void cancellingRefundsEveryStake() {
		BetEvent event = parimutuelEvent("A", "B");
		bets.place(GUILD, ALICE, "Alice", event.getId(), optionId(event, 0), new BigDecimal("25"));
		bets.place(GUILD, BOB, "Bob", event.getId(), optionId(event, 1), new BigDecimal("40"));

		EventService.SettlementReport report = events.cancel(event.getId());

		assertEquals("settle.result.cancelled", report.outcomeKey());
		assertEquals(new BigDecimal("100.00"), balance(ALICE));
		assertEquals(new BigDecimal("100.00"), balance(BOB));
		assertEquals(EventStatus.CANCELLED, eventRepository.findById(event.getId()).orElseThrow().getStatus());
	}

	@Test
	void aCancelledEventCannotBeSettled() {
		BetEvent event = parimutuelEvent("A", "B");
		events.cancel(event.getId());

		assertEquals("event.error.alreadyFinal", assertThrows(BetValidationException.class,
			() -> events.settle(event.getId(), optionId(event, 0))).messageKey());
	}

	// ------------------------------------------------------------------ lifecycle + views

	@Test
	void draftEventsDoNotAcceptBetsUntilOpened() {
		BetEvent draft = events.create(new EventService.CreateRequest(GUILD, ADMIN, "Soon", "",
			PayoutMode.PARIMUTUEL, null, BigDecimal.ZERO, null, EventService.drafts("A", "B"), false));

		assertEquals(EventStatus.DRAFT, draft.getStatus());
		assertEquals("bet.error.notOpen", assertThrows(BetValidationException.class,
			() -> bets.place(GUILD, ALICE, "Alice", draft.getId(), optionId(draft, 0), new BigDecimal("10")))
			.messageKey());

		events.open(draft.getId());
		assertEquals(EventStatus.OPEN, eventRepository.findById(draft.getId()).orElseThrow().getStatus());
	}

	@Test
	void creatingAnEventValidatesItsOptions() {
		assertEquals("event.error.needsOptions", assertThrows(BetValidationException.class,
			() -> events.create(new EventService.CreateRequest(GUILD, ADMIN, "T", "", PayoutMode.PARIMUTUEL,
				null, BigDecimal.ZERO, null, List.of(new EventService.OptionDraft("Only", null)), true)))
			.messageKey());

		assertEquals("event.error.titleRequired", assertThrows(BetValidationException.class,
			() -> events.create(new EventService.CreateRequest(GUILD, ADMIN, "  ", "",
				PayoutMode.PARIMUTUEL, null, BigDecimal.ZERO, null, EventService.drafts("A", "B"), true)))
			.messageKey());

		assertEquals("event.error.oddsTooLow", assertThrows(BetValidationException.class,
			() -> events.create(new EventService.CreateRequest(GUILD, ADMIN, "T", "", PayoutMode.FIXED_ODDS,
				null, BigDecimal.ZERO, null,
				List.of(new EventService.OptionDraft("A", new BigDecimal("0.50")),
					new EventService.OptionDraft("B", new BigDecimal("2.00"))), true)))
			.messageKey());

		assertEquals("event.error.closeInPast", assertThrows(BetValidationException.class,
			() -> events.create(new EventService.CreateRequest(GUILD, ADMIN, "T", "", PayoutMode.PARIMUTUEL,
				Instant.now().minusSeconds(30), BigDecimal.ZERO, null, EventService.drafts("A", "B"), true)))
			.messageKey());
	}

	@Test
	void expiredEventsAreClosedAutomatically() {
		events.create(new EventService.CreateRequest(GUILD, ADMIN, "Future", "", PayoutMode.PARIMUTUEL,
			Instant.now().plusSeconds(3600), BigDecimal.ZERO, null, EventService.drafts("A", "B"), true));
		BetEvent expired = parimutuelEvent("A", "B");
		backdateClosingTime(expired);

		assertEquals(List.of(expired.getId()), events.closeExpired(),
			"only the backdated event should close");
		assertEquals(EventStatus.CLOSED, eventRepository.findById(expired.getId()).orElseThrow().getStatus());
	}

	/** Moves an already-open event's closing time into the past, as time passing would. */
	private void backdateClosingTime(BetEvent event) {
		BetEvent stored = eventRepository.findById(event.getId()).orElseThrow();
		stored.setClosesAt(Instant.now().minusSeconds(1));
		eventRepository.save(stored);
	}

	@Test
	void theViewReportsPoolsAndImpliedOdds() {
		BetEvent event = parimutuelEvent("A", "B");
		long optionA = optionId(event, 0);
		bets.place(GUILD, ALICE, "Alice", event.getId(), optionA, new BigDecimal("25"));
		bets.place(GUILD, BOB, "Bob", event.getId(), optionId(event, 1), new BigDecimal("75"));

		EventQueryService.EventView view = queries.view(event.getId()).orElseThrow();

		assertEquals(new BigDecimal("100.00"), view.totalPool());
		assertEquals(2, view.betCount());
		assertEquals(new BigDecimal("25.00"), view.options().get(0).pool());
		assertEquals(1, view.options().get(0).betCount());
		assertEquals(new BigDecimal("4.00"), view.options().get(0).impliedOdds());
		assertEquals(new BigDecimal("1.33"), view.options().get(1).impliedOdds());
	}

	@Test
	void theViewWarnsAboutFixedOddsLiability() {
		BetEvent event = fixedOddsEvent();
		bets.place(GUILD, ALICE, "Alice", event.getId(), optionId(event, 0), new BigDecimal("10"));

		var liabilities = queries.fixedOddsLiabilities(event);

		assertEquals(new BigDecimal("20.00"), liabilities.get(optionId(event, 0)));
		assertEquals(new BigDecimal("0.00"), liabilities.get(optionId(event, 1)));
	}

	@Test
	void betsAreListedForAMember() {
		BetEvent event = parimutuelEvent("A", "B");
		bets.place(GUILD, ALICE, "Alice", event.getId(), optionId(event, 0), new BigDecimal("10"));

		List<souris.botdealer.domain.Bet> mine = bets.betsOf(GUILD, ALICE);

		assertEquals(1, mine.size());
		assertEquals(event.getId(), mine.get(0).getEventId());
		assertEquals(BetStatus.PLACED, mine.get(0).getStatus());
		assertTrue(ledgerRepository.findByGuildIdAndUserIdOrderByCreatedAtDescIdDesc(GUILD, ALICE,
			org.springframework.data.domain.PageRequest.of(0, 10)).stream()
			.anyMatch(entry -> entry.getReason() == LedgerReason.BET_PLACED));
		assertNotNull(mine.get(0).getPlacedAt());
	}

	// ------------------------------------------------------------------ validation & transitions

	@Test
	void createValidatesTitleDescriptionOptionsRakeAndFixedOddsBoundaries() {
		assertEquals("event.error.needsOptions", assertThrows(BetValidationException.class,
			() -> events.create(new EventService.CreateRequest(GUILD, ADMIN, "T", null, PayoutMode.PARIMUTUEL,
				null, null, null, null, true))).messageKey());

		assertEquals("event.error.optionLabelRequired", assertThrows(BetValidationException.class,
			() -> events.create(new EventService.CreateRequest(GUILD, ADMIN, "T", null, PayoutMode.PARIMUTUEL,
				null, BigDecimal.ZERO, null, EventService.drafts("A", "   "), true))).messageKey());

		assertEquals("event.error.textTooLong", assertThrows(BetValidationException.class,
			() -> events.create(new EventService.CreateRequest(GUILD, ADMIN, "T", null, PayoutMode.PARIMUTUEL,
				null, BigDecimal.ZERO, null, EventService.drafts("A", "x".repeat(121)), true))).messageKey());

		assertEquals("event.error.textTooLong", assertThrows(BetValidationException.class,
			() -> events.create(new EventService.CreateRequest(GUILD, ADMIN, "t".repeat(201), "",
				PayoutMode.PARIMUTUEL, null, BigDecimal.ZERO, null, EventService.drafts("A", "B"), true)))
			.messageKey());

		assertEquals("event.error.descriptionTooLong", assertThrows(BetValidationException.class,
			() -> events.create(new EventService.CreateRequest(GUILD, ADMIN, "T", "d".repeat(1001),
				PayoutMode.PARIMUTUEL, null, BigDecimal.ZERO, null, EventService.drafts("A", "B"), true)))
			.messageKey());

		assertEquals("event.error.rakeRange", assertThrows(BetValidationException.class,
			() -> events.create(new EventService.CreateRequest(GUILD, ADMIN, "T", "", PayoutMode.PARIMUTUEL,
				null, new BigDecimal("-0.01"), null, EventService.drafts("A", "B"), true))).messageKey());

		assertEquals("event.error.rakeRange", assertThrows(BetValidationException.class,
			() -> events.create(new EventService.CreateRequest(GUILD, ADMIN, "T", "", PayoutMode.PARIMUTUEL,
				null, new BigDecimal("50.01"), null, EventService.drafts("A", "B"), true))).messageKey());

		assertEquals("event.error.oddsTooLow", assertThrows(BetValidationException.class,
			() -> events.create(new EventService.CreateRequest(GUILD, ADMIN, "T", "", PayoutMode.FIXED_ODDS,
				null, BigDecimal.ZERO, null,
				List.of(new EventService.OptionDraft("A", new BigDecimal("1.00")),
					new EventService.OptionDraft("B", new BigDecimal("2.00"))), true))).messageKey());

		assertEquals("event.error.oddsTooLow", assertThrows(BetValidationException.class,
			() -> events.create(new EventService.CreateRequest(GUILD, ADMIN, "T", "", PayoutMode.FIXED_ODDS,
				null, BigDecimal.ZERO, null,
				List.of(new EventService.OptionDraft("A", null),
					new EventService.OptionDraft("B", new BigDecimal("2.00"))), true))).messageKey());

		// Boundary valid cases: stripped 200-char title, null description -> "", null mode -> PARIMUTUEL, rake=50
		BetEvent maxParimutuel = events.create(new EventService.CreateRequest(GUILD, ADMIN,
			"  " + "a".repeat(200) + "  ", null, null, null, new BigDecimal("50"), null,
			EventService.drafts("One", "Two"), false));
		assertEquals("a".repeat(200), maxParimutuel.getTitle());
		assertEquals("", maxParimutuel.getDescription());
		assertEquals(PayoutMode.PARIMUTUEL, maxParimutuel.getPayoutMode());
		assertEquals(new BigDecimal("50.00"), maxParimutuel.getRakePercent());
		assertEquals(EventStatus.DRAFT, maxParimutuel.getStatus());

		BetEvent minFixed = events.create(new EventService.CreateRequest(GUILD, ADMIN, "Min Odds", "d".repeat(1000),
			PayoutMode.FIXED_ODDS, null, null, null,
			List.of(new EventService.OptionDraft("A", new BigDecimal("1.01")),
				new EventService.OptionDraft("B", new BigDecimal("2.00"))), true));
		assertEquals(new BigDecimal("1.01"), minFixed.getOptions().get(0).getFixedOdds());
	}

	@Test
	void invalidStateTransitionsAndMissingTargetsAreRejected() {
		assertEquals("event.error.notFound", assertThrows(BetValidationException.class,
			() -> events.open(999_999L)).messageKey());
		assertEquals("event.error.notFound", assertThrows(BetValidationException.class,
			() -> events.close(999_999L)).messageKey());
		assertEquals("event.error.notFound", assertThrows(BetValidationException.class,
			() -> events.settle(999_999L, 1L)).messageKey());
		assertEquals("event.error.notFound", assertThrows(BetValidationException.class,
			() -> events.cancel(999_999L)).messageKey());

		BetEvent draft = events.create(new EventService.CreateRequest(GUILD, ADMIN, "Draft", "",
			PayoutMode.PARIMUTUEL, null, BigDecimal.ZERO, null, EventService.drafts("A", "B"), false));
		assertEquals("event.error.onlyOpenCanClose", assertThrows(BetValidationException.class,
			() -> events.close(draft.getId())).messageKey());

		BetEvent open = parimutuelEvent("A", "B");
		assertEquals("event.error.onlyDraftCanOpen", assertThrows(BetValidationException.class,
			() -> events.open(open.getId())).messageKey());

		BetEvent other = parimutuelEvent("X", "Y");
		assertEquals("event.error.optionNotFound", assertThrows(BetValidationException.class,
			() -> events.settle(open.getId(), 999_999L)).messageKey());
		assertEquals("event.error.optionNotFound", assertThrows(BetValidationException.class,
			() -> events.settle(open.getId(), optionId(other, 0))).messageKey());

		events.close(open.getId());
		assertEquals("event.error.onlyDraftCanOpen", assertThrows(BetValidationException.class,
			() -> events.open(open.getId())).messageKey());
		assertEquals("event.error.onlyOpenCanClose", assertThrows(BetValidationException.class,
			() -> events.close(open.getId())).messageKey());

		events.settle(open.getId(), optionId(open, 0));
		assertEquals("event.error.onlyDraftCanOpen", assertThrows(BetValidationException.class,
			() -> events.open(open.getId())).messageKey());
		assertEquals("event.error.onlyOpenCanClose", assertThrows(BetValidationException.class,
			() -> events.close(open.getId())).messageKey());
		assertEquals("event.error.alreadyFinal", assertThrows(BetValidationException.class,
			() -> events.cancel(open.getId())).messageKey());

		BetEvent cancelled = parimutuelEvent("A", "B");
		events.cancel(cancelled.getId());
		assertEquals("event.error.onlyDraftCanOpen", assertThrows(BetValidationException.class,
			() -> events.open(cancelled.getId())).messageKey());
		assertEquals("event.error.onlyOpenCanClose", assertThrows(BetValidationException.class,
			() -> events.close(cancelled.getId())).messageKey());
		assertEquals("event.error.alreadyFinal", assertThrows(BetValidationException.class,
			() -> events.cancel(cancelled.getId())).messageKey());
	}

	@Test
	void placingBetsRejectsSettledCancelledUnknownEventsAndInvalidAmounts() {
		assertEquals("bet.error.eventNotFound", assertThrows(BetValidationException.class,
			() -> bets.place(GUILD, ALICE, "Alice", 999_999L, 1L, new BigDecimal("10"))).messageKey());

		BetEvent settled = parimutuelEvent("A", "B");
		events.settle(settled.getId(), optionId(settled, 0));
		assertEquals("bet.error.notOpen", assertThrows(BetValidationException.class,
			() -> bets.place(GUILD, ALICE, "Alice", settled.getId(), optionId(settled, 0),
				new BigDecimal("10"))).messageKey());

		BetEvent cancelled = parimutuelEvent("A", "B");
		events.cancel(cancelled.getId());
		assertEquals("bet.error.notOpen", assertThrows(BetValidationException.class,
			() -> bets.place(GUILD, ALICE, "Alice", cancelled.getId(), optionId(cancelled, 0),
				new BigDecimal("10"))).messageKey());

		BetEvent open = parimutuelEvent("A", "B");
		assertEquals("bet.error.amountPositive", assertThrows(BetValidationException.class,
			() -> bets.place(GUILD, ALICE, "Alice", open.getId(), optionId(open, 0), null)).messageKey());
		assertEquals("bet.error.amountPositive", assertThrows(BetValidationException.class,
			() -> bets.place(GUILD, ALICE, "Alice", open.getId(), optionId(open, 0),
				new BigDecimal("0.004"))).messageKey());
		assertEquals("bet.error.optionNotFound", assertThrows(BetValidationException.class,
			() -> bets.place(GUILD, ALICE, "Alice", open.getId(), 999_999L, new BigDecimal("10"))).messageKey());
	}

	@Test
	void betLimitsAreInclusiveAtBoundariesAndZeroDisablesLimits() {
		GuildConfig config = new GuildConfig();
		config.setGuildId(GUILD);
		config.setMinBet(new BigDecimal("5.00"));
		config.setMaxBet(new BigDecimal("50.00"));
		guildConfigRepository.save(config);

		BetEvent event = parimutuelEvent("A", "B");
		BetService.PlacedBet atMin = bets.place(GUILD, ALICE, "Alice", event.getId(), optionId(event, 0),
			new BigDecimal("5.00"));
		BetService.PlacedBet atMax = bets.place(GUILD, ALICE, "Alice", event.getId(), optionId(event, 0),
			new BigDecimal("50.00"));
		assertEquals(new BigDecimal("95.00"), atMin.balanceAfter());
		assertEquals(new BigDecimal("45.00"), atMax.balanceAfter());

		// Zero min and max allows tiny 0.01 bets and betting the entire remaining wallet balance.
		config.setMinBet(BigDecimal.ZERO);
		config.setMaxBet(BigDecimal.ZERO);
		guildConfigRepository.save(config);

		BetService.PlacedBet penny = bets.place(GUILD, BOB, "Bob", event.getId(), optionId(event, 1),
			new BigDecimal("0.01"));
		BetService.PlacedBet allIn = bets.place(GUILD, BOB, "Bob", event.getId(), optionId(event, 1),
			new BigDecimal("99.99"));
		assertEquals(new BigDecimal("99.99"), penny.balanceAfter());
		assertEquals(new BigDecimal("0.00"), allIn.balanceAfter());
	}

	@Test
	void closedEventCanBeSettledOrCancelledAndDraftCanBeCancelled() {
		BetEvent toSettle = parimutuelEvent("A", "B");
		bets.place(GUILD, ALICE, "Alice", toSettle.getId(), optionId(toSettle, 0), new BigDecimal("25"));
		bets.place(GUILD, BOB, "Bob", toSettle.getId(), optionId(toSettle, 1), new BigDecimal("25"));
		events.close(toSettle.getId());

		EventService.SettlementReport settled = events.settle(toSettle.getId(), optionId(toSettle, 0));
		assertEquals(new BigDecimal("50.00"), settled.totalPaid());
		assertEquals(new BigDecimal("125.00"), balance(ALICE));
		assertEquals(new BigDecimal("75.00"), balance(BOB));

		BetEvent toCancel = parimutuelEvent("A", "B");
		bets.place(GUILD, CAROL, "Carol", toCancel.getId(), optionId(toCancel, 0), new BigDecimal("40"));
		events.close(toCancel.getId());
		EventService.SettlementReport cancelled = events.cancel(toCancel.getId());
		assertEquals("settle.result.cancelled", cancelled.outcomeKey());
		assertEquals(new BigDecimal("100.00"), balance(CAROL));

		BetEvent draft = events.create(new EventService.CreateRequest(GUILD, ADMIN, "Draft", "",
			PayoutMode.PARIMUTUEL, null, BigDecimal.ZERO, null, EventService.drafts("A", "B"), false));
		EventService.SettlementReport cancelledDraft = events.cancel(draft.getId());
		assertEquals(EventStatus.CANCELLED, eventRepository.findById(draft.getId()).orElseThrow().getStatus());
		assertEquals(0, cancelledDraft.loserCount());
	}

	@Test
	void multipleBetsAndHedgingBySameUserSettleAndRecordLedgerEntriesProperly() {
		BetEvent event = events.create(new EventService.CreateRequest(GUILD, ADMIN, "Hedged", "",
			PayoutMode.PARIMUTUEL, null, BigDecimal.ZERO, null, EventService.drafts("A", "B"), true));
		long optionA = optionId(event, 0);
		long optionB = optionId(event, 1);

		bets.place(GUILD, ALICE, "Alice", event.getId(), optionA, new BigDecimal("20"));
		bets.place(GUILD, ALICE, "Alice", event.getId(), optionA, new BigDecimal("10"));
		bets.place(GUILD, ALICE, "Alice", event.getId(), optionB, new BigDecimal("10"));
		bets.place(GUILD, BOB, "Bob", event.getId(), optionB, new BigDecimal("60"));

		EventService.SettlementReport report = events.settle(event.getId(), optionA);

		assertEquals(2, report.winnerCount());
		assertEquals(2, report.loserCount());
		assertEquals(new BigDecimal("100.00"), report.totalPaid());
		// Alice started with 100, staked 40, won 100 -> 160
		assertEquals(new BigDecimal("160.00"), balance(ALICE));
		assertEquals(new BigDecimal("40.00"), balance(BOB));

		List<Bet> aliceBets = bets.betsOf(GUILD, ALICE, event.getId());
		assertEquals(3, aliceBets.size());
		assertEquals(2, aliceBets.stream().filter(b -> b.getStatus() == BetStatus.WON).count());
		assertEquals(1, aliceBets.stream().filter(b -> b.getStatus() == BetStatus.LOST).count());

		List<LedgerEntry> aliceLedger = ledgerRepository.findByGuildIdAndUserIdOrderByCreatedAtDescIdDesc(
			GUILD, ALICE, PageRequest.of(0, 10));
		assertThat(aliceLedger)
			.extracting(entry -> entry.getReason())
			.contains(LedgerReason.STARTING_BALANCE, LedgerReason.BET_PLACED, LedgerReason.BET_PAYOUT);
	}

	@Test
	void tinyParimutuelWinnersRoundingToZeroCentsSettleWithoutWalletCreditError() {
		GuildConfig config = new GuildConfig();
		config.setGuildId(GUILD);
		config.setMinBet(new BigDecimal("0.01"));
		guildConfigRepository.save(config);

		BetEvent event = events.create(new EventService.CreateRequest(GUILD, ADMIN, "Tiny Rake", "",
			PayoutMode.PARIMUTUEL, null, new BigDecimal("50"), null, EventService.drafts("A", "B"), true));
		long optionA = optionId(event, 0);

		bets.place(GUILD, ALICE, "Alice", event.getId(), optionA, new BigDecimal("0.01"));
		bets.place(GUILD, BOB, "Bob", event.getId(), optionA, new BigDecimal("0.01"));
		bets.place(GUILD, CAROL, "Carol", event.getId(), optionA, new BigDecimal("0.01"));

		// Total pool 0.03, 50% rake = floor(0.015) = 0.01, net = 0.02 -> two get 0.01, one gets 0.00
		EventService.SettlementReport report = events.settle(event.getId(), optionA);

		assertEquals(3, report.winnerCount());
		assertEquals(new BigDecimal("0.02"), report.totalPaid());
		assertEquals(new BigDecimal("0.01"), report.rakeCollected());
		assertEquals(new BigDecimal("0.01"), balance(WalletService.HOUSE_USER_ID));
		assertThat(bets.betsOfEvent(event.getId())).allSatisfy(bet -> {
			assertEquals(BetStatus.WON, bet.getStatus());
			assertNotNull(bet.getSettledAt());
		});
		assertTrue(bets.betsOfEvent(event.getId()).stream()
			.anyMatch(bet -> bet.getPayout().compareTo(BigDecimal.ZERO) == 0));
	}

	@Test
	void fixedOddsFreezesOddsAcrossDbEditsAndRefundsWhenZeroWinners() {
		BetEvent event = fixedOddsEvent();
		long red = optionId(event, 0);

		bets.place(GUILD, ALICE, "Alice", event.getId(), red, new BigDecimal("10"));

		// Mutate option odds directly in DB; placed bet must retain frozen 2.00 odds.
		BetOption redOption = betOptionRepository.findById(red).orElseThrow();
		redOption.setFixedOdds(new BigDecimal("9.00"));
		betOptionRepository.save(redOption);

		EventService.SettlementReport paid = events.settle(event.getId(), red);
		assertEquals(new BigDecimal("20.00"), paid.totalPaid());
		assertEquals(new BigDecimal("110.00"), balance(ALICE));

		// Second fixed-odds event where nobody backed the winning option -> refund path.
		BetEvent refundEvent = fixedOddsEvent();
		bets.place(GUILD, BOB, "Bob", refundEvent.getId(), optionId(refundEvent, 0), new BigDecimal("25"));

		EventService.SettlementReport refunded = events.settle(refundEvent.getId(), optionId(refundEvent, 1));
		assertTrue(refunded.refundedInstead());
		assertEquals("settle.result.refundedNoWinners", refunded.outcomeKey());
		assertEquals(new BigDecimal("100.00"), balance(BOB));
		assertEquals(BetStatus.REFUNDED, bets.betsOfEvent(refundEvent.getId()).get(0).getStatus());

		// Third fixed-odds event with zero bets -> noBets outcome.
		BetEvent emptyEvent = fixedOddsEvent();
		EventService.SettlementReport noBets = events.settle(emptyEvent.getId(), optionId(emptyEvent, 0));
		assertEquals("settle.result.noBets", noBets.outcomeKey());
		assertFalse(noBets.refundedInstead());
	}

	@Test
	void eventQueryServiceAndBetServiceQueriesCoverOpenCountsRakeAndRefundExclusion() {
		BetEvent openWithRake = events.create(new EventService.CreateRequest(GUILD, ADMIN, "Raked", "",
			PayoutMode.PARIMUTUEL, null, new BigDecimal("10"), null, EventService.drafts("A", "B"), true));
		BetEvent emptyOpen = parimutuelEvent("C", "D");
		BetEvent otherGuildEvent = events.create(new EventService.CreateRequest(GUILD + 1, ADMIN, "Other", "",
			PayoutMode.PARIMUTUEL, null, BigDecimal.ZERO, null, EventService.drafts("X", "Y"), true));

		bets.place(GUILD, ALICE, "Alice", openWithRake.getId(), optionId(openWithRake, 0), new BigDecimal("25"));
		bets.place(GUILD, BOB, "Bob", openWithRake.getId(), optionId(openWithRake, 1), new BigDecimal("75"));

		assertEquals(2L, queries.openEventCount(GUILD));
		assertEquals(2, queries.openEvents(GUILD).size());
		assertEquals(2, queries.listByGuild(GUILD).size());
		assertEquals(3, queries.listAll().size());
		assertTrue(queries.find(otherGuildEvent.getId()).isPresent());
		assertTrue(events.find(otherGuildEvent.getId()).isPresent());

		assertEquals(2L, bets.betCount(openWithRake.getId()));
		assertEquals(2, bets.placedBetsOfEvent(openWithRake.getId()).size());
		assertTrue(bets.find(bets.betsOfEvent(openWithRake.getId()).get(0).getId()).isPresent());

		// Net pool is 90.00 -> implied odds: 90/25 = 3.60, 90/75 = 1.20
		EventQueryService.EventView rakedView = queries.view(openWithRake.getId()).orElseThrow();
		assertEquals(new BigDecimal("3.60"), rakedView.options().get(0).impliedOdds());
		assertEquals(new BigDecimal("1.20"), rakedView.options().get(1).impliedOdds());

		// Empty parimutuel event has 0.00 implied odds
		EventQueryService.EventView emptyView = queries.view(emptyOpen.getId()).orElseThrow();
		assertEquals(new BigDecimal("0.00"), emptyView.options().get(0).impliedOdds());

		// Settling retains WON/LOST stakes in view; cancelling excludes REFUNDED stakes from view.
		events.settle(openWithRake.getId(), optionId(openWithRake, 0));
		assertEquals(new BigDecimal("100.00"), queries.view(openWithRake.getId()).orElseThrow().totalPool());
		assertTrue(bets.placedBetsOfEvent(openWithRake.getId()).isEmpty());

		bets.place(GUILD, CAROL, "Carol", emptyOpen.getId(), optionId(emptyOpen, 0), new BigDecimal("15"));
		events.cancel(emptyOpen.getId());
		EventQueryService.EventView cancelledView = queries.view(emptyOpen.getId()).orElseThrow();
		assertEquals(new BigDecimal("0.00"), cancelledView.totalPool());
		assertEquals(0L, cancelledView.betCount());

		assertEquals(new BigDecimal("1.00"), queries.minBet(GUILD));
		assertEquals(new BigDecimal("0.00"), queries.maxBet(GUILD));
	}

	@Test
	void closeExpiredClosesMultipleExpiredOpenEventsAndSkipsDraftAndFutureEvents() {
		BetEvent future = events.create(new EventService.CreateRequest(GUILD, ADMIN, "Future", "",
			PayoutMode.PARIMUTUEL, Instant.now().plusSeconds(3600), BigDecimal.ZERO, null,
			EventService.drafts("A", "B"), true));
		BetEvent draft = events.create(new EventService.CreateRequest(GUILD, ADMIN, "Draft", "",
			PayoutMode.PARIMUTUEL, Instant.now().plusSeconds(3600), BigDecimal.ZERO, null,
			EventService.drafts("A", "B"), false));
		BetEvent draftStored = eventRepository.findById(draft.getId()).orElseThrow();
		draftStored.setClosesAt(Instant.now().minusSeconds(10));
		eventRepository.save(draftStored);

		BetEvent expiredOne = parimutuelEvent("A", "B");
		BetEvent expiredTwo = parimutuelEvent("C", "D");
		backdateClosingTime(expiredOne);
		backdateClosingTime(expiredTwo);

		List<Long> closedIds = new ArrayList<>(events.closeExpired());

		assertThat(closedIds).containsExactlyInAnyOrder(expiredOne.getId(), expiredTwo.getId());
		assertEquals(EventStatus.OPEN, eventRepository.findById(future.getId()).orElseThrow().getStatus());
		assertEquals(EventStatus.DRAFT, eventRepository.findById(draft.getId()).orElseThrow().getStatus());
		assertEquals(EventStatus.CLOSED, eventRepository.findById(expiredOne.getId()).orElseThrow().getStatus());
		assertEquals(EventStatus.CLOSED, eventRepository.findById(expiredTwo.getId()).orElseThrow().getStatus());
	}
}
