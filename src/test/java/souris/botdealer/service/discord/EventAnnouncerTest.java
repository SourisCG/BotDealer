/*
 * BotDealer - Copyright (C) 2026 Sebastián García - GPL-3.0 (see LICENSE).
 */
package souris.botdealer.service.discord;

import java.math.BigDecimal;
import java.util.List;
import java.util.Optional;
import java.util.function.Consumer;

import net.dv8tion.jda.api.JDA;
import net.dv8tion.jda.api.Permission;
import net.dv8tion.jda.api.entities.Guild;
import net.dv8tion.jda.api.entities.Message;
import net.dv8tion.jda.api.entities.MessageEmbed;
import net.dv8tion.jda.api.entities.channel.concrete.TextChannel;
import net.dv8tion.jda.api.exceptions.InsufficientPermissionException;
import net.dv8tion.jda.api.requests.restaction.MessageCreateAction;
import net.dv8tion.jda.api.requests.restaction.MessageEditAction;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.beans.factory.ObjectProvider;
import souris.botdealer.domain.BetEvent;
import souris.botdealer.domain.EventStatus;
import souris.botdealer.domain.PayoutMode;
import souris.botdealer.i18n.I18nService;
import souris.botdealer.repository.BetEventRepository;
import souris.botdealer.service.betting.EventQueryService;
import souris.botdealer.service.economy.GuildConfigService;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

class EventAnnouncerTest {

	private static final long GUILD_ID = 100L;
	private static final long EVENT_ID = 7L;
	private static final long CHANNEL_ID = 555L;
	private static final long MESSAGE_ID = 999L;

	private ObjectProvider<DiscordBotService> botProvider;
	private DiscordBotService botService;
	private JDA jda;
	private BetEventRepository events;
	private EventQueryService queries;
	private I18nService i18n;
	private GuildConfigService guildConfig;
	private EventAnnouncer announcer;

	@BeforeEach
	@SuppressWarnings("unchecked")
	void setUp() {
		botProvider = mock(ObjectProvider.class);
		botService = mock(DiscordBotService.class);
		jda = mock(JDA.class);
		events = mock(BetEventRepository.class);
		queries = mock(EventQueryService.class);
		i18n = new I18nService();
		guildConfig = mock(GuildConfigService.class);

		when(botProvider.getIfAvailable()).thenReturn(botService);
		when(botProvider.getObject()).thenReturn(botService);
		when(botService.jda()).thenReturn(Optional.of(jda));
		when(guildConfig.locale(GUILD_ID)).thenReturn(I18nService.ENGLISH);
		when(guildConfig.currencyPlural(GUILD_ID)).thenReturn("chorizos");
		when(guildConfig.currencySymbol(GUILD_ID)).thenReturn("$");

		announcer = new EventAnnouncer(botProvider, events, queries, i18n, guildConfig);
	}

	private static BetEvent event(Long channelId, Long messageId) {
		BetEvent event = new BetEvent();
		event.setId(EVENT_ID);
		event.setGuildId(GUILD_ID);
		event.setTitle("Match");
		event.setChannelId(channelId);
		event.setMessageId(messageId);
		event.setStatus(EventStatus.OPEN);
		event.setPayoutMode(PayoutMode.PARIMUTUEL);
		return event;
	}

	private static EventQueryService.EventView view() {
		return new EventQueryService.EventView(EVENT_ID, GUILD_ID, "Match", "", PayoutMode.PARIMUTUEL,
			EventStatus.OPEN, null, BigDecimal.ZERO, new BigDecimal("10.00"), 1,
			List.of(new EventQueryService.OptionView(1L, "Red", null, new BigDecimal("10.00"), 1,
				new BigDecimal("1.00"))),
			null);
	}

