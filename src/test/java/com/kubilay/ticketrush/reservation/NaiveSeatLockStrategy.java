package com.kubilay.ticketrush.reservation;

import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;

import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.transaction.support.TransactionOperations;

/**
 * INTENTIONALLY BROKEN: checks the seat and then writes it without any lock, version or condition.
 * Test scope only, to show the overselling that the real strategies prevent. Create one instance
 * per race.
 */
class NaiveSeatLockStrategy {

	/**
	 * Nobody writes until two requests have seen the seat as available, so the race occurs on every
	 * run. Any overselling beyond two requests is the natural outcome.
	 */
	private final CountDownLatch overlappingReads = new CountDownLatch(2);

	private final JdbcClient jdbc;

	private final TransactionOperations transaction;

	NaiveSeatLockStrategy(JdbcClient jdbc, TransactionOperations transaction) {
		this.jdbc = jdbc;
		this.transaction = transaction;
	}

	void holdSeat(UUID seatId, UUID userId, Duration holdDuration) {
		transaction.executeWithoutResult(status -> {
			String seatStatus = jdbc.sql("SELECT status FROM seats WHERE id = :seatId")
				.param("seatId", seatId)
				.query(String.class)
				.single();
			if (!"AVAILABLE".equals(seatStatus)) {
				throw SeatConflicts.seatUnavailable();
			}
			awaitOverlappingRead();

			var heldUntil = Instant.now().plus(holdDuration).atOffset(ZoneOffset.UTC);
			jdbc.sql("UPDATE seats SET status = 'HELD', held_by = :userId, held_until = :heldUntil WHERE id = :seatId")
				.param("userId", userId)
				.param("heldUntil", heldUntil)
				.param("seatId", seatId)
				.update();
			jdbc.sql("""
					INSERT INTO reservations (id, seat_id, user_id, status, expires_at)
					VALUES (:id, :seatId, :userId, 'ACTIVE', :expiresAt)
					""")
				.param("id", UUID.randomUUID())
				.param("seatId", seatId)
				.param("userId", userId)
				.param("expiresAt", heldUntil)
				.update();
		});
	}

	private void awaitOverlappingRead() {
		overlappingReads.countDown();
		try {
			if (!overlappingReads.await(10, TimeUnit.SECONDS)) {
				throw new IllegalStateException("No second request read the seat");
			}
		}
		catch (InterruptedException ex) {
			Thread.currentThread().interrupt();
			throw new IllegalStateException(ex);
		}
	}

}
