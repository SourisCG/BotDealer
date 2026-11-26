/*
 * BotDealer - Copyright (C) 2026 Sebastián García - GPL-3.0 (see LICENSE).
 */
package souris.botdealer.security;

import java.lang.reflect.Field;
import java.nio.file.Path;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import souris.botdealer.config.AppPaths;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;

class SecurityConfigTest {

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

	@Test
	void fileModeForcesEncryptedFileStoreInsideConfiguredDataDir() {
		SecurityConfig config = new SecurityConfig();

		SecretStore lower = config.secretStore("file", tempDir.toString());
		SecretStore upper = config.secretStore("FILE", tempDir.toString());

		EncryptedFileSecretStore fileStore = assertInstanceOf(EncryptedFileSecretStore.class, lower);
		assertEquals(tempDir.resolve("secrets"), fileStore.directory());
		assertEquals("encrypted-file", fileStore.id());
		assertEquals(tempDir.resolve("secrets"),
			assertInstanceOf(EncryptedFileSecretStore.class, upper).directory());
	}

	@Test
	void blankConfiguredDataDirFallsBackToAppPathsSecretsDir() throws Exception {
		setAppPathsDataDir(tempDir);
		SecurityConfig config = new SecurityConfig();

		SecretStore store = config.secretStore("file", "   ");

		EncryptedFileSecretStore fileStore = assertInstanceOf(EncryptedFileSecretStore.class, store);
		assertEquals(tempDir.resolve("secrets"), fileStore.directory());
	}

	@Test
	void botIdentityDisplayNameFallsBackToUsernameWhenGlobalNameIsMissingOrBlank() {
		assertEquals("BotUser", new BotIdentity("1", "bot", "BotUser", "", true).displayName());
		assertEquals("bot", new BotIdentity("1", "bot", null, "", true).displayName());
		assertEquals("bot", new BotIdentity("1", "bot", "", "", true).displayName());
		assertEquals("bot", new BotIdentity("1", "bot", "   ", "", true).displayName());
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
