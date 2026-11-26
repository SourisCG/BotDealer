/*
 * BotDealer - Copyright (C) 2026 Sebastián García - GPL-3.0 (see LICENSE).
 */
package souris.botdealer.service.discord;

import java.util.List;
import java.util.function.Consumer;

import net.dv8tion.jda.api.JDA;
import net.dv8tion.jda.api.entities.Guild;
import net.dv8tion.jda.api.entities.Message;
import net.dv8tion.jda.api.entities.User;
import net.dv8tion.jda.api.entities.channel.unions.MessageChannelUnion;
import net.dv8tion.jda.api.events.guild.GuildReadyEvent;
import net.dv8tion.jda.api.events.interaction.command.SlashCommandInteractionEvent;
import net.dv8tion.jda.api.events.session.ReadyEvent;
import net.dv8tion.jda.api.interactions.InteractionHook;
import net.dv8tion.jda.api.interactions.commands.Command;
import net.dv8tion.jda.api.interactions.commands.build.Commands;
import net.dv8tion.jda.api.requests.restaction.CommandListUpdateAction;
import net.dv8tion.jda.api.requests.restaction.WebhookMessageCreateAction;
import net.dv8tion.jda.api.requests.restaction.interactions.ReplyCallbackAction;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.mockito.ArgumentCaptor;
import souris.botdealer.i18n.I18nService;
import souris.botdealer.service.betting.BetService;
import souris.botdealer.service.betting.BetValidationException;
import souris.botdealer.service.betting.EventQueryService;
import souris.botdealer.service.betting.EventService;
import souris.botdealer.service.discord.commands.BetCommands;
import souris.botdealer.service.discord.commands.BotPermissions;
import souris.botdealer.service.discord.commands.CommandHandler;
import souris.botdealer.service.discord.commands.EconomyAdminCommands;
import souris.botdealer.service.discord.commands.EconomyCommands;
import souris.botdealer.service.discord.commands.EventAdminCommands;
import souris.botdealer.service.discord.commands.GeneralCommands;
import souris.botdealer.service.discord.commands.MusicCommands;
import souris.botdealer.service.discord.commands.TtsCommands;
import souris.botdealer.service.economy.DailyRewardService;
import souris.botdealer.service.economy.GuildConfigService;
import souris.botdealer.service.economy.InsufficientFundsException;
import souris.botdealer.service.economy.WalletService;
import souris.botdealer.service.music.MusicService;
import souris.botdealer.service.tts.TtsService;
import souris.botdealer.service.tts.VoiceRegistry;
import souris.botdealer.settings.AppSettingsService;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyCollection;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class CommandDispatcherTest {

	private static final long GUILD_ID = 1001L;

	private I18nService i18n;
	private GuildConfigService guildConfig;

	@BeforeEach
	void setUp() {
		i18n = new I18nService();
		guildConfig = mock(GuildConfigService.class);
		when(guildConfig.locale(GUILD_ID)).thenReturn(I18nService.ENGLISH);
	}

	private static SlashCommandInteractionEvent slashEvent(String name, Guild guild) {
		SlashCommandInteractionEvent event = mock(SlashCommandInteractionEvent.class);
		ReplyCallbackAction replyAction = mock(ReplyCallbackAction.class);
		when(event.getName()).thenReturn(name);
		when(event.getGuild()).thenReturn(guild);
		when(event.reply(anyString())).thenReturn(replyAction);
		when(replyAction.setEphemeral(true)).thenReturn(replyAction);
		return event;
	}

	private static Guild guild(long id) {
		Guild guild = mock(Guild.class);
		when(guild.getIdLong()).thenReturn(id);
		return guild;
	}

	private CommandDispatcher dispatcherWith(CommandHandler... handlers) {
		return new CommandDispatcher(new CommandRegistry(List.of(handlers)), i18n, guildConfig,
			task -> task.run());
	}

	@Test
	void onReadyLogsWithoutThrowing() {
		CommandDispatcher dispatcher = dispatcherWith(new GeneralCommands(i18n, guildConfig));
		ReadyEvent event = mock(ReadyEvent.class);
		when(event.getGuildTotalCount()).thenReturn(2);

		assertThatCode(() -> dispatcher.onReady(event)).doesNotThrowAnyException();
	}

	@Test
	@SuppressWarnings("unchecked")
	void onGuildReadyRegistersAllCommandsAndHandlesBothCallbacks() {
		CommandDispatcher dispatcher = dispatcherWith(new GeneralCommands(i18n, guildConfig));
		Guild guild = guild(GUILD_ID);
		CommandListUpdateAction updateAction = mock(CommandListUpdateAction.class);
		when(guild.updateCommands()).thenReturn(updateAction);
		when(updateAction.addCommands(anyCollection())).thenReturn(updateAction);
		GuildReadyEvent event = mock(GuildReadyEvent.class);
		when(event.getGuild()).thenReturn(guild);

		dispatcher.onGuildReady(event);

		ArgumentCaptor<Consumer<List<Command>>> successCaptor = ArgumentCaptor.forClass(Consumer.class);
		ArgumentCaptor<Consumer<Throwable>> failureCaptor = ArgumentCaptor.forClass(Consumer.class);
		verify(updateAction).queue(successCaptor.capture(), failureCaptor.capture());

		assertThatCode(() -> successCaptor.getValue().accept(List.of())).doesNotThrowAnyException();
		assertThatCode(() -> failureCaptor.getValue().accept(new RuntimeException("rate limited")))
			.doesNotThrowAnyException();
	}

	@Test
	void unknownCommandRepliesEphemeralGenericErrorInGuildLocale() {
		when(guildConfig.locale(GUILD_ID)).thenReturn(I18nService.SPANISH);
		CommandDispatcher dispatcher = dispatcherWith(new GeneralCommands(i18n, guildConfig));
		SlashCommandInteractionEvent event = slashEvent("nonexistent", guild(GUILD_ID));

		dispatcher.onSlashCommandInteraction(event);

		verify(event).reply(i18n.get(I18nService.SPANISH, DiscordMessages.ERROR_GENERIC));
	}

	@Test
	void delegatesKnownCommandToItsHandler() {
		CommandHandler handler = mock(CommandHandler.class);
		when(handler.rootName()).thenReturn("pingtest");
		when(handler.definitions()).thenReturn(List.of(Commands.slash("pingtest", "desc")));
		CommandDispatcher dispatcher = dispatcherWith(handler);
		SlashCommandInteractionEvent event = slashEvent("pingtest", guild(GUILD_ID));

		dispatcher.onSlashCommandInteraction(event);

		verify(handler).handle(event);
	}

	@Test
	void translatesBetValidationExceptionInGuildLocale() {
		when(guildConfig.locale(GUILD_ID)).thenReturn(I18nService.SPANISH);
		CommandHandler handler = mock(CommandHandler.class);
		when(handler.rootName()).thenReturn("bet");
		when(handler.definitions()).thenReturn(List.of(Commands.slash("bet", "desc")));
		doThrow(new BetValidationException("bet.error.belowMinimum", "10.00")).when(handler).handle(any());
		CommandDispatcher dispatcher = dispatcherWith(handler);
		SlashCommandInteractionEvent event = slashEvent("bet", guild(GUILD_ID));

		dispatcher.onSlashCommandInteraction(event);

		verify(event).reply(i18n.get(I18nService.SPANISH, "bet.error.belowMinimum", "10.00"));
	}

	@Test
	void translatesInsufficientFundsExceptionInGuildLocale() {
		when(guildConfig.locale(GUILD_ID)).thenReturn(I18nService.ENGLISH);
		CommandHandler handler = mock(CommandHandler.class);
		when(handler.rootName()).thenReturn("bet");
		when(handler.definitions()).thenReturn(List.of(Commands.slash("bet", "desc")));
		doThrow(new InsufficientFundsException("25.00", "50.00")).when(handler).handle(any());
		CommandDispatcher dispatcher = dispatcherWith(handler);
		SlashCommandInteractionEvent event = slashEvent("bet", guild(GUILD_ID));

		dispatcher.onSlashCommandInteraction(event);

		verify(event).reply(i18n.get(I18nService.ENGLISH, "bet.error.insufficientFunds", "25.00", "50.00"));
	}

	@Test
	void translatesIllegalArgumentExceptionAsInvalidAmount() {
		CommandHandler handler = mock(CommandHandler.class);
		when(handler.rootName()).thenReturn("economy");
		when(handler.definitions()).thenReturn(List.of(Commands.slash("economy", "desc")));
		doThrow(new IllegalArgumentException("bad")).when(handler).handle(any());
		CommandDispatcher dispatcher = dispatcherWith(handler);
		SlashCommandInteractionEvent event = slashEvent("economy", guild(GUILD_ID));

		dispatcher.onSlashCommandInteraction(event);

		verify(event).reply(i18n.get(I18nService.ENGLISH, DiscordMessages.ERROR_INVALID_AMOUNT));
	}

	@Test
	void hidesUnexpectedExceptionDetailsBehindGenericError() {
		CommandHandler handler = mock(CommandHandler.class);
		when(handler.rootName()).thenReturn("bet");
		when(handler.definitions()).thenReturn(List.of(Commands.slash("bet", "desc")));
		doThrow(new IllegalStateException("internal sql failure secret-token"))
			.when(handler).handle(any());
		CommandDispatcher dispatcher = dispatcherWith(handler);
		SlashCommandInteractionEvent event = slashEvent("bet", guild(GUILD_ID));

		dispatcher.onSlashCommandInteraction(event);

		ArgumentCaptor<String> replyCaptor = ArgumentCaptor.forClass(String.class);
		verify(event).reply(replyCaptor.capture());
		assertThat(replyCaptor.getValue())
			.isEqualTo(i18n.get(I18nService.ENGLISH, DiscordMessages.ERROR_GENERIC))
			.doesNotContain("internal sql failure")
			.doesNotContain("secret-token");
	}

	@Test
	@SuppressWarnings("unchecked")
	void usesInteractionHookWhenEventIsAlreadyAcknowledged() {
		CommandHandler handler = mock(CommandHandler.class);
		when(handler.rootName()).thenReturn("play");
		when(handler.definitions()).thenReturn(List.of(Commands.slash("play", "desc")));
		doThrow(new RuntimeException("boom")).when(handler).handle(any());
		CommandDispatcher dispatcher = dispatcherWith(handler);

		SlashCommandInteractionEvent event = slashEvent("play", guild(GUILD_ID));
		when(event.isAcknowledged()).thenReturn(true);
		InteractionHook hook = mock(InteractionHook.class);
		WebhookMessageCreateAction<Message> hookAction = mock(WebhookMessageCreateAction.class);
		when(event.getHook()).thenReturn(hook);
		when(hook.sendMessage(anyString())).thenReturn(hookAction);
		when(hookAction.setEphemeral(true)).thenReturn(hookAction);

		dispatcher.onSlashCommandInteraction(event);

		verify(event, never()).reply(anyString());
		verify(hook).sendMessage(i18n.get(I18nService.ENGLISH, DiscordMessages.ERROR_GENERIC));
		verify(hookAction).setEphemeral(true);
		verify(hookAction).queue();
	}

	@Test
	void generalCommandsWorkInDirectMessagesWithoutGuild() {
		CommandDispatcher dispatcher = dispatcherWith(new GeneralCommands(i18n, guildConfig));
		SlashCommandInteractionEvent event = slashEvent("botdealer", null);
		when(event.getSubcommandName()).thenReturn("ping");
		JDA jda = mock(JDA.class);
		when(jda.getGatewayPing()).thenReturn(42L);
		when(event.getJDA()).thenReturn(jda);

		dispatcher.onSlashCommandInteraction(event);

		verify(event).reply(i18n.get(i18n.getLocale(), DiscordMessages.REPLY_PING, 42L));
	}

	@ParameterizedTest
	@ValueSource(strings = {"bet", "chorizos", "play", "tts", "event", "economy"})
	void guildOnlyCommandsInDirectMessagesReplyGuildOnlyError(String rootCommand) {
		UiEventBus bus = mock(UiEventBus.class);
		BotPermissions permissions = new BotPermissions(guildConfig);
		CommandDispatcher dispatcher = dispatcherWith(
			new BetCommands(i18n, guildConfig, mock(BetService.class), mock(EventQueryService.class),
				mock(EventAnnouncer.class), bus),
			new EconomyCommands(i18n, guildConfig, mock(WalletService.class), mock(DailyRewardService.class), bus),
			new MusicCommands(i18n, guildConfig, mock(MusicService.class), mock(MusicAnnouncer.class)),
			new TtsCommands(i18n, guildConfig, mock(TtsService.class), mock(VoiceRegistry.class),
				mock(MusicService.class), mock(AppSettingsService.class), permissions),
			new EventAdminCommands(i18n, guildConfig, mock(EventService.class), mock(EventAnnouncer.class),
				permissions, bus),
			new EconomyAdminCommands(i18n, guildConfig, mock(WalletService.class), permissions, bus));

		SlashCommandInteractionEvent event = slashEvent(rootCommand, null);
		when(event.getUser()).thenReturn(mock(User.class));
		when(event.getChannel()).thenReturn(mock(MessageChannelUnion.class));

		dispatcher.onSlashCommandInteraction(event);

		verify(event).reply(i18n.get(i18n.getLocale(), DiscordMessages.ERROR_GUILD_ONLY));
	}
}
