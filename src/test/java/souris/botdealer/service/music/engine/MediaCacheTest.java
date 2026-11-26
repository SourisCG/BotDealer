/*
 * BotDealer - Copyright (C) 2026 Sebastián García - GPL-3.0 (see LICENSE).
 */
package souris.botdealer.service.music.engine;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.FileTime;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import souris.botdealer.settings.AppSettingKey;
import souris.botdealer.settings.AppSettingsService;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/**
 * Tests {@link MediaCache} capacity enforcement, LRU ordering, partial/non-regular file
 * handling, concurrency safety and path-traversal protection for track IDs.
 */
class MediaCacheTest {

	private static final long MB = 1024L * 1024L;

	@TempDir
	Path tempDir;

	private AppSettingsService settings;
	private MediaCache cache;

	@BeforeEach
	void setUp() {
		settings = mock(AppSettingsService.class);
		when(settings.getInt(AppSettingKey.MUSIC_CACHE_MAX_MB)).thenReturn(1);
		cache = new MediaCache(settings, tempDir);
	}

	@Test
	void createsMediaSubdirectoryAndBuildsTargetPathsForValidTrackIds() {
		assertThat(cache.dir()).isEqualTo(tempDir.resolve("cache").resolve("media"));
		assertThat(Files.isDirectory(cache.dir())).isTrue();

		Path target = cache.targetFor("dQw4w9WgXcQ", "webm");
		assertThat(target.getParent()).isEqualTo(cache.dir());
		assertThat(target.getFileName().toString()).isEqualTo("dQw4w9WgXcQ.webm");
	}

	@Test
	void recordUpdatesLastModifiedTimeSoLruPrunePreservesRecentlyUsedFile() throws IOException {
		Path fileA = cache.dir().resolve("a.webm");
		Path fileB = cache.dir().resolve("b.webm");
		Files.write(fileA, new byte[600 * 1024]);
		Files.write(fileB, new byte[600 * 1024]);

		// Make fileA older than fileB initially, then touch fileA via record().
		Files.setLastModifiedTime(fileA, FileTime.fromMillis(1_000L));
		Files.setLastModifiedTime(fileB, FileTime.fromMillis(2_000L));
		cache.record(fileA);

		int removed = cache.prune();

		assertThat(removed).isEqualTo(1);
		assertThat(Files.exists(fileA)).isTrue();
		assertThat(Files.exists(fileB)).isFalse();
		assertThat(cache.size()).isLessThanOrEqualTo(MB);
	}

	@Test
	void pruneRespectsExactBoundaryZeroAndNegativeCapAndIgnoresSubdirectories() throws IOException {
		Path subDir = cache.dir().resolve("nested");
		Files.createDirectories(subDir);
		Files.write(subDir.resolve("nested.bin"), new byte[2 * 1024 * 1024]);

		Path exact = cache.dir().resolve("exact.webm");
		Files.write(exact, new byte[(int) MB]);

		assertThat(cache.size()).isEqualTo(MB);
		assertThat(cache.prune()).isZero();
		assertThat(Files.exists(exact)).isTrue();

		// Partial/zero-byte files do not break size or prune.
		Path zeroByte = cache.dir().resolve("empty.part");
		Files.write(zeroByte, new byte[0]);
		assertThat(cache.size()).isEqualTo(MB);
		assertThat(cache.prune()).isZero();

		// Non-positive caps skip pruning.
		Files.write(cache.dir().resolve("extra.webm"), new byte[100]);
		when(settings.getInt(AppSettingKey.MUSIC_CACHE_MAX_MB)).thenReturn(0);
		assertThat(cache.prune()).isZero();
		when(settings.getInt(AppSettingKey.MUSIC_CACHE_MAX_MB)).thenReturn(-5);
		assertThat(cache.prune()).isZero();

		// Clear removes regular files only and leaves subdirectories intact.
		assertThat(cache.clear()).isEqualTo(3);
		assertThat(cache.size()).isZero();
		assertThat(Files.isDirectory(subDir)).isTrue();
	}

	@Test
	void recordOnMissingFileDoesNotThrow() {
		cache.record(cache.dir().resolve("does-not-exist.webm"));
	}

	@Test
	void concurrentPruneRecordSizeAndTargetForCompleteWithoutErrors() throws Exception {
		when(settings.getInt(AppSettingKey.MUSIC_CACHE_MAX_MB)).thenReturn(1);
		for (int i = 0; i < 6; i++) {
			Path f = cache.dir().resolve("track-" + i + ".webm");
			Files.write(f, new byte[300 * 1024]);
			Files.setLastModifiedTime(f, FileTime.fromMillis(1_000L + i * 1_000L));
		}

		int threads = 6;
		CyclicBarrier barrier = new CyclicBarrier(threads);
		ExecutorService pool = Executors.newFixedThreadPool(threads);
		try {
			List<Future<?>> futures = new ArrayList<>();
			for (int t = 0; t < threads; t++) {
				int idx = t;
				futures.add(pool.submit(() -> {
					barrier.await(5, TimeUnit.SECONDS);
					for (int r = 0; r < 20; r++) {
						cache.record(cache.dir().resolve("track-" + (idx % 6) + ".webm"));
						cache.size();
						cache.prune();
						cache.targetFor("id" + idx, "webm");
					}
					return null;
				}));
			}
			for (Future<?> f : futures) {
				f.get(10, TimeUnit.SECONDS);
			}
		} finally {
			pool.shutdownNow();
		}

		cache.prune();
		assertThat(cache.size()).isLessThanOrEqualTo(MB);
	}

	/**
	 * BUG-MUSIC-04: MediaCache.targetFor must not allow path traversal via track IDs or
	 * extensions to resolve outside the media cache directory.
	 */
	@Test
	void targetForPreventsPathTraversalOutsideMediaCacheDirectory() {
		Path normalizedCacheDir = cache.dir().toAbsolutePath().normalize();

		for (String maliciousId : List.of("../../outside", "../escape", "/tmp/absolute", "sub/dir/file", "..")) {
			try {
				Path resolved = cache.targetFor(maliciousId, "webm").toAbsolutePath().normalize();
				assertThat(resolved.getParent())
					.as("Resolved path for %s must stay directly inside cache.dir()", maliciousId)
					.isEqualTo(normalizedCacheDir);
			} catch (IllegalArgumentException expected) {
				// Rejecting path traversal via IllegalArgumentException is also valid.
			}
		}

		for (String maliciousExt : List.of("webm/../../evil", "/tmp/x")) {
			try {
				Path resolved = cache.targetFor("safeId123", maliciousExt).toAbsolutePath().normalize();
				assertThat(resolved.getParent())
					.as("Resolved path for extension %s must stay directly inside cache.dir()", maliciousExt)
					.isEqualTo(normalizedCacheDir);
			} catch (IllegalArgumentException expected) {
				// Rejecting path traversal via IllegalArgumentException is also valid.
			}
		}
	}
}
