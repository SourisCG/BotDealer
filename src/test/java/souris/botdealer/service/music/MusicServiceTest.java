/*
 * BotDealer - Copyright (C) 2026 Sebastián García - GPL-3.0 (see LICENSE).
 */
package souris.botdealer.service.music;

import java.nio.file.Path;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

import com.sedmelluq.discord.lavaplayer.player.AudioLoadResultHandler;
import com.sedmelluq.discord.lavaplayer.player.AudioPlayer;
import com.sedmelluq.discord.lavaplayer.player.AudioPlayerManager;
import com.sedmelluq.discord.lavaplayer.tools.FriendlyException;
import com.sedmelluq.discord.lavaplayer.track.AudioPlaylist;
import com.sedmelluq.discord.lavaplayer.track.AudioTrack;
import com.sedmelluq.discord.lavaplayer.track.AudioTrackInfo;
import com.sedmelluq.discord.lavaplayer.track.BasicAudioPlaylist;
import net.dv8tion.jda.api.JDA;
import net.dv8tion.jda.api.Permission;
import net.dv8tion.jda.api.entities.Guild;
import net.dv8tion.jda.api.entities.GuildVoiceState;
import net.dv8tion.jda.api.entities.Member;
import net.dv8tion.jda.api.entities.Role;
import net.dv8tion.jda.api.entities.channel.concrete.VoiceChannel;
import net.dv8tion.jda.api.entities.channel.unions.AudioChannelUnion;
import net.dv8tion.jda.api.managers.AudioManager;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.beans.factory.ObjectProvider;
import souris.botdealer.service.discord.DiscordBotService;
import souris.botdealer.service.discord.UiEventBus;
import souris.botdealer.service.economy.GuildConfigService;
import souris.botdealer.service.music.engine.EngineRouter;
import souris.botdealer.service.music.engine.ResolutionException;
import souris.botdealer.settings.AppSettingKey;
import souris.botdealer.settings.AppSettingsService;
import souris.botdealer.util.WavWriter;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * Unit and lifecycle tests for {@link MusicService}, including voice connection,
 * resolution callbacks, permission checks, ducking volume updates and shutdown cleanup.
 */
class MusicServiceTest {

	private static final long GUILD_ID = 1001L;
	private static final long USER_ID = 2002L;
	private static final long CHANNEL_ID = 3003L;

	private DiscordBotService bot;
	private EngineRouter router;
	private AppSettingsService settings;
	private GuildConfigService guildConfig;
	private UiEventBus uiEvents;
	private List<Object> events;
	private ObjectProvider<DirectLoaderImpl> directLoaderProvider;
	private DirectLoaderImpl directLoaderMock;
	private AudioPlayerManager playerManager;
	private AudioPlayer player;
	private AtomicReference<AudioTrack> playingTrack;
	private AtomicBoolean paused;
	private AtomicInteger volume;
	private MusicService service;

	private JDA jda;
	private Guild guild;
	private AudioManager audioManager;
	private Member member;
	private GuildVoiceState voiceState;
	private AudioChannelUnion userChannel;

