/*
 * BotDealer - Copyright (C) 2026 Sebastián García - GPL-3.0 (see LICENSE).
 */
package souris.botdealer.repository;

import java.time.Instant;
import java.util.List;
import java.util.Optional;

import jakarta.persistence.LockModeType;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import souris.botdealer.domain.BetEvent;
import souris.botdealer.domain.EventStatus;

/** Event lookup, expiry sweeps and the write lock used against concurrent settlement. */
public interface BetEventRepository extends JpaRepository<BetEvent, Long> {

	/**
	 * Loads the event and locks its row, serializing bets against settlement/cancellation.
	 * Must be called inside a transaction.
	 */
	@Lock(LockModeType.PESSIMISTIC_WRITE)
	@Query("select e from BetEvent e where e.id = :id")
	Optional<BetEvent> findByIdForUpdate(@Param("id") long id);

	List<BetEvent> findByGuildIdOrderByCreatedAtDesc(long guildId);

	List<BetEvent> findAllByOrderByCreatedAtDesc();

	List<BetEvent> findByStatusOrderByCreatedAtAsc(EventStatus status);

	/** Open events whose betting window has elapsed; the bot closes these automatically. */
	List<BetEvent> findByStatusAndClosesAtBefore(EventStatus status, Instant instant);

	long countByGuildIdAndStatus(long guildId, EventStatus status);
}
