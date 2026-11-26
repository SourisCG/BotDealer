/*
 * BotDealer - Copyright (C) 2026 Sebastián García - GPL-3.0 (see LICENSE).
 */
package souris.botdealer.service.tts;

import java.io.FileNotFoundException;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.concurrent.Callable;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import io.github.jvoiceproject.piperjni.PiperJNI;
import io.github.jvoiceproject.piperjni.PiperVoice;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.mockito.MockedConstruction;
import org.mockito.Mockito;
import souris.botdealer.util.WavWriter;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * Concurrency, speed config caching, WAV invariants, error handling, and shutdown
 * lifecycle tests for {@link PiperTtsEngine} using mocked {@link PiperJNI}.
 */
class PiperTtsEngineTest {

	private static final ObjectMapper MAPPER = new ObjectMapper();

	private static VoiceDescriptor createVoice(Path dir, String id, String configJson,
			Map<Long, String> speakers) throws IOException {
		Files.createDirectories(dir);
		Path voiceDir = Files.createTempDirectory(dir, "voice-");
		Path model = voiceDir.resolve("voice.onnx");
		Path config = voiceDir.resolve("voice.onnx.json");
		Files.writeString(model, "onnx-bytes");
		Files.writeString(config, configJson);
		return new VoiceDescriptor(id, id, "es_ES", "Español", model, config, 22050, speakers, 100L);
	}

	private static String standardConfig() {
		return """
			{
			  "audio": { "sample_rate": 22050 },
			  "language": { "code": "es_ES" },
			  "speaker_id_map": { "A": 0 },
			  "inference": { "length_scale": 1.0, "noise_scale": 0.667, "noise_w": 0.8 }
			}
			""";
	}

	@Test
	void cachesInitializationFailureAndReportsEngineUnavailable(@TempDir Path tempDir) throws IOException {
		Path voiceDir = tempDir.resolve("voices");
		VoiceDescriptor voice = createVoice(voiceDir, "es_ES-test-medium", standardConfig(), Map.of());

		try (MockedConstruction<PiperJNI> constructed = Mockito.mockConstruction(PiperJNI.class,
				(mock, context) -> doThrow(new IOException("missing onnxruntime")).when(mock).initialize())) {
			PiperTtsEngine engine = new PiperTtsEngine(MAPPER, tempDir.resolve("cache"));
			try {
				assertFalse(engine.isAvailable());
				assertTrue(engine.unavailableReason().contains("IOException"));
				assertTrue(engine.unavailableReason().contains("missing onnxruntime"));

				TtsSynthesisException ex = assertThrows(TtsSynthesisException.class,
					() -> engine.synthesize("hola", voice, 1.0));
				assertEquals("tts.error.engineUnavailable", ex.messageKey());
				assertEquals(1, constructed.constructed().size(),
					"initialization failure must be cached rather than retried repeatedly");
			} finally {
				engine.shutdown();
			}
		}
	}

	@Test
	void handlesNativeLinkErrorDuringInitializationGracefully(@TempDir Path tempDir) {
		try (MockedConstruction<PiperJNI> constructed = Mockito.mockConstruction(PiperJNI.class,
				(mock, context) -> doThrow(new UnsatisfiedLinkError("libpiper missing")).when(mock).initialize())) {
			PiperTtsEngine engine = new PiperTtsEngine(MAPPER, tempDir.resolve("cache"));
			try {
				assertFalse(engine.isAvailable());
				assertTrue(engine.unavailableReason().contains("UnsatisfiedLinkError"));
				assertEquals(1, constructed.constructed().size());
			} finally {
				engine.shutdown();
			}
		}
	}