	@SuppressWarnings("unchecked")
	@BeforeEach
	void setUp() {
		bot = mock(DiscordBotService.class);
		router = mock(EngineRouter.class);
		settings = mock(AppSettingsService.class);
		guildConfig = mock(GuildConfigService.class);
		uiEvents = new UiEventBus();
		events = new CopyOnWriteArrayList<>();
		uiEvents.subscribe(events::add);

		when(settings.getInt(AppSettingKey.MUSIC_MAX_QUEUE_SIZE)).thenReturn(3);
		when(settings.getInt(AppSettingKey.MUSIC_MAX_TRACK_MINUTES)).thenReturn(10);
		when(settings.getInt(AppSettingKey.MUSIC_DEFAULT_VOLUME)).thenReturn(80);

		directLoaderMock = mock(DirectLoaderImpl.class);
		playerManager = mock(AudioPlayerManager.class);
		player = mock(AudioPlayer.class);
		playingTrack = new AtomicReference<>();
		paused = new AtomicBoolean();
		volume = new AtomicInteger(100);

		when(directLoaderMock.playerManager()).thenReturn(playerManager);
		when(playerManager.createPlayer()).thenReturn(player);
		when(player.getPlayingTrack()).thenAnswer(inv -> playingTrack.get());
		doAnswer(inv -> {
			playingTrack.set(inv.getArgument(0));
			return null;
		}).when(player).playTrack(any(AudioTrack.class));
		doAnswer(inv -> {
			playingTrack.set(null);
			return null;
		}).when(player).stopTrack();
		doAnswer(inv -> {
			playingTrack.set(null);
			return null;
		}).when(player).destroy();
		when(player.isPaused()).thenAnswer(inv -> paused.get());
		doAnswer(inv -> {
			paused.set(inv.getArgument(0));
			return null;
		}).when(player).setPaused(any(Boolean.class));
		when(player.getVolume()).thenAnswer(inv -> volume.get());
		doAnswer(inv -> {
			volume.set(inv.getArgument(0));
			return null;
		}).when(player).setVolume(any(Integer.class));

		directLoaderProvider = mock(ObjectProvider.class);
		when(directLoaderProvider.getIfAvailable()).thenReturn(directLoaderMock);

		service = new MusicService(bot, router, settings, guildConfig, uiEvents, directLoaderProvider);

		jda = mock(JDA.class);
		guild = mock(Guild.class);
		audioManager = mock(AudioManager.class);
		member = mock(Member.class);
		voiceState = mock(GuildVoiceState.class);
		userChannel = mock(AudioChannelUnion.class);

		when(bot.jda()).thenReturn(Optional.of(jda));
		when(jda.getGuildById(GUILD_ID)).thenReturn(guild);
		when(guild.getIdLong()).thenReturn(GUILD_ID);
		when(guild.getAudioManager()).thenReturn(audioManager);
		when(guild.getMemberById(USER_ID)).thenReturn(member);
		when(member.getVoiceState()).thenReturn(voiceState);
		when(voiceState.getChannel()).thenReturn(userChannel);
		when(userChannel.getIdLong()).thenReturn(CHANNEL_ID);
		when(userChannel.getName()).thenReturn("General");
	}

	@AfterEach
	void tearDown() {
		service.shutdown();
	}

	// ------------------------------------------------------------------ play & voice

	@Test
	void playFailsWhenBotIsOfflineOrUserNotInVoice() {
		when(bot.jda()).thenReturn(Optional.empty());
		service.play(GUILD_ID, USER_ID, "daft punk");
		assertThat(events).containsExactly(new MusicEvents.PlaybackFailed(GUILD_ID, "music.error.botOffline", ""));

		events.clear();
		when(bot.jda()).thenReturn(Optional.of(jda));
		when(voiceState.getChannel()).thenReturn(null);
		service.play(GUILD_ID, USER_ID, "daft punk");
		assertThat(events).containsExactly(
			new MusicEvents.PlaybackFailed(GUILD_ID, "music.error.joinVoiceFirst", ""));
	}

	@Test
	void playJoinsUserChannelAndEnqueuesResolvedTrack() {
		AudioTrack track = mockTrack("Song", 60_000L, false);
		doAnswer(inv -> {
			AudioLoadResultHandler handler = inv.getArgument(1);
			handler.trackLoaded(track);
			return null;
		}).when(router).load(eq("daft punk"), any());

		service.play(GUILD_ID, USER_ID, "daft punk");

		verify(audioManager).setSendingHandler(any(LavaplayerSendHandler.class));
		verify(audioManager).openAudioConnection(userChannel);
		assertThat(service.nowPlaying(GUILD_ID)).contains(track);
		assertThat(events).anyMatch(e -> e instanceof MusicEvents.VoiceConnectionChanged v && v.connected());
	}

	@Test
	void joinSkipsReopeningWhenAlreadyConnectedToSameChannel() {
		when(audioManager.isConnected()).thenReturn(true);
		when(audioManager.getConnectedChannel()).thenReturn(userChannel);

		assertThat(service.join(guild, userChannel)).isTrue();

		verify(audioManager, never()).openAudioConnection(any());
		assertThat(events).noneMatch(MusicEvents.VoiceConnectionChanged.class::isInstance);
	}

