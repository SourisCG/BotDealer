/*
 * BotDealer - Copyright (C) 2026 Sebastián García - GPL-3.0 (see LICENSE).
 */
package souris.botdealer.service.economy;

import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Proxy;
import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.Callable;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.transaction.support.TransactionTemplate;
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

import static org.assertj.core.api.Assertions.assertThat;

@SpringBootTest
class WalletServiceConcurrencyTest {

	private static final long GUILD = 222_333_444L;
	private static final long USER = 888_000_111L;

	@Autowired
	private WalletService wallets;
	@Autowired
	private GuildConfigService guildConfig;
	@Autowired
	private LedgerService ledgerService;
	@Autowired
	private TransactionTemplate transactions;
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
	void fourConcurrentDepositsOnExistingWalletAllSucceedAndPreserveLedgerSum() throws Exception {
		wallets.getOrCreate(GUILD, USER, "Ada");
		int threads = 4;
		CyclicBarrier barrier = new CyclicBarrier(threads);
		ExecutorService pool = Executors.newFixedThreadPool(threads);
		try {
			List<Future<Wallet>> futures = new ArrayList<>();
			for (int i = 0; i < threads; i++) {
				BigDecimal amount = new BigDecimal("10.00");
				futures.add(pool.submit(() -> {
					barrier.await(5, TimeUnit.SECONDS);
					return wallets.deposit(GUILD, USER, "Ada", amount, LedgerReason.ADMIN_GRANT, null, 1L);
				}));
			}
			for (Future<Wallet> future : futures) {
				future.get(15, TimeUnit.SECONDS);
			}

			Wallet stored = wallets.find(GUILD, USER).orElseThrow();
			assertThat(stored.getBalance()).isEqualByComparingTo("140.00");

			List<LedgerEntry> entries = ledgerService.history(GUILD, USER, 20);
			assertThat(entries).hasSize(5);
			BigDecimal sum = entries.stream().map(entry -> entry.getDelta())
				.reduce(BigDecimal.ZERO, (left, right) -> left.add(right));
			assertThat(sum).isEqualByComparingTo("140.00");
		} finally {
			pool.shutdownNow();
		}
	}

	@Test
	void concurrentDepositsAndWithdrawalsOnExistingWalletRemainConsistent() throws Exception {
		wallets.getOrCreate(GUILD, USER, "Ada");
		int threads = 4;
		CyclicBarrier barrier = new CyclicBarrier(threads);
		ExecutorService pool = Executors.newFixedThreadPool(threads);
		try {
			List<Future<Wallet>> futures = List.of(
				pool.submit(() -> {
					barrier.await(5, TimeUnit.SECONDS);
					return wallets.deposit(GUILD, USER, "Ada", new BigDecimal("25.00"),
						LedgerReason.ADMIN_GRANT, null, 1L);
				}),
				pool.submit(() -> {
					barrier.await(5, TimeUnit.SECONDS);
					return wallets.deposit(GUILD, USER, "Ada", new BigDecimal("25.00"),
						LedgerReason.ADMIN_GRANT, null, 1L);
				}),
				pool.submit(() -> {
					barrier.await(5, TimeUnit.SECONDS);
					return wallets.withdraw(GUILD, USER, "Ada", new BigDecimal("10.00"),
						LedgerReason.BET_PLACED, 1L, null);
				}),
				pool.submit(() -> {
					barrier.await(5, TimeUnit.SECONDS);
					return wallets.withdraw(GUILD, USER, "Ada", new BigDecimal("10.00"),
						LedgerReason.BET_PLACED, 2L, null);
				}));

			for (Future<Wallet> future : futures) {
				future.get(15, TimeUnit.SECONDS);
			}

			assertThat(wallets.find(GUILD, USER).orElseThrow().getBalance())
				.isEqualByComparingTo("130.00");
			assertThat(ledgerService.history(GUILD, USER, 20)).hasSize(5);
		} finally {
			pool.shutdownNow();
		}
	}

