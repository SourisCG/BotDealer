/*
 * BotDealer - Copyright (C) 2026 Sebastián García - GPL-3.0 (see LICENSE).
 */
package souris.botdealer.ui.sections;

import java.io.File;
import java.math.BigDecimal;
import java.nio.file.Path;
import java.util.Locale;
import java.util.Map;
import java.util.OptionalLong;

import org.junit.jupiter.api.Test;
import souris.botdealer.i18n.I18nService;
import souris.botdealer.security.SecretService;
import souris.botdealer.service.betting.EventQueryService;
import souris.botdealer.service.betting.EventService;
import souris.botdealer.service.discord.BotStatus;
import souris.botdealer.service.discord.DiscordBotService;
import souris.botdealer.service.discord.EventAnnouncer;
import souris.botdealer.service.discord.UiEventBus;
import souris.botdealer.service.discord.UiEvents;
import souris.botdealer.service.economy.GuildConfigService;
import souris.botdealer.service.economy.LedgerService;
import souris.botdealer.service.economy.WalletService;
import souris.botdealer.service.music.MusicEvents;
import souris.botdealer.service.music.MusicService;
import souris.botdealer.service.music.engine.EngineInstaller;
import souris.botdealer.service.music.engine.EngineRouter;
import souris.botdealer.service.music.engine.EngineUpdater;
import souris.botdealer.service.tts.PiperTtsEngine;
import souris.botdealer.service.tts.TtsEvents;
import souris.botdealer.service.tts.TtsService;
import souris.botdealer.service.tts.VoiceCatalog;
import souris.botdealer.service.tts.VoiceDescriptor;
import souris.botdealer.service.tts.VoiceDownloader;
import souris.botdealer.service.tts.VoiceRegistry;
import souris.botdealer.settings.AppSettingKey;
import souris.botdealer.settings.AppSettingsService;
import souris.botdealer.settings.ResetService;
import souris.botdealer.ui.FxViewLoader;
import souris.botdealer.ui.UiRouter;
import souris.botdealer.ui.UiSelectionModel;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

class SectionControllersTest {

	@Test
	void aboutAndSettingsControllersConstructHeadlessWithoutBusSubscriptions() {
		AboutController about = new AboutController(mock(I18nService.class));
		SettingsController settings = new SettingsController(
			mock(I18nService.class),
			mock(AppSettingsService.class),
			mock(SecretService.class),
			mock(ResetService.class),
			mock(UiRouter.class)
		);

		assertNotNull(about);
		assertNotNull(settings);
	}

	@Test
	void dashboardControllerFiltersAndReactsToRelevantUiEvents() {
		DiscordBotService bot = mock(DiscordBotService.class);
		when(bot.status()).thenReturn(BotStatus.STOPPED);
		UiEventBus bus = UiEventBus.inlineForTests();

		new DashboardController(
			mock(I18nService.class),
			mock(AppSettingsService.class),
			mock(SecretService.class),
			bot,
			mock(UiSelectionModel.class),
			mock(WalletService.class),
			mock(EventQueryService.class),
			bus
		);

		bus.publish(new UiEvents.GuildConfigChanged(1L));
		bus.publish(new MusicEvents.PlaybackStopped(1L));
		bus.publish(new TtsEvents.VoicesChanged());
		verify(bot, never()).status();

		bus.publish(new UiEvents.BotStatusChanged(BotStatus.CONNECTED, ""));
		bus.publish(new UiEvents.EconomyChanged(1L));
		bus.publish(new UiEvents.EventChanged(2L));
		verify(bot, times(3)).status();
	}

	@Test
	void eventsControllerExposesGuildSymbolMoneyFormattingAndEventBusFiltering() {
		GuildConfigService guildConfig = mock(GuildConfigService.class);
		when(guildConfig.currencySymbol(42L)).thenReturn("\uD83C\uDF2D");
		UiSelectionModel selection = mock(UiSelectionModel.class);
		when(selection.selectedGuildId()).thenReturn(OptionalLong.empty());
		UiEventBus bus = UiEventBus.inlineForTests();

		EventsController controller = new EventsController(
			mock(I18nService.class),
			mock(EventQueryService.class),
			mock(EventService.class),
			mock(EventAnnouncer.class),
			guildConfig,
			selection,
			mock(FxViewLoader.class),
			bus
		);

		assertEquals("\uD83C\uDF2D", controller.symbolOf(42L));
		assertEquals("10.00", controller.format(new BigDecimal("10")));
		assertEquals("12.35", controller.format(new BigDecimal("12.345")));
		assertEquals("12.34", controller.format(new BigDecimal("12.344")));
		assertEquals("0.00", controller.format(BigDecimal.ZERO));

		bus.publish(new UiEvents.BotStatusChanged(BotStatus.CONNECTED, ""));
		bus.publish(new UiEvents.EconomyChanged(42L));
		verifyNoInteractions(selection);

		bus.publish(new UiEvents.EventChanged(99L));
		verify(selection).selectedGuildId();
	}