	@Test
	void joinByIdHandlesMissingGuildAndMissingChannelAndSuccess() {
		when(bot.jda()).thenReturn(Optional.empty());
		assertThat(service.join(GUILD_ID, CHANNEL_ID)).isFalse();

		events.clear();
		when(bot.jda()).thenReturn(Optional.of(jda));
		when(guild.getVoiceChannelById(CHANNEL_ID)).thenReturn(null);
		assertThat(service.join(GUILD_ID, CHANNEL_ID)).isFalse();
		assertThat(events).containsExactly(
			new MusicEvents.PlaybackFailed(GUILD_ID, "music.error.channelNotFound", ""));

		events.clear();
		VoiceChannel channel = mock(VoiceChannel.class);
		when(channel.getIdLong()).thenReturn(CHANNEL_ID);
		when(channel.getName()).thenReturn("Music");
		when(guild.getVoiceChannelById(CHANNEL_ID)).thenReturn(channel);

		assertThat(service.join(GUILD_ID, CHANNEL_ID)).isTrue();
		verify(audioManager).openAudioConnection(channel);
	}

	@Test
	void playAsOperatorRequiresExistingVoiceConnection() {
		when(audioManager.isConnected()).thenReturn(false);

		service.playAsOperator(GUILD_ID, "song");

		assertThat(events).containsExactly(
			new MusicEvents.PlaybackFailed(GUILD_ID, "music.error.connectFirst", ""));
		verify(router, never()).load(any(), any());

		events.clear();
		when(audioManager.isConnected()).thenReturn(true);
		AudioTrack track = mockTrack("OpSong", 120_000L, false);
		doAnswer(inv -> {
			((AudioLoadResultHandler) inv.getArgument(1)).trackLoaded(track);
			return null;
		}).when(router).load(eq("song"), any());

		service.playAsOperator(GUILD_ID, "song");
		assertThat(service.nowPlaying(GUILD_ID)).contains(track);
	}

	// ------------------------------------------------------------------ resolution & validation

	@Test
	void rejectsTracksExceedingMaxDurationExceptStreamsAndZeroLimit() {
		when(audioManager.isConnected()).thenReturn(true);
		when(settings.getInt(AppSettingKey.MUSIC_MAX_TRACK_MINUTES)).thenReturn(5);

		AudioTrack tooLong = mockTrack("Long", 6 * 60_000L, false);
		AudioTrack liveStream = mockTrack("Live", 120 * 60_000L, true);

		doAnswer(inv -> {
			((AudioLoadResultHandler) inv.getArgument(1)).trackLoaded(tooLong);
			return null;
		}).when(router).load(eq("long"), any());

		service.playAsOperator(GUILD_ID, "long");
		assertThat(service.nowPlaying(GUILD_ID)).isEmpty();
		assertThat(events).contains(new MusicEvents.PlaybackFailed(GUILD_ID, "music.error.tooLong", "5"));

		doAnswer(inv -> {
			((AudioLoadResultHandler) inv.getArgument(1)).trackLoaded(liveStream);
			return null;
		}).when(router).load(eq("live"), any());
		service.playAsOperator(GUILD_ID, "live");
		assertThat(service.nowPlaying(GUILD_ID)).contains(liveStream);

		// Max minutes <= 0 disables duration limit.
		when(settings.getInt(AppSettingKey.MUSIC_MAX_TRACK_MINUTES)).thenReturn(0);
		doAnswer(inv -> {
			((AudioLoadResultHandler) inv.getArgument(1)).trackLoaded(tooLong);
			return null;
		}).when(router).load(eq("long-unlimited"), any());
		service.playAsOperator(GUILD_ID, "long-unlimited");
		assertThat(service.queue(GUILD_ID)).containsExactly(tooLong);
	}

