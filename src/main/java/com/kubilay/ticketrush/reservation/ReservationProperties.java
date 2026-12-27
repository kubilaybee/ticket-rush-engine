package com.kubilay.ticketrush.reservation;

import java.time.Duration;

import jakarta.validation.constraints.NotNull;

import org.hibernate.validator.constraints.time.DurationMin;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.validation.annotation.Validated;

@Validated
@ConfigurationProperties(prefix = "app.reservation")
public record ReservationProperties(@NotNull LockStrategyType defaultStrategy,
		@NotNull @DurationMin(seconds = 1) Duration holdDuration) {

}
