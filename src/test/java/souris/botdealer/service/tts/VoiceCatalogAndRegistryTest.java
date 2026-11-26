/*
 * BotDealer - Copyright (C) 2026 Sebastián García - GPL-3.0 (see LICENSE).
 */
package souris.botdealer.service.tts;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.Callable;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.stream.Collectors;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import souris.botdealer.config.BundledAssets;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;

/**
 * Edge-case, validation, security, and concurrency tests for {@link VoiceCatalog},
 * {@link VoiceDescriptor}, and {@link VoiceRegistry}.
 */
class VoiceCatalogAndRegistryTest {

	private static final ObjectMapper MAPPER = new ObjectMapper();

	private static ObjectMapper mapperServing(String json) {
		return new ObjectMapper() {
			@Override
			public JsonNode readTree(InputStream in) throws IOException {
				return super.readTree(new ByteArrayInputStream(json.getBytes(StandardCharsets.UTF_8)));
			}
		};
	}

	private static void writeVoiceFiles(Path dir, String id, String json) throws IOException {
		Files.createDirectories(dir);
		Files.writeString(dir.resolve(id + ".onnx"), "onnx-model-payload");
		Files.writeString(dir.resolve(id + ".onnx.json"), json);
	}

	private static String validConfig(String code, String nativeName, String englishName, int sampleRate) {
		return """
			{
			  "audio": { "sample_rate": %d },
			  "language": { "code": "%s", "name_native": "%s", "name_english": "%s" },
			  "speaker_id_map": {}
			}
			""".formatted(sampleRate, code, nativeName, englishName);
	}

	// ------------------------------------------------------------------ VoiceDescriptor

	@Test
	void voiceDescriptorHelpersHandleSpeakersAndLanguageFallback() {
		Map<Long, String> speakers = new LinkedHashMap<>();
		speakers.put(7L, "Carlos");
		speakers.put(2L, "Lucia");

		VoiceDescriptor multi = new VoiceDescriptor("id", "Name", "es_ES", "",
			Path.of("m.onnx"), Path.of("m.onnx.json"), 22050, speakers, 100L);
		assertTrue(multi.isMultiSpeaker());
		assertEquals(2L, multi.defaultSpeakerId());
		assertEquals(List.of("Carlos", "Lucia"), multi.speakerNames());
		assertThrows(UnsupportedOperationException.class, () -> multi.speakerNames().add("X"));
		assertEquals("es_ES", multi.languageLabel());

		VoiceDescriptor single = new VoiceDescriptor("id2", "Name2", "en_US", null,
			Path.of("m2.onnx"), Path.of("m2.onnx.json"), 22050, Map.of(4L, "Only"), 50L);
		assertFalse(single.isMultiSpeaker());
		assertEquals(4L, single.defaultSpeakerId());
		assertEquals("en_US", single.languageLabel());

		VoiceDescriptor none = new VoiceDescriptor("id3", "Name3", "fr_FR", "Français",
			Path.of("m3.onnx"), Path.of("m3.onnx.json"), 22050, Map.of(), 50L);
		assertEquals(0L, none.defaultSpeakerId());
		assertEquals("Français", none.languageLabel());
	}

	// ------------------------------------------------------------------ VoiceCatalog

	@Test
	void catalogHandlesMalformedJsonAndIoErrorsGracefully() {
		ObjectMapper throwingMapper = new ObjectMapper() {
			@Override
			public JsonNode readTree(InputStream in) throws IOException {
				throw new IOException("corrupt stream");
			}
		};
		assertTrue(new VoiceCatalog(throwingMapper).voices().isEmpty());
		assertTrue(new VoiceCatalog(mapperServing("{not valid json")).voices().isEmpty());
		assertTrue(new VoiceCatalog(mapperServing("{}")).voices().isEmpty());
		assertTrue(new VoiceCatalog(mapperServing("null")).voices().isEmpty());
		assertTrue(new VoiceCatalog(mapperServing("{\"voices\":\"not-an-array\"}")).voices().isEmpty());
	}

