package com.kubilay.ticketrush.ratelimit;

import java.time.Duration;

import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Positive;

import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.validation.annotation.Validated;

@Validated
@ConfigurationProperties(prefix = "app.rate-limit")
public record RateLimitProperties(@Min(1) long capacity, @Positive double refillTokensPerSecond,
		@NotBlank String keyPrefix, @NotNull Duration redisCommandTimeout) {

}