	@Test
	void playlistLoadedHandlesSearchResultAndMultiTrackPlaylistWithCap() {
		when(audioManager.isConnected()).thenReturn(true);
		when(settings.getInt(AppSettingKey.MUSIC_MAX_TRACK_MINUTES)).thenReturn(5);
		when(settings.getInt(AppSettingKey.MUSIC_MAX_QUEUE_SIZE)).thenReturn(2);

		AudioTrack first = mockTrack("First", 60_000L, false);
		AudioTrack selected = mockTrack("Selected", 60_000L, false);
		AudioPlaylist search = new BasicAudioPlaylist("Search", List.of(first, selected), selected, true);
		doAnswer(inv -> {
			((AudioLoadResultHandler) inv.getArgument(1)).playlistLoaded(search);
			return null;
		}).when(router).load(eq("search"), any());

		service.playAsOperator(GUILD_ID, "search");
		assertThat(service.nowPlaying(GUILD_ID)).contains(selected);
		assertThat(service.queue(GUILD_ID)).isEmpty();

		AudioTrack p1 = mockTrack("P1", 60_000L, false);
		AudioTrack pLong = mockTrack("TooLong", 10 * 60_000L, false);
		AudioTrack p2 = mockTrack("P2", 60_000L, false);
		AudioTrack pOverflow = mockTrack("Overflow", 60_000L, false);
		AudioPlaylist playlist = new BasicAudioPlaylist("Mix", List.of(p1, pLong, p2, pOverflow), null, false);
		doAnswer(inv -> {
			((AudioLoadResultHandler) inv.getArgument(1)).playlistLoaded(playlist);
			return null;
		}).when(router).load(eq("playlist"), any());

		service.playAsOperator(GUILD_ID, "playlist");
		assertThat(service.queue(GUILD_ID)).containsExactly(p1, p2);
		assertThat(events).contains(new MusicEvents.TrackQueued(GUILD_ID, "Mix (2)", 0, 2));
	}

	@Test
	void reportsQueueFullNoMatchesLoadFailedResolutionAndUnexpectedExceptions() {
		when(audioManager.isConnected()).thenReturn(true);
		when(settings.getInt(AppSettingKey.MUSIC_MAX_QUEUE_SIZE)).thenReturn(1);

		AudioTrack playing = mockTrack("Playing", 60_000L, false);
		AudioTrack queued = mockTrack("Queued", 60_000L, false);
		AudioTrack extra = mockTrack("Extra", 60_000L, false);

		doAnswer(inv -> {
			AudioLoadResultHandler h = inv.getArgument(1);
			h.trackLoaded(playing);
			h.trackLoaded(queued);
			h.trackLoaded(extra);
			h.noMatches();
			h.loadFailed(new FriendlyException(null, FriendlyException.Severity.COMMON, null));
			return null;
		}).when(router).load(eq("batch"), any());

		service.playAsOperator(GUILD_ID, "batch");
		assertThat(events).contains(
			new MusicEvents.PlaybackFailed(GUILD_ID, "music.error.queueFull", "1"),
			new MusicEvents.PlaybackFailed(GUILD_ID, "music.error.notFound", ""),
			new MusicEvents.PlaybackFailed(GUILD_ID, "music.error.loadFailed", ""));

		doAnswer(inv -> {
			throw new ResolutionException("music.error.directUnavailable");
		}).when(router).load(eq("res-err"), any());
		service.playAsOperator(GUILD_ID, "res-err");
		assertThat(events).contains(new MusicEvents.PlaybackFailed(GUILD_ID, "music.error.directUnavailable", ""));

		doAnswer(inv -> {
			throw new IllegalStateException("boom");
		}).when(router).load(eq("boom"), any());
		service.playAsOperator(GUILD_ID, "boom");
		assertThat(events).contains(new MusicEvents.PlaybackFailed(GUILD_ID, "music.error.loadFailed", ""));
	}

	/** Empty search playlists returned asynchronously must report not found rather than throwing IOOBE. */
	@Test
	void emptySearchPlaylistDoesNotCrashLoaderThread() throws Exception {
		when(audioManager.isConnected()).thenReturn(true);
		ExecutorService async = Executors.newSingleThreadExecutor();
		try {
			CountDownLatch done = new CountDownLatch(1);
			AtomicReference<Throwable> uncaught = new AtomicReference<>();
			doAnswer(inv -> {
				AudioLoadResultHandler handler = inv.getArgument(1);
				async.submit(() -> {
					try {
						handler.playlistLoaded(new BasicAudioPlaylist("empty", List.of(), null, true));
					} catch (Throwable t) {
						uncaught.set(t);
					} finally {
						done.countDown();
					}
				});
				return null;
			}).when(router).load(eq("empty-search"), any());

			service.playAsOperator(GUILD_ID, "empty-search");
			assertThat(done.await(5, TimeUnit.SECONDS)).isTrue();
			assertThat(uncaught.get()).isNull();
			assertThat(events).anyMatch(e -> e instanceof MusicEvents.PlaybackFailed);
		} finally {
			async.shutdownNow();
		}
	}

	// ------------------------------------------------------------------ controls, reads, canControl

