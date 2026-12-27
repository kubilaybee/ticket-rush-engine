package com.kubilay.ticketrush.outbox;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.UUID;

public record TicketIssuedEvent(UUID eventId, UUID reservationId, UUID seatId, UUID userId, String paymentReference,
		BigDecimal amount, String currency, Instant issuedAt) {

}
