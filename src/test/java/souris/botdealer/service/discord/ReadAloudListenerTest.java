/*
 * BotDealer - Copyright (C) 2026 Sebastián García - GPL-3.0 (see LICENSE).
 */
package souris.botdealer.service.discord;

import net.dv8tion.jda.api.entities.Guild;
import net.dv8tion.jda.api.entities.GuildVoiceState;
import net.dv8tion.jda.api.entities.Member;
import net.dv8tion.jda.api.entities.Message;
import net.dv8tion.jda.api.entities.User;
import net.dv8tion.jda.api.entities.channel.unions.AudioChannelUnion;
import net.dv8tion.jda.api.entities.channel.unions.MessageChannelUnion;
import net.dv8tion.jda.api.events.message.MessageReceivedEvent;
import net.dv8tion.jda.api.managers.AudioManager;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import souris.botdealer.service.tts.TtsService;
import souris.botdealer.settings.AppSettingKey;
import souris.botdealer.settings.AppSettingsService;

import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

class ReadAloudListenerTest {

	private static final long GUILD_ID = 42L;
	private static final long VOICE_CHANNEL_ID = 777L;
	private static final long OTHER_CHANNEL_ID = 888L;

	private TtsService tts;
	private AppSettingsService settings;
	private ReadAloudListener listener;

	@BeforeEach
	void setUp() {
		tts = mock(TtsService.class);
		settings = mock(AppSettingsService.class);
		when(settings.getBoolean(AppSettingKey.TTS_READ_ALOUD)).thenReturn(true);
		listener = new ReadAloudListener(tts, settings);
	}

	private static MessageReceivedEvent baseEvent(boolean fromGuild, boolean isBot, String content,
			Long botChannelId, long messageChannelId, Member member) {
		MessageReceivedEvent event = mock(MessageReceivedEvent.class);
		User author = mock(User.class);
		Message message = mock(Message.class);
		Guild guild = mock(Guild.class);
		AudioManager audioManager = mock(AudioManager.class);
		MessageChannelUnion textChannel = mock(MessageChannelUnion.class);

		when(event.isFromGuild()).thenReturn(fromGuild);
		when(event.getAuthor()).thenReturn(author);
		when(author.isBot()).thenReturn(isBot);
		when(event.getMessage()).thenReturn(message);
		when(message.getContentRaw()).thenReturn(content);
		when(event.getGuild()).thenReturn(guild);
		when(guild.getIdLong()).thenReturn(GUILD_ID);
		when(guild.getAudioManager()).thenReturn(audioManager);

		if (botChannelId != null) {
			AudioChannelUnion botChannel = mock(AudioChannelUnion.class);
			when(botChannel.getIdLong()).thenReturn(botChannelId);
			when(audioManager.getConnectedChannel()).thenReturn(botChannel);
		} else {
			when(audioManager.getConnectedChannel()).thenReturn(null);
		}

		when(textChannel.getIdLong()).thenReturn(messageChannelId);
		when(event.getChannel()).thenReturn(textChannel);
		when(event.getMember()).thenReturn(member);
		return event;
	}

	private static Member memberInVoice(Long voiceChannelId) {
		Member member = mock(Member.class);
		if (voiceChannelId == null) {
			when(member.getVoiceState()).thenReturn(null);
			return member;
		}
		GuildVoiceState voiceState = mock(GuildVoiceState.class);
		AudioChannelUnion channel = mock(AudioChannelUnion.class);
		when(channel.getIdLong()).thenReturn(voiceChannelId);
		when(voiceState.getChannel()).thenReturn(channel);
		when(member.getVoiceState()).thenReturn(voiceState);
		return member;
	}

	@Test
	void ignoresBotAndSelfMessages() {
		Member member = memberInVoice(VOICE_CHANNEL_ID);
		MessageReceivedEvent event = baseEvent(true, true, "hello", VOICE_CHANNEL_ID, VOICE_CHANNEL_ID, member);

		listener.onMessageReceived(event);

		verifyNoInteractions(tts);
	}

