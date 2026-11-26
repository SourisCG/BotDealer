/*
 * BotDealer - Copyright (C) 2026 Sebastián García - GPL-3.0 (see LICENSE).
 */
package souris.botdealer.service.music.engine;

import java.io.IOException;
import java.net.InetAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;

import com.sedmelluq.discord.lavaplayer.player.AudioLoadResultHandler;
import com.sedmelluq.discord.lavaplayer.tools.FriendlyException;
import com.sedmelluq.discord.lavaplayer.track.AudioPlaylist;
import com.sedmelluq.discord.lavaplayer.track.AudioTrack;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.beans.factory.ObjectProvider;
import souris.botdealer.config.BundledAssets;
import souris.botdealer.service.betting.BetValidationException;
import souris.botdealer.service.music.DirectLoaderImpl;
import souris.botdealer.settings.AppSettingKey;
import souris.botdealer.settings.AppSettingsService;
import souris.botdealer.settings.MusicEngine;
import souris.botdealer.util.Checksum;
import souris.botdealer.util.ProcessRunner;
import souris.botdealer.util.WavWriter;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/**
 * Engine plumbing: process execution, checksum verification, cache pruning, seeding and
 * the whole AUTO fallback matrix — all without yt-dlp, the network or a Discord session.
 */
class EngineLayerTest {

	// ------------------------------------------------------------------ process runner

	@Test
	void runsAProcessAndCapturesStdout() {
		ProcessRunner.Result result = ProcessRunner.run(
			List.of(javaBinary(), "--version"), Duration.ofSeconds(30));

		assertTrue(result.ok(), "java --version should succeed");
		assertFalse(result.stdout().isEmpty());
	}

	@Test
	void killsAProcessThatExceedsTheTimeout() {
		ProcessRunner.Result result = ProcessRunner.run(
			List.of(javaBinary(), "--version"), Duration.ofNanos(1));

		assertTrue(result.timedOut());
		assertFalse(result.ok());
	}

	@Test
	void reportsAMissingBinaryInsteadOfThrowing() {
		ProcessRunner.Result result = ProcessRunner.run(
			List.of("/definitely/not/a/binary"), Duration.ofSeconds(5));

		assertFalse(result.ok());
		assertTrue(result.stderr().contains("IOException"));
	}

	// ------------------------------------------------------------------ checksums

	@Test
	void verifiesAFileAgainstASha256SumsListing(@TempDir Path tempDir) throws IOException {
		Path file = tempDir.resolve("yt-dlp");
		Files.writeString(file, "pretend binary");
		String hash = Checksum.sha256(file).orElseThrow();
		String sums = """
			# comment line
			aaaa  other-file
			%s  yt-dlp
			""".formatted(hash);

		assertEquals(hash, Checksum.expectedFor(sums, "yt-dlp").orElseThrow());
		assertTrue(Checksum.matches(file, hash));
		assertTrue(Checksum.expectedFor(sums, "missing-file").isEmpty());
	}

	@Test
	void rejectsATamperedDownload(@TempDir Path tempDir) throws IOException {
		Path file = tempDir.resolve("yt-dlp");
		Files.writeString(file, "tampered");

		assertFalse(Checksum.matches(file, "0".repeat(64)));
	}

	@Test
	void parsesBothSha256SumFormats() {
		// Real listings look like "<64 hex>  ./name" or "<64 hex> *name".
		String sums = "a".repeat(64) + "  ./file-a\n" + "d".repeat(64) + " *file-b\n";

		assertEquals("a".repeat(64), Checksum.expectedFor(sums, "file-a").orElseThrow());
		assertEquals("d".repeat(64), Checksum.expectedFor(sums, "file-b").orElseThrow());
		// A short or malformed hash is not a checksum and must be ignored.
		assertTrue(Checksum.expectedFor("abc  file-c\n", "file-c").isEmpty());
	}

