package com.kubilay.ticketrush.reservation;

import java.time.Duration;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.UUID;

import org.springframework.dao.OptimisticLockingFailureException;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

@Component
public class OptimisticSeatLockStrategy implements SeatLockStrategy {

	private final SeatRepository seats;

	private final ReservationRepository reservations;

	public OptimisticSeatLockStrategy(SeatRepository seats, ReservationRepository reservations) {
		this.seats = seats;
		this.reservations = reservations;
	}

	@Override
	public LockStrategyType type() {
		return LockStrategyType.OPTIMISTIC;
	}

	@Override
	@Transactional
	public Reservation holdSeat(UUID seatId, UUID userId, Duration holdDuration) {
		Seat seat = seats.findById(seatId).orElseThrow(SeatNotFoundException::new);
		Instant now = Instant.now().truncatedTo(ChronoUnit.MICROS);
		if (!seat.isHoldableAt(now)) {
			throw SeatConflicts.seatUnavailable();
		}
		Instant heldUntil = now.plus(holdDuration);
		seat.hold(userId, heldUntil);
		try {
			// Flushing here surfaces a version conflict now instead of at commit, outside this method.
			seats.saveAndFlush(seat);
		}
		catch (OptimisticLockingFailureException ex) {
			throw SeatConflicts.seatUnavailable(ex);
		}
		return reservations.save(Reservation.active(seatId, userId, now, heldUntil));
	}

}
