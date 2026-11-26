/*
 * BotDealer - Copyright (C) 2026 Sebastián García - GPL-3.0 (see LICENSE).
 */
package souris.botdealer.repository;

import org.springframework.data.jpa.repository.JpaRepository;

import souris.botdealer.domain.AppSetting;

/** Key/value application settings, keyed by {@code AppSettingKey.key()}. */
public interface AppSettingRepository extends JpaRepository<AppSetting, String> {
}