	@Test
	void writesValidMono16WavFileAndValidatesInputs(@TempDir Path tempDir) throws Exception {
		Path voiceDir = tempDir.resolve("voices");
		Path cacheDir = tempDir.resolve("cache");
		VoiceDescriptor voice = createVoice(voiceDir, "es_ES-test-medium", standardConfig(), Map.of(3L, "S3"));
		short[] samples = {Short.MIN_VALUE, -1234, 0, 1234, Short.MAX_VALUE};

		PiperVoice piperVoice = mock(PiperVoice.class);
		when(piperVoice.getSampleRate()).thenReturn(22050);

		try (var _ = Mockito.mockConstruction(PiperJNI.class, (mock, ctx) -> {
			when(mock.getPiperVersion()).thenReturn("1.2.0");
			when(mock.loadVoice(voice.model(), voice.config(), 3L)).thenReturn(piperVoice);
			when(mock.textToAudio(piperVoice, "hola mundo")).thenReturn(samples);
		})) {
			PiperTtsEngine engine = new PiperTtsEngine(MAPPER, cacheDir);
			try {
				assertTrue(engine.isAvailable());
				assertEquals("", engine.unavailableReason());

				assertEquals("tts.error.emptyText",
					assertThrows(TtsSynthesisException.class, () -> engine.synthesize(null, voice, 1.0)).messageKey());
				assertEquals("tts.error.noVoice",
					assertThrows(TtsSynthesisException.class, () -> engine.synthesize("hola", null, 1.0)).messageKey());

				Path wav = engine.synthesize("hola mundo", voice, 1.0);
				assertTrue(Files.isRegularFile(wav));
				assertEquals(cacheDir, wav.getParent());
				assertTrue(wav.getFileName().toString().startsWith("speech-"));
				assertTrue(wav.getFileName().toString().endsWith(".wav"));

				byte[] bytes = Files.readAllBytes(wav);
				assertEquals(44 + samples.length * 2, bytes.length);
				assertEquals("RIFF", new String(bytes, 0, 4));
				assertEquals("WAVE", new String(bytes, 8, 4));
				assertEquals("fmt ", new String(bytes, 12, 4));
				assertEquals("data", new String(bytes, 36, 4));
				assertEquals(36 + samples.length * 2, leInt(bytes, 4));
				assertEquals(1, leShort(bytes, 20)); // PCM
				assertEquals(1, leShort(bytes, 22)); // mono
				assertEquals(22050, leInt(bytes, 24));
				assertEquals(22050 * 2, leInt(bytes, 28));
				assertEquals(2, leShort(bytes, 32));
				assertEquals(16, leShort(bytes, 34));
				assertEquals(samples.length * 2, leInt(bytes, 40));
				for (int i = 0; i < samples.length; i++) {
					short decoded = (short) ((bytes[44 + i * 2] & 0xFF) | (bytes[44 + i * 2 + 1] << 8));
					assertEquals(samples[i], decoded);
				}
				assertEquals(0L, WavWriter.durationMillis(samples.length, 22050));
			} finally {
				engine.shutdown();
			}
		}
	}

