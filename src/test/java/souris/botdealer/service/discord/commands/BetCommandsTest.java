/*
 * BotDealer - Copyright (C) 2026 Sebastián García - GPL-3.0 (see LICENSE).
 */
package souris.botdealer.service.discord.commands;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;

import net.dv8tion.jda.api.entities.Guild;
import net.dv8tion.jda.api.entities.Message;
import net.dv8tion.jda.api.entities.MessageEmbed;
import net.dv8tion.jda.api.entities.User;
import net.dv8tion.jda.api.events.interaction.command.SlashCommandInteractionEvent;
import net.dv8tion.jda.api.interactions.commands.OptionMapping;
import net.dv8tion.jda.api.requests.restaction.interactions.ReplyCallbackAction;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import souris.botdealer.domain.Bet;
import souris.botdealer.domain.BetEvent;
import souris.botdealer.domain.BetOption;
import souris.botdealer.domain.BetStatus;
import souris.botdealer.domain.EventStatus;
import souris.botdealer.domain.PayoutMode;
import souris.botdealer.i18n.I18nService;
import souris.botdealer.service.betting.BetService;
import souris.botdealer.service.betting.BetValidationException;
import souris.botdealer.service.betting.EventQueryService;
import souris.botdealer.service.discord.DiscordMessages;
import souris.botdealer.service.discord.EventAnnouncer;
import souris.botdealer.service.discord.UiEventBus;
import souris.botdealer.service.discord.UiEvents;
import souris.botdealer.service.economy.GuildConfigService;
import souris.botdealer.service.economy.InsufficientFundsException;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

class BetCommandsTest {

	private static final long GUILD_ID = 100L;
	private static final long OTHER_GUILD_ID = 999L;
	private static final long USER_ID = 42L;

	private I18nService i18n;
	private GuildConfigService guildConfig;
	private BetService bets;
	private EventQueryService queries;
	private EventAnnouncer announcer;
	private UiEventBus uiEvents;
	private BetCommands commands;

	@BeforeEach
	void setUp() {
		i18n = new I18nService();
		guildConfig = mock(GuildConfigService.class);
		bets = mock(BetService.class);
		queries = mock(EventQueryService.class);
		announcer = mock(EventAnnouncer.class);
		uiEvents = mock(UiEventBus.class);

		when(guildConfig.locale(GUILD_ID)).thenReturn(I18nService.ENGLISH);
		when(guildConfig.currencyPlural(GUILD_ID)).thenReturn("chorizos");
		when(guildConfig.currencySymbol(GUILD_ID)).thenReturn("$");

		commands = new BetCommands(i18n, guildConfig, bets, queries, announcer, uiEvents);
	}

	private static SlashCommandInteractionEvent event(String subcommand) {
		SlashCommandInteractionEvent event = mock(SlashCommandInteractionEvent.class);
		Guild guild = mock(Guild.class);
		User user = mock(User.class);
		ReplyCallbackAction action = mock(ReplyCallbackAction.class);

		when(guild.getIdLong()).thenReturn(GUILD_ID);
		when(user.getIdLong()).thenReturn(USER_ID);
		when(user.getEffectiveName()).thenReturn("Alice");
		when(event.getGuild()).thenReturn(guild);
		when(event.getUser()).thenReturn(user);
		when(event.getSubcommandName()).thenReturn(subcommand);
		when(event.reply(anyString())).thenReturn(action);
		when(event.replyEmbeds(any(MessageEmbed.class), any(MessageEmbed[].class))).thenReturn(action);
		when(action.setEphemeral(true)).thenReturn(action);
		return event;
	}

	private static void stubLongOption(SlashCommandInteractionEvent event, String name, long value) {
		OptionMapping mapping = mock(OptionMapping.class);
		when(mapping.getAsLong()).thenReturn(value);
		when(event.getOption(name)).thenReturn(mapping);
	}

	private static void stubDoubleOption(SlashCommandInteractionEvent event, String name, double value) {
		OptionMapping mapping = mock(OptionMapping.class);
		when(mapping.getAsDouble()).thenReturn(value);
		when(event.getOption(name)).thenReturn(mapping);
	}

	private static EventQueryService.EventView view(long eventId, long guildId, String title) {
		return new EventQueryService.EventView(eventId, guildId, title, "", PayoutMode.PARIMUTUEL,
			EventStatus.OPEN, null, BigDecimal.ZERO, new BigDecimal("50.00"), 2,
			List.of(
				new EventQueryService.OptionView(1L, "Yes", null, new BigDecimal("30.00"), 1, new BigDecimal("1.67")),
				new EventQueryService.OptionView(2L, "No", null, new BigDecimal("20.00"), 1, new BigDecimal("2.50"))),
			null);
	}