	@Test
	void concurrentWithdrawalsNeverOverdrawBalance() throws Exception {
		wallets.getOrCreate(GUILD, USER, "Ada");
		int threads = 4;
		CyclicBarrier barrier = new CyclicBarrier(threads);
		ExecutorService pool = Executors.newFixedThreadPool(threads);
		try {
			Callable<Wallet> withdrawForty = () -> {
				barrier.await(5, TimeUnit.SECONDS);
				return wallets.withdraw(GUILD, USER, "Ada", new BigDecimal("40.00"),
					LedgerReason.BET_PLACED, null, null);
			};

			List<Future<Wallet>> futures = new ArrayList<>();
			for (int i = 0; i < threads; i++) {
				futures.add(pool.submit(withdrawForty));
			}

			int succeeded = 0;
			int rejected = 0;
			for (Future<Wallet> future : futures) {
				try {
					future.get(15, TimeUnit.SECONDS);
					succeeded++;
				} catch (ExecutionException e) {
					if (e.getCause() instanceof InsufficientFundsException) {
						rejected++;
					} else {
						throw e;
					}
				}
			}

			assertThat(succeeded).isEqualTo(2);
			assertThat(rejected).isEqualTo(2);
			assertThat(wallets.find(GUILD, USER).orElseThrow().getBalance())
				.isEqualByComparingTo("20.00");
			assertThat(ledgerService.history(GUILD, USER, 20)).hasSize(3);
		} finally {
			pool.shutdownNow();
		}
	}

	@Test
	void concurrentFirstGetOrCreateRecoversFromUniqueConstraintCollision() throws Exception {
		WalletRepository racingProxy = barrierOnFirstTwoEmptyLookups();
		WalletService proxiedWallets = new WalletService(racingProxy, guildConfig, ledgerService, transactions);

		ExecutorService pool = Executors.newFixedThreadPool(2);
		try {
			Future<Wallet> f1 = pool.submit(() -> proxiedWallets.getOrCreate(GUILD, USER, "Ada"));
			Future<Wallet> f2 = pool.submit(() -> proxiedWallets.getOrCreate(GUILD, USER, "Ada"));

			Wallet w1 = f1.get(15, TimeUnit.SECONDS);
			Wallet w2 = f2.get(15, TimeUnit.SECONDS);

			assertThat(w1.getBalance()).isEqualByComparingTo("100.00");
			assertThat(w2.getBalance()).isEqualByComparingTo("100.00");
			assertThat(walletRepository.count()).isEqualTo(1L);
			assertThat(ledgerService.history(GUILD, USER, 10)).hasSize(1);
		} finally {
			pool.shutdownNow();
		}
	}

	@Test
	void concurrentFirstDailyClaimRecoversFromUniqueConstraintCollisionAndPaysOnce() throws Exception {
		WalletRepository racingProxy = barrierOnFirstTwoEmptyLookups();
		WalletService proxiedWallets = new WalletService(racingProxy, guildConfig, ledgerService, transactions);
		DailyRewardService proxiedDaily = new DailyRewardService(proxiedWallets, guildConfig);

		ExecutorService pool = Executors.newFixedThreadPool(2);
		try {
			Future<DailyRewardService.ClaimResult> f1 = pool.submit(() -> proxiedDaily.claim(GUILD, USER, "Ada"));
			Future<DailyRewardService.ClaimResult> f2 = pool.submit(() -> proxiedDaily.claim(GUILD, USER, "Ada"));

			List<DailyRewardService.ClaimResult> results = List.of(
				f1.get(15, TimeUnit.SECONDS),
				f2.get(15, TimeUnit.SECONDS));

			long claimedCount = results.stream().filter(result -> result.claimed()).count();
			long cooldownCount = results.stream()
				.filter(r -> r.status() == DailyRewardService.ClaimResult.Status.ON_COOLDOWN)
				.count();

			assertThat(claimedCount).isEqualTo(1L);
			assertThat(cooldownCount).isEqualTo(1L);
			assertThat(wallets.find(GUILD, USER).orElseThrow().getBalance()).isEqualByComparingTo("125.00");
			assertThat(ledgerService.history(GUILD, USER, 10)).hasSize(2);
		} finally {
			pool.shutdownNow();
		}
	}