	@Test
	void transportControlsAndReadDefaultsBehaveCorrectly() {
		assertThat(service.nowPlaying(GUILD_ID)).isEmpty();
		assertThat(service.queue(GUILD_ID)).isEmpty();
		assertThat(service.isPaused(GUILD_ID)).isFalse();
		assertThat(service.volume(GUILD_ID)).isEqualTo(80);
		assertThat(service.repeat(GUILD_ID)).isEqualTo(RepeatMode.OFF);
		assertThat(service.shuffle(GUILD_ID)).isFalse();
		assertThat(service.skip(GUILD_ID)).isFalse();
		assertThat(service.pause(GUILD_ID)).isFalse();
		assertThat(service.resume(GUILD_ID)).isFalse();
		assertThat(service.stop(GUILD_ID)).isFalse();
		assertThat(service.clearQueue(GUILD_ID)).isFalse();
		assertThat(service.removeFromQueue(GUILD_ID, 1)).isFalse();

		when(settings.getInt(AppSettingKey.MUSIC_DEFAULT_VOLUME)).thenReturn(999);
		assertThat(service.volume(9999L)).isEqualTo(200);
		when(settings.getInt(AppSettingKey.MUSIC_DEFAULT_VOLUME)).thenReturn(-20);
		assertThat(service.volume(9999L)).isEqualTo(0);

		when(audioManager.isConnected()).thenReturn(true);
		AudioTrack first = mockTrack("First", 60_000L, false);
		AudioTrack second = mockTrack("Second", 60_000L, false);
		doAnswer(inv -> {
			AudioLoadResultHandler h = inv.getArgument(1);
			h.trackLoaded(first);
			h.trackLoaded(second);
			return null;
		}).when(router).load(eq("two"), any());

		service.playAsOperator(GUILD_ID, "two");

		assertThat(service.pause(GUILD_ID)).isTrue();
		assertThat(service.isPaused(GUILD_ID)).isTrue();
		assertThat(service.resume(GUILD_ID)).isTrue();
		assertThat(service.isPaused(GUILD_ID)).isFalse();

		assertThat(service.cycleRepeat(GUILD_ID)).isEqualTo(RepeatMode.TRACK);
		assertThat(service.cycleRepeat(GUILD_ID)).isEqualTo(RepeatMode.QUEUE);
		assertThat(service.cycleRepeat(GUILD_ID)).isEqualTo(RepeatMode.OFF);
		assertThat(service.toggleShuffle(GUILD_ID)).isTrue();
		assertThat(service.shuffle(GUILD_ID)).isTrue();

		service.setVolume(GUILD_ID, 35);
		assertThat(service.volume(GUILD_ID)).isEqualTo(35);

		assertThat(service.removeFromQueue(GUILD_ID, 1)).isTrue();
		assertThat(service.queue(GUILD_ID)).isEmpty();
		assertThat(service.skip(GUILD_ID)).isTrue();
		assertThat(service.nowPlaying(GUILD_ID)).isEmpty();

		assertThat(service.clearQueue(GUILD_ID)).isTrue();
		assertThat(service.stop(GUILD_ID)).isTrue();

		service.leave(GUILD_ID);
		verify(audioManager).closeAudioConnection();
		verify(player).destroy();
		assertThat(events).contains(
			new MusicEvents.VoiceConnectionChanged(GUILD_ID, false),
			new MusicEvents.PlaybackStopped(GUILD_ID));
	}

	@Test
	void canControlChecksPermissionsDjRoleAndSameVoiceChannel() {
		when(bot.jda()).thenReturn(Optional.empty());
		assertThat(service.canControl(GUILD_ID, USER_ID)).isFalse();

		when(bot.jda()).thenReturn(Optional.of(jda));
		when(member.hasPermission(Permission.MANAGE_SERVER)).thenReturn(true);
		assertThat(service.canControl(GUILD_ID, USER_ID)).isTrue();

		when(member.hasPermission(Permission.MANAGE_SERVER)).thenReturn(false);
		when(member.hasPermission(Permission.ADMINISTRATOR)).thenReturn(true);
		assertThat(service.canControl(GUILD_ID, USER_ID)).isTrue();

		when(member.hasPermission(Permission.ADMINISTRATOR)).thenReturn(false);
		Role djRole = mock(Role.class);
		when(djRole.getIdLong()).thenReturn(555L);
		when(member.getRoles()).thenReturn(List.of(djRole));
		when(guildConfig.djRoleId(GUILD_ID)).thenReturn(555L);
		assertThat(service.canControl(GUILD_ID, USER_ID)).isTrue();

		when(guildConfig.djRoleId(GUILD_ID)).thenReturn(777L);
		when(audioManager.getConnectedChannel()).thenReturn(userChannel);
		assertThat(service.canControl(GUILD_ID, USER_ID)).isTrue();

		AudioChannelUnion otherChannel = mock(AudioChannelUnion.class);
		when(otherChannel.getIdLong()).thenReturn(9999L);
		when(audioManager.getConnectedChannel()).thenReturn(otherChannel);
		assertThat(service.canControl(GUILD_ID, USER_ID)).isFalse();

		when(audioManager.getConnectedChannel()).thenReturn(null);
		assertThat(service.canControl(GUILD_ID, USER_ID)).isFalse();

		when(guild.getMemberById(USER_ID)).thenReturn(null);
		assertThat(service.canControl(GUILD_ID, USER_ID)).isFalse();
	}