	// ------------------------------------------------------------------ media cache

	@Test
	void prunesTheOldestFilesWhenTheCacheIsFull(@TempDir Path tempDir) throws IOException {
		AppSettingsService settings = mock(AppSettingsService.class);
		when(settings.getInt(AppSettingKey.MUSIC_CACHE_MAX_MB)).thenReturn(1);
		MediaCache cache = new MediaCache(settings, tempDir);

		Path oldest = cache.dir().resolve("old.bin");
		Path newest = cache.dir().resolve("new.bin");
		Files.write(oldest, new byte[700 * 1024]);
		Files.write(newest, new byte[700 * 1024]);
		Files.setLastModifiedTime(oldest, java.nio.file.attribute.FileTime.fromMillis(1_000L));
		Files.setLastModifiedTime(newest, java.nio.file.attribute.FileTime.fromMillis(2_000_000L));

		int removed = cache.prune();

		assertEquals(1, removed, "only the oldest file has to go");
		assertFalse(Files.exists(oldest));
		assertTrue(Files.exists(newest));
		assertTrue(cache.size() <= 1024L * 1024L);
	}

	@Test
	void keepsEverythingWhenUnderTheCap(@TempDir Path tempDir) throws IOException {
		AppSettingsService settings = mock(AppSettingsService.class);
		when(settings.getInt(AppSettingKey.MUSIC_CACHE_MAX_MB)).thenReturn(10);
		MediaCache cache = new MediaCache(settings, tempDir);
		Files.write(cache.dir().resolve("track.bin"), new byte[1024]);

		assertEquals(0, cache.prune());
		assertEquals(1, cache.clear());
		assertEquals(0, cache.size());
	}

	// ------------------------------------------------------------------ installer

	@Test
	void seedsBundledEnginesOnlyOnce(@TempDir Path tempDir) throws IOException {
		Path dataDir = tempDir.resolve("data");
		Path bundle = tempDir.resolve("app/lib/app/engines");
		Files.createDirectories(bundle);
		Files.writeString(bundle.resolve("yt-dlp"), "binary");
		Files.createDirectories(bundle.resolve("ejs"));
		Files.writeString(bundle.resolve("ejs/solver.js"), "solver");

		String previous = System.getProperty("jpackage.app-path");
		System.setProperty("jpackage.app-path", tempDir.resolve("app/bin/BotDealer").toString());
		try {
			EngineInstaller installer = new EngineInstaller(dataDir);

			assertTrue(installer.hasBundledEngines());
			List<String> copied = installer.seedFromBundle();
			assertTrue(copied.contains("yt-dlp"));
			assertTrue(Files.isRegularFile(installer.ejsDir().resolve("solver.js")));
			assertTrue(installer.ytDlp().isPresent());

			// A second run must not overwrite an engine that may have been updated.
			Files.writeString(installer.ytDlp().orElseThrow(), "updated binary");
			assertTrue(installer.seedFromBundle().isEmpty());
			assertEquals("updated binary", Files.readString(installer.ytDlp().orElseThrow()));
		} finally {
			if (previous == null) {
				System.clearProperty("jpackage.app-path");
			} else {
				System.setProperty("jpackage.app-path", previous);
			}
		}
	}

	// ------------------------------------------------------------------ fallback matrix

	@Test
	void directModeOnlyUsesTheInProcessEngine() {
		FakeDirect direct = new FakeDirect(true, Outcome.TRACK);
		FakeResolver ytDlp = new FakeResolver(true);
		RecordingHandler handler = new RecordingHandler();

		router(MusicEngine.YOUTUBE_DIRECT, direct, ytDlp).load("query", handler);

		assertEquals(1, direct.calls);
		assertEquals(0, ytDlp.resolveCalls, "yt-dlp must not be touched in direct mode");
		assertTrue(handler.trackLoaded);
	}

