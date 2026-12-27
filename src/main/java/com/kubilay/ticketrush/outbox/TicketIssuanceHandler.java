package com.kubilay.ticketrush.outbox;

public interface TicketIssuanceHandler {

	/**
	 * Runs inside the transaction that records the event as processed. Throwing rolls it back and the
	 * event is delivered again, so effects outside the database can happen more than once.
	 */
	void issueTicket(TicketIssuedEvent event);

}
