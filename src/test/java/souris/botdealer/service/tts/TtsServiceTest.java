/*
 * BotDealer - Copyright (C) 2026 Sebastián García - GPL-3.0 (see LICENSE).
 */
package souris.botdealer.service.tts;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Consumer;

import com.sedmelluq.discord.lavaplayer.track.AudioTrack;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.InOrder;
import souris.botdealer.service.discord.UiEventBus;
import souris.botdealer.service.music.MusicService;
import souris.botdealer.settings.AppSettingKey;
import souris.botdealer.settings.AppSettingsService;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyDouble;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

/**
 * Orchestration, music ducking ordering, concurrency, and error recovery tests for
 * {@link TtsService}.
 */
class TtsServiceTest {

	private static final long GUILD_ID = 987654321L;

	private PiperTtsEngine engine;
	private VoiceRegistry voices;
	private MusicService music;
	private AppSettingsService settings;
	private UiEventBus uiEvents;
	private ScheduledExecutorService scheduler;
	private TtsService service;

	private VoiceDescriptor spanishVoice;
	private VoiceDescriptor englishVoice;

	@BeforeEach
	void setUp() {
		engine = mock(PiperTtsEngine.class);
		voices = mock(VoiceRegistry.class);
		music = mock(MusicService.class);
		settings = mock(AppSettingsService.class);
		uiEvents = mock(UiEventBus.class);
		scheduler = mock(ScheduledExecutorService.class);

		spanishVoice = new VoiceDescriptor("es_MX-claude-high", "Español · high", "es_MX", "Español",
			Path.of("es.onnx"), Path.of("es.onnx.json"), 22050, Map.of(), 100L);
		englishVoice = new VoiceDescriptor("en_US-amy-medium", "English · medium", "en_US", "English",
			Path.of("en.onnx"), Path.of("en.onnx.json"), 22050, Map.of(), 100L);

		when(engine.isAvailable()).thenReturn(true);
		when(engine.unavailableReason()).thenReturn("");
		when(voices.voices()).thenReturn(List.of(spanishVoice, englishVoice));
		when(voices.defaultVoice()).thenReturn(Optional.of(spanishVoice));
		when(voices.findAny()).thenReturn(Optional.of(spanishVoice));
		when(voices.find(any())).thenReturn(Optional.empty());
		when(voices.find("en_US-amy-medium")).thenReturn(Optional.of(englishVoice));

		when(settings.getBoolean(AppSettingKey.TTS_ENABLED)).thenReturn(true);
		when(settings.get(AppSettingKey.TTS_VOICE)).thenReturn("");
		when(settings.getDouble(AppSettingKey.TTS_SPEED)).thenReturn(1.0);
		when(settings.getBoolean(AppSettingKey.TTS_DUCK)).thenReturn(true);
		when(settings.getInt(AppSettingKey.TTS_DUCK_PERCENT)).thenReturn(25);
		when(settings.getInt(AppSettingKey.TTS_MAX_LENGTH)).thenReturn(300);

		when(music.isConnected(GUILD_ID)).thenReturn(true);
		when(music.volume(GUILD_ID)).thenReturn(100);

		service = new TtsService(engine, voices, new TtsTextSanitizer(), music, settings, uiEvents, scheduler);
	}

	@Test
	void readinessAndUnavailableReasonReflectEngineAndVoiceAvailability() {
		assertTrue(service.isReady());
		assertEquals("", service.unavailableReason());

		when(voices.voices()).thenReturn(List.of());
		assertFalse(service.isReady());
		assertEquals("tts.error.noVoice", service.unavailableReason());

		when(engine.isAvailable()).thenReturn(false);
		when(engine.unavailableReason()).thenReturn("native load failed");
		assertFalse(service.isReady());
		assertEquals("native load failed", service.unavailableReason());
	}

	@Test
	void voiceResolutionFallsBackFromConfiguredVoiceToDefault() {
		when(settings.get(AppSettingKey.TTS_VOICE)).thenReturn("en_US-amy-medium");
		assertEquals(englishVoice, service.voiceFor(GUILD_ID).orElseThrow());

		when(settings.get(AppSettingKey.TTS_VOICE)).thenReturn("deleted-voice");
		assertEquals(spanishVoice, service.voiceFor(GUILD_ID).orElseThrow());

		assertEquals(spanishVoice, service.voices_().orElseThrow());
	}