	@Test
	void catalogSkipsInvalidEntriesAndAppliesDefaults() {
		String json = """
			{
			  "voices": [
			    { "id": "", "baseUrl": "https://example.test/empty-id" },
			    { "id": "missing-url" },
			    { "id": "ok-minimal", "baseUrl": "https://example.test/ok" },
			    {
			      "id": "ok-hashed",
			      "displayName": "Hashed Voice",
			      "languageCode": "es_MX",
			      "languageName": "Español",
			      "baseUrl": "https://example.test/hashed",
			      "sizeBytes": 12345,
			      "bundled": true,
			      "sha256Model": "aaaa",
			      "sha256Config": "bbbb"
			    },
			    {
			      "id": "partial-hash",
			      "baseUrl": "https://example.test/partial",
			      "sha256Model": "aaaa"
			    }
			  ]
			}
			""";
		VoiceCatalog catalog = new VoiceCatalog(mapperServing(json));

		assertEquals(3, catalog.voices().size());

		VoiceCatalog.CatalogVoice minimal = catalog.find("ok-minimal").orElseThrow();
		assertEquals("ok-minimal", minimal.displayName());
		assertEquals("und", minimal.languageCode());
		assertEquals("", minimal.languageName());
		assertEquals(0L, minimal.sizeBytes());
		assertFalse(minimal.bundled());
		assertFalse(minimal.hasChecksums());
		assertEquals("https://example.test/ok.onnx", minimal.modelUrl());
		assertEquals("https://example.test/ok.onnx.json", minimal.configUrl());

		VoiceCatalog.CatalogVoice hashed = catalog.find("ok-hashed").orElseThrow();
		assertTrue(hashed.hasChecksums());
		assertTrue(hashed.bundled());
		assertEquals(1, catalog.bundled().size());

		VoiceCatalog.CatalogVoice partial = catalog.find("partial-hash").orElseThrow();
		assertFalse(partial.hasChecksums());

		assertTrue(catalog.find("").isEmpty());
		assertTrue(catalog.find("   ").isEmpty());
		assertTrue(catalog.find(null).isEmpty());
	}

	@Test
	void catalogRejectsPathTraversalVoiceIds() {
		String json = """
			{
			  "voices": [
			    { "id": "../evil", "baseUrl": "https://example.test/evil1" },
			    { "id": "..", "baseUrl": "https://example.test/evil2" },
			    { "id": "sub/evil", "baseUrl": "https://example.test/evil3" },
			    { "id": "sub\\\\evil", "baseUrl": "https://example.test/evil4" },
			    { "id": "safe_voice-medium", "baseUrl": "https://example.test/safe" }
			  ]
			}
			""";
		VoiceCatalog catalog = new VoiceCatalog(mapperServing(json));

		assertEquals(List.of("safe_voice-medium"),
			catalog.voices().stream().map(voice -> voice.id()).toList(),
			"unsafe traversal voice IDs must not enter the catalog");
		assertTrue(catalog.find("../evil").isEmpty());
		assertTrue(catalog.find("..").isEmpty());
	}

	// ------------------------------------------------------------------ VoiceRegistry

	@Test
	void registryCachesInitialScanAndSeedsBundledAssetsOnce(@TempDir Path tempDir) throws IOException {
		Path voicesDir = tempDir.resolve("voices");
		writeVoiceFiles(voicesDir, "en_US-amy-medium", validConfig("en_US", "English", "English", 22050));
		BundledAssets bundled = mock(BundledAssets.class);

		VoiceRegistry registry = new VoiceRegistry(bundled, MAPPER, voicesDir);
		assertEquals(1, registry.voices().size());

		// Deleting on disk does not mutate cached snapshot until refresh()
		Files.delete(voicesDir.resolve("en_US-amy-medium.onnx"));
		assertEquals(1, registry.voices().size());
		verify(bundled, times(1)).seed("voices", voicesDir);

		assertTrue(registry.refresh().isEmpty());
	}

