/*
 * BotDealer - Copyright (C) 2026 Sebastián García - GPL-3.0 (see LICENSE).
 */
package souris.botdealer.service.discord.commands;

import java.util.List;
import java.util.Optional;

import com.sedmelluq.discord.lavaplayer.track.AudioTrack;
import com.sedmelluq.discord.lavaplayer.track.AudioTrackInfo;
import net.dv8tion.jda.api.entities.Guild;
import net.dv8tion.jda.api.entities.MessageEmbed;
import net.dv8tion.jda.api.entities.User;
import net.dv8tion.jda.api.entities.channel.unions.MessageChannelUnion;
import net.dv8tion.jda.api.events.interaction.command.SlashCommandInteractionEvent;
import net.dv8tion.jda.api.interactions.commands.OptionMapping;
import net.dv8tion.jda.api.requests.restaction.interactions.ReplyCallbackAction;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.mockito.ArgumentCaptor;
import souris.botdealer.i18n.I18nService;
import souris.botdealer.service.discord.DiscordMessages;
import souris.botdealer.service.discord.MusicAnnouncer;
import souris.botdealer.service.economy.GuildConfigService;
import souris.botdealer.service.music.MusicService;
import souris.botdealer.service.music.RepeatMode;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class MusicCommandsTest {

	private static final long GUILD_ID = 100L;
	private static final long USER_ID = 200L;
	private static final long CHANNEL_ID = 300L;

	private I18nService i18n;
	private GuildConfigService guildConfig;
	private MusicService music;
	private MusicAnnouncer announcer;
	private MusicCommands commands;

	@BeforeEach
	void setUp() {
		i18n = new I18nService();
		guildConfig = mock(GuildConfigService.class);
		music = mock(MusicService.class);
		announcer = mock(MusicAnnouncer.class);

		when(guildConfig.locale(GUILD_ID)).thenReturn(I18nService.ENGLISH);
		when(music.canControl(GUILD_ID, USER_ID)).thenReturn(true);

		commands = new MusicCommands(i18n, guildConfig, music, announcer);
	}

	private static SlashCommandInteractionEvent event(String commandName) {
		SlashCommandInteractionEvent event = mock(SlashCommandInteractionEvent.class);
		Guild guild = mock(Guild.class);
		User user = mock(User.class);
		MessageChannelUnion channel = mock(MessageChannelUnion.class);
		ReplyCallbackAction action = mock(ReplyCallbackAction.class);

		when(guild.getIdLong()).thenReturn(GUILD_ID);
		when(user.getIdLong()).thenReturn(USER_ID);
		when(channel.getIdLong()).thenReturn(CHANNEL_ID);
		when(event.getName()).thenReturn(commandName);
		when(event.getGuild()).thenReturn(guild);
		when(event.getUser()).thenReturn(user);
		when(event.getChannel()).thenReturn(channel);
		when(event.reply(anyString())).thenReturn(action);
		when(event.replyEmbeds(any(MessageEmbed.class), any(MessageEmbed[].class))).thenReturn(action);
		when(action.setEphemeral(true)).thenReturn(action);
		return event;
	}

	private static void stubStringOption(SlashCommandInteractionEvent event, String name, String value) {
		OptionMapping mapping = mock(OptionMapping.class);
		when(mapping.getAsString()).thenReturn(value);
		when(event.getOption(name)).thenReturn(mapping);
	}

	private static void stubIntOption(SlashCommandInteractionEvent event, String name, int value) {
		OptionMapping mapping = mock(OptionMapping.class);
		when(mapping.getAsInt()).thenReturn(value);
		when(event.getOption(name)).thenReturn(mapping);
	}

	private static AudioTrack track(String title, long durationMs) {
		AudioTrack track = mock(AudioTrack.class);
		when(track.getInfo()).thenReturn(new AudioTrackInfo(title, "Artist", durationMs, "id", false,
			"https://youtu.be/x", null, null));
		when(track.getDuration()).thenReturn(durationMs);
		when(track.getPosition()).thenReturn(durationMs / 2);
		return track;
	}

	@Test
	void playRemembersChannelRepliesSearchingAndDelegatesToMusicService() {
		when(guildConfig.locale(GUILD_ID)).thenReturn(I18nService.SPANISH);
		SlashCommandInteractionEvent event = event("play");
		stubStringOption(event, "query", "never gonna give you up");

		commands.handle(event);

		verify(announcer).rememberChannel(GUILD_ID, CHANNEL_ID);
		verify(event).reply(i18n.get(I18nService.SPANISH, DiscordMessages.REPLY_SEARCHING));
		verify(music).play(GUILD_ID, USER_ID, "never gonna give you up");
	}

	@ParameterizedTest
	@ValueSource(strings = {"pause", "resume", "skip", "stop", "volume", "loop", "shuffle", "disconnect"})
	void controlCommandsDenyUsersNotAllowedToControlPlayback(String commandName) {
		when(guildConfig.locale(GUILD_ID)).thenReturn(I18nService.SPANISH);
		when(music.canControl(GUILD_ID, USER_ID)).thenReturn(false);
		SlashCommandInteractionEvent event = event(commandName);
		stubIntOption(event, "level", 50);

		commands.handle(event);

		verify(event).reply(i18n.get(I18nService.SPANISH, "music.error.notAllowed"));
		verify(music, never()).pause(anyLong());
		verify(music, never()).resume(anyLong());
		verify(music, never()).skip(anyLong());
		verify(music, never()).stop(anyLong());
		verify(music, never()).setVolume(anyLong(), anyInt());
		verify(music, never()).cycleRepeat(anyLong());
		verify(music, never()).toggleShuffle(anyLong());
		verify(music, never()).leave(anyLong());
	}

	@Test
	void pauseResumeSkipStopDisconnectHandleActiveAndIdleStates() {
		when(music.pause(GUILD_ID)).thenReturn(true, false);
		SlashCommandInteractionEvent pause1 = event("pause");
		commands.handle(pause1);
		verify(pause1).reply(i18n.get(I18nService.ENGLISH, "music.reply.paused"));
		SlashCommandInteractionEvent pause2 = event("pause");
		commands.handle(pause2);
		verify(pause2).reply(i18n.get(I18nService.ENGLISH, "music.reply.nothingPlaying"));

		when(music.resume(GUILD_ID)).thenReturn(true, false);
		SlashCommandInteractionEvent resume1 = event("resume");
		commands.handle(resume1);
		verify(resume1).reply(i18n.get(I18nService.ENGLISH, "music.reply.resumed"));
		SlashCommandInteractionEvent resume2 = event("resume");
		commands.handle(resume2);
		verify(resume2).reply(i18n.get(I18nService.ENGLISH, "music.reply.nothingPaused"));

		when(music.skip(GUILD_ID)).thenReturn(true, false);
		SlashCommandInteractionEvent skip1 = event("skip");
		commands.handle(skip1);
		verify(skip1).reply(i18n.get(I18nService.ENGLISH, "music.reply.skipped"));
		SlashCommandInteractionEvent skip2 = event("skip");
		commands.handle(skip2);
		verify(skip2).reply(i18n.get(I18nService.ENGLISH, "music.reply.nothingPlaying"));

		SlashCommandInteractionEvent stop = event("stop");
		commands.handle(stop);
		verify(music).stop(GUILD_ID);
		verify(stop).reply(i18n.get(I18nService.ENGLISH, "music.reply.stopped"));

		SlashCommandInteractionEvent disconnect = event("disconnect");
		commands.handle(disconnect);
		verify(music).leave(GUILD_ID);
		verify(disconnect).reply(i18n.get(I18nService.ENGLISH, "music.reply.disconnected"));
	}

	@Test
	void volumeLoopAndShuffleUpdatePlaybackModes() {
		SlashCommandInteractionEvent volumeEvent = event("volume");
		stubIntOption(volumeEvent, "level", 75);
		commands.handle(volumeEvent);
		verify(music).setVolume(GUILD_ID, 75);
		verify(volumeEvent).reply(i18n.get(I18nService.ENGLISH, "music.reply.volumeSet", 75));

		when(music.cycleRepeat(GUILD_ID)).thenReturn(RepeatMode.TRACK);
		SlashCommandInteractionEvent cycleLoop = event("loop");
		commands.handle(cycleLoop);
		verify(cycleLoop).reply(i18n.get(I18nService.ENGLISH, "music.reply.repeatSet",
			i18n.get(I18nService.ENGLISH, RepeatMode.TRACK.labelKey())));

		when(music.repeat(GUILD_ID)).thenReturn(RepeatMode.OFF, RepeatMode.QUEUE);
		when(music.cycleRepeat(GUILD_ID)).thenReturn(RepeatMode.QUEUE);
		SlashCommandInteractionEvent explicitLoop = event("loop");
		stubStringOption(explicitLoop, "mode", "QUEUE");
		commands.handle(explicitLoop);
		verify(explicitLoop).reply(i18n.get(I18nService.ENGLISH, "music.reply.repeatSet",
			i18n.get(I18nService.ENGLISH, RepeatMode.QUEUE.labelKey())));

		when(music.toggleShuffle(GUILD_ID)).thenReturn(true, false);
		SlashCommandInteractionEvent shuffleOn = event("shuffle");
		commands.handle(shuffleOn);
		verify(shuffleOn).reply(i18n.get(I18nService.ENGLISH, "music.reply.shuffleOn"));
		SlashCommandInteractionEvent shuffleOff = event("shuffle");
		commands.handle(shuffleOff);
		verify(shuffleOff).reply(i18n.get(I18nService.ENGLISH, "music.reply.shuffleOff"));
	}

	@Test
	void queueAndNowPlayingDoNotRequireControlPermission() {
		when(music.canControl(GUILD_ID, USER_ID)).thenReturn(false);

		when(music.queue(GUILD_ID)).thenReturn(List.of());
		SlashCommandInteractionEvent emptyQueue = event("queue");
		commands.handle(emptyQueue);
		verify(emptyQueue).reply(i18n.get(I18nService.ENGLISH, "music.reply.queueEmpty"));

		List<AudioTrack> oneQueuedTrack = List.of(track("First Song", 125_000L));
		when(music.queue(GUILD_ID)).thenReturn(oneQueuedTrack);
		SlashCommandInteractionEvent nonEmptyQueue = event("queue");
		commands.handle(nonEmptyQueue);
		ArgumentCaptor<String> queueText = ArgumentCaptor.forClass(String.class);
		verify(nonEmptyQueue).reply(queueText.capture());
		assertThat(queueText.getValue()).contains("First Song").contains("2:05");

		when(music.nowPlaying(GUILD_ID)).thenReturn(Optional.empty());
		SlashCommandInteractionEvent idleNp = event("nowplaying");
		commands.handle(idleNp);
		verify(idleNp).reply(i18n.get(I18nService.ENGLISH, "music.reply.nothingPlaying"));

		AudioTrack activeTrack = track("Active Song", 180_000L);
		when(music.nowPlaying(GUILD_ID)).thenReturn(Optional.of(activeTrack));
		when(music.isPaused(GUILD_ID)).thenReturn(false);
		when(music.volume(GUILD_ID)).thenReturn(100);
		when(music.repeat(GUILD_ID)).thenReturn(RepeatMode.OFF);
		when(music.queue(GUILD_ID)).thenReturn(List.of());
		SlashCommandInteractionEvent activeNp = event("nowplaying");
		commands.handle(activeNp);
		ArgumentCaptor<MessageEmbed> npEmbed = ArgumentCaptor.forClass(MessageEmbed.class);
		verify(activeNp).replyEmbeds(npEmbed.capture(), any(MessageEmbed[].class));
		assertThat(npEmbed.getValue().getDescription()).contains("Active Song");
	}

	@Test
	void unknownMusicCommandNameRepliesGenericError() {
		SlashCommandInteractionEvent event = event("unknownmusic");

		commands.handle(event);

		verify(event).reply(i18n.get(I18nService.ENGLISH, DiscordMessages.ERROR_GENERIC));
	}
}
