/*
 * BotDealer - Copyright (C) 2026 Sebastián García - GPL-3.0 (see LICENSE).
 */
package souris.botdealer.diagnostics;

import java.io.IOException;
import java.lang.reflect.Constructor;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.context.ConfigurableApplicationContext;
import souris.botdealer.config.AppPaths;
import souris.botdealer.i18n.I18nService;
import souris.botdealer.net.HttpFetcher;
import souris.botdealer.security.SecretService;
import souris.botdealer.security.SecretStore;
import souris.botdealer.service.music.engine.EngineAssets;
import souris.botdealer.service.music.engine.EngineInstaller;
import souris.botdealer.service.tts.VoiceDescriptor;
import souris.botdealer.service.tts.VoiceRegistry;
import souris.botdealer.settings.AppSettingKey;
import souris.botdealer.settings.AppSettingsService;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

class SelfTestAndAssetFetcherTest {

	@TempDir
	Path tempDir;

	private Path previousAppPathsDataDir;

	@BeforeEach
	void saveAppPaths() throws Exception {
		previousAppPathsDataDir = getAppPathsDataDir();
	}

	@AfterEach
	void restoreAppPaths() throws Exception {
		setAppPathsDataDir(previousAppPathsDataDir);
	}

	// ------------------------------------------------------------------ SelfTest

	@Test
	void isRequestedDetectsSelfTestFlagOnly() {
		assertFalse(SelfTest.isRequested(null));
		assertFalse(SelfTest.isRequested(new String[0]));
		assertFalse(SelfTest.isRequested(new String[] {"--other", "--SELF-TEST"}));
		assertTrue(SelfTest.isRequested(new String[] {"--self-test"}));
		assertTrue(SelfTest.isRequested(new String[] {"--foo", "--self-test", "--bar"}));
	}

	@Test
	void selfTestOfflineChecksPassWhenComponentsAreHealthy() throws Exception {
		Path dataDir = tempDir.resolve("data");
		Files.createDirectories(dataDir.resolve("voices"));
		Files.writeString(dataDir.resolve("voices/voice.onnx"), "model");
		setAppPathsDataDir(dataDir);

		ConfigurableApplicationContext context = mock(ConfigurableApplicationContext.class);
		AppSettingsService settings = mock(AppSettingsService.class);
		I18nService i18n = mock(I18nService.class);
		SecretService secrets = mock(SecretService.class);
		SecretStore store = mock(SecretStore.class);
		EngineInstaller engines = mock(EngineInstaller.class);
		VoiceRegistry voiceRegistry = mock(VoiceRegistry.class);

		when(context.getBean(AppSettingsService.class)).thenReturn(settings);
		when(settings.snapshot()).thenReturn(Map.of());
		when(settings.get(AppSettingKey.MUSIC_ENGINE)).thenReturn("AUTO");

		when(context.getBean(I18nService.class)).thenReturn(i18n);
		when(i18n.get("app.title")).thenReturn("BotDealer");
		when(i18n.getLocale()).thenReturn(Locale.ENGLISH);

		when(context.getBean(SecretService.class)).thenReturn(secrets);
		when(secrets.store()).thenReturn(store);
		when(store.isAvailable()).thenReturn(true);
		when(store.displayName()).thenReturn("Encrypted file");
		when(store.id()).thenReturn("encrypted-file");

		when(context.getBean(EngineInstaller.class)).thenReturn(engines);
		when(context.getBean(VoiceRegistry.class)).thenReturn(voiceRegistry);
		when(voiceRegistry.voices()).thenReturn(List.<VoiceDescriptor>of());

		SelfTest selfTest = newSelfTest();
		invokeSelfTest(selfTest, "checkDataDirectory");
		invokeSelfTest(selfTest, "checkDatabase", ConfigurableApplicationContext.class, context);
		invokeSelfTest(selfTest, "checkI18n", ConfigurableApplicationContext.class, context);
		invokeSelfTest(selfTest, "checkCredentialStore", ConfigurableApplicationContext.class, context);
		invokeSelfTest(selfTest, "checkBundledAssets", ConfigurableApplicationContext.class, context);

		assertTrue(failuresOf(selfTest).isEmpty());
		// engines dir is empty -> 1 warning, still exit code 0
		assertEquals(1, warningsOf(selfTest).size());
		assertEquals(0, (int) invokeSelfTest(selfTest, "report"));
	}

