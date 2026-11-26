/*
 * BotDealer - Copyright (C) 2026 Sebastián García - GPL-3.0 (see LICENSE).
 */
package souris.botdealer.service.betting;

import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Proxy;
import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.Callable;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.data.domain.PageRequest;
import org.springframework.transaction.support.TransactionTemplate;
import souris.botdealer.domain.Bet;
import souris.botdealer.domain.BetEvent;
import souris.botdealer.domain.EventStatus;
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
import souris.botdealer.service.economy.GuildConfigService;
import souris.botdealer.service.economy.InsufficientFundsException;
import souris.botdealer.service.economy.WalletService;
import souris.botdealer.settings.AppSettingKey;
import souris.botdealer.settings.AppSettingsService;

import static org.assertj.core.api.Assertions.assertThat;

@SpringBootTest
class BettingConcurrencyTest {

	private static final long GUILD = 777_000_111L;
	private static final long ALICE = 7_000_001L;
	private static final long BOB = 7_000_002L;
	private static final long ADMIN = 7_000_999L;

	@Autowired
	private EventService events;
	@Autowired
	private BetService bets;
	@Autowired
	private WalletService wallets;
	@Autowired
	private GuildConfigService guildConfig;
	@Autowired
	private AppSettingsService appSettings;
	@Autowired
	private TransactionTemplate transactions;
	@Autowired
	private BetEventRepository eventRepository;
	@Autowired
	private BetOptionRepository betOptionRepository;
	@Autowired
	private BetRepository betRepository;
	@Autowired
	private WalletRepository walletRepository;
	@Autowired
	private LedgerEntryRepository ledgerRepository;
	@Autowired
	private GuildConfigRepository guildConfigRepository;
	@Autowired
	private AppSettingRepository appSettingRepository;

	@BeforeEach
	void cleanSlate() {
		clearAll();
		appSettings.set(AppSettingKey.DAILY_AMOUNT, "0");
	}

	@AfterEach
	void clearAll() {
		ledgerRepository.deleteAllInBatch();
		betRepository.deleteAllInBatch();
		betOptionRepository.deleteAllInBatch();
		eventRepository.deleteAllInBatch();
		walletRepository.deleteAllInBatch();
		guildConfigRepository.deleteAllInBatch();
		appSettingRepository.deleteAllInBatch();
	}

	private BetEvent openParimutuelEvent() {
		return events.create(new EventService.CreateRequest(GUILD, ADMIN, "Concurrent Match", "",
			PayoutMode.PARIMUTUEL, null, BigDecimal.ZERO, null, EventService.drafts("A", "B"), true));
	}

	@Test
	void concurrentBetsFromSameWalletPreventDoubleSpend() throws Exception {
		wallets.getOrCreate(GUILD, ALICE, "Alice");
		BetEvent event = openParimutuelEvent();
		long optionA = event.getOptions().get(0).getId();

		CyclicBarrier barrier = new CyclicBarrier(2);
		ExecutorService pool = Executors.newFixedThreadPool(2);
		try {
			Callable<BetService.PlacedBet> placeSixty = () -> {
				barrier.await(5, TimeUnit.SECONDS);
				return bets.place(GUILD, ALICE, "Alice", event.getId(), optionA, new BigDecimal("60.00"));
			};

			Future<BetService.PlacedBet> f1 = pool.submit(placeSixty);
			Future<BetService.PlacedBet> f2 = pool.submit(placeSixty);

			int successes = 0;
			int insufficientFunds = 0;
			for (Future<BetService.PlacedBet> future : List.of(f1, f2)) {
				try {
					future.get(10, TimeUnit.SECONDS);
					successes++;
				} catch (ExecutionException e) {
					if (e.getCause() instanceof InsufficientFundsException) {
						insufficientFunds++;
					} else {
						throw e;
					}
				}
			}

			assertThat(successes).isEqualTo(1);
			assertThat(insufficientFunds).isEqualTo(1);
			assertThat(wallets.find(GUILD, ALICE).orElseThrow().getBalance())
				.isEqualByComparingTo("40.00");
			assertThat(bets.betCount(event.getId())).isEqualTo(1L);
		} finally {
			pool.shutdownNow();
		}
	}

