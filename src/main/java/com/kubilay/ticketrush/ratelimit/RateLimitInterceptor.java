package com.kubilay.ticketrush.ratelimit;

import com.kubilay.ticketrush.common.error.RateLimitExceededException;

import jakarta.servlet.DispatcherType;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;

import org.springframework.core.annotation.AnnotatedElementUtils;
import org.springframework.stereotype.Component;
import org.springframework.util.StringUtils;
import org.springframework.web.method.HandlerMethod;
import org.springframework.web.servlet.HandlerInterceptor;

@Component
public class RateLimitInterceptor implements HandlerInterceptor {

	static final String USER_ID_HEADER = "X-User-Id";

	static final String REMAINING_HEADER = "X-RateLimit-Remaining";

	private static final int MAX_USER_ID_LENGTH = 64;

	private final TokenBucketRateLimiter rateLimiter;

	public RateLimitInterceptor(TokenBucketRateLimiter rateLimiter) {
		this.rateLimiter = rateLimiter;
	}

	@Override
	public boolean preHandle(HttpServletRequest request, HttpServletResponse response, Object handler) {
		// Async handlers are dispatched twice; only the original request may consume a token.
		if (request.getDispatcherType() != DispatcherType.REQUEST || !isRateLimited(handler)) {
			return true;
		}
		RateLimitDecision decision = rateLimiter.tryConsume(resolveSubject(request));
		if (!decision.allowed()) {
			throw new RateLimitExceededException(decision.retryAfterSeconds());
		}
		response.setHeader(REMAINING_HEADER, Long.toString(decision.remainingTokens()));
		return true;
	}

	private static boolean isRateLimited(Object handler) {
		return handler instanceof HandlerMethod method && (method.hasMethodAnnotation(RateLimited.class)
				|| AnnotatedElementUtils.hasAnnotation(method.getBeanType(), RateLimited.class));
	}

	private static String resolveSubject(HttpServletRequest request) {
		String userId = request.getHeader(USER_ID_HEADER);
		// The header is client input: oversized values must not become Redis keys.
		if (StringUtils.hasText(userId) && userId.length() <= MAX_USER_ID_LENGTH) {
			return "user:" + userId.strip();
		}
		return "ip:" + request.getRemoteAddr();
	}

}
