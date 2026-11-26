/*
 * BotDealer - Copyright (C) 2026 Sebastián García - GPL-3.0 (see LICENSE).
 */
package souris.botdealer.service.discord;

import java.util.Optional;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.Consumer;

import net.dv8tion.jda.api.JDA;
import net.dv8tion.jda.api.Permission;
import net.dv8tion.jda.api.entities.Guild;
import net.dv8tion.jda.api.entities.Message;
import net.dv8tion.jda.api.entities.channel.concrete.TextChannel;
import net.dv8tion.jda.api.exceptions.InsufficientPermissionException;
import net.dv8tion.jda.api.requests.restaction.MessageCreateAction;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.beans.factory.ObjectProvider;
import souris.botdealer.i18n.I18nService;
import souris.botdealer.service.economy.GuildConfigService;
import souris.botdealer.service.music.MusicEvents;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

class MusicAnnouncerTest {

	private static final long GUILD_ID = 200L;
	private static final long CHANNEL_1 = 301L;
	private static final long CHANNEL_2 = 302L;

	private ObjectProvider<DiscordBotService> botProvider;
	private DiscordBotService botService;
	private JDA jda;
	private I18nService i18n;
	private GuildConfigService guildConfig;
	private UiEventBus uiEvents;
	private MusicAnnouncer announcer;

	@BeforeEach
	@SuppressWarnings("unchecked")
	void setUp() {
		botProvider = mock(ObjectProvider.class);
		botService = mock(DiscordBotService.class);
		jda = mock(JDA.class);
		i18n = new I18nService();
		guildConfig = mock(GuildConfigService.class);
		uiEvents = UiEventBus.inlineForTests();

		when(botProvider.getIfAvailable()).thenReturn(botService);
		when(botService.jda()).thenReturn(Optional.of(jda));
		when(guildConfig.locale(GUILD_ID)).thenReturn(I18nService.ENGLISH);

		announcer = new MusicAnnouncer(botProvider, i18n, guildConfig, uiEvents);
	}

	private TextChannel mockChannel(long channelId) {
		TextChannel channel = mock(TextChannel.class);
		MessageCreateAction action = mock(MessageCreateAction.class);
		when(jda.getTextChannelById(channelId)).thenReturn(channel);
		when(channel.sendMessage(anyString())).thenReturn(action);
		return channel;
	}

	@Test
	void ignoresEventsWithoutRememberedChannelOrJdaOrTextChannel() {
		uiEvents.publish(new MusicEvents.TrackStarted(GUILD_ID, "Song", "Artist", "url", 1000L, null));
		verifyNoInteractions(jda);

		announcer.rememberChannel(GUILD_ID, CHANNEL_1);
		when(botProvider.getIfAvailable()).thenReturn(null);
		uiEvents.publish(new MusicEvents.TrackStarted(GUILD_ID, "Song", "Artist", "url", 1000L, null));
		verifyNoInteractions(jda);

		when(botProvider.getIfAvailable()).thenReturn(botService);
		when(botService.jda()).thenReturn(Optional.empty());
		uiEvents.publish(new MusicEvents.TrackStarted(GUILD_ID, "Song", "Artist", "url", 1000L, null));
		verifyNoInteractions(jda);

		when(botService.jda()).thenReturn(Optional.of(jda));
		when(jda.getTextChannelById(CHANNEL_1)).thenReturn(null);
		uiEvents.publish(new MusicEvents.TrackStarted(GUILD_ID, "Song", "Artist", "url", 1000L, null));
		verify(jda).getTextChannelById(CHANNEL_1);
	}

	@Test
	void announcesTrackStartedInGuildLocaleToLatestRememberedChannel() {
		TextChannel first = mockChannel(CHANNEL_1);
		TextChannel second = mockChannel(CHANNEL_2);

		announcer.rememberChannel(GUILD_ID, CHANNEL_1);
		uiEvents.publish(new MusicEvents.TrackStarted(GUILD_ID, "Song A", "Artist A", "u", 1000L, null));
		verify(first).sendMessage(i18n.get(I18nService.ENGLISH, "music.announce.nowPlaying", "Song A", "Artist A"));

		when(guildConfig.locale(GUILD_ID)).thenReturn(I18nService.SPANISH);
		announcer.rememberChannel(GUILD_ID, CHANNEL_2);
		uiEvents.publish(new MusicEvents.TrackStarted(GUILD_ID, "Song B", "Artist B", "u", 1000L, null));
		verify(second).sendMessage(i18n.get(I18nService.SPANISH, "music.announce.nowPlaying", "Song B", "Artist B"));
		verify(first, never()).sendMessage(i18n.get(I18nService.SPANISH, "music.announce.nowPlaying", "Song B", "Artist B"));
	}