	@Test
	void enqueueLocalFileHandlesMissingLoaderInvalidFileAndPlaylistFallback(@TempDir Path tempDir) {
		when(directLoaderProvider.getIfAvailable()).thenReturn(null);
		service.enqueueLocalFile(GUILD_ID, tempDir.resolve("a.wav"), track -> {
		});
		assertThat(events).contains(new MusicEvents.PlaybackFailed(GUILD_ID, "music.error.notInstalled", ""));

		events.clear();
		when(directLoaderProvider.getIfAvailable()).thenReturn(directLoaderMock);
		doAnswer(inv -> {
			AudioLoadResultHandler handler = inv.getArgument(1);
			handler.playlistLoaded(new BasicAudioPlaylist("unexpected", List.of(), null, false));
			handler.loadFailed(new FriendlyException("corrupt", FriendlyException.Severity.COMMON, null));
			return null;
		}).when(directLoaderMock).loadFile(any(), any());

		service.enqueueLocalFile(GUILD_ID, tempDir.resolve("bad.wav"), track -> {
		});
		assertThat(events).contains(
			new MusicEvents.PlaybackFailed(GUILD_ID, "tts.error.failed", ""),
			new MusicEvents.PlaybackFailed(GUILD_ID, "tts.error.failed", "corrupt"));
	}

	// ------------------------------------------------------------------ real DirectLoaderImpl & bug tests

	/**
	 * BUG-MUSIC-06a: When DiscordBotService is already disconnected (jda() empty),
	 * leave() and shutdown() must still clean up and shut down active GuildMusicManagers.
	 */
	@Test
	void leaveAndShutdownStillCleanUpManagersWhenBotIsAlreadyOffline() {
		when(audioManager.isConnected()).thenReturn(true);
		AudioTrack playing = mockTrack("Playing", 60_000L, false);
		AudioTrack queued = mockTrack("Queued", 60_000L, false);
		doAnswer(inv -> {
			AudioLoadResultHandler h = inv.getArgument(1);
			h.trackLoaded(playing);
			h.trackLoaded(queued);
			return null;
		}).when(router).load(eq("tracks"), any());

		service.playAsOperator(GUILD_ID, "tracks");
		assertThat(service.nowPlaying(GUILD_ID)).contains(playing);
		assertThat(service.queue(GUILD_ID)).containsExactly(queued);

		// Simulate DiscordBotService.stop() running before leave()/shutdown().
		events.clear();
		when(bot.jda()).thenReturn(Optional.empty());
		service.leave(GUILD_ID);

		assertThat(service.nowPlaying(GUILD_ID)).isEmpty();
		assertThat(service.queue(GUILD_ID)).isEmpty();
		verify(player).stopTrack();
		verify(player).destroy();
	}

	/**
	 * BUG-MUSIC-06a (shutdown): Calling shutdown() after DiscordBotService.stop() must still
	 * destroy every active GuildMusicManager without failing on botOffline.
	 */
	@Test
	void shutdownStillDestroysManagersWhenBotIsAlreadyOffline() {
		when(audioManager.isConnected()).thenReturn(true);
		AudioTrack playing = mockTrack("Playing", 60_000L, false);
		doAnswer(inv -> {
			((AudioLoadResultHandler) inv.getArgument(1)).trackLoaded(playing);
			return null;
		}).when(router).load(eq("track"), any());
		service.playAsOperator(GUILD_ID, "track");

		events.clear();
		when(bot.jda()).thenReturn(Optional.empty());
		service.shutdown();

		verify(player).stopTrack();
		verify(player).destroy();
		assertThat(events).contains(new MusicEvents.QueueChanged(GUILD_ID, 0));
		assertThat(events).noneMatch(e -> e instanceof MusicEvents.PlaybackFailed f
			&& "music.error.botOffline".equals(f.messageKey()));
	}

