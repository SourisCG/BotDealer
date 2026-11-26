/*
 * BotDealer - Copyright (C) 2026 Sebastián García - GPL-3.0 (see LICENSE).
 */
package souris.botdealer.service.discord.commands;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.Optional;

import net.dv8tion.jda.api.entities.Guild;
import net.dv8tion.jda.api.entities.User;
import net.dv8tion.jda.api.events.interaction.command.SlashCommandInteractionEvent;
import net.dv8tion.jda.api.interactions.commands.OptionMapping;
import net.dv8tion.jda.api.requests.restaction.interactions.ReplyCallbackAction;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import souris.botdealer.domain.Wallet;
import souris.botdealer.i18n.I18nService;
import souris.botdealer.service.discord.DiscordMessages;
import souris.botdealer.service.discord.UiEventBus;
import souris.botdealer.service.discord.UiEvents;
import souris.botdealer.service.economy.DailyRewardService;
import souris.botdealer.service.economy.GuildConfigService;
import souris.botdealer.service.economy.WalletService;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

class EconomyCommandsTest {

	private static final long GUILD_ID = 10L;
	private static final long USER_ID = 20L;
	private static final long OTHER_ID = 30L;

	private I18nService i18n;
	private GuildConfigService guildConfig;
	private WalletService wallets;
	private DailyRewardService daily;
	private UiEventBus uiEvents;
	private EconomyCommands commands;

	@BeforeEach
	void setUp() {
		i18n = new I18nService();
		guildConfig = mock(GuildConfigService.class);
		wallets = mock(WalletService.class);
		daily = mock(DailyRewardService.class);
		uiEvents = mock(UiEventBus.class);

		when(guildConfig.locale(GUILD_ID)).thenReturn(I18nService.ENGLISH);
		when(guildConfig.currencyPlural(GUILD_ID)).thenReturn("chorizos");
		when(guildConfig.currencySymbol(GUILD_ID)).thenReturn("$");

		commands = new EconomyCommands(i18n, guildConfig, wallets, daily, uiEvents);
	}

	private static User user(long id, String name) {
		User user = mock(User.class);
		when(user.getIdLong()).thenReturn(id);
		when(user.getEffectiveName()).thenReturn(name);
		return user;
	}

	private static SlashCommandInteractionEvent event(String subcommand, User caller, User target) {
		SlashCommandInteractionEvent event = mock(SlashCommandInteractionEvent.class);
		Guild guild = mock(Guild.class);
		ReplyCallbackAction action = mock(ReplyCallbackAction.class);
		when(guild.getIdLong()).thenReturn(GUILD_ID);
		when(event.getGuild()).thenReturn(guild);
		when(event.getSubcommandName()).thenReturn(subcommand);
		when(event.getUser()).thenReturn(caller);
		when(event.reply(anyString())).thenReturn(action);
		when(action.setEphemeral(true)).thenReturn(action);
		if (target != null) {
			OptionMapping mapping = mock(OptionMapping.class);
			when(mapping.getAsUser()).thenReturn(target);
			when(event.getOption("user")).thenReturn(mapping);
		}
		return event;
	}

	private static Wallet wallet(long userId, String balance) {
		Wallet wallet = new Wallet();
		wallet.setGuildId(GUILD_ID);
		wallet.setUserId(userId);
		wallet.setBalance(new BigDecimal(balance));
		return wallet;
	}

	@Test
	void selfBalanceCreatesOrLoadsWalletAndLocalizesPerGuild() {
		when(guildConfig.locale(GUILD_ID)).thenReturn(I18nService.SPANISH);
		when(guildConfig.currencyPlural(GUILD_ID)).thenReturn("pesos");
		when(guildConfig.currencySymbol(GUILD_ID)).thenReturn("$");
		User alice = user(USER_ID, "Alice");
		when(wallets.getOrCreate(GUILD_ID, USER_ID, "Alice")).thenReturn(wallet(USER_ID, "125.50"));

		SlashCommandInteractionEvent event = event("balance", alice, null);
		commands.handle(event);

		verify(event).reply(i18n.get(I18nService.SPANISH, DiscordMessages.REPLY_BALANCE, "$ 125.50", "pesos"));
		verifyNoInteractions(uiEvents);
	}

