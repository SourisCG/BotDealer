/*
 * BotDealer - Copyright (C) 2026 Sebastián García - GPL-3.0 (see LICENSE).
 */
package souris.botdealer.service.tts;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.HexFormat;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.BiConsumer;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import souris.botdealer.config.BundledAssets;
import souris.botdealer.net.HttpFetcher;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Lifecycle, error recovery, verification, concurrency, and path-safety tests for
 * {@link VoiceDownloader}.
 */
class VoiceDownloaderTest {

	private static final ObjectMapper MAPPER = new ObjectMapper();

	private static final String CONFIG_JSON = """
		{
		  "audio": { "sample_rate": 22050 },
		  "language": { "code": "es_ES", "name_native": "Español", "name_english": "Spanish" },
		  "speaker_id_map": {}
		}
		""";

	private static final class StubFetcher implements HttpFetcher {

		private final Map<String, byte[]> resources = new HashMap<>();
		private final List<String> requestedDownloads = Collections.synchronizedList(new ArrayList<>());
		private BiConsumer<String, Path> onDownload;

		@Override
		public String getText(String url) throws IOException {
			byte[] bytes = resources.get(url);
			if (bytes == null) {
				throw new IOException("404 " + url);
			}
			return new String(bytes, StandardCharsets.UTF_8);
		}

		@Override
		public long download(String url, Path target) throws IOException {
			requestedDownloads.add(url);
			if (onDownload != null) {
				onDownload.accept(url, target);
			}
			byte[] bytes = resources.get(url);
			if (bytes == null) {
				throw new IOException("404 " + url);
			}
			Files.createDirectories(target.getParent());
			Files.write(target, bytes);
			return bytes.length;
		}
	}

	private static VoiceRegistry registryIn(Path voicesDir) {
		return new VoiceRegistry(BundledAssets.disabled(), MAPPER, voicesDir);
	}

	private static VoiceCatalog.CatalogVoice catalogVoice(String id, long sizeBytes,
			String modelHash, String configHash) {
		return new VoiceCatalog.CatalogVoice(id, "Voice " + id, "es_ES", "Español",
			"https://example.test/" + id, sizeBytes, false, modelHash, configHash);
	}

