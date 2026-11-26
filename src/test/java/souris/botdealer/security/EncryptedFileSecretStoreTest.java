/*
 * BotDealer - Copyright (C) 2026 Sebastián García - GPL-3.0 (see LICENSE).
 */
package souris.botdealer.security;

import souris.botdealer.TestTokens;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.PosixFilePermissions;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.Callable;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

class EncryptedFileSecretStoreTest {

	@TempDir
	Path tempDir;

	private final String token = TestTokens.FAKE;

	@Test
	void roundTripsASecret() {
		EncryptedFileSecretStore store = new EncryptedFileSecretStore(tempDir);

		store.write(SecretKey.DISCORD_TOKEN, token);

		assertEquals(token, store.read(SecretKey.DISCORD_TOKEN).orElseThrow());
		assertEquals("encrypted-file", store.id());
		assertTrue(store.isAvailable());
	}

	@Test
	void returnsEmptyWhenNothingStored() {
		EncryptedFileSecretStore store = new EncryptedFileSecretStore(tempDir);
		assertTrue(store.read(SecretKey.DISCORD_TOKEN).isEmpty());
	}

	@Test
	void overwritesAnExistingSecret() {
		EncryptedFileSecretStore store = new EncryptedFileSecretStore(tempDir);
		String second = TestTokens.FAKE_ALTERNATE;

		store.write(SecretKey.DISCORD_TOKEN, token);
		store.write(SecretKey.DISCORD_TOKEN, second);

		assertEquals(second, store.read(SecretKey.DISCORD_TOKEN).orElseThrow());
	}

	@Test
	void deleteRemovesTheSecretAndItsFile() throws Exception {
		EncryptedFileSecretStore store = new EncryptedFileSecretStore(tempDir);
		store.write(SecretKey.DISCORD_TOKEN, token);

		assertTrue(Files.exists(tempDir.resolve("discord_token.enc")));

		store.delete(SecretKey.DISCORD_TOKEN);

		assertTrue(store.read(SecretKey.DISCORD_TOKEN).isEmpty());
		assertFalse(Files.exists(tempDir.resolve("discord_token.enc")));
	}

	@Test
	void neverWritesPlaintextToDisk() throws Exception {
		EncryptedFileSecretStore store = new EncryptedFileSecretStore(tempDir);
		store.write(SecretKey.DISCORD_TOKEN, token);

		// ISO-8859-1 decodes bytes 1:1, so searching the raw file is meaningful.
		String raw = new String(Files.readAllBytes(tempDir.resolve("discord_token.enc")),
			StandardCharsets.ISO_8859_1);

		assertFalse(raw.contains(token), "the raw token leaked into the file");
		assertFalse(raw.contains(token.substring(0, 20)), "a token fragment leaked into the file");
	}

	@Test
	void detectsTampering() throws Exception {
		EncryptedFileSecretStore store = new EncryptedFileSecretStore(tempDir);
		store.write(SecretKey.DISCORD_TOKEN, token);

		Path file = tempDir.resolve("discord_token.enc");
		byte[] payload = Files.readAllBytes(file);
		payload[payload.length - 1] ^= 0x01;
		Files.write(file, payload);

		assertThrows(SecretStoreException.class, () -> store.read(SecretKey.DISCORD_TOKEN));
	}

	@Test
	void restrictsFilePermissionsOnPosixSystems() throws Exception {
		assumeTrue(Files.getFileStore(tempDir).supportsFileAttributeView("posix"));

		EncryptedFileSecretStore store = new EncryptedFileSecretStore(tempDir);
		store.write(SecretKey.DISCORD_TOKEN, token);

		var permissions = Files.getPosixFilePermissions(tempDir.resolve("discord_token.enc"));
		assertEquals(PosixFilePermissions.fromString("rw-------"), permissions);
	}

	@Test
	void rejectsEmptyAndTruncatedPayloads() throws Exception {
		EncryptedFileSecretStore store = new EncryptedFileSecretStore(tempDir);
		store.write(SecretKey.DISCORD_TOKEN, token);

		Path file = tempDir.resolve("discord_token.enc");
		byte[] valid = Files.readAllBytes(file);

		for (int len : new int[] {0, 10, 33, 34, valid.length - 1}) {
			Files.write(file, Arrays.copyOf(valid, len));
			assertThrows(SecretStoreException.class, () -> store.read(SecretKey.DISCORD_TOKEN),
				"truncated payload of length " + len + " must be rejected");
		}
	}

	@Test
	void rejectsCorruptedMagicAndUnsupportedVersionByte() throws Exception {
		EncryptedFileSecretStore store = new EncryptedFileSecretStore(tempDir);
		store.write(SecretKey.DISCORD_TOKEN, token);

		Path file = tempDir.resolve("discord_token.enc");
		byte[] original = Files.readAllBytes(file);

		byte[] badMagic = original.clone();
		badMagic[0] = 'X';
		Files.write(file, badMagic);
		assertThrows(SecretStoreException.class, () -> store.read(SecretKey.DISCORD_TOKEN));

		byte[] badVersion = original.clone();
		badVersion[4] = 99;
		Files.write(file, badVersion);
		assertThrows(SecretStoreException.class, () -> store.read(SecretKey.DISCORD_TOKEN),
			"corrupted or unsupported version byte in header must be rejected");
	}