	@Test
	void selfTestRecordsFatalFailuresOnMissingI18nDbErrorAndUnwritableDataDir() throws Exception {
		Path fileNotDir = Files.writeString(tempDir.resolve("blocked"), "file");
		setAppPathsDataDir(fileNotDir);

		ConfigurableApplicationContext context = mock(ConfigurableApplicationContext.class);
		AppSettingsService settings = mock(AppSettingsService.class);
		I18nService i18n = mock(I18nService.class);
		SecretService secrets = mock(SecretService.class);
		SecretStore store = mock(SecretStore.class);

		when(context.getBean(AppSettingsService.class)).thenReturn(settings);
		when(settings.snapshot()).thenThrow(new IllegalStateException("db offline"));
		when(context.getBean(I18nService.class)).thenReturn(i18n);
		when(i18n.get("app.title")).thenReturn("!app.title!");
		when(context.getBean(SecretService.class)).thenReturn(secrets);
		when(secrets.store()).thenReturn(store);
		when(store.isAvailable()).thenReturn(false);
		when(store.unavailableReason()).thenReturn("no keyring");

		SelfTest selfTest = newSelfTest();
		invokeSelfTest(selfTest, "checkDataDirectory");
		invokeSelfTest(selfTest, "checkDatabase", ConfigurableApplicationContext.class, context);
		invokeSelfTest(selfTest, "checkI18n", ConfigurableApplicationContext.class, context);
		invokeSelfTest(selfTest, "checkCredentialStore", ConfigurableApplicationContext.class, context);

		assertEquals(3, failuresOf(selfTest).size());
		assertEquals(1, warningsOf(selfTest).size());
		assertEquals(1, (int) invokeSelfTest(selfTest, "report"));
	}

	@Test
	void selfTestTreatsAssetSeedingAndNativeFailuresAsWarningsOnly() throws Exception {
		Path dataDir = Files.createDirectories(tempDir.resolve("empty-data"));
		setAppPathsDataDir(dataDir);

		ConfigurableApplicationContext context = mock(ConfigurableApplicationContext.class);
		EngineInstaller engines = mock(EngineInstaller.class);
		VoiceRegistry voiceRegistry = mock(VoiceRegistry.class);
		when(context.getBean(EngineInstaller.class)).thenReturn(engines);
		when(context.getBean(VoiceRegistry.class)).thenReturn(voiceRegistry);
		when(engines.seedFromBundle()).thenThrow(new RuntimeException("cannot seed"));
		when(voiceRegistry.voices()).thenThrow(new RuntimeException("cannot scan"));

		SelfTest selfTest = newSelfTest();
		invokeSelfTest(selfTest, "checkBundledAssets", ConfigurableApplicationContext.class, context);

		Class<?> probeInterface = Class.forName("souris.botdealer.diagnostics.SelfTest$NativeProbe");
		Object failingProbe = java.lang.reflect.Proxy.newProxyInstance(
			probeInterface.getClassLoader(),
			new Class<?>[] {probeInterface},
			(proxy, method, args) -> {
				throw new UnsatisfiedLinkError("missing native lib");
			});
		Method probeNative = SelfTest.class.getDeclaredMethod("probeNative", String.class, probeInterface);
		probeNative.setAccessible(true);
		probeNative.invoke(selfTest, "TestNative", failingProbe);

		assertTrue(failuresOf(selfTest).isEmpty());
		assertEquals(5, warningsOf(selfTest).size());
		assertEquals(0, (int) invokeSelfTest(selfTest, "report"));
	}

	@Test
	void selfTestRootCauseUnwrapsChainsAndHandlesCycles() throws Exception {
		Method rootCause = SelfTest.class.getDeclaredMethod("rootCause", Throwable.class);
		rootCause.setAccessible(true);

		IllegalArgumentException root = new IllegalArgumentException("root");
		RuntimeException outer = new RuntimeException("outer", new IllegalStateException("mid", root));
		assertSame(root, rootCause.invoke(null, outer));

		Throwable selfCycle = new Throwable("cycle") {
			@Override
			public synchronized Throwable getCause() {
				return this;
			}
		};
		assertSame(selfCycle, rootCause.invoke(null, selfCycle));
	}

