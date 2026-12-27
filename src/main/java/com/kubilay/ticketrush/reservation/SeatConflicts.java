package com.kubilay.ticketrush.reservation;

import com.kubilay.ticketrush.common.error.ResourceConflictException;

public final class SeatConflicts {

	private SeatConflicts() {
	}

	public static ResourceConflictException seatUnavailable() {
		return seatUnavailable(null);
	}

	static ResourceConflictException seatUnavailable(Throwable cause) {
		return new ResourceConflictException("SEAT_UNAVAILABLE", "The seat is already held or sold.", cause);
	}

}
