package com.kubilay.ticketrush.payment;

import static org.assertj.core.api.Assertions.assertThat;

import com.kubilay.ticketrush.TestcontainersConfiguration;

import java.io.IOException;
import java.math.BigDecimal;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpRequest.BodyPublishers;
import java.net.http.HttpResponse;
import java.net.http.HttpResponse.BodyHandlers;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.time.temporal.ChronoUnit;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CompletionService;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorCompletionService;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.NullSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.SpringBootTest.WebEnvironment;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.context.annotation.Primary;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.jdbc.core.simple.JdbcClient;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

@Import({ TestcontainersConfiguration.class, PaymentIdempotencyIT.GatewayConfiguration.class })
@SpringBootTest(webEnvironment = WebEnvironment.RANDOM_PORT, properties = "app.rate-limit.capacity=100")
class PaymentIdempotencyIT {

	private static final int PARALLEL_REQUESTS = 10;

	private final HttpClient http = HttpClient.newBuilder().version(HttpClient.Version.HTTP_1_1).build();

	private final URI uri;

	private final ObservablePaymentGateway gateway;

	private final JdbcClient jdbc;

	private final StringRedisTemplate redis;

	private final ObjectMapper objectMapper;

	@Autowired
	PaymentIdempotencyIT(@LocalServerPort int port, ObservablePaymentGateway gateway, JdbcClient jdbc,
			StringRedisTemplate redis, ObjectMapper objectMapper) {
		this.uri = URI.create("http://localhost:" + port + "/api/v1/payments/checkout");
		this.gateway = gateway;
		this.jdbc = jdbc;
		this.redis = redis;
		this.objectMapper = objectMapper;
	}

	@BeforeEach
	void resetGateway() {
		gateway.reset();
	}

	@Test
	void parallelDuplicatesChargeOnceAndLaterRequestIsReplayed() throws Exception {
		UUID userId = UUID.randomUUID();
		UUID seatId = seedActiveHold(userId);
		String key = newKey();
		String body = body(seatId, "100.00");
		CountDownLatch start = new CountDownLatch(1);
		CountDownLatch gatewayGate = gateway.pauseCharges();
		HttpResponse<String> winner;

		try (ExecutorService executor = Executors.newFixedThreadPool(PARALLEL_REQUESTS)) {
			CompletionService<HttpResponse<String>> responses = new ExecutorCompletionService<>(executor);
			for (int i = 0; i < PARALLEL_REQUESTS; i++) {
				responses.submit(() -> {
					start.await();
					return checkout(userId.toString(), key, body);
				});
			}
			try {
				start.countDown();
				// The winner is stuck in the gateway, so the first nine responses are the duplicates.
				for (int i = 0; i < PARALLEL_REQUESTS - 1; i++) {
					assertProblem(next(responses), 409, "IDEMPOTENCY_CONFLICT");
				}
			}
			finally {
				gatewayGate.countDown();
			}
			winner = next(responses);
		}

		assertThat(winner.statusCode()).isEqualTo(200);
		assertThat(gateway.charges()).isEqualTo(1);
		PaymentCheckoutResponse paid = parse(winner);
		assertThat(paid.seatId()).isEqualTo(seatId);
		assertThat(paid.userId()).isEqualTo(userId);
		assertThat(paid.seatStatus()).isEqualTo("SOLD");
		assertThat(paid.paymentReference()).isNotBlank();
		assertThat(paid.amount()).isEqualByComparingTo(new BigDecimal("100"));
		assertSeatSoldTo(seatId, userId);
		assertThat(reservationStatus(paid.reservationId())).isEqualTo("CONFIRMED");

		HttpResponse<String> replay = checkout(userId.toString(), key, body);

		assertThat(replay.statusCode()).isEqualTo(200);
		assertThat(parse(replay)).isEqualTo(paid);
		assertThat(gateway.charges()).isEqualTo(1);
	}

	@Test
	void numericallyEqualAmountIsReplayed() throws Exception {
		UUID userId = UUID.randomUUID();
		UUID seatId = seedActiveHold(userId);
		String key = newKey();
		HttpResponse<String> first = checkout(userId.toString(), key, body(seatId, "100"));
		assertThat(first.statusCode()).isEqualTo(200);

		HttpResponse<String> replay = checkout(userId.toString(), key, body(seatId, "100.00"));

		assertThat(replay.statusCode()).isEqualTo(200);
		assertThat(parse(replay)).isEqualTo(parse(first));
		assertThat(gateway.charges()).isEqualTo(1);
	}

