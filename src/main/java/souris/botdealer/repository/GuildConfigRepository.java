/*
 * BotDealer - Copyright (C) 2026 Sebastián García - GPL-3.0 (see LICENSE).
 */
package souris.botdealer.repository;

import org.springframework.data.jpa.repository.JpaRepository;

import souris.botdealer.domain.GuildConfig;

/** Per-guild overrides of the application economy and language defaults. */
public interface GuildConfigRepository extends JpaRepository<GuildConfig, Long> {
}