	@Test
	void rejectsEmptyAudioSamplesAndWrapsPiperExceptionsWithoutPoisoningWorker(@TempDir Path tempDir)
			throws Exception {
		Path voiceDir = tempDir.resolve("voices");
		Path cacheDir = tempDir.resolve("cache");
		VoiceDescriptor voice = createVoice(voiceDir, "es_ES-test-medium", standardConfig(), Map.of());
		PiperVoice piperVoice = mock(PiperVoice.class);
		when(piperVoice.getSampleRate()).thenReturn(22050);

		try (var _ = Mockito.mockConstruction(PiperJNI.class, (mock, ctx) -> {
			when(mock.loadVoice(any(), any(), anyLong())).thenReturn(piperVoice);
			when(mock.textToAudio(piperVoice, "empty")).thenReturn(new short[0]);
			when(mock.textToAudio(piperVoice, "null")).thenReturn(null);
			when(mock.textToAudio(piperVoice, "iofail")).thenThrow(new IOException("onnx crash"));
			when(mock.textToAudio(piperVoice, "notinit")).thenThrow(mock(PiperJNI.NotInitialized.class));
			when(mock.textToAudio(piperVoice, "recover")).thenReturn(new short[] {10, 20, 30});
		})) {
			PiperTtsEngine engine = new PiperTtsEngine(MAPPER, cacheDir);
			try {
				assertTrue(engine.isAvailable());

				assertEquals("tts.error.emptyAudio",
					assertThrows(TtsSynthesisException.class,
						() -> engine.synthesize("empty", voice, 1.0)).messageKey());
				assertEquals("tts.error.emptyAudio",
					assertThrows(TtsSynthesisException.class,
						() -> engine.synthesize("null", voice, 1.0)).messageKey());

				TtsSynthesisException ioEx = assertThrows(TtsSynthesisException.class,
					() -> engine.synthesize("iofail", voice, 1.0));
				assertEquals("tts.error.failed", ioEx.messageKey());
				assertTrue(ioEx.getCause() instanceof IOException);

				TtsSynthesisException notInitEx = assertThrows(TtsSynthesisException.class,
					() -> engine.synthesize("notinit", voice, 1.0));
				assertEquals("tts.error.failed", notInitEx.messageKey());

				assertFalse(hasWavFiles(cacheDir));
				Path recovered = engine.synthesize("recover", voice, 1.0);
				assertTrue(Files.isRegularFile(recovered));
			} finally {
				engine.shutdown();
			}
		}
	}

	@Test
	void wrapsMissingVoiceFileLoadErrors(@TempDir Path tempDir) throws Exception {
		Path voiceDir = tempDir.resolve("voices");
		VoiceDescriptor voice = createVoice(voiceDir, "es_ES-test-medium", standardConfig(), Map.of());

		try (var _ = Mockito.mockConstruction(PiperJNI.class, (mock, ctx) ->
				when(mock.loadVoice(any(), any(), anyLong())).thenThrow(new FileNotFoundException("missing model")))) {
			PiperTtsEngine engine = new PiperTtsEngine(MAPPER, tempDir.resolve("cache"));
			try {
				assertTrue(engine.isAvailable());
				TtsSynthesisException ex = assertThrows(TtsSynthesisException.class,
					() -> engine.synthesize("hola", voice, 1.0));
				assertEquals("tts.error.failed", ex.messageKey());
				assertTrue(ex.getCause() instanceof FileNotFoundException);
			} finally {
				engine.shutdown();
			}
		}
	}

	@Test
	void serializesConcurrentSynthesisRequestsOnSingleWorkerThread(@TempDir Path tempDir) throws Exception {
		Path voiceDir = tempDir.resolve("voices");
		VoiceDescriptor voice = createVoice(voiceDir, "es_ES-test-medium", standardConfig(), Map.of());
		PiperVoice piperVoice = mock(PiperVoice.class);
		when(piperVoice.getSampleRate()).thenReturn(22050);

		AtomicInteger activeCalls = new AtomicInteger();
		AtomicInteger maxConcurrent = new AtomicInteger();
		List<String> trace = Collections.synchronizedList(new ArrayList<>());

		try (var _ = Mockito.mockConstruction(PiperJNI.class, (mock, ctx) -> {
			when(mock.loadVoice(any(), any(), anyLong())).thenReturn(piperVoice);
			when(mock.textToAudio(eq(piperVoice), any())).thenAnswer(inv -> {
				int concurrent = activeCalls.incrementAndGet();
				maxConcurrent.accumulateAndGet(concurrent, Math::max);
				assertEquals("piper-tts", Thread.currentThread().getName());
				String phrase = inv.getArgument(1);
				trace.add("start:" + phrase);
				Thread.yield();
				trace.add("end:" + phrase);
				activeCalls.decrementAndGet();
				return new short[] {100, -100};
			});
		})) {
			PiperTtsEngine engine = new PiperTtsEngine(MAPPER, tempDir.resolve("cache"));
			try {
				assertTrue(engine.isAvailable());

				int threadCount = 8;
				CyclicBarrier gate = new CyclicBarrier(threadCount);
				List<Callable<Path>> callables = new ArrayList<>();
				for (int i = 0; i < threadCount; i++) {
					String phrase = "msg-" + i;
					callables.add(() -> {
						gate.await(5, TimeUnit.SECONDS);
						return engine.synthesize(phrase, voice, 1.0);
					});
				}

				try (ExecutorService pool = Executors.newFixedThreadPool(threadCount)) {
					List<Future<Path>> futures = pool.invokeAll(callables);
					for (Future<Path> future : futures) {
						assertTrue(Files.isRegularFile(future.get(5, TimeUnit.SECONDS)));
					}
				}

				assertEquals(1, maxConcurrent.get(), "PiperJNI must never be entered concurrently");
				assertEquals(threadCount * 2, trace.size());
				for (int i = 0; i < trace.size(); i += 2) {
					String started = trace.get(i).substring("start:".length());
					String ended = trace.get(i + 1).substring("end:".length());
					assertEquals(started, ended, "worker invocations must not interleave: " + trace);
				}
			} finally {
				engine.shutdown();
			}
		}
	}

