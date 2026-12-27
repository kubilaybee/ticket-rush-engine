package com.kubilay.ticketrush.outbox;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.kafka.annotation.KafkaListener;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;
import tools.jackson.databind.ObjectMapper;

@Component
public class TicketIssuedConsumer {

	private static final Logger log = LoggerFactory.getLogger(TicketIssuedConsumer.class);

	private final ProcessedEventStore processedEvents;

	private final TicketIssuanceHandler ticketIssuanceHandler;

	private final ObjectMapper objectMapper;

	TicketIssuedConsumer(ProcessedEventStore processedEvents, TicketIssuanceHandler ticketIssuanceHandler,
			ObjectMapper objectMapper) {
		this.processedEvents = processedEvents;
		this.ticketIssuanceHandler = ticketIssuanceHandler;
		this.objectMapper = objectMapper;
	}

	/**
	 * The transaction commits before the Kafka offset does. A crash in between only causes a
	 * redelivery, which is then recognised as a duplicate.
	 */
	@Transactional
	@KafkaListener(topics = "${app.outbox.topic:ticket-issued}")
	public void onTicketIssued(String payload) {
		TicketIssuedEvent event = objectMapper.readValue(payload, TicketIssuedEvent.class);
		if (!processedEvents.markProcessed(event.eventId())) {
			log.info("Skipping duplicate ticket event {}", event.eventId());
			return;
		}
		ticketIssuanceHandler.issueTicket(event);
	}

}
