package com.kubilay.ticketrush.ratelimit;

import static org.assertj.core.api.Assertions.assertThat;

import com.kubilay.ticketrush.TestcontainersConfiguration;

import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.net.http.HttpResponse.BodyHandlers;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.stream.IntStream;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.SpringBootTest.WebEnvironment;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.context.annotation.Import;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RestController;

@Import({ TestcontainersConfiguration.class, RateLimitIT.ProtectedController.class })
@SpringBootTest(webEnvironment = WebEnvironment.RANDOM_PORT,
		properties = { "app.rate-limit.capacity=10", "app.rate-limit.refill-tokens-per-second=0.001",
				"app.rate-limit.redis-command-timeout=10s" })
class RateLimitIT {

	private static final int CAPACITY = 10;

	private static final int REQUESTS = 50;

	private final HttpClient http = HttpClient.newBuilder().version(HttpClient.Version.HTTP_1_1).build();

	private final URI uri;

	@Autowired
	RateLimitIT(@LocalServerPort int port) {
		this.uri = URI.create("http://localhost:" + port + "/test/rate-limited");
	}

	@Test
	void parallelBurstPassesExactlyCapacity() throws Exception {
		String userId = UUID.randomUUID().toString();
		CountDownLatch ready = new CountDownLatch(REQUESTS);
		CountDownLatch start = new CountDownLatch(1);
		List<HttpResponse<String>> responses = new ArrayList<>();

		try (ExecutorService executor = Executors.newFixedThreadPool(REQUESTS)) {
			List<Future<HttpResponse<String>>> futures = IntStream.range(0, REQUESTS)
				.mapToObj(i -> executor.submit(() -> {
					ready.countDown();
					start.await();
					return send(userId);
				}))
				.toList();
			assertThat(ready.await(10, TimeUnit.SECONDS)).isTrue();
			start.countDown();
			for (Future<HttpResponse<String>> future : futures) {
				responses.add(future.get(30, TimeUnit.SECONDS));
			}
		}

		List<HttpResponse<String>> allowed = responses.stream().filter(r -> r.statusCode() == 200).toList();
		List<HttpResponse<String>> rejected = responses.stream().filter(r -> r.statusCode() == 429).toList();

		assertThat(allowed).hasSize(CAPACITY);
		assertThat(rejected).hasSize(REQUESTS - CAPACITY);
		// Every allowed request saw a different balance, so no token was spent twice.
		assertThat(allowed).extracting(r -> r.headers().firstValue("X-RateLimit-Remaining").orElseThrow())
			.containsExactlyInAnyOrder("9", "8", "7", "6", "5", "4", "3", "2", "1", "0");
		assertThat(rejected).allSatisfy(response -> {
			assertThat(response.headers().firstValue("Content-Type")).hasValue("application/problem+json");
			assertThat(response.headers().firstValueAsLong("Retry-After").orElseThrow()).isGreaterThanOrEqualTo(1);
			assertThat(response.body()).contains("\"status\":429", "\"errorCode\":\"RATE_LIMIT_EXCEEDED\"");
		});
	}

	@Test
	void exhaustedUserDoesNotBlockAnotherUser() throws Exception {
		String userA = UUID.randomUUID().toString();
		String userB = UUID.randomUUID().toString();

		for (int i = 0; i < CAPACITY; i++) {
			assertThat(send(userA).statusCode()).isEqualTo(200);
		}

		assertThat(send(userA).statusCode()).isEqualTo(429);
		assertThat(send(userB).statusCode()).isEqualTo(200);
	}

	private HttpResponse<String> send(String userId) throws IOException, InterruptedException {
		return http.send(HttpRequest.newBuilder(uri).header("X-User-Id", userId).build(), BodyHandlers.ofString());
	}

	@RestController
	static class ProtectedController {

		@RateLimited
		@GetMapping("/test/rate-limited")
		String get() {
			return "ok";
		}

	}

}
