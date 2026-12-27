package com.kubilay.ticketrush.outbox;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.math.BigDecimal;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpRequest.BodyPublishers;
import java.net.http.HttpResponse;
import java.net.http.HttpResponse.BodyHandlers;
import java.time.Duration;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.time.temporal.ChronoUnit;
import java.util.List;
import java.util.Queue;
import java.util.UUID;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.function.BooleanSupplier;

import org.apache.kafka.clients.producer.RecordMetadata;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.SpringBootTest.WebEnvironment;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.boot.testcontainers.service.connection.ServiceConnection;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.context.annotation.Primary;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.kafka.config.KafkaListenerEndpointRegistry;
import org.springframework.kafka.core.KafkaTemplate;
import org.springframework.scheduling.concurrent.ThreadPoolTaskScheduler;
import org.springframework.test.annotation.DirtiesContext;
import org.springframework.transaction.support.TransactionTemplate;
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.kafka.KafkaContainer;
import org.testcontainers.postgresql.PostgreSQLContainer;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

/**
 * Owns its containers and discards its context, because it freezes Kafka.
 */
@Testcontainers
@DirtiesContext
@Import(OutboxRelayFaultToleranceIT.HandlerConfiguration.class)
@SpringBootTest(webEnvironment = WebEnvironment.RANDOM_PORT, properties = { "app.outbox.poll-delay=250ms",
		"app.outbox.publish-timeout=2s", "app.rate-limit.capacity=100" })
class OutboxRelayFaultToleranceIT {

	private static final Duration TIMEOUT = Duration.ofSeconds(30);

	private static final Duration POLL_INTERVAL = Duration.ofMillis(50);

	@Container
	@ServiceConnection
	static final PostgreSQLContainer postgresContainer = new PostgreSQLContainer("postgres:16-alpine");

	@Container
	@ServiceConnection(name = "redis")
	static final GenericContainer<?> redisContainer = new GenericContainer<>("redis:7-alpine")
		.withExposedPorts(6379);

	@Container
	@ServiceConnection
	static final KafkaContainer kafkaContainer = new KafkaContainer("apache/kafka:3.8.0");

	private final HttpClient http = HttpClient.newBuilder().version(HttpClient.Version.HTTP_1_1).build();

	private final URI uri;

	@Autowired
	private ObservableTicketIssuanceHandler handler;

	@Autowired
	private OutboxKafkaRelay outboxKafkaRelay;

	@Autowired
	private OutboxEventStore outboxEventStore;

	@Autowired
	private OutboxProperties outboxProperties;

	@Autowired
	private KafkaTemplate<String, String> kafkaTemplate;

	@Autowired
	private KafkaListenerEndpointRegistry kafkaListeners;

	@Autowired
	private ThreadPoolTaskScheduler taskScheduler;

	@Autowired
	private TransactionTemplate transaction;

	@Autowired
	private JdbcClient jdbc;

	@Autowired
	private ObjectMapper objectMapper;

	@Autowired
	OutboxRelayFaultToleranceIT(@LocalServerPort int port) {
		this.uri = URI.create("http://localhost:" + port + "/api/v1/payments/checkout");
	}

	@BeforeEach
	void awaitConsumerAssignment() {
		await("the consumer to be assigned a partition", () -> kafkaListeners.getListenerContainers()
			.stream()
			.allMatch(container -> container.getAssignedPartitions() != null
					&& !container.getAssignedPartitions().isEmpty()));
	}

	@Test
	void checkoutIsRelayedAndIssuedExactlyOnce() throws Exception {
		Hold hold = seedActiveHold();

		String paymentReference = checkout(hold);

		assertSold(hold);
		UUID eventId = eventIdFor(hold.seatId());
		awaitIssued(eventId);
		awaitSentinel(hold.seatId());
		assertThat(handler.eventsWithId(eventId)).singleElement().satisfies(event -> {
			assertThat(event.reservationId()).isEqualTo(hold.reservationId());
			assertThat(event.seatId()).isEqualTo(hold.seatId());
			assertThat(event.userId()).isEqualTo(hold.userId());
			assertThat(event.paymentReference()).isEqualTo(paymentReference);
			assertThat(event.amount()).isEqualByComparingTo(new BigDecimal("149.90"));
			assertThat(event.currency()).isEqualTo("EUR");
		});
	}

	@Test
	void checkoutSurvivesKafkaOutageAndTicketIsIssuedAfterRecovery() throws Exception {
		Hold hold = seedActiveHold();
		UUID eventId;

		kafkaContainer.getDockerClient().pauseContainerCmd(kafkaContainer.getContainerId()).exec();
		try {
			checkout(hold);

			assertSold(hold);
			eventId = eventIdFor(hold.seatId());
			assertThat(outboxStatus(eventId)).isEqualTo("PENDING");

			// Otherwise relayBatch() could return 0 only because the scheduled relay has locked the row.
			pauseScheduledRelay();
			try {
				assertThat(outboxKafkaRelay.relayBatch()).isZero();
			}
			finally {
				taskScheduler.start();
			}
			assertThat(outboxStatus(eventId)).isEqualTo("PENDING");
			assertThat(handler.eventsWithId(eventId)).isEmpty();
		}
		finally {
			kafkaContainer.getDockerClient().unpauseContainerCmd(kafkaContainer.getContainerId()).exec();
		}

		awaitIssued(eventId);
		// A send that timed out may still have reached the broker, so wait for possible duplicates too.
		awaitSentinel(hold.seatId());
		assertThat(handler.eventsWithId(eventId)).hasSize(1);
	}

