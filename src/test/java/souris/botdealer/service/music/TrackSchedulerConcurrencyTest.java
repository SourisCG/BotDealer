/*
 * BotDealer - Copyright (C) 2026 Sebastián García - GPL-3.0 (see LICENSE).
 */
package souris.botdealer.service.music;

import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

import com.sedmelluq.discord.lavaplayer.filter.PcmFilterFactory;
import com.sedmelluq.discord.lavaplayer.player.AudioPlayer;
import com.sedmelluq.discord.lavaplayer.player.event.AudioEventListener;
import com.sedmelluq.discord.lavaplayer.source.AudioSourceManager;
import com.sedmelluq.discord.lavaplayer.tools.FriendlyException;
import com.sedmelluq.discord.lavaplayer.track.AudioTrack;
import com.sedmelluq.discord.lavaplayer.track.AudioTrackEndReason;
import com.sedmelluq.discord.lavaplayer.track.AudioTrackInfo;
import com.sedmelluq.discord.lavaplayer.track.AudioTrackState;
import com.sedmelluq.discord.lavaplayer.track.TrackMarker;
import com.sedmelluq.discord.lavaplayer.track.playback.AudioFrame;
import com.sedmelluq.discord.lavaplayer.track.playback.MutableAudioFrame;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Multi-threaded state-machine and concurrency stress tests for {@link TrackScheduler}.
 *
 * <p>Uses {@link CyclicBarrier} and {@link ExecutorService} with lock-free/atomic player
 * stubs so threads contend cleanly without Mockito synchronization noise or sleeps.</p>
 */
class TrackSchedulerConcurrencyTest {

	private static final long GUILD = 99L;

	@Test
	void concurrentEnqueueNeverExceedsMaxQueueSize() throws Exception {
		int maxQueueSize = 5;
		int threads = 8;
		int attemptsPerThread = 50;
		StubAudioPlayer player = new StubAudioPlayer();
		player.playTrack(new StubAudioTrack("initial"));
		List<Object> events = new CopyOnWriteArrayList<>();
		TrackScheduler scheduler = new TrackScheduler(GUILD, player, maxQueueSize, event -> {
			events.add(event);
		});

		AtomicInteger accepted = new AtomicInteger();
		CyclicBarrier barrier = new CyclicBarrier(threads);
		ExecutorService pool = Executors.newFixedThreadPool(threads);
		try {
			List<Future<?>> futures = new java.util.ArrayList<>();
			for (int t = 0; t < threads; t++) {
				int threadId = t;
				futures.add(pool.submit(() -> {
					barrier.await(5, TimeUnit.SECONDS);
					for (int i = 0; i < attemptsPerThread; i++) {
						if (scheduler.enqueue(new StubAudioTrack("t" + threadId + "-" + i))) {
							accepted.incrementAndGet();
						}
					}
					return null;
				}));
			}
			for (Future<?> future : futures) {
				future.get(10, TimeUnit.SECONDS);
			}
		} finally {
			pool.shutdownNow();
		}

		assertThat(accepted.get()).isEqualTo(maxQueueSize);
		assertThat(scheduler.size()).isEqualTo(maxQueueSize);
		assertThat(scheduler.snapshot()).hasSize(maxQueueSize);
	}