	@Test
	void guildsControllerReadsAppDefaultsAndFiltersBotStatusEvents() {
		AppSettingsService appSettings = mock(AppSettingsService.class);
		when(appSettings.get(AppSettingKey.CURRENCY_PLURAL)).thenReturn("chorizos");
		I18nService i18n = mock(I18nService.class);
		when(i18n.getLocale()).thenReturn(Locale.of("es"));
		UiSelectionModel selection = mock(UiSelectionModel.class);
		when(selection.selectedGuildId()).thenReturn(OptionalLong.empty());
		UiEventBus bus = UiEventBus.inlineForTests();

		GuildsController controller = new GuildsController(
			i18n,
			mock(GuildConfigService.class),
			appSettings,
			selection,
			bus
		);

		assertEquals("chorizos", controller.appDefaultCurrency());
		assertEquals(Locale.of("es"), controller.appLocale());

		bus.publish(new UiEvents.EventChanged(1L));
		bus.publish(new UiEvents.EconomyChanged(1L));
		verifyNoInteractions(selection);

		bus.publish(new UiEvents.BotStatusChanged(BotStatus.CONNECTED, ""));
		verify(selection).selectedGuildId();
	}

	@Test
	void musicControllerRecordsHelperAndEventFilteringWorkHeadless() {
		MusicController.VoiceChannelChoice channel = new MusicController.VoiceChannelChoice(77L, "General");
		assertEquals(77L, channel.id());
		assertEquals("General", channel.name());
		assertEquals("General", channel.toString());

		MusicController.QueueRow row = new MusicController.QueueRow(1, "Song Title", "3:45");
		assertEquals(1, row.index());
		assertEquals("Song Title", row.title());
		assertEquals("3:45", row.duration());

		Path path = Path.of("music-dir", "track.mp3");
		assertEquals(new File("music-dir", "track.mp3"), MusicController.asFile(path));

		UiSelectionModel selection = mock(UiSelectionModel.class);
		when(selection.selectedGuildId()).thenReturn(OptionalLong.empty());
		UiEventBus bus = UiEventBus.inlineForTests();

		new MusicController(
			mock(I18nService.class),
			mock(MusicService.class),
			mock(EngineRouter.class),
			mock(EngineUpdater.class),
			mock(EngineInstaller.class),
			mock(DiscordBotService.class),
			mock(AppSettingsService.class),
			selection,
			bus
		);

		bus.publish(new UiEvents.BotStatusChanged(BotStatus.CONNECTED, ""));
		bus.publish(new TtsEvents.VoicesChanged());
		verifyNoInteractions(selection);

		bus.publish(new MusicEvents.QueueChanged(10L, 2));
		verify(selection).selectedGuildId();
	}

	@Test
	void ttsControllerVoiceRowRecordAndEventFilteringWorkHeadless() {
		VoiceDescriptor descriptor = new VoiceDescriptor(
			"es_MX-claude-high",
			"Spanish · high",
			"es_MX",
			"Español",
			Path.of("claude.onnx"),
			Path.of("claude.onnx.json"),
			22050,
			Map.of(),
			60_000_000L
		);
		TtsController.VoiceRow row = new TtsController.VoiceRow(descriptor, "57.2 MB", "default");
		assertEquals(descriptor, row.voice());
		assertEquals("57.2 MB", row.sizeLabel());
		assertEquals("default", row.defaultLabel());

		VoiceRegistry voices = mock(VoiceRegistry.class);
		UiEventBus bus = UiEventBus.inlineForTests();

		new TtsController(
			mock(I18nService.class),
			voices,
			mock(VoiceCatalog.class),
			mock(VoiceDownloader.class),
			mock(TtsService.class),
			mock(PiperTtsEngine.class),
			mock(AppSettingsService.class),
			mock(UiSelectionModel.class),
			bus
		);

		bus.publish(new UiEvents.BotStatusChanged(BotStatus.CONNECTED, ""));
		bus.publish(new MusicEvents.PlaybackStopped(1L));
		verifyNoInteractions(voices);

		bus.publish(new TtsEvents.VoicesChanged());
		bus.publish(new TtsEvents.SpeechQueued(1L, "hi", 500L));
		verify(voices, times(2)).voices();
	}

	@Test
	void walletsControllerSubscribesAndFiltersForEconomyChangedEvents() {
		UiSelectionModel selection = mock(UiSelectionModel.class);
		when(selection.selectedGuildId()).thenReturn(OptionalLong.empty());
		UiEventBus bus = UiEventBus.inlineForTests();

		new WalletsController(
			mock(I18nService.class),
			mock(WalletService.class),
			mock(LedgerService.class),
			mock(AppSettingsService.class),
			selection,
			bus
		);

		bus.publish(new UiEvents.BotStatusChanged(BotStatus.CONNECTED, ""));
		bus.publish(new UiEvents.EventChanged(1L));
		verifyNoInteractions(selection);

		bus.publish(new UiEvents.EconomyChanged(5L));
		verify(selection).selectedGuildId();
	}
}
