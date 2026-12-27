package com.kubilay.ticketrush.ratelimit;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.net.http.HttpResponse.BodyHandlers;
import java.time.Duration;
import java.util.UUID;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.SpringBootTest.WebEnvironment;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.boot.testcontainers.service.connection.ServiceConnection;
import org.springframework.context.annotation.Import;
import org.springframework.test.annotation.DirtiesContext;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RestController;
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.postgresql.PostgreSQLContainer;

/**
 * Owns its containers and discards its context, because it stops Redis.
 */
@Testcontainers
@DirtiesContext
@Import(RateLimitFailClosedIT.ProtectedController.class)
@SpringBootTest(webEnvironment = WebEnvironment.RANDOM_PORT,
		properties = { "app.rate-limit.redis-command-timeout=1s", "KAFKA_BOOTSTRAP_SERVERS=localhost:1" })
class RateLimitFailClosedIT {

	@Container
	@ServiceConnection
	static final PostgreSQLContainer postgresContainer = new PostgreSQLContainer("postgres:16-alpine");

	@Container
	@ServiceConnection(name = "redis")
	static final GenericContainer<?> redisContainer = new GenericContainer<>("redis:7-alpine")
		.withExposedPorts(6379);

	private final HttpClient http = HttpClient.newBuilder().version(HttpClient.Version.HTTP_1_1).build();

	private final URI uri;

	@Autowired
	RateLimitFailClosedIT(@LocalServerPort int port) {
		this.uri = URI.create("http://localhost:" + port + "/test/fail-closed");
	}

	@Test
	void rejectsQuicklyWithoutLeakingInternalsWhenRedisIsDown() throws Exception {
		assertThat(send().statusCode()).isEqualTo(200);
		String redisAddress = redisContainer.getHost() + ":" + redisContainer.getFirstMappedPort();

		redisContainer.stop();

		long startedAt = System.nanoTime();
		HttpResponse<String> response = send();
		Duration elapsed = Duration.ofNanos(System.nanoTime() - startedAt);

		assertThat(response.statusCode()).isEqualTo(503);
		assertThat(elapsed).isLessThan(Duration.ofSeconds(5));
		assertThat(response.headers().firstValue("Content-Type")).hasValue("application/problem+json");
		assertThat(response.headers().firstValue("X-RateLimit-Remaining")).isEmpty();
		assertThat(response.body()).contains("\"status\":503", "\"errorCode\":\"RATE_LIMITER_UNAVAILABLE\"")
			.doesNotContain(redisAddress)
			.doesNotContainIgnoringCase("redis", "lettuce", "exception", "com.kubilay", "org.springframework", "java.");
	}

	private HttpResponse<String> send() throws IOException, InterruptedException {
		return http.send(HttpRequest.newBuilder(uri).header("X-User-Id", UUID.randomUUID().toString()).build(),
				BodyHandlers.ofString());
	}

	@RestController
	static class ProtectedController {

		@RateLimited
		@GetMapping("/test/fail-closed")
		String get() {
			return "ok";
		}

	}

}