	@Test
	void concurrentAffordableBetsFromSameWalletRetryCleanlyAndKeepLedgerAccurate() throws Exception {
		wallets.getOrCreate(GUILD, ALICE, "Alice");
		BetEvent event = openParimutuelEvent();
		long optionA = event.getOptions().get(0).getId();
		long optionB = event.getOptions().get(1).getId();

		CyclicBarrier barrier = new CyclicBarrier(2);
		ExecutorService pool = Executors.newFixedThreadPool(2);
		try {
			Future<BetService.PlacedBet> f1 = pool.submit(() -> {
				barrier.await(5, TimeUnit.SECONDS);
				return bets.place(GUILD, ALICE, "Alice", event.getId(), optionA, new BigDecimal("40.00"));
			});
			Future<BetService.PlacedBet> f2 = pool.submit(() -> {
				barrier.await(5, TimeUnit.SECONDS);
				return bets.place(GUILD, ALICE, "Alice", event.getId(), optionB, new BigDecimal("40.00"));
			});

			f1.get(10, TimeUnit.SECONDS);
			f2.get(10, TimeUnit.SECONDS);

			assertThat(wallets.find(GUILD, ALICE).orElseThrow().getBalance())
				.isEqualByComparingTo("20.00");
			assertThat(bets.betCount(event.getId())).isEqualTo(2L);

			List<LedgerEntry> entries = ledgerRepository.findByGuildIdAndUserIdOrderByCreatedAtDescIdDesc(
				GUILD, ALICE, PageRequest.of(0, 10));
			assertThat(entries).hasSize(3);
			BigDecimal deltaSum = entries.stream().map(entry -> entry.getDelta())
				.reduce(BigDecimal.ZERO, (left, right) -> left.add(right));
			assertThat(deltaSum).isEqualByComparingTo("20.00");
			assertThat(entries.get(0).getReason()).isEqualTo(LedgerReason.BET_PLACED);
			assertThat(entries.get(0).getBalanceAfter()).isEqualByComparingTo("20.00");
		} finally {
			pool.shutdownNow();
		}
	}

	@Test
	void concurrentBetsFromDifferentUsersAllEnterPoolAndSettleCleanly() throws Exception {
		int users = 4;
		for (int i = 1; i <= users; i++) {
			wallets.getOrCreate(GUILD, ALICE + i, "User" + i);
		}
		BetEvent event = openParimutuelEvent();
		long optionA = event.getOptions().get(0).getId();
		long optionB = event.getOptions().get(1).getId();

		CyclicBarrier barrier = new CyclicBarrier(users);
		ExecutorService pool = Executors.newFixedThreadPool(users);
		try {
			List<Future<BetService.PlacedBet>> futures = new ArrayList<>();
			for (int i = 1; i <= users; i++) {
				long userId = ALICE + i;
				long opt = (i % 2 == 0) ? optionA : optionB;
				futures.add(pool.submit(() -> {
					barrier.await(5, TimeUnit.SECONDS);
					return bets.place(GUILD, userId, "User" + userId, event.getId(), opt, new BigDecimal("25.00"));
				}));
			}
			for (Future<BetService.PlacedBet> future : futures) {
				future.get(10, TimeUnit.SECONDS);
			}

			EventService.SettlementReport report = events.settle(event.getId(), optionA);
			assertThat(report.totalPool()).isEqualByComparingTo("100.00");
			assertThat(report.totalPaid()).isEqualByComparingTo("100.00");
			assertThat(report.winnerCount()).isEqualTo(2);
			assertThat(report.loserCount()).isEqualTo(2);
			assertThat(bets.placedBetsOfEvent(event.getId())).isEmpty();
		} finally {
			pool.shutdownNow();
		}
	}

	@Test
	void concurrentPlacementAndSettlementNeverLeavesOrphanPlacedBetsOrLostFunds() throws Exception {
		wallets.getOrCreate(GUILD, ALICE, "Alice");
		wallets.getOrCreate(GUILD, BOB, "Bob");

		BetEvent event = openParimutuelEvent();
		long optionA = event.getOptions().get(0).getId();
		long optionB = event.getOptions().get(1).getId();
		bets.place(GUILD, BOB, "Bob", event.getId(), optionB, new BigDecimal("20.00"));

		CountDownLatch placerReadOpenEvent = new CountDownLatch(1);
		CountDownLatch settlerDone = new CountDownLatch(1);
		AtomicBoolean pausedOnce = new AtomicBoolean(false);

		BetOptionRepository optionProxy = pauseOnFirstFindById(placerReadOpenEvent, settlerDone, pausedOnce);
		BetService proxiedBetService = new BetService(betRepository, eventRepository, optionProxy,
			wallets, guildConfig, transactions);

		ExecutorService pool = Executors.newFixedThreadPool(2);
		try {
			Future<BetService.PlacedBet> placeFuture = pool.submit(() ->
				proxiedBetService.place(GUILD, ALICE, "Alice", event.getId(), optionA, new BigDecimal("30.00")));

			assertThat(placerReadOpenEvent.await(5, TimeUnit.SECONDS)).isTrue();

			Future<EventService.SettlementReport> settleFuture = pool.submit(() -> {
				try {
					return events.settle(event.getId(), optionA);
				} finally {
					settlerDone.countDown();
				}
			});

			BetValidationException rejected = null;
			try {
				placeFuture.get(10, TimeUnit.SECONDS);
			} catch (ExecutionException e) {
				if (e.getCause() instanceof BetValidationException validation) {
					rejected = validation;
				} else {
					throw e;
				}
			}
			settleFuture.get(10, TimeUnit.SECONDS);

			assertThat(eventRepository.findById(event.getId()).orElseThrow().getStatus())
				.isEqualTo(EventStatus.SETTLED);
			assertThat(bets.placedBetsOfEvent(event.getId()))
				.as("Settled event must never leave any bet stuck in PLACED status")
				.isEmpty();

			BigDecimal totalBalances = wallets.find(GUILD, ALICE).orElseThrow().getBalance()
				.add(wallets.find(GUILD, BOB).orElseThrow().getBalance());
			assertThat(totalBalances)
				.as("No money may vanish during concurrent placement and settlement")
				.isEqualByComparingTo("200.00");

			if (rejected != null) {
				assertThat(rejected.messageKey()).isEqualTo("bet.error.notOpen");
				assertThat(wallets.find(GUILD, ALICE).orElseThrow().getBalance())
					.isEqualByComparingTo("100.00");
			} else {
				List<Bet> aliceBets = bets.betsOf(GUILD, ALICE, event.getId());
				assertThat(aliceBets).hasSize(1);
				assertThat(aliceBets.get(0).getStatus().isResolved()).isTrue();
			}
		} finally {
			pool.shutdownNow();
		}
	}

