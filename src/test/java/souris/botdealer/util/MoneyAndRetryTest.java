/*
 * BotDealer - Copyright (C) 2026 Sebastián García - GPL-3.0 (see LICENSE).
 */
package souris.botdealer.util;

import java.math.BigDecimal;
import java.util.concurrent.atomic.AtomicInteger;

import jakarta.persistence.OptimisticLockException;
import org.junit.jupiter.api.Test;
import org.springframework.dao.OptimisticLockingFailureException;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class MoneyAndRetryTest {

	// ------------------------------------------------------------------ money

	@Test
	void normalizesUserInputHalfUp() {
		assertEquals(new BigDecimal("10.00"), Money.normalize(new BigDecimal("10")));
		assertEquals(new BigDecimal("10.01"), Money.normalize(new BigDecimal("10.005")));
		assertEquals(new BigDecimal("10.00"), Money.normalize(new BigDecimal("9.999")));
		assertEquals(Money.ZERO, Money.normalize(null));
	}

	@Test
	void floorsPayoutsSoRoundingNeverCreatesMoney() {
		assertEquals(new BigDecimal("0.33"), Money.floor(new BigDecimal("0.339")));
		assertEquals(new BigDecimal("0.33"), Money.floor(new BigDecimal("1").divide(new BigDecimal("3"), 10,
			java.math.RoundingMode.HALF_UP)));
		// DOWN truncates toward zero; payouts are always positive so it equals a floor there.
		assertEquals(new BigDecimal("-0.33"), Money.floor(new BigDecimal("-0.339")));
	}

	@Test
	void positivityChecks() {
		assertTrue(Money.isPositive(new BigDecimal("0.01")));
		assertFalse(Money.isPositive(BigDecimal.ZERO));
		assertFalse(Money.isPositive(null));
		assertTrue(Money.isZeroOrPositive(BigDecimal.ZERO));
		assertFalse(Money.isZeroOrPositive(new BigDecimal("-0.01")));
	}

	// ------------------------------------------------------------------ retry

	@Test
	void retriesUntilTheConflictDisappears() {
		int[] attempts = {0};

		String result = Retry.onConflict(4, () -> {
			attempts[0]++;
			if (attempts[0] < 3) {
				throw new OptimisticLockingFailureException("conflict");
			}
			return "ok";
		});

		assertEquals("ok", result);
		assertEquals(3, attempts[0]);
	}

	@Test
	void givesUpAfterTheConfiguredAttempts() {
		int[] attempts = {0};

		assertThrows(OptimisticLockingFailureException.class, () -> Retry.onConflict(3, () -> {
			attempts[0]++;
			throw new OptimisticLockingFailureException("always conflicting");
		}));

		assertEquals(3, attempts[0]);
	}

	@Test
	void doesNotRetryUnrelatedFailures() {
		int[] attempts = {0};

		assertThrows(IllegalStateException.class, () -> Retry.onConflict(4, () -> {
			attempts[0]++;
			throw new IllegalStateException("not a conflict");
		}));

		assertEquals(1, attempts[0]);
	}

	@Test
	void detectsConflictsWrappedInsideOtherExceptions() {
		assertTrue(Retry.isConflict(
			new RuntimeException("outer", new OptimisticLockingFailureException("inner"))));
		assertFalse(Retry.isConflict(new RuntimeException("plain")));
	}

	@Test
	void normalizesNegativeAndLargeAmountsAndFormatsPercentages() {
		assertEquals(new BigDecimal("-10.01"), Money.normalize(new BigDecimal("-10.005")));
		assertEquals(new BigDecimal("999999999999999999.01"),
			Money.normalize(new BigDecimal("999999999999999999.005")));
		assertEquals(Money.ZERO, Money.floor(null));

		assertEquals("0", Money.percent(null));
		assertEquals("0", Money.percent(new BigDecimal("0.00")));
		assertEquals("10", Money.percent(new BigDecimal("10.00")));
		assertEquals("2.5", Money.percent(new BigDecimal("2.50")));
		assertEquals("1000", Money.percent(new BigDecimal("1000.00")));
	}

	@Test
	void retriesJakartaOptimisticLockExceptionAndDeeplyWrappedCauses() {
		AtomicInteger attempts = new AtomicInteger();
		String value = Retry.onConflict(() -> {
			if (attempts.incrementAndGet() < 2) {
				throw new RuntimeException("outer", new IllegalStateException("mid", new OptimisticLockException()));
			}
			return "done";
		});

		assertEquals("done", value);
		assertEquals(2, attempts.get());
	}

	@Test
	void isConflictHandlesNullAndSelfReferentialCausesWithoutLooping() {
		assertFalse(Retry.isConflict(null));
		Throwable selfCycle = new Throwable("cycle") {
			@Override
			public synchronized Throwable getCause() {
				return this;
			}
		};
		assertFalse(Retry.isConflict(selfCycle));
	}

	@Test
	void singleAttemptAndNullResultsAndErrorsBehavePredictably() {
		AtomicInteger calls = new AtomicInteger();
		assertThrows(OptimisticLockingFailureException.class, () -> Retry.onConflict(1, () -> {
			calls.incrementAndGet();
			throw new OptimisticLockingFailureException("conflict");
		}));
		assertEquals(1, calls.get());

		assertNull(Retry.onConflict(2, () -> null));

		AtomicInteger errorCalls = new AtomicInteger();
		assertThrows(AssertionError.class, () -> Retry.onConflict(3, () -> {
			errorCalls.incrementAndGet();
			throw new AssertionError("fatal");
		}));
		assertEquals(1, errorCalls.get());
	}

	@Test
	void stopsRetryingAndPreservesInterruptFlagWhenInterruptedDuringBackoff() {
		AtomicInteger attempts = new AtomicInteger();
		try {
			assertThrows(IllegalStateException.class, () -> Retry.onConflict(4, () -> {
				attempts.incrementAndGet();
				Thread.currentThread().interrupt();
				throw new OptimisticLockingFailureException("conflict");
			}));
			assertEquals(1, attempts.get());
			assertTrue(Thread.currentThread().isInterrupted(), "interrupt flag must be restored");
		} finally {
			Thread.interrupted();
		}
	}
}
