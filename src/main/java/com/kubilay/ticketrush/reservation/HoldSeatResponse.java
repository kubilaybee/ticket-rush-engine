package com.kubilay.ticketrush.reservation;

import java.time.Instant;
import java.util.UUID;

public record HoldSeatResponse(UUID reservationId, UUID seatId, UUID userId, String status, Instant expiresAt,
		String strategy) {

	static HoldSeatResponse of(Reservation reservation, LockStrategyType strategy) {
		return new HoldSeatResponse(reservation.getId(), reservation.getSeatId(), reservation.getUserId(),
				reservation.getStatus().name(), reservation.getExpiresAt(), strategy.name());
	}

}
