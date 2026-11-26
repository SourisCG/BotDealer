/*
 * BotDealer - Copyright (C) 2026 Sebastián García - GPL-3.0 (see LICENSE).
 */
package souris.botdealer.service.discord.commands;

import java.math.BigDecimal;
import java.util.Optional;

import net.dv8tion.jda.api.entities.Guild;
import net.dv8tion.jda.api.entities.User;
import net.dv8tion.jda.api.entities.channel.unions.MessageChannelUnion;
import net.dv8tion.jda.api.events.interaction.command.SlashCommandInteractionEvent;
import net.dv8tion.jda.api.interactions.commands.OptionMapping;
import net.dv8tion.jda.api.requests.restaction.interactions.ReplyCallbackAction;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import souris.botdealer.domain.BetEvent;
import souris.botdealer.domain.PayoutMode;
import souris.botdealer.i18n.I18nService;
import souris.botdealer.service.betting.BetValidationException;
import souris.botdealer.service.betting.EventService;
import souris.botdealer.service.discord.DiscordMessages;
import souris.botdealer.service.discord.EventAnnouncer;
import souris.botdealer.service.discord.UiEventBus;
import souris.botdealer.service.discord.UiEvents;
import souris.botdealer.service.economy.GuildConfigService;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

class EventAdminCommandsTest {

	private static final long GUILD_ID = 100L;
	private static final long OTHER_GUILD_ID = 999L;
	private static final long ADMIN_ID = 1L;
	private static final long CHANNEL_ID = 55L;

	private I18nService i18n;
	private GuildConfigService guildConfig;
	private EventService events;
	private EventAnnouncer announcer;
	private BotPermissions permissions;
	private UiEventBus uiEvents;
	private EventAdminCommands commands;

	@BeforeEach
	void setUp() {
		i18n = new I18nService();
		guildConfig = mock(GuildConfigService.class);
		events = mock(EventService.class);
		announcer = mock(EventAnnouncer.class);
		permissions = mock(BotPermissions.class);
		uiEvents = mock(UiEventBus.class);

		when(guildConfig.locale(GUILD_ID)).thenReturn(I18nService.ENGLISH);
		when(guildConfig.currencySymbol(GUILD_ID)).thenReturn("$");
		when(permissions.canManage(any())).thenReturn(true);

		commands = new EventAdminCommands(i18n, guildConfig, events, announcer, permissions, uiEvents);
	}

	private static SlashCommandInteractionEvent event(String subcommand) {
		SlashCommandInteractionEvent event = mock(SlashCommandInteractionEvent.class);
		Guild guild = mock(Guild.class);
		User user = mock(User.class);
		MessageChannelUnion channel = mock(MessageChannelUnion.class);
		ReplyCallbackAction action = mock(ReplyCallbackAction.class);

		when(guild.getIdLong()).thenReturn(GUILD_ID);
		when(user.getIdLong()).thenReturn(ADMIN_ID);
		when(channel.getIdLong()).thenReturn(CHANNEL_ID);
		when(event.getGuild()).thenReturn(guild);
		when(event.getUser()).thenReturn(user);
		when(event.getChannel()).thenReturn(channel);
		when(event.getSubcommandName()).thenReturn(subcommand);
		when(event.reply(anyString())).thenReturn(action);
		when(action.setEphemeral(true)).thenReturn(action);
		return event;
	}

	private static void stubStringOption(SlashCommandInteractionEvent event, String name, String value) {
		OptionMapping mapping = mock(OptionMapping.class);
		when(mapping.getAsString()).thenReturn(value);
		when(event.getOption(name)).thenReturn(mapping);
	}

	private static void stubLongOption(SlashCommandInteractionEvent event, String name, long value) {
		OptionMapping mapping = mock(OptionMapping.class);
		when(mapping.getAsLong()).thenReturn(value);
		when(event.getOption(name)).thenReturn(mapping);
	}

	private static BetEvent storedEvent(long id, long guildId, String title) {
		BetEvent event = new BetEvent();
		event.setId(id);
		event.setGuildId(guildId);
		event.setTitle(title);
		return event;
	}

	@Test
	void nonAdminCannotRunAnyEventAdminCommand() {
		when(guildConfig.locale(GUILD_ID)).thenReturn(I18nService.SPANISH);
		when(permissions.canManage(any())).thenReturn(false);
		SlashCommandInteractionEvent event = event("close");
		stubLongOption(event, "event", 1L);

		commands.handle(event);

		verify(event).reply(i18n.get(I18nService.SPANISH, DiscordMessages.ERROR_NOT_ADMIN));
		verifyNoInteractions(events, announcer, uiEvents);
	}