	@Test
	void userIdInDifferentCaseIsReplayed() throws Exception {
		UUID userId = UUID.fromString("abcdefab-cdef-4abc-8def-abcdefabcdef");
		UUID seatId = seedActiveHold(userId);
		String key = newKey();
		HttpResponse<String> first = checkout(userId.toString(), key, body(seatId, "100"));
		assertThat(first.statusCode()).isEqualTo(200);

		HttpResponse<String> replay = checkout(userId.toString().toUpperCase(), key, body(seatId, "100"));

		assertThat(replay.statusCode()).isEqualTo(200);
		assertThat(parse(replay)).isEqualTo(parse(first));
		assertThat(gateway.charges()).isEqualTo(1);
	}

	@Test
	void alteredAmountIsRejected() throws Exception {
		UUID userId = UUID.randomUUID();
		UUID seatId = seedActiveHold(userId);
		String key = newKey();
		assertThat(checkout(userId.toString(), key, body(seatId, "100.00")).statusCode()).isEqualTo(200);

		HttpResponse<String> altered = checkout(userId.toString(), key, body(seatId, "150.00"));

		assertProblem(altered, 422, "IDEMPOTENCY_PAYLOAD_MISMATCH");
		assertThat(gateway.charges()).isEqualTo(1);
	}

	@Test
	void expiredHoldIsGoneAndReleasesTheKey() throws Exception {
		UUID userId = UUID.randomUUID();
		UUID seatId = seedHold(userId, Instant.now().minus(1, ChronoUnit.MINUTES));
		String key = newKey();

		HttpResponse<String> response = checkout(userId.toString(), key, body(seatId, "100.00"));

		assertProblem(response, 410, "HOLD_EXPIRED");
		assertNotChargedAndKeyReleased(key);
	}

	@Test
	void seatHeldByAnotherUserIsConflictAndReleasesTheKey() throws Exception {
		UUID seatId = seedActiveHold(UUID.randomUUID());
		String key = newKey();

		HttpResponse<String> response = checkout(UUID.randomUUID().toString(), key, body(seatId, "100.00"));

		assertProblem(response, 409, "SEAT_UNAVAILABLE");
		assertNotChargedAndKeyReleased(key);
	}

	@Test
	void unknownSeatIsNotFoundAndReleasesTheKey() throws Exception {
		String key = newKey();

		HttpResponse<String> response = checkout(UUID.randomUUID().toString(), key,
				body(UUID.randomUUID(), "100.00"));

		assertProblem(response, 404, "SEAT_NOT_FOUND");
		assertNotChargedAndKeyReleased(key);
	}

	@ParameterizedTest
	@NullSource
	@ValueSource(strings = " ")
	void missingOrBlankKeyIsRejected(String key) throws Exception {
		UUID userId = UUID.randomUUID();
		UUID seatId = seedActiveHold(userId);

		assertProblem(checkout(userId.toString(), key, body(seatId, "100.00")), 400, "INVALID_IDEMPOTENCY_KEY");

		assertThat(gateway.charges()).isZero();
	}

	@ParameterizedTest
	@ValueSource(strings = { "tr", "INVALID" })
	void invalidCurrencyIsRejected(String currency) throws Exception {
		UUID userId = UUID.randomUUID();
		UUID seatId = seedActiveHold(userId);

		assertProblem(checkout(userId.toString(), newKey(), body(seatId, "100.00", currency)), 400,
				"VALIDATION_FAILED");

		assertThat(gateway.charges()).isZero();
	}

	private HttpResponse<String> checkout(String userId, String key, String body)
			throws IOException, InterruptedException {
		HttpRequest.Builder request = HttpRequest.newBuilder(uri)
			.header("Content-Type", "application/json")
			.header("X-User-Id", userId)
			.POST(BodyPublishers.ofString(body));
		if (key != null) {
			request.header("Idempotency-Key", key);
		}
		return http.send(request.build(), BodyHandlers.ofString());
	}

	private static HttpResponse<String> next(CompletionService<HttpResponse<String>> responses) throws Exception {
		Future<HttpResponse<String>> response = responses.poll(30, TimeUnit.SECONDS);
		assertThat(response).as("response within 30 seconds").isNotNull();
		return response.get();
	}

