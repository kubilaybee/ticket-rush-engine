package com.kubilay.ticketrush.common.error;

import org.springframework.http.HttpStatus;

public class RateLimitExceededException extends ApiException {

	private final long retryAfterSeconds;

	public RateLimitExceededException(long retryAfterSeconds) {
		super(HttpStatus.TOO_MANY_REQUESTS, "RATE_LIMIT_EXCEEDED", "Too many requests. Please try again later.", null);
		this.retryAfterSeconds = Math.max(1, retryAfterSeconds);
	}

	public long getRetryAfterSeconds() {
		return retryAfterSeconds;
	}

	// Thrown for most requests during a bot burst, where capturing stack traces is wasted CPU.
	@Override
	public synchronized Throwable fillInStackTrace() {
		return this;
	}

}