	@Test
	void eightConcurrentDepositsOnExistingWalletAllCompleteWithoutConflictFailure() throws Exception {
		wallets.getOrCreate(GUILD, USER, "Ada");
		int threads = 8;
		CyclicBarrier barrier = new CyclicBarrier(threads);
		ExecutorService pool = Executors.newFixedThreadPool(threads);
		try {
			List<Future<Wallet>> futures = new ArrayList<>();
			for (int i = 0; i < threads; i++) {
				futures.add(pool.submit(() -> {
					barrier.await(5, TimeUnit.SECONDS);
					return wallets.deposit(GUILD, USER, "Ada", new BigDecimal("5.00"),
						LedgerReason.ADMIN_GRANT, null, 1L);
				}));
			}
			for (Future<Wallet> future : futures) {
				future.get(20, TimeUnit.SECONDS);
			}

			assertThat(wallets.find(GUILD, USER).orElseThrow().getBalance())
				.isEqualByComparingTo("140.00");
			assertThat(ledgerService.history(GUILD, USER, 20)).hasSize(9);
		} finally {
			pool.shutdownNow();
		}
	}

	@Test
	void eightConcurrentDailyClaimsOnExistingWalletAllReturnCleanlyWithSinglePayout() throws Exception {
		wallets.getOrCreate(GUILD, USER, "Ada");
		DailyRewardService daily = new DailyRewardService(wallets, guildConfig);
		int threads = 8;
		CyclicBarrier barrier = new CyclicBarrier(threads);
		ExecutorService pool = Executors.newFixedThreadPool(threads);
		try {
			List<Future<DailyRewardService.ClaimResult>> futures = new ArrayList<>();
			for (int i = 0; i < threads; i++) {
				futures.add(pool.submit(() -> {
					barrier.await(5, TimeUnit.SECONDS);
					return daily.claim(GUILD, USER, "Ada");
				}));
			}
			List<DailyRewardService.ClaimResult> results = new ArrayList<>();
			for (Future<DailyRewardService.ClaimResult> future : futures) {
				results.add(future.get(20, TimeUnit.SECONDS));
			}

			assertThat(results.stream().filter(result -> result.claimed()).count()).isEqualTo(1L);
			assertThat(results.stream()
				.filter(r -> r.status() == DailyRewardService.ClaimResult.Status.ON_COOLDOWN).count())
				.isEqualTo(7L);
			assertThat(wallets.find(GUILD, USER).orElseThrow().getBalance()).isEqualByComparingTo("125.00");
			assertThat(ledgerService.history(GUILD, USER, 20)).hasSize(2);
		} finally {
			pool.shutdownNow();
		}
	}

	private WalletRepository barrierOnFirstTwoEmptyLookups() {
		CyclicBarrier barrier = new CyclicBarrier(2);
		AtomicInteger emptyLookups = new AtomicInteger(0);
		return (WalletRepository) Proxy.newProxyInstance(
			WalletRepository.class.getClassLoader(),
			new Class<?>[]{WalletRepository.class},
			(proxy, method, args) -> {
				Object result;
				try {
					result = method.invoke(walletRepository, args);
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
				if ("findByGuildIdAndUserId".equals(method.getName())
						&& result instanceof Optional<?> opt
						&& opt.isEmpty()
						&& emptyLookups.incrementAndGet() <= 2) {
					barrier.await(5, TimeUnit.SECONDS);
				}
				return result;
			});
	}
}
