package com.kubilay.ticketrush.ratelimit;

public record RateLimitDecision(boolean allowed, long remainingTokens, long retryAfterSeconds) {

}
