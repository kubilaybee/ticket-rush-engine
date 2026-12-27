package com.kubilay.ticketrush.payment;

import java.math.BigDecimal;
import java.util.UUID;

public interface PaymentGateway {

	/**
	 * Charges the user. Implementations must charge at most once per {@code idempotencyKey} and return
	 * the original receipt for repeated calls: a checkout that fails after the charge is retried with
	 * the same key. They must also use a short timeout, because the caller holds a database transaction.
	 */
	PaymentReceipt charge(UUID userId, UUID seatId, BigDecimal amount, String currency, String idempotencyKey);

}