	@Test
	void cachesVoicesAndDerivesClampedLengthScaleConfigs(@TempDir Path tempDir) throws Exception {
		Path voiceDir = tempDir.resolve("voices");
		Path cacheDir = tempDir.resolve("cache");
		String configWithoutInference = """
			{
			  "audio": { "sample_rate": 22050 },
			  "language": { "code": "es_ES" },
			  "speaker_id_map": {}
			}
			""";
		VoiceDescriptor voice = createVoice(voiceDir, "es_ES-claude-high", configWithoutInference, Map.of());
		PiperVoice defaultPiperVoice = mock(PiperVoice.class);
		PiperVoice fastPiperVoice = mock(PiperVoice.class);
		PiperVoice slowPiperVoice = mock(PiperVoice.class);
		when(defaultPiperVoice.getSampleRate()).thenReturn(22050);
		when(fastPiperVoice.getSampleRate()).thenReturn(22050);
		when(slowPiperVoice.getSampleRate()).thenReturn(22050);

		try (MockedConstruction<PiperJNI> constructed = Mockito.mockConstruction(PiperJNI.class, (mock, ctx) -> {
			when(mock.loadVoice(eq(voice.model()), eq(voice.config()), anyLong())).thenReturn(defaultPiperVoice);
			when(mock.loadVoice(eq(voice.model()), eq(cacheDir.resolve("config/es_ES-claude-high-speed2.0.json")),
				anyLong())).thenReturn(fastPiperVoice);
			when(mock.loadVoice(eq(voice.model()), eq(cacheDir.resolve("config/es_ES-claude-high-speed0.5.json")),
				anyLong())).thenReturn(slowPiperVoice);
			when(mock.textToAudio(any(), any())).thenReturn(new short[] {1, 2, 3});
		})) {
			PiperTtsEngine engine = new PiperTtsEngine(MAPPER, cacheDir);
			try {
				assertTrue(engine.isAvailable());
				PiperJNI piperMock = constructed.constructed().getFirst();

				// Natural speed (1.0, 0.0, -3.0) uses original config directly and caches PiperVoice
				engine.synthesize("uno", voice, 1.0);
				engine.synthesize("dos", voice, 0.0);
				engine.synthesize("tres", voice, -3.0);
				assertFalse(Files.exists(cacheDir.resolve("config")));
				verify(piperMock, times(1)).loadVoice(voice.model(), voice.config(), 0L);

				// Speed above 2.0 clamps to 2.0 -> length_scale = 0.5
				engine.synthesize("rapido", voice, 4.0);
				engine.synthesize("rapido2", voice, 2.0);
				Path fastConfig = cacheDir.resolve("config/es_ES-claude-high-speed2.0.json");
				assertTrue(Files.isRegularFile(fastConfig));
				JsonNode fastNode = MAPPER.readTree(Files.readString(fastConfig));
				assertEquals(0.5, fastNode.path("inference").path("length_scale").asDouble(), 1e-9);
				assertEquals(22050, fastNode.path("audio").path("sample_rate").asInt());
				verify(piperMock, times(1)).loadVoice(voice.model(), fastConfig, 0L);

				// Speed below 0.5 clamps to 0.5 -> length_scale = 2.0
				engine.synthesize("lento", voice, 0.1);
				engine.synthesize("lento2", voice, 0.5);
				Path slowConfig = cacheDir.resolve("config/es_ES-claude-high-speed0.5.json");
				assertTrue(Files.isRegularFile(slowConfig));
				JsonNode slowNode = MAPPER.readTree(Files.readString(slowConfig));
				assertEquals(2.0, slowNode.path("inference").path("length_scale").asDouble(), 1e-9);
				verify(piperMock, times(1)).loadVoice(voice.model(), slowConfig, 0L);
			} finally {
				engine.shutdown();
			}

			// A fresh engine pointing at the same cache directory reuses the derived config on disk
			PiperTtsEngine engine2 = new PiperTtsEngine(MAPPER, cacheDir);
			try {
				assertTrue(engine2.isAvailable());
				Path fastConfig = cacheDir.resolve("config/es_ES-claude-high-speed2.0.json");
				var node = (com.fasterxml.jackson.databind.node.ObjectNode) MAPPER.readTree(
					Files.readString(fastConfig));
				node.put("cachedMarker", true);
				MAPPER.writeValue(fastConfig.toFile(), node);

				engine2.synthesize("otra vez", voice, 2.0);
				assertTrue(MAPPER.readTree(Files.readString(fastConfig)).path("cachedMarker").asBoolean(),
					"existing derived speed config on disk must be reused without rewriting");
			} finally {
				engine2.shutdown();
			}
		}
	}

