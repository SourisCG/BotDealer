/*
 * BotDealer - Copyright (C) 2026 Sebastián García - GPL-3.0 (see LICENSE).
 */
package souris.botdealer.service.music.engine;

import java.util.List;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import souris.botdealer.service.betting.BetValidationException;

import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Input vetting for the yt-dlp engine. Everything here is a security boundary: a query
 * that slips through becomes a command-line argument.
 */
class YtDlpTargetsTest {

	@Test
	void plainTextBecomesASingleResultSearch() {
		assertEquals("ytsearch1:daft punk", YtDlpTargets.normalize("daft punk"));
		assertEquals("ytsearch1:spaced", YtDlpTargets.normalize("  spaced  "));
	}

	@Test
	void allowedYouTubeUrlsPassThrough() {
		assertEquals("https://www.youtube.com/watch?v=dQw4w9WgXcQ",
			YtDlpTargets.normalize("https://www.youtube.com/watch?v=dQw4w9WgXcQ"));
		assertEquals("https://youtu.be/dQw4w9WgXcQ", YtDlpTargets.normalize("https://youtu.be/dQw4w9WgXcQ"));
		assertEquals("https://music.youtube.com/watch?v=abc123", YtDlpTargets.normalize(
			"https://music.youtube.com/watch?v=abc123"));
	}

	@Test
	void rejectsOtherHostsAndSchemes() {
		// A non-YouTube host could stream anything; file:// would read the local disk.
		assertEquals("music.error.unsupportedHost", keyOf(
			assertThrows(BetValidationException.class,
				() -> YtDlpTargets.normalize("https://evil.example.com/audio"))));
		assertEquals("music.error.invalidQuery", keyOf(
			assertThrows(BetValidationException.class, () -> YtDlpTargets.normalize("file:///etc/passwd"))));
		assertEquals("music.error.invalidQuery", keyOf(
			assertThrows(BetValidationException.class, () -> YtDlpTargets.normalize("ftp://host/file"))));
	}

	@Test
	void rejectsFlagInjectionAndPaths() {
		// These would otherwise be read by yt-dlp as options, not as a search term.
		assertEquals("music.error.invalidQuery", keyOf(
			assertThrows(BetValidationException.class, () -> YtDlpTargets.normalize("--exec=rm -rf /"))));
		assertEquals("music.error.invalidQuery", keyOf(
			assertThrows(BetValidationException.class, () -> YtDlpTargets.normalize("-o/tmp/x"))));
		assertEquals("music.error.invalidQuery", keyOf(
			assertThrows(BetValidationException.class, () -> YtDlpTargets.normalize("/etc/shadow"))));
	}

	@Test
	void rejectsControlCharactersAndAbsurdLength() {
		assertEquals("music.error.invalidQuery", keyOf(
			assertThrows(BetValidationException.class, () -> YtDlpTargets.normalize("bad\nnewline"))));
		assertEquals("music.error.queryTooLong", keyOf(
			assertThrows(BetValidationException.class, () -> YtDlpTargets.normalize("x".repeat(501)))));
	}

	@Test
	void rejectsEmptyInput() {
		assertEquals("music.error.emptyQuery", keyOf(
			assertThrows(BetValidationException.class, () -> YtDlpTargets.normalize("   "))));
		assertEquals("music.error.emptyQuery", keyOf(
			assertThrows(BetValidationException.class, () -> YtDlpTargets.normalize(null))));
	}

	@Test
	void extractsVideoIdsForCacheNaming() {
		assertEquals("dQw4w9WgXcQ",
			YtDlpTargets.videoId("https://www.youtube.com/watch?v=dQw4w9WgXcQ&t=10").orElseThrow());
		assertEquals("dQw4w9WgXcQ", YtDlpTargets.videoId("https://youtu.be/dQw4w9WgXcQ").orElseThrow());
		assertTrue(YtDlpTargets.videoId("https://www.youtube.com/playlist?list=PL123").isEmpty());
		assertTrue(YtDlpTargets.videoId("just a search").isEmpty());
	}

	@Test
	void detectsUrlsWithoutTrustingThem() {
		assertTrue(YtDlpTargets.looksLikeUrl("https://youtu.be/x"));
		assertTrue(YtDlpTargets.looksLikeUrl("HTTP://youtu.be/x"));
		assertTrue(!YtDlpTargets.looksLikeUrl("daft punk"));
	}

