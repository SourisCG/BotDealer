/*
 * BotDealer - Copyright (C) 2026 Sebastián García - GPL-3.0 (see LICENSE).
 */
package souris.botdealer.service.music.engine;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.HashMap;
import java.util.Map;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.DisabledOnOs;
import org.junit.jupiter.api.condition.OS;
import org.junit.jupiter.api.io.TempDir;
import souris.botdealer.net.HttpFetcher;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * The engine updater replaces a working binary, so the important behaviour is what it
 * does when something is wrong: a bad checksum or a binary that will not run must leave
 * the previous engine in place.
 */
class EngineUpdaterTest {

	private static final String RELEASE_ASSET = "yt-dlp_linux";

	@TempDir
	Path tempDir;

	/** Serves canned bytes for URLs; no network involved. */
	private static final class FakeFetcher implements HttpFetcher {

		private final Map<String, byte[]> resources = new HashMap<>();
		private boolean failDownloads;

		@Override
		public String getText(String url) throws IOException {
			byte[] bytes = resources.get(url);
			if (bytes == null) {
				throw new IOException("404 " + url);
			}
			return new String(bytes, java.nio.charset.StandardCharsets.UTF_8);
		}

		@Override
		public long download(String url, Path target) throws IOException {
			if (failDownloads) {
				throw new IOException("network down");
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

	private byte[] scriptBytes(String version) {
		return ("#!/bin/sh\necho " + version + "\n").getBytes(java.nio.charset.StandardCharsets.UTF_8);
	}

	private EngineInstaller installerFor(Path dataDir) {
		return new EngineInstaller(dataDir);
	}

	@Test
	void installsAVerifiedUpdate() throws IOException {
		Path dataDir = tempDir.resolve("data");
		EngineInstaller installer = installerFor(dataDir);
		Files.createDirectories(installer.enginesDir());
		Files.write(installer.enginesDir().resolve(installer.ytDlpFileName()), scriptBytes("old"));
		EngineInstaller.makeExecutable(installer.enginesDir().resolve(installer.ytDlpFileName()));

		byte[] newBinary = scriptBytes("2026.08.19");
		FakeFetcher fetcher = new FakeFetcher();
		String downloadBase = "https://github.com/yt-dlp/yt-dlp/releases/latest/download/";
		fetcher.resources.put(downloadBase + RELEASE_ASSET, newBinary);
		fetcher.resources.put(downloadBase + "SHA2-256SUMS",
			(sha256Of(newBinary) + "  " + RELEASE_ASSET + "\n").getBytes(java.nio.charset.StandardCharsets.UTF_8));

		EngineUpdater updater = new EngineUpdater(fetcher, installer);
		EngineUpdater.UpdateResult result = updater.updateYtDlp();

		if (System.getProperty("os.name", "").toLowerCase().contains("linux")) {
			assertEquals(EngineUpdater.UpdateResult.Status.UPDATED, result.status(), result.detail());
			assertEquals("2026.08.19", result.detail());
			assertTrue(Files.exists(installer.enginesDir().resolve(installer.ytDlpFileName())));
		}
	}

	@Test
	void refusesAnUpdateWithAWrongChecksum() throws IOException {
		Path dataDir = tempDir.resolve("data");
		EngineInstaller installer = installerFor(dataDir);
		Files.createDirectories(installer.enginesDir());
		Path current = installer.enginesDir().resolve(installer.ytDlpFileName());
		Files.write(current, scriptBytes("old-version"));
		EngineInstaller.makeExecutable(current);

		FakeFetcher fetcher = new FakeFetcher();
		String downloadBase = "https://github.com/yt-dlp/yt-dlp/releases/latest/download/";
		fetcher.resources.put(downloadBase + RELEASE_ASSET, scriptBytes("tampered"));
		fetcher.resources.put(downloadBase + "SHA2-256SUMS",
			("0".repeat(64) + "  " + RELEASE_ASSET + "\n").getBytes(java.nio.charset.StandardCharsets.UTF_8));

		EngineUpdater.UpdateResult result = new EngineUpdater(fetcher, installer).updateYtDlp();

		if (System.getProperty("os.name", "").toLowerCase().contains("linux")) {
			assertEquals(EngineUpdater.UpdateResult.Status.CHECKSUM_MISMATCH, result.status());
			assertTrue(Files.readString(current).contains("old-version"),
				"the working engine must be untouched");
			assertFalse(Files.exists(current.resolveSibling(current.getFileName() + ".previous")));
		}
	}

	@Test
	void keepsTheCurrentEngineWhenTheDownloadFails() throws IOException {
		Path dataDir = tempDir.resolve("data");
		EngineInstaller installer = installerFor(dataDir);
		Files.createDirectories(installer.enginesDir());
		Path current = installer.enginesDir().resolve(installer.ytDlpFileName());
		Files.write(current, scriptBytes("old-version"));
		EngineInstaller.makeExecutable(current);

		FakeFetcher fetcher = new FakeFetcher();
		fetcher.failDownloads = true;

		EngineUpdater.UpdateResult result = new EngineUpdater(fetcher, installer).updateYtDlp();

		if (System.getProperty("os.name", "").toLowerCase().contains("linux")) {
			assertEquals(EngineUpdater.UpdateResult.Status.DOWNLOAD_FAILED, result.status());
			assertTrue(Files.readString(current).contains("old-version"));
		}
	}

	@Test
	void reportsAMissingChecksumEntry() throws IOException {
		Path dataDir = tempDir.resolve("data");
		EngineInstaller installer = installerFor(dataDir);
		FakeFetcher fetcher = new FakeFetcher();
		String downloadBase = "https://github.com/yt-dlp/yt-dlp/releases/latest/download/";
		fetcher.resources.put(downloadBase + RELEASE_ASSET, scriptBytes("new"));
		fetcher.resources.put(downloadBase + "SHA2-256SUMS",
			("a".repeat(64) + "  some-other-file\n").getBytes(java.nio.charset.StandardCharsets.UTF_8));

		EngineUpdater.UpdateResult result = new EngineUpdater(fetcher, installer).updateYtDlp();

		if (System.getProperty("os.name", "").toLowerCase().contains("linux")) {
			assertEquals(EngineUpdater.UpdateResult.Status.CHECKSUM_MISMATCH, result.status());
		}
	}

	private static String sha256Of(byte[] bytes) {
		try {
			java.security.MessageDigest digest = java.security.MessageDigest.getInstance("SHA-256");
			return java.util.HexFormat.of().formatHex(digest.digest(bytes));
		} catch (Exception e) {
			throw new IllegalStateException(e);
		}
	}

	private static byte[] brokenScriptBytes() {
		return "#!/bin/sh\nexit 1\n".getBytes(StandardCharsets.UTF_8);
	}

	private static byte[] zipWithEntry(String entryName, byte[] content) throws IOException {
		ByteArrayOutputStream out = new ByteArrayOutputStream();
		try (ZipOutputStream zip = new ZipOutputStream(out)) {
			zip.putNextEntry(new ZipEntry(entryName));
			zip.write(content);
			zip.closeEntry();
		}
		return out.toByteArray();
	}

	@Test
	@DisabledOnOs(OS.WINDOWS)
	void rollsBackYtDlpWhenNewBinaryFailsVersionCheckWithExistingEngine() throws IOException {
		String asset = EngineAssets.ytDlpAssetName().orElseThrow();
		EngineInstaller installer = installerFor(tempDir.resolve("data"));
		Files.createDirectories(installer.enginesDir());
		Path current = installer.enginesDir().resolve(installer.ytDlpFileName());
		Files.write(current, scriptBytes("working-old"));
		EngineInstaller.makeExecutable(current);

		byte[] broken = brokenScriptBytes();
		FakeFetcher fetcher = new FakeFetcher();
		fetcher.resources.put(EngineAssets.ytDlpDownloadUrl(asset), broken);
		fetcher.resources.put(EngineAssets.YTDLP_DOWNLOAD_BASE + "SHA2-256SUMS",
			(sha256Of(broken) + "  " + asset + "\n").getBytes(StandardCharsets.UTF_8));

		EngineUpdater.UpdateResult result = new EngineUpdater(fetcher, installer).updateYtDlp();

		assertEquals(EngineUpdater.UpdateResult.Status.ROLLED_BACK, result.status());
		assertFalse(result.updated());
		assertTrue(Files.readString(current).contains("working-old"));
		assertFalse(Files.exists(current.resolveSibling(current.getFileName() + ".previous")));
	}

	@Test
	@DisabledOnOs(OS.WINDOWS)
	void reportsBrokenBinaryAndDeletesTargetWhenNoPreviousYtDlpExists() throws IOException {
		String asset = EngineAssets.ytDlpAssetName().orElseThrow();
		EngineInstaller installer = installerFor(tempDir.resolve("fresh"));
		Path current = installer.enginesDir().resolve(installer.ytDlpFileName());

		byte[] broken = brokenScriptBytes();
		FakeFetcher fetcher = new FakeFetcher();
		fetcher.resources.put(EngineAssets.ytDlpDownloadUrl(asset), broken);
		fetcher.resources.put(EngineAssets.YTDLP_DOWNLOAD_BASE + "SHA2-256SUMS",
			(sha256Of(broken) + "  " + asset + "\n").getBytes(StandardCharsets.UTF_8));

		EngineUpdater.UpdateResult result = new EngineUpdater(fetcher, installer).updateYtDlp();

		assertEquals(EngineUpdater.UpdateResult.Status.BROKEN_BINARY, result.status());
		assertFalse(Files.exists(current));
	}

	@Test
	@DisabledOnOs(OS.WINDOWS)
	void keepsCurrentYtDlpWhenChecksumListingDownloadFails() throws IOException {
		String asset = EngineAssets.ytDlpAssetName().orElseThrow();
		EngineInstaller installer = installerFor(tempDir.resolve("sumfail"));
		Files.createDirectories(installer.enginesDir());
		Path current = installer.enginesDir().resolve(installer.ytDlpFileName());
		Files.write(current, scriptBytes("old"));
		EngineInstaller.makeExecutable(current);

		FakeFetcher fetcher = new FakeFetcher();
		fetcher.resources.put(EngineAssets.ytDlpDownloadUrl(asset), scriptBytes("new"));
		// No SHA2-256SUMS resource -> getText throws IOException.

		EngineUpdater.UpdateResult result = new EngineUpdater(fetcher, installer).updateYtDlp();

		assertEquals(EngineUpdater.UpdateResult.Status.DOWNLOAD_FAILED, result.status());
		assertTrue(Files.readString(current).contains("old"));
	}

	@Test
	void returnsUnsupportedPlatformWhenOsIsUnknown() {
		String previousOs = System.getProperty("os.name");
		System.setProperty("os.name", "Plan9");
		try {
			EngineUpdater updater = new EngineUpdater(new FakeFetcher(), installerFor(tempDir.resolve("p9")));
			assertEquals(EngineUpdater.UpdateResult.Status.UNSUPPORTED_PLATFORM, updater.updateYtDlp().status());
			assertEquals(EngineUpdater.UpdateResult.Status.UNSUPPORTED_PLATFORM, updater.updateDeno().status());
		} finally {
			if (previousOs == null) {
				System.clearProperty("os.name");
			} else {
				System.setProperty("os.name", previousOs);
			}
		}
	}

	@Test
	@DisabledOnOs(OS.WINDOWS)
	void installsVerifiedDenoArchiveFromNestedEntryAndRollsBackWhenBroken() throws IOException {
		String asset = EngineAssets.denoAssetName().orElseThrow();
		String denoUrl = "https://github.com/denoland/deno/releases/download/v2.9.7/" + asset;
		byte[] zipBytes = zipWithEntry("bin/deno", scriptBytes("deno 2.9.7"));

		EngineInstaller installer = installerFor(tempDir.resolve("deno-ok"));
		FakeFetcher fetcher = new FakeFetcher();
		fetcher.resources.put(EngineAssets.DENO_RELEASE_API,
			("{\"assets\":[{\"name\":\"" + asset + "\",\"browser_download_url\":\"" + denoUrl + "\"}]}")
				.getBytes(StandardCharsets.UTF_8));
		fetcher.resources.put(denoUrl, zipBytes);
		fetcher.resources.put(denoUrl + ".sha256sum", sha256Of(zipBytes).getBytes(StandardCharsets.UTF_8));

		EngineUpdater.UpdateResult ok = new EngineUpdater(fetcher, installer).updateDeno();
		assertEquals(EngineUpdater.UpdateResult.Status.UPDATED, ok.status(), ok.detail());
		assertEquals("deno 2.9.7", ok.detail());
		assertTrue(ok.updated());

		// Now try updating with a broken binary; existing working deno must be restored.
		byte[] brokenZip = zipWithEntry("deno", brokenScriptBytes());
		fetcher.resources.put(denoUrl, brokenZip);
		fetcher.resources.put(denoUrl + ".sha256sum", sha256Of(brokenZip).getBytes(StandardCharsets.UTF_8));

		EngineUpdater.UpdateResult rolledBack = new EngineUpdater(fetcher, installer).updateDeno();
		assertEquals(EngineUpdater.UpdateResult.Status.ROLLED_BACK, rolledBack.status());
		Path denoBin = installer.enginesDir().resolve(installer.denoFileName());
		assertTrue(Files.readString(denoBin).contains("deno 2.9.7"));
	}

	@Test
	@DisabledOnOs(OS.WINDOWS)
	void updateDenoRejectsBadChecksumMissingUrlUnexpectedLayoutAndCorruptZip() throws IOException {
		String asset = EngineAssets.denoAssetName().orElseThrow();
		String denoUrl = "https://github.com/denoland/deno/releases/download/v2.9.7/" + asset;
		EngineInstaller installer = installerFor(tempDir.resolve("deno-err"));

		// Missing asset URL in release JSON.
		FakeFetcher noUrl = new FakeFetcher();
		noUrl.resources.put(EngineAssets.DENO_RELEASE_API, "{\"assets\":[]}".getBytes(StandardCharsets.UTF_8));
		assertEquals(EngineUpdater.UpdateResult.Status.DOWNLOAD_FAILED,
			new EngineUpdater(noUrl, installer).updateDeno().status());

		// Wrong checksum.
		byte[] validZip = zipWithEntry("deno", scriptBytes("deno 2.9.7"));
		FakeFetcher badSum = new FakeFetcher();
		badSum.resources.put(EngineAssets.DENO_RELEASE_API,
			("{\"assets\":[{\"name\":\"" + asset + "\",\"browser_download_url\":\"" + denoUrl + "\"}]}")
				.getBytes(StandardCharsets.UTF_8));
		badSum.resources.put(denoUrl, validZip);
		badSum.resources.put(denoUrl + ".sha256sum", ("0".repeat(64)).getBytes(StandardCharsets.UTF_8));
		assertEquals(EngineUpdater.UpdateResult.Status.CHECKSUM_MISMATCH,
			new EngineUpdater(badSum, installer).updateDeno().status());

		// Unexpected zip layout (no deno entry).
		byte[] wrongZip = zipWithEntry("README.txt", "hi".getBytes(StandardCharsets.UTF_8));
		badSum.resources.put(denoUrl, wrongZip);
		badSum.resources.put(denoUrl + ".sha256sum", sha256Of(wrongZip).getBytes(StandardCharsets.UTF_8));
		EngineUpdater.UpdateResult layoutResult = new EngineUpdater(badSum, installer).updateDeno();
		assertEquals(EngineUpdater.UpdateResult.Status.DOWNLOAD_FAILED, layoutResult.status());
		assertEquals("archive layout unexpected", layoutResult.detail());

		// Corrupted zip bytes matching checksum (no zip entries found).
		byte[] garbage = "not a zip".getBytes(StandardCharsets.UTF_8);
		badSum.resources.put(denoUrl, garbage);
		badSum.resources.put(denoUrl + ".sha256sum", sha256Of(garbage).getBytes(StandardCharsets.UTF_8));
		assertEquals(EngineUpdater.UpdateResult.Status.DOWNLOAD_FAILED,
			new EngineUpdater(badSum, installer).updateDeno().status());
	}

	/**
	 * BUG-MUSIC-08a: Deno release .sha256sum files follow standard sha256sum format
	 * ("<64-hex>  <filename>"), not bare hex without filename.
	 */
	@Test
	@DisabledOnOs(OS.WINDOWS)
	void updateDenoAcceptsStandardSha256SumFormatWithFilename() throws IOException {
		String asset = EngineAssets.denoAssetName().orElseThrow();
		String denoUrl = "https://github.com/denoland/deno/releases/download/v2.9.7/" + asset;
		byte[] zipBytes = zipWithEntry("deno", scriptBytes("deno 2.9.7"));

		EngineInstaller installer = installerFor(tempDir.resolve("deno-sha256sum"));
		FakeFetcher fetcher = new FakeFetcher();
		fetcher.resources.put(EngineAssets.DENO_RELEASE_API,
			("{\"assets\":[{\"name\":\"" + asset + "\",\"browser_download_url\":\"" + denoUrl + "\"}]}")
				.getBytes(StandardCharsets.UTF_8));
		fetcher.resources.put(denoUrl, zipBytes);
		fetcher.resources.put(denoUrl + ".sha256sum",
			(sha256Of(zipBytes) + "  " + asset + "\n").getBytes(StandardCharsets.UTF_8));

		EngineUpdater.UpdateResult result = new EngineUpdater(fetcher, installer).updateDeno();

		assertEquals(EngineUpdater.UpdateResult.Status.UPDATED, result.status(), result.detail());
	}

	@Test
	void engineAssetsResolvesPlatformNamesAcrossOsAndArch() {
		String prevOs = System.getProperty("os.name");
		String prevArch = System.getProperty("os.arch");
		try {
			System.setProperty("os.name", "Windows 11");
			System.setProperty("os.arch", "amd64");
			assertTrue(EngineAssets.isWindows());
			assertEquals("yt-dlp.exe", EngineAssets.ytDlpAssetName().orElseThrow());
			assertEquals("deno-x86_64-pc-windows-msvc.zip", EngineAssets.denoAssetName().orElseThrow());
			assertEquals("yt-dlp.exe", EngineAssets.ytDlpTargetName());
			assertEquals("deno.exe", EngineAssets.denoTargetName());

			System.setProperty("os.name", "Mac OS X");
			System.setProperty("os.arch", "aarch64");
			assertFalse(EngineAssets.isWindows());
			assertEquals("yt-dlp_macos", EngineAssets.ytDlpAssetName().orElseThrow());
			assertEquals("deno-aarch64-apple-darwin.zip", EngineAssets.denoAssetName().orElseThrow());

			System.setProperty("os.name", "Linux");
			System.setProperty("os.arch", "aarch64");
			assertEquals("yt-dlp_linux_aarch64", EngineAssets.ytDlpAssetName().orElseThrow());
			assertEquals("deno-aarch64-unknown-linux-gnu.zip", EngineAssets.denoAssetName().orElseThrow());
		} finally {
			restoreProperty("os.name", prevOs);
			restoreProperty("os.arch", prevArch);
		}
	}

	/**
	 * BUG-MUSIC-08b: EngineAssets.denoDownloadUrl uses fragile substring slicing that fails
	 * on pretty-printed JSON or JSON where browser_download_url precedes name.
	 */
	@Test
	void denoDownloadUrlParsesFormattedJsonAndAnyKeyOrder() {
		String asset = "deno-x86_64-unknown-linux-gnu.zip";
		String expectedUrl = "https://github.com/denoland/deno/releases/download/v2.9.7/" + asset;

		String prettyJson = """
			{
			  "assets": [
			    {
			      "name": "%s",
			      "browser_download_url": "%s"
			    }
			  ]
			}
			""".formatted(asset, expectedUrl);
		assertEquals(expectedUrl, EngineAssets.denoDownloadUrl(prettyJson, asset).orElseThrow());

		String reversedKeyJson = """
			{"assets":[
			  {"browser_download_url":"%s","name":"%s"},
			  {"browser_download_url":"https://wrong.example/other.zip","name":"other.zip"}
			]}
			""".formatted(expectedUrl, asset);
		assertEquals(expectedUrl, EngineAssets.denoDownloadUrl(reversedKeyJson, asset).orElseThrow());

		assertTrue(EngineAssets.denoDownloadUrl(null, asset).isEmpty());
		assertTrue(EngineAssets.denoDownloadUrl("{}", null).isEmpty());
	}

	private static void restoreProperty(String key, String previous) {
		if (previous == null) {
			System.clearProperty(key);
		} else {
			System.setProperty(key, previous);
		}
	}
}