	@Test
	void concurrentQueueMutationsSkipRemoveLoopClearAndReadsNeverDeadlockOrCorrupt() throws Exception {
		int maxQueueSize = 10;
		int threads = 6;
		StubAudioPlayer player = new StubAudioPlayer();
		List<Object> events = new CopyOnWriteArrayList<>();
		AtomicReference<TrackScheduler> schedulerRef = new AtomicReference<>();
		TrackScheduler scheduler = new TrackScheduler(GUILD, player, maxQueueSize, event -> {
			events.add(event);
			// Simulate UI listener reading queue state synchronously in headless mode.
			TrackScheduler s = schedulerRef.get();
			if (s != null) {
				s.size();
				s.snapshot();
			}
		});
		schedulerRef.set(scheduler);

		CyclicBarrier barrier = new CyclicBarrier(threads);
		ExecutorService pool = Executors.newFixedThreadPool(threads);
		try {
			List<Future<?>> futures = new java.util.ArrayList<>();
			futures.add(pool.submit(() -> {
				barrier.await(5, TimeUnit.SECONDS);
				for (int i = 0; i < 150; i++) {
					scheduler.enqueue(new StubAudioTrack("q-" + i));
				}
				return null;
			}));
			futures.add(pool.submit(() -> {
				barrier.await(5, TimeUnit.SECONDS);
				for (int i = 0; i < 150; i++) {
					scheduler.next();
				}
				return null;
			}));
			futures.add(pool.submit(() -> {
				barrier.await(5, TimeUnit.SECONDS);
				for (int i = 0; i < 150; i++) {
					scheduler.removeAt((i % 5) + 1);
					scheduler.snapshot();
				}
				return null;
			}));
			futures.add(pool.submit(() -> {
				barrier.await(5, TimeUnit.SECONDS);
				RepeatMode[] modes = RepeatMode.values();
				for (int i = 0; i < 120; i++) {
					scheduler.setRepeat(modes[i % modes.length]);
					scheduler.setShuffle((i % 2) == 0);
				}
				return null;
			}));
			futures.add(pool.submit(() -> {
				barrier.await(5, TimeUnit.SECONDS);
				for (int i = 0; i < 120; i++) {
					scheduler.onTrackEnd(player, new StubAudioTrack("ended-" + i),
						i % 4 == 0 ? AudioTrackEndReason.LOAD_FAILED : AudioTrackEndReason.FINISHED);
					scheduler.onTrackException(player, new StubAudioTrack("err-" + i),
						new FriendlyException("fail", FriendlyException.Severity.COMMON, null));
					scheduler.onTrackStuck(player, new StubAudioTrack("stuck-" + i), 1000L);
				}
				return null;
			}));
			futures.add(pool.submit(() -> {
				barrier.await(5, TimeUnit.SECONDS);
				for (int i = 0; i < 80; i++) {
					scheduler.clear(i % 2 == 0);
				}
				return null;
			}));

			for (Future<?> future : futures) {
				future.get(15, TimeUnit.SECONDS);
			}
		} finally {
			pool.shutdownNow();
		}

		scheduler.clear(true);
		assertThat(scheduler.isEmpty()).isTrue();
		assertThat(scheduler.nowPlaying()).isEmpty();
		assertThat(events).isNotEmpty();
	}

	@Test
	void concurrentVolumeAndDuckingUpdatesKeepVolumeBounded() throws Exception {
		StubAudioPlayer player = new StubAudioPlayer();
		List<MusicEvents.PlaybackModeChanged> modeEvents = new CopyOnWriteArrayList<>();
		TrackScheduler scheduler = new TrackScheduler(GUILD, player, 10, event -> {
			if (event instanceof MusicEvents.PlaybackModeChanged mode) {
				modeEvents.add(mode);
			}
		});

		int threads = 4;
		CyclicBarrier barrier = new CyclicBarrier(threads);
		ExecutorService pool = Executors.newFixedThreadPool(threads);
		try {
			List<Future<?>> futures = new java.util.ArrayList<>();
			for (int t = 0; t < threads; t++) {
				int offset = t * 75 - 50;
				futures.add(pool.submit(() -> {
					barrier.await(5, TimeUnit.SECONDS);
					for (int i = 0; i < 200; i++) {
						int current = scheduler.volume();
						assertThat(current).isBetween(0, 200);
						// Simulate ducking and direct volume adjustments concurrently.
						int ducked = Math.max(1, current * 25 / 100);
						scheduler.setVolume(ducked);
						scheduler.setVolume(offset + i);
					}
					return null;
				}));
			}
			for (Future<?> future : futures) {
				future.get(10, TimeUnit.SECONDS);
			}
		} finally {
			pool.shutdownNow();
		}

		assertThat(scheduler.volume()).isBetween(0, 200);
		assertThat(modeEvents).allSatisfy(event -> assertThat(event.volume()).isBetween(0, 200));
	}

	@Test
	void snapshotReturnsImmutableDefensiveCopyUnaffectedByLaterMutations() {
		StubAudioPlayer player = new StubAudioPlayer();
		player.playTrack(new StubAudioTrack("now"));
		TrackScheduler scheduler = new TrackScheduler(GUILD, player, 5, event -> {
		});
		scheduler.enqueue(new StubAudioTrack("a"));
		scheduler.enqueue(new StubAudioTrack("b"));

		List<AudioTrack> snap = scheduler.snapshot();
		scheduler.enqueue(new StubAudioTrack("c"));
		scheduler.clear(false);

		assertThat(snap).hasSize(2);
		assertThat(snap.stream().map(t -> t.getInfo().title)).containsExactly("a", "b");
	}

