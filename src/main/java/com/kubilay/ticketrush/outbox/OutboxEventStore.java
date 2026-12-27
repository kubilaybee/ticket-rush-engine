package com.kubilay.ticketrush.outbox;

import java.time.ZoneOffset;
import java.util.List;
import java.util.UUID;

import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import tools.jackson.databind.ObjectMapper;

/**
 * Only works inside the caller's transaction: an event must commit together with the change it
 * describes, and claimed rows stay locked only until that transaction ends.
 */
@Repository
@Transactional(propagation = Propagation.MANDATORY)
public class OutboxEventStore {

	private final JdbcClient jdbc;

	private final ObjectMapper objectMapper;

	public OutboxEventStore(JdbcClient jdbc, ObjectMapper objectMapper) {
		this.jdbc = jdbc;
		this.objectMapper = objectMapper;
	}

	/**
	 * The seat is the aggregate, and therefore also the Kafka partition key.
	 */
	public void add(TicketIssuedEvent event) {
		jdbc.sql("""
				INSERT INTO outbox_events (id, aggregate_id, event_type, payload, status, created_at)
				VALUES (:id, :aggregateId, 'TICKET_ISSUED', CAST(:payload AS jsonb), 'PENDING', :createdAt)
				""")
			.param("id", event.eventId())
			.param("aggregateId", event.seatId().toString())
			.param("payload", objectMapper.writeValueAsString(event))
			.param("createdAt", event.issuedAt().atOffset(ZoneOffset.UTC))
			.update();
	}

	/**
	 * Skips rows that another relay instance has already claimed.
	 */
	List<OutboxEvent> claimPending(int batchSize) {
		return jdbc.sql("""
				SELECT id, aggregate_id, event_type, payload::text AS payload
				FROM outbox_events
				WHERE status = 'PENDING'
				ORDER BY created_at ASC
				LIMIT :batchSize
				FOR UPDATE SKIP LOCKED
				""").param("batchSize", batchSize).query(OutboxEvent.class).list();
	}

	void markPublished(UUID id) {
		jdbc.sql("UPDATE outbox_events SET status = 'PUBLISHED' WHERE id = :id").param("id", id).update();
	}

}