	// ------------------------------------------------------------------ AssetFetcher

	@Test
	void assetFetcherIsUsableValidatesFilePresenceAndSizeThresholds() throws Exception {
		Path missing = tempDir.resolve("missing.onnx");
		Path dir = Files.createDirectories(tempDir.resolve("dir"));
		Path small = Files.write(tempDir.resolve("small.onnx"), new byte[49]);
		Path half = Files.write(tempDir.resolve("half.onnx"), new byte[50]);
		Path emptyConfig = Files.write(tempDir.resolve("empty.onnx.json"), new byte[0]);
		Path validConfig = Files.writeString(tempDir.resolve("valid.onnx.json"), "{}");

		assertFalse(invokeIsUsable(missing, 100));
		assertFalse(invokeIsUsable(dir, 100));
		assertFalse(invokeIsUsable(small, 100));
		assertTrue(invokeIsUsable(half, 100));
		assertTrue(invokeIsUsable(validConfig, 0));
		assertFalse(invokeIsUsable(emptyConfig, 0),
			"0-byte file must not be treated as a usable cached asset even when expectedSize is 0");
	}

	@Test
	void fetchCachedVoiceFileUsesCacheRejectsTruncatedDownloadsAndCopiesOnMismatch() throws Exception {
		Path cache = tempDir.resolve("cache/voice.onnx");
		Path out = tempDir.resolve("out/voice.onnx");
		Files.createDirectories(cache.getParent());
		Files.createDirectories(out.getParent());

		// 1. Download succeeds and copies to output
		byte[] goodBytes = new byte[100];
		HttpFetcher okFetcher = new HttpFetcher() {
			@Override
			public String getText(String url) {
				return "";
			}

			@Override
			public long download(String url, Path target) throws IOException {
				Files.write(target, goodBytes);
				return goodBytes.length;
			}
		};
		assertEquals(0, invokeFetchCachedVoiceFile(okFetcher, "https://example.com/v.onnx", cache, out, 100));
		assertEquals(100, Files.size(cache));
		assertEquals(100, Files.size(out));

		// 2. Output size differs from cached file -> re-copies from cache without calling fetcher
		Files.write(out, new byte[60]);
		HttpFetcher failingFetcher = new HttpFetcher() {
			@Override
			public String getText(String url) throws IOException {
				throw new IOException("must not be called");
			}

			@Override
			public long download(String url, Path target) throws IOException {
				throw new IOException("must not be called");
			}
		};
		assertEquals(0, invokeFetchCachedVoiceFile(failingFetcher, "https://example.com/v.onnx", cache, out, 100));
		assertEquals(100, Files.size(out));

		// 3. Truncated download (< expectedSize / 2) is rejected and deleted from cache
		Path truncCache = tempDir.resolve("cache/trunc.onnx");
		Path truncOut = tempDir.resolve("out/trunc.onnx");
		HttpFetcher truncatedFetcher = new HttpFetcher() {
			@Override
			public String getText(String url) {
				return "";
			}

			@Override
			public long download(String url, Path target) throws IOException {
				Files.write(target, new byte[10]);
				return 10;
			}
		};
		assertEquals(1, invokeFetchCachedVoiceFile(truncatedFetcher, "https://example.com/t.onnx", truncCache, truncOut, 100));
		assertFalse(Files.exists(truncCache), "truncated download must be deleted from cache");
		assertFalse(Files.exists(truncOut));

		// 4. IOException returns 1 failure
		assertEquals(1, invokeFetchCachedVoiceFile(failingFetcher, "https://example.com/fail.onnx",
			tempDir.resolve("cache/fail.onnx"), tempDir.resolve("out/fail.onnx"), 100));
	}

