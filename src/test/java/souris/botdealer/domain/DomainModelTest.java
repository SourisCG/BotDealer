/*
 * BotDealer - Copyright (C) 2026 Sebastián García - GPL-3.0 (see LICENSE).
 */
package souris.botdealer.domain;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.EnumSet;
import java.util.List;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;

import static org.assertj.core.api.Assertions.assertThat;

class DomainModelTest {

	@ParameterizedTest
	@EnumSource(EventStatus.class)
	void eventStatusAcceptsBetsOnlyWhenOpen(EventStatus status) {
		assertThat(status.acceptsBets()).isEqualTo(status == EventStatus.OPEN);
	}

	@ParameterizedTest
	@EnumSource(EventStatus.class)
	void eventStatusIsFinalOnlyForSettledAndCancelled(EventStatus status) {
		boolean expected = EnumSet.of(EventStatus.SETTLED, EventStatus.CANCELLED).contains(status);
		assertThat(status.isFinal()).isEqualTo(expected);
	}

	@ParameterizedTest
	@EnumSource(EventStatus.class)
	void eventStatusHasNonBlankLabelKey(EventStatus status) {
		assertThat(status.labelKey()).startsWith("event.status.");
	}

	@ParameterizedTest
	@EnumSource(BetStatus.class)
	void betStatusIsResolvedForEverythingExceptPlaced(BetStatus status) {
		assertThat(status.isResolved()).isEqualTo(status != BetStatus.PLACED);
	}

	@ParameterizedTest
	@EnumSource(BetStatus.class)
	void betStatusHasNonBlankLabelKey(BetStatus status) {
		assertThat(status.labelKey()).startsWith("bet.status.");
	}

	@ParameterizedTest
	@EnumSource(PayoutMode.class)
	void payoutModeHasLabelAndHintKeys(PayoutMode mode) {
		assertThat(mode.labelKey()).startsWith("event.mode.");
		assertThat(mode.hintKey()).startsWith("event.mode.");
	}

	@ParameterizedTest
	@EnumSource(LedgerReason.class)
	void ledgerReasonHasLabelKey(LedgerReason reason) {
		assertThat(reason.labelKey()).startsWith("ledger.reason.");
	}

	@Test
	void betEventAddOptionLinksBothSidesAndAssignsSequentialOrder() {
		BetEvent event = new BetEvent();
		BetOption first = new BetOption();
		first.setLabel("Red");
		BetOption second = new BetOption();
		second.setLabel("Blue");
		BetOption third = new BetOption();
		third.setLabel("Green");

		event.addOption(first);
		event.addOption(second);
		event.addOption(third);

		assertThat(event.getOptions()).containsExactly(first, second, third);
		assertThat(List.of(first.getOptionOrder(), second.getOptionOrder(), third.getOptionOrder()))
			.containsExactly(0, 1, 2);
		assertThat(first.getEvent()).isSameAs(event);
		assertThat(second.getEvent()).isSameAs(event);
		assertThat(third.getEvent()).isSameAs(event);

		// Lombok @ToString.Exclude must prevent circular StackOverflowError between event and options.
		assertThat(event.toString()).contains("BetEvent");
		assertThat(first.toString()).contains("BetOption");
	}

	@Test
	void domainEntitiesHaveExpectedInitialDefaults() {
		BetEvent event = new BetEvent();
		assertThat(event.getPayoutMode()).isEqualTo(PayoutMode.PARIMUTUEL);
		assertThat(event.getStatus()).isEqualTo(EventStatus.DRAFT);
		assertThat(event.getRakePercent()).isEqualByComparingTo(BigDecimal.ZERO);
		assertThat(event.getCreatedAt()).isNotNull();
		assertThat(event.getOptions()).isEmpty();

		Bet bet = new Bet();
		assertThat(bet.getStatus()).isEqualTo(BetStatus.PLACED);
		assertThat(bet.getPlacedAt()).isNotNull();

		Wallet wallet = new Wallet();
		assertThat(wallet.getBalance()).isEqualByComparingTo(BigDecimal.ZERO);
		assertThat(wallet.getCreatedAt()).isNotNull();

		GuildConfig guildConfig = new GuildConfig();
		assertThat(guildConfig.getCreatedAt()).isNotNull();

		LedgerEntry entry = new LedgerEntry();
		assertThat(entry.getCreatedAt()).isNotNull();

		AppSetting setting = new AppSetting("k", "v");
		assertThat(setting.getKey()).isEqualTo("k");
		assertThat(setting.getValue()).isEqualTo("v");
		assertThat(Instant.now()).isNotNull();
	}
}
