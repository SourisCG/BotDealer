/*
 * BotDealer - Copyright (C) 2026 Sebastián García - GPL-3.0 (see LICENSE).
 */
package souris.botdealer.service.discord.commands;

import java.util.List;
import java.util.Optional;

import net.dv8tion.jda.api.Permission;
import net.dv8tion.jda.api.entities.Guild;
import net.dv8tion.jda.api.entities.Member;
import net.dv8tion.jda.api.entities.Role;
import net.dv8tion.jda.api.events.interaction.command.SlashCommandInteractionEvent;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import souris.botdealer.domain.GuildConfig;
import souris.botdealer.service.economy.GuildConfigService;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

class BotPermissionsTest {

	private static final long GUILD_ID = 100L;
	private static final long OWNER_ID = 1L;
	private static final long USER_ID = 2L;
	private static final long ADMIN_ROLE_ID = 900L;

	private GuildConfigService guildConfig;
	private BotPermissions permissions;

	@BeforeEach
	void setUp() {
		guildConfig = mock(GuildConfigService.class);
		when(guildConfig.find(GUILD_ID)).thenReturn(Optional.empty());
		permissions = new BotPermissions(guildConfig);
	}

	private static SlashCommandInteractionEvent event(Guild guild, Member member) {
		SlashCommandInteractionEvent event = mock(SlashCommandInteractionEvent.class);
		when(event.getGuild()).thenReturn(guild);
		when(event.getMember()).thenReturn(member);
		return event;
	}

	private static Guild guild() {
		Guild guild = mock(Guild.class);
		when(guild.getIdLong()).thenReturn(GUILD_ID);
		when(guild.getOwnerIdLong()).thenReturn(OWNER_ID);
		return guild;
	}

	private static Member member(long id, Permission... perms) {
		Member member = mock(Member.class);
		when(member.getIdLong()).thenReturn(id);
		for (Permission perm : perms) {
			when(member.hasPermission(perm)).thenReturn(true);
		}
		when(member.getRoles()).thenReturn(List.of());
		return member;
	}

	@Test
	void deniesWhenGuildOrMemberIsMissing() {
		assertThat(permissions.canManage(event(null, member(USER_ID)))).isFalse();
		assertThat(permissions.canManage(event(guild(), null))).isFalse();
	}

	@Test
	void allowsGuildOwnerWithoutExtraPermissions() {
		assertThat(permissions.canManage(event(guild(), member(OWNER_ID)))).isTrue();
	}

	@Test
	void allowsAdministratorAndManageServerPermissions() {
		assertThat(permissions.canManage(event(guild(), member(USER_ID, Permission.ADMINISTRATOR)))).isTrue();
		assertThat(permissions.canManage(event(guild(), member(USER_ID, Permission.MANAGE_SERVER)))).isTrue();
	}

	@Test
	void allowsMemberHoldingConfiguredAdminRole() {
		GuildConfig config = new GuildConfig();
		config.setGuildId(GUILD_ID);
		config.setAdminRoleId(ADMIN_ROLE_ID);
		when(guildConfig.find(GUILD_ID)).thenReturn(Optional.of(config));

		Role adminRole = mock(Role.class);
		when(adminRole.getIdLong()).thenReturn(ADMIN_ROLE_ID);
		Member member = member(USER_ID);
		when(member.getRoles()).thenReturn(List.of(adminRole));

		assertThat(permissions.canManage(event(guild(), member))).isTrue();
	}

	@Test
	void deniesRegularMemberWithWrongRoleOrNoAdminRoleConfigured() {
		GuildConfig config = new GuildConfig();
		config.setGuildId(GUILD_ID);
		config.setAdminRoleId(ADMIN_ROLE_ID);
		when(guildConfig.find(GUILD_ID)).thenReturn(Optional.of(config));

		Role otherRole = mock(Role.class);
		when(otherRole.getIdLong()).thenReturn(999L);
		Member member = member(USER_ID);
		when(member.getRoles()).thenReturn(List.of(otherRole));

		assertThat(permissions.canManage(event(guild(), member))).isFalse();

		config.setAdminRoleId(null);
		assertThat(permissions.canManage(event(guild(), member))).isFalse();
	}
}