	@Test
	@SuppressWarnings("unchecked")
	void announcesPlaybackFailedWithAndWithoutDetailAndHandlesAsyncFailure() {
		TextChannel channel = mock(TextChannel.class);
		MessageCreateAction action = mock(MessageCreateAction.class);
		when(jda.getTextChannelById(CHANNEL_1)).thenReturn(channel);
		when(channel.sendMessage(anyString())).thenReturn(action);
		announcer.rememberChannel(GUILD_ID, CHANNEL_1);

		uiEvents.publish(new MusicEvents.PlaybackFailed(GUILD_ID, "music.error.notFound", "   "));
		verify(channel).sendMessage(i18n.get(I18nService.ENGLISH, "music.error.notFound"));

		uiEvents.publish(new MusicEvents.PlaybackFailed(GUILD_ID, "music.error.tooLong", "30"));
		verify(channel).sendMessage(i18n.get(I18nService.ENGLISH, "music.error.tooLong", "30"));

		ArgumentCaptor<Consumer<Throwable>> failureCaptor = ArgumentCaptor.forClass(Consumer.class);
		verify(action, times(2)).queue(any(), failureCaptor.capture());
		assertThatCode(() -> failureCaptor.getValue().accept(new RuntimeException("channel deleted")))
			.doesNotThrowAnyException();
	}

	@Test
	void ignoresUnrelatedUiEvents() {
		TextChannel channel = mockChannel(CHANNEL_1);
		announcer.rememberChannel(GUILD_ID, CHANNEL_1);

		uiEvents.publish(new MusicEvents.PlaybackStopped(GUILD_ID));
		uiEvents.publish(new UiEvents.EventChanged(1L));

		verifyNoInteractions(channel);
	}

	@Test
	void permissionDeniedDoesNotBreakOtherUiBusSubscribers() {
		Guild guild = mock(Guild.class);
		when(guild.getIdLong()).thenReturn(GUILD_ID);
		TextChannel channel = mock(TextChannel.class);
		when(jda.getTextChannelById(CHANNEL_1)).thenReturn(channel);
		RuntimeException denied = new InsufficientPermissionException(guild, Permission.MESSAGE_SEND);
		when(channel.sendMessage(anyString())).thenThrow(denied);
		announcer.rememberChannel(GUILD_ID, CHANNEL_1);

		AtomicBoolean laterListenerCalled = new AtomicBoolean(false);
		uiEvents.subscribe(e -> laterListenerCalled.set(true));

		assertThatCode(() -> uiEvents.publish(
			new MusicEvents.TrackStarted(GUILD_ID, "Song", "Artist", "u", 1000L, null)))
			.doesNotThrowAnyException();
		assertThat(laterListenerCalled).isTrue();
	}

	@Test
	void playbackFailedWithNullDetailStillSendsMessage() {
		TextChannel channel = mockChannel(CHANNEL_1);
		announcer.rememberChannel(GUILD_ID, CHANNEL_1);

		uiEvents.publish(new MusicEvents.PlaybackFailed(GUILD_ID, "music.error.notFound", null));

		verify(channel).sendMessage(i18n.get(I18nService.ENGLISH, "music.error.notFound"));
	}

	@Test
	void longTrackAnnouncementIsBoundedToDiscordMessageLimit() {
		TextChannel channel = mockChannel(CHANNEL_1);
		announcer.rememberChannel(GUILD_ID, CHANNEL_1);

		uiEvents.publish(new MusicEvents.TrackStarted(
			GUILD_ID, "T".repeat(1500), "A".repeat(1000), "https://youtu.be/x", 1000L, null));

		ArgumentCaptor<String> textCaptor = ArgumentCaptor.forClass(String.class);
		verify(channel).sendMessage(textCaptor.capture());
		assertThat(textCaptor.getValue().length()).isLessThanOrEqualTo(Message.MAX_CONTENT_LENGTH);
	}
}