	@Test
	void autoModeDoesNotTouchYtDlpWhenDirectSucceeds() {
		FakeDirect direct = new FakeDirect(true, Outcome.TRACK);
		FakeResolver ytDlp = new FakeResolver(true);
		RecordingHandler handler = new RecordingHandler();

		router(MusicEngine.AUTO, direct, ytDlp).load("query", handler);

		assertTrue(handler.trackLoaded);
		assertEquals(0, ytDlp.resolveCalls);
	}

	@Test
	void autoModeFallsBackWhenDirectFindsNothing() {
		// First the query finds nothing, then the resolved URL plays.
		FakeDirect direct = new FakeDirect(true, Outcome.NO_MATCHES, Outcome.TRACK);
		FakeResolver ytDlp = new FakeResolver(true);
		ytDlp.streamUrl = "https://stream.example/audio";
		RecordingHandler handler = new RecordingHandler();

		router(MusicEngine.AUTO, direct, ytDlp).load("query", handler);

		assertEquals(1, ytDlp.resolveCalls);
		assertEquals("https://stream.example/audio", direct.lastIdentifier);
		assertTrue(handler.trackLoaded);
	}

	@Test
	void autoModeFallsBackWhenDirectFails() {
		FakeDirect direct = new FakeDirect(true, Outcome.LOAD_FAILED, Outcome.TRACK);
		FakeResolver ytDlp = new FakeResolver(true);
		ytDlp.streamUrl = "https://stream.example/audio";
		RecordingHandler handler = new RecordingHandler();

		router(MusicEngine.AUTO, direct, ytDlp).load("query", handler);

		assertTrue(handler.trackLoaded);
	}

	@Test
	void downloadsIntoTheCacheWhenTheResolvedStreamCannotBePlayed() throws IOException {
		// The stream URL fails to play, so the router downloads and loads the file.
		FakeDirect direct = new FakeDirect(true, Outcome.LOAD_FAILED, Outcome.LOAD_FAILED, Outcome.TRACK);
		FakeResolver ytDlp = new FakeResolver(true);
		ytDlp.streamUrl = "https://stream.example/audio";
		Path downloaded = Files.createTempFile("track", ".webm");
		ytDlp.downloaded = downloaded;
		RecordingHandler handler = new RecordingHandler();

		router(MusicEngine.AUTO, direct, ytDlp).load("https://youtu.be/dQw4w9WgXcQ", handler);

		assertEquals(1, ytDlp.downloadCalls, "the second attempt must download");
		assertEquals(downloaded.toAbsolutePath().toString(), direct.lastIdentifier,
			"the cached file is loaded through the local source");
		assertTrue(handler.trackLoaded);
	}

	@Test
	void ytDlpModeSkipsTheDirectEngineEntirely() {
		FakeDirect direct = new FakeDirect(true, Outcome.TRACK);
		FakeResolver ytDlp = new FakeResolver(true);
		ytDlp.streamUrl = "https://stream.example/audio";
		RecordingHandler handler = new RecordingHandler();

		router(MusicEngine.YTDLP, direct, ytDlp).load("query", handler);

		assertEquals(1, ytDlp.resolveCalls);
		assertEquals(1, direct.calls, "only the resolved URL is handed to the player");
		assertEquals("https://stream.example/audio", direct.lastIdentifier);
	}

	@Test
	void reportsFailureWhenNoEngineIsAvailable() {
		FakeDirect direct = new FakeDirect(false, Outcome.TRACK);
		FakeResolver ytDlp = new FakeResolver(false);
		RecordingHandler handler = new RecordingHandler();

		router(MusicEngine.AUTO, direct, ytDlp).load("query", handler);

		assertTrue(handler.loadFailed, "the caller must hear about it");
		assertEquals(0, ytDlp.resolveCalls);
	}