	@Test
	void nanSpeedFallsBackToNaturalPaceInsteadOfWritingNaNConfig(@TempDir Path tempDir) throws Exception {
		Path voiceDir = tempDir.resolve("voices");
		Path cacheDir = tempDir.resolve("cache");
		VoiceDescriptor voice = createVoice(voiceDir, "es_ES-test-medium", standardConfig(), Map.of());
		PiperVoice piperVoice = mock(PiperVoice.class);
		when(piperVoice.getSampleRate()).thenReturn(22050);

		try (MockedConstruction<PiperJNI> constructed = Mockito.mockConstruction(PiperJNI.class, (mock, ctx) -> {
			when(mock.loadVoice(any(), any(), anyLong())).thenReturn(piperVoice);
			when(mock.textToAudio(any(), any())).thenReturn(new short[] {1, 2});
		})) {
			PiperTtsEngine engine = new PiperTtsEngine(MAPPER, cacheDir);
			try {
				assertTrue(engine.isAvailable());

				engine.synthesize("hola", voice, Double.NaN);

				assertFalse(Files.exists(cacheDir.resolve("config/es_ES-test-medium-speedNaN.json")),
					"NaN speed must fall back to 1.0 instead of writing an invalid speedNaN.json config");
				verify(constructed.constructed().getFirst()).loadVoice(voice.model(), voice.config(), 0L);
			} finally {
				engine.shutdown();
			}
		}
	}

