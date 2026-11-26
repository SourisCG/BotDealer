/*
 * BotDealer - Copyright (C) 2026 Sebastián García - GPL-3.0 (see LICENSE).
 */
package souris.botdealer.service.discord;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;

import javafx.application.Platform;
import org.junit.jupiter.api.Test;
import org.mockito.MockedStatic;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mockStatic;

class UiEventBusTest {

	@Test
	void deliversEventsToSubscribersInHeadlessEnvironment() {
		UiEventBus bus = new UiEventBus();
		List<Object> first = new ArrayList<>();
		List<Object> second = new ArrayList<>();
		bus.subscribe(first::add);
		bus.subscribe(second::add);

		var event1 = new UiEvents.EventChanged(10L);
		var event2 = new UiEvents.EconomyChanged(20L);
		var event3 = new UiEvents.GuildConfigChanged(30L);
		var event4 = new UiEvents.BotStatusChanged(BotStatus.CONNECTED, "");

		bus.publish(event1);
		bus.publish(event2);
		bus.publish(event3);
		bus.publish(event4);

		assertThat(first).containsExactly(event1, event2, event3, event4);
		assertThat(second).containsExactly(event1, event2, event3, event4);
	}

	@Test
	void runtimeExceptionInOneListenerDoesNotBreakRemainingListeners() {
		UiEventBus bus = new UiEventBus();
		List<Object> receivedBySecond = new ArrayList<>();
		List<Object> receivedByThird = new ArrayList<>();

		bus.subscribe(event -> {
			throw new IllegalStateException("broken listener");
		});
		bus.subscribe(receivedBySecond::add);
		bus.subscribe(receivedByThird::add);

		var event = new UiEvents.EventChanged(99L);
		assertThatCode(() -> bus.publish(event)).doesNotThrowAnyException();

		assertThat(receivedBySecond).containsExactly(event);
		assertThat(receivedByThird).containsExactly(event);
	}

	@Test
	void nullEventWithFailingListenerStillNotifiesSubsequentListeners() {
		UiEventBus bus = new UiEventBus();
		AtomicBoolean secondInvoked = new AtomicBoolean(false);

		bus.subscribe(event -> {
			throw new NullPointerException("cannot handle null");
		});
		bus.subscribe(event -> secondInvoked.set(true));

		assertThatCode(() -> bus.publish(null)).doesNotThrowAnyException();
		assertThat(secondInvoked).isTrue();
	}

	@Test
	void runsInlineOnFxThreadAndFallsBackOnToolkitErrors() {
		UiEventBus bus = new UiEventBus();
		List<Object> received = new ArrayList<>();
		bus.subscribe(received::add);
		var event = new UiEvents.EconomyChanged(1L);

		try (MockedStatic<Platform> platform = mockStatic(Platform.class)) {
			platform.when(Platform::isFxApplicationThread).thenReturn(true);
			bus.publish(event);
		}
		assertThat(received).hasSize(1);

		try (MockedStatic<Platform> platform = mockStatic(Platform.class)) {
			platform.when(Platform::isFxApplicationThread).thenReturn(false);
			platform.when(() -> Platform.runLater(any(Runnable.class))).thenThrow(new IllegalStateException("no toolkit"));
			bus.publish(event);
		}
		assertThat(received).hasSize(2);

		try (MockedStatic<Platform> platform = mockStatic(Platform.class)) {
			platform.when(Platform::isFxApplicationThread).thenReturn(false);
			platform.when(() -> Platform.runLater(any(Runnable.class)))
				.thenThrow(new UnsupportedOperationException("headless"));
			bus.publish(event);
		}
		assertThat(received).hasSize(3);
	}

	@Test
	void concurrentPublishAndSubscribeIsThreadSafe() throws Exception {
		UiEventBus bus = new UiEventBus();
		int publisherThreads = 4;
		int subscriberThreads = 4;
		int eventsPerThread = 50;
		int totalEvents = publisherThreads * eventsPerThread;

		List<Object> baselineReceived = new CopyOnWriteArrayList<>();
		CountDownLatch baselineDone = new CountDownLatch(totalEvents);
		bus.subscribe(event -> {
			baselineReceived.add(event);
			baselineDone.countDown();
		});

		CyclicBarrier barrier = new CyclicBarrier(publisherThreads + subscriberThreads);
		CountDownLatch workersDone = new CountDownLatch(publisherThreads + subscriberThreads);
		AtomicInteger dynamicEventsSeen = new AtomicInteger();

		try (ExecutorService pool = Executors.newFixedThreadPool(publisherThreads + subscriberThreads)) {
			for (int p = 0; p < publisherThreads; p++) {
				int threadId = p;
				pool.submit(() -> {
					try {
						barrier.await(5, TimeUnit.SECONDS);
						for (int i = 0; i < eventsPerThread; i++) {
							bus.publish(new UiEvents.EventChanged((long) threadId * 1000 + i));
						}
					} catch (Exception e) {
						throw new RuntimeException(e);
					} finally {
						workersDone.countDown();
					}
				});
			}

			for (int s = 0; s < subscriberThreads; s++) {
				pool.submit(() -> {
					try {
						barrier.await(5, TimeUnit.SECONDS);
						for (int i = 0; i < 10; i++) {
							bus.subscribe(event -> dynamicEventsSeen.incrementAndGet());
						}
					} catch (Exception e) {
						throw new RuntimeException(e);
					} finally {
						workersDone.countDown();
					}
				});
			}

			assertThat(workersDone.await(10, TimeUnit.SECONDS)).isTrue();
			assertThat(baselineDone.await(10, TimeUnit.SECONDS)).isTrue();
		}

		assertThat(baselineReceived).hasSize(totalEvents);
		assertThat(dynamicEventsSeen.get()).isGreaterThanOrEqualTo(0);
	}
}