	@Test
	void registryIgnoresOrphanConfigsAndAppliesMetadataAndQualityFallbacks(@TempDir Path tempDir) throws IOException {
		Path voicesDir = tempDir.resolve("voices");
		Files.createDirectories(voicesDir);
		// Config without .onnx must be ignored
		Files.writeString(voicesDir.resolve("orphan-config.onnx.json"),
			validConfig("en_US", "English", "English", 22050));

		writeVoiceFiles(voicesDir, "a-x_low", "{}");
		writeVoiceFiles(voicesDir, "b-low", "{\"language\":{\"code\":\"fr_FR\",\"name_native\":\"Français\"}}");
		writeVoiceFiles(voicesDir, "c-high", "{\"audio\":{\"sample_rate\":16000},\"language\":{\"code\":\"es_ES\",\"name_english\":\"Spanish\"}}");
		writeVoiceFiles(voicesDir, "d-custom", validConfig("ja_JP", "日本語", "Japanese", 24000));

		VoiceRegistry registry = new VoiceRegistry(BundledAssets.disabled(), MAPPER, voicesDir);
		List<VoiceDescriptor> voices = registry.refresh();

		assertEquals(4, voices.size());
		assertTrue(registry.find("orphan-config").isEmpty());

		VoiceDescriptor xLow = registry.find("a-x_low").orElseThrow();
		assertEquals("und", xLow.languageCode());
		assertEquals("a-x_low · x_low", xLow.displayName());
		assertEquals(22050, xLow.sampleRate());

		VoiceDescriptor low = registry.find("b-low").orElseThrow();
		assertEquals("Français · low", low.displayName());
		assertEquals("Français", low.languageLabel());

		VoiceDescriptor high = registry.find("c-high").orElseThrow();
		assertEquals("Spanish · high", high.displayName());
		assertEquals("Spanish", high.languageLabel());
		assertEquals(16000, high.sampleRate());

		VoiceDescriptor custom = registry.find("d-custom").orElseThrow();
		assertEquals("Japanese · voice", custom.displayName());
		assertEquals("日本語", custom.languageLabel());
	}

	@Test
	void registryFallsBackToNonSpanishEnglishDefaultAndHandlesBlankLookups(@TempDir Path tempDir) throws IOException {
		Path voicesDir = tempDir.resolve("voices");
		writeVoiceFiles(voicesDir, "fr_FR-siwis-medium", validConfig("fr_FR", "Français", "French", 22050));
		writeVoiceFiles(voicesDir, "de_DE-thorsten-medium", validConfig("de_DE", "Deutsch", "German", 22050));

		VoiceRegistry registry = new VoiceRegistry(BundledAssets.disabled(), MAPPER, voicesDir);
		assertEquals("de_DE-thorsten-medium", registry.defaultVoice().orElseThrow().id());
		assertTrue(registry.find("").isEmpty());
		assertTrue(registry.find("   ").isEmpty());
		assertFalse(registry.delete(null));
		assertFalse(registry.delete(""));
	}

	@Test
	void registryRejectsCorruptedZeroByteModelsInvalidConfigsAndInvalidIds(@TempDir Path tempDir) throws IOException {
		Path voicesDir = tempDir.resolve("voices");
		Files.createDirectories(voicesDir);

		// 0-byte .onnx model
		Files.writeString(voicesDir.resolve("empty-model.onnx"), "");
		Files.writeString(voicesDir.resolve("empty-model.onnx.json"),
			validConfig("en_US", "English", "English", 22050));

		// 0-byte .onnx.json
		Files.writeString(voicesDir.resolve("empty-config.onnx"), "model-bytes");
		Files.writeString(voicesDir.resolve("empty-config.onnx.json"), "");

		// Non-object JSON values
		Files.writeString(voicesDir.resolve("null-config.onnx"), "model-bytes");
		Files.writeString(voicesDir.resolve("null-config.onnx.json"), "null");
		Files.writeString(voicesDir.resolve("array-config.onnx"), "model-bytes");
		Files.writeString(voicesDir.resolve("array-config.onnx.json"), "[]");

		// Invalid sample_rate <= 0
		writeVoiceFiles(voicesDir, "bad-rate", validConfig("en_US", "English", "English", 0));
		writeVoiceFiles(voicesDir, "neg-rate", validConfig("en_US", "English", "English", -22050));

		// Empty id (".onnx") and parent-dir traversal id ("...onnx" -> id "..")
		Files.writeString(voicesDir.resolve(".onnx"), "model-bytes");
		Files.writeString(voicesDir.resolve(".onnx.json"), validConfig("en_US", "English", "English", 22050));
		Files.writeString(voicesDir.resolve("...onnx"), "model-bytes");
		Files.writeString(voicesDir.resolve("...onnx.json"), validConfig("en_US", "English", "English", 22050));

		// Valid voice alongside corrupted ones must still load
		writeVoiceFiles(voicesDir, "en_US-valid-medium", validConfig("en_US", "English", "English", 22050));

		VoiceRegistry registry = new VoiceRegistry(BundledAssets.disabled(), MAPPER, voicesDir);
		List<VoiceDescriptor> voices = registry.refresh();

		assertEquals(List.of("en_US-valid-medium"),
			voices.stream().map(voice -> voice.id()).toList(),
			"corrupted models/configs and unsafe IDs must be excluded");
	}

