package com.kubilay.ticketrush.ratelimit;

import java.util.List;

import org.springframework.core.io.ClassPathResource;
import org.springframework.dao.DataAccessException;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.script.DefaultRedisScript;
import org.springframework.stereotype.Component;

@Component
public class TokenBucketRateLimiter {

	private static final String REQUESTED_TOKENS = "1";

	private final StringRedisTemplate redis;

	private final RateLimitProperties properties;

	private final RateLimitFailurePolicy failurePolicy;

	@SuppressWarnings("rawtypes")
	private final DefaultRedisScript<List> script;

	public TokenBucketRateLimiter(StringRedisTemplate redis, RateLimitProperties properties,
			RateLimitFailurePolicy failurePolicy) {
		this.redis = redis;
		this.properties = properties;
		this.failurePolicy = failurePolicy;
		this.script = new DefaultRedisScript<>();
		this.script.setLocation(new ClassPathResource("scripts/token_bucket.lua"));
		this.script.setResultType(List.class);
	}

	public RateLimitDecision tryConsume(String subject) {
		List<?> result;
		try {
			result = redis.execute(script, List.of(properties.keyPrefix() + subject),
					Long.toString(properties.capacity()), Double.toString(properties.refillTokensPerSecond()),
					REQUESTED_TOKENS);
		}
		catch (DataAccessException ex) {
			return failurePolicy.onRedisFailure(ex);
		}
		long retryAfterMillis = (Long) result.get(2);
		return new RateLimitDecision((Long) result.get(0) == 1, (Long) result.get(1),
				Math.ceilDiv(retryAfterMillis, 1000));
	}

}
