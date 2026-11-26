/*
 * BotDealer - Copyright (C) 2026 Sebastián García - GPL-3.0 (see LICENSE).
 */
package souris.botdealer.diagnostics;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

import souris.botdealer.net.HttpFetcher;
import souris.botdealer.net.HttpFetcherImpl;
import souris.botdealer.service.music.engine.EngineAssets;
import souris.botdealer.service.music.engine.EngineInstaller;
import souris.botdealer.service.tts.VoiceCatalog;

/**
 * Build-time helper that downloads bundled Piper voices (embedded inside the jar) and
 * external yt-dlp/Deno binaries (shipped in native installers).
 *
 * <p>Modes:</p>
 * <ul>
 *   <li>{@code --voices-only <dir>} — caches bundled voices in {@code .cache/bundled-voices},
 *       copies them into {@code <dir>}, and writes {@code <dir>/manifest.txt}.</li>
 *   <li>{@code --engines-only <dir>} — places {@code yt-dlp} and {@code deno} under
 *       {@code <dir>/engines}.</li>
 *   <li>{@code <dir>} — fetches both {@code <dir>/voices} and {@code <dir>/engines}.</li>
 * </ul>
 */
public final class AssetFetcher {

	private static final ObjectMapperHolder MAPPER = new ObjectMapperHolder();
	private static final Path VOICE_CACHE_DIR = Path.of(".cache", "bundled-voices");

	private AssetFetcher() {
	}

	public static void main(String[] args) {
		if (args.length < 1) {
			System.err.println("usage: AssetFetcher [--voices-only|--engines-only] <dir>");
			System.exit(2);
		}
		String mode = "all";
		Path targetDir;
		if ("--voices-only".equals(args[0]) || "--engines-only".equals(args[0])) {
			if (args.length < 2) {
				System.err.println("usage: AssetFetcher " + args[0] + " <dir>");
				System.exit(2);
			}
			mode = args[0];
			targetDir = Path.of(args[1]);
		} else {
			targetDir = Path.of(args[0]);
		}

		HttpFetcher fetcher = new HttpFetcherImpl();
		int failures = 0;

		try {
			switch (mode) {
				case "--voices-only" -> failures += fetchVoices(fetcher, targetDir, true);
				case "--engines-only" -> failures += fetchEngines(fetcher, targetDir.resolve("engines"));
				default -> {
					failures += fetchVoices(fetcher, targetDir.resolve("voices"), false);
					failures += fetchEngines(fetcher, targetDir.resolve("engines"));
				}
			}
		} catch (Exception e) {
			System.err.println("Asset fetching failed: " + e);
			System.exit(1);
		}

		if (failures > 0) {
			System.err.println(failures + " asset(s) could not be prepared");
			System.exit(1);
		}
		System.out.println("Bundled assets are ready under " + targetDir.toAbsolutePath());
	}

	// ------------------------------------------------------------------ voices

	private static int fetchVoices(HttpFetcher fetcher, Path voicesDir, boolean writeManifest) throws IOException {
		Files.createDirectories(voicesDir);
		Files.createDirectories(VOICE_CACHE_DIR);
		int failures = 0;
		List<VoiceCatalog.CatalogVoice> bundled = new VoiceCatalog(MAPPER.get()).bundled();
		if (bundled.isEmpty()) {
			System.err.println("The voice catalog lists no bundled voices");
			return 1;
		}
		List<String> manifestEntries = new ArrayList<>();
		for (VoiceCatalog.CatalogVoice voice : bundled) {
			String modelName = voice.id() + ".onnx";
			String configName = voice.id() + ".onnx.json";
			failures += fetchCachedVoiceFile(fetcher, voice.modelUrl(),
				VOICE_CACHE_DIR.resolve(modelName), voicesDir.resolve(modelName), voice.sizeBytes());
			failures += fetchCachedVoiceFile(fetcher, voice.configUrl(),
				VOICE_CACHE_DIR.resolve(configName), voicesDir.resolve(configName), 0);
			manifestEntries.add(modelName);
			manifestEntries.add(configName);
		}
		if (writeManifest && failures == 0) {
			Collections.sort(manifestEntries);
			Files.writeString(voicesDir.resolve("manifest.txt"),
				String.join("\n", manifestEntries) + "\n", StandardCharsets.UTF_8);
		}
		return failures;
	}

