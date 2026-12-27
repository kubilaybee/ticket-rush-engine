package com.kubilay.ticketrush.outbox;

import java.util.Map;

import org.apache.kafka.clients.producer.ProducerConfig;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.boot.kafka.autoconfigure.DefaultKafkaProducerFactoryCustomizer;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.kafka.listener.DefaultErrorHandler;
import org.springframework.scheduling.annotation.EnableScheduling;
import org.springframework.util.backoff.ExponentialBackOff;
import tools.jackson.core.JacksonException;

@Configuration(proxyBeanMethods = false)
@EnableScheduling
@EnableConfigurationProperties(OutboxProperties.class)
class OutboxConfiguration {

	/**
	 * By default the producer blocks for 60 seconds while the broker is unreachable, and keeps
	 * retrying a record for 2 minutes after the relay has given up on it.
	 */
	@Bean
	DefaultKafkaProducerFactoryCustomizer publishTimeouts(OutboxProperties properties) {
		int timeoutMillis = Math.toIntExact(properties.publishTimeout().toMillis());
		return factory -> factory.updateConfigs(Map.of(ProducerConfig.MAX_BLOCK_MS_CONFIG, timeoutMillis,
				ProducerConfig.DELIVERY_TIMEOUT_MS_CONFIG, timeoutMillis, ProducerConfig.REQUEST_TIMEOUT_MS_CONFIG,
				timeoutMillis / 2, ProducerConfig.LINGER_MS_CONFIG, 0));
	}

	/**
	 * By default a record is dropped after 10 quick attempts, which would lose a paid ticket. Retry
	 * until it succeeds, and skip only records that can never be parsed.
	 */
	@Bean
	DefaultErrorHandler kafkaErrorHandler() {
		ExponentialBackOff backOff = new ExponentialBackOff(1_000, 2);
		backOff.setMaxInterval(30_000);
		DefaultErrorHandler errorHandler = new DefaultErrorHandler(backOff);
		errorHandler.addNotRetryableExceptions(JacksonException.class);
		return errorHandler;
	}

}