	@Test
	void redeliveredEventIsIssuedOnlyOnce() throws Exception {
		Hold hold = seedActiveHold();
		checkout(hold);
		UUID eventId = eventIdFor(hold.seatId());
		awaitIssued(eventId);
		assertThat(handler.eventsWithId(eventId)).hasSize(1);
		String payload = jdbc.sql("SELECT payload::text FROM outbox_events WHERE id = ?")
			.param(eventId)
			.query(String.class)
			.single();

		RecordMetadata firstDuplicate = publish(hold.seatId(), payload);
		RecordMetadata secondDuplicate = publish(hold.seatId(), payload);
		RecordMetadata sentinel = awaitSentinel(hold.seatId());

		assertThat(List.of(firstDuplicate.partition(), secondDuplicate.partition()))
			.containsOnly(sentinel.partition());
		assertThat(sentinel.offset()).isGreaterThan(secondDuplicate.offset());
		assertThat(handler.eventsWithId(eventId)).hasSize(1);
	}

	@Test
	void concurrentRelayWorkersClaimDifferentRows() throws Exception {
		// The oldest rows are claimed first, so rows of other tests cannot get in the way.
		TicketIssuedEvent oldest = newEvent(UUID.randomUUID(), Instant.EPOCH);
		TicketIssuedEvent secondOldest = newEvent(UUID.randomUUID(), Instant.EPOCH.plusSeconds(1));
		CountDownLatch firstClaimed = new CountDownLatch(1);
		CountDownLatch release = new CountDownLatch(1);

		pauseScheduledRelay();
		try (ExecutorService executor = Executors.newFixedThreadPool(2)) {
			transaction.executeWithoutResult(status -> {
				outboxEventStore.add(oldest);
				outboxEventStore.add(secondOldest);
			});
			try {
				Future<List<UUID>> worker1 = executor.submit(() -> transaction.execute(status -> {
					List<UUID> claimed = claimOne();
					firstClaimed.countDown();
					awaitRelease(release);
					return claimed;
				}));
				assertThat(firstClaimed.await(10, TimeUnit.SECONDS)).as("worker 1 claimed a row").isTrue();

				Future<List<UUID>> worker2 = executor.submit(() -> transaction.execute(status -> claimOne()));
				List<UUID> claimedByWorker2 = worker2.get(5, TimeUnit.SECONDS);

				assertThat(worker1.isDone()).as("worker 1 has released its lock").isFalse();
				release.countDown();
				List<UUID> claimedByWorker1 = worker1.get(10, TimeUnit.SECONDS);
				assertThat(claimedByWorker1).containsExactly(oldest.eventId());
				assertThat(claimedByWorker2).containsExactly(secondOldest.eventId());
			}
			finally {
				release.countDown();
			}
		}
		finally {
			jdbc.sql("DELETE FROM outbox_events WHERE id IN (?, ?)")
				.params(oldest.eventId(), secondOldest.eventId())
				.update();
			taskScheduler.start();
		}
	}

	private List<UUID> claimOne() {
		return outboxEventStore.claimPending(1).stream().map(OutboxEvent::id).toList();
	}

	private static void awaitRelease(CountDownLatch release) {
		try {
			if (!release.await(30, TimeUnit.SECONDS)) {
				throw new IllegalStateException("The test never released worker 1");
			}
		}
		catch (InterruptedException ex) {
			Thread.currentThread().interrupt();
			throw new IllegalStateException(ex);
		}
	}

	/**
	 * Returns once a running relay poll has finished. {@code taskScheduler.start()} resumes polling.
	 */
	private void pauseScheduledRelay() throws InterruptedException {
		CountDownLatch idle = new CountDownLatch(1);
		taskScheduler.stop(idle::countDown);
		if (!idle.await(TIMEOUT.toSeconds(), TimeUnit.SECONDS)) {
			taskScheduler.start();
			throw new AssertionError("The scheduled relay did not become idle");
		}
	}

	private String checkout(Hold hold) throws IOException, InterruptedException {
		HttpRequest request = HttpRequest.newBuilder(uri)
			.header("Content-Type", "application/json")
			.header("X-User-Id", hold.userId().toString())
			.header("Idempotency-Key", UUID.randomUUID().toString())
			.POST(BodyPublishers.ofString("""
					{"seatId": "%s", "amount": 149.90, "currency": "EUR"}""".formatted(hold.seatId())))
			.build();
		HttpResponse<String> response = http.send(request, BodyHandlers.ofString());
		assertThat(response.statusCode()).as(response.body()).isEqualTo(200);
		JsonNode body = objectMapper.readTree(response.body());
		return body.path("paymentReference").asString();
	}