	@Test
	void speakRejectsPreconditionFailuresSynchronouslyWithoutStartingSynthesis() {
		when(settings.getBoolean(AppSettingKey.TTS_ENABLED)).thenReturn(false);
		assertFalse(service.speak(GUILD_ID, "hola"));
		verify(uiEvents).publish(new TtsEvents.SpeechFailed(GUILD_ID, "tts.error.disabled", ""));

		when(settings.getBoolean(AppSettingKey.TTS_ENABLED)).thenReturn(true);
		when(engine.isAvailable()).thenReturn(false);
		when(engine.unavailableReason()).thenReturn("no piper");
		assertFalse(service.speak(GUILD_ID, "hola"));
		verify(uiEvents).publish(new TtsEvents.SpeechFailed(GUILD_ID, "tts.error.engineUnavailable", "no piper"));

		when(engine.isAvailable()).thenReturn(true);
		when(voices.defaultVoice()).thenReturn(Optional.empty());
		assertFalse(service.speak(GUILD_ID, "hola"));
		verify(uiEvents).publish(new TtsEvents.SpeechFailed(GUILD_ID, "tts.error.noVoice", ""));

		when(voices.defaultVoice()).thenReturn(Optional.of(spanishVoice));
		assertFalse(service.speak(GUILD_ID, "<@123> https://example.com"));
		verify(uiEvents).publish(new TtsEvents.SpeechFailed(GUILD_ID, "tts.error.emptyText", ""));

		when(music.isConnected(GUILD_ID)).thenReturn(false);
		assertFalse(service.speak(GUILD_ID, "hola"));
		verify(uiEvents).publish(new TtsEvents.SpeechFailed(GUILD_ID, "tts.error.notConnected", ""));

		verify(engine, never()).synthesize(anyString(), any(), anyDouble());
	}

	@Test
	void speakDucksEnqueuesPublishesAndRestoresVolumeInStrictOrder() throws Exception {
		when(music.volume(GUILD_ID)).thenReturn(80);
		when(settings.getDouble(AppSettingKey.TTS_SPEED)).thenReturn(1.2);
		when(settings.getInt(AppSettingKey.TTS_MAX_LENGTH)).thenReturn(15);
		Path wavPath = Path.of("speech-1.wav");
		when(engine.synthesize("hola mundo", spanishVoice, 1.2)).thenReturn(wavPath);

		AudioTrack track = mock(AudioTrack.class);
		when(track.getDuration()).thenReturn(1500L);
		doAnswer(inv -> {
			Consumer<AudioTrack> onQueued = inv.getArgument(2);
			onQueued.accept(track);
			return null;
		}).when(music).enqueueLocalFile(eq(GUILD_ID), eq(wavPath), any());

		List<Runnable> restoreTasks = Collections.synchronizedList(new ArrayList<>());
		CountDownLatch restoreScheduled = new CountDownLatch(1);
		when(scheduler.schedule(any(Runnable.class), eq(1900L), eq(TimeUnit.MILLISECONDS))).thenAnswer(inv -> {
			restoreTasks.add(inv.getArgument(0));
			restoreScheduled.countDown();
			return mock(ScheduledFuture.class);
		});

		assertTrue(service.speak(GUILD_ID, "<@42> **hola** mundo maravilloso https://example.com"));
		assertTrue(restoreScheduled.await(5, TimeUnit.SECONDS));

		// Synthesis completes before ducking; ducking occurs before scheduling restore;
		// running the scheduled restore sets volume back to 80.
		InOrder order = inOrder(engine, music, uiEvents, scheduler);
		order.verify(engine).synthesize("hola mundo", spanishVoice, 1.2);
		order.verify(music).setVolume(GUILD_ID, 20);
		order.verify(scheduler).schedule(any(Runnable.class), eq(1900L), eq(TimeUnit.MILLISECONDS));

		verify(music).enqueueLocalFile(eq(GUILD_ID), eq(wavPath), any());
		verify(uiEvents).publish(new TtsEvents.SpeechQueued(GUILD_ID, "hola mundo", 1500L));

		restoreTasks.getFirst().run();
		order.verify(music).setVolume(GUILD_ID, 80);
	}

	@Test
	void speakWithoutDuckingSkipsVolumeChangesAndScheduler() throws Exception {
		when(settings.getBoolean(AppSettingKey.TTS_DUCK)).thenReturn(false);
		Path wavPath = Path.of("speech-noduck.wav");
		when(engine.synthesize("hola", spanishVoice, 1.0)).thenReturn(wavPath);

		AudioTrack track = mock(AudioTrack.class);
		when(track.getDuration()).thenReturn(750L);
		doAnswer(inv -> {
			Consumer<AudioTrack> onQueued = inv.getArgument(2);
			onQueued.accept(track);
			return null;
		}).when(music).enqueueLocalFile(eq(GUILD_ID), eq(wavPath), any());

		CountDownLatch published = new CountDownLatch(1);
		doAnswer(inv -> {
			published.countDown();
			return null;
		}).when(uiEvents).publish(any());

		assertTrue(service.speak(GUILD_ID, "hola"));
		assertTrue(published.await(5, TimeUnit.SECONDS));

		verify(uiEvents).publish(new TtsEvents.SpeechQueued(GUILD_ID, "hola", 750L));
		verify(music, never()).setVolume(anyLong(), anyInt());
		verifyNoInteractions(scheduler);
	}

