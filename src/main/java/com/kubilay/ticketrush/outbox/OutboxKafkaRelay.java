package com.kubilay.ticketrush.outbox;

import java.nio.charset.StandardCharsets;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;

import org.apache.kafka.clients.producer.ProducerRecord;
import org.apache.kafka.common.KafkaException;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.kafka.core.KafkaTemplate;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

/**
 * Delivers at least once: if the transaction fails after the broker has acknowledged an event, the
 * event is published again. Consumers must deduplicate by event id.
 */
@Component
public class OutboxKafkaRelay {

	static final String EVENT_ID_HEADER = "event-id";

	private static final Logger log = LoggerFactory.getLogger(OutboxKafkaRelay.class);

	private final OutboxEventStore events;

	private final KafkaTemplate<String, String> kafka;

	private final OutboxProperties properties;

	public OutboxKafkaRelay(OutboxEventStore events, KafkaTemplate<String, String> kafka,
			OutboxProperties properties) {
		this.events = events;
		this.kafka = kafka;
		this.properties = properties;
	}

	/**
	 * Stops at the first failure and commits what was published before it. Trying the remaining rows
	 * would keep the transaction open for one timeout per row while Kafka is down.
	 * @return the number of published events
	 */
	@Transactional
	int relayBatch() {
		int published = 0;
		for (OutboxEvent event : events.claimPending(properties.batchSize())) {
			if (!publish(event)) {
				break;
			}
			events.markPublished(event.id());
			published++;
		}
		return published;
	}

	private boolean publish(OutboxEvent event) {
		var message = new ProducerRecord<>(properties.topic(), event.aggregateId(), event.payload());
		message.headers().add(EVENT_ID_HEADER, event.id().toString().getBytes(StandardCharsets.UTF_8));
		try {
			kafka.send(message).get(properties.publishTimeout().toMillis(), TimeUnit.MILLISECONDS);
			return true;
		}
		catch (ExecutionException | TimeoutException | KafkaException
				| org.springframework.kafka.KafkaException ex) {
			log.warn("Could not publish outbox event {}, it stays PENDING: {}", event.id(), ex.toString());
			return false;
		}
		catch (InterruptedException ex) {
			Thread.currentThread().interrupt();
			return false;
		}
	}

}
