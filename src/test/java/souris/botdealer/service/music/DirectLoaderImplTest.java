/*
 * BotDealer - Copyright (C) 2026 Sebastián García - GPL-3.0 (see LICENSE).
 */
package souris.botdealer.service.music;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;

import com.sedmelluq.discord.lavaplayer.player.AudioLoadResultHandler;
import com.sedmelluq.discord.lavaplayer.tools.FriendlyException;
import com.sedmelluq.discord.lavaplayer.track.AudioPlaylist;
import com.sedmelluq.discord.lavaplayer.track.AudioTrack;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import souris.botdealer.util.WavWriter;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Offline integration tests for {@link DirectLoaderImpl} using locally generated WAV
 * files via {@code LocalAudioSourceManager}.
 */
class DirectLoaderImplTest {

	private DirectLoaderImpl directLoader;

	@BeforeEach
	void setUp() {
		directLoader = new DirectLoaderImpl();
	}

	@AfterEach
	void tearDown() {
		if (directLoader != null) {
			directLoader.shutdown();
		}
	}

	@Test
	void registersHttpLocalAndYoutubeSourcesOffline() {
		assertThat(directLoader.isAvailable()).isTrue();
		assertThat(directLoader.sourceNames()).containsExactly("http", "local", "youtube");
		assertThat(directLoader.describe()).isPresent();
		assertThat(directLoader.describe().orElseThrow()).contains("http", "local", "youtube");
		assertThat(directLoader.playerManager()).isNotNull();
	}

	@Test
	void loadsValidLocalWavFileAndPlaysInsideGuildMusicManager(@TempDir Path tempDir) throws Exception {
		Path wav = tempDir.resolve("sample.wav");
		short[] samples = new short[4410];
		for (int i = 0; i < samples.length; i++) {
			samples[i] = (short) (Math.sin(i / 10.0) * 1000);
		}
		WavWriter.writeMono16(wav, samples, 22050);

		CompletableFuture<AudioTrack> loaded = new CompletableFuture<>();
		directLoader.loadFile(wav, new AudioLoadResultHandler() {
			@Override
			public void trackLoaded(AudioTrack track) {
				loaded.complete(track);
			}

			@Override
			public void playlistLoaded(AudioPlaylist playlist) {
				loaded.completeExceptionally(new AssertionError("unexpected playlist"));
			}

			@Override
			public void noMatches() {
				loaded.completeExceptionally(new AssertionError("unexpected noMatches"));
			}

			@Override
			public void loadFailed(FriendlyException exception) {
				loaded.completeExceptionally(exception);
			}
		});

		AudioTrack track = loaded.get(5, TimeUnit.SECONDS);
		assertThat(track.getDuration()).isBetween(180L, 220L);

		GuildMusicManager manager = new GuildMusicManager(55L, directLoader.playerManager(), 5, event -> {
		});
		try {
			assertThat(manager.scheduler().enqueue(track)).isTrue();
			assertThat(manager.isPlaying()).isTrue();
			assertThat(manager.nowPlaying()).contains(track);
		} finally {
			manager.shutdown();
		}
	}

	@Test
	void reportsNoMatchesForMissingLocalFile(@TempDir Path tempDir) throws Exception {
		Path missing = tempDir.resolve("does-not-exist.wav");
		CompletableFuture<String> outcome = new CompletableFuture<>();

		directLoader.loadFile(missing, outcomeHandler(outcome));

		assertThat(outcome.get(5, TimeUnit.SECONDS)).isEqualTo("noMatches");
	}

	@Test
	void reportsLoadFailedForCorruptedAudioFile(@TempDir Path tempDir) throws Exception {
		Path corrupted = tempDir.resolve("corrupted.wav");
		Files.writeString(corrupted, "RIFF_NOT_A_REAL_WAV_FILE_DATA");
		CompletableFuture<String> outcome = new CompletableFuture<>();

		directLoader.loadFile(corrupted, outcomeHandler(outcome));

		String result = outcome.get(5, TimeUnit.SECONDS);
		assertThat(result).isIn("loadFailed", "noMatches");
	}

	private static AudioLoadResultHandler outcomeHandler(CompletableFuture<String> outcome) {
		return new AudioLoadResultHandler() {
			@Override
			public void trackLoaded(AudioTrack track) {
				outcome.complete("trackLoaded");
			}

			@Override
			public void playlistLoaded(AudioPlaylist playlist) {
				outcome.complete("playlistLoaded");
			}

			@Override
			public void noMatches() {
				outcome.complete("noMatches");
			}

			@Override
			public void loadFailed(FriendlyException exception) {
				outcome.complete("loadFailed");
			}
		};
	}
}
