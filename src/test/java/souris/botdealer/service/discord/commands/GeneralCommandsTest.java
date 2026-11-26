/*
 * BotDealer - Copyright (C) 2026 Sebastián García - GPL-3.0 (see LICENSE).
 */
package souris.botdealer.service.discord.commands;

import net.dv8tion.jda.api.JDA;
import net.dv8tion.jda.api.entities.Guild;
import net.dv8tion.jda.api.entities.MessageEmbed;
import net.dv8tion.jda.api.events.interaction.command.SlashCommandInteractionEvent;
import net.dv8tion.jda.api.requests.restaction.interactions.ReplyCallbackAction;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import souris.botdealer.i18n.I18nService;
import souris.botdealer.service.discord.DiscordMessages;
import souris.botdealer.service.economy.GuildConfigService;
import souris.botdealer.ui.shell.MainShellController;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class GeneralCommandsTest {

	private static final long GUILD_ID = 700L;

	private I18nService i18n;
	private GuildConfigService guildConfig;
	private GeneralCommands commands;

	@BeforeEach
	void setUp() {
		i18n = new I18nService();
		guildConfig = mock(GuildConfigService.class);
		when(guildConfig.locale(GUILD_ID)).thenReturn(I18nService.ENGLISH);
		commands = new GeneralCommands(i18n, guildConfig);
	}

	private static SlashCommandInteractionEvent event(String subcommand, Guild guild) {
		SlashCommandInteractionEvent event = mock(SlashCommandInteractionEvent.class);
		ReplyCallbackAction action = mock(ReplyCallbackAction.class);
		when(event.getSubcommandName()).thenReturn(subcommand);
		when(event.getGuild()).thenReturn(guild);
		when(event.reply(anyString())).thenReturn(action);
		when(event.replyEmbeds(any(MessageEmbed.class), any(MessageEmbed[].class))).thenReturn(action);
		when(action.setEphemeral(true)).thenReturn(action);
		return event;
	}

	private static Guild guild() {
		Guild guild = mock(Guild.class);
		when(guild.getIdLong()).thenReturn(GUILD_ID);
		return guild;
	}

	@Test
	void pingRepliesWithGatewayLatencyLocalizedPerGuild() {
		when(guildConfig.locale(GUILD_ID)).thenReturn(I18nService.SPANISH);
		SlashCommandInteractionEvent event = event("ping", guild());
		JDA jda = mock(JDA.class);
		when(jda.getGatewayPing()).thenReturn(75L);
		when(event.getJDA()).thenReturn(jda);

		commands.handle(event);

		verify(event).reply(i18n.get(I18nService.SPANISH, DiscordMessages.REPLY_PING, 75L));
	}

	@Test
	void versionRepliesWithApplicationVersion() {
		SlashCommandInteractionEvent event = event("version", guild());

		commands.handle(event);

		verify(event).reply(i18n.get(I18nService.ENGLISH, DiscordMessages.REPLY_VERSION, MainShellController.version()));
	}

	@Test
	void helpRepliesWithLocalizedHelpEmbedAndSupportsDirectMessages() {
		when(guildConfig.locale(GUILD_ID)).thenReturn(I18nService.SPANISH);
		SlashCommandInteractionEvent spanishGuildEvent = event("help", guild());

		commands.handle(spanishGuildEvent);

		ArgumentCaptor<MessageEmbed> spanishEmbed = ArgumentCaptor.forClass(MessageEmbed.class);
		verify(spanishGuildEvent).replyEmbeds(spanishEmbed.capture(), any(MessageEmbed[].class));
		assertThat(spanishEmbed.getValue().getTitle())
			.isEqualTo(i18n.get(I18nService.SPANISH, DiscordMessages.REPLY_HELP_TITLE));

		SlashCommandInteractionEvent dmEvent = event(null, null);
		commands.handle(dmEvent);

		ArgumentCaptor<MessageEmbed> dmEmbed = ArgumentCaptor.forClass(MessageEmbed.class);
		verify(dmEvent).replyEmbeds(dmEmbed.capture(), any(MessageEmbed[].class));
		assertThat(dmEmbed.getValue().getTitle())
			.isEqualTo(i18n.get(i18n.getLocale(), DiscordMessages.REPLY_HELP_TITLE));
	}
}
