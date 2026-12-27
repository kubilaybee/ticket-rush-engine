package com.kubilay.ticketrush.reservation;

import java.time.Duration;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.UUID;

import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

@Component
public class ConditionalUpdateSeatLockStrategy implements SeatLockStrategy {

	private final SeatRepository seats;

	private final ReservationRepository reservations;

	public ConditionalUpdateSeatLockStrategy(SeatRepository seats, ReservationRepository reservations) {
		this.seats = seats;
		this.reservations = reservations;
	}

	@Override
	public LockStrategyType type() {
		return LockStrategyType.CONDITIONAL_UPDATE;
	}

	@Override
	@Transactional
	public Reservation holdSeat(UUID seatId, UUID userId, Duration holdDuration) {
		Instant now = Instant.now().truncatedTo(ChronoUnit.MICROS);
		Instant heldUntil = now.plus(holdDuration);
		if (seats.holdIfAvailable(seatId, userId, heldUntil, now) == 0) {
			if (seats.existsById(seatId)) {
				throw SeatConflicts.seatUnavailable();
			}
			throw new SeatNotFoundException();
		}
		return reservations.save(Reservation.active(seatId, userId, now, heldUntil));
	}

}