	@Test
	void reportsFailureWhenYtDlpCannotResolveAnything() {
		FakeDirect direct = new FakeDirect(true, Outcome.NO_MATCHES);
		FakeResolver ytDlp = new FakeResolver(true);
		ytDlp.streamUrl = null;
		ytDlp.downloaded = null;
		RecordingHandler handler = new RecordingHandler();

		router(MusicEngine.AUTO, direct, ytDlp).load("query", handler);

		assertTrue(handler.noMatches);
	}

	@Test
	void reportsFailureWhenYtDlpIsMissingButRequired() {
		FakeDirect direct = new FakeDirect(true, Outcome.TRACK);
		FakeResolver ytDlp = new FakeResolver(false);
		RecordingHandler handler = new RecordingHandler();

		router(MusicEngine.YTDLP, direct, ytDlp).load("query", handler);

		assertTrue(handler.loadFailed);
	}

	@Test
	void engineStatusReflectsWhatIsAvailable() throws IOException {
		// The installer reports Deno from the file system, so give it a file to find.
		Files.createDirectories(tempDir.resolve("engines"));
		Files.writeString(tempDir.resolve("engines").resolve("deno"), "binary");
		FakeDirect direct = new FakeDirect(true, Outcome.TRACK);
		FakeResolver ytDlp = new FakeResolver(true);
		ytDlp.version = "2026.08.19";
		ytDlp.denoVersion = "deno 2.9.7";

		EngineStatus status = router(MusicEngine.AUTO, direct, ytDlp).status();

		assertTrue(status.directAvailable());
		assertTrue(status.ytDlpAvailable());
		assertTrue(status.denoAvailable());
		assertEquals("2026.08.19", status.ytDlpVersion());
		assertEquals("deno 2.9.7", status.denoVersion());
		assertEquals(MusicEngine.AUTO, status.mode());
		assertEquals("music.engine.status.both", status.summaryKey());
		assertTrue(status.anyAvailable());
	}

	@Test
	void engineStatusReportsWhenNothingIsUsable() {
		EngineStatus status = router(MusicEngine.AUTO, new FakeDirect(false, Outcome.TRACK),
			new FakeResolver(false)).status();

		assertFalse(status.anyAvailable());
		assertEquals("music.engine.status.none", status.summaryKey());
	}

	@Test
	void engineStatusCoversDirectOnlyAndYtDlpOnlySummaries() {
		EngineStatus directOnly = router(MusicEngine.YOUTUBE_DIRECT, new FakeDirect(true, Outcome.TRACK),
			new FakeResolver(false)).status();
		assertTrue(directOnly.anyAvailable());
		assertEquals("music.engine.status.directOnly", directOnly.summaryKey());

		EngineStatus ytDlpOnly = router(MusicEngine.YTDLP, new FakeDirect(false, Outcome.TRACK),
			new FakeResolver(true)).status();
		assertTrue(ytDlpOnly.anyAvailable());
		assertEquals("music.engine.status.ytDlpOnly", ytDlpOnly.summaryKey());
	}

	@Test
	void directModeThrowsResolutionExceptionWhenUnavailableAndForwardsPlaylists() {
		RecordingHandler handler = new RecordingHandler();

		ResolutionException missing = assertThrows(ResolutionException.class,
			() -> router(MusicEngine.YOUTUBE_DIRECT, null, new FakeResolver(true)).load("query", handler));
		assertEquals("music.error.directUnavailable", missing.messageKey());

		ResolutionException unavailable = assertThrows(ResolutionException.class,
			() -> router(MusicEngine.YOUTUBE_DIRECT, new FakeDirect(false, Outcome.TRACK),
				new FakeResolver(true)).load("query", handler));
		assertEquals("music.error.directUnavailable", unavailable.messageKey());

		router(MusicEngine.YOUTUBE_DIRECT, new FakeDirect(true, Outcome.PLAYLIST),
			new FakeResolver(false)).load("query", handler);
		assertTrue(handler.playlistLoaded);
	}

