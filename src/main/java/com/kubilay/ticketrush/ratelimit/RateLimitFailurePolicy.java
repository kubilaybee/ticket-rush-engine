package com.kubilay.ticketrush.ratelimit;

import com.kubilay.ticketrush.common.error.ServiceUnavailableException;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.dao.DataAccessException;
import org.springframework.stereotype.Component;

/**
 * Fail-closed: without Redis the limit cannot be enforced, so protected endpoints reject requests.
 */
@Component
public class RateLimitFailurePolicy {

	private static final Logger log = LoggerFactory.getLogger(RateLimitFailurePolicy.class);

	RateLimitDecision onRedisFailure(DataAccessException ex) {
		log.error("Rate limiter cannot reach Redis, rejecting the request: {}", ex.getMessage());
		throw new ServiceUnavailableException("RATE_LIMITER_UNAVAILABLE",
				"The service is temporarily unavailable. Please try again later.", ex);
	}

}