	private static String sha256(byte[] bytes) {
		try {
			return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(bytes));
		} catch (Exception e) {
			throw new IllegalStateException(e);
		}
	}

	private static void assertNoLeftoverTempDirs(Path voicesDir) throws IOException {
		if (!Files.isDirectory(voicesDir)) {
			return;
		}
		try (var entries = Files.list(voicesDir)) {
			List<Path> leftover = entries
				.filter(p -> p.getFileName().toString().startsWith(".download-"))
				.toList();
			assertTrue(leftover.isEmpty(), "temp download dirs left behind: " + leftover);
		}
	}

	@Test
	void acceptsUppercaseSha256DigestsAndClearsInFlightState(@TempDir Path tempDir) throws IOException {
		Path voicesDir = tempDir.resolve("voices");
		VoiceRegistry registry = registryIn(voicesDir);
		byte[] model = "valid-model-bytes".getBytes(StandardCharsets.UTF_8);
		byte[] config = CONFIG_JSON.getBytes(StandardCharsets.UTF_8);

		StubFetcher fetcher = new StubFetcher();
		fetcher.resources.put("https://example.test/v1.onnx", model);
		fetcher.resources.put("https://example.test/v1.onnx.json", config);
		VoiceDownloader downloader = new VoiceDownloader(fetcher, registry);

		VoiceCatalog.CatalogVoice entry = catalogVoice("v1", model.length + config.length,
			sha256(model).toUpperCase(Locale.ROOT), sha256(config).toUpperCase(Locale.ROOT));

		Optional<VoiceDescriptor> installed = downloader.download(entry, null);

		assertTrue(installed.isPresent());
		assertFalse(downloader.isDownloading("v1"));
		assertTrue(downloader.isInstalled(entry));
		assertNoLeftoverTempDirs(voicesDir);
	}

	@Test
	void enforcesHalfSizeThresholdAndRejectsZeroBytePayloadWhenSizeIsOne(@TempDir Path tempDir) throws IOException {
		Path voicesDir = tempDir.resolve("voices");
		VoiceRegistry registry = registryIn(voicesDir);
		byte[] config = CONFIG_JSON.getBytes(StandardCharsets.UTF_8);

		StubFetcher fetcher = new StubFetcher();
		byte[] model = new byte[100];
		fetcher.resources.put("https://example.test/v-exact.onnx", model);
		fetcher.resources.put("https://example.test/v-exact.onnx.json", config);

		long total = model.length + config.length;
		VoiceDownloader downloader = new VoiceDownloader(fetcher, registry);

		// Exactly half of expected size (expected = 2 * total -> actual == expected / 2) passes
		assertTrue(downloader.download(catalogVoice("v-exact", total * 2, "", ""), null).isPresent());

		// One byte below half fails with SIZE_MISMATCH
		fetcher.resources.put("https://example.test/v-short.onnx", model);
		fetcher.resources.put("https://example.test/v-short.onnx.json", config);
		List<VoiceDownloader.Progress> progress = new ArrayList<>();
		Optional<VoiceDescriptor> tooSmall = downloader.download(
			catalogVoice("v-short", total * 2 + 2, "", ""), progress::add);

		assertTrue(tooSmall.isEmpty());
		assertTrue(progress.stream().anyMatch(p -> p.status() == VoiceDownloader.Progress.Status.SIZE_MISMATCH));
		assertNoLeftoverTempDirs(voicesDir);

		// Expected size 1 byte with empty 0-byte downloads must still be rejected
		fetcher.resources.put("https://example.test/v-zero.onnx", new byte[0]);
		fetcher.resources.put("https://example.test/v-zero.onnx.json", new byte[0]);
		Optional<VoiceDescriptor> zeroBytes = downloader.download(catalogVoice("v-zero", 1, "", ""), null);
		assertTrue(zeroBytes.isEmpty(), "0-byte download must never pass size check");
	}

	@Test
	void cleansPartialTempFilesOnConfigNetworkErrorAndRecoversOnRetry(@TempDir Path tempDir) throws IOException {
		Path voicesDir = tempDir.resolve("voices");
		VoiceRegistry registry = registryIn(voicesDir);
		byte[] model = "model-data".getBytes(StandardCharsets.UTF_8);
		byte[] config = CONFIG_JSON.getBytes(StandardCharsets.UTF_8);

		StubFetcher fetcher = new StubFetcher();
		fetcher.resources.put("https://example.test/retry-voice.onnx", model);
		// Omit .onnx.json on first run so second download() call throws IOException
		VoiceDownloader downloader = new VoiceDownloader(fetcher, registry);
		VoiceCatalog.CatalogVoice entry = catalogVoice("retry-voice", model.length + config.length,
			sha256(model), sha256(config));

		List<VoiceDownloader.Progress> failedProgress = new ArrayList<>();
		assertTrue(downloader.download(entry, failedProgress::add).isEmpty());
		assertTrue(failedProgress.stream().anyMatch(p ->
			p.status() == VoiceDownloader.Progress.Status.FAILED && "IOException".equals(p.detail())));
		assertFalse(downloader.isDownloading("retry-voice"));
		assertFalse(Files.exists(voicesDir.resolve("retry-voice.onnx")));
		assertNoLeftoverTempDirs(voicesDir);

		// Network recovers on retry
		fetcher.resources.put("https://example.test/retry-voice.onnx.json", config);
		Optional<VoiceDescriptor> recovered = downloader.download(entry, null);
		assertTrue(recovered.isPresent());
		assertEquals("retry-voice", recovered.get().id());
		assertNoLeftoverTempDirs(voicesDir);
	}

	@Test
	void preservesPreExistingInstalledVoiceWhenRedownloadFails(@TempDir Path tempDir) throws IOException {
		Path voicesDir = tempDir.resolve("voices");
		Files.createDirectories(voicesDir);
		byte[] goodModel = "original-good-model".getBytes(StandardCharsets.UTF_8);
		Files.write(voicesDir.resolve("keep-voice.onnx"), goodModel);
		Files.writeString(voicesDir.resolve("keep-voice.onnx.json"), CONFIG_JSON);

		VoiceRegistry registry = registryIn(voicesDir);
		assertEquals(1, registry.refresh().size());

		StubFetcher fetcher = new StubFetcher();
		fetcher.resources.put("https://example.test/keep-voice.onnx", "tampered".getBytes(StandardCharsets.UTF_8));
		fetcher.resources.put("https://example.test/keep-voice.onnx.json",
			CONFIG_JSON.getBytes(StandardCharsets.UTF_8));
		VoiceDownloader downloader = new VoiceDownloader(fetcher, registry);

		Optional<VoiceDescriptor> result = downloader.download(
			catalogVoice("keep-voice", 10, "0".repeat(64), "0".repeat(64)), null);

		assertTrue(result.isEmpty());
		assertEquals("original-good-model", Files.readString(voicesDir.resolve("keep-voice.onnx")));
		assertTrue(registry.find("keep-voice").isPresent());
		assertNoLeftoverTempDirs(voicesDir);
	}

	@Test
	void cancellingDuringModelDownloadSkipsConfigAndCleansUp(@TempDir Path tempDir) throws IOException {
		Path voicesDir = tempDir.resolve("voices");
		VoiceRegistry registry = registryIn(voicesDir);
		StubFetcher fetcher = new StubFetcher();
		fetcher.resources.put("https://example.test/cancel1.onnx", "m".getBytes(StandardCharsets.UTF_8));
		fetcher.resources.put("https://example.test/cancel1.onnx.json",
			CONFIG_JSON.getBytes(StandardCharsets.UTF_8));

		VoiceDownloader downloader = new VoiceDownloader(fetcher, registry);
		fetcher.onDownload = (url, target) -> {
			if (url.endsWith(".onnx")) {
				downloader.cancel("cancel1");
			}
		};

		List<VoiceDownloader.Progress> progress = new ArrayList<>();
		Optional<VoiceDescriptor> result = downloader.download(catalogVoice("cancel1", 0, "", ""), progress::add);

		assertTrue(result.isEmpty());
		assertEquals(List.of("https://example.test/cancel1.onnx"), fetcher.requestedDownloads);
		assertTrue(progress.stream().anyMatch(p -> p.status() == VoiceDownloader.Progress.Status.CANCELLED));
		assertFalse(progress.stream().anyMatch(p -> p.status() == VoiceDownloader.Progress.Status.VERIFYING));
		assertNoLeftoverTempDirs(voicesDir);
	}

	@Test
	void cancellingDuringConfigDownloadAbortsBeforeVerification(@TempDir Path tempDir) throws IOException {
		Path voicesDir = tempDir.resolve("voices");
		VoiceRegistry registry = registryIn(voicesDir);
		StubFetcher fetcher = new StubFetcher();
		fetcher.resources.put("https://example.test/cancel2.onnx", "m".getBytes(StandardCharsets.UTF_8));
		fetcher.resources.put("https://example.test/cancel2.onnx.json",
			CONFIG_JSON.getBytes(StandardCharsets.UTF_8));

		VoiceDownloader downloader = new VoiceDownloader(fetcher, registry);
		fetcher.onDownload = (url, target) -> {
			if (url.endsWith(".onnx.json")) {
				downloader.cancel("cancel2");
			}
		};

		List<VoiceDownloader.Progress> progress = new ArrayList<>();
		Optional<VoiceDescriptor> result = downloader.download(catalogVoice("cancel2", 0, "", ""), progress::add);

		assertTrue(result.isEmpty());
		assertTrue(progress.stream().anyMatch(p -> p.status() == VoiceDownloader.Progress.Status.CANCELLED));
		assertFalse(progress.stream().anyMatch(p -> p.status() == VoiceDownloader.Progress.Status.VERIFYING));
		assertTrue(registry.refresh().isEmpty());
		assertNoLeftoverTempDirs(voicesDir);
	}

	@Test
	void reportsIsDownloadingAccuratelyWhileInFlight(@TempDir Path tempDir) throws Exception {
		Path voicesDir = tempDir.resolve("voices");
		VoiceRegistry registry = registryIn(voicesDir);
		byte[] model = "model".getBytes(StandardCharsets.UTF_8);
		byte[] config = CONFIG_JSON.getBytes(StandardCharsets.UTF_8);

		CountDownLatch downloadEntered = new CountDownLatch(1);
		CountDownLatch releaseDownload = new CountDownLatch(1);

		StubFetcher fetcher = new StubFetcher();
		fetcher.resources.put("https://example.test/live.onnx", model);
		fetcher.resources.put("https://example.test/live.onnx.json", config);
		fetcher.onDownload = (url, target) -> {
			if (url.endsWith(".onnx")) {
				downloadEntered.countDown();
				try {
					assertTrue(releaseDownload.await(5, TimeUnit.SECONDS));
				} catch (InterruptedException e) {
					Thread.currentThread().interrupt();
				}
			}
		};

		VoiceDownloader downloader = new VoiceDownloader(fetcher, registry);
		VoiceCatalog.CatalogVoice entry = catalogVoice("live", model.length + config.length,
			sha256(model), sha256(config));

		try (ExecutorService pool = Executors.newSingleThreadExecutor()) {
			Future<Optional<VoiceDescriptor>> future = pool.submit(() -> downloader.download(entry, null));
			assertTrue(downloadEntered.await(5, TimeUnit.SECONDS));
			assertTrue(downloader.isDownloading("live"));

			releaseDownload.countDown();
			assertTrue(future.get(5, TimeUnit.SECONDS).isPresent());
			assertFalse(downloader.isDownloading("live"));
		}
	}

	@Test
	void cancelAndIsDownloadingHandleNullVoiceIdSafely(@TempDir Path tempDir) {
		VoiceDownloader downloader = new VoiceDownloader(new StubFetcher(), registryIn(tempDir.resolve("voices")));

		assertDoesNotThrow(() -> downloader.cancel(null));
		assertDoesNotThrow(() -> downloader.cancel("never-started"));
		assertFalse(downloader.isDownloading(null));
	}

	@Test
	void concurrentSameIdDownloadsDoNotBreakCancellationOfSecondDownload(@TempDir Path tempDir) throws Exception {
		Path voicesDir = tempDir.resolve("voices");
		VoiceRegistry registry = registryIn(voicesDir);
		byte[] model = "model".getBytes(StandardCharsets.UTF_8);
		byte[] config = CONFIG_JSON.getBytes(StandardCharsets.UTF_8);

		AtomicInteger callCount = new AtomicInteger();
		CountDownLatch firstEntered = new CountDownLatch(1);
		CountDownLatch releaseFirst = new CountDownLatch(1);
		CountDownLatch secondEntered = new CountDownLatch(1);
		CountDownLatch releaseSecond = new CountDownLatch(1);
		CountDownLatch secondEnteredOrDone = new CountDownLatch(1);

		StubFetcher fetcher = new StubFetcher();
		fetcher.resources.put("https://example.test/same.onnx", model);
		fetcher.resources.put("https://example.test/same.onnx.json", config);
		fetcher.onDownload = (url, target) -> {
			if (!url.endsWith(".onnx")) {
				return;
			}
			int n = callCount.incrementAndGet();
			if (n == 1) {
				firstEntered.countDown();
				awaitLatch(releaseFirst);
			} else if (n == 2) {
				secondEntered.countDown();
				secondEnteredOrDone.countDown();
				awaitLatch(releaseSecond);
			}
		};

		VoiceDownloader downloader = new VoiceDownloader(fetcher, registry);
		VoiceCatalog.CatalogVoice entry = catalogVoice("same", model.length + config.length,
			sha256(model), sha256(config));

		try (ExecutorService pool = Executors.newFixedThreadPool(2)) {
			Future<Optional<VoiceDescriptor>> first = pool.submit(() -> downloader.download(entry, null));
			assertTrue(firstEntered.await(5, TimeUnit.SECONDS));

			Future<Optional<VoiceDescriptor>> second = pool.submit(() -> {
				try {
					return downloader.download(entry, null);
				} finally {
					secondEnteredOrDone.countDown();
				}
			});
			assertTrue(secondEnteredOrDone.await(5, TimeUnit.SECONDS));

			if (secondEntered.getCount() == 0) {
				// First finishes and removes its own handle; second must remain cancellable
				releaseFirst.countDown();
				assertTrue(first.get(5, TimeUnit.SECONDS).isPresent());
				assertTrue(downloader.isDownloading("same"),
					"in-flight second download must still be tracked after first finishes");

				downloader.cancel("same");
				releaseSecond.countDown();
				assertTrue(second.get(5, TimeUnit.SECONDS).isEmpty(),
					"cancelling second download must succeed even after first completed");
			} else {
				// Alternative valid design: duplicate concurrent download rejected up front
				assertTrue(second.get(5, TimeUnit.SECONDS).isEmpty());
				releaseFirst.countDown();
				assertTrue(first.get(5, TimeUnit.SECONDS).isPresent());
			}
			assertFalse(downloader.isDownloading("same"));
		}
	}

	@Test
	void rejectsUnsafeAndPathTraversalVoiceIdsWithoutTouchingDisk(@TempDir Path tempDir) throws IOException {
		Path voicesDir = tempDir.resolve("voices");
		VoiceRegistry registry = registryIn(voicesDir);
		AtomicBoolean fetcherCalled = new AtomicBoolean(false);

		StubFetcher fetcher = new StubFetcher();
		fetcher.onDownload = (url, target) -> fetcherCalled.set(true);
		VoiceDownloader downloader = new VoiceDownloader(fetcher, registry);

		for (String unsafeId : List.of("../escape", "..\\escape", "..", ".", "sub/escape", "", "   ")) {
			List<VoiceDownloader.Progress> events = new ArrayList<>();
			VoiceCatalog.CatalogVoice unsafe = catalogVoice(unsafeId, 100, "", "");

			Optional<VoiceDescriptor> result = assertDoesNotThrow(() -> downloader.download(unsafe, events::add),
				"unsafe voice id must fail cleanly without throwing: " + unsafeId);

			assertTrue(result.isEmpty(), "unsafe voice id must be rejected: " + unsafeId);
			assertTrue(events.stream().anyMatch(p -> p.status() == VoiceDownloader.Progress.Status.FAILED),
				"unsafe voice id must report FAILED: " + unsafeId);
			assertFalse(fetcherCalled.get(), "fetcher must not be called for unsafe id: " + unsafeId);
			assertFalse(Files.exists(tempDir.resolve("escape.onnx")));
			assertFalse(Files.exists(tempDir.resolve("..onnx")));
		}
	}

	@Test
	void registryRefreshDuringVerifyingNeverExposesUnverifiedTempFiles(@TempDir Path tempDir) throws IOException {
		Path voicesDir = tempDir.resolve("voices");
		VoiceRegistry registry = registryIn(voicesDir);
		byte[] tamperedModel = "tampered-model".getBytes(StandardCharsets.UTF_8);
		byte[] config = CONFIG_JSON.getBytes(StandardCharsets.UTF_8);

		StubFetcher fetcher = new StubFetcher();
		fetcher.resources.put("https://example.test/staged.onnx", tamperedModel);
		fetcher.resources.put("https://example.test/staged.onnx.json", config);
		VoiceDownloader downloader = new VoiceDownloader(fetcher, registry);

		List<VoiceDescriptor> seenDuringVerifying = new ArrayList<>();
		Optional<VoiceDescriptor> installed = downloader.download(
			catalogVoice("staged", tamperedModel.length + config.length, "0".repeat(64), sha256(config)),
			progress -> {
				if (progress.status() == VoiceDownloader.Progress.Status.VERIFYING) {
					seenDuringVerifying.addAll(registry.refresh());
				}
			});

		assertTrue(installed.isEmpty());
		assertTrue(seenDuringVerifying.isEmpty(),
			"unverified files in .download-* must never appear installed during concurrent refresh");
		assertNoLeftoverTempDirs(voicesDir);
	}

	@Test
	void progressPercentClampsAndHandlesUnknownTotalBytes() {
		assertEquals(100, new VoiceDownloader.Progress("v", VoiceDownloader.Progress.Status.DOWNLOADING,
			200, 100, "").percent());
		assertEquals(0, new VoiceDownloader.Progress("v", VoiceDownloader.Progress.Status.VERIFYING,
			50, 0, "").percent());
		assertEquals(0, new VoiceDownloader.Progress("v", VoiceDownloader.Progress.Status.FAILED,
			10, -5, "").percent());
		assertEquals(100, new VoiceDownloader.Progress("v", VoiceDownloader.Progress.Status.DONE,
			0, -1, "").percent());
	}

	private static void awaitLatch(CountDownLatch latch) {
		try {
			assertTrue(latch.await(5, TimeUnit.SECONDS));
		} catch (InterruptedException e) {
			Thread.currentThread().interrupt();
		}
	}
}