	@Test
	void autoModeForwardsPlaylistWithoutTouchingYtDlpAndFallsBackWhenDirectUnavailable() {
		FakeResolver ytDlp = new FakeResolver(true);
		ytDlp.streamUrl = "https://stream.example/audio";
		RecordingHandler playlistHandler = new RecordingHandler();

		router(MusicEngine.AUTO, new FakeDirect(true, Outcome.PLAYLIST), ytDlp).load("query", playlistHandler);
		assertTrue(playlistHandler.playlistLoaded);
		assertEquals(0, ytDlp.resolveCalls);

		// When direct engine is unavailable in AUTO mode, it delegates directly to yt-dlp.
		RecordingHandler fallbackHandler = new RecordingHandler();
		router(MusicEngine.AUTO, new FakeDirect(false, Outcome.TRACK), ytDlp).load("query", fallbackHandler);
		assertTrue(fallbackHandler.loadFailed);
	}

	@Test
	void autoModeFallsBackToCacheDownloadWhenResolvedStreamHasNoMatchesAndUsesVideoIdBaseName() throws IOException {
		FakeDirect direct = new FakeDirect(true, Outcome.NO_MATCHES, Outcome.NO_MATCHES, Outcome.TRACK);
		FakeResolver ytDlp = new FakeResolver(true);
		ytDlp.streamUrl = "https://stream.example/audio";
		Path downloaded = Files.createTempFile(tempDir, "cached", ".webm");
		ytDlp.downloaded = downloaded;
		RecordingHandler handler = new RecordingHandler();

		router(MusicEngine.AUTO, direct, ytDlp).load("https://www.youtube.com/watch?v=dQw4w9WgXcQ", handler);

		assertEquals(1, ytDlp.resolveCalls);
		assertEquals(1, ytDlp.downloadCalls);
		assertEquals("dQw4w9WgXcQ", ytDlp.lastBaseName);
		assertTrue(handler.trackLoaded);
	}

	@Test
	void ytDlpModeHandlesStreamPlaylistDirectMissingAndEmptyDownload() throws IOException {
		// Stream resolves to playlist.
		FakeDirect playlistDirect = new FakeDirect(true, Outcome.PLAYLIST);
		FakeResolver ytDlp = new FakeResolver(true);
		ytDlp.streamUrl = "https://stream.example/playlist";
		RecordingHandler playlistHandler = new RecordingHandler();
		router(MusicEngine.YTDLP, playlistDirect, ytDlp).load("query", playlistHandler);
		assertTrue(playlistHandler.playlistLoaded);

		// Direct engine missing in YTDLP mode reports loadFailed.
		RecordingHandler noDirectHandler = new RecordingHandler();
		router(MusicEngine.YTDLP, null, ytDlp).load("query", noDirectHandler);
		assertTrue(noDirectHandler.loadFailed);

		// Empty streamUrl falls back directly to download with deterministic hash baseName for plain search.
		FakeDirect trackDirect = new FakeDirect(true, Outcome.TRACK);
		ytDlp.streamUrl = null;
		Path downloaded = Files.createTempFile(tempDir, "dl", ".webm");
		ytDlp.downloaded = downloaded;
		RecordingHandler downloadHandler = new RecordingHandler();
		router(MusicEngine.YTDLP, trackDirect, ytDlp).load("daft punk", downloadHandler);
		assertTrue(downloadHandler.trackLoaded);
		assertEquals("track-" + Integer.toHexString("daft punk".hashCode()), ytDlp.lastBaseName);
		assertEquals("ytsearch1:daft punk", ytDlp.lastNormalizedTarget);

		// Failed download reports noMatches.
		ytDlp.downloaded = null;
		RecordingHandler emptyDownloadHandler = new RecordingHandler();
		router(MusicEngine.YTDLP, trackDirect, ytDlp).load("daft punk", emptyDownloadHandler);
		assertTrue(emptyDownloadHandler.noMatches);
	}

