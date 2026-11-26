/*
 * BotDealer - Copyright (C) 2026 Sebastián García - GPL-3.0 (see LICENSE).
 */
package souris.botdealer.util;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Locale;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class ChecksumTest {

	private static final String EMPTY_SHA256 =
		"e3b0c44298fc1c149afbf4c8996fb92427ae41e4649b934ca495991b7852b855";

	@TempDir
	Path tempDir;

	@Test
	void computesKnownSha256ForEmptyAndMultiChunkFiles() throws Exception {
		Path empty = Files.write(tempDir.resolve("empty.bin"), new byte[0]);
		assertEquals(EMPTY_SHA256, Checksum.sha256(empty).orElseThrow());

		byte[] large = new byte[128 * 1024];
		for (int i = 0; i < large.length; i++) {
			large[i] = (byte) (i & 0xFF);
		}
		Path largeFile = Files.write(tempDir.resolve("large.bin"), large);
		String digest = Checksum.sha256(largeFile).orElseThrow();
		assertEquals(64, digest.length());
		assertTrue(digest.matches("[0-9a-f]{64}"));
		assertTrue(Checksum.matches(largeFile, "  " + digest.toUpperCase(Locale.ROOT) + "  "));
	}

	@Test
	void returnsEmptyWhenFileIsMissingOrIsADirectory() throws Exception {
		assertTrue(Checksum.sha256(tempDir.resolve("missing")).isEmpty());
		Path dir = Files.createDirectories(tempDir.resolve("subdir"));
		assertTrue(Checksum.sha256(dir).isEmpty());
		assertFalse(Checksum.matches(tempDir.resolve("missing"), EMPTY_SHA256));
		assertFalse(Checksum.matches(dir, EMPTY_SHA256));
	}

	@Test
	void parsesUpperCaseCrlfPrefixesAndRejectsMalformedChecksums() {
		String upper = EMPTY_SHA256.toUpperCase(Locale.ROOT);
		String listing = "\r\n# header comment\r\n"
			+ "nospace\r\n"
			+ "z".repeat(64) + "  badhex.bin\r\n"
			+ "a".repeat(63) + "  short.bin\r\n"
			+ "a".repeat(65) + "  long.bin\r\n"
			+ upper + "  *./deno\r\n"
			+ "b".repeat(64) + "  ./sub/yt-dlp\r\n";

		assertEquals(EMPTY_SHA256, Checksum.expectedFor(listing, "deno").orElseThrow());
		assertTrue(Checksum.expectedFor(listing, "badhex.bin").isEmpty());
		assertTrue(Checksum.expectedFor(listing, "short.bin").isEmpty());
		assertTrue(Checksum.expectedFor(listing, "long.bin").isEmpty());
		assertTrue(Checksum.expectedFor(listing, "yt-dlp").isEmpty());
		assertTrue(Checksum.expectedFor(null, "deno").isEmpty());
		assertTrue(Checksum.expectedFor(listing, null).isEmpty());
	}

	@Test
	void matchesRejectsNullBlankAndMismatchedDigests() throws Exception {
		Path file = Files.writeString(tempDir.resolve("data.txt"), "hello", StandardCharsets.UTF_8);

		assertFalse(Checksum.matches(file, null));
		assertFalse(Checksum.matches(file, "   "));
		assertFalse(Checksum.matches(file, EMPTY_SHA256));
	}
}
