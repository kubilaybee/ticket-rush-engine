package com.kubilay.ticketrush.outbox;

import java.util.UUID;

import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

@Repository
@Transactional(propagation = Propagation.MANDATORY)
class ProcessedEventStore {

	private final JdbcClient jdbc;

	ProcessedEventStore(JdbcClient jdbc) {
		this.jdbc = jdbc;
	}

	/**
	 * @return {@code false} if the event was already processed
	 */
	boolean markProcessed(UUID eventId) {
		return jdbc.sql("INSERT INTO processed_events (event_id) VALUES (:eventId) ON CONFLICT DO NOTHING")
			.param("eventId", eventId)
			.update() == 1;
	}

}
