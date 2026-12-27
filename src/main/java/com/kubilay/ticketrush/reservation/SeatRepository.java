package com.kubilay.ticketrush.reservation;

import java.time.Instant;
import java.util.Optional;
import java.util.UUID;

import jakarta.persistence.LockModeType;

import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;

public interface SeatRepository extends JpaRepository<Seat, UUID> {

	@Lock(LockModeType.PESSIMISTIC_WRITE)
	@Query("SELECT s FROM Seat s WHERE s.id = :seatId")
	Optional<Seat> findByIdForUpdate(UUID seatId);

	@Modifying(clearAutomatically = true, flushAutomatically = true)
	@Query(nativeQuery = true, value = """
			UPDATE seats
			SET status = 'HELD', held_by = :userId, held_until = :heldUntil, version = version + 1
			WHERE id = :seatId
			  AND (status = 'AVAILABLE' OR (status = 'HELD' AND held_until < :now))
			""")
	int holdIfAvailable(UUID seatId, UUID userId, Instant heldUntil, Instant now);

	@Modifying(clearAutomatically = true, flushAutomatically = true)
	@Query(nativeQuery = true, value = """
			UPDATE seats
			SET status = 'SOLD', held_until = NULL, version = version + 1
			WHERE id = :seatId AND held_by = :userId AND status = 'HELD' AND held_until > :now
			""")
	int sellIfHeldBy(UUID seatId, UUID userId, Instant now);

}
