/*
 * BotDealer - Copyright (C) 2026 Sebastián García - GPL-3.0 (see LICENSE).
 */
package souris.botdealer.security;

import souris.botdealer.TestTokens;

import java.util.ArrayList;
import java.util.EnumMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.Callable;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class SecretServiceTest {

	private final String token =
		TestTokens.FAKE;

	private InMemoryStore store;
	private SecretService service;

	@BeforeEach
	void setUp() {
		store = new InMemoryStore();
		service = new SecretService(store);
	}

	@Test
	void storesAndReadsBackASecret() {
		service.set(SecretKey.DISCORD_TOKEN, token);

		assertTrue(service.isSet(SecretKey.DISCORD_TOKEN));
		assertEquals(token, service.get(SecretKey.DISCORD_TOKEN).orElseThrow());
	}

	@Test
	void trimsAccidentalWhitespaceFromPastedTokens() {
		service.set(SecretKey.DISCORD_TOKEN, "  " + token + "\n");

		assertEquals(token, service.get(SecretKey.DISCORD_TOKEN).orElseThrow());
	}

	@Test
	void refusesToStoreEmptySecrets() {
		assertThrows(IllegalArgumentException.class, () -> service.set(SecretKey.DISCORD_TOKEN, "   "));
		assertFalse(store.writes > 0, "an empty secret must never reach the backing store");
	}

	@Test
	void exposesOnlyAMaskedValue() {
		service.set(SecretKey.DISCORD_TOKEN, token);

		String masked = service.masked(SecretKey.DISCORD_TOKEN);

		assertTrue(masked.endsWith(token.substring(token.length() - 4)));
		assertFalse(masked.contains(token.substring(0, 20)));
	}

	@Test
	void readingTwiceHitsTheCache() {
		service.set(SecretKey.DISCORD_TOKEN, token);
		service.get(SecretKey.DISCORD_TOKEN);
		int readsAfterFirstGet = store.reads;

		service.get(SecretKey.DISCORD_TOKEN);

		assertEquals(readsAfterFirstGet, store.reads);
	}

	@Test
	void resetDeletesEveryCredential() {
		service.set(SecretKey.DISCORD_TOKEN, token);

		service.removeAll();

		assertFalse(service.isSet(SecretKey.DISCORD_TOKEN));
		assertTrue(store.values.isEmpty());
	}

	@Test
	void survivesAStoreThatThrowsOnRead() {
		store.failReads = true;

		assertTrue(service.get(SecretKey.DISCORD_TOKEN).isEmpty());
		assertEquals("", service.masked(SecretKey.DISCORD_TOKEN));
		assertFalse(service.isSet(SecretKey.DISCORD_TOKEN));
	}

	@Test
	void rejectsNullSecretsWithoutWriting() {
		assertThrows(IllegalArgumentException.class, () -> service.set(SecretKey.DISCORD_TOKEN, null));
		assertEquals(0, store.writes);
	}

	@Test
	void removeClearsBothCacheAndStoreAndDoesNotCacheEmptyReads() {
		assertTrue(service.get(SecretKey.DISCORD_TOKEN).isEmpty());
		assertTrue(service.get(SecretKey.DISCORD_TOKEN).isEmpty());
		assertEquals(2, store.reads, "empty reads must not be cached");

		service.set(SecretKey.DISCORD_TOKEN, token);
		assertTrue(service.isSet(SecretKey.DISCORD_TOKEN));

		service.remove(SecretKey.DISCORD_TOKEN);
		assertFalse(service.isSet(SecretKey.DISCORD_TOKEN));
		assertTrue(store.values.isEmpty());
	}

	@Test
	void doesNotUpdateCacheWhenBackingStoreWriteFails() {
		service.set(SecretKey.DISCORD_TOKEN, token);
		store.failWrites = true;

		assertThrows(SecretStoreException.class,
			() -> service.set(SecretKey.DISCORD_TOKEN, TestTokens.FAKE_ALTERNATE));

		assertEquals(token, service.get(SecretKey.DISCORD_TOKEN).orElseThrow());
	}

	@Test
	void concurrentOperationsMaintainConsistentState() throws Exception {
		String alt = TestTokens.FAKE_ALTERNATE;
		Set<String> validSecrets = Set.of(token, alt);
		int threads = 6;
		int iterations = 40;
		CyclicBarrier barrier = new CyclicBarrier(threads);
		ExecutorService pool = Executors.newFixedThreadPool(threads);
		try {
			List<Callable<Void>> tasks = new ArrayList<>();
			for (int t = 0; t < threads; t++) {
				int id = t;
				tasks.add(() -> {
					barrier.await();
					for (int i = 0; i < iterations; i++) {
						switch (id % 3) {
							case 0 -> service.set(SecretKey.DISCORD_TOKEN, (i % 2 == 0) ? token : alt);
							case 1 -> {
								Optional<String> got = service.get(SecretKey.DISCORD_TOKEN);
								got.ifPresent(v -> assertTrue(validSecrets.contains(v)));
								String masked = service.masked(SecretKey.DISCORD_TOKEN);
								assertTrue(masked.isEmpty() || masked.startsWith("\u2022\u2022\u2022\u2022"));
							}
							default -> {
								if (i % 5 == 0) {
									service.remove(SecretKey.DISCORD_TOKEN);
								} else {
									service.isSet(SecretKey.DISCORD_TOKEN);
								}
							}
						}
					}
					return null;
				});
			}
			for (Future<Void> future : pool.invokeAll(tasks)) {
				future.get();
			}
		} finally {
			pool.shutdownNow();
		}
	}

	private static final class InMemoryStore implements SecretStore {

		private final Map<SecretKey, String> values = new EnumMap<>(SecretKey.class);
		private int reads;
		private int writes;
		private boolean failReads;
		private boolean failWrites;
		private SecretKey failDeleteFor;

		@Override
		public String id() {
			return "in-memory";
		}

		@Override
		public String displayName() {
			return "In-memory test store";
		}

		@Override
		public boolean isAvailable() {
			return true;
		}

		@Override
		public Optional<String> read(SecretKey key) {
			reads++;
			if (failReads) {
				throw new SecretStoreException("simulated read failure");
			}
			return Optional.ofNullable(values.get(key));
		}

		@Override
		public void write(SecretKey key, String value) {
			if (failWrites) {
				throw new SecretStoreException("simulated write failure");
			}
			writes++;
			values.put(key, value);
		}

		@Override
		public void delete(SecretKey key) {
			if (key == failDeleteFor) {
				throw new SecretStoreException("simulated delete failure");
			}
			values.remove(key);
		}
	}
}
