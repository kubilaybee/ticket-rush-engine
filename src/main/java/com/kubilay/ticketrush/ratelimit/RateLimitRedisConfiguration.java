package com.kubilay.ticketrush.ratelimit;

import io.lettuce.core.SocketOptions;

import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.boot.data.redis.autoconfigure.LettuceClientConfigurationBuilderCustomizer;
import org.springframework.boot.data.redis.autoconfigure.LettuceClientOptionsBuilderCustomizer;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/**
 * Lettuce waits 60 seconds by default, which would pile up request threads while Redis is down.
 * These timeouts apply to the application's shared Redis connection.
 */
@Configuration(proxyBeanMethods = false)
@EnableConfigurationProperties(RateLimitProperties.class)
class RateLimitRedisConfiguration {

	@Bean
	LettuceClientConfigurationBuilderCustomizer redisCommandTimeout(RateLimitProperties properties) {
		return builder -> builder.commandTimeout(properties.redisCommandTimeout());
	}

	@Bean
	LettuceClientOptionsBuilderCustomizer redisConnectTimeout(RateLimitProperties properties) {
		return builder -> builder
			.socketOptions(SocketOptions.builder().connectTimeout(properties.redisCommandTimeout()).build());
	}

}