	@Test
	void ignoresDirectMessagesOutsideGuilds() {
		Member member = memberInVoice(VOICE_CHANNEL_ID);
		MessageReceivedEvent event = baseEvent(false, false, "hello", VOICE_CHANNEL_ID, VOICE_CHANNEL_ID, member);

		listener.onMessageReceived(event);

		verifyNoInteractions(tts);
	}

	@Test
	void ignoresMessagesWhenReadAloudDisabled() {
		when(settings.getBoolean(AppSettingKey.TTS_READ_ALOUD)).thenReturn(false);
		Member member = memberInVoice(VOICE_CHANNEL_ID);
		MessageReceivedEvent event = baseEvent(true, false, "hello", VOICE_CHANNEL_ID, VOICE_CHANNEL_ID, member);

		listener.onMessageReceived(event);

		verifyNoInteractions(tts);
	}

	@ParameterizedTest
	@ValueSource(strings = {"", "   ", "/play song", "!skip"})
	void ignoresBlankAndCommandPrefixedMessages(String content) {
		Member member = memberInVoice(VOICE_CHANNEL_ID);
		MessageReceivedEvent event = baseEvent(true, false, content, VOICE_CHANNEL_ID, VOICE_CHANNEL_ID, member);

		listener.onMessageReceived(event);

		verifyNoInteractions(tts);
	}

	@Test
	void ignoresWhenBotIsNotConnectedToVoice() {
		Member member = memberInVoice(VOICE_CHANNEL_ID);
		MessageReceivedEvent event = baseEvent(true, false, "hello", null, VOICE_CHANNEL_ID, member);

		listener.onMessageReceived(event);

		verifyNoInteractions(tts);
	}

	@Test
	void ignoresMessagesInDifferentTextChannel() {
		Member member = memberInVoice(VOICE_CHANNEL_ID);
		MessageReceivedEvent event = baseEvent(true, false, "hello", VOICE_CHANNEL_ID, OTHER_CHANNEL_ID, member);

		listener.onMessageReceived(event);

		verifyNoInteractions(tts);
	}

	@Test
	void ignoresWhenMemberMissingVoiceStateOrInDifferentVoiceChannel() {
		listener.onMessageReceived(baseEvent(true, false, "hello", VOICE_CHANNEL_ID, VOICE_CHANNEL_ID, null));
		listener.onMessageReceived(baseEvent(true, false, "hello", VOICE_CHANNEL_ID, VOICE_CHANNEL_ID,
			memberInVoice(null)));

		Member memberNoChannel = mock(Member.class);
		GuildVoiceState emptyState = mock(GuildVoiceState.class);
		when(emptyState.getChannel()).thenReturn(null);
		when(memberNoChannel.getVoiceState()).thenReturn(emptyState);
		listener.onMessageReceived(baseEvent(true, false, "hello", VOICE_CHANNEL_ID, VOICE_CHANNEL_ID,
			memberNoChannel));

		listener.onMessageReceived(baseEvent(true, false, "hello", VOICE_CHANNEL_ID, VOICE_CHANNEL_ID,
			memberInVoice(OTHER_CHANNEL_ID)));

		verifyNoInteractions(tts);
	}

	@Test
	void speaksValidMessageAndForwardsLongMessagesToTtsService() {
		Member member = memberInVoice(VOICE_CHANNEL_ID);
		MessageReceivedEvent normal = baseEvent(true, false, "hola mundo", VOICE_CHANNEL_ID, VOICE_CHANNEL_ID, member);
		listener.onMessageReceived(normal);
		verify(tts).speak(GUILD_ID, "hola mundo");

		String longMessage = "palabra ".repeat(250);
		MessageReceivedEvent longEvent = baseEvent(true, false, longMessage, VOICE_CHANNEL_ID, VOICE_CHANNEL_ID,
			member);
		listener.onMessageReceived(longEvent);
		verify(tts).speak(GUILD_ID, longMessage);
	}
}