	@Test
	void testYtDlpNormalizesTargetAndDelegatesToResolver() {
		FakeResolver ytDlp = new FakeResolver(true);
		ytDlp.streamUrl = "https://stream.example/test";

		Optional<String> result = router(MusicEngine.AUTO, new FakeDirect(true, Outcome.TRACK), ytDlp)
			.testYtDlp("  daft punk  ");

		assertEquals(Optional.of("https://stream.example/test"), result);
		assertEquals("ytsearch1:daft punk", ytDlp.lastNormalizedTarget);
	}

	@Test
	void engineInstallerReportsPathsAndDisabledBundledAssetsCleanly() throws IOException {
		EngineInstaller installer = new EngineInstaller(BundledAssets.disabled(), tempDir.resolve("isolated"));

		assertFalse(installer.hasBundledEngines());
		assertTrue(installer.seedFromBundle().isEmpty());
		assertFalse(installer.isSeeded());
		assertNull(installer.paths().ytDlp());
		assertNull(installer.paths().deno());
		assertNull(installer.paths().ejsDir());
		assertEquals(tempDir.resolve("isolated").resolve("cache"), installer.cacheDir());

		Files.createDirectories(installer.ejsDir());
		Files.writeString(installer.enginesDir().resolve(installer.ytDlpFileName()), "yt");
		Files.writeString(installer.enginesDir().resolve(installer.denoFileName()), "dn");

		assertTrue(installer.isSeeded());
		assertTrue(installer.ytDlp().isPresent());
		assertTrue(installer.deno().isPresent());
		assertEquals(installer.ejsDir(), installer.paths().ejsDir());
		assertTrue(new FakeDirect(false, Outcome.TRACK).describe().isEmpty());
	}

	/**
	 * BUG-MUSIC-09: ProcessRunner.run() reads stdout/stderr to EOF before waitFor(timeout),
	 * so a process that sleeps/hangs with open stdout fails to time out.
	 */
	@Test
	void processRunnerKillsASleepingProcessThatExceedsTimeout() throws IOException {
		Path sleeper = tempDir.resolve("Sleeper.java");
		Files.writeString(sleeper, """
			public class Sleeper {
				public static void main(String[] args) throws Exception {
					Thread.sleep(2000);
				}
			}
			""");

		ProcessRunner.Result result = ProcessRunner.run(
			List.of(javaBinary(), sleeper.toString()), Duration.ofMillis(150));

		assertTrue(result.timedOut(), "ProcessRunner must enforce the timeout even when stdout stays open");
		assertFalse(result.ok());
	}