	@Test
	void rejectsPathTraversalVoiceIdInDerivedConfig(@TempDir Path tempDir) throws Exception {
		Path voiceDir = tempDir.resolve("voices");
		Path cacheDir = tempDir.resolve("cache");
		VoiceDescriptor evilVoice = createVoice(voiceDir, "../../escape", standardConfig(), Map.of());
		PiperVoice piperVoice = mock(PiperVoice.class);
		when(piperVoice.getSampleRate()).thenReturn(22050);

		try (var _ = Mockito.mockConstruction(PiperJNI.class, (mock, ctx) -> {
			when(mock.loadVoice(any(), any(), anyLong())).thenReturn(piperVoice);
			when(mock.textToAudio(any(), any())).thenReturn(new short[] {1, 2});
		})) {
			PiperTtsEngine engine = new PiperTtsEngine(MAPPER, cacheDir);
			try {
				assertTrue(engine.isAvailable());

				assertThrows(TtsSynthesisException.class, () -> engine.synthesize("hola", evilVoice, 1.5));
				assertFalse(Files.exists(tempDir.resolve("escape-speed1.5.json")),
					"derived speed config must never be written outside configCacheDir");
			} finally {
				engine.shutdown();
			}
		}
	}

	@Test
	void interruptingWaitingCallerCancelsQueuedTaskAndPreservesInterruptFlag(@TempDir Path tempDir)
			throws Exception {
		Path voiceDir = tempDir.resolve("voices");
		VoiceDescriptor voice = createVoice(voiceDir, "es_ES-test-medium", standardConfig(), Map.of());
		PiperVoice piperVoice = mock(PiperVoice.class);
		when(piperVoice.getSampleRate()).thenReturn(22050);

		CountDownLatch firstStarted = new CountDownLatch(1);
		CountDownLatch releaseFirst = new CountDownLatch(1);
		List<String> synthesized = Collections.synchronizedList(new ArrayList<>());

		try (var _ = Mockito.mockConstruction(PiperJNI.class, (mock, ctx) -> {
			when(mock.loadVoice(any(), any(), anyLong())).thenReturn(piperVoice);
			when(mock.textToAudio(eq(piperVoice), any())).thenAnswer(inv -> {
				String text = inv.getArgument(1);
				synthesized.add(text);
				if ("first".equals(text)) {
					firstStarted.countDown();
					assertTrue(releaseFirst.await(5, TimeUnit.SECONDS));
				}
				return new short[] {5, 6};
			});
		})) {
			PiperTtsEngine engine = new PiperTtsEngine(MAPPER, tempDir.resolve("cache"));
			try {
				assertTrue(engine.isAvailable());

				try (ExecutorService pool = Executors.newSingleThreadExecutor()) {
					Future<Path> firstFuture = pool.submit(() -> engine.synthesize("first", voice, 1.0));
					assertTrue(firstStarted.await(5, TimeUnit.SECONDS));

					AtomicReference<TtsSynthesisException> secondError = new AtomicReference<>();
					AtomicBoolean interruptedFlagPreserved = new AtomicBoolean(false);
					Thread caller2 = new Thread(() -> {
						try {
							engine.synthesize("second", voice, 1.0);
						} catch (TtsSynthesisException e) {
							secondError.set(e);
							interruptedFlagPreserved.set(Thread.currentThread().isInterrupted());
						}
					}, "caller-2");
					caller2.start();

					// Wait deterministically until caller-2 has submitted task #2 and entered Future.get()
					long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(5);
					while (caller2.getState() != Thread.State.TIMED_WAITING && System.nanoTime() < deadline) {
						Thread.onSpinWait();
					}
					assertEquals(Thread.State.TIMED_WAITING, caller2.getState());

					caller2.interrupt();
					caller2.join(5000);
					assertFalse(caller2.isAlive());
					assertEquals("tts.error.interrupted", secondError.get().messageKey());
					assertTrue(interruptedFlagPreserved.get(), "interrupt status must be restored");

					releaseFirst.countDown();
					assertTrue(Files.isRegularFile(firstFuture.get(5, TimeUnit.SECONDS)));

					// Drain the single-thread worker with a sentinel task
					assertTrue(Files.isRegularFile(engine.synthesize("third", voice, 1.0)));
					assertEquals(List.of("first", "third"), synthesized,
						"interrupted caller's queued task should be cancelled instead of running");
				}
			} finally {
				engine.shutdown();
			}
		}
	}

