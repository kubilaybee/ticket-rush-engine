package com.kubilay.ticketrush.idempotency;

import java.util.List;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.core.io.ClassPathResource;
import org.springframework.dao.DataAccessException;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.script.DefaultRedisScript;
import org.springframework.stereotype.Component;

/**
 * Turns away concurrent duplicates before they reach PostgreSQL. The primary key of
 * {@code idempotency_records} is what guarantees a single execution, so Redis failures are tolerated.
 */
@Component
class IdempotencyLock {

	private static final Logger log = LoggerFactory.getLogger(IdempotencyLock.class);

	private static final String KEY_PREFIX = "idempotency:lock:";

	private final StringRedisTemplate redis;

	private final IdempotencyProperties properties;

	private final DefaultRedisScript<Long> compareAndDelete;

	IdempotencyLock(StringRedisTemplate redis, IdempotencyProperties properties) {
		this.redis = redis;
		this.properties = properties;
		this.compareAndDelete = new DefaultRedisScript<>();
		this.compareAndDelete.setLocation(new ClassPathResource("scripts/compare_and_delete.lua"));
		this.compareAndDelete.setResultType(Long.class);
	}

	/**
	 * @return {@code false} only if another request holds the lock; {@code true} if it was acquired
	 * or Redis is unavailable
	 */
	boolean tryAcquire(String key, String token) {
		try {
			return !Boolean.FALSE
				.equals(redis.opsForValue().setIfAbsent(KEY_PREFIX + key, token, properties.lockTtl()));
		}
		catch (DataAccessException ex) {
			log.warn("Idempotency lock cannot reach Redis, relying on PostgreSQL only: {}", ex.getMessage());
			return true;
		}
	}

	void release(String key, String token) {
		try {
			redis.execute(compareAndDelete, List.of(KEY_PREFIX + key), token);
		}
		catch (DataAccessException ex) {
			log.warn("Could not release an idempotency lock, it stays until its TTL ends: {}", ex.getMessage());
		}
	}

}