	@Test
	void selfBalanceWithExplicitSelfOptionUsesSelfMessage() {
		User alice = user(USER_ID, "Alice");
		when(wallets.getOrCreate(GUILD_ID, USER_ID, "Alice")).thenReturn(wallet(USER_ID, "100.00"));

		SlashCommandInteractionEvent event = event("balance", alice, alice);
		commands.handle(event);

		verify(event).reply(i18n.get(I18nService.ENGLISH, DiscordMessages.REPLY_BALANCE, "$ 100.00", "chorizos"));
	}

	@Test
	void otherBalanceDoesNotCreateMissingWalletAndDefaultsToZero() {
		User alice = user(USER_ID, "Alice");
		User bob = user(OTHER_ID, "Bob");
		when(wallets.find(GUILD_ID, OTHER_ID)).thenReturn(Optional.empty());

		SlashCommandInteractionEvent event = event("balance", alice, bob);
		commands.handle(event);

		verify(wallets, never()).getOrCreate(GUILD_ID, OTHER_ID, "Bob");
		verify(event).reply(
			i18n.get(I18nService.ENGLISH, DiscordMessages.REPLY_BALANCE_OTHER, "Bob", "$ 0.00", "chorizos"));
	}

	@Test
	void otherBalanceDisplaysExistingBalance() {
		User alice = user(USER_ID, "Alice");
		User bob = user(OTHER_ID, "Bob");
		when(wallets.find(GUILD_ID, OTHER_ID)).thenReturn(Optional.of(wallet(OTHER_ID, "42.345")));

		SlashCommandInteractionEvent event = event("balance", alice, bob);
		commands.handle(event);

		verify(event).reply(
			i18n.get(I18nService.ENGLISH, DiscordMessages.REPLY_BALANCE_OTHER, "Bob", "$ 42.35", "chorizos"));
	}

	@Test
	void dailyClaimedRepliesAndPublishesEconomyChanged() {
		User alice = user(USER_ID, "Alice");
		when(daily.claim(GUILD_ID, USER_ID, "Alice")).thenReturn(new DailyRewardService.ClaimResult(
			DailyRewardService.ClaimResult.Status.CLAIMED, new BigDecimal("25"), new BigDecimal("125.00"),
			Instant.now().plusSeconds(3600)));

		SlashCommandInteractionEvent event = event("daily", alice, null);
		commands.handle(event);

		verify(event).reply(i18n.get(I18nService.ENGLISH, DiscordMessages.REPLY_DAILY_CLAIMED, "$ 25.00", "$ 125.00"));
		verify(uiEvents).publish(new UiEvents.EconomyChanged(GUILD_ID));
	}

	@Test
	void dailyOnCooldownOrDisabledDoesNotPublishEconomyChanged() {
		User alice = user(USER_ID, "Alice");
		Instant next = Instant.ofEpochSecond(1_800_000_000L);
		when(daily.claim(GUILD_ID, USER_ID, "Alice")).thenReturn(new DailyRewardService.ClaimResult(
			DailyRewardService.ClaimResult.Status.ON_COOLDOWN, new BigDecimal("25"), new BigDecimal("100.00"),
			next));

		SlashCommandInteractionEvent cooldownEvent = event("daily", alice, null);
		commands.handle(cooldownEvent);
		verify(cooldownEvent).reply(i18n.get(I18nService.ENGLISH, DiscordMessages.REPLY_DAILY_COOLDOWN,
			"<t:1800000000:R>"));
		verify(uiEvents, never()).publish(any());

		when(daily.claim(GUILD_ID, USER_ID, "Alice")).thenReturn(new DailyRewardService.ClaimResult(
			DailyRewardService.ClaimResult.Status.DISABLED, BigDecimal.ZERO, new BigDecimal("100.00"), null));

		SlashCommandInteractionEvent disabledEvent = event("daily", alice, null);
		commands.handle(disabledEvent);
		verify(disabledEvent).reply(i18n.get(I18nService.ENGLISH, DiscordMessages.REPLY_DAILY_DISABLED));
		verify(uiEvents, never()).publish(any());
	}
}
