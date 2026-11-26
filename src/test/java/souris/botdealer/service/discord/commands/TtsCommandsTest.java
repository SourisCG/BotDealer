/*
 * BotDealer - Copyright (C) 2026 Sebastián García - GPL-3.0 (see LICENSE).
 */
package souris.botdealer.service.discord.commands;

import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.Optional;

import net.dv8tion.jda.api.entities.Guild;
import net.dv8tion.jda.api.entities.GuildVoiceState;
import net.dv8tion.jda.api.entities.Member;
import net.dv8tion.jda.api.entities.channel.unions.AudioChannelUnion;
import net.dv8tion.jda.api.events.interaction.command.SlashCommandInteractionEvent;
import net.dv8tion.jda.api.interactions.commands.OptionMapping;
import net.dv8tion.jda.api.requests.restaction.interactions.ReplyCallbackAction;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import souris.botdealer.i18n.I18nService;
import souris.botdealer.service.discord.DiscordMessages;
import souris.botdealer.service.economy.GuildConfigService;
import souris.botdealer.service.music.MusicService;
import souris.botdealer.service.tts.TtsService;
import souris.botdealer.service.tts.VoiceDescriptor;
import souris.botdealer.service.tts.VoiceRegistry;
import souris.botdealer.settings.AppSettingKey;
import souris.botdealer.settings.AppSettingsService;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class TtsCommandsTest {

	private static final long GUILD_ID = 100L;
	private static final long VOICE_CHANNEL_ID = 500L;

	private I18nService i18n;
	private GuildConfigService guildConfig;
	private TtsService tts;
	private VoiceRegistry voices;
	private MusicService music;
	private AppSettingsService settings;
	private BotPermissions permissions;
	private TtsCommands commands;

	@BeforeEach
	void setUp() {
		i18n = new I18nService();
		guildConfig = mock(GuildConfigService.class);
		tts = mock(TtsService.class);
		voices = mock(VoiceRegistry.class);
		music = mock(MusicService.class);
		settings = mock(AppSettingsService.class);
		permissions = mock(BotPermissions.class);

		when(guildConfig.locale(GUILD_ID)).thenReturn(I18nService.ENGLISH);
		when(permissions.canManage(any())).thenReturn(true);
		commands = new TtsCommands(i18n, guildConfig, tts, voices, music, settings, permissions);
	}

	private static SlashCommandInteractionEvent event(String subcommand) {
		SlashCommandInteractionEvent event = mock(SlashCommandInteractionEvent.class);
		Guild guild = mock(Guild.class);
		ReplyCallbackAction action = mock(ReplyCallbackAction.class);
		when(guild.getIdLong()).thenReturn(GUILD_ID);
		when(event.getGuild()).thenReturn(guild);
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

	private static VoiceDescriptor voice(String id, String languageLabel) {
		return new VoiceDescriptor(id, id, "en_US", languageLabel, Path.of(id + ".onnx"),
			Path.of(id + ".onnx.json"), 22050, Map.of(), 1024L);
	}

	@Test
	void nonManagersCannotChangeGlobalVoiceOrReadAloud() {
		when(permissions.canManage(any())).thenReturn(false);

		for (String subcommand : List.of("on", "off", "voice")) {
			SlashCommandInteractionEvent event = event(subcommand);
			commands.handle(event);
			verify(event).reply(i18n.get(I18nService.ENGLISH, DiscordMessages.ERROR_NOT_ADMIN));
		}

		verify(settings, never()).set(any(), anyString());
	}

	@Test
	void sayDelegatesTextToTtsServiceAndReplies() {
		SlashCommandInteractionEvent event = event("say");
		stubStringOption(event, "text", "Hola amigos");

		commands.handle(event);

		verify(event).reply(i18n.get(I18nService.ENGLISH, DiscordMessages.REPLY_TTS_SAY));
		verify(tts).speak(GUILD_ID, "Hola amigos");
	}

	@Test
	void joinRejectsMissingMemberVoiceStateOrChannel() {
		SlashCommandInteractionEvent noMember = event("join");
		when(noMember.getMember()).thenReturn(null);
		commands.handle(noMember);
		verify(noMember).reply(i18n.get(I18nService.ENGLISH, "tts.error.joinVoiceFirst"));

		SlashCommandInteractionEvent noVoiceState = event("join");
		Member memberNoState = mock(Member.class);
		when(memberNoState.getVoiceState()).thenReturn(null);
		when(noVoiceState.getMember()).thenReturn(memberNoState);
		commands.handle(noVoiceState);
		verify(noVoiceState).reply(i18n.get(I18nService.ENGLISH, "tts.error.joinVoiceFirst"));

		SlashCommandInteractionEvent noChannel = event("join");
		Member memberNoChannel = mock(Member.class);
		GuildVoiceState state = mock(GuildVoiceState.class);
		when(state.getChannel()).thenReturn(null);
		when(memberNoChannel.getVoiceState()).thenReturn(state);
		when(noChannel.getMember()).thenReturn(memberNoChannel);
		commands.handle(noChannel);
		verify(noChannel).reply(i18n.get(I18nService.ENGLISH, "tts.error.joinVoiceFirst"));

		verify(music, never()).join(anyLong(), anyLong());
	}

	@Test
	void joinAndLeaveInteractWithMusicService() {
		when(guildConfig.locale(GUILD_ID)).thenReturn(I18nService.SPANISH);
		SlashCommandInteractionEvent join = event("join");
		Member member = mock(Member.class);
		GuildVoiceState state = mock(GuildVoiceState.class);
		AudioChannelUnion channel = mock(AudioChannelUnion.class);
		when(channel.getIdLong()).thenReturn(VOICE_CHANNEL_ID);
		when(channel.getName()).thenReturn("General");
		when(state.getChannel()).thenReturn(channel);
		when(member.getVoiceState()).thenReturn(state);
		when(join.getMember()).thenReturn(member);

		commands.handle(join);

		verify(music).join(GUILD_ID, VOICE_CHANNEL_ID);
		verify(join).reply(i18n.get(I18nService.SPANISH, "tts.reply.joined", "General"));

		SlashCommandInteractionEvent leave = event("leave");
		commands.handle(leave);
		verify(music).leave(GUILD_ID);
		verify(leave).reply(i18n.get(I18nService.SPANISH, "tts.reply.left"));
	}

	@Test
	void voiceListsVoicesRejectsUnknownAndPersistsStrippedValidVoice() {
		when(voices.voices()).thenReturn(List.of(voice("en_US-amy-medium", "English")));
		SlashCommandInteractionEvent listEvent = event("voice");
		commands.handle(listEvent);

		ArgumentCaptor<String> listCaptor = ArgumentCaptor.forClass(String.class);
		verify(listEvent).reply(listCaptor.capture());
		assertThat(listCaptor.getValue()).contains("en_US-amy-medium").contains("English");

		SlashCommandInteractionEvent unknown = event("voice");
		stubStringOption(unknown, "name", "missing-voice");
		when(voices.find("missing-voice")).thenReturn(Optional.empty());
		commands.handle(unknown);
		verify(unknown).reply(i18n.get(I18nService.ENGLISH, "tts.error.unknownVoice", "missing-voice"));
		verify(settings, never()).set(any(), anyString());

		SlashCommandInteractionEvent valid = event("voice");
		stubStringOption(valid, "name", "  en_US-amy-medium  ");
		when(voices.find("en_US-amy-medium")).thenReturn(Optional.of(voice("en_US-amy-medium", "English")));
		commands.handle(valid);
		verify(settings).set(AppSettingKey.TTS_VOICE, "en_US-amy-medium");
		verify(valid).reply(i18n.get(I18nService.ENGLISH, "tts.reply.voiceSet", "en_US-amy-medium"));
	}

	@Test
	void onOffAndStatusToggleSettingAndFormatLocalizedStatus() {
		when(guildConfig.locale(GUILD_ID)).thenReturn(I18nService.SPANISH);

		SlashCommandInteractionEvent on = event("on");
		commands.handle(on);
		verify(settings).set(AppSettingKey.TTS_READ_ALOUD, "true");
		verify(on).reply(i18n.get(I18nService.SPANISH, "tts.reply.readAloudOn"));

		SlashCommandInteractionEvent off = event("off");
		commands.handle(off);
		verify(settings).set(AppSettingKey.TTS_READ_ALOUD, "false");
		verify(off).reply(i18n.get(I18nService.SPANISH, "tts.reply.readAloudOff"));

		when(tts.voiceFor(GUILD_ID)).thenReturn(Optional.empty());
		when(tts.isReady()).thenReturn(false);
		when(settings.getBoolean(AppSettingKey.TTS_READ_ALOUD)).thenReturn(false);
		SlashCommandInteractionEvent status = event("status");
		commands.handle(status);
		verify(status).reply(i18n.get(I18nService.SPANISH, "tts.reply.status",
			i18n.get(I18nService.SPANISH, "tts.reply.notReady"),
			"-",
			i18n.get(I18nService.SPANISH, "common.off")));
	}
}