	private void assertSold(Hold hold) {
		assertThat(jdbc.sql("SELECT status FROM seats WHERE id = ?")
			.param(hold.seatId())
			.query(String.class)
			.single()).isEqualTo("SOLD");
		assertThat(jdbc.sql("SELECT status FROM reservations WHERE id = ?")
			.param(hold.reservationId())
			.query(String.class)
			.single()).isEqualTo("CONFIRMED");
	}

	private UUID eventIdFor(UUID seatId) {
		return jdbc.sql("SELECT id FROM outbox_events WHERE aggregate_id = ?")
			.param(seatId.toString())
			.query(UUID.class)
			.single();
	}

	private String outboxStatus(UUID eventId) {
		return jdbc.sql("SELECT status FROM outbox_events WHERE id = ?").param(eventId).query(String.class).single();
	}

	private boolean isProcessed(UUID eventId) {
		return jdbc.sql("SELECT count(*) FROM processed_events WHERE event_id = ?")
			.param(eventId)
			.query(Long.class)
			.single() == 1;
	}

	private void awaitIssued(UUID eventId) {
		await("event " + eventId + " to be published, processed and issued",
				() -> outboxStatus(eventId).equals("PUBLISHED") && isProcessed(eventId)
						&& !handler.eventsWithId(eventId).isEmpty());
	}

	/**
	 * Publishes a new event with the same partition key. Once it is issued, everything published
	 * before it for that seat has been consumed.
	 */
	private RecordMetadata awaitSentinel(UUID seatId) throws Exception {
		TicketIssuedEvent sentinel = newEvent(seatId, Instant.now());
		RecordMetadata metadata = publish(seatId, objectMapper.writeValueAsString(sentinel));
		await("the sentinel event to be issued", () -> !handler.eventsWithId(sentinel.eventId()).isEmpty());
		return metadata;
	}

	private RecordMetadata publish(UUID seatId, String payload) throws Exception {
		return kafkaTemplate.send(outboxProperties.topic(), seatId.toString(), payload)
			.get(10, TimeUnit.SECONDS)
			.getRecordMetadata();
	}

	private static TicketIssuedEvent newEvent(UUID seatId, Instant issuedAt) {
		return new TicketIssuedEvent(UUID.randomUUID(), UUID.randomUUID(), seatId, UUID.randomUUID(), "SIM-test",
				new BigDecimal("10.00"), "EUR", issuedAt);
	}

	private static void await(String description, BooleanSupplier condition) {
		long deadline = System.nanoTime() + TIMEOUT.toNanos();
		while (!condition.getAsBoolean()) {
			if (System.nanoTime() - deadline > 0) {
				throw new AssertionError("Timed out after " + TIMEOUT + " waiting for " + description);
			}
			try {
				Thread.sleep(POLL_INTERVAL);
			}
			catch (InterruptedException ex) {
				Thread.currentThread().interrupt();
				throw new AssertionError("Interrupted while waiting for " + description, ex);
			}
		}
	}

	private Hold seedActiveHold() {
		Hold hold = new Hold(UUID.randomUUID(), UUID.randomUUID(), UUID.randomUUID());
		OffsetDateTime expiresAt = Instant.now().plus(10, ChronoUnit.MINUTES).atOffset(ZoneOffset.UTC);
		jdbc.sql("""
				INSERT INTO seats (id, event_id, seat_no, status, held_by, held_until)
				VALUES (?, ?, 'A1', 'HELD', ?, ?)
				""").params(hold.seatId(), UUID.randomUUID(), hold.userId(), expiresAt).update();
		jdbc.sql("INSERT INTO reservations (id, seat_id, user_id, status, expires_at) VALUES (?, ?, ?, 'ACTIVE', ?)")
			.params(hold.reservationId(), hold.seatId(), hold.userId(), expiresAt)
			.update();
		return hold;
	}

	private record Hold(UUID seatId, UUID userId, UUID reservationId) {

	}

	@TestConfiguration(proxyBeanMethods = false)
	static class HandlerConfiguration {

		@Bean
		@Primary
		ObservableTicketIssuanceHandler observableTicketIssuanceHandler(LoggingTicketIssuanceHandler delegate) {
			return new ObservableTicketIssuanceHandler(delegate);
		}

	}

	/**
	 * Records every invocation. Tests use their own event ids, so nothing needs to be reset.
	 */
	static class ObservableTicketIssuanceHandler implements TicketIssuanceHandler {

		private final TicketIssuanceHandler delegate;

		private final Queue<TicketIssuedEvent> issued = new ConcurrentLinkedQueue<>();

		ObservableTicketIssuanceHandler(TicketIssuanceHandler delegate) {
			this.delegate = delegate;
		}

		@Override
		public void issueTicket(TicketIssuedEvent event) {
			issued.add(event);
			delegate.issueTicket(event);
		}

		List<TicketIssuedEvent> eventsWithId(UUID eventId) {
			return issued.stream().filter(event -> event.eventId().equals(eventId)).toList();
		}

	}

}
