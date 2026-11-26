/*
 * BotDealer - Copyright (C) 2026 Sebastián García - GPL-3.0 (see LICENSE).
 */
package souris.botdealer.service.music.engine;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Optional;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.DisabledOnOs;
import org.junit.jupiter.api.condition.OS;
import org.junit.jupiter.api.io.TempDir;
import souris.botdealer.config.BundledAssets;
import souris.botdealer.settings.AppSettingKey;
import souris.botdealer.settings.AppSettingsService;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/**
 * Tests {@link YtDlpResolver} command execution, output parsing, error/exit handling,
 * version probing and cache placement integration.
 */
class YtDlpResolverTest {

	@TempDir
	Path tempDir;

	private AppSettingsService settings;
	private EngineInstaller installer;
	private MediaCache cache;
	private YtDlpResolver resolver;

	@BeforeEach
	void setUp() {
		settings = mock(AppSettingsService.class);
		when(settings.getInt(AppSettingKey.MUSIC_CACHE_MAX_MB)).thenReturn(1);
		installer = new EngineInstaller(BundledAssets.disabled(), tempDir);
		cache = new MediaCache(settings, tempDir);
		resolver = new YtDlpResolver(installer, cache);
	}

	@Test
	void returnsEmptyWhenBinariesAreMissing() {
		assertThat(resolver.isAvailable()).isFalse();
		assertThat(resolver.resolveStreamUrl("ytsearch1:daft punk")).isEmpty();
		assertThat(resolver.download("ytsearch1:daft punk", "track1")).isEmpty();
		assertThat(resolver.version()).isEmpty();
		assertThat(resolver.denoVersion()).isEmpty();
	}

	@Test
	@DisabledOnOs(OS.WINDOWS)
	void resolveStreamUrlHandlesSuccessBlankLinesNonHttpOutputAndErrors() throws IOException {
		installFakeYtDlp("""
			#!/bin/sh
			echo ""
			echo "https://stream.example/audio?mime=webm"
			""");

		assertThat(resolver.isAvailable()).isTrue();
		assertThat(resolver.resolveStreamUrl("ytsearch1:daft punk"))
			.contains("https://stream.example/audio?mime=webm");

		installFakeYtDlp("""
			#!/bin/sh
			echo "not-a-url"
			""");
		assertThat(resolver.resolveStreamUrl("ytsearch1:daft punk")).isEmpty();

		installFakeYtDlp("""
			#!/bin/sh
			echo "ERROR: Video unavailable" >&2
			exit 1
			""");
		assertThat(resolver.resolveStreamUrl("ytsearch1:daft punk")).isEmpty();
	}

	@Test
	@DisabledOnOs(OS.WINDOWS)
	void versionAndDenoVersionReturnStrippedFirstLineOrEmptyOnFailureOrBlank() throws IOException {
		installFakeYtDlp("""
			#!/bin/sh
			echo ""
			echo "  2026.10.01  "
			echo "extra line"
			""");
		installFakeDeno("""
			#!/bin/sh
			echo "deno 2.9.7 (release, x86_64-unknown-linux-gnu)"
			echo "v8 13.0"
			""");

		assertThat(resolver.version()).contains("2026.10.01");
		assertThat(resolver.denoVersion()).contains("deno 2.9.7 (release, x86_64-unknown-linux-gnu)");

		installFakeYtDlp("#!/bin/sh\nexit 2\n");
		installFakeDeno("#!/bin/sh\necho \"   \"\n");

		assertThat(resolver.version()).isEmpty();
		assertThat(resolver.denoVersion()).isEmpty();
	}

	@Test
	@DisabledOnOs(OS.WINDOWS)
	void downloadReturnsLastExistingRegularFileAndRejectsFailureOrMissingOutput() throws IOException {
		Path realOutput = cache.dir().resolve("manual.webm");
		Files.writeString(realOutput, "audio-bytes");

		installFakeYtDlp("""
			#!/bin/sh
			echo "some warning line"
			echo "%s"
			echo "/does/not/exist/ghost.webm"
			""".formatted(realOutput.toString()));

		Optional<Path> result = resolver.download("ytsearch1:daft punk", "manual");
		assertThat(result).contains(realOutput);

		installFakeYtDlp("""
			#!/bin/sh
			echo "ERROR: HTTP 403" >&2
			exit 1
			""");
		assertThat(resolver.download("ytsearch1:daft punk", "manual")).isEmpty();
	}

	/**
	 * BUG-MUSIC-03: YtDlpResolver.download must write downloaded files into MediaCache.dir()
	 * (<dataDir>/cache/media) rather than <dataDir>/cache so cache.size() and cache.prune()
	 * actually track and evict downloaded audio.
	 */
	@Test
	@DisabledOnOs(OS.WINDOWS)
	void downloadPlacesAudioInsideMediaCacheDirectorySoSizeAndPruneEnforceCap() throws IOException {
		// Fake yt-dlp honors the -o template argument just like real yt-dlp.
		installFakeYtDlp("""
			#!/bin/sh
			OUT=""
			while [ "$#" -gt 0 ]; do
			  if [ "$1" = "-o" ]; then
			    OUT="$2"
			    shift 2
			    continue
			  fi
			  shift
			done
			FILE=$(printf '%s' "$OUT" | sed 's/%(ext)s/webm/')
			mkdir -p "$(dirname "$FILE")"
			dd if=/dev/zero of="$FILE" bs=1024 count=700 2>/dev/null
			echo "$FILE"
			""");

		Optional<Path> first = resolver.download("https://youtu.be/track01", "track01");
		assertThat(first).isPresent();
		assertThat(first.orElseThrow().toAbsolutePath().normalize().getParent())
			.as("Downloaded track must live inside MediaCache.dir()")
			.isEqualTo(cache.dir().toAbsolutePath().normalize());
		assertThat(cache.size()).isEqualTo(700L * 1024L);

		Optional<Path> second = resolver.download("https://youtu.be/track02", "track02");
		assertThat(second).isPresent();
		assertThat(cache.size()).isLessThanOrEqualTo(1024L * 1024L);
	}

	/**
	 * BUG-MUSIC-04b: YtDlpResolver.download must refuse path traversal in baseName and
	 * never return a file outside MediaCache.dir().
	 */
	@Test
	@DisabledOnOs(OS.WINDOWS)
	void downloadRejectsPathTraversalInBaseName() throws IOException {
		Path outside = tempDir.resolve("outside.webm");
		Files.writeString(outside, "outside");
		installFakeYtDlp("""
			#!/bin/sh
			echo "%s"
			""".formatted(outside.toString()));

		try {
			Optional<Path> result = resolver.download("https://youtu.be/dQw4w9WgXcQ", "../../outside");
			if (result.isPresent()) {
				assertThat(result.orElseThrow().toAbsolutePath().normalize().getParent())
					.isEqualTo(cache.dir().toAbsolutePath().normalize());
			}
		} catch (IllegalArgumentException expected) {
			// Rejecting path traversal in baseName is also valid.
		}
	}

	private void installFakeYtDlp(String script) throws IOException {
		Files.createDirectories(installer.enginesDir());
		Path bin = installer.enginesDir().resolve(installer.ytDlpFileName());
		Files.writeString(bin, script);
		EngineInstaller.makeExecutable(bin);
	}

	private void installFakeDeno(String script) throws IOException {
		Files.createDirectories(installer.enginesDir());
		Path bin = installer.enginesDir().resolve(installer.denoFileName());
		Files.writeString(bin, script);
		EngineInstaller.makeExecutable(bin);
	}
}
