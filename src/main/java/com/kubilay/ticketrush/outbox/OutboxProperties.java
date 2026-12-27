package com.kubilay.ticketrush.outbox;

import java.time.Duration;

import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;

import org.hibernate.validator.constraints.time.DurationMin;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.validation.annotation.Validated;

/**
 * @param enabled whether the relay polls on a schedule; events are written either way
 */
@Validated
@ConfigurationProperties(prefix = "app.outbox")
public record OutboxProperties(boolean enabled, @NotBlank String topic, @Min(1) int batchSize,
		@NotNull @DurationMin(millis = 1) Duration pollDelay,
		@NotNull @DurationMin(seconds = 1) Duration publishTimeout) {

}
