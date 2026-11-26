/*
 * BotDealer - Copyright (C) 2026 Sebastián García - GPL-3.0 (see LICENSE).
 */
package souris.botdealer.ui.shell;

import org.junit.jupiter.api.Test;
import souris.botdealer.i18n.I18nService;
import souris.botdealer.security.SecretService;
import souris.botdealer.service.discord.BotStatus;
import souris.botdealer.service.discord.DiscordBotService;
import souris.botdealer.service.discord.UiEventBus;
import souris.botdealer.service.discord.UiEvents;
import souris.botdealer.service.music.MusicEvents;
import souris.botdealer.service.tts.TtsEvents;
import souris.botdealer.settings.AppSettingsService;
import souris.botdealer.ui.FxViewLoader;
import souris.botdealer.ui.UiRouter;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.spy;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class MainShellControllerTest {

	@Test
	void versionFallsBackToDevOutsidePackagedJar() {
		String version = MainShellController.version();
		assertFalse(version.isBlank());
		assertEquals("dev", version);
	}

	@Test
	void subscribesToUiEventBusAndIgnoresNonBotStatusEvents() {
		DiscordBotService bot = mock(DiscordBotService.class);
		UiEventBus bus = spy(UiEventBus.inlineForTests());

		new MainShellController(
			mock(FxViewLoader.class),
			mock(I18nService.class),
			mock(AppSettingsService.class),
			mock(SecretService.class),
			mock(UiRouter.class),
			bot,
			bus
		);

		verify(bus).subscribe(any());

		bus.publish(new UiEvents.EconomyChanged(1L));
		bus.publish(new UiEvents.EventChanged(2L));
		bus.publish(new UiEvents.GuildConfigChanged(3L));
		bus.publish(new MusicEvents.PlaybackStopped(1L));
		bus.publish(new TtsEvents.VoicesChanged());

		verify(bot, never()).status();
	}

	@Test
	void reactsToBotStatusChangedEvents() {
		DiscordBotService bot = mock(DiscordBotService.class);
		when(bot.status()).thenReturn(BotStatus.STOPPED);
		UiEventBus bus = UiEventBus.inlineForTests();

		new MainShellController(
			mock(FxViewLoader.class),
			mock(I18nService.class),
			mock(AppSettingsService.class),
			mock(SecretService.class),
			mock(UiRouter.class),
			bot,
			bus
		);

		bus.publish(new UiEvents.BotStatusChanged(BotStatus.CONNECTED, ""));

		verify(bot).status();
	}
}
