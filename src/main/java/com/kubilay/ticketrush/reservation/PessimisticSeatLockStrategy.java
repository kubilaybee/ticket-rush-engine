package com.kubilay.ticketrush.reservation;

import java.time.Duration;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.UUID;

import org.springframework.dao.PessimisticLockingFailureException;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

@Component
public class PessimisticSeatLockStrategy implements SeatLockStrategy {

	private final SeatRepository seats;

	private final ReservationRepository reservations;

	public PessimisticSeatLockStrategy(SeatRepository seats, ReservationRepository reservations) {
		this.seats = seats;
		this.reservations = reservations;
	}

	@Override
	public LockStrategyType type() {
		return LockStrategyType.PESSIMISTIC;
	}

	@Override
	@Transactional
	public Reservation holdSeat(UUID seatId, UUID userId, Duration holdDuration) {
		Seat seat = lockSeat(seatId);
		// Read the clock after the lock: waiting for it can take a while.
		Instant now = Instant.now().truncatedTo(ChronoUnit.MICROS);
		if (!seat.isHoldableAt(now)) {
			throw SeatConflicts.seatUnavailable();
		}
		Instant heldUntil = now.plus(holdDuration);
		seat.hold(userId, heldUntil);
		return reservations.save(Reservation.active(seatId, userId, now, heldUntil));
	}

	private Seat lockSeat(UUID seatId) {
		try {
			return seats.findByIdForUpdate(seatId).orElseThrow(SeatNotFoundException::new);
		}
		catch (PessimisticLockingFailureException ex) {
			throw SeatConflicts.seatUnavailable(ex);
		}
	}

}
