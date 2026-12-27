package com.kubilay.ticketrush.reservation;

import java.util.EnumMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import org.springframework.stereotype.Service;

/**
 * Deliberately not transactional: the guard may only be released after the strategy's own
 * transaction has ended.
 */
@Service
public class SeatHoldService {

	private final Map<LockStrategyType, SeatLockStrategy> strategies = new EnumMap<>(LockStrategyType.class);

	private final SeatHoldGuard guard;

	private final ReservationProperties properties;

	public SeatHoldService(List<SeatLockStrategy> strategies, SeatHoldGuard guard, ReservationProperties properties) {
		strategies.forEach(strategy -> this.strategies.put(strategy.type(), strategy));
		this.guard = guard;
		this.properties = properties;
	}

	public Reservation holdSeat(UUID seatId, UUID userId, LockStrategyType strategy) {
		String guardToken = UUID.randomUUID().toString();
		if (!guard.tryAcquire(seatId, guardToken, properties.holdDuration())) {
			throw SeatConflicts.seatUnavailable();
		}
		boolean held = false;
		try {
			Reservation reservation = holdSeatWithoutGuard(seatId, userId, strategy);
			held = true;
			return reservation;
		}
		finally {
			// Also after a failed acquire: a SET that timed out may still have reached Redis.
			if (!held) {
				guard.release(seatId, guardToken);
			}
		}
	}

	/**
	 * Skips the Redis guard, so that all contention reaches PostgreSQL.
	 */
	public Reservation holdSeatWithoutGuard(UUID seatId, UUID userId, LockStrategyType strategy) {
		return strategies.get(strategy).holdSeat(seatId, userId, properties.holdDuration());
	}

}