	@Test
	void createParimutuelEventFiltersBlankOptionsAndPublishesNotifications() {
		SlashCommandInteractionEvent event = event("create");
		stubStringOption(event, "title", "Grand Final");
		stubStringOption(event, "option1", "Alpha");
		stubStringOption(event, "option2", "Beta");
		stubStringOption(event, "option3", "   ");
		stubLongOption(event, "closes_in_minutes", 30L);

		when(events.create(any())).thenReturn(storedEvent(12L, GUILD_ID, "Grand Final"));

		commands.handle(event);

		ArgumentCaptor<EventService.CreateRequest> reqCaptor = ArgumentCaptor.forClass(EventService.CreateRequest.class);
		verify(events).create(reqCaptor.capture());
		EventService.CreateRequest req = reqCaptor.getValue();
		assertThat(req.guildId()).isEqualTo(GUILD_ID);
		assertThat(req.createdBy()).isEqualTo(ADMIN_ID);
		assertThat(req.payoutMode()).isEqualTo(PayoutMode.PARIMUTUEL);
		assertThat(req.channelId()).isEqualTo(CHANNEL_ID);
		assertThat(req.closesAt()).isNotNull();
		assertThat(req.openImmediately()).isTrue();
		assertThat(req.options()).containsExactly(
			new EventService.OptionDraft("Alpha", null),
			new EventService.OptionDraft("Beta", null));

		verify(event).reply(i18n.get(I18nService.ENGLISH, DiscordMessages.REPLY_EVENT_CREATED, "#12", "Grand Final"));
		verify(announcer).refresh(12L);
		verify(uiEvents).publish(new UiEvents.EventChanged(12L));
	}

	@Test
	void createFixedOddsEventParsesOddsAndRejectsMissingOrInvalidOdds() {
		SlashCommandInteractionEvent valid = event("create");
		stubStringOption(valid, "title", "Derby");
		stubStringOption(valid, "option1", "Red");
		stubStringOption(valid, "option2", "Blue");
		stubStringOption(valid, "mode", "FIXED_ODDS");
		stubStringOption(valid, "odds", " 2.0 , , 3.5 ");
		when(events.create(any())).thenReturn(storedEvent(15L, GUILD_ID, "Derby"));

		commands.handle(valid);

		ArgumentCaptor<EventService.CreateRequest> reqCaptor = ArgumentCaptor.forClass(EventService.CreateRequest.class);
		verify(events).create(reqCaptor.capture());
		assertThat(reqCaptor.getValue().options()).containsExactly(
			new EventService.OptionDraft("Red", new BigDecimal("2.0")),
			new EventService.OptionDraft("Blue", new BigDecimal("3.5")));

		SlashCommandInteractionEvent missingOdds = event("create");
		stubStringOption(missingOdds, "title", "Derby");
		stubStringOption(missingOdds, "option1", "Red");
		stubStringOption(missingOdds, "option2", "Blue");
		stubStringOption(missingOdds, "mode", "FIXED_ODDS");

		assertThatThrownBy(() -> commands.handle(missingOdds))
			.isInstanceOf(BetValidationException.class)
			.extracting(e -> ((BetValidationException) e).messageKey())
			.isEqualTo("event.error.oddsTooLow");

		SlashCommandInteractionEvent malformedOdds = event("create");
		stubStringOption(malformedOdds, "title", "Derby");
		stubStringOption(malformedOdds, "option1", "Red");
		stubStringOption(malformedOdds, "option2", "Blue");
		stubStringOption(malformedOdds, "mode", "FIXED_ODDS");
		stubStringOption(malformedOdds, "odds", "2.0,notanumber");

		assertThatThrownBy(() -> commands.handle(malformedOdds))
			.isInstanceOf(BetValidationException.class)
			.extracting(e -> ((BetValidationException) e).messageKey())
			.isEqualTo(DiscordMessages.ERROR_INVALID_AMOUNT);
	}