	@Test
	void commandAlwaysSeparatesOptionsFromTheTarget(@TempDir Path tempDir) {
		YtDlpPaths paths = new YtDlpPaths(tempDir.resolve("yt-dlp"), tempDir.resolve("deno"),
			tempDir.resolve("ejs"), tempDir);

		List<String> args = YtDlpCommandBuilder.resolveStreamUrl(paths, "ytsearch1:test");

		int separator = args.indexOf("--");
		assertTrue(separator > 0, "the -- separator must be present");
		assertEquals("ytsearch1:test", args.get(separator + 1), "the target must come after --");
		assertEquals(args.size() - 1, separator + 1, "nothing may follow the target");
	}

	@Test
	void commandDisablesUserConfigAndRemoteComponents(@TempDir Path tempDir) {
		YtDlpPaths paths = new YtDlpPaths(tempDir.resolve("yt-dlp"), tempDir.resolve("deno"),
			tempDir.resolve("ejs"), tempDir);

		List<String> args = YtDlpCommandBuilder.downloadAudio(paths, "ytsearch1:test", "abc");

		assertTrue(args.contains("--ignore-config"), "a user config must not change behaviour");
		assertTrue(args.contains("--remote-components"));
		assertEquals(YtDlpCommandBuilder.REMOTE_COMPONENTS, args.get(args.indexOf("--remote-components") + 1),
			"the official challenge solver must be enabled, or most formats are unavailable");
		assertTrue(args.contains("--js-runtimes"), "the bundled JS runtime must be passed explicitly");
		assertTrue(args.contains("--plugin-dirs"), "the pre-bundled solver directory must be passed");
		assertTrue(args.contains("--extractor-args"));
		assertEquals(YtDlpCommandBuilder.CLIENTS, args.get(args.indexOf("--extractor-args") + 1),
			"clients without a PO-token requirement must be preferred");
	}

	@Test
	void commandOmitsOptionalPathsWhenMissing(@TempDir Path tempDir) {
		YtDlpPaths paths = new YtDlpPaths(tempDir.resolve("yt-dlp"), null, null, tempDir);

		List<String> args = YtDlpCommandBuilder.resolveStreamUrl(paths, "ytsearch1:test");

		assertTrue(!args.contains("--js-runtimes"));
		assertTrue(!args.contains("--plugin-dirs"));
	}

	private static String keyOf(BetValidationException exception) {
		return exception.messageKey();
	}

	@Test
	void rejectsAdditionalFlagInjectionAndPathForms() {
		for (String bad : List.of(
			"--",
			"-f best",
			"  --postprocessor-args=ffmpeg:-i /etc/passwd  ",
			"-x",
			"//evil.example.com/path",
			"ytsearch1:foo",
			"scsearch:foo",
			"javascript:alert(1)",
			"data:text/plain,hello",
			"C:\\Windows\\System32\\calc.exe",
			"Re:Zero OST")) {
			assertEquals("music.error.invalidQuery", keyOf(
				assertThrows(BetValidationException.class, () -> YtDlpTargets.normalize(bad), bad)));
		}
	}

	@Test
	void rejectsNullBytesTabsCarriageReturnsAndEscInQueriesAndUrls() {
		for (String bad : List.of(
			"song\0name",
			"https://youtu.be/dQw4w9WgXcQ\0",
			"song\rname",
			"song\tname",
			"song\u001b[31mred",
			"song\u007fname",
			"https://www.youtube.com/watch?v=abc\ndef")) {
			assertEquals("music.error.invalidQuery", keyOf(
				assertThrows(BetValidationException.class, () -> YtDlpTargets.normalize(bad), bad)));
		}
	}

	@Test
	void enforcesExactFiveHundredCharBoundaryAfterStripping() {
		String exact500 = "  " + "a".repeat(500) + "  ";
		assertEquals("ytsearch1:" + "a".repeat(500), YtDlpTargets.normalize(exact500));

		String over500 = "a".repeat(501);
		assertEquals("music.error.queryTooLong", keyOf(
			assertThrows(BetValidationException.class, () -> YtDlpTargets.normalize(over500))));
	}