	@Test
	void concurrentVolumeDuckingAndRestoreAcrossThreadsKeepsStateConsistent() throws Exception {
		service.setVolume(GUILD_ID, 80);
		int threads = 4;
		ExecutorService pool = Executors.newFixedThreadPool(threads);
		java.util.concurrent.CyclicBarrier barrier = new java.util.concurrent.CyclicBarrier(threads);
		try {
			List<java.util.concurrent.Future<?>> futures = new java.util.ArrayList<>();
			for (int t = 0; t < threads; t++) {
				futures.add(pool.submit(() -> {
					barrier.await(5, TimeUnit.SECONDS);
					for (int i = 0; i < 100; i++) {
						int prev = service.volume(GUILD_ID);
						assertThat(prev).isBetween(0, 200);
						service.setVolume(GUILD_ID, Math.max(1, prev * 25 / 100));
						service.setVolume(GUILD_ID, 80);
					}
					return null;
				}));
			}
			for (var future : futures) {
				future.get(10, TimeUnit.SECONDS);
			}
		} finally {
			pool.shutdownNow();
		}
		assertThat(service.volume(GUILD_ID)).isBetween(0, 200);
	}

	/**
	 * BUG-MUSIC-06b: Missing DirectLoader during playAsOperator/resolveAndEnqueue must
	 * publish PlaybackFailed("music.error.notInstalled") rather than throwing uncaught ResolutionException.
	 */
	@Test
	void playAsOperatorPublishesNotInstalledInsteadOfThrowingWhenDirectLoaderMissing() {
		when(audioManager.isConnected()).thenReturn(true);
		when(directLoaderProvider.getIfAvailable()).thenReturn(null);

		service.playAsOperator(GUILD_ID, "daft punk");

		assertThat(events).contains(new MusicEvents.PlaybackFailed(GUILD_ID, "music.error.notInstalled", ""));
	}

	/**
	 * BUG-MUSIC-07: enqueueLocalFile documents that speech is never blocked by the queue cap,
	 * and must never invoke onQueued for a track that failed to enqueue.
	 */
	@Test
	void enqueueLocalFileWhenQueueIsFullBypassesCapOrDoesNotInvokeOnQueued(@TempDir Path tempDir) throws Exception {
		Path music1 = writeTestWav(tempDir.resolve("m1.wav"), 44100);
		Path music2 = writeTestWav(tempDir.resolve("m2.wav"), 44100);
		Path speech = writeTestWav(tempDir.resolve("speech.wav"), 4410);

		CountDownLatch speechLoadHandled = new CountDownLatch(1);
		DirectLoaderImpl realLoader = new DirectLoaderImpl() {
			@Override
			public void load(String identifier, AudioLoadResultHandler handler) {
				if (!identifier.equals(speech.toAbsolutePath().toString())) {
					super.load(identifier, handler);
					return;
				}
				super.load(identifier, new AudioLoadResultHandler() {
					@Override
					public void trackLoaded(AudioTrack track) {
						try {
							handler.trackLoaded(track);
						} finally {
							speechLoadHandled.countDown();
						}
					}

					@Override
					public void playlistLoaded(AudioPlaylist playlist) {
						try {
							handler.playlistLoaded(playlist);
						} finally {
							speechLoadHandled.countDown();
						}
					}

					@Override
					public void noMatches() {
						try {
							handler.noMatches();
						} finally {
							speechLoadHandled.countDown();
						}
					}

					@Override
					public void loadFailed(FriendlyException exception) {
						try {
							handler.loadFailed(exception);
						} finally {
							speechLoadHandled.countDown();
						}
					}
				});
			}
		};
		try {
			@SuppressWarnings("unchecked")
			ObjectProvider<DirectLoaderImpl> realProvider = mock(ObjectProvider.class);
			when(realProvider.getIfAvailable()).thenReturn(realLoader);
			when(settings.getInt(AppSettingKey.MUSIC_MAX_QUEUE_SIZE)).thenReturn(1);

			MusicService realMusic = new MusicService(bot, router, settings, guildConfig, uiEvents, realProvider);
			try {
				CompletableFuture<AudioTrack> f1 = new CompletableFuture<>();
				CompletableFuture<AudioTrack> f2 = new CompletableFuture<>();
				realMusic.enqueueLocalFile(GUILD_ID, music1, f1::complete);
				assertThat(f1.get(5, TimeUnit.SECONDS)).isNotNull();
				realMusic.enqueueLocalFile(GUILD_ID, music2, f2::complete);
				assertThat(f2.get(5, TimeUnit.SECONDS)).isNotNull();
				assertThat(realMusic.queue(GUILD_ID)).hasSize(1);

				CompletableFuture<AudioTrack> speechFuture = new CompletableFuture<>();
				realMusic.enqueueLocalFile(GUILD_ID, speech, speechFuture::complete);
				assertThat(speechLoadHandled.await(5, TimeUnit.SECONDS)).isTrue();

				boolean speechQueued = realMusic.queue(GUILD_ID).stream()
					.anyMatch(t -> t.getInfo().uri != null && t.getInfo().uri.contains("speech.wav"));
				boolean onQueuedFired = speechFuture.isDone();

				assertThat(speechQueued || !onQueuedFired)
					.as("Speech must either bypass the music queue cap as documented, or not fire onQueued if rejected")
					.isTrue();
			} finally {
				realMusic.shutdown();
			}
		} finally {
			realLoader.shutdown();
		}
	}