	@Test
	void concurrentPlacementAndCancellationNeverLeavesUnrefundedPlacedBets() throws Exception {
		wallets.getOrCreate(GUILD, ALICE, "Alice");
		wallets.getOrCreate(GUILD, BOB, "Bob");

		BetEvent event = openParimutuelEvent();
		long optionA = event.getOptions().get(0).getId();
		long optionB = event.getOptions().get(1).getId();
		bets.place(GUILD, BOB, "Bob", event.getId(), optionB, new BigDecimal("20.00"));

		CountDownLatch placerReadOpenEvent = new CountDownLatch(1);
		CountDownLatch cancellerDone = new CountDownLatch(1);
		AtomicBoolean pausedOnce = new AtomicBoolean(false);

		BetOptionRepository optionProxy = pauseOnFirstFindById(placerReadOpenEvent, cancellerDone, pausedOnce);
		BetService proxiedBetService = new BetService(betRepository, eventRepository, optionProxy,
			wallets, guildConfig, transactions);

		ExecutorService pool = Executors.newFixedThreadPool(2);
		try {
			Future<BetService.PlacedBet> placeFuture = pool.submit(() ->
				proxiedBetService.place(GUILD, ALICE, "Alice", event.getId(), optionA, new BigDecimal("30.00")));

			assertThat(placerReadOpenEvent.await(5, TimeUnit.SECONDS)).isTrue();

			Future<EventService.SettlementReport> cancelFuture = pool.submit(() -> {
				try {
					return events.cancel(event.getId());
				} finally {
					cancellerDone.countDown();
				}
			});

			try {
				placeFuture.get(10, TimeUnit.SECONDS);
			} catch (ExecutionException e) {
				if (!(e.getCause() instanceof BetValidationException)) {
					throw e;
				}
			}
			cancelFuture.get(10, TimeUnit.SECONDS);

			assertThat(eventRepository.findById(event.getId()).orElseThrow().getStatus())
				.isEqualTo(EventStatus.CANCELLED);
			assertThat(bets.placedBetsOfEvent(event.getId()))
				.as("Cancelled event must never leave an unrefunded PLACED bet behind")
				.isEmpty();
			assertThat(wallets.find(GUILD, ALICE).orElseThrow().getBalance())
				.isEqualByComparingTo("100.00");
			assertThat(wallets.find(GUILD, BOB).orElseThrow().getBalance())
				.isEqualByComparingTo("100.00");
		} finally {
			pool.shutdownNow();
		}
	}

	private BetOptionRepository pauseOnFirstFindById(CountDownLatch reachedFindById,
			CountDownLatch releaseLatch, AtomicBoolean pausedOnce) {
		return (BetOptionRepository) Proxy.newProxyInstance(
			BetOptionRepository.class.getClassLoader(),
			new Class<?>[]{BetOptionRepository.class},
			(proxy, method, args) -> {
				Object result;
				try {
					result = method.invoke(betOptionRepository, args);
				} catch (InvocationTargetException e) {
					Throwable cause = e.getCause();
					if (cause instanceof RuntimeException runtime) {
						throw runtime;
					}
					if (cause instanceof Error error) {
						throw error;
					}
					throw new RuntimeException(cause);
				}
				if ("findById".equals(method.getName()) && pausedOnce.compareAndSet(false, true)) {
					reachedFindById.countDown();
					releaseLatch.await(2, TimeUnit.SECONDS);
				}
				return result;
			});
	}
}
