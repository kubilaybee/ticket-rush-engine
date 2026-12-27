package com.kubilay.ticketrush.reservation;

import java.time.Duration;
import java.util.List;
import java.util.UUID;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.core.io.ClassPathResource;
import org.springframework.dao.DataAccessException;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.script.DefaultRedisScript;
import org.springframework.stereotype.Component;

/**
 * Turns away requests for a seat that is already being held before they reach PostgreSQL.
 * This only saves load: PostgreSQL alone decides who gets the seat, so Redis failures are tolerated.
 */
@Component
public class SeatHoldGuard {

	private static final Logger log = LoggerFactory.getLogger(SeatHoldGuard.class);

	private static final String KEY_PREFIX = "hold:seat:";

	private final StringRedisTemplate redis;

	private final DefaultRedisScript<Long> compareAndDelete;

	public SeatHoldGuard(StringRedisTemplate redis) {
		this.redis = redis;
		this.compareAndDelete = new DefaultRedisScript<>();
		this.compareAndDelete.setLocation(new ClassPathResource("scripts/compare_and_delete.lua"));
		this.compareAndDelete.setResultType(Long.class);
	}

	/**
	 * @param token unique per request, so that a request can only ever release its own guard
	 * @return {@code false} only if another request already guards the seat; {@code true} if the
	 * guard was acquired or Redis is unavailable
	 */
	boolean tryAcquire(UUID seatId, String token, Duration ttl) {
		try {
			return !Boolean.FALSE.equals(redis.opsForValue().setIfAbsent(key(seatId), token, ttl));
		}
		catch (DataAccessException ex) {
			log.warn("Seat hold guard cannot reach Redis, relying on PostgreSQL only: {}", ex.getMessage());
			return true;
		}
	}

	void release(UUID seatId, String token) {
		try {
			redis.execute(compareAndDelete, List.of(key(seatId)), token);
		}
		catch (DataAccessException ex) {
			log.warn("Could not release the guard of seat {}, it stays until its TTL ends: {}", seatId,
					ex.getMessage());
		}
	}

	private static String key(UUID seatId) {
		return KEY_PREFIX + seatId;
	}

}