	@Test
	void detectsTamperingInSaltIvAndCiphertext() throws Exception {
		EncryptedFileSecretStore store = new EncryptedFileSecretStore(tempDir);
		store.write(SecretKey.DISCORD_TOKEN, token);

		Path file = tempDir.resolve("discord_token.enc");
		byte[] original = Files.readAllBytes(file);

		for (int offset : new int[] {6, 22, 36}) {
			byte[] tampered = original.clone();
			tampered[offset] ^= 0x5A;
			Files.write(file, tampered);
			SecretStoreException ex = assertThrows(SecretStoreException.class,
				() -> store.read(SecretKey.DISCORD_TOKEN));
			assertFalse(containsSecret(ex, token), "exception must never leak secret");
		}
	}

	@Test
	void rejectsSecretEncryptedUnderDifferentUserKey() {
		String previousUser = System.getProperty("user.name");
		try {
			System.setProperty("user.name", "alice-botdealer-test");
			EncryptedFileSecretStore aliceStore = new EncryptedFileSecretStore(tempDir);
			aliceStore.write(SecretKey.DISCORD_TOKEN, token);

			System.setProperty("user.name", "bob-botdealer-test");
			EncryptedFileSecretStore bobStore = new EncryptedFileSecretStore(tempDir);

			assertThrows(SecretStoreException.class, () -> bobStore.read(SecretKey.DISCORD_TOKEN));
		} finally {
			if (previousUser == null) {
				System.clearProperty("user.name");
			} else {
				System.setProperty("user.name", previousUser);
			}
		}
	}

	@Test
	void roundTripsUnicodeAndMultilineSecrets() {
		EncryptedFileSecretStore store = new EncryptedFileSecretStore(tempDir);
		String unicode = "clave-ñ-áéíóú-\uD83C\uDF2D\nsegunda-línea";

		store.write(SecretKey.DISCORD_TOKEN, unicode);

		assertEquals(unicode, store.read(SecretKey.DISCORD_TOKEN).orElseThrow());
	}

	@Test
	void reportsUnavailableWhenSecretsPathIsARegularFileAndDeleteMissingIsNoOp() throws Exception {
		Path filePath = Files.writeString(tempDir.resolve("not-a-dir"), "blocking");
		EncryptedFileSecretStore brokenStore = new EncryptedFileSecretStore(filePath);
		assertFalse(brokenStore.isAvailable());

		EncryptedFileSecretStore okStore = new EncryptedFileSecretStore(tempDir.resolve("secrets"));
		okStore.delete(SecretKey.DISCORD_TOKEN);
		assertTrue(okStore.read(SecretKey.DISCORD_TOKEN).isEmpty());
	}

	@Test
	void handlesConcurrentReadsAndWritesWithoutErrorsOrCorruption() throws Exception {
		EncryptedFileSecretStore store = new EncryptedFileSecretStore(tempDir);
		String valueA = token;
		String valueB = TestTokens.FAKE_ALTERNATE;
		Set<String> allowed = Set.of(valueA, valueB);

		int writers = 4;
		int readers = 2;
		int rounds = 3;
		CyclicBarrier barrier = new CyclicBarrier(writers + readers);
		ExecutorService pool = Executors.newFixedThreadPool(writers + readers);
		try {
			List<Callable<Void>> tasks = new ArrayList<>();
			for (int w = 0; w < writers; w++) {
				int writerId = w;
				tasks.add(() -> {
					String val = (writerId % 2 == 0) ? valueA : valueB;
					for (int r = 0; r < rounds; r++) {
						barrier.await(5, java.util.concurrent.TimeUnit.SECONDS);
						store.write(SecretKey.DISCORD_TOKEN, val);
					}
					return null;
				});
			}
			for (int rd = 0; rd < readers; rd++) {
				tasks.add(() -> {
					for (int r = 0; r < rounds; r++) {
						barrier.await(5, java.util.concurrent.TimeUnit.SECONDS);
						Optional<String> read = store.read(SecretKey.DISCORD_TOKEN);
						read.ifPresent(v -> assertTrue(allowed.contains(v), "corrupted value read: " + v));
					}
					return null;
				});
			}
			List<Future<Void>> futures = pool.invokeAll(tasks);
			for (Future<Void> future : futures) {
				future.get();
			}
			assertTrue(allowed.contains(store.read(SecretKey.DISCORD_TOKEN).orElseThrow()));
		} finally {
			pool.shutdownNow();
		}
	}

	private static boolean containsSecret(Throwable error, String secret) {
		for (Throwable current = error; current != null; current = current.getCause()) {
			String message = current.getMessage();
			if (message != null && (message.contains(secret) || message.contains(secret.substring(0, 20)))) {
				return true;
			}
			if (current.getCause() == current) {
				break;
			}
		}
		return false;
	}
}
