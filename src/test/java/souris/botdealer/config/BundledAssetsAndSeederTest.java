/*
 * BotDealer - Copyright (C) 2026 Sebastián García - GPL-3.0 (see LICENSE).
 */
package souris.botdealer.config;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import souris.botdealer.service.music.engine.EngineInstaller;
import souris.botdealer.service.tts.VoiceDescriptor;
import souris.botdealer.service.tts.VoiceRegistry;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class BundledAssetsAndSeederTest {

	@TempDir
	Path tempDir;

	private String previousJpackagePath;

	@BeforeEach
	void saveProperty() {
		previousJpackagePath = System.getProperty("jpackage.app-path");
	}

	@AfterEach
	void restoreProperty() {
		if (previousJpackagePath == null) {
			System.clearProperty("jpackage.app-path");
		} else {
			System.setProperty("jpackage.app-path", previousJpackagePath);
		}
	}

	@Test
	void disabledBundledAssetsProducesNoRootAndSeedsNothing() {
		BundledAssets disabled = BundledAssets.disabled();

		assertTrue(disabled.root().isEmpty());
		assertTrue(disabled.directory("engines").isEmpty());
		assertTrue(disabled.seed("engines", tempDir.resolve("out")).isEmpty());
		assertFalse(Files.exists(tempDir.resolve("out")));
	}

	@Test
	void resolvesRootAndDirectoryFromJpackageAppPath() throws Exception {
		Path appDir = tempDir.resolve("BotDealer");
		Path launcher = appDir.resolve("bin").resolve("BotDealer");
		Path libApp = appDir.resolve("lib").resolve("app");
		Path engines = libApp.resolve("engines");
		Files.createDirectories(launcher.getParent());
		Files.createDirectories(engines);

		System.setProperty("jpackage.app-path", launcher.toString());
		BundledAssets assets = new BundledAssets();

		assertEquals(Optional.of(libApp), assets.root());
		assertEquals(Optional.of(engines), assets.directory("engines"));
		assertTrue(assets.directory("missing-dir").isEmpty());
	}

	@Test
	void ignoresSingleSegmentOrNonExistentJpackageAppPath() {
		System.setProperty("jpackage.app-path", "BotDealer");
		BundledAssets assets = new BundledAssets();
		assertEquals(Optional.of(Path.of("target", "app")).filter(Files::isDirectory), assets.root());

		System.setProperty("jpackage.app-path", tempDir.resolve("missing/bin/BotDealer").toString());
		assertEquals(Optional.of(Path.of("target", "app")).filter(Files::isDirectory), assets.root());
	}

	@Test
	void directoryRejectsPathTraversalOutOfBundledRoot() throws Exception {
		Path appDir = tempDir.resolve("BotDealer");
		Path libApp = appDir.resolve("lib").resolve("app");
		Path outside = appDir.resolve("lib").resolve("secret");
		Files.createDirectories(libApp);
		Files.createDirectories(outside);
		Files.writeString(outside.resolve("leak.txt"), "secret");

		System.setProperty("jpackage.app-path", appDir.resolve("bin/BotDealer").toString());
		BundledAssets assets = new BundledAssets();

		assertTrue(assets.directory("../secret").isEmpty(),
			"directory() must not allow .. traversal outside the bundled root");
	}

	@Test
	void seedsFromDiskSkippingExistingFilesAndSettingExecutableOnExtensionlessBinaries() throws Exception {
		Path appDir = tempDir.resolve("BotDealer");
		Path bundledEngines = appDir.resolve("lib/app/engines");
		Files.createDirectories(bundledEngines.resolve("ejs"));
		Files.writeString(bundledEngines.resolve("yt-dlp"), "new-yt-dlp");
		Files.writeString(bundledEngines.resolve("deno"), "new-deno");
		Files.writeString(bundledEngines.resolve("ejs/solver.js"), "console.log(1);");

		Path target = tempDir.resolve("target-engines");
		Files.createDirectories(target);
		Files.writeString(target.resolve("yt-dlp"), "user-updated-yt-dlp");

		System.setProperty("jpackage.app-path", appDir.resolve("bin/BotDealer").toString());
		BundledAssets assets = new BundledAssets();

		List<String> copied = assets.seed("engines", target);

		assertEquals(2, copied.size());
		assertFalse(copied.contains("yt-dlp"));
		assertEquals("user-updated-yt-dlp", Files.readString(target.resolve("yt-dlp")));
		assertEquals("new-deno", Files.readString(target.resolve("deno")));
		assertEquals("console.log(1);", Files.readString(target.resolve("ejs/solver.js")));

		if (Files.getFileStore(target).supportsFileAttributeView("posix")) {
			assertTrue(Files.isExecutable(target.resolve("deno")), "extensionless binary must be executable");
			assertFalse(Files.isExecutable(target.resolve("ejs/solver.js")), "script with extension should not gain +x");
		}
	}

	@Test
	void handlesUnwritableTargetAndMissingClasspathManifestWithoutThrowing() throws Exception {
		Path appDir = tempDir.resolve("BotDealer");
		Path bundledEngines = appDir.resolve("lib/app/engines");
		Files.createDirectories(bundledEngines);
		Files.writeString(bundledEngines.resolve("yt-dlp"), "bin");

		Path blockingTarget = Files.writeString(tempDir.resolve("target-file"), "not-a-dir");

		System.setProperty("jpackage.app-path", appDir.resolve("bin/BotDealer").toString());
		BundledAssets assets = new BundledAssets();

		List<String> copied = assets.seed("engines", blockingTarget);
		assertTrue(copied.isEmpty());
	}

	@Test
	void assetSeederRunsEnginesAndVoicesAsynchronously() throws Exception {
		EngineInstaller engines = mock(EngineInstaller.class);
		VoiceRegistry voices = mock(VoiceRegistry.class);
		CountDownLatch done = new CountDownLatch(2);

		when(engines.seedFromBundle()).thenAnswer(inv -> {
			done.countDown();
			return List.of("yt-dlp");
		});
		when(voices.voices()).thenAnswer(inv -> {
			done.countDown();
			return List.<VoiceDescriptor>of();
		});

		new AssetSeeder(engines, voices).seed();

		assertTrue(done.await(5, TimeUnit.SECONDS), "AssetSeeder should execute both engines and voices seeding");
		verify(engines).seedFromBundle();
		verify(voices).voices();
	}

	@Test
	void assetSeederStillSeedsVoicesWhenEngineSeedingFails() throws Exception {
		EngineInstaller engines = mock(EngineInstaller.class);
		VoiceRegistry voices = mock(VoiceRegistry.class);
		CountDownLatch voicesCalled = new CountDownLatch(1);

		when(engines.seedFromBundle()).thenThrow(new IllegalStateException("engine seed error"));
		when(voices.voices()).thenAnswer(inv -> {
			voicesCalled.countDown();
			return List.<VoiceDescriptor>of();
		});

		new AssetSeeder(engines, voices).seed();

		assertTrue(voicesCalled.await(3, TimeUnit.SECONDS),
			"Voice seeding should still execute even if engine seeding fails");
	}
}
