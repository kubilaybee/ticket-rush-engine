package com.kubilay.ticketrush.payment;

import java.util.UUID;

import com.kubilay.ticketrush.idempotency.Idempotent;
import com.kubilay.ticketrush.ratelimit.RateLimited;

import jakarta.validation.Valid;

import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/v1/payments")
public class PaymentCheckoutController {

	private final PaymentCheckoutService paymentCheckoutService;

	public PaymentCheckoutController(PaymentCheckoutService paymentCheckoutService) {
		this.paymentCheckoutService = paymentCheckoutService;
	}

	/**
	 * The key is optional here only because {@link Idempotent} rejects missing, blank and oversized
	 * keys with one consistent error.
	 */
	@RateLimited
	@Idempotent
	@PostMapping("/checkout")
	public ResponseEntity<PaymentCheckoutResponse> checkout(@RequestHeader("X-User-Id") UUID userId,
			@RequestHeader(name = "Idempotency-Key", required = false) String idempotencyKey,
			@Valid @RequestBody PaymentCheckoutRequest request) {
		return ResponseEntity.ok(paymentCheckoutService.checkout(userId, request, idempotencyKey));
	}

}