	@Test
	void extractBinaryUnpacksMatchingDenoBinaryAndIgnoresDirectoriesAndMissingArchiveEntry() throws Exception {
		String wanted = EngineAssets.denoTargetName();
		Path archive = tempDir.resolve("deno.zip");
		try (ZipOutputStream zip = new ZipOutputStream(Files.newOutputStream(archive))) {
			zip.putNextEntry(new ZipEntry("nested/" + wanted + "/"));
			zip.closeEntry();

			zip.putNextEntry(new ZipEntry("nested/subdir/" + wanted));
			zip.write("deno-binary-bytes".getBytes(StandardCharsets.UTF_8));
			zip.closeEntry();
		}

		Path extracted = tempDir.resolve("engines").resolve(wanted);
		Files.createDirectories(extracted.getParent());
		invokeExtractBinary(archive, extracted);
		assertEquals("deno-binary-bytes", Files.readString(extracted));

		Path emptyArchive = tempDir.resolve("empty.zip");
		try (ZipOutputStream zip = new ZipOutputStream(Files.newOutputStream(emptyArchive))) {
			zip.putNextEntry(new ZipEntry("other-file.txt"));
			zip.write("noop".getBytes(StandardCharsets.UTF_8));
			zip.closeEntry();
		}
		assertThrows(IOException.class, () -> invokeExtractBinary(emptyArchive, extracted));
	}

	private static SelfTest newSelfTest() throws Exception {
		Constructor<SelfTest> ctor = SelfTest.class.getDeclaredConstructor();
		ctor.setAccessible(true);
		return ctor.newInstance();
	}

	private static Object invokeSelfTest(SelfTest instance, String methodName, Object... params) throws Exception {
		if (params.length == 0) {
			Method method = SelfTest.class.getDeclaredMethod(methodName);
			method.setAccessible(true);
			return method.invoke(instance);
		}
		Class<?> paramType = (Class<?>) params[0];
		Object arg = params[1];
		Method method = SelfTest.class.getDeclaredMethod(methodName, paramType);
		method.setAccessible(true);
		return method.invoke(instance, arg);
	}

	@SuppressWarnings("unchecked")
	private static List<String> failuresOf(SelfTest selfTest) throws Exception {
		Field field = SelfTest.class.getDeclaredField("failures");
		field.setAccessible(true);
		return (List<String>) field.get(selfTest);
	}

	@SuppressWarnings("unchecked")
	private static List<String> warningsOf(SelfTest selfTest) throws Exception {
		Field field = SelfTest.class.getDeclaredField("warnings");
		field.setAccessible(true);
		return (List<String>) field.get(selfTest);
	}

	private static boolean invokeIsUsable(Path target, long expectedSize) throws Exception {
		Method method = AssetFetcher.class.getDeclaredMethod("isUsable", Path.class, long.class);
		method.setAccessible(true);
		return (boolean) method.invoke(null, target, expectedSize);
	}

	private static int invokeFetchCachedVoiceFile(HttpFetcher fetcher, String url, Path cacheTarget,
			Path outputTarget, long expectedSize) throws Exception {
		Method method = AssetFetcher.class.getDeclaredMethod("fetchCachedVoiceFile",
			HttpFetcher.class, String.class, Path.class, Path.class, long.class);
		method.setAccessible(true);
		return (int) method.invoke(null, fetcher, url, cacheTarget, outputTarget, expectedSize);
	}

	private static void invokeExtractBinary(Path archive, Path target) throws IOException {
		try {
			Method method = AssetFetcher.class.getDeclaredMethod("extractBinary", Path.class, Path.class);
			method.setAccessible(true);
			method.invoke(null, archive, target);
		} catch (java.lang.reflect.InvocationTargetException e) {
			if (e.getCause() instanceof IOException io) {
				throw io;
			}
			throw new RuntimeException(e.getCause());
		} catch (Exception e) {
			throw new RuntimeException(e);
		}
	}

	private static Path getAppPathsDataDir() throws Exception {
		Field field = AppPaths.class.getDeclaredField("dataDir");
		field.setAccessible(true);
		return (Path) field.get(null);
	}

	private static void setAppPathsDataDir(Path value) throws Exception {
		Field field = AppPaths.class.getDeclaredField("dataDir");
		field.setAccessible(true);
		field.set(null, value);
	}
}
