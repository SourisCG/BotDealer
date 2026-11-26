/*
 * BotDealer - Copyright (C) 2026 Sebastián García - GPL-3.0 (see LICENSE).
 */
package souris.botdealer.ui;

import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;

import net.dv8tion.jda.api.entities.Guild;
import org.junit.jupiter.api.Test;
import souris.botdealer.service.discord.BotStatus;
import souris.botdealer.service.discord.DiscordBotService;
import souris.botdealer.service.discord.UiEventBus;
import souris.botdealer.service.discord.UiEvents;

import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

class UiSelectionModelTest {

	private static Guild guild(long id, String name) {
		Guild guild = mock(Guild.class);
		when(guild.getIdLong()).thenReturn(id);
		when(guild.getName()).thenReturn(name);
		return guild;
	}

	@Test
	void emptySessionStartsWithNoGuildSelection() {
		DiscordBotService bot = mock(DiscordBotService.class);
		when(bot.guilds()).thenReturn(List.of());

		UiSelectionModel model = new UiSelectionModel(bot, UiEventBus.inlineForTests());

		assertTrue(model.guilds().isEmpty());
		assertNull(model.selectedProperty().get());
		assertTrue(model.selectedGuildId().isEmpty());
		assertFalse(model.hasGuild());
	}

	@Test
	void populatesSortedGuildsSelectsFirstAndPreservesSelectionAcrossRefreshes() {
		DiscordBotService bot = mock(DiscordBotService.class);
		Guild zulu = guild(2L, "Zulu");
		Guild alpha = guild(1L, "Alpha");
		when(bot.guilds()).thenReturn(List.of(zulu, alpha));

		UiSelectionModel model = new UiSelectionModel(bot, UiEventBus.inlineForTests());

		assertThat(model.guilds().stream().map(choice -> choice.name()).toList())
			.containsExactly("Alpha", "Zulu");
		assertTrue(model.hasGuild());
		assertEquals(1L, model.selectedGuildId().orElseThrow());
		assertEquals("Alpha", model.selectedProperty().get().toString());

		model.selectedProperty().set(model.guilds().get(1));
		Guild aardvark = guild(3L, "Aardvark");
		when(bot.guilds()).thenReturn(List.of(zulu, aardvark, alpha));

		model.refresh();

		assertThat(model.guilds().stream().map(choice -> choice.name()).toList())
			.containsExactly("Aardvark", "Alpha", "Zulu");
		assertEquals(2L, model.selectedGuildId().orElseThrow());
	}

	@Test
	void fallsBackToFirstRemainingGuildOrNullWhenSelectedGuildLeaves() {
		DiscordBotService bot = mock(DiscordBotService.class);
		Guild alpha = guild(1L, "Alpha");
		Guild beta = guild(2L, "Beta");
		when(bot.guilds()).thenReturn(List.of(alpha, beta));

		UiSelectionModel model = new UiSelectionModel(bot, UiEventBus.inlineForTests());
		model.selectedProperty().set(model.guilds().get(1));

		when(bot.guilds()).thenReturn(List.of(alpha));
		model.refresh();

		assertEquals(1L, model.selectedGuildId().orElseThrow());

		when(bot.guilds()).thenReturn(List.of());
		model.refresh();

		assertFalse(model.hasGuild());
		assertTrue(model.selectedGuildId().isEmpty());
		assertTrue(model.guilds().isEmpty());
	}

	@Test
	void refreshesOnlyOnBotStatusChangedEvents() {
		DiscordBotService bot = mock(DiscordBotService.class);
		when(bot.guilds()).thenReturn(List.of());
		UiEventBus bus = UiEventBus.inlineForTests();
		UiSelectionModel model = new UiSelectionModel(bot, bus);

		Guild connectedGuild = guild(10L, "ConnectedGuild");
		when(bot.guilds()).thenReturn(List.of(connectedGuild));
		bus.publish(new UiEvents.EconomyChanged(10L));
		bus.publish(new UiEvents.EventChanged(99L));
		assertFalse(model.hasGuild());

		bus.publish(new UiEvents.BotStatusChanged(BotStatus.CONNECTED, ""));
		assertTrue(model.hasGuild());
		assertEquals(10L, model.selectedGuildId().orElseThrow());
	}

	@Test
	void updatesSelectedChoiceDisplayNameWhenSelectedGuildIsRenamed() {
		DiscordBotService bot = mock(DiscordBotService.class);
		Guild oldName = guild(2L, "Old Name");
		when(bot.guilds()).thenReturn(List.of(oldName));
		UiSelectionModel model = new UiSelectionModel(bot, UiEventBus.inlineForTests());
		assertEquals("Old Name", model.selectedProperty().get().name());

		Guild newName = guild(2L, "New Name");
		when(bot.guilds()).thenReturn(List.of(newName));
		model.refresh();

		assertEquals(2L, model.selectedGuildId().orElseThrow());
		assertEquals("New Name", model.selectedProperty().get().name());
		assertThat(model.guilds()).contains(model.selectedProperty().get());
	}

	@Test
	void concurrentRefreshesAndEventsMaintainConsistentState() throws Exception {
		DiscordBotService bot = mock(DiscordBotService.class);
		List<Guild> setA = List.of(guild(1L, "Guild A"), guild(2L, "Guild B"));
		List<Guild> setB = List.of(guild(2L, "Guild B"));
		AtomicReference<List<Guild>> current = new AtomicReference<>(setA);
		when(bot.guilds()).thenAnswer(inv -> current.get());

		UiEventBus bus = UiEventBus.inlineForTests();
		UiSelectionModel model = new UiSelectionModel(bot, bus);

		int threads = 4;
		CountDownLatch ready = new CountDownLatch(threads);
		CountDownLatch go = new CountDownLatch(1);
		try (ExecutorService pool = Executors.newFixedThreadPool(threads)) {
			List<Future<?>> futures = new java.util.ArrayList<>();
			for (int t = 0; t < threads; t++) {
				final int worker = t;
				futures.add(pool.submit(() -> {
					ready.countDown();
					go.await();
					for (int i = 0; i < 40; i++) {
						current.set((worker + i) % 2 == 0 ? setA : setB);
						if (i % 2 == 0) {
							model.refresh();
						} else {
							bus.publish(new UiEvents.BotStatusChanged(BotStatus.CONNECTED, ""));
						}
					}
					return null;
				}));
			}
			assertTrue(ready.await(5, TimeUnit.SECONDS));
			go.countDown();
			for (Future<?> future : futures) {
				future.get(5, TimeUnit.SECONDS);
			}
		}

		assertTrue(model.hasGuild());
		assertThat(model.guilds()).contains(model.selectedProperty().get());
	}
}