	private static int fetchCachedVoiceFile(HttpFetcher fetcher, String url, Path cacheTarget,
			Path outputTarget, long expectedSize) {
		try {
			if (!isUsable(cacheTarget, expectedSize)) {
				System.out.println("  fetching " + cacheTarget.getFileName());
				fetcher.download(url, cacheTarget);
				if (expectedSize > 0 && Files.size(cacheTarget) < expectedSize / 2) {
					System.err.println("  truncated: " + cacheTarget.getFileName());
					Files.deleteIfExists(cacheTarget);
					return 1;
				}
			} else {
				System.out.println("  cached  " + cacheTarget.getFileName());
			}
			if (!isUsable(outputTarget, expectedSize)
					|| Files.size(outputTarget) != Files.size(cacheTarget)) {
				Files.copy(cacheTarget, outputTarget, StandardCopyOption.REPLACE_EXISTING);
			}
			return 0;
		} catch (IOException e) {
			System.err.println("  failed: " + cacheTarget.getFileName() + " (" + e.getMessage() + ")");
			return 1;
		}
	}

	// ------------------------------------------------------------------ engines

	private static int fetchEngines(HttpFetcher fetcher, Path enginesDir) throws IOException {
		Files.createDirectories(enginesDir);
		int failures = 0;

		var ytDlpAsset = EngineAssets.ytDlpAssetName();
		if (ytDlpAsset.isEmpty()) {
			System.err.println("No yt-dlp build is published for this platform");
			failures++;
		} else {
			Path target = enginesDir.resolve(EngineAssets.ytDlpTargetName());
			if (target.toFile().length() > 1_000_000) {
				System.out.println("  cached  " + target.getFileName());
			} else {
				System.out.println("  fetching " + ytDlpAsset.get());
				try {
					fetcher.download(EngineAssets.ytDlpDownloadUrl(ytDlpAsset.get()), target);
					EngineInstaller.makeExecutable(target);
				} catch (IOException e) {
					System.err.println("  failed: yt-dlp (" + e.getMessage() + ")");
					failures++;
				}
			}
		}

		var denoAsset = EngineAssets.denoAssetName();
		if (denoAsset.isEmpty()) {
			System.err.println("No Deno build is published for this platform");
			failures++;
			return failures;
		}
		Path denoTarget = enginesDir.resolve(EngineAssets.denoTargetName());
		if (denoTarget.toFile().length() > 1_000_000) {
			System.out.println("  cached  " + denoTarget.getFileName());
			return failures;
		}
		System.out.println("  fetching " + denoAsset.get());
		try {
			String releaseJson = fetcher.getText(EngineAssets.DENO_RELEASE_API);
			String url = EngineAssets.denoDownloadUrl(releaseJson, denoAsset.get()).orElse(null);
			if (url == null) {
				System.err.println("  Deno asset not found in the latest release");
				return failures + 1;
			}
			Path archive = Files.createTempDirectory("botdealer-deno").resolve(denoAsset.get());
			fetcher.download(url, archive);
			extractBinary(archive, denoTarget);
			EngineInstaller.makeExecutable(denoTarget);
		} catch (IOException e) {
			System.err.println("  failed: Deno (" + e.getMessage() + ")");
			failures++;
		}
		return failures;
	}

	/** Copies the {@code deno} entry out of the release zip. */
	private static void extractBinary(Path archive, Path target) throws IOException {
		String wanted = EngineAssets.denoTargetName();
		try (var in = Files.newInputStream(archive); var zip = new java.util.zip.ZipInputStream(in)) {
			java.util.zip.ZipEntry entry;
			while ((entry = zip.getNextEntry()) != null) {
				if (!entry.isDirectory()
						&& java.nio.file.Path.of(entry.getName()).getFileName().toString().equals(wanted)) {
					Files.copy(zip, target, StandardCopyOption.REPLACE_EXISTING);
					return;
				}
			}
		}
		throw new IOException("the Deno archive did not contain " + wanted);
	}

	private static boolean isUsable(Path target, long expectedSize) {
		try {
			if (!Files.isRegularFile(target)) {
				return false;
			}
			long actual = Files.size(target);
			return actual > 0 && (expectedSize <= 0 || actual >= expectedSize / 2);
		} catch (IOException e) {
			return false;
		}
	}

	/** Lazily built ObjectMapper, so the class has no Spring dependency. */
	private static final class ObjectMapperHolder {

		private com.fasterxml.jackson.databind.ObjectMapper mapper;

		private com.fasterxml.jackson.databind.ObjectMapper get() {
			if (mapper == null) {
				mapper = com.fasterxml.jackson.databind.json.JsonMapper.builder().build();
			}
			return mapper;
		}
	}
}