	@Test
	void closeSettleAndCancelSameGuildEventsUpdateStateAnnounceAndNotifyUi() {
		when(events.find(20L)).thenReturn(Optional.of(storedEvent(20L, GUILD_ID, "Match")));
		when(events.close(20L)).thenReturn(storedEvent(20L, GUILD_ID, "Match"));

		SlashCommandInteractionEvent closeEvent = event("close");
		stubLongOption(closeEvent, "event", 20L);
		commands.handle(closeEvent);
		verify(events).close(20L);
		verify(closeEvent).reply(i18n.get(I18nService.ENGLISH, DiscordMessages.REPLY_EVENT_CLOSED, "#20"));
		verify(announcer).refresh(20L);
		verify(uiEvents).publish(new UiEvents.EventChanged(20L));

		when(events.settle(20L, 1L)).thenReturn(new EventService.SettlementReport(
			20L, 1L, "Red", 3, 2, new BigDecimal("100.00"), new BigDecimal("100.00"),
			BigDecimal.ZERO, false, "settle.result.paid"));
		SlashCommandInteractionEvent settleEvent = event("settle");
		stubLongOption(settleEvent, "event", 20L);
		stubLongOption(settleEvent, "winner", 1L);
		commands.handle(settleEvent);
		verify(settleEvent).reply(i18n.get(I18nService.ENGLISH, DiscordMessages.REPLY_EVENT_SETTLED,
			"#20", 3, "$ 100.00"));
		verify(announcer).announce(20L, i18n.get(I18nService.ENGLISH, "settle.result.paid"));
		verify(uiEvents).publish(new UiEvents.EconomyChanged(GUILD_ID));

		when(events.cancel(20L)).thenReturn(new EventService.SettlementReport(
			20L, 0L, "", 0, 4, new BigDecimal("80.00"), new BigDecimal("80.00"),
			BigDecimal.ZERO, true, "settle.result.cancelled"));
		SlashCommandInteractionEvent cancelEvent = event("cancel");
		stubLongOption(cancelEvent, "event", 20L);
		commands.handle(cancelEvent);
		verify(cancelEvent).reply(i18n.get(I18nService.ENGLISH, DiscordMessages.REPLY_EVENT_CANCELLED,
			"#20", "$ 80.00"));
		verify(announcer).announce(20L, i18n.get(I18nService.ENGLISH, "settle.result.cancelled"));
	}

	@Test
	void closeSettleAndCancelRejectEventsOwnedByAnotherGuild() {
		when(events.find(99L)).thenReturn(Optional.of(storedEvent(99L, OTHER_GUILD_ID, "Foreign")));
		when(events.close(99L)).thenReturn(storedEvent(99L, OTHER_GUILD_ID, "Foreign"));
		when(events.settle(99L, 1L)).thenReturn(new EventService.SettlementReport(
			99L, 1L, "X", 0, 0, BigDecimal.ZERO, BigDecimal.ZERO, BigDecimal.ZERO, false, "settle.result.noBets"));
		when(events.cancel(99L)).thenReturn(new EventService.SettlementReport(
			99L, 0L, "", 0, 0, BigDecimal.ZERO, BigDecimal.ZERO, BigDecimal.ZERO, true, "settle.result.cancelled"));

		SlashCommandInteractionEvent closeForeign = event("close");
		stubLongOption(closeForeign, "event", 99L);
		assertThatThrownBy(() -> commands.handle(closeForeign)).isInstanceOf(BetValidationException.class);
		verify(events, never()).close(99L);

		SlashCommandInteractionEvent settleForeign = event("settle");
		stubLongOption(settleForeign, "event", 99L);
		stubLongOption(settleForeign, "winner", 1L);
		assertThatThrownBy(() -> commands.handle(settleForeign)).isInstanceOf(BetValidationException.class);
		verify(events, never()).settle(anyLong(), anyLong());

		SlashCommandInteractionEvent cancelForeign = event("cancel");
		stubLongOption(cancelForeign, "event", 99L);
		assertThatThrownBy(() -> commands.handle(cancelForeign)).isInstanceOf(BetValidationException.class);
		verify(events, never()).cancel(99L);
	}

	@Test
	void createRejectsExtremeClosesInMinutesAsValidationErrorInsteadOfOverflow() {
		SlashCommandInteractionEvent extreme = event("create");
		stubStringOption(extreme, "title", "Far Future");
		stubStringOption(extreme, "option1", "Yes");
		stubStringOption(extreme, "option2", "No");
		stubLongOption(extreme, "closes_in_minutes", 9_007_199_254_740_991L);

		assertThatThrownBy(() -> commands.handle(extreme))
			.isInstanceOf(BetValidationException.class);
	}

	@Test
	void unknownSubcommandDoesNotSilentlyCancelEvent() {
		when(events.find(20L)).thenReturn(Optional.of(storedEvent(20L, GUILD_ID, "Match")));
		when(events.cancel(20L)).thenReturn(new EventService.SettlementReport(
			20L, 0L, "", 0, 0, BigDecimal.ZERO, BigDecimal.ZERO, BigDecimal.ZERO, true, "settle.result.cancelled"));

		SlashCommandInteractionEvent unknown = event("unknown");
		stubLongOption(unknown, "event", 20L);
		try {
			commands.handle(unknown);
		} catch (BetValidationException | IllegalArgumentException expected) {
			// Either replying an error or rejecting via exception is valid; cancelling the event is not.
		}

		verify(events, never()).cancel(anyLong());
	}
}
