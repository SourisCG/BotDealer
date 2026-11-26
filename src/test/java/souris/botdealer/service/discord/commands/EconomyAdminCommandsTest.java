/*
 * BotDealer - Copyright (C) 2026 Sebastián García - GPL-3.0 (see LICENSE).
 */
package souris.botdealer.service.discord.commands;

import java.math.BigDecimal;

import net.dv8tion.jda.api.entities.Guild;
import net.dv8tion.jda.api.entities.User;
import net.dv8tion.jda.api.events.interaction.command.SlashCommandInteractionEvent;
import net.dv8tion.jda.api.interactions.commands.OptionMapping;
import net.dv8tion.jda.api.requests.restaction.interactions.ReplyCallbackAction;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import souris.botdealer.domain.LedgerReason;
import souris.botdealer.domain.Wallet;
import souris.botdealer.i18n.I18nService;
import souris.botdealer.service.betting.BetValidationException;
import souris.botdealer.service.discord.DiscordMessages;
import souris.botdealer.service.discord.UiEventBus;
import souris.botdealer.service.discord.UiEvents;
import souris.botdealer.service.economy.GuildConfigService;
import souris.botdealer.service.economy.InsufficientFundsException;
import souris.botdealer.service.economy.WalletService;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

class EconomyAdminCommandsTest {

	private static final long GUILD_ID = 10L;
	private static final long ADMIN_ID = 1L;
	private static final long TARGET_ID = 2L;

	private I18nService i18n;
	private GuildConfigService guildConfig;
	private WalletService wallets;
	private BotPermissions permissions;
	private UiEventBus uiEvents;
	private EconomyAdminCommands commands;

	@BeforeEach
	void setUp() {
		i18n = new I18nService();
		guildConfig = mock(GuildConfigService.class);
		wallets = mock(WalletService.class);
		permissions = mock(BotPermissions.class);
		uiEvents = mock(UiEventBus.class);

		when(guildConfig.locale(GUILD_ID)).thenReturn(I18nService.ENGLISH);
		when(guildConfig.currencySymbol(GUILD_ID)).thenReturn("$");
		when(permissions.canManage(any())).thenReturn(true);

		commands = new EconomyAdminCommands(i18n, guildConfig, wallets, permissions, uiEvents);
	}

	private static User user(long id, String name) {
		User user = mock(User.class);
		when(user.getIdLong()).thenReturn(id);
		when(user.getEffectiveName()).thenReturn(name);
		return user;
	}

	private static SlashCommandInteractionEvent event(String subcommand, User target, double amount) {
		SlashCommandInteractionEvent event = mock(SlashCommandInteractionEvent.class);
		Guild guild = mock(Guild.class);
		ReplyCallbackAction action = mock(ReplyCallbackAction.class);
		OptionMapping userOption = mock(OptionMapping.class);
		OptionMapping amountOption = mock(OptionMapping.class);

		User admin = user(ADMIN_ID, "Admin");
		when(guild.getIdLong()).thenReturn(GUILD_ID);
		when(event.getGuild()).thenReturn(guild);
		when(event.getSubcommandName()).thenReturn(subcommand);
		when(event.getUser()).thenReturn(admin);
		when(userOption.getAsUser()).thenReturn(target);
		when(amountOption.getAsDouble()).thenReturn(amount);
		when(event.getOption("user")).thenReturn(userOption);
		when(event.getOption("amount")).thenReturn(amountOption);
		when(event.reply(anyString())).thenReturn(action);
		when(action.setEphemeral(true)).thenReturn(action);
		return event;
	}

	private static Wallet wallet(String balance) {
		Wallet wallet = new Wallet();
		wallet.setGuildId(GUILD_ID);
		wallet.setUserId(TARGET_ID);
		wallet.setBalance(new BigDecimal(balance));
		return wallet;
	}

	@Test
	void nonAdminCannotRunAnyEconomyAdminCommand() {
		when(guildConfig.locale(GUILD_ID)).thenReturn(I18nService.SPANISH);
		when(permissions.canManage(any())).thenReturn(false);
		SlashCommandInteractionEvent event = event("give", user(TARGET_ID, "Bob"), 50.0);

		commands.handle(event);

		verify(event).reply(i18n.get(I18nService.SPANISH, DiscordMessages.ERROR_NOT_ADMIN));
		verifyNoInteractions(wallets, uiEvents);
	}

	@Test
	void giveDepositsAndPublishesEconomyChanged() {
		User bob = user(TARGET_ID, "Bob");
		when(wallets.deposit(GUILD_ID, TARGET_ID, "Bob", BigDecimal.valueOf(50.0),
			LedgerReason.ADMIN_GRANT, null, ADMIN_ID)).thenReturn(wallet("150.00"));
		SlashCommandInteractionEvent event = event("give", bob, 50.0);

		commands.handle(event);

		verify(event).reply(i18n.get(I18nService.ENGLISH, DiscordMessages.REPLY_ECONOMY_GIVEN,
			"Bob", "$ 50.00", "$ 150.00"));
		verify(uiEvents).publish(new UiEvents.EconomyChanged(GUILD_ID));
	}

