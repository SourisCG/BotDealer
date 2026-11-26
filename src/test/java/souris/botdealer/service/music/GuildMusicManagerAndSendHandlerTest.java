/*
 * BotDealer - Copyright (C) 2026 Sebastián García - GPL-3.0 (see LICENSE).
 */
package souris.botdealer.service.music;

import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;

import com.sedmelluq.discord.lavaplayer.player.AudioPlayer;
import com.sedmelluq.discord.lavaplayer.player.AudioPlayerManager;
import com.sedmelluq.discord.lavaplayer.track.AudioTrack;
import com.sedmelluq.discord.lavaplayer.track.AudioTrackInfo;
import com.sedmelluq.discord.lavaplayer.track.playback.MutableAudioFrame;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * Tests {@link GuildMusicManager}, {@link LavaplayerSendHandler}, {@link RepeatMode}
 * and {@link MusicEvents}.
 */
class GuildMusicManagerAndSendHandlerTest {

	@Test
	void guildMusicManagerWiresPlayerSchedulerAndSendHandler() {
		AudioPlayerManager playerManager = mock(AudioPlayerManager.class);
		AudioPlayer player = mock(AudioPlayer.class);
		when(playerManager.createPlayer()).thenReturn(player);
		List<Object> events = new ArrayList<>();

		GuildMusicManager manager = new GuildMusicManager(123L, playerManager, 5, events::add);

		assertThat(manager.guildId()).isEqualTo(123L);
		assertThat(manager.player()).isSameAs(player);
		assertThat(manager.sendHandler()).isInstanceOf(LavaplayerSendHandler.class);
		verify(player).addListener(manager.scheduler());

		assertThat(manager.isPlaying()).isFalse();
		assertThat(manager.isPaused()).isFalse();
		assertThat(manager.nowPlaying()).isEmpty();
		assertThat(manager.queue()).isEmpty();

		AudioTrack track = mockTrack("playing");
		when(player.getPlayingTrack()).thenReturn(track);
		when(player.isPaused()).thenReturn(true);

		assertThat(manager.isPlaying()).isTrue();
		assertThat(manager.isPaused()).isTrue();
		assertThat(manager.nowPlaying()).contains(track);

		AudioTrack queued = mockTrack("queued");
		assertThat(manager.scheduler().enqueue(queued)).isTrue();
		assertThat(manager.queue()).containsExactly(queued);

		manager.shutdown();

		assertThat(manager.queue()).isEmpty();
		verify(player).stopTrack();
		verify(player).destroy();
		assertThat(events).anyMatch(MusicEvents.QueueChanged.class::isInstance);
	}

	@Test
	void sendHandlerIsAlwaysOpusAndDelegatesFramePullingToAudioPlayer() {
		AudioPlayer player = mock(AudioPlayer.class);
		LavaplayerSendHandler handler = new LavaplayerSendHandler(player);

		assertThat(handler.isOpus()).isTrue();

		when(player.provide(any(MutableAudioFrame.class))).thenReturn(false);
		assertThat(handler.canProvide()).isFalse();

		byte[] firstPayload = "opus-frame-1".getBytes(StandardCharsets.UTF_8);
		byte[] secondPayload = "frame-2".getBytes(StandardCharsets.UTF_8);

		when(player.provide(any(MutableAudioFrame.class))).thenAnswer(invocation -> {
			MutableAudioFrame frame = invocation.getArgument(0);
			frame.store(firstPayload, 0, firstPayload.length);
			return true;
		}).thenAnswer(invocation -> {
			MutableAudioFrame frame = invocation.getArgument(0);
			frame.store(secondPayload, 0, secondPayload.length);
			return true;
		});

		assertThat(handler.canProvide()).isTrue();
		ByteBuffer firstBuffer = handler.provide20MsAudio();
		byte[] actualFirst = new byte[firstBuffer.remaining()];
		firstBuffer.get(actualFirst);
		assertThat(actualFirst).isEqualTo(firstPayload);

		// Subsequent frames of different size must flip to exact new length without leftover tail bytes.
		assertThat(handler.canProvide()).isTrue();
		ByteBuffer secondBuffer = handler.provide20MsAudio();
		byte[] actualSecond = new byte[secondBuffer.remaining()];
		secondBuffer.get(actualSecond);
		assertThat(actualSecond).isEqualTo(secondPayload);

		ArgumentCaptor<MutableAudioFrame> captor = ArgumentCaptor.forClass(MutableAudioFrame.class);
		verify(player, org.mockito.Mockito.times(3)).provide(captor.capture());
		assertThat(captor.getAllValues()).hasSize(3);
	}

	@Test
	void repeatModeParsesStoredValuesAndProvidesLabelKeys() {
		assertThat(RepeatMode.OFF.labelKey()).isEqualTo("music.repeat.off");
		assertThat(RepeatMode.TRACK.labelKey()).isEqualTo("music.repeat.track");
		assertThat(RepeatMode.QUEUE.labelKey()).isEqualTo("music.repeat.queue");

		assertThat(RepeatMode.fromStored(null)).isEqualTo(RepeatMode.OFF);
		assertThat(RepeatMode.fromStored("")).isEqualTo(RepeatMode.OFF);
		assertThat(RepeatMode.fromStored("   ")).isEqualTo(RepeatMode.OFF);
		assertThat(RepeatMode.fromStored("  track ")).isEqualTo(RepeatMode.TRACK);
		assertThat(RepeatMode.fromStored("QuEuE")).isEqualTo(RepeatMode.QUEUE);
		assertThat(RepeatMode.fromStored("invalid")).isEqualTo(RepeatMode.OFF);
	}

	@Test
	void musicEventsTrackStartedCopiesAudioTrackInfo() {
		AudioTrack track = mock(AudioTrack.class);
		when(track.getInfo()).thenReturn(new AudioTrackInfo("Title", "Artist", 90_000L, "id123",
			false, "https://youtu.be/id123", "https://img/art.jpg", "ISRC1"));

		MusicEvents.TrackStarted event = MusicEvents.TrackStarted.of(77L, track);

		assertThat(event.guildId()).isEqualTo(77L);
		assertThat(event.title()).isEqualTo("Title");
		assertThat(event.author()).isEqualTo("Artist");
		assertThat(event.uri()).isEqualTo("https://youtu.be/id123");
		assertThat(event.durationMillis()).isEqualTo(90_000L);
		assertThat(event.artworkUrl()).isEqualTo("https://img/art.jpg");
	}

	private static AudioTrack mockTrack(String title) {
		AudioTrack track = mock(AudioTrack.class);
		when(track.getInfo()).thenReturn(new AudioTrackInfo(title, "author", 30_000L, "id-" + title,
			false, "https://youtu.be/" + title, null, null));
		return track;
	}
}
