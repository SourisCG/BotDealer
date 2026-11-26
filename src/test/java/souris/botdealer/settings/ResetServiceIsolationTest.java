/*
 * BotDealer - Copyright (C) 2026 Sebastián García - GPL-3.0 (see LICENSE).
 */
package souris.botdealer.settings;

import java.lang.reflect.Field;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Set;

import jakarta.persistence.EntityManager;
import jakarta.persistence.PersistenceException;
import jakarta.persistence.Query;
import jakarta.persistence.metamodel.EntityType;
import jakarta.persistence.metamodel.Metamodel;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import souris.botdealer.config.AppPaths;
import souris.botdealer.security.SecretService;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

class ResetServiceIsolationTest {

	@TempDir
	Path tempDir;

	private Path previousDataDir;
	private String previousDataDirProp;

	@BeforeEach
	void saveAppPaths() throws Exception {
		previousDataDir = getAppPathsDataDir();
		previousDataDirProp = System.getProperty(AppPaths.DATA_DIR_PROPERTY);
	}

	@AfterEach
	void restoreAppPaths() throws Exception {
		setAppPathsDataDir(previousDataDir);
		if (previousDataDirProp == null) {
			System.clearProperty(AppPaths.DATA_DIR_PROPERTY);
		} else {
			System.setProperty(AppPaths.DATA_DIR_PROPERTY, previousDataDirProp);
		}
	}

	@Test
	void resetRestoresReferentialIntegrityAndSkipsCredentialWipeWhenDatabaseWipeFails() throws Exception {
		EntityManager entityManager = mock(EntityManager.class);
		Metamodel metamodel = mock(Metamodel.class);
		@SuppressWarnings("unchecked")
		EntityType<Object> entityType = mock(EntityType.class);
		Query disableFk = mock(Query.class);
		Query enableFk = mock(Query.class);
		Query deleteEntity = mock(Query.class);
		SecretService secrets = mock(SecretService.class);

		when(entityManager.createNativeQuery("SET REFERENTIAL_INTEGRITY FALSE")).thenReturn(disableFk);
		when(entityManager.createNativeQuery("SET REFERENTIAL_INTEGRITY TRUE")).thenReturn(enableFk);
		when(entityManager.getMetamodel()).thenReturn(metamodel);
		when(metamodel.getEntities()).thenReturn(Set.of(entityType));
		when(entityType.getName()).thenReturn("Wallet");
		when(entityManager.createQuery("delete from Wallet")).thenReturn(deleteEntity);
		when(deleteEntity.executeUpdate()).thenThrow(new PersistenceException("simulated db error"));

		ResetService service = new ResetService(secrets);
		injectEntityManager(service, entityManager);

		assertThrows(PersistenceException.class, service::resetEverything);

		var ordered = inOrder(disableFk, deleteEntity, enableFk);
		ordered.verify(disableFk).executeUpdate();
		ordered.verify(deleteEntity).executeUpdate();
		ordered.verify(enableFk).executeUpdate();
		verifyNoInteractions(secrets);
	}

	@Test
	void resetDoesNotRunEnableIntegrityIfDisableIntegrityItselfFails() throws Exception {
		EntityManager entityManager = mock(EntityManager.class);
		Query disableFk = mock(Query.class);
		SecretService secrets = mock(SecretService.class);

		when(entityManager.createNativeQuery("SET REFERENTIAL_INTEGRITY FALSE")).thenReturn(disableFk);
		when(disableFk.executeUpdate()).thenThrow(new PersistenceException("cannot disable fk"));

		ResetService service = new ResetService(secrets);
		injectEntityManager(service, entityManager);

		assertThrows(PersistenceException.class, service::resetEverything);
		verify(entityManager, never()).createNativeQuery("SET REFERENTIAL_INTEGRITY TRUE");
	}

	@Test
	void resetHonorsIsolatedBotdealerDataDirAndPreservesNonAssetDirectories() throws Exception {
		Path isolatedData = tempDir.resolve("isolated-botdealer");
		setAppPathsDataDir(null);
		System.setProperty(AppPaths.DATA_DIR_PROPERTY, isolatedData.toString());

		// Guard: never let resetEverything touch the real user directory if AppPaths ignores botdealer.data.dir
		assertEquals(isolatedData, AppPaths.dataDir(),
			"AppPaths must resolve to botdealer.data.dir so ResetService stays isolated");

		Files.createDirectories(isolatedData.resolve("voices/es"));
		Files.writeString(isolatedData.resolve("voices/es/model.onnx"), "voice");
		Files.createDirectories(isolatedData.resolve("engines/ejs"));
		Files.writeString(isolatedData.resolve("engines/yt-dlp"), "bin");
		Files.writeString(isolatedData.resolve("engines/ejs/solver.js"), "js");
		Files.createDirectories(isolatedData.resolve("cache/tts"));
		Files.writeString(isolatedData.resolve("cache/tts/a.wav"), "wav");
		Files.createDirectories(isolatedData.resolve("logs"));
		Files.writeString(isolatedData.resolve("logs/botdealer.log"), "log");
		Files.createDirectories(isolatedData.resolve("secrets"));
		Files.writeString(isolatedData.resolve("secrets/keep.marker"), "ok");

		EntityManager entityManager = mock(EntityManager.class);
		Metamodel metamodel = mock(Metamodel.class);
		Query fkQuery = mock(Query.class);
		when(entityManager.createNativeQuery(anyString())).thenReturn(fkQuery);
		when(entityManager.getMetamodel()).thenReturn(metamodel);
		when(metamodel.getEntities()).thenReturn(Set.of());

		SecretService secrets = mock(SecretService.class);
		ResetService service = new ResetService(secrets);
		injectEntityManager(service, entityManager);

		service.resetEverything();

		verify(secrets).removeAll();
		assertFalse(Files.exists(isolatedData.resolve("voices/es")));
		assertFalse(Files.exists(isolatedData.resolve("engines/yt-dlp")));
		assertFalse(Files.exists(isolatedData.resolve("cache/tts")));
		assertTrue(Files.isDirectory(isolatedData.resolve("db")));
		assertTrue(Files.exists(isolatedData.resolve("logs/botdealer.log")));
		assertTrue(Files.exists(isolatedData.resolve("secrets/keep.marker")));
	}

	@Test
	void forgetCredentialsDelegatesOnlyToSecretService() {
		SecretService secrets = mock(SecretService.class);
		ResetService service = new ResetService(secrets);

		service.forgetCredentials();

		verify(secrets).removeAll();
	}

	private static void injectEntityManager(ResetService target, EntityManager em) throws Exception {
		Field field = ResetService.class.getDeclaredField("entityManager");
		field.setAccessible(true);
		field.set(target, em);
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