	@Test
	void speakDoesNotDuckMusicWhenSynthesisThrowsTtsOrUnexpectedError() throws Exception {
		when(engine.synthesize("timeout", spanishVoice, 1.0))
			.thenThrow(new TtsSynthesisException("tts.error.timeout"));
		when(engine.synthesize("crash", spanishVoice, 1.0))
			.thenThrow(new IllegalStateException("unexpected"));

		CountDownLatch bothFailed = new CountDownLatch(2);
		List<Object> events = Collections.synchronizedList(new ArrayList<>());
		doAnswer(inv -> {
			events.add(inv.getArgument(0));
			bothFailed.countDown();
			return null;
		}).when(uiEvents).publish(any());

		assertTrue(service.speak(GUILD_ID, "timeout"));
		assertTrue(service.speak(GUILD_ID, "crash"));
		assertTrue(bothFailed.await(5, TimeUnit.SECONDS));

		assertTrue(events.contains(new TtsEvents.SpeechFailed(GUILD_ID, "tts.error.timeout", "")));
		assertTrue(events.contains(new TtsEvents.SpeechFailed(GUILD_ID, "tts.error.failed", "")));
		verify(music, never()).setVolume(anyLong(), anyInt());
		verify(music, never()).enqueueLocalFile(anyLong(), any(), any());
		verifyNoInteractions(scheduler);
	}

	@Test
	void restoresOrPreservesVolumeWhenEnqueueLocalFileThrows() throws Exception {
		AtomicInteger guildVolume = new AtomicInteger(100);
		when(music.volume(GUILD_ID)).thenAnswer(inv -> guildVolume.get());
		doAnswer(inv -> {
			guildVolume.set(inv.getArgument(1));
			return null;
		}).when(music).setVolume(eq(GUILD_ID), anyInt());

		Path wavPath = Path.of("speech-err.wav");
		when(engine.synthesize("hola", spanishVoice, 1.0)).thenReturn(wavPath);
		doThrow(new IllegalStateException("audio player unavailable"))
			.when(music).enqueueLocalFile(eq(GUILD_ID), eq(wavPath), any());

		CountDownLatch failedPublished = new CountDownLatch(1);
		doAnswer(inv -> {
			failedPublished.countDown();
			return null;
		}).when(uiEvents).publish(any());

		assertTrue(service.speak(GUILD_ID, "hola"));
		assertTrue(failedPublished.await(5, TimeUnit.SECONDS));

		verify(uiEvents).publish(new TtsEvents.SpeechFailed(GUILD_ID, "tts.error.failed", ""));
		assertEquals(100, guildVolume.get(),
			"music volume must not remain stuck at ducked level when enqueueLocalFile fails");
	}

	@Test
	void doesNotLeaveMusicDuckedWhenEnqueueLocalFileFailsAsynchronouslyWithoutCallingOnQueued() throws Exception {
		AtomicInteger guildVolume = new AtomicInteger(100);
		when(music.volume(GUILD_ID)).thenAnswer(inv -> guildVolume.get());
		doAnswer(inv -> {
			guildVolume.set(inv.getArgument(1));
			return null;
		}).when(music).setVolume(eq(GUILD_ID), anyInt());

		Path wavPath = Path.of("speech-noload.wav");
		when(engine.synthesize("hola", spanishVoice, 1.0)).thenReturn(wavPath);

		AtomicInteger volumeWhenEnqueued = new AtomicInteger(-1);
		CountDownLatch enqueueCalled = new CountDownLatch(1);
		// Simulates LavaPlayer loadFailed / noMatches / missing DirectLoaderImpl (onQueued never called)
		doAnswer(inv -> {
			volumeWhenEnqueued.set(guildVolume.get());
			enqueueCalled.countDown();
			return null;
		}).when(music).enqueueLocalFile(eq(GUILD_ID), eq(wavPath), any());

		assertTrue(service.speak(GUILD_ID, "hola"));
		assertTrue(enqueueCalled.await(5, TimeUnit.SECONDS));

		assertEquals(100, volumeWhenEnqueued.get(),
			"volume must not be ducked before track actually loads and queues");
	}

