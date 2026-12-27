package com.kubilay.ticketrush;

import static org.assertj.core.api.Assertions.assertThat;

import java.sql.SQLException;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.TimeUnit;

import org.apache.kafka.clients.consumer.Consumer;
import org.apache.kafka.clients.consumer.ConsumerRecord;
import org.apache.kafka.common.TopicPartition;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.SpringBootTest.WebEnvironment;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.context.annotation.Import;
import org.springframework.core.ParameterizedTypeReference;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.kafka.core.ConsumerFactory;
import org.springframework.kafka.core.KafkaTemplate;
import org.springframework.kafka.test.utils.KafkaTestUtils;
import org.springframework.test.web.servlet.client.RestTestClient;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * The unreachable addresses below outrank .env and OS environment variables, so these tests
 * can only pass when every connection comes from the containers' {@code @ServiceConnection}.
 */
@Import({ TestcontainersConfiguration.class, InfrastructureIT.FailingController.class })
@SpringBootTest(webEnvironment = WebEnvironment.RANDOM_PORT,
		properties = { "DB_HOST=localhost", "DB_PORT=1", "REDIS_HOST=localhost", "REDIS_PORT=1",
				"KAFKA_BOOTSTRAP_SERVERS=localhost:1" })
class InfrastructureIT {

	private final JdbcClient jdbc;

	private final StringRedisTemplate redis;

	private final KafkaTemplate<String, String> kafka;

	private final ConsumerFactory<String, String> consumerFactory;

	private final RestTestClient http;

	@Autowired
	InfrastructureIT(JdbcClient jdbc, StringRedisTemplate redis, KafkaTemplate<String, String> kafka,
			ConsumerFactory<String, String> consumerFactory, @LocalServerPort int port) {
		this.jdbc = jdbc;
		this.redis = redis;
		this.kafka = kafka;
		this.consumerFactory = consumerFactory;
		this.http = RestTestClient.bindToServer().baseUrl("http://localhost:" + port).build();
	}

	@Test
	void flywayAppliesInitialSchema() {
		assertThat(jdbc.sql("SELECT script FROM flyway_schema_history WHERE success ORDER BY installed_rank")
			.query(String.class)
			.list()).containsExactly("V1__init_schema.sql");

		assertThat(jdbc.sql("SELECT table_name FROM information_schema.tables WHERE table_schema = 'public'")
			.query(String.class)
			.list()).containsExactlyInAnyOrder("flyway_schema_history", "seats", "reservations",
					"idempotency_records", "outbox_events", "processed_events");
	}

	@Test
	void redisStoresAndReturnsValue() {
		String key = "it:" + UUID.randomUUID();

		redis.opsForValue().set(key, "hello-redis", Duration.ofMinutes(1));

		assertThat(redis.opsForValue().get(key)).isEqualTo("hello-redis");
	}

	@Test
	void kafkaDeliversProducedRecord() throws Exception {
		String topic = "it-" + UUID.randomUUID();

		var sent = kafka.send(topic, "key", "hello-kafka").get(30, TimeUnit.SECONDS).getRecordMetadata();

		try (Consumer<String, String> consumer = consumerFactory.createConsumer("it", "")) {
			TopicPartition partition = new TopicPartition(topic, sent.partition());
			consumer.assign(List.of(partition));
			consumer.seek(partition, sent.offset());

			ConsumerRecord<String, String> received = KafkaTestUtils.getSingleRecord(consumer, topic,
					Duration.ofSeconds(30));

			assertThat(received.key()).isEqualTo("key");
			assertThat(received.value()).isEqualTo("hello-kafka");
		}
	}

	@Test
	void unhandledExceptionReturnsProblemDetailWithoutInternals() {
		Map<String, Object> body = http.get()
			.uri("/test/unhandled")
			.exchange()
			.expectStatus()
			.isEqualTo(500)
			.expectHeader()
			.contentTypeCompatibleWith(MediaType.APPLICATION_PROBLEM_JSON)
			.expectBody(new ParameterizedTypeReference<Map<String, Object>>() {
			})
			.returnResult()
			.getResponseBody();

		assertThat(body).containsOnlyKeys("title", "status", "detail", "errorCode", "timestamp")
			.containsEntry("title", "Internal Server Error")
			.containsEntry("status", 500)
			.containsEntry("detail", "An unexpected error occurred. Please try again later.")
			.containsEntry("errorCode", "INTERNAL_ERROR");
		assertThat(Instant.parse((String) body.get("timestamp"))).isBetween(Instant.now().minusSeconds(60),
				Instant.now().plusSeconds(1));
		assertThat(body.toString()).doesNotContainIgnoringCase("exception", "select", "secret", "com.kubilay",
				"java.", "org.springframework");
	}

	@RestController
	static class FailingController {

		@GetMapping("/test/unhandled")
		void fail() {
			throw new IllegalStateException("secret internal state",
					new SQLException("SELECT secret FROM seats failed"));
		}

	}

}
