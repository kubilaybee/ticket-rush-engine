package com.kubilay.ticketrush.payment;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.UUID;

public record PaymentCheckoutResponse(UUID reservationId, UUID seatId, UUID userId, String seatStatus,
		String paymentReference, BigDecimal amount, String currency, Instant confirmedAt) {

}