	/**
	 * BUG-MUSIC-05a: EngineRouter in YOUTUBE_DIRECT and AUTO modes passes raw unvalidated queries
	 * straight to DirectLoaderImpl (which registers LocalAudioSourceManager and HttpAudioSourceManager),
	 * allowing local file reads and arbitrary HTTP SSRF.
	 */
	@Test
	void directAndAutoRejectLocalFilePathsAndNonYouTubeHttpUrls() throws Exception {
		Path secretWav = tempDir.resolve("secret.wav");
		short[] samples = new short[4410];
		for (int i = 0; i < samples.length; i++) {
			samples[i] = (short) (Math.sin(i / 10.0) * 1000);
		}
		WavWriter.writeMono16(secretWav, samples, 22050);

		AtomicBoolean ssrfHit = new AtomicBoolean(false);
		try (ServerSocket server = new ServerSocket(0, 5, InetAddress.getLoopbackAddress())) {
			Thread listener = Thread.ofVirtual().start(() -> {
				while (!server.isClosed()) {
					try (Socket _ = server.accept()) {
						ssrfHit.set(true);
					} catch (IOException ignored) {
						break;
					}
				}
			});

			DirectLoaderImpl realDirect = new DirectLoaderImpl();
			try {
				String httpUrl = "http://127.0.0.1:" + server.getLocalPort() + "/secret.wav";
				String localPath = secretWav.toAbsolutePath().toString();

				for (MusicEngine engine : List.of(MusicEngine.YOUTUBE_DIRECT, MusicEngine.AUTO)) {
					for (String unsafeTarget : List.of(httpUrl, localPath)) {
						EngineRouter router = router(engine, realDirect, new FakeResolver(false));
						CompletableFuture<String> outcome = new CompletableFuture<>();
						try {
							router.load(unsafeTarget, new AudioLoadResultHandler() {
								@Override
								public void trackLoaded(AudioTrack track) {
									outcome.complete("trackLoaded");
								}

								@Override
								public void playlistLoaded(AudioPlaylist playlist) {
									outcome.complete("playlistLoaded");
								}

								@Override
								public void noMatches() {
									outcome.complete("noMatches");
								}

								@Override
								public void loadFailed(FriendlyException exception) {
									outcome.complete("loadFailed");
								}
							});
						} catch (BetValidationException e) {
							outcome.complete("rejected:" + e.messageKey());
						}

						String result = outcome.get(5, TimeUnit.SECONDS);
						assertFalse(ssrfHit.get(), engine + " must not contact non-YouTube URL " + unsafeTarget);
						assertTrue(result.startsWith("rejected:") || "loadFailed".equals(result),
							engine + " must reject unsafe target " + unsafeTarget + " but got " + result);
					}
				}
			} finally {
				realDirect.shutdown();
				server.close();
				listener.join(1000);
			}
		}
	}

	/**
	 * BUG-MUSIC-05b: In AUTO mode, an invalid query rejected by YtDlpTargets.normalize() during
	 * async fallback must still invoke handler.loadFailed (or fail synchronously) instead of
	 * throwing an uncaught BetValidationException on the loader thread.
	 */
	@Test
	void autoModeHandlesInvalidQueryWithoutDroppingAsyncCallback() throws Exception {
		ExecutorService asyncPool = Executors.newSingleThreadExecutor();
		try {
			DirectLoader asyncNoMatchDirect = new DirectLoader() {
				@Override
				public void load(String identifier, AudioLoadResultHandler handler) {
					asyncPool.submit(handler::noMatches);
				}

				@Override
				public boolean isAvailable() {
					return true;
				}

				@Override
				public List<String> sourceNames() {
					return List.of("youtube");
				}
			};

			EngineRouter router = router(MusicEngine.AUTO, asyncNoMatchDirect, new FakeResolver(true));
			CompletableFuture<String> outcome = new CompletableFuture<>();
			try {
				router.load("https://evil.example.com/audio", new AudioLoadResultHandler() {
					@Override
					public void trackLoaded(AudioTrack track) {
						outcome.complete("trackLoaded");
					}

					@Override
					public void playlistLoaded(AudioPlaylist playlist) {
						outcome.complete("playlistLoaded");
					}

					@Override
					public void noMatches() {
						outcome.complete("noMatches");
					}

					@Override
					public void loadFailed(FriendlyException exception) {
						outcome.complete("loadFailed");
					}
				});
			} catch (BetValidationException e) {
				outcome.complete("rejected:" + e.messageKey());
			}

			String result = outcome.get(2, TimeUnit.SECONDS);
			assertTrue(result.startsWith("rejected:") || "loadFailed".equals(result));
		} finally {
			asyncPool.shutdownNow();
		}
	}

	// ------------------------------------------------------------------ fixtures

	@TempDir
	Path tempDir;