	@Test
	void placeBetsSuccessfullyRefreshesAnnouncerAndPublishesEventsInGuildLocale() {
		when(guildConfig.locale(GUILD_ID)).thenReturn(I18nService.SPANISH);
		SlashCommandInteractionEvent event = event("place");
		stubLongOption(event, "event", 5L);
		stubLongOption(event, "option", 11L);
		stubDoubleOption(event, "amount", 25.5);

		when(bets.place(GUILD_ID, USER_ID, "Alice", 5L, 11L, BigDecimal.valueOf(25.5)))
			.thenReturn(new BetService.PlacedBet(1L, 5L, 11L, "Team A", new BigDecimal("25.50"), null,
				new BigDecimal("74.50")));

		commands.handle(event);

		verify(event).reply(i18n.get(I18nService.SPANISH, DiscordMessages.REPLY_BET_PLACED,
			"Team A", "$ 25.50", "#5", "$ 74.50"));
		verify(announcer).refresh(5L);
		verify(uiEvents).publish(new UiEvents.EventChanged(5L));
		verify(uiEvents).publish(new UiEvents.EconomyChanged(GUILD_ID));
	}

	@Test
	void placePropagatesValidationAndFundsErrorsWithoutRefreshingOrPublishing() {
		SlashCommandInteractionEvent zeroBet = event("place");
		stubLongOption(zeroBet, "event", 5L);
		stubLongOption(zeroBet, "option", 11L);
		stubDoubleOption(zeroBet, "amount", 0.0);
		when(bets.place(GUILD_ID, USER_ID, "Alice", 5L, 11L, BigDecimal.valueOf(0.0)))
			.thenThrow(new BetValidationException("bet.error.amountPositive"));

		assertThatThrownBy(() -> commands.handle(zeroBet)).isInstanceOf(BetValidationException.class);
		verifyNoInteractions(announcer, uiEvents);

		SlashCommandInteractionEvent brokeBet = event("place");
		stubLongOption(brokeBet, "event", 5L);
		stubLongOption(brokeBet, "option", 11L);
		stubDoubleOption(brokeBet, "amount", 99999.0);
		when(bets.place(GUILD_ID, USER_ID, "Alice", 5L, 11L, BigDecimal.valueOf(99999.0)))
			.thenThrow(new InsufficientFundsException("10.00", "99999.00"));

		assertThatThrownBy(() -> commands.handle(brokeBet)).isInstanceOf(InsufficientFundsException.class);
		verifyNoInteractions(announcer, uiEvents);
	}

	@Test
	void listSpecificEventRepliesWithEmbedOrNotFound() {
		SlashCommandInteractionEvent missing = event("list");
		stubLongOption(missing, "event", 99L);
		when(queries.view(99L)).thenReturn(Optional.empty());

		assertThatThrownBy(() -> commands.handle(missing))
			.isInstanceOf(BetValidationException.class)
			.extracting(e -> ((BetValidationException) e).messageKey())
			.isEqualTo("event.error.notFound");

		SlashCommandInteractionEvent found = event("list");
		stubLongOption(found, "event", 7L);
		when(queries.view(7L)).thenReturn(Optional.of(view(7L, GUILD_ID, "Finals")));

		commands.handle(found);

		ArgumentCaptor<MessageEmbed> embedCaptor = ArgumentCaptor.forClass(MessageEmbed.class);
		verify(found).replyEmbeds(embedCaptor.capture(), any(MessageEmbed[].class));
		assertThat(embedCaptor.getValue().getTitle()).contains("Finals");
	}

	@Test
	void listSpecificEventRejectsEventBelongingToAnotherGuild() {
		SlashCommandInteractionEvent foreign = event("list");
		stubLongOption(foreign, "event", 88L);
		when(queries.view(88L)).thenReturn(Optional.of(view(88L, OTHER_GUILD_ID, "Private Other Guild Event")));

		assertThatThrownBy(() -> commands.handle(foreign))
			.isInstanceOf(BetValidationException.class)
			.extracting(e -> ((BetValidationException) e).messageKey())
			.isEqualTo("bet.error.wrongGuild");

		verify(foreign, never()).replyEmbeds(any(MessageEmbed.class), any(MessageEmbed[].class));
	}

	@Test
	void listAllOpenEventsHandlesEmptyAndPopulatedLists() {
		SlashCommandInteractionEvent emptyEvent = event("list");
		when(queries.openEvents(GUILD_ID)).thenReturn(List.of());

		commands.handle(emptyEvent);

		verify(emptyEvent).reply(i18n.get(I18nService.ENGLISH, DiscordMessages.REPLY_EVENT_NONE));

		BetEvent open = new BetEvent();
		open.setId(3L);
		open.setGuildId(GUILD_ID);
		open.setTitle("Match");
		when(queries.openEvents(GUILD_ID)).thenReturn(List.of(open));
		when(queries.toView(open)).thenReturn(view(3L, GUILD_ID, "Match"));

		SlashCommandInteractionEvent listEvent = event("list");
		commands.handle(listEvent);

		ArgumentCaptor<String> replyCaptor = ArgumentCaptor.forClass(String.class);
		verify(listEvent).reply(replyCaptor.capture());
		assertThat(replyCaptor.getValue())
			.contains(i18n.get(I18nService.ENGLISH, DiscordMessages.REPLY_EVENT_LIST))
			.contains("#3 Match");
	}