	@Test
	void overlappingSpeakRequestsRestoreOriginalVolumeWithoutRatchetingDown() throws Exception {
		AtomicInteger guildVolume = new AtomicInteger(100);
		when(music.volume(GUILD_ID)).thenAnswer(inv -> guildVolume.get());
		doAnswer(inv -> {
			guildVolume.set(inv.getArgument(1));
			return null;
		}).when(music).setVolume(eq(GUILD_ID), anyInt());

		Path wav1 = Path.of("speech-1.wav");
		Path wav2 = Path.of("speech-2.wav");
		when(engine.synthesize("first", spanishVoice, 1.0)).thenReturn(wav1);
		when(engine.synthesize("second", spanishVoice, 1.0)).thenReturn(wav2);

		AudioTrack track = mock(AudioTrack.class);
		when(track.getDuration()).thenReturn(1000L);
		doAnswer(inv -> {
			Consumer<AudioTrack> onQueued = inv.getArgument(2);
			onQueued.accept(track);
			return null;
		}).when(music).enqueueLocalFile(eq(GUILD_ID), any(), any());

		List<Runnable> unduckTasks = Collections.synchronizedList(new ArrayList<>());
		CountDownLatch firstScheduled = new CountDownLatch(1);
		CountDownLatch secondScheduled = new CountDownLatch(2);
		when(scheduler.schedule(any(Runnable.class), anyLong(), any(TimeUnit.class))).thenAnswer(inv -> {
			unduckTasks.add(inv.getArgument(0));
			firstScheduled.countDown();
			secondScheduled.countDown();
			return mock(ScheduledFuture.class);
		});

		// Request 1 ducks and schedules restore #1 (which has not fired yet)
		assertTrue(service.speak(GUILD_ID, "first"));
		assertTrue(firstScheduled.await(5, TimeUnit.SECONDS));

		// Request 2 arrives while Request 1's duck is still active
		assertTrue(service.speak(GUILD_ID, "second"));
		assertTrue(secondScheduled.await(5, TimeUnit.SECONDS));

		for (Runnable task : unduckTasks) {
			task.run();
		}
		assertEquals(100, guildVolume.get(),
			"overlapping ducking must restore the original pre-duck volume, not a previously ducked level");
	}

	@Test
	void mutedGuildRemainsMutedWhenDuckingIsEnabled() throws Exception {
		AtomicInteger guildVolume = new AtomicInteger(0);
		when(music.volume(GUILD_ID)).thenAnswer(inv -> guildVolume.get());
		doAnswer(inv -> {
			guildVolume.set(inv.getArgument(1));
			return null;
		}).when(music).setVolume(eq(GUILD_ID), anyInt());

		Path wavPath = Path.of("speech-muted.wav");
		when(engine.synthesize("hola", spanishVoice, 1.0)).thenReturn(wavPath);

		AudioTrack track = mock(AudioTrack.class);
		when(track.getDuration()).thenReturn(500L);
		doAnswer(inv -> {
			Consumer<AudioTrack> onQueued = inv.getArgument(2);
			onQueued.accept(track);
			return null;
		}).when(music).enqueueLocalFile(eq(GUILD_ID), eq(wavPath), any());

		CountDownLatch queued = new CountDownLatch(1);
		doAnswer(inv -> {
			queued.countDown();
			return null;
		}).when(uiEvents).publish(any());

		assertTrue(service.speak(GUILD_ID, "hola"));
		assertTrue(queued.await(5, TimeUnit.SECONDS));

		assertEquals(0, guildVolume.get(), "ducking must not unmute a muted guild from 0 to 1");
	}

	@Test
	void synthesizeToFileSanitizesFallsBackOnInvalidMaxLengthAndDelegatesClearCache() {
		when(settings.getInt(AppSettingKey.TTS_MAX_LENGTH)).thenReturn(0);
		when(settings.getDouble(AppSettingKey.TTS_SPEED)).thenReturn(1.5);

		TtsSynthesisException ex = assertThrows(TtsSynthesisException.class,
			() -> service.synthesizeToFile("<@1> https://example.com", spanishVoice));
		assertEquals("tts.error.emptyText", ex.messageKey());

		String longInput = "word ".repeat(100);
		Path expected = Path.of("exported.wav");
		when(engine.synthesize(anyString(), eq(spanishVoice), eq(1.5))).thenReturn(expected);

		Path actual = service.synthesizeToFile(longInput, spanishVoice);
		assertEquals(expected, actual);

		when(engine.clearCache()).thenReturn(4);
		assertEquals(4, service.clearCache());
	}
}