	@Test
	void registryDeduplicatesDuplicateVoiceIdsAcrossSubdirectories(@TempDir Path tempDir) throws IOException {
		Path voicesDir = tempDir.resolve("voices");
		writeVoiceFiles(voicesDir, "en_US-amy-medium", validConfig("en_US", "English", "English", 22050));
		writeVoiceFiles(voicesDir.resolve("backup"), "en_US-amy-medium",
			validConfig("en_US", "English", "English", 22050));

		VoiceRegistry registry = new VoiceRegistry(BundledAssets.disabled(), MAPPER, voicesDir);
		List<VoiceDescriptor> voices = registry.refresh();

		assertEquals(1, voices.size(), "duplicate voice IDs across folders must not appear twice");
		Set<String> ids = voices.stream().map(voice -> voice.id()).collect(Collectors.toSet());
		assertEquals(Set.of("en_US-amy-medium"), ids);
	}

	@Test
	void registryIgnoresTemporaryDownloadDirectories(@TempDir Path tempDir) throws IOException {
		Path voicesDir = tempDir.resolve("voices");
		Files.createDirectories(voicesDir);

		Path tempDownloadDir = Files.createTempDirectory(voicesDir, ".download-unverified-voice");
		writeVoiceFiles(tempDownloadDir, "unverified-voice",
			validConfig("es_ES", "Español", "Spanish", 22050));

		VoiceRegistry registry = new VoiceRegistry(BundledAssets.disabled(), MAPPER, voicesDir);
		List<VoiceDescriptor> voices = registry.refresh();

		assertTrue(voices.isEmpty(),
			"files inside hidden .download-* staging directories must never be treated as installed");
	}

	@Test
	void registrySupportsConcurrentReadsAndRefreshesSafely(@TempDir Path tempDir) throws Exception {
		Path voicesDir = tempDir.resolve("voices");
		writeVoiceFiles(voicesDir, "es_ES-base-medium", validConfig("es_ES", "Español", "Spanish", 22050));
		VoiceRegistry registry = new VoiceRegistry(BundledAssets.disabled(), MAPPER, voicesDir);

		int readers = 6;
		int refreshers = 2;
		int totalThreads = readers + refreshers;
		CyclicBarrier startGate = new CyclicBarrier(totalThreads);
		List<Callable<Void>> tasks = new ArrayList<>();

		for (int i = 0; i < readers; i++) {
			tasks.add(() -> {
				startGate.await();
				for (int iter = 0; iter < 50; iter++) {
					List<VoiceDescriptor> snapshot = registry.voices();
					assertFalse(snapshot.isEmpty());
					assertTrue(registry.find("es_ES-base-medium").isPresent());
					assertTrue(registry.defaultVoice().isPresent());
					assertThrows(UnsupportedOperationException.class, () -> snapshot.clear());
				}
				return null;
			});
		}
		for (int i = 0; i < refreshers; i++) {
			int id = i;
			tasks.add(() -> {
				startGate.await();
				for (int iter = 0; iter < 20; iter++) {
					writeVoiceFiles(voicesDir, "en_US-extra-" + id + "-" + (iter % 3),
						validConfig("en_US", "English", "English", 22050));
					List<VoiceDescriptor> refreshed = registry.refresh();
					assertFalse(refreshed.isEmpty());
				}
				return null;
			});
		}

		try (ExecutorService pool = Executors.newFixedThreadPool(totalThreads)) {
			List<Future<Void>> futures = pool.invokeAll(tasks);
			for (Future<Void> future : futures) {
				future.get();
			}
		}
	}
}