	@Test
	void refreshAndAnnounceAreNoOpsWhenBotOrJdaUnavailable() {
		when(botProvider.getIfAvailable()).thenReturn(null);
		announcer.refresh(EVENT_ID);
		announcer.announce(EVENT_ID, "hi");
		verifyNoInteractions(events);

		when(botProvider.getIfAvailable()).thenReturn(botService);
		when(botService.jda()).thenReturn(Optional.empty());
		announcer.refresh(EVENT_ID);
		announcer.announce(EVENT_ID, "hi");
		verifyNoInteractions(events);
	}

	@Test
	void refreshAndAnnounceSkipMissingEventChannelIdOrChannel() {
		when(events.findById(EVENT_ID)).thenReturn(Optional.empty());
		announcer.refresh(EVENT_ID);
		announcer.announce(EVENT_ID, "hi");

		BetEvent noChannel = event(null, null);
		when(events.findById(EVENT_ID)).thenReturn(Optional.of(noChannel));
		announcer.refresh(EVENT_ID);
		announcer.announce(EVENT_ID, "hi");
		verifyNoInteractions(queries);

		BetEvent withChannel = event(CHANNEL_ID, null);
		when(events.findById(EVENT_ID)).thenReturn(Optional.of(withChannel));
		when(queries.toView(withChannel)).thenReturn(view());
		when(jda.getTextChannelById(CHANNEL_ID)).thenReturn(null);
		announcer.refresh(EVENT_ID);
		announcer.announce(EVENT_ID, "hi");
	}

	@Test
	@SuppressWarnings("unchecked")
	void refreshPostsNewEmbedAndSavesMessageIdOnSuccess() {
		BetEvent betEvent = event(CHANNEL_ID, null);
		when(events.findById(EVENT_ID)).thenReturn(Optional.of(betEvent));
		when(queries.toView(betEvent)).thenReturn(view());
		when(guildConfig.locale(GUILD_ID)).thenReturn(I18nService.SPANISH);

		TextChannel channel = mock(TextChannel.class);
		MessageCreateAction action = mock(MessageCreateAction.class);
		when(jda.getTextChannelById(CHANNEL_ID)).thenReturn(channel);
		when(channel.sendMessageEmbeds(any(MessageEmbed.class), any(MessageEmbed[].class))).thenReturn(action);

		announcer.refresh(EVENT_ID);

		ArgumentCaptor<MessageEmbed> embedCaptor = ArgumentCaptor.forClass(MessageEmbed.class);
		verify(channel).sendMessageEmbeds(embedCaptor.capture(), any(MessageEmbed[].class));
		assertThat(embedCaptor.getValue().getTitle()).isEqualTo("Evento 7 · Match");

		ArgumentCaptor<Consumer<Message>> successCaptor = ArgumentCaptor.forClass(Consumer.class);
		ArgumentCaptor<Consumer<Throwable>> failureCaptor = ArgumentCaptor.forClass(Consumer.class);
		verify(action).queue(successCaptor.capture(), failureCaptor.capture());

		Message posted = mock(Message.class);
		when(posted.getIdLong()).thenReturn(MESSAGE_ID);
		successCaptor.getValue().accept(posted);
		assertThat(betEvent.getMessageId()).isEqualTo(MESSAGE_ID);
		verify(events).save(betEvent);

		assertThatCode(() -> failureCaptor.getValue().accept(new RuntimeException("missing access")))
			.doesNotThrowAnyException();
	}

