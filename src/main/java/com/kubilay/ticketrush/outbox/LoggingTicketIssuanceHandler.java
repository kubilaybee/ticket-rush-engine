package com.kubilay.ticketrush.outbox;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;

@Component
class LoggingTicketIssuanceHandler implements TicketIssuanceHandler {

	private static final Logger log = LoggerFactory.getLogger(LoggingTicketIssuanceHandler.class);

	@Override
	public void issueTicket(TicketIssuedEvent event) {
		log.info("Ticket issued for reservation {} (seat {})", event.reservationId(), event.seatId());
	}

}