	@Test
	void repeatQueueUnderFullQueueRemainsWithinCapOnceFinishedAdvancing() throws Exception {
		int cap = 3;
		StubAudioPlayer player = new StubAudioPlayer();
		TrackScheduler scheduler = new TrackScheduler(GUILD, player, cap, event -> {
		});
		StubAudioTrack first = new StubAudioTrack("playing");
		player.playTrack(first);
		scheduler.enqueue(new StubAudioTrack("a"));
		scheduler.enqueue(new StubAudioTrack("b"));
		scheduler.enqueue(new StubAudioTrack("c"));
		scheduler.setRepeat(RepeatMode.QUEUE);

		CountDownLatch done = new CountDownLatch(1);
		ExecutorService pool = Executors.newSingleThreadExecutor();
		try {
			pool.submit(() -> {
				for (int i = 0; i < 25; i++) {
					AudioTrack current = player.getPlayingTrack();
					scheduler.onTrackEnd(player, current != null ? current : first, AudioTrackEndReason.FINISHED);
				}
				done.countDown();
			});
			assertThat(done.await(5, TimeUnit.SECONDS)).isTrue();
		} finally {
			pool.shutdownNow();
		}

		assertThat(scheduler.size()).isLessThanOrEqualTo(cap);
		assertThat(scheduler.nowPlaying()).isPresent();
	}

	// ------------------------------------------------------------------ lightweight stubs

	private static final class StubAudioPlayer implements AudioPlayer {

		private final AtomicReference<AudioTrack> playing = new AtomicReference<>();
		private final AtomicInteger volume = new AtomicInteger(100);
		private final AtomicBoolean paused = new AtomicBoolean();

		@Override
		public AudioTrack getPlayingTrack() {
			return playing.get();
		}

		@Override
		public void playTrack(AudioTrack track) {
			playing.set(track);
		}

		@Override
		public boolean startTrack(AudioTrack track, boolean noInterrupt) {
			if (noInterrupt) {
				return playing.compareAndSet(null, track);
			}
			playing.set(track);
			return true;
		}

		@Override
		public void stopTrack() {
			playing.set(null);
		}

		@Override
		public int getVolume() {
			return volume.get();
		}

		@Override
		public void setVolume(int volume) {
			this.volume.set(volume);
		}

		@Override
		public void setFilterFactory(PcmFilterFactory factory) {
		}

		@Override
		public void setFrameBufferDuration(Integer duration) {
		}

		@Override
		public boolean isPaused() {
			return paused.get();
		}

		@Override
		public void setPaused(boolean paused) {
			this.paused.set(paused);
		}

		@Override
		public void destroy() {
			stopTrack();
		}

		@Override
		public void addListener(AudioEventListener listener) {
		}

		@Override
		public void removeListener(AudioEventListener listener) {
		}

		@Override
		public void checkCleanup(long threshold) {
		}

		@Override
		public AudioFrame provide() {
			return null;
		}

		@Override
		public AudioFrame provide(long timeout, TimeUnit unit) {
			return null;
		}

		@Override
		public boolean provide(MutableAudioFrame targetFrame) {
			return false;
		}

		@Override
		public boolean provide(MutableAudioFrame targetFrame, long timeout, TimeUnit unit) {
			return false;
		}
	}

	private static final class StubAudioTrack implements AudioTrack {

		private final AudioTrackInfo info;
		private final AtomicReference<Object> userData = new AtomicReference<>();

		private StubAudioTrack(String title) {
			this.info = new AudioTrackInfo(title, "artist", 60_000L, "id-" + title, false,
				"https://youtu.be/" + title, null, null);
		}

		@Override
		public AudioTrackInfo getInfo() {
			return info;
		}

		@Override
		public String getIdentifier() {
			return info.identifier;
		}

		@Override
		public AudioTrackState getState() {
			return AudioTrackState.INACTIVE;
		}

		@Override
		public void stop() {
		}

		@Override
		public boolean isSeekable() {
			return true;
		}

		@Override
		public long getPosition() {
			return 0;
		}

		@Override
		public void setPosition(long position) {
		}

		@Override
		public void setMarker(TrackMarker marker) {
		}

		@Override
		public void addMarker(TrackMarker marker) {
		}

		@Override
		public void removeMarker(TrackMarker marker) {
		}

		@Override
		public long getDuration() {
			return info.length;
		}

		@Override
		public AudioTrack makeClone() {
			return new StubAudioTrack(info.title);
		}

		@Override
		public AudioSourceManager getSourceManager() {
			return null;
		}

		@Override
		public void setUserData(Object userData) {
			this.userData.set(userData);
		}

		@Override
		public Object getUserData() {
			return userData.get();
		}

		@Override
		public <T> T getUserData(Class<T> klass) {
			Object data = userData.get();
			return klass.isInstance(data) ? klass.cast(data) : null;
		}
	}
}