	@Test
	@SuppressWarnings("unchecked")
	void refreshEditsExistingEmbedWhenMessageIdPresent() {
		BetEvent betEvent = event(CHANNEL_ID, MESSAGE_ID);
		when(events.findById(EVENT_ID)).thenReturn(Optional.of(betEvent));
		when(queries.toView(betEvent)).thenReturn(view());

		TextChannel channel = mock(TextChannel.class);
		MessageEditAction editAction = mock(MessageEditAction.class);
		when(jda.getTextChannelById(CHANNEL_ID)).thenReturn(channel);
		when(channel.editMessageEmbedsById(eq(MESSAGE_ID), any(MessageEmbed[].class))).thenReturn(editAction);

		announcer.refresh(EVENT_ID);

		verify(channel, never()).sendMessageEmbeds(any(MessageEmbed.class), any(MessageEmbed[].class));
		ArgumentCaptor<Consumer<Message>> successCaptor = ArgumentCaptor.forClass(Consumer.class);
		ArgumentCaptor<Consumer<Throwable>> failureCaptor = ArgumentCaptor.forClass(Consumer.class);
		verify(editAction).queue(successCaptor.capture(), failureCaptor.capture());
		assertThatCode(() -> successCaptor.getValue().accept(mock(Message.class))).doesNotThrowAnyException();
		assertThatCode(() -> failureCaptor.getValue().accept(new RuntimeException("unknown message")))
			.doesNotThrowAnyException();
	}

	@Test
	@SuppressWarnings("unchecked")
	void announceSendsMessageAndSwallowsAsyncFailure() {
		BetEvent betEvent = event(CHANNEL_ID, MESSAGE_ID);
		when(events.findById(EVENT_ID)).thenReturn(Optional.of(betEvent));
		TextChannel channel = mock(TextChannel.class);
		MessageCreateAction action = mock(MessageCreateAction.class);
		when(jda.getTextChannelById(CHANNEL_ID)).thenReturn(channel);
		when(channel.sendMessage("Winners paid.")).thenReturn(action);

		announcer.announce(EVENT_ID, "Winners paid.");

		ArgumentCaptor<Consumer<Message>> successCaptor = ArgumentCaptor.forClass(Consumer.class);
		ArgumentCaptor<Consumer<Throwable>> failureCaptor = ArgumentCaptor.forClass(Consumer.class);
		verify(action).queue(successCaptor.capture(), failureCaptor.capture());
		assertThatCode(() -> successCaptor.getValue().accept(mock(Message.class))).doesNotThrowAnyException();
		assertThatCode(() -> failureCaptor.getValue().accept(new RuntimeException("forbidden")))
			.doesNotThrowAnyException();
	}

	@Test
	void refreshAndAnnounceSwallowSynchronousPermissionDeniedAndOverlongMessages() {
		BetEvent betEvent = event(CHANNEL_ID, null);
		when(events.findById(EVENT_ID)).thenReturn(Optional.of(betEvent));
		when(queries.toView(betEvent)).thenReturn(view());

		Guild guild = mock(Guild.class);
		when(guild.getIdLong()).thenReturn(GUILD_ID);
		TextChannel channel = mock(TextChannel.class);
		when(jda.getTextChannelById(CHANNEL_ID)).thenReturn(channel);
		RuntimeException embedsDenied =
			new InsufficientPermissionException(guild, Permission.MESSAGE_EMBED_LINKS);
		RuntimeException editDenied =
			new InsufficientPermissionException(guild, Permission.MESSAGE_SEND);
		when(channel.sendMessageEmbeds(any(MessageEmbed.class), any(MessageEmbed[].class)))
			.thenThrow(embedsDenied);
		when(channel.editMessageEmbedsById(anyLong(), any(MessageEmbed[].class)))
			.thenThrow(editDenied);
		when(channel.sendMessage(anyString()))
			.thenAnswer(invocation -> {
				String text = invocation.getArgument(0);
				if (text.length() > Message.MAX_CONTENT_LENGTH) {
					throw new IllegalArgumentException("Content > 2000");
				}
				throw embedsDenied;
			});

		assertThatCode(() -> announcer.refresh(EVENT_ID)).doesNotThrowAnyException();

		betEvent.setMessageId(MESSAGE_ID);
		assertThatCode(() -> announcer.refresh(EVENT_ID)).doesNotThrowAnyException();
		assertThatCode(() -> announcer.announce(EVENT_ID, "short text")).doesNotThrowAnyException();
		assertThatCode(() -> announcer.announce(EVENT_ID, "x".repeat(2500))).doesNotThrowAnyException();
	}
}
