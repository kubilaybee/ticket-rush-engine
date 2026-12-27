package com.kubilay.ticketrush.reservation;

import static org.assertj.core.api.Assertions.assertThat;

import com.kubilay.ticketrush.TestcontainersConfiguration;
import com.kubilay.ticketrush.common.error.ResourceConflictException;

import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.function.Consumer;
import java.util.stream.IntStream;

import com.zaxxer.hikari.HikariDataSource;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestInstance;
import org.junit.jupiter.api.TestInstance.Lifecycle;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.SpringBootTest.WebEnvironment;
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.transaction.support.TransactionOperations;

@Import(TestcontainersConfiguration.class)
@SpringBootTest(webEnvironment = WebEnvironment.RANDOM_PORT)
@TestInstance(Lifecycle.PER_CLASS)
class ConcurrencyOversellingBenchmarkIT {

	private static final int THREADS = 100;

	private final List<RaceResult> results = new ArrayList<>();

	private final SeatHoldService seatHoldService;

	private final JdbcClient jdbc;

	private final TransactionOperations transaction;

	private final int poolSize;

	@Autowired
	ConcurrencyOversellingBenchmarkIT(SeatHoldService seatHoldService, JdbcClient jdbc,
			TransactionOperations transaction, HikariDataSource dataSource) {
		this.seatHoldService = seatHoldService;
		this.jdbc = jdbc;
		this.transaction = transaction;
		this.poolSize = dataSource.getMaximumPoolSize();
	}

	/**
	 * Unmeasured rounds, so that whichever strategy runs first does not pay for cold connections and code.
	 */
	@BeforeAll
	void warmUp() throws Exception {
		for (int round = 0; round < 3; round++) {
			raceNaive();
			for (LockStrategyType strategy : LockStrategyType.values()) {
				race(strategy);
			}
		}
	}

	@AfterAll
	void printBenchmarkTable() {
		StringBuilder table = new StringBuilder("\n\n")
			.append("| Strategy | Threads | Success | Conflicts (409) | Errors | Oversold | Total (ms) | p50 (ms) | p95 (ms) | p99 (ms) |\n")
			.append("|---|---:|---:|---:|---:|---:|---:|---:|---:|---:|\n");
		results.forEach(result -> table.append(result.toMarkdownRow()).append('\n'));
		table.append("\nOne seat, one run per strategy after warm-up, connection pool size ").append(poolSize).append(".\n");
		System.out.println(table);
	}

	@Test
	void naiveReadThenWriteOversellsTheSeat() throws Exception {
		RaceResult result = raceNaive();
		results.add(result);
		System.out.printf("NAIVE OVERSELLING PROOF: 1 seat was sold to %d users (%d oversold)%n",
				result.activeReservations(), result.oversold());

		assertThat(result.errors()).isEmpty();
		assertThat(result.successes()).isGreaterThan(1);
		assertThat(result.activeReservations()).isEqualTo(result.successes());
	}

	@ParameterizedTest
	@EnumSource(LockStrategyType.class)
	void strategySellsTheSeatExactlyOnce(LockStrategyType strategy) throws Exception {
		RaceResult result = race(strategy);
		results.add(result);

		assertThat(result.errors()).isEmpty();
		assertThat(result.successes()).isEqualTo(1);
		assertThat(result.conflicts()).isEqualTo(THREADS - 1);
		assertThat(result.seatStatus()).isEqualTo("HELD");
		assertThat(result.totalReservations()).isEqualTo(1);
		assertThat(result.activeReservations()).isEqualTo(1);
	}

	private RaceResult race(LockStrategyType strategy) throws Exception {
		UUID seatId = seedAvailableSeat();
		return race(strategy.name(), seatId, userId -> seatHoldService.holdSeatWithoutGuard(seatId, userId, strategy));
	}

	private RaceResult raceNaive() throws Exception {
		UUID seatId = seedAvailableSeat();
		NaiveSeatLockStrategy naive = new NaiveSeatLockStrategy(jdbc, transaction);
		return race("NAIVE (broken)", seatId, userId -> naive.holdSeat(seatId, userId, Duration.ofMinutes(10)));
	}

	private RaceResult race(String name, UUID seatId, Consumer<UUID> hold) throws Exception {
		CountDownLatch ready = new CountDownLatch(THREADS);
		CountDownLatch start = new CountDownLatch(1);
		List<Attempt> attempts = new ArrayList<>();
		long totalNanos;

		try (ExecutorService executor = Executors.newFixedThreadPool(THREADS)) {
			List<Future<Attempt>> futures = IntStream.range(0, THREADS).mapToObj(i -> executor.submit(() -> {
				UUID userId = UUID.randomUUID();
				ready.countDown();
				start.await();
				return attempt(hold, userId);
			})).toList();
			assertThat(ready.await(10, TimeUnit.SECONDS)).isTrue();
			long startedAt = System.nanoTime();
			start.countDown();
			for (Future<Attempt> future : futures) {
				attempts.add(future.get(60, TimeUnit.SECONDS));
			}
			totalNanos = System.nanoTime() - startedAt;
		}

		return new RaceResult(name, attempts, totalNanos,
				jdbc.sql("SELECT status FROM seats WHERE id = ?").param(seatId).query(String.class).single(),
				countReservations("SELECT count(*) FROM reservations WHERE seat_id = ?", seatId),
				countReservations("SELECT count(*) FROM reservations WHERE seat_id = ? AND status = 'ACTIVE'", seatId));
	}

	private static Attempt attempt(Consumer<UUID> hold, UUID userId) {
		RuntimeException failure = null;
		long startedAt = System.nanoTime();
		try {
			hold.accept(userId);
		}
		catch (RuntimeException ex) {
			failure = ex;
		}
		return new Attempt(System.nanoTime() - startedAt, failure);
	}

	private UUID seedAvailableSeat() {
		UUID seatId = UUID.randomUUID();
		jdbc.sql("INSERT INTO seats (id, event_id, seat_no, status) VALUES (?, ?, 'A1', 'AVAILABLE')")
			.params(seatId, UUID.randomUUID())
			.update();
		return seatId;
	}

	private long countReservations(String sql, UUID seatId) {
		return jdbc.sql(sql).param(seatId).query(Long.class).single();
	}

	private record Attempt(long nanos, RuntimeException failure) {

	}

	private record RaceResult(String name, List<Attempt> attempts, long totalNanos, String seatStatus,
			long totalReservations, long activeReservations) {

		long successes() {
			return attempts.stream().filter(attempt -> attempt.failure() == null).count();
		}

		long conflicts() {
			return attempts.stream().filter(attempt -> attempt.failure() instanceof ResourceConflictException).count();
		}

		List<RuntimeException> errors() {
			return attempts.stream()
				.map(Attempt::failure)
				.filter(failure -> failure != null && !(failure instanceof ResourceConflictException))
				.toList();
		}

		long oversold() {
			return Math.max(0, activeReservations - 1);
		}

		double percentileMillis(int percentile) {
			long[] sorted = attempts.stream().mapToLong(Attempt::nanos).sorted().toArray();
			return sorted[Math.ceilDiv(percentile * sorted.length, 100) - 1] / 1e6;
		}

		String toMarkdownRow() {
			return String.format(Locale.ROOT, "| %s | %d | %d | %d | %d | %d | %.1f | %.1f | %.1f | %.1f |", name,
					attempts.size(), successes(), conflicts(), errors().size(), oversold(), totalNanos / 1e6,
					percentileMillis(50), percentileMillis(95), percentileMillis(99));
		}

	}

}