	@Test
	void shutdownClosesAllVoicesTerminatesPiperAndIsIdempotent(@TempDir Path tempDir) throws Exception {
		Path voiceDir = tempDir.resolve("voices");
		VoiceDescriptor v1 = createVoice(voiceDir, "v1", standardConfig(), Map.of());
		VoiceDescriptor v2 = createVoice(voiceDir, "v2", standardConfig(), Map.of());
		PiperVoice pv1 = mock(PiperVoice.class);
		PiperVoice pv2 = mock(PiperVoice.class);
		when(pv1.getSampleRate()).thenReturn(22050);
		when(pv2.getSampleRate()).thenReturn(22050);

		CountDownLatch piperClosed = new CountDownLatch(1);
		try (MockedConstruction<PiperJNI> constructed = Mockito.mockConstruction(PiperJNI.class, (mock, ctx) -> {
			when(mock.loadVoice(any(), eq(v1.config()), anyLong())).thenReturn(pv1);
			when(mock.loadVoice(any(), eq(v2.config()), anyLong())).thenReturn(pv2);
			when(mock.textToAudio(any(), any())).thenReturn(new short[] {1, 2});
			doAnswer(inv -> {
				piperClosed.countDown();
				return null;
			}).when(mock).close();
		})) {
			PiperTtsEngine engine = new PiperTtsEngine(MAPPER, tempDir.resolve("cache"));
			assertTrue(engine.isAvailable());
			engine.synthesize("a", v1, 1.0);
			engine.synthesize("b", v2, 1.0);

			engine.shutdown();
			assertTrue(piperClosed.await(2, TimeUnit.SECONDS));

			PiperJNI piperMock = constructed.constructed().getFirst();
			verify(pv1).close();
			verify(pv2).close();
			verify(piperMock).terminate();
			verify(piperMock).close();

			assertDoesNotThrow(engine::shutdown, "repeated shutdown must be idempotent");
		}
	}

	@Test
	void shutdownStillClosesPiperWhenClosingACachedVoiceThrows(@TempDir Path tempDir) throws Exception {
		Path voiceDir = tempDir.resolve("voices");
		VoiceDescriptor v1 = createVoice(voiceDir, "v1", standardConfig(), Map.of());
		VoiceDescriptor v2 = createVoice(voiceDir, "v2", standardConfig(), Map.of());
		PiperVoice pv1 = mock(PiperVoice.class);
		PiperVoice pv2 = mock(PiperVoice.class);
		when(pv1.getSampleRate()).thenReturn(22050);
		when(pv2.getSampleRate()).thenReturn(22050);
		doThrow(new RuntimeException("native close failure")).when(pv1).close();

		CountDownLatch piperClosed = new CountDownLatch(1);
		try (MockedConstruction<PiperJNI> constructed = Mockito.mockConstruction(PiperJNI.class, (mock, ctx) -> {
			when(mock.loadVoice(any(), eq(v1.config()), anyLong())).thenReturn(pv1);
			when(mock.loadVoice(any(), eq(v2.config()), anyLong())).thenReturn(pv2);
			when(mock.textToAudio(any(), any())).thenReturn(new short[] {1, 2});
			doAnswer(inv -> {
				piperClosed.countDown();
				return null;
			}).when(mock).close();
		})) {
			PiperTtsEngine engine = new PiperTtsEngine(MAPPER, tempDir.resolve("cache"));
			assertTrue(engine.isAvailable());
			engine.synthesize("a", v1, 1.0);
			engine.synthesize("b", v2, 1.0);

			engine.shutdown();
			assertTrue(piperClosed.await(2, TimeUnit.SECONDS),
				"piper.close() must still run when closing a voice throws");

			PiperJNI piperMock = constructed.constructed().getFirst();
			verify(pv2).close();
			verify(piperMock).terminate();
			verify(piperMock).close();
		}
	}