	@Test
	void removeWithdrawsAndPropagatesInsufficientFundsOrInvalidAmount() {
		User bob = user(TARGET_ID, "Bob");
		when(wallets.withdraw(GUILD_ID, TARGET_ID, "Bob", BigDecimal.valueOf(25.0),
			LedgerReason.ADMIN_REMOVE, null, ADMIN_ID)).thenReturn(wallet("75.00"));
		SlashCommandInteractionEvent okEvent = event("remove", bob, 25.0);

		commands.handle(okEvent);
		verify(okEvent).reply(i18n.get(I18nService.ENGLISH, DiscordMessages.REPLY_ECONOMY_REMOVED,
			"Bob", "$ 25.00", "$ 75.00"));

		when(wallets.withdraw(GUILD_ID, TARGET_ID, "Bob", BigDecimal.valueOf(500.0),
			LedgerReason.ADMIN_REMOVE, null, ADMIN_ID))
			.thenThrow(new InsufficientFundsException("75.00", "500.00"));
		assertThatThrownBy(() -> commands.handle(event("remove", bob, 500.0)))
			.isInstanceOf(InsufficientFundsException.class);

		when(wallets.withdraw(GUILD_ID, TARGET_ID, "Bob", BigDecimal.valueOf(0.0),
			LedgerReason.ADMIN_REMOVE, null, ADMIN_ID))
			.thenThrow(new IllegalArgumentException("Debit amount must be positive"));
		assertThatThrownBy(() -> commands.handle(event("remove", bob, 0.0)))
			.isInstanceOf(IllegalArgumentException.class);
	}

	@Test
	void setAdjustsDeltaUpAndDownAndPublishesEconomyChanged() {
		User bob = user(TARGET_ID, "Bob");
		when(wallets.getOrCreate(GUILD_ID, TARGET_ID, "Bob")).thenReturn(wallet("100.00"));
		when(wallets.adjust(GUILD_ID, TARGET_ID, "Bob", new BigDecimal("50.00"), ADMIN_ID))
			.thenReturn(wallet("150.00"));

		SlashCommandInteractionEvent upEvent = event("set", bob, 150.0);
		commands.handle(upEvent);

		verify(upEvent).reply(i18n.get(I18nService.ENGLISH, DiscordMessages.REPLY_ECONOMY_SET, "Bob", "$ 150.00"));
		verify(uiEvents).publish(new UiEvents.EconomyChanged(GUILD_ID));

		when(wallets.adjust(GUILD_ID, TARGET_ID, "Bob", new BigDecimal("-100.00"), ADMIN_ID))
			.thenReturn(wallet("0.00"));
		SlashCommandInteractionEvent zeroEvent = event("set", bob, 0.0);
		commands.handle(zeroEvent);

		verify(zeroEvent).reply(i18n.get(I18nService.ENGLISH, DiscordMessages.REPLY_ECONOMY_SET, "Bob", "$ 0.00"));
	}

	@Test
	void setToSameCurrentBalanceSucceedsWithoutZeroDeltaAdjustment() {
		User bob = user(TARGET_ID, "Bob");
		when(wallets.getOrCreate(GUILD_ID, TARGET_ID, "Bob")).thenReturn(wallet("100.00"));
		when(wallets.adjust(anyLong(), anyLong(), anyString(), eq(new BigDecimal("0.00")), anyLong()))
			.thenThrow(new IllegalArgumentException("Adjustment must not be zero"));

		SlashCommandInteractionEvent sameEvent = event("set", bob, 100.0);
		commands.handle(sameEvent);

		verify(wallets, never()).adjust(anyLong(), anyLong(), anyString(), eq(new BigDecimal("0.00")), anyLong());
		verify(sameEvent).reply(i18n.get(I18nService.ENGLISH, DiscordMessages.REPLY_ECONOMY_SET, "Bob", "$ 100.00"));
	}

	@Test
	void setRejectsNegativeAmountAsInvalidInsteadOfInsufficientFunds() {
		User bob = user(TARGET_ID, "Bob");
		when(wallets.getOrCreate(GUILD_ID, TARGET_ID, "Bob")).thenReturn(wallet("100.00"));
		when(wallets.adjust(anyLong(), anyLong(), anyString(), any(), anyLong()))
			.thenThrow(new InsufficientFundsException("100.00", "105.00"));

		assertThatThrownBy(() -> commands.handle(event("set", bob, -5.0)))
			.isInstanceOf(IllegalArgumentException.class)
			.satisfies(e -> assertThat(e).isNotInstanceOf(InsufficientFundsException.class));
		verify(wallets, never()).adjust(anyLong(), anyLong(), anyString(), any(), anyLong());
	}

	@Test
	void unknownSubcommandDoesNotMutateWalletAsSet() {
		User bob = user(TARGET_ID, "Bob");
		when(wallets.getOrCreate(GUILD_ID, TARGET_ID, "Bob")).thenReturn(wallet("100.00"));
		when(wallets.adjust(anyLong(), anyLong(), anyString(), any(), anyLong())).thenReturn(wallet("50.00"));

		try {
			commands.handle(event("unknown", bob, 50.0));
		} catch (BetValidationException | IllegalArgumentException expected) {
			// Either replying an error or rejecting via exception is valid; mutating via set is not.
		}

		verify(wallets, never()).adjust(anyLong(), anyLong(), anyString(), any(), anyLong());
		verify(wallets, never()).deposit(anyLong(), anyLong(), anyString(), any(), any(), any(), any());
		verify(wallets, never()).withdraw(anyLong(), anyLong(), anyString(), any(), any(), any(), any());
	}
}
