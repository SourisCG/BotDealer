/*
 * BotDealer - Copyright (C) 2026 Sebastián García - GPL-3.0 (see LICENSE).
 */
package souris.botdealer.service.betting;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.atomic.AtomicBoolean;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import souris.botdealer.domain.BetEvent;
import souris.botdealer.domain.EventStatus;
import souris.botdealer.domain.PayoutMode;
import souris.botdealer.repository.AppSettingRepository;
import souris.botdealer.repository.BetEventRepository;
import souris.botdealer.repository.BetOptionRepository;
import souris.botdealer.repository.BetRepository;
import souris.botdealer.repository.GuildConfigRepository;
import souris.botdealer.repository.LedgerEntryRepository;
import souris.botdealer.repository.WalletRepository;
import souris.botdealer.service.discord.UiEventBus;
import souris.botdealer.service.discord.UiEvents;

import static org.assertj.core.api.Assertions.assertThat;

@SpringBootTest
class BettingSchedulerIntegrationTest {

	private static final long GUILD = 666_000_111L;
	private static final long ADMIN = 666_000_222L;

	@Autowired
	private BettingScheduler bettingScheduler;
	@Autowired
	private EventService events;
	@Autowired
	private UiEventBus uiEvents;
	@Autowired
	private BetEventRepository eventRepository;
	@Autowired
	private BetOptionRepository betOptionRepository;
	@Autowired
	private BetRepository betRepository;
	@Autowired
	private LedgerEntryRepository ledgerRepository;
	@Autowired
	private WalletRepository walletRepository;
	@Autowired
	private GuildConfigRepository guildConfigRepository;
	@Autowired
	private AppSettingRepository appSettingRepository;

	@BeforeEach
	@AfterEach
	void cleanSlate() {
		ledgerRepository.deleteAllInBatch();
		betRepository.deleteAllInBatch();
		betOptionRepository.deleteAllInBatch();
		eventRepository.deleteAllInBatch();
		walletRepository.deleteAllInBatch();
		guildConfigRepository.deleteAllInBatch();
		appSettingRepository.deleteAllInBatch();
	}

	@Test
	void sweepClosesExpiredOpenEventsAndPublishesUiEventChanged() {
		List<Long> observed = new CopyOnWriteArrayList<>();
		AtomicBoolean active = new AtomicBoolean(true);
		uiEvents.subscribe(event -> {
			if (active.get() && event instanceof UiEvents.EventChanged changed) {
				observed.add(changed.eventId());
			}
		});

		try {
			BetEvent expiredOpen = events.create(new EventService.CreateRequest(GUILD, ADMIN, "Expired", "",
				PayoutMode.PARIMUTUEL, Instant.now().plusSeconds(60), BigDecimal.ZERO, null,
				EventService.drafts("A", "B"), true));
			BetEvent futureOpen = events.create(new EventService.CreateRequest(GUILD, ADMIN, "Future", "",
				PayoutMode.PARIMUTUEL, Instant.now().plusSeconds(3600), BigDecimal.ZERO, null,
				EventService.drafts("A", "B"), true));
			BetEvent expiredDraft = events.create(new EventService.CreateRequest(GUILD, ADMIN, "Draft", "",
				PayoutMode.PARIMUTUEL, Instant.now().plusSeconds(60), BigDecimal.ZERO, null,
				EventService.drafts("A", "B"), false));

			BetEvent storedOpen = eventRepository.findById(expiredOpen.getId()).orElseThrow();
			storedOpen.setClosesAt(Instant.now().minusSeconds(5));
			eventRepository.save(storedOpen);

			BetEvent storedDraft = eventRepository.findById(expiredDraft.getId()).orElseThrow();
			storedDraft.setClosesAt(Instant.now().minusSeconds(5));
			eventRepository.save(storedDraft);

			bettingScheduler.sweep();

			assertThat(eventRepository.findById(expiredOpen.getId()).orElseThrow().getStatus())
				.isEqualTo(EventStatus.CLOSED);
			assertThat(eventRepository.findById(futureOpen.getId()).orElseThrow().getStatus())
				.isEqualTo(EventStatus.OPEN);
			assertThat(eventRepository.findById(expiredDraft.getId()).orElseThrow().getStatus())
				.isEqualTo(EventStatus.DRAFT);
			assertThat(observed).containsExactly(expiredOpen.getId());
		} finally {
			active.set(false);
		}
	}
}
