package com.kubilay.ticketrush.payment;

import java.math.BigDecimal;
import java.util.UUID;

import jakarta.validation.constraints.Digits;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Positive;

public record PaymentCheckoutRequest(@NotNull UUID seatId,
		@NotNull @Positive @Digits(integer = 12, fraction = 4) BigDecimal amount, @NotBlank String currency) {

}