	/**
	 * BUG-MUSIC-02 (service-level): Pausing playback, stopping, queuing a new track and
	 * resuming must actually play the new track rather than stalling silently.
	 */
	@Test
	void playAfterPauseAndStopStillPlaysNewTrack(@TempDir Path tempDir) throws Exception {
		DirectLoaderImpl realLoader = new DirectLoaderImpl();
		try {
			@SuppressWarnings("unchecked")
			ObjectProvider<DirectLoaderImpl> realProvider = mock(ObjectProvider.class);
			when(realProvider.getIfAvailable()).thenReturn(realLoader);
			MusicService realMusic = new MusicService(bot, router, settings, guildConfig, uiEvents, realProvider);
			try {
				Path first = writeTestWav(tempDir.resolve("first.wav"), 44100);
				Path second = writeTestWav(tempDir.resolve("second.wav"), 44100);

				CompletableFuture<AudioTrack> f1 = new CompletableFuture<>();
				realMusic.enqueueLocalFile(GUILD_ID, first, f1::complete);
				assertThat(f1.get(5, TimeUnit.SECONDS)).isNotNull();

				assertThat(realMusic.pause(GUILD_ID)).isTrue();
				assertThat(realMusic.stop(GUILD_ID)).isTrue();
				assertThat(realMusic.nowPlaying(GUILD_ID)).isEmpty();

				CompletableFuture<AudioTrack> f2 = new CompletableFuture<>();
				realMusic.enqueueLocalFile(GUILD_ID, second, f2::complete);
				assertThat(f2.get(5, TimeUnit.SECONDS)).isNotNull();

				if (realMusic.isPaused(GUILD_ID)) {
					realMusic.resume(GUILD_ID);
				}

				assertThat(realMusic.nowPlaying(GUILD_ID))
					.as("A new track enqueued after pause + stop must become nowPlaying")
					.isPresent();
			} finally {
				realMusic.shutdown();
			}
		} finally {
			realLoader.shutdown();
		}
	}

	private static Path writeTestWav(Path path, int sampleCount) throws Exception {
		short[] samples = new short[sampleCount];
		for (int i = 0; i < samples.length; i++) {
			samples[i] = (short) (Math.sin(i / 8.0) * 500);
		}
		WavWriter.writeMono16(path, samples, 22050);
		return path;
	}

	private static AudioTrack mockTrack(String title, long durationMs, boolean stream) {
		AudioTrack track = mock(AudioTrack.class);
		when(track.getInfo()).thenReturn(new AudioTrackInfo(title, "artist", durationMs, "id-" + title,
			stream, "https://youtu.be/" + title, null, null));
		when(track.getDuration()).thenReturn(durationMs);
		return track;
	}
}
