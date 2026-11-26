/*
 * BotDealer - Copyright (C) 2026 Sebastián García - GPL-3.0 (see LICENSE).
 */
package souris.botdealer.config;

import java.time.Instant;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

class ConfigBeansTest {

	record SamplePayload(String name, Instant createdAt) {
	}

	@Test
	void jacksonMapperUsesIsoTimestampsAndIgnoresUnknownProperties() throws Exception {
		ObjectMapper mapper = new JacksonConfig().objectMapper();
		Instant timestamp = Instant.parse("2026-04-01T12:34:56Z");

		String json = mapper.writeValueAsString(new SamplePayload("bot", timestamp));
		assertTrue(json.contains("\"2026-04-01T12:34:56Z\""), "timestamps must serialize as ISO-8601 strings");

		SamplePayload decoded = mapper.readValue(
			"{\"name\":\"bot\",\"createdAt\":\"2026-04-01T12:34:56Z\",\"extraField\":123}",
			SamplePayload.class);
		assertEquals("bot", decoded.name());
		assertEquals(timestamp, decoded.createdAt());
	}

	@Test
	void schedulerCreatesNamedDaemonThreadsAndExecutesTasks() throws Exception {
		ScheduledExecutorService scheduler = new SchedulerConfig().botScheduler();
		try {
			CountDownLatch latch = new CountDownLatch(1);
			AtomicReference<String> threadName = new AtomicReference<>();
			AtomicBoolean daemon = new AtomicBoolean(false);

			scheduler.schedule(() -> {
				Thread current = Thread.currentThread();
				threadName.set(current.getName());
				daemon.set(current.isDaemon());
				latch.countDown();
			}, 10, TimeUnit.MILLISECONDS);

			assertTrue(latch.await(5, TimeUnit.SECONDS));
			assertEquals("botdealer-scheduler", threadName.get());
			assertTrue(daemon.get(), "scheduler threads must be daemon threads");
		} finally {
			scheduler.shutdownNow();
			assertTrue(scheduler.awaitTermination(5, TimeUnit.SECONDS));
			assertTrue(scheduler.isShutdown());
		}
	}
}