	@Test
	void listAllOpenEventsStaysWithinDiscord2000CharMessageLimit() {
		List<BetEvent> manyEvents = new ArrayList<>();
		for (int i = 1; i <= 20; i++) {
			BetEvent e = new BetEvent();
			e.setId((long) i);
			e.setGuildId(GUILD_ID);
			String longTitle = ("Event-" + i + "-").concat("X".repeat(160));
			e.setTitle(longTitle);
			manyEvents.add(e);
			when(queries.toView(e)).thenReturn(view(i, GUILD_ID, longTitle));
		}
		when(queries.openEvents(GUILD_ID)).thenReturn(manyEvents);

		SlashCommandInteractionEvent event = event("list");
		commands.handle(event);

		ArgumentCaptor<String> replyCaptor = ArgumentCaptor.forClass(String.class);
		verify(event).reply(replyCaptor.capture());
		assertThat(replyCaptor.getValue().length()).isLessThanOrEqualTo(Message.MAX_CONTENT_LENGTH);
	}

	@Test
	void mineHandlesNoBetsAndExistingBetsIncludingDeletedEventsAndMissingOptions() {
		SlashCommandInteractionEvent noneEvent = event("mine");
		when(bets.betsOf(GUILD_ID, USER_ID)).thenReturn(List.of());

		commands.handle(noneEvent);

		verify(noneEvent).reply(i18n.get(I18nService.ENGLISH, DiscordMessages.REPLY_BET_NONE));

		BetEvent existing = new BetEvent();
		existing.setId(5L);
		existing.setTitle("Derby");
		BetOption opt = new BetOption(10L, existing, "Red", null, 0);
		existing.getOptions().add(opt);

		Bet wonBet = new Bet(1L, 5L, 10L, GUILD_ID, USER_ID, new BigDecimal("20.00"), null,
			BetStatus.WON, new BigDecimal("40.00"), Instant.now(), Instant.now());
		Bet orphanOptionBet = new Bet(2L, 5L, 999L, GUILD_ID, USER_ID, new BigDecimal("10.00"), null,
			BetStatus.PLACED, null, Instant.now(), null);
		Bet missingEventBet = new Bet(3L, 888L, 1L, GUILD_ID, USER_ID, new BigDecimal("10.00"), null,
			BetStatus.PLACED, null, Instant.now(), null);

		when(bets.betsOf(GUILD_ID, USER_ID)).thenReturn(List.of(wonBet, orphanOptionBet, missingEventBet));
		when(queries.find(5L)).thenReturn(Optional.of(existing));
		when(queries.find(888L)).thenReturn(Optional.empty());

		SlashCommandInteractionEvent mineEvent = event("mine");
		commands.handle(mineEvent);

		ArgumentCaptor<String> replyCaptor = ArgumentCaptor.forClass(String.class);
		verify(mineEvent).reply(replyCaptor.capture());
		assertThat(replyCaptor.getValue())
			.contains("#5 Derby")
			.contains("Red")
			.contains("$ 40.00")
			.contains("?");
	}

	@Test
	void mineStaysWithinDiscord2000CharMessageLimitUnder15LongBets() {
		BetEvent longEvent = new BetEvent();
		longEvent.setId(5L);
		longEvent.setTitle("T".repeat(200));
		BetOption longOption = new BetOption(10L, longEvent, "O".repeat(120), null, 0);
		longEvent.getOptions().add(longOption);
		when(queries.find(5L)).thenReturn(Optional.of(longEvent));

		List<Bet> fifteenBets = new ArrayList<>();
		for (int i = 0; i < 15; i++) {
			fifteenBets.add(new Bet((long) i + 1, 5L, 10L, GUILD_ID, USER_ID, new BigDecimal("100.00"), null,
				BetStatus.WON, new BigDecimal("250.00"), Instant.now(), Instant.now()));
		}
		when(bets.betsOf(GUILD_ID, USER_ID)).thenReturn(fifteenBets);

		SlashCommandInteractionEvent event = event("mine");
		commands.handle(event);

		ArgumentCaptor<String> replyCaptor = ArgumentCaptor.forClass(String.class);
		verify(event).reply(replyCaptor.capture());
		assertThat(replyCaptor.getValue().length()).isLessThanOrEqualTo(Message.MAX_CONTENT_LENGTH);
	}
}