	@Test
	void validatesAllowedHostsStrictlyAndRejectsSpoofedOrWeirdUrls() {
		for (String allowed : List.of(
			"https://youtube.com/watch?v=dQw4w9WgXcQ",
			"http://m.youtube.com/watch?v=dQw4w9WgXcQ",
			"https://www.youtu.be/dQw4w9WgXcQ",
			"HTTPS://WWW.YOUTUBE.COM/playlist?list=PL12345",
			"https://www.youtube.com/watch?v=dQw4w9WgXcQ&list=PL12345",
			"https://www.youtube.com:443/watch?v=dQw4w9WgXcQ#t=10")) {
			assertEquals(allowed, YtDlpTargets.normalize(allowed));
		}

		for (String unsupported : List.of(
			"https://youtube.com.evil.com/watch?v=dQw4w9WgXcQ",
			"https://evil-youtu.be/dQw4w9WgXcQ",
			"https://notyoutube.com/watch?v=dQw4w9WgXcQ",
			"http://127.0.0.1:8080/audio.mp3",
			"http://[::1]/audio.mp3",
			"https:///watch?v=dQw4w9WgXcQ")) {
			assertEquals("music.error.unsupportedHost", keyOf(
				assertThrows(BetValidationException.class, () -> YtDlpTargets.normalize(unsupported), unsupported)));
		}

		assertEquals("music.error.invalidQuery", keyOf(
			assertThrows(BetValidationException.class,
				() -> YtDlpTargets.normalize("https://www.youtube.com/watch?v=bad space"))));
	}

	@Test
	void videoIdHandlesQueryOrderingLengthsAndWeirdInputs() {
		assertEquals("dQw4w9WgXcQ",
			YtDlpTargets.videoId("https://www.youtube.com/watch?list=PL1&v=dQw4w9WgXcQ&t=30").orElseThrow());
		assertEquals("dQw4w9WgXcQ",
			YtDlpTargets.videoId("https://youtu.be/dQw4w9WgXcQ?si=abcdef").orElseThrow());
		assertTrue(YtDlpTargets.videoId("https://www.youtube.com/watch?v=short").isEmpty());
		assertTrue(YtDlpTargets.videoId("https://www.youtube.com/watch?v=" + "a".repeat(21)).isEmpty());
		assertTrue(YtDlpTargets.videoId("https://www.youtube.com/watch?v=bad$id!").isEmpty());
		assertTrue(YtDlpTargets.videoId("not a valid uri ::: ").isEmpty());
	}

	@Test
	void looksLikeUrlHandlesNullBlankAndLeadingWhitespace() {
		assertTrue(!YtDlpTargets.looksLikeUrl(null));
		assertTrue(!YtDlpTargets.looksLikeUrl("   "));
		assertTrue(YtDlpTargets.looksLikeUrl("  https://youtu.be/abc123  "));
	}

	@Test
	void commandBuilderBuildsDownloadAndVersionCommandsAndPathsFlags(@TempDir Path tempDir) {
		Path ytDlp = tempDir.resolve("yt-dlp");
		Path deno = tempDir.resolve("deno");
		Path cacheDir = tempDir.resolve("cache");
		YtDlpPaths paths = new YtDlpPaths(ytDlp, deno, null, cacheDir);

		assertTrue(paths.hasYtDlp());
		assertTrue(paths.hasDeno());
		assertTrue(!new YtDlpPaths(null, null, null, cacheDir).hasYtDlp());
		assertTrue(!new YtDlpPaths(ytDlp, null, null, cacheDir).hasDeno());

		List<String> downloadArgs = YtDlpCommandBuilder.downloadAudio(paths, "ytsearch1:daft punk", "track1");
		int separator = downloadArgs.indexOf("--");
		assertTrue(separator > 0);
		assertEquals("ytsearch1:daft punk", downloadArgs.get(separator + 1));
		assertEquals(downloadArgs.size() - 1, separator + 1);
		assertTrue(downloadArgs.contains("--no-playlist"));
		assertTrue(downloadArgs.contains("--no-progress"));
		assertTrue(downloadArgs.contains("--no-colors"));
		assertEquals(cacheDir.resolve("track1.%(ext)s").toString(),
			downloadArgs.get(downloadArgs.indexOf("-o") + 1));
		assertEquals("after_move:filepath", downloadArgs.get(downloadArgs.indexOf("--print") + 1));

		assertEquals(List.of(ytDlp.toString(), "--version", "--ignore-config"),
			YtDlpCommandBuilder.version(ytDlp));
		assertEquals(List.of(deno.toString(), "--version"),
			YtDlpCommandBuilder.denoVersion(deno));
	}
}
