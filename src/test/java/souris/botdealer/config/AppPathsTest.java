/*
 * BotDealer - Copyright (C) 2026 Sebastián García - GPL-3.0 (see LICENSE).
 */
package souris.botdealer.config;

import java.lang.reflect.Field;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.concurrent.Callable;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Assumptions;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class AppPathsTest {

	@TempDir
	Path tempDir;

	private Path previousDataDir;
	private String previousDataDirProp;
	private String previousUserHome;
	private String previousOsName;

	@BeforeEach
	void saveAndResetStaticState() throws Exception {
		previousDataDir = getCachedDataDir();
		previousDataDirProp = System.getProperty(AppPaths.DATA_DIR_PROPERTY);
		previousUserHome = System.getProperty("user.home");
		previousOsName = System.getProperty("os.name");
		setCachedDataDir(null);
		System.clearProperty(AppPaths.DATA_DIR_PROPERTY);
	}

	@AfterEach
	void restoreStaticState() throws Exception {
		setCachedDataDir(previousDataDir);
		restoreProperty(AppPaths.DATA_DIR_PROPERTY, previousDataDirProp);
		restoreProperty("user.home", previousUserHome);
		restoreProperty("os.name", previousOsName);
	}

	@Test
	void honorsBotdealerDataDirSystemPropertyForIsolation() {
		Path isolated = tempDir.resolve("isolated-data");
		Path safeHome = tempDir.resolve("safe-home");
		System.setProperty(AppPaths.DATA_DIR_PROPERTY, isolated.toString());
		System.setProperty("user.home", safeHome.toString());
		if (isBlank(System.getenv("APPDATA"))) {
			System.setProperty("os.name", "Windows 11");
		}

		Path resolved = AppPaths.init();

		assertEquals(isolated, resolved,
			"AppPaths.init() must honor pre-set botdealer.data.dir property instead of resolving OS defaults");
		assertEquals(isolated.toString(), System.getProperty(AppPaths.DATA_DIR_PROPERTY));
		assertTrue(Files.isDirectory(AppPaths.dbDir()));
		assertTrue(Files.isDirectory(AppPaths.logsDir()));
		assertTrue(Files.isDirectory(AppPaths.configDir()));
		assertEquals(isolated.resolve("secrets"), AppPaths.secretsDir());
	}

	@Test
	void ignoresBlankDataDirPropertyAndResolvesUnderHome() {
		Assumptions.assumeTrue(isBlank(System.getenv("APPDATA")));
		Path safeHome = tempDir.resolve("home-dir");
		System.setProperty(AppPaths.DATA_DIR_PROPERTY, "   ");
		System.setProperty("user.home", safeHome.toString());
		System.setProperty("os.name", "Windows 11");

		Path resolved = AppPaths.init();

		Path expected = safeHome.resolve("AppData").resolve("Roaming").resolve(AppPaths.APP_DIR_NAME);
		assertEquals(expected, resolved);
		assertEquals(expected.toString(), System.getProperty(AppPaths.DATA_DIR_PROPERTY));
	}

	@Test
	void resolvesLinuxFallbackWhenXdgDataHomeIsUnset() throws Exception {
		Assumptions.assumeTrue(isBlank(System.getenv("XDG_DATA_HOME")));
		Path homeWithoutXdg = tempDir.resolve("no-xdg");
		System.setProperty("user.home", homeWithoutXdg.toString());
		System.setProperty("os.name", "Linux");

		Path withoutShare = AppPaths.init();
		assertEquals(homeWithoutXdg.resolve(".botdealer"), withoutShare);

		setCachedDataDir(null);
		System.clearProperty(AppPaths.DATA_DIR_PROPERTY);
		Path homeWithXdg = tempDir.resolve("with-xdg");
		Files.createDirectories(homeWithXdg.resolve(".local").resolve("share"));
		System.setProperty("user.home", homeWithXdg.toString());

		Path withShare = AppPaths.init();
		assertEquals(homeWithXdg.resolve(".local").resolve("share").resolve(AppPaths.APP_DIR_NAME), withShare);
	}

	@Test
	void initIsIdempotentAndDerivedSubdirectoriesMatchDataDir() {
		Assumptions.assumeTrue(isBlank(System.getenv("APPDATA")));
		Path safeHome = tempDir.resolve("idempotent-home");
		System.setProperty("user.home", safeHome.toString());
		System.setProperty("os.name", "Windows 11");

		Path first = AppPaths.init();
		Path second = AppPaths.init();
		Path viaAccessor = AppPaths.dataDir();

		assertSame(first, second);
		assertSame(first, viaAccessor);
		assertEquals(first.resolve("db"), AppPaths.dbDir());
		assertEquals(first.resolve("logs"), AppPaths.logsDir());
		assertEquals(first.resolve("config"), AppPaths.configDir());
		assertEquals(first.resolve("secrets"), AppPaths.secretsDir());
		assertTrue(Files.isDirectory(AppPaths.dbDir()));
		assertTrue(Files.isDirectory(AppPaths.logsDir()));
		assertTrue(Files.isDirectory(AppPaths.configDir()));
	}

	@Test
	void initDoesNotCacheBrokenPathWhenDirectoryCreationFails() throws Exception {
		Assumptions.assumeTrue(isBlank(System.getenv("APPDATA")));
		Path blockingFile = Files.writeString(tempDir.resolve("not-a-directory"), "blocking");
		System.setProperty("user.home", blockingFile.toString());
		System.setProperty("os.name", "Windows 11");

		assertThrows(IllegalStateException.class, AppPaths::init);
		assertThrows(IllegalStateException.class, AppPaths::init,
			"Failed init() must not leave a broken dataDir cached for subsequent calls");
	}

	@Test
	void initIsThreadSafeAcrossConcurrentCallers() throws Exception {
		Assumptions.assumeTrue(isBlank(System.getenv("APPDATA")));
		Path safeHome = tempDir.resolve("concurrent-home");
		System.setProperty("user.home", safeHome.toString());
		System.setProperty("os.name", "Windows 11");

		int threads = 8;
		CyclicBarrier barrier = new CyclicBarrier(threads);
		ExecutorService pool = Executors.newFixedThreadPool(threads);
		try {
			List<Callable<Path>> tasks = new ArrayList<>();
			for (int i = 0; i < threads; i++) {
				int index = i;
				tasks.add(() -> {
					barrier.await();
					return index % 2 == 0 ? AppPaths.init() : AppPaths.dataDir();
				});
			}
			List<Future<Path>> futures = pool.invokeAll(tasks);
			Set<Path> unique = new java.util.HashSet<>();
			for (Future<Path> future : futures) {
				unique.add(future.get());
			}
			assertEquals(1, unique.size());
			assertTrue(Files.isDirectory(unique.iterator().next().resolve("db")));
		} finally {
			pool.shutdownNow();
		}
	}

	private static Path getCachedDataDir() throws Exception {
		Field field = AppPaths.class.getDeclaredField("dataDir");
		field.setAccessible(true);
		return (Path) field.get(null);
	}

	private static void setCachedDataDir(Path value) throws Exception {
		Field field = AppPaths.class.getDeclaredField("dataDir");
		field.setAccessible(true);
		field.set(null, value);
	}

	private static void restoreProperty(String key, String value) {
		if (value == null) {
			System.clearProperty(key);
		} else {
			System.setProperty(key, value);
		}
	}

	private static boolean isBlank(String value) {
		return value == null || value.isBlank();
	}
}