	@SuppressWarnings("unchecked")
	private EngineRouter router(MusicEngine mode, DirectLoader direct, StreamResolver ytDlp) {
		AppSettingsService settings = mock(AppSettingsService.class);
		when(settings.get(AppSettingKey.MUSIC_ENGINE)).thenReturn(mode.name());
		when(settings.getInt(AppSettingKey.MUSIC_CACHE_MAX_MB)).thenReturn(2048);
		ObjectProvider<DirectLoader> provider = mock(ObjectProvider.class);
		when(provider.getIfAvailable()).thenReturn(direct);
		return new EngineRouter(settings, ytDlp, new EngineInstaller(tempDir), provider);
	}

	private static String javaBinary() {
		return Path.of(System.getProperty("java.home"), "bin", "java").toString();
	}

	private enum Outcome {
		TRACK,
		PLAYLIST,
		NO_MATCHES,
		LOAD_FAILED
	}

	/** Direct loader stub that replays a scripted outcome and records calls. */
	private static final class FakeDirect implements DirectLoader {

		private final boolean available;
		private final List<Outcome> script;
		private int calls;
		private String lastIdentifier;

		private FakeDirect(boolean available, Outcome... script) {
			this.available = available;
			this.script = List.of(script);
		}

		@Override
		public void load(String identifier, AudioLoadResultHandler handler) {
			int index = Math.min(calls, script.size() - 1);
			Outcome outcome = script.get(index);
			calls++;
			lastIdentifier = identifier;
			switch (outcome) {
				case TRACK -> handler.trackLoaded(mock(AudioTrack.class));
				case PLAYLIST -> handler.playlistLoaded(mock(AudioPlaylist.class));
				case NO_MATCHES -> handler.noMatches();
				case LOAD_FAILED -> handler.loadFailed(
					new com.sedmelluq.discord.lavaplayer.tools.FriendlyException("boom",
						com.sedmelluq.discord.lavaplayer.tools.FriendlyException.Severity.COMMON,
						new IllegalStateException("boom")));
			}
		}

		@Override
		public boolean isAvailable() {
			return available;
		}

		@Override
		public List<String> sourceNames() {
			return List.of("youtube");
		}
	}

	/** yt-dlp stub: never spawns a process. */
	private static final class FakeResolver implements StreamResolver {

		private final boolean available;
		private String streamUrl;
		private Path downloaded;
		private String version = "";
		private String denoVersion = "";
		private int resolveCalls;
		private int downloadCalls;
		private String lastNormalizedTarget;
		private String lastBaseName;

		private FakeResolver(boolean available) {
			this.available = available;
		}

		@Override
		public boolean isAvailable() {
			return available;
		}

		@Override
		public java.util.Optional<String> resolveStreamUrl(String normalizedTarget) {
			resolveCalls++;
			lastNormalizedTarget = normalizedTarget;
			return java.util.Optional.ofNullable(streamUrl);
		}

		@Override
		public java.util.Optional<Path> download(String normalizedTarget, String baseName) {
			downloadCalls++;
			lastNormalizedTarget = normalizedTarget;
			lastBaseName = baseName;
			return java.util.Optional.ofNullable(downloaded);
		}

		@Override
		public java.util.Optional<String> version() {
			return version.isBlank() ? java.util.Optional.empty() : java.util.Optional.of(version);
		}

		@Override
		public java.util.Optional<String> denoVersion() {
			return denoVersion.isBlank() ? java.util.Optional.empty() : java.util.Optional.of(denoVersion);
		}
	}

	/** Records which callback the router ended up calling. */
	private static final class RecordingHandler implements AudioLoadResultHandler {

		private boolean trackLoaded;
		private boolean playlistLoaded;
		private boolean noMatches;
		private boolean loadFailed;

		@Override
		public void trackLoaded(AudioTrack track) {
			trackLoaded = true;
		}

		@Override
		public void playlistLoaded(AudioPlaylist playlist) {
			playlistLoaded = true;
		}

		@Override
		public void noMatches() {
			noMatches = true;
		}

		@Override
		public void loadFailed(com.sedmelluq.discord.lavaplayer.tools.FriendlyException exception) {
			loadFailed = true;
		}
	}
}
