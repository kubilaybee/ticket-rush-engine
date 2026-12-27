package com.kubilay.ticketrush.payment;

import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.util.UUID;

import org.springframework.stereotype.Component;

/**
 * Moves no money. The reference is derived from the key, so repeated calls return the same receipt.
 */
@Component
public class SimulatedPaymentGateway implements PaymentGateway {

	@Override
	public PaymentReceipt charge(UUID userId, UUID seatId, BigDecimal amount, String currency, String idempotencyKey) {
		return new PaymentReceipt("SIM-" + UUID.nameUUIDFromBytes(idempotencyKey.getBytes(StandardCharsets.UTF_8)));
	}

}
