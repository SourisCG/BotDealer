/*
 * BotDealer - Copyright (C) 2026 Sebastián García - GPL-3.0 (see LICENSE).
 */
package souris.botdealer.service.betting;

import java.util.List;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.TimeUnit;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.InOrder;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import souris.botdealer.service.discord.EventAnnouncer;
import souris.botdealer.service.discord.UiEventBus;
import souris.botdealer.service.discord.UiEvents;

import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doReturn;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class BettingSchedulerTest {

	@Mock
	private EventService events;
	@Mock
	private EventAnnouncer announcer;
	@Mock
	private UiEventBus uiEvents;
	@Mock
	private ScheduledExecutorService executor;

	@Test
	void scheduleRegistersFixedDelayTaskAndCancelStopsIt() {
		ScheduledFuture<?> future = mock(ScheduledFuture.class);
		doReturn(future).when(executor).scheduleWithFixedDelay(any(Runnable.class), eq(30L), eq(30L),
			eq(TimeUnit.SECONDS));

		BettingScheduler scheduler = new BettingScheduler(events, announcer, uiEvents, executor);
		scheduler.schedule();
		scheduler.cancel();

		verify(executor).scheduleWithFixedDelay(any(Runnable.class), eq(30L), eq(30L), eq(TimeUnit.SECONDS));
		verify(future).cancel(false);
	}

	@Test
	void cancelBeforeScheduleIsANoOp() {
		BettingScheduler scheduler = new BettingScheduler(events, announcer, uiEvents, executor);

		assertDoesNotThrow(scheduler::cancel);
		verifyNoInteractions(executor);
	}

	@Test
	void sweepRefreshesAndPublishesEventsForEachClosedEvent() {
		when(events.closeExpired()).thenReturn(List.of(101L, 202L));
		BettingScheduler scheduler = new BettingScheduler(events, announcer, uiEvents, executor);

		scheduler.sweep();

		InOrder ordered = inOrder(announcer, uiEvents);
		ordered.verify(announcer).refresh(101L);
		ordered.verify(uiEvents).publish(new UiEvents.EventChanged(101L));
		ordered.verify(announcer).refresh(202L);
		ordered.verify(uiEvents).publish(new UiEvents.EventChanged(202L));
	}

	@Test
	void sweepDoesNothingWhenNoEventsExpired() {
		when(events.closeExpired()).thenReturn(List.of());
		BettingScheduler scheduler = new BettingScheduler(events, announcer, uiEvents, executor);

		scheduler.sweep();

		verifyNoInteractions(announcer, uiEvents);
	}

	@Test
	void sweepSwallowsExceptionsSoSchedulerKeepsRunning() {
		when(events.closeExpired()).thenThrow(new IllegalStateException("db down"));
		BettingScheduler scheduler = new BettingScheduler(events, announcer, uiEvents, executor);

		assertDoesNotThrow(scheduler::sweep);

		verify(announcer, never()).refresh(any(Long.class));
		verifyNoInteractions(uiEvents);
	}

	@Test
	void scheduledRunnableExecutesSweep() {
		ScheduledFuture<?> future = mock(ScheduledFuture.class);
		ArgumentCaptor<Runnable> taskCaptor = ArgumentCaptor.forClass(Runnable.class);
		doReturn(future).when(executor).scheduleWithFixedDelay(taskCaptor.capture(), eq(30L), eq(30L),
			eq(TimeUnit.SECONDS));
		when(events.closeExpired()).thenReturn(List.of(42L));

		BettingScheduler scheduler = new BettingScheduler(events, announcer, uiEvents, executor);
		scheduler.schedule();
		taskCaptor.getValue().run();

		verify(announcer).refresh(42L);
		assertThat(events.closeExpired()).containsExactly(42L);
	}
}