	@Test
	void synthesizeAfterShutdownFailsCleanlyWithoutLeakingNewPiperInstance(@TempDir Path tempDir)
			throws Exception {
		Path voiceDir = tempDir.resolve("voices");
		VoiceDescriptor voice = createVoice(voiceDir, "v1", standardConfig(), Map.of());
		PiperVoice pv = mock(PiperVoice.class);
		when(pv.getSampleRate()).thenReturn(22050);

		CountDownLatch piperClosed = new CountDownLatch(1);
		try (MockedConstruction<PiperJNI> constructed = Mockito.mockConstruction(PiperJNI.class, (mock, ctx) -> {
			when(mock.loadVoice(any(), any(), anyLong())).thenReturn(pv);
			when(mock.textToAudio(any(), any())).thenReturn(new short[] {1, 2});
			doAnswer(inv -> {
				piperClosed.countDown();
				return null;
			}).when(mock).close();
		})) {
			PiperTtsEngine engine = new PiperTtsEngine(MAPPER, tempDir.resolve("cache"));
			assertTrue(engine.isAvailable());
			engine.shutdown();
			assertTrue(piperClosed.await(2, TimeUnit.SECONDS));

			assertThrows(TtsSynthesisException.class, () -> engine.synthesize("after", voice, 1.0),
				"synthesize after shutdown must throw TtsSynthesisException, not RejectedExecutionException");
			assertEquals(1, constructed.constructed().size(),
				"must not construct and leak a second PiperJNI after shutdown");
		}
	}

	@Test
	void canUseAndClearCacheHandleMissingAndNestedFiles(@TempDir Path tempDir) throws IOException {
		Path cacheDir = tempDir.resolve("cache");
		PiperTtsEngine engine = new PiperTtsEngine(MAPPER, cacheDir);
		try {
			assertEquals(0, engine.clearCache());
			assertFalse(engine.canUse(null));

			Path missingDir = tempDir.resolve("missing");
			assertFalse(engine.canUse(new VoiceDescriptor("x", "x", "es", "Es",
				missingDir.resolve("m.onnx"), missingDir.resolve("m.onnx.json"), 22050, Map.of(), 0L)));

			Path dirAsFile = tempDir.resolve("dir");
			Files.createDirectories(dirAsFile);
			assertFalse(engine.canUse(new VoiceDescriptor("x", "x", "es", "Es",
				dirAsFile, dirAsFile, 22050, Map.of(), 0L)));

			VoiceDescriptor valid = createVoice(tempDir.resolve("voices"), "ok", standardConfig(), Map.of());
			assertTrue(engine.canUse(valid));

			Files.createDirectories(cacheDir.resolve("config"));
			Files.writeString(cacheDir.resolve("speech-1.wav"), "wav1");
			Files.writeString(cacheDir.resolve("speech-2.wav"), "wav2");
			Files.writeString(cacheDir.resolve("config/ok-speed1.5.json"), "{}");

			assertEquals(3, engine.clearCache());
			assertFalse(Files.exists(cacheDir.resolve("speech-1.wav")));
			assertFalse(Files.exists(cacheDir.resolve("config/ok-speed1.5.json")));
		} finally {
			engine.shutdown();
		}
	}

	private static boolean hasWavFiles(Path dir) throws IOException {
		if (!Files.isDirectory(dir)) {
			return false;
		}
		try (var entries = Files.list(dir)) {
			return entries.anyMatch(p -> p.toString().endsWith(".wav"));
		}
	}

	private static int leInt(byte[] bytes, int offset) {
		return (bytes[offset] & 0xFF)
			| ((bytes[offset + 1] & 0xFF) << 8)
			| ((bytes[offset + 2] & 0xFF) << 16)
			| ((bytes[offset + 3] & 0xFF) << 24);
	}

	private static int leShort(byte[] bytes, int offset) {
		return (bytes[offset] & 0xFF) | ((bytes[offset + 1] & 0xFF) << 8);
	}
}
