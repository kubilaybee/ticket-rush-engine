package com.kubilay.ticketrush.idempotency;

import java.util.Optional;

import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

/**
 * Every call commits on its own, so other requests see a key as soon as it is claimed.
 */
@Repository
@Transactional(propagation = Propagation.REQUIRES_NEW)
class IdempotencyRecordStore {

	private final JdbcClient jdbc;

	IdempotencyRecordStore(JdbcClient jdbc) {
		this.jdbc = jdbc;
	}

	Optional<IdempotencyRecord> find(String key) {
		return jdbc.sql("""
				SELECT request_hash, status = 'COMPLETED' AS completed, http_status, response_body::text AS response_body
				FROM idempotency_records
				WHERE idempotency_key = :key
				""").param("key", key).query(IdempotencyRecord.class).optional();
	}

	/**
	 * @return {@code false} if the key already exists
	 */
	boolean insertInProgress(String key, String requestHash) {
		return jdbc.sql("""
				INSERT INTO idempotency_records (idempotency_key, request_hash, status)
				VALUES (:key, :requestHash, 'IN_PROGRESS')
				ON CONFLICT DO NOTHING
				""").param("key", key).param("requestHash", requestHash).update() == 1;
	}

	void complete(String key, int httpStatus, String responseBody) {
		jdbc.sql("""
				UPDATE idempotency_records
				SET status = 'COMPLETED', http_status = :httpStatus, response_body = CAST(:responseBody AS jsonb)
				WHERE idempotency_key = :key AND status = 'IN_PROGRESS'
				""").param("httpStatus", httpStatus).param("responseBody", responseBody).param("key", key).update();
	}

	void deleteInProgress(String key) {
		jdbc.sql("DELETE FROM idempotency_records WHERE idempotency_key = :key AND status = 'IN_PROGRESS'")
			.param("key", key)
			.update();
	}

}