	private static String newKey() {
		return UUID.randomUUID().toString();
	}

	private static String body(UUID seatId, String amount) {
		return body(seatId, amount, "EUR");
	}

	private static String body(UUID seatId, String amount, String currency) {
		return """
				{"seatId": "%s", "amount": %s, "currency": "%s"}""".formatted(seatId, amount, currency);
	}

	private PaymentCheckoutResponse parse(HttpResponse<String> response) {
		return objectMapper.readValue(response.body(), PaymentCheckoutResponse.class);
	}

	private void assertProblem(HttpResponse<String> response, int status, String errorCode) {
		assertThat(response.statusCode()).isEqualTo(status);
		assertThat(response.headers().firstValue("Content-Type")).hasValue("application/problem+json");
		JsonNode problem = objectMapper.readTree(response.body());
		assertThat(problem.path("status").asInt()).isEqualTo(status);
		assertThat(problem.path("errorCode").asString()).isEqualTo(errorCode);
	}

	private void assertNotChargedAndKeyReleased(String key) {
		assertThat(gateway.charges()).isZero();
		assertThat(jdbc.sql("SELECT count(*) FROM idempotency_records WHERE idempotency_key = ?")
			.param(key)
			.query(Long.class)
			.single()).isZero();
		assertThat(redis.hasKey("idempotency:lock:" + key)).isFalse();
	}

	private void assertSeatSoldTo(UUID seatId, UUID userId) {
		Map<String, Object> seat = jdbc.sql("SELECT status, held_by, held_until FROM seats WHERE id = ?")
			.param(seatId)
			.query()
			.singleRow();
		assertThat(seat).containsEntry("status", "SOLD").containsEntry("held_by", userId).containsEntry("held_until", null);
	}

	private String reservationStatus(UUID reservationId) {
		return jdbc.sql("SELECT status FROM reservations WHERE id = ?").param(reservationId).query(String.class).single();
	}

	private UUID seedActiveHold(UUID userId) {
		return seedHold(userId, Instant.now().plus(10, ChronoUnit.MINUTES));
	}

	private UUID seedHold(UUID userId, Instant heldUntil) {
		UUID seatId = UUID.randomUUID();
		OffsetDateTime expiresAt = heldUntil.atOffset(ZoneOffset.UTC);
		jdbc.sql("""
				INSERT INTO seats (id, event_id, seat_no, status, held_by, held_until)
				VALUES (?, ?, 'A1', 'HELD', ?, ?)
				""").params(seatId, UUID.randomUUID(), userId, expiresAt).update();
		jdbc.sql("INSERT INTO reservations (id, seat_id, user_id, status, expires_at) VALUES (?, ?, ?, 'ACTIVE', ?)")
			.params(UUID.randomUUID(), seatId, userId, expiresAt)
			.update();
		return seatId;
	}

	@TestConfiguration(proxyBeanMethods = false)
	static class GatewayConfiguration {

		@Bean
		@Primary
		ObservablePaymentGateway observablePaymentGateway(SimulatedPaymentGateway delegate) {
			return new ObservablePaymentGateway(delegate);
		}

	}

	/**
	 * Counts charges and can hold them back, while the real gateway still answers.
	 */
	static class ObservablePaymentGateway implements PaymentGateway {

		private final PaymentGateway delegate;

		private final AtomicInteger charges = new AtomicInteger();

		private volatile CountDownLatch gate = new CountDownLatch(0);

		ObservablePaymentGateway(PaymentGateway delegate) {
			this.delegate = delegate;
		}

		@Override
		public PaymentReceipt charge(UUID userId, UUID seatId, BigDecimal amount, String currency,
				String idempotencyKey) {
			charges.incrementAndGet();
			try {
				if (!gate.await(60, TimeUnit.SECONDS)) {
					throw new IllegalStateException("The test never released the gateway");
				}
			}
			catch (InterruptedException ex) {
				Thread.currentThread().interrupt();
				throw new IllegalStateException(ex);
			}
			return delegate.charge(userId, seatId, amount, currency, idempotencyKey);
		}

		int charges() {
			return charges.get();
		}

		CountDownLatch pauseCharges() {
			gate = new CountDownLatch(1);
			return gate;
		}

		void reset() {
			charges.set(0);
			gate = new CountDownLatch(0);
		}

	}

}
