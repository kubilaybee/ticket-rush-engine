package com.kubilay.ticketrush.reservation;

import static org.assertj.core.api.Assertions.assertThat;

import com.kubilay.ticketrush.TestcontainersConfiguration;

import java.time.Duration;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.time.temporal.ChronoUnit;
import java.util.Map;
import java.util.UUID;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.SpringBootTest.WebEnvironment;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.context.annotation.Import;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.test.web.servlet.client.RestTestClient;

@Import(TestcontainersConfiguration.class)
@SpringBootTest(webEnvironment = WebEnvironment.RANDOM_PORT)
class SeatReservationIT {

	private static final Duration HOLD_DURATION = Duration.ofMinutes(10);

	private final SeatHoldService seatHoldService;

	private final JdbcClient jdbc;

	private final StringRedisTemplate redis;

	private final RestTestClient http;

	@Autowired
	SeatReservationIT(SeatHoldService seatHoldService, JdbcClient jdbc, StringRedisTemplate redis,
			@LocalServerPort int port) {
		this.seatHoldService = seatHoldService;
		this.jdbc = jdbc;
		this.redis = redis;
		this.http = RestTestClient.bindToServer().baseUrl("http://localhost:" + port).build();
	}

	@ParameterizedTest
	@EnumSource(LockStrategyType.class)
	void expiredHoldIsTakenOver(LockStrategyType strategy) {
		UUID seatId = seedSeat("HELD", UUID.randomUUID(), Instant.now().minus(1, ChronoUnit.MINUTES));
		UUID newUser = UUID.randomUUID();

		Reservation reservation = seatHoldService.holdSeat(seatId, newUser, strategy);

		assertThat(reservation.getStatus()).isEqualTo(ReservationStatus.ACTIVE);
		assertSeatHeldBy(seatId, newUser);
		assertThat(activeReservations(seatId, newUser)).isEqualTo(1);
	}

	@Test
	void holdingAnAvailableSeatReturnsCreated() {
		UUID seatId = seedAvailableSeat();
		UUID userId = UUID.randomUUID();
		Instant before = Instant.now();

		HoldSeatResponse response = hold(seatId, userId.toString()).expectStatus()
			.isCreated()
			.expectBody(HoldSeatResponse.class)
			.returnResult()
			.getResponseBody();

		assertThat(response.reservationId()).isNotNull();
		assertThat(response.seatId()).isEqualTo(seatId);
		assertThat(response.userId()).isEqualTo(userId);
		assertThat(response.status()).isEqualTo("ACTIVE");
		assertThat(response.strategy()).isEqualTo("CONDITIONAL_UPDATE");
		assertThat(response.expiresAt()).isBetween(before.plus(HOLD_DURATION).minusSeconds(1),
				Instant.now().plus(HOLD_DURATION));
		assertSeatHeldBy(seatId, userId);
		assertThat(activeReservations(seatId, userId)).isEqualTo(1);
		assertThat(redis.hasKey(guardKey(seatId))).isTrue();
	}

	@Test
	void secondUserGetsConflict() {
		UUID seatId = seedAvailableSeat();
		UUID userA = UUID.randomUUID();
		UUID userB = UUID.randomUUID();
		hold(seatId, userA.toString()).expectStatus().isCreated();

		expectProblem(hold(seatId, userB.toString()), 409, "SEAT_UNAVAILABLE");

		assertSeatHeldBy(seatId, userA);
		assertThat(activeReservations(seatId, userB)).isZero();
	}

	@Test
	void unknownSeatReturnsNotFoundAndLeavesNoGuard() {
		UUID seatId = UUID.randomUUID();

		expectProblem(hold(seatId, UUID.randomUUID().toString()), 404, "SEAT_NOT_FOUND");

		assertThat(redis.hasKey(guardKey(seatId))).isFalse();
	}

	@Test
	void missingUserIdReturnsBadRequest() {
		RestTestClient.ResponseSpec response = http.post().uri("/api/v1/seats/{seatId}/hold", UUID.randomUUID()).exchange();

		expectProblem(response, 400, "BAD_REQUEST");
	}

	@Test
	void malformedUserIdReturnsBadRequest() {
		expectProblem(hold(UUID.randomUUID(), "not-a-uuid"), 400, "BAD_REQUEST");
	}

	@Test
	void postgresRejectsSecondHoldAfterRedisLosesTheGuard() {
		UUID seatId = seedAvailableSeat();
		UUID userA = UUID.randomUUID();
		UUID userB = UUID.randomUUID();
		hold(seatId, userA.toString()).expectStatus().isCreated();
		assertThat(redis.delete(guardKey(seatId))).isTrue();

		expectProblem(hold(seatId, userB.toString()), 409, "SEAT_UNAVAILABLE");

		assertThat(redis.hasKey(guardKey(seatId))).isFalse();
		assertSeatHeldBy(seatId, userA);
		assertThat(activeReservations(seatId, userB)).isZero();
	}

	private RestTestClient.ResponseSpec hold(UUID seatId, String userId) {
		return http.post().uri("/api/v1/seats/{seatId}/hold", seatId).header("X-User-Id", userId).exchange();
	}

	private static void expectProblem(RestTestClient.ResponseSpec response, int status, String errorCode) {
		response.expectStatus()
			.isEqualTo(status)
			.expectHeader()
			.contentTypeCompatibleWith(MediaType.APPLICATION_PROBLEM_JSON)
			.expectBody()
			.jsonPath("$.status")
			.isEqualTo(status)
			.jsonPath("$.errorCode")
			.isEqualTo(errorCode);
	}

	private UUID seedAvailableSeat() {
		return seedSeat("AVAILABLE", null, null);
	}

	private UUID seedSeat(String status, UUID heldBy, Instant heldUntil) {
		UUID seatId = UUID.randomUUID();
		OffsetDateTime heldUntilUtc = heldUntil != null ? heldUntil.atOffset(ZoneOffset.UTC) : null;
		jdbc.sql("""
				INSERT INTO seats (id, event_id, seat_no, status, held_by, held_until)
				VALUES (?, ?, 'A1', ?, ?, ?)
				""").params(seatId, UUID.randomUUID(), status, heldBy, heldUntilUtc).update();
		return seatId;
	}

	private void assertSeatHeldBy(UUID seatId, UUID userId) {
		Map<String, Object> seat = jdbc.sql("SELECT status, held_by, held_until > now() AS active FROM seats WHERE id = ?")
			.param(seatId)
			.query()
			.singleRow();
		assertThat(seat).containsEntry("status", "HELD").containsEntry("held_by", userId).containsEntry("active", true);
	}

	private long activeReservations(UUID seatId, UUID userId) {
		return jdbc.sql("SELECT count(*) FROM reservations WHERE seat_id = ? AND user_id = ? AND status = 'ACTIVE'")
			.params(seatId, userId)
			.query(Long.class)
			.single();
	}

	private static String guardKey(UUID seatId) {
		return "hold:seat:" + seatId;
	}

}
