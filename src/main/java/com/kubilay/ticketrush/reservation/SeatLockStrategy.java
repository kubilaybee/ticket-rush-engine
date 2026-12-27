package com.kubilay.ticketrush.reservation;

import java.time.Duration;
import java.util.UUID;

import com.kubilay.ticketrush.common.error.ResourceConflictException;

public interface SeatLockStrategy {

	LockStrategyType type();

	/**
	 * Holds the seat and records an active reservation in one transaction.
	 * @throws SeatNotFoundException if the seat does not exist
	 * @throws ResourceConflictException if the seat is held or sold, or a concurrent request won
	 */
	Reservation holdSeat(UUID seatId, UUID userId, Duration holdDuration);

}
